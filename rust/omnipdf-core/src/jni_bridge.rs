use crate::tiff::TiffStreamWriter;
use jni::objects::{JByteBuffer, JClass, JObject, JString};
use jni::sys::{jboolean, jint, jlong, jstring};
use jni::JNIEnv;
use std::collections::HashMap;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Mutex, OnceLock};

static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);

fn writer_registry() -> &'static Mutex<HashMap<i64, TiffStreamWriter>> {
    static REGISTRY: OnceLock<Mutex<HashMap<i64, TiffStreamWriter>>> = OnceLock::new();
    REGISTRY.get_or_init(|| Mutex::new(HashMap::new()))
}

fn return_error_string(env: &mut JNIEnv, message: String) -> jstring {
    match env.new_string(message) {
        Ok(js) => js.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

fn read_jstring(env: &mut JNIEnv, value: &JString) -> Result<String, String> {
    env.get_string(value)
        .map(|s| s.into())
        .map_err(|e| format!("Invalid JNI string argument: {e}"))
}

fn direct_buffer_slice<'a>(
    env: &JNIEnv<'a>,
    buffer: &JByteBuffer<'a>,
    byte_length: jint,
    required_bytes: usize,
) -> Result<&'a [u8], String> {
    if byte_length < 0 {
        return Err("DirectByteBuffer byteLength must be non-negative.".to_string());
    }
    let len = byte_length as usize;
    if len != required_bytes {
        return Err(format!(
            "DirectByteBuffer byteLength ({len}) does not match expected size ({required_bytes})."
        ));
    }
    let capacity = env
        .get_direct_buffer_capacity(buffer)
        .map_err(|e| format!("Failed to read DirectByteBuffer capacity: {e}"))?;
    if capacity < len {
        return Err(format!(
            "DirectByteBuffer capacity ({capacity}) is smaller than byteLength ({len})."
        ));
    }
    let ptr = env
        .get_direct_buffer_address(buffer)
        .map_err(|e| format!("Buffer is not a direct ByteBuffer: {e}"))?;
    if ptr.is_null() {
        return Err("DirectByteBuffer address is null.".to_string());
    }
    // Safety: ptr is verified non-null, buffer is a valid JVM DirectByteBuffer alive for the
    // duration of this synchronous JNI call, and capacity >= len is checked above.
    Ok(unsafe { std::slice::from_raw_parts(ptr as *const u8, len) })
}

#[cfg(target_os = "android")]
mod android_bitmap {
    use crate::tiff;
    use jni::objects::JObject;
    use jni::sys::{jobject, JNIEnv as RawJNIEnv};
    use jni::JNIEnv;
    use std::ffi::c_void;

    const ANDROID_BITMAP_FORMAT_RGBA_8888: i32 = 1;
    const ANDROID_BITMAP_RESULT_SUCCESS: i32 = 0;

    #[repr(C)]
    struct AndroidBitmapInfo {
        width: u32,
        height: u32,
        stride: u32,
        format: i32,
        flags: u32,
    }

    #[link(name = "jnigraphics")]
    extern "C" {
        fn AndroidBitmap_getInfo(
            env: *mut RawJNIEnv,
            jbitmap: jobject,
            info: *mut AndroidBitmapInfo,
        ) -> i32;
        fn AndroidBitmap_lockPixels(
            env: *mut RawJNIEnv,
            jbitmap: jobject,
            addr_ptr: *mut *mut c_void,
        ) -> i32;
        fn AndroidBitmap_unlockPixels(env: *mut RawJNIEnv, jbitmap: jobject) -> i32;
    }

    struct LockedAndroidBitmap {
        env_raw: *mut RawJNIEnv,
        bitmap_raw: jobject,
        pixels_ptr: *const u8,
        byte_len: usize,
    }

    impl LockedAndroidBitmap {
        fn as_slice(&self) -> &[u8] {
            // Safety: pixels_ptr is non-null, locked by AndroidBitmap_lockPixels for the full
            // lifetime of this guard, and byte_len was computed via checked arithmetic from info.
            unsafe { std::slice::from_raw_parts(self.pixels_ptr, self.byte_len) }
        }
    }

    impl Drop for LockedAndroidBitmap {
        fn drop(&mut self) {
            // Safety: guard is only constructed after a successful AndroidBitmap_lockPixels call.
            unsafe {
                let _ = AndroidBitmap_unlockPixels(self.env_raw, self.bitmap_raw);
            }
        }
    }

    pub fn encode_locked(
        env: &JNIEnv,
        bitmap: &JObject,
        output_path: &str,
        dpi: u32,
        rows_per_strip: u32,
    ) -> Result<(), String> {
        let env_raw = env.get_raw();
        let bitmap_raw = bitmap.as_raw();
        if env_raw.is_null() || bitmap_raw.is_null() {
            return Err("Invalid JNIEnv or Bitmap reference.".to_string());
        }

        let mut info = AndroidBitmapInfo {
            width: 0,
            height: 0,
            stride: 0,
            format: 0,
            flags: 0,
        };
        let info_rc = unsafe { AndroidBitmap_getInfo(env_raw, bitmap_raw, &mut info) };
        if info_rc != ANDROID_BITMAP_RESULT_SUCCESS {
            return Err(format!("AndroidBitmap_getInfo failed ({info_rc})."));
        }
        if info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 {
            return Err(format!(
                "Unsupported AndroidBitmap format ({}); expected RGBA_8888.",
                info.format
            ));
        }
        if info.width == 0 || info.height == 0 {
            return Err("Bitmap dimensions must be positive.".to_string());
        }
        let row_bytes = (info.width as u64)
            .checked_mul(4)
            .and_then(|v| usize::try_from(v).ok())
            .ok_or_else(|| "Bitmap row byte size overflow.".to_string())?;
        let stride_bytes = info.stride as usize;
        if stride_bytes < row_bytes {
            return Err("Bitmap stride is smaller than width * 4.".to_string());
        }
        let byte_len = stride_bytes
            .checked_mul((info.height.saturating_sub(1)) as usize)
            .and_then(|n| n.checked_add(row_bytes))
            .ok_or_else(|| "Bitmap pixel buffer size overflow.".to_string())?;

        let mut raw_ptr: *mut c_void = std::ptr::null_mut();
        let lock_rc = unsafe { AndroidBitmap_lockPixels(env_raw, bitmap_raw, &mut raw_ptr) };
        if lock_rc != ANDROID_BITMAP_RESULT_SUCCESS || raw_ptr.is_null() {
            if lock_rc == ANDROID_BITMAP_RESULT_SUCCESS {
                unsafe {
                    let _ = AndroidBitmap_unlockPixels(env_raw, bitmap_raw);
                }
            }
            return Err(format!("AndroidBitmap_lockPixels failed ({lock_rc})."));
        }

        let guard = LockedAndroidBitmap {
            env_raw,
            bitmap_raw,
            pixels_ptr: raw_ptr as *const u8,
            byte_len,
        };
        let res = tiff::encode_strided_rgba_slice_to_tiff(
            output_path,
            guard.as_slice(),
            info.width,
            info.height,
            stride_bytes,
            dpi,
            rows_per_strip,
        );
        drop(guard);
        res.map_err(|e| e.to_string())
    }
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativeTiffBridge_nativeSupportsAndroidBitmapLock(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    #[cfg(target_os = "android")]
    {
        jni::sys::JNI_TRUE
    }
    #[cfg(not(target_os = "android"))]
    {
        jni::sys::JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativeTiffBridge_nativeEncodeAndroidBitmap(
    mut env: JNIEnv,
    _class: JClass,
    output_path: JString,
    bitmap: JObject,
    dpi: jint,
    rows_per_strip: jint,
) -> jstring {
    #[cfg(target_os = "android")]
    {
        if dpi <= 0 || rows_per_strip <= 0 {
            return return_error_string(
                &mut env,
                "TIFF dpi and rowsPerStrip must be positive.".to_string(),
            );
        }
        let path = match read_jstring(&mut env, &output_path) {
            Ok(p) => p,
            Err(msg) => return return_error_string(&mut env, msg),
        };
        match android_bitmap::encode_locked(
            &env,
            &bitmap,
            &path,
            dpi as u32,
            rows_per_strip as u32,
        ) {
            Ok(()) => std::ptr::null_mut(),
            Err(msg) => return_error_string(&mut env, msg),
        }
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = (output_path, bitmap, dpi, rows_per_strip);
        return_error_string(&mut env, "UNSUPPORTED_HOST".to_string())
    }
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativeTiffBridge_nativeOpenStream(
    mut env: JNIEnv,
    _class: JClass,
    output_path: JString,
    width: jint,
    height: jint,
    dpi: jint,
    rows_per_strip: jint,
) -> jlong {
    if width <= 0 || height <= 0 || rows_per_strip <= 0 {
        let _ = env.throw_new(
            "java/io/IOException",
            "TIFF dimensions and rowsPerStrip must be positive.",
        );
        return 0;
    }
    let path = match read_jstring(&mut env, &output_path) {
        Ok(p) => p,
        Err(msg) => {
            let _ = env.throw_new("java/io/IOException", msg);
            return 0;
        }
    };
    let safe_dpi = if dpi > 0 { dpi as u32 } else { 1 };
    let writer = match TiffStreamWriter::open_native(
        &path,
        width as u32,
        height as u32,
        safe_dpi,
        rows_per_strip as u32,
    ) {
        Ok(w) => w,
        Err(err) => {
            let _ = env.throw_new("java/io/IOException", err.to_string());
            return 0;
        }
    };

    let handle = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
    if handle <= 0 {
        let _ = env.throw_new("java/io/IOException", "TIFF writer handle overflow.");
        return 0;
    }
    match writer_registry().lock() {
        Ok(mut map) => {
            map.insert(handle, writer);
            handle
        }
        Err(_) => {
            let _ = env.throw_new("java/io/IOException", "TIFF writer registry lock poisoned.");
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativeTiffBridge_nativeWriteStripArgbDirect(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    argb_direct_buffer: JByteBuffer,
    byte_length: jint,
    width: jint,
    strip_rows: jint,
) -> jstring {
    if handle <= 0 || width <= 0 || strip_rows <= 0 {
        return return_error_string(&mut env, "Invalid TIFF strip handle or dimensions.".to_string());
    }
    let required = match (width as u64)
        .checked_mul(strip_rows as u64)
        .and_then(|px| px.checked_mul(4))
        .and_then(|b| usize::try_from(b).ok())
    {
        Some(v) => v,
        None => return return_error_string(&mut env, "TIFF strip size overflow.".to_string()),
    };
    let slice = match direct_buffer_slice(&env, &argb_direct_buffer, byte_length, required) {
        Ok(s) => s,
        Err(msg) => return return_error_string(&mut env, msg),
    };

    let result = match writer_registry().lock() {
        Ok(map) => match map.get(&handle) {
            Some(writer) => writer.write_argb_native_endian_strip_slice(slice, strip_rows as u32),
            None => return return_error_string(&mut env, "Invalid or closed TIFF writer handle.".to_string()),
        },
        Err(_) => {
            return return_error_string(&mut env, "TIFF writer registry lock poisoned.".to_string())
        }
    };
    match result {
        Ok(()) => std::ptr::null_mut(),
        Err(err) => return_error_string(&mut env, err.to_string()),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativeTiffBridge_nativeFinishStream(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jstring {
    if handle <= 0 {
        return return_error_string(&mut env, "Invalid TIFF writer handle.".to_string());
    }
    let writer = match writer_registry().lock() {
        Ok(mut map) => map.remove(&handle),
        Err(_) => {
            return return_error_string(&mut env, "TIFF writer registry lock poisoned.".to_string())
        }
    };
    let writer = match writer {
        Some(w) => w,
        None => return return_error_string(&mut env, "TIFF writer already finished or aborted.".to_string()),
    };
    match writer.finish() {
        Ok(()) => std::ptr::null_mut(),
        Err(err) => return_error_string(&mut env, err.to_string()),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativeTiffBridge_nativeAbortStream(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if handle <= 0 {
        return;
    }
    if let Ok(mut map) = writer_registry().lock() {
        map.remove(&handle);
    }
}
