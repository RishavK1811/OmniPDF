use crate::bitmap_ops;
use crate::edge_detect::{self, QuadCoords};
use crate::pdf_meta_outline::{self, MetaOutlineOutcome};
use crate::pdf_ops::{self, PdfOpOutcome};
use crate::tiff::TiffStreamWriter;
use jni::objects::{
    JByteArray, JByteBuffer, JClass, JFloatArray, JIntArray, JObject, JObjectArray, JString,
};
use jni::sys::{jboolean, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use std::collections::HashMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};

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

    pub fn with_locked_rgba_bitmap<T, F>(
        env: &JNIEnv,
        bitmap: &JObject,
        op: F,
    ) -> Result<T, String>
    where
        F: FnOnce(&[u8], u32, u32, usize) -> Result<T, String>,
    {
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
        let res = op(guard.as_slice(), info.width, info.height, stride_bytes);
        drop(guard);
        res
    }

    pub fn encode_locked(
        env: &JNIEnv,
        bitmap: &JObject,
        output_path: &str,
        dpi: u32,
        rows_per_strip: u32,
    ) -> Result<(), String> {
        with_locked_rgba_bitmap(env, bitmap, |slice, width, height, stride_bytes| {
            tiff::encode_strided_rgba_slice_to_tiff(
                output_path,
                slice,
                width,
                height,
                stride_bytes,
                dpi,
                rows_per_strip,
            )
            .map_err(|e| e.to_string())
        })
    }
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativeTiffBridge_nativeSupportsAndroidBitmapLock(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    #[cfg(target_os = "android")]
    {
        JNI_TRUE
    }
    #[cfg(not(target_os = "android"))]
    {
        JNI_FALSE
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

// ============================================================================
// Wave 1: Zero-Copy Document Edge Detector JNI Bridge (`NativeEdgeBridge`)
// ============================================================================

const MAX_EDGE_INPUT_BYTES: usize = 64 * 1024 * 1024;
const MAX_EDGE_INPUT_PIXELS: usize = 16 * 1024 * 1024;

fn write_quad_out(env: &mut JNIEnv, out_corners: &JFloatArray, quad: QuadCoords) -> jboolean {
    let len = match env.get_array_length(out_corners) {
        Ok(l) => l,
        Err(_) => return JNI_FALSE,
    };
    if len != 8 {
        return JNI_FALSE;
    }
    match env.set_float_array_region(out_corners, 0, &quad) {
        Ok(()) => JNI_TRUE,
        Err(_) => JNI_FALSE,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativeEdgeBridge_nativeSupportsAndroidBitmapLock(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    #[cfg(target_os = "android")]
    {
        JNI_TRUE
    }
    #[cfg(not(target_os = "android"))]
    {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativeEdgeBridge_nativeDetectFromDirectYBuffer(
    mut env: JNIEnv,
    _class: JClass,
    y_buffer: JByteBuffer,
    position: jint,
    limit: jint,
    width: jint,
    height: jint,
    row_stride: jint,
    pixel_stride: jint,
    rotation_degrees: jint,
    max_analysis_edge: jint,
    out_corners: JFloatArray,
) -> jboolean {
    let res = catch_unwind(AssertUnwindSafe(|| {
        if position < 0 || limit < position {
            return JNI_FALSE;
        }
        let pos = position as usize;
        let lim = limit as usize;
        let out_len = match env.get_array_length(&out_corners) {
            Ok(l) => l,
            Err(_) => return JNI_FALSE,
        };
        if out_len != 8 {
            return JNI_FALSE;
        }
        let capacity = match env.get_direct_buffer_capacity(&y_buffer) {
            Ok(c) => c,
            Err(_) => return JNI_FALSE,
        };
        if lim > capacity {
            return JNI_FALSE;
        }
        let ptr = match env.get_direct_buffer_address(&y_buffer) {
            Ok(p) if !p.is_null() => p,
            _ => return JNI_FALSE,
        };
        // Safety: ptr is non-null, buffer is a live JVM DirectByteBuffer for this synchronous call,
        // and 0 <= pos <= lim <= capacity is verified above.
        let full = unsafe { std::slice::from_raw_parts(ptr as *const u8, capacity) };
        let sub = match full.get(pos..lim) {
            Some(s) => s,
            None => return JNI_FALSE,
        };
        match edge_detect::detect_from_y_plane(
            sub,
            width,
            height,
            row_stride,
            pixel_stride,
            rotation_degrees,
            max_analysis_edge,
        ) {
            Some(quad) => write_quad_out(&mut env, &out_corners, quad),
            None => JNI_FALSE,
        }
    }));
    res.unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativeEdgeBridge_nativeDetectFromYPlane(
    mut env: JNIEnv,
    _class: JClass,
    y_plane: JByteArray,
    width: jint,
    height: jint,
    row_stride: jint,
    pixel_stride: jint,
    rotation_degrees: jint,
    max_analysis_edge: jint,
    out_corners: JFloatArray,
) -> jboolean {
    let res = catch_unwind(AssertUnwindSafe(|| {
        let out_len = match env.get_array_length(&out_corners) {
            Ok(l) => l,
            Err(_) => return JNI_FALSE,
        };
        if out_len != 8 {
            return JNI_FALSE;
        }
        let len = match env.get_array_length(&y_plane) {
            Ok(l) if l > 0 => l as usize,
            _ => return JNI_FALSE,
        };
        if len > MAX_EDGE_INPUT_BYTES {
            return JNI_FALSE;
        }
        let mut buf = vec![0i8; len];
        if env.get_byte_array_region(&y_plane, 0, &mut buf).is_err() {
            return JNI_FALSE;
        }
        // Safety: i8 and u8 have identical layout and alignment.
        let bytes = unsafe { std::slice::from_raw_parts(buf.as_ptr() as *const u8, buf.len()) };
        match edge_detect::detect_from_y_plane(
            bytes,
            width,
            height,
            row_stride,
            pixel_stride,
            rotation_degrees,
            max_analysis_edge,
        ) {
            Some(quad) => write_quad_out(&mut env, &out_corners, quad),
            None => JNI_FALSE,
        }
    }));
    res.unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativeEdgeBridge_nativeDetectFromAndroidBitmap(
    mut env: JNIEnv,
    _class: JClass,
    bitmap: JObject,
    max_analysis_edge: jint,
    out_corners: JFloatArray,
) -> jboolean {
    #[cfg(target_os = "android")]
    {
        let res = catch_unwind(AssertUnwindSafe(|| {
            let out_len = match env.get_array_length(&out_corners) {
                Ok(l) => l,
                Err(_) => return JNI_FALSE,
            };
            if out_len != 8 {
                return JNI_FALSE;
            }
            let detected = android_bitmap::with_locked_rgba_bitmap(
                &env,
                &bitmap,
                |slice, width, height, stride_bytes| {
                    Ok(edge_detect::detect_from_rgba_stride(
                        slice,
                        width,
                        height,
                        stride_bytes,
                        max_analysis_edge,
                    ))
                },
            );
            match detected {
                Ok(Some(quad)) => write_quad_out(&mut env, &out_corners, quad),
                _ => JNI_FALSE,
            }
        }));
        res.unwrap_or(JNI_FALSE)
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = (&mut env, bitmap, max_analysis_edge, out_corners);
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativeEdgeBridge_nativeDetectFromArgbPixels(
    mut env: JNIEnv,
    _class: JClass,
    pixels: JIntArray,
    width: jint,
    height: jint,
    max_analysis_edge: jint,
    out_corners: JFloatArray,
) -> jboolean {
    let res = catch_unwind(AssertUnwindSafe(|| {
        let out_len = match env.get_array_length(&out_corners) {
            Ok(l) => l,
            Err(_) => return JNI_FALSE,
        };
        if out_len != 8 || width <= 0 || height <= 0 {
            return JNI_FALSE;
        }
        let len = match env.get_array_length(&pixels) {
            Ok(l) if l > 0 => l as usize,
            _ => return JNI_FALSE,
        };
        if len > MAX_EDGE_INPUT_PIXELS {
            return JNI_FALSE;
        }
        let mut buf = vec![0i32; len];
        if env.get_int_array_region(&pixels, 0, &mut buf).is_err() {
            return JNI_FALSE;
        }
        match edge_detect::detect_from_argb_pixels(&buf, width, height, max_analysis_edge) {
            Some(quad) => write_quad_out(&mut env, &out_corners, quad),
            None => JNI_FALSE,
        }
    }));
    res.unwrap_or(JNI_FALSE)
}

// ============================================================================
// Wave 2: Zero-Copy Bitmap Alpha Bounding-Box JNI Bridge (`NativeBitmapOpsBridge`)
// ============================================================================

fn write_bounds_out(env: &mut JNIEnv, out_bounds: &JIntArray, bounds: [i32; 4]) -> jboolean {
    let len = match env.get_array_length(out_bounds) {
        Ok(l) => l,
        Err(_) => return JNI_FALSE,
    };
    if len != 4 {
        return JNI_FALSE;
    }
    match env.set_int_array_region(out_bounds, 0, &bounds) {
        Ok(()) => JNI_TRUE,
        Err(_) => JNI_FALSE,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativeBitmapOpsBridge_nativeIsAndroidBitmapLockSupported(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    #[cfg(target_os = "android")]
    {
        JNI_TRUE
    }
    #[cfg(not(target_os = "android"))]
    {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativeBitmapOpsBridge_nativeFindAlphaBoundsAndroidBitmap(
    mut env: JNIEnv,
    _class: JClass,
    bitmap: JObject,
    alpha_threshold: jint,
    out_bounds: JIntArray,
) -> jboolean {
    #[cfg(target_os = "android")]
    {
        let res = catch_unwind(AssertUnwindSafe(|| {
            if !(0..=255).contains(&alpha_threshold) {
                return JNI_FALSE;
            }
            let out_len = match env.get_array_length(&out_bounds) {
                Ok(l) => l,
                Err(_) => return JNI_FALSE,
            };
            if out_len != 4 {
                return JNI_FALSE;
            }
            let detected = android_bitmap::with_locked_rgba_bitmap(
                &env,
                &bitmap,
                |slice, width, height, stride_bytes| {
                    Ok(bitmap_ops::find_alpha_bounds_rgba(
                        slice,
                        width as usize,
                        height as usize,
                        stride_bytes,
                        alpha_threshold as u8,
                    ))
                },
            );
            match detected {
                Ok(Some(bounds)) => write_bounds_out(&mut env, &out_bounds, bounds),
                _ => JNI_FALSE,
            }
        }));
        res.unwrap_or(JNI_FALSE)
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = (&mut env, bitmap, alpha_threshold, out_bounds);
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativeBitmapOpsBridge_nativeFindAlphaBoundsArgb(
    mut env: JNIEnv,
    _class: JClass,
    pixels: JIntArray,
    width: jint,
    height: jint,
    alpha_threshold: jint,
    out_bounds: JIntArray,
) -> jboolean {
    let res = catch_unwind(AssertUnwindSafe(|| {
        if !(0..=255).contains(&alpha_threshold) || width <= 0 || height <= 0 {
            return JNI_FALSE;
        }
        let out_len = match env.get_array_length(&out_bounds) {
            Ok(l) => l,
            Err(_) => return JNI_FALSE,
        };
        if out_len != 4 {
            return JNI_FALSE;
        }
        let len = match env.get_array_length(&pixels) {
            Ok(l) if l > 0 => l as usize,
            _ => return JNI_FALSE,
        };
        if len > MAX_EDGE_INPUT_PIXELS {
            return JNI_FALSE;
        }
        let mut buf = vec![0i32; len];
        if env.get_int_array_region(&pixels, 0, &mut buf).is_err() {
            return JNI_FALSE;
        }
        match bitmap_ops::find_alpha_bounds_argb(
            &buf,
            width as usize,
            height as usize,
            alpha_threshold as u8,
        ) {
            Some(bounds) => write_bounds_out(&mut env, &out_bounds, bounds),
            None => JNI_FALSE,
        }
    }));
    res.unwrap_or(JNI_FALSE)
}

// ============================================================================
// Wave 3: Pure-Rust Structural PDF Operations JNI Bridge (`NativePdfOpsBridge`)
// ============================================================================

static NEXT_CANCEL_HANDLE: AtomicI64 = AtomicI64::new(1);

fn cancel_registry() -> &'static Mutex<HashMap<i64, Arc<AtomicBool>>> {
    static REGISTRY: OnceLock<Mutex<HashMap<i64, Arc<AtomicBool>>>> = OnceLock::new();
    REGISTRY.get_or_init(|| Mutex::new(HashMap::new()))
}

fn lookup_cancel_flag(handle: jlong) -> Option<Arc<AtomicBool>> {
    if handle <= 0 {
        return None;
    }
    cancel_registry()
        .lock()
        .ok()
        .and_then(|map| map.get(&handle).cloned())
}

fn pdf_outcome_to_jstring(env: &mut JNIEnv, outcome: PdfOpOutcome) -> jstring {
    match outcome {
        PdfOpOutcome::Ok => std::ptr::null_mut(),
        PdfOpOutcome::Cancelled => return_error_string(env, "CANCELLED".to_string()),
        PdfOpOutcome::FallbackUnsupported => return_error_string(env, "FALLBACK".to_string()),
        PdfOpOutcome::Error(msg) => return_error_string(env, format!("ERR:{msg}")),
    }
}

fn read_jstring_array(env: &mut JNIEnv, arr: &JObjectArray) -> Result<Vec<String>, String> {
    let len = env
        .get_array_length(arr)
        .map_err(|e| format!("Failed to read string array length: {e}"))?;
    if len < 0 {
        return Err("Negative string array length.".to_string());
    }
    let mut out = Vec::with_capacity(len as usize);
    for i in 0..len {
        let obj = env
            .get_object_array_element(arr, i)
            .map_err(|e| format!("Failed to read string array element {i}: {e}"))?;
        let js = JString::from(obj);
        let s: String = env
            .get_string(&js)
            .map_err(|e| format!("Invalid JNI string element {i}: {e}"))?
            .into();
        out.push(s);
    }
    Ok(out)
}

fn read_jint_vec(env: &JNIEnv, arr: &JIntArray) -> Result<Vec<i32>, String> {
    let len = env
        .get_array_length(arr)
        .map_err(|e| format!("Failed to read int array length: {e}"))?;
    if len < 0 {
        return Err("Negative int array length.".to_string());
    }
    let mut buf = vec![0i32; len as usize];
    if len > 0 {
        env.get_int_array_region(arr, 0, &mut buf)
            .map_err(|e| format!("Failed to copy int array: {e}"))?;
    }
    Ok(buf)
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativePdfOpsBridge_nativeCreateCancelFlag(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    let res = catch_unwind(AssertUnwindSafe(|| {
        let handle = NEXT_CANCEL_HANDLE.fetch_add(1, Ordering::Relaxed);
        if handle <= 0 {
            return 0;
        }
        let flag = Arc::new(AtomicBool::new(false));
        match cancel_registry().lock() {
            Ok(mut map) => {
                map.insert(handle, flag);
                handle
            }
            Err(_) => 0,
        }
    }));
    res.unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativePdfOpsBridge_nativeCancel(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Some(flag) = lookup_cancel_flag(handle) {
            flag.store(true, Ordering::Release);
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativePdfOpsBridge_nativeDestroyCancelFlag(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if handle > 0 {
            if let Ok(mut map) = cancel_registry().lock() {
                map.remove(&handle);
            }
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativePdfOpsBridge_nativeGetPageCount(
    mut env: JNIEnv,
    _class: JClass,
    input_path: JString,
) -> jint {
    let res = catch_unwind(AssertUnwindSafe(|| {
        let path = match read_jstring(&mut env, &input_path) {
            Ok(p) => p,
            Err(_) => return -2,
        };
        match pdf_ops::get_page_count(&path) {
            Ok(count) => i32::try_from(count).unwrap_or(-2),
            Err(PdfOpOutcome::FallbackUnsupported) => -1,
            Err(_) => -2,
        }
    }));
    res.unwrap_or(-2)
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativePdfOpsBridge_nativeMergePdfs(
    mut env: JNIEnv,
    _class: JClass,
    input_paths: JObjectArray,
    output_path: JString,
    cancel_handle: jlong,
) -> jstring {
    let res = catch_unwind(AssertUnwindSafe(|| {
        let inputs = match read_jstring_array(&mut env, &input_paths) {
            Ok(v) => v,
            Err(msg) => return return_error_string(&mut env, format!("ERR:{msg}")),
        };
        let out_path = match read_jstring(&mut env, &output_path) {
            Ok(p) => p,
            Err(msg) => return return_error_string(&mut env, format!("ERR:{msg}")),
        };
        let cancel_flag = lookup_cancel_flag(cancel_handle);
        let outcome = pdf_ops::merge_pdfs(&inputs, &out_path, cancel_flag.as_deref());
        pdf_outcome_to_jstring(&mut env, outcome)
    }));
    res.unwrap_or_else(|_| return_error_string(&mut env, "ERR:Native PDF merge failed.".to_string()))
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativePdfOpsBridge_nativeOrganizePages(
    mut env: JNIEnv,
    _class: JClass,
    input_path: JString,
    output_path: JString,
    page_indices: JIntArray,
    rotation_deltas: JIntArray,
    cancel_handle: jlong,
) -> jstring {
    let res = catch_unwind(AssertUnwindSafe(|| {
        let in_path = match read_jstring(&mut env, &input_path) {
            Ok(p) => p,
            Err(msg) => return return_error_string(&mut env, format!("ERR:{msg}")),
        };
        let out_path = match read_jstring(&mut env, &output_path) {
            Ok(p) => p,
            Err(msg) => return return_error_string(&mut env, format!("ERR:{msg}")),
        };
        let raw_indices = match read_jint_vec(&env, &page_indices) {
            Ok(v) => v,
            Err(msg) => return return_error_string(&mut env, format!("ERR:{msg}")),
        };
        let mut indices = Vec::with_capacity(raw_indices.len());
        for idx in raw_indices {
            if idx < 0 {
                return return_error_string(
                    &mut env,
                    format!("ERR:Page {idx} is out of bounds."),
                );
            }
            indices.push(idx as usize);
        }
        let rotations = match read_jint_vec(&env, &rotation_deltas) {
            Ok(v) => v,
            Err(msg) => return return_error_string(&mut env, format!("ERR:{msg}")),
        };
        let cancel_flag = lookup_cancel_flag(cancel_handle);
        let outcome = pdf_ops::organize_pages(
            &in_path,
            &out_path,
            &indices,
            &rotations,
            cancel_flag.as_deref(),
        );
        pdf_outcome_to_jstring(&mut env, outcome)
    }));
    res.unwrap_or_else(|_| {
        return_error_string(&mut env, "ERR:Native PDF organize failed.".to_string())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativePdfOpsBridge_nativeSplitPdfChunks(
    mut env: JNIEnv,
    _class: JClass,
    input_path: JString,
    output_paths: JObjectArray,
    flat_page_indices: JIntArray,
    chunk_lengths: JIntArray,
    cancel_handle: jlong,
) -> jstring {
    let res = catch_unwind(AssertUnwindSafe(|| {
        let in_path = match read_jstring(&mut env, &input_path) {
            Ok(p) => p,
            Err(msg) => return return_error_string(&mut env, format!("ERR:{msg}")),
        };
        let out_paths = match read_jstring_array(&mut env, &output_paths) {
            Ok(v) => v,
            Err(msg) => return return_error_string(&mut env, format!("ERR:{msg}")),
        };
        let raw_indices = match read_jint_vec(&env, &flat_page_indices) {
            Ok(v) => v,
            Err(msg) => return return_error_string(&mut env, format!("ERR:{msg}")),
        };
        let raw_lengths = match read_jint_vec(&env, &chunk_lengths) {
            Ok(v) => v,
            Err(msg) => return return_error_string(&mut env, format!("ERR:{msg}")),
        };
        if out_paths.len() != raw_lengths.len() {
            return return_error_string(
                &mut env,
                "ERR:Split output path count does not match chunk length count.".to_string(),
            );
        }
        let mut indices = Vec::with_capacity(raw_indices.len());
        for idx in raw_indices {
            if idx < 0 {
                return return_error_string(
                    &mut env,
                    format!("ERR:Page {idx} is out of bounds."),
                );
            }
            indices.push(idx as usize);
        }
        let mut chunk_slices: Vec<&[usize]> = Vec::with_capacity(raw_lengths.len());
        let mut offset = 0usize;
        for len_i32 in raw_lengths {
            if len_i32 <= 0 {
                return return_error_string(
                    &mut env,
                    "ERR:Split chunk must contain at least 1 page.".to_string(),
                );
            }
            let len = len_i32 as usize;
            let end = match offset.checked_add(len) {
                Some(e) if e <= indices.len() => e,
                _ => {
                    return return_error_string(
                        &mut env,
                        "ERR:Split chunk lengths exceed flat index array.".to_string(),
                    );
                }
            };
            chunk_slices.push(&indices[offset..end]);
            offset = end;
        }
        if offset != indices.len() {
            return return_error_string(
                &mut env,
                "ERR:Split chunk lengths do not sum to flat index count.".to_string(),
            );
        }
        let cancel_flag = lookup_cancel_flag(cancel_handle);
        let outcome = pdf_ops::split_pdf_chunks(
            &in_path,
            &out_paths,
            &chunk_slices,
            cancel_flag.as_deref(),
        );
        pdf_outcome_to_jstring(&mut env, outcome)
    }));
    res.unwrap_or_else(|_| {
        return_error_string(&mut env, "ERR:Native PDF split failed.".to_string())
    })
}

// ============================================================================
// Wave 4: Pure-Rust PDF Metadata & Outline JNI Bridge (`NativePdfMetaBridge`)
// ============================================================================

fn meta_outcome_to_jstring(env: &mut JNIEnv, outcome: MetaOutlineOutcome) -> jstring {
    match outcome {
        MetaOutlineOutcome::Ok => std::ptr::null_mut(),
        MetaOutlineOutcome::Cancelled => return_error_string(env, "CANCELLED".to_string()),
        MetaOutlineOutcome::FallbackUnsupported => return_error_string(env, "FALLBACK".to_string()),
        MetaOutlineOutcome::Error(msg) => return_error_string(env, format!("ERR:{msg}")),
    }
}

fn bytes_to_jbytearray(env: &JNIEnv, bytes: &[u8]) -> jni::sys::jbyteArray {
    match env.byte_array_from_slice(bytes) {
        Ok(arr) => arr.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativePdfMetaBridge_nativeReadMetadata(
    mut env: JNIEnv,
    _class: JClass,
    input_path: JString,
) -> jni::sys::jbyteArray {
    let res = catch_unwind(AssertUnwindSafe(|| {
        let path = match read_jstring(&mut env, &input_path) {
            Ok(p) => p,
            Err(msg) => {
                let encoded = pdf_meta_outline::encode_metadata_response(Err(MetaOutlineOutcome::Error(msg)));
                return bytes_to_jbytearray(&env, &encoded);
            }
        };
        let encoded = pdf_meta_outline::encode_metadata_response(pdf_meta_outline::read_metadata(&path));
        bytes_to_jbytearray(&env, &encoded)
    }));
    res.unwrap_or_else(|_| {
        let encoded = pdf_meta_outline::encode_metadata_response(Err(MetaOutlineOutcome::Error(
            "Native metadata read failed.".to_string(),
        )));
        bytes_to_jbytearray(&env, &encoded)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativePdfMetaBridge_nativeWriteMetadata(
    mut env: JNIEnv,
    _class: JClass,
    input_path: JString,
    output_path: JString,
    keys: JObjectArray,
    values: JObjectArray,
    cancel_handle: jlong,
) -> jstring {
    let res = catch_unwind(AssertUnwindSafe(|| {
        let in_path = match read_jstring(&mut env, &input_path) {
            Ok(p) => p,
            Err(msg) => return return_error_string(&mut env, format!("ERR:{msg}")),
        };
        let out_path = match read_jstring(&mut env, &output_path) {
            Ok(p) => p,
            Err(msg) => return return_error_string(&mut env, format!("ERR:{msg}")),
        };
        let key_vec = match read_jstring_array(&mut env, &keys) {
            Ok(v) => v,
            Err(msg) => return return_error_string(&mut env, format!("ERR:{msg}")),
        };
        let val_vec = match read_jstring_array(&mut env, &values) {
            Ok(v) => v,
            Err(msg) => return return_error_string(&mut env, format!("ERR:{msg}")),
        };
        if key_vec.len() != val_vec.len() {
            return return_error_string(
                &mut env,
                "ERR:Metadata key and value arrays must have equal length.".to_string(),
            );
        }
        let pairs: Vec<(String, String)> = key_vec.into_iter().zip(val_vec).collect();
        let cancel_flag = lookup_cancel_flag(cancel_handle);
        let outcome = pdf_meta_outline::write_metadata(
            &in_path,
            &out_path,
            &pairs,
            cancel_flag.as_deref(),
        );
        meta_outcome_to_jstring(&mut env, outcome)
    }));
    res.unwrap_or_else(|_| {
        return_error_string(&mut env, "ERR:Native metadata write failed.".to_string())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativePdfMetaBridge_nativeScrubMetadata(
    mut env: JNIEnv,
    _class: JClass,
    input_path: JString,
    output_path: JString,
    cancel_handle: jlong,
) -> jstring {
    let res = catch_unwind(AssertUnwindSafe(|| {
        let in_path = match read_jstring(&mut env, &input_path) {
            Ok(p) => p,
            Err(msg) => return return_error_string(&mut env, format!("ERR:{msg}")),
        };
        let out_path = match read_jstring(&mut env, &output_path) {
            Ok(p) => p,
            Err(msg) => return return_error_string(&mut env, format!("ERR:{msg}")),
        };
        let cancel_flag = lookup_cancel_flag(cancel_handle);
        let outcome = pdf_meta_outline::scrub_metadata(&in_path, &out_path, cancel_flag.as_deref());
        meta_outcome_to_jstring(&mut env, outcome)
    }));
    res.unwrap_or_else(|_| {
        return_error_string(&mut env, "ERR:Native metadata scrub failed.".to_string())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_offlinepdf_app_data_engine_NativePdfMetaBridge_nativeReadOutlines(
    mut env: JNIEnv,
    _class: JClass,
    input_path: JString,
    max_depth: jint,
    max_nodes: jint,
    max_visited: jint,
) -> jni::sys::jbyteArray {
    let res = catch_unwind(AssertUnwindSafe(|| {
        let path = match read_jstring(&mut env, &input_path) {
            Ok(p) => p,
            Err(msg) => {
                let encoded =
                    pdf_meta_outline::encode_outlines_response(Err(MetaOutlineOutcome::Error(msg)));
                return bytes_to_jbytearray(&env, &encoded);
            }
        };
        let d = if max_depth >= 0 { max_depth as usize } else { 0 };
        let n = if max_nodes > 0 { max_nodes as usize } else { 1 };
        let v = if max_visited > 0 { max_visited as usize } else { 1 };
        let encoded = pdf_meta_outline::encode_outlines_response(
            pdf_meta_outline::read_outlines(&path, d, n, v),
        );
        bytes_to_jbytearray(&env, &encoded)
    }));
    res.unwrap_or_else(|_| {
        let encoded = pdf_meta_outline::encode_outlines_response(Err(MetaOutlineOutcome::Error(
            "Native outline read failed.".to_string(),
        )));
        bytes_to_jbytearray(&env, &encoded)
    })
}
