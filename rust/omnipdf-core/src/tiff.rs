#![forbid(unsafe_code)]

use std::fmt;
use std::fs::File;
use std::io::{BufWriter, Seek, SeekFrom, Write};
use std::sync::Mutex;

const MAX_PACKBITS_CHUNK: usize = 128;
const SAMPLES_PER_PIXEL_RGB: u32 = 3;
const COMPRESSION_PACKBITS: u32 = 32_773;
const PHOTOMETRIC_RGB: u32 = 2;
const PLANAR_CHUNKY: u32 = 1;
const RESOLUTION_UNIT_INCH: u32 = 2;

const TAG_IMAGE_WIDTH: u16 = 256;
const TAG_IMAGE_LENGTH: u16 = 257;
const TAG_BITS_PER_SAMPLE: u16 = 258;
const TAG_COMPRESSION: u16 = 259;
const TAG_PHOTOMETRIC_INTERPRETATION: u16 = 262;
const TAG_STRIP_OFFSETS: u16 = 273;
const TAG_SAMPLES_PER_PIXEL: u16 = 277;
const TAG_ROWS_PER_STRIP: u16 = 278;
const TAG_STRIP_BYTE_COUNTS: u16 = 279;
const TAG_X_RESOLUTION: u16 = 282;
const TAG_Y_RESOLUTION: u16 = 283;
const TAG_PLANAR_CONFIGURATION: u16 = 284;
const TAG_RESOLUTION_UNIT: u16 = 296;

const TYPE_SHORT: u16 = 3;
const TYPE_LONG: u16 = 4;
const TYPE_RATIONAL: u16 = 5;

const IFD_ENTRY_COUNT: u16 = 13;
const HEADER_SIZE: u64 = 8;

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Error)]
#[uniffi(flat_error)]
pub enum TiffError {
    InvalidDimensions,
    InvalidStripData,
    OffsetOverflow,
    AlreadyFinished,
    IoError { message: String },
}

impl fmt::Display for TiffError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            TiffError::InvalidDimensions => {
                write!(f, "TIFF dimensions must be positive and fit within bounds.")
            }
            TiffError::InvalidStripData => {
                write!(f, "TIFF strip row count or pixel buffer length is invalid.")
            }
            TiffError::OffsetOverflow => {
                write!(f, "TIFF offset exceeds Baseline TIFF 6.0 4 GiB limit.")
            }
            TiffError::AlreadyFinished => {
                write!(f, "TIFF writer has already been finished or aborted.")
            }
            TiffError::IoError { message } => write!(f, "TIFF I/O error: {message}"),
        }
    }
}

impl std::error::Error for TiffError {}

/// Pure Rust TIFF 6.0 §9 PackBits lossless encoder.
///
/// Encodes identical-byte runs (up to 128 bytes) and literal chunks (up to 128 bytes),
/// never emitting the `-128` (`0x80`) no-op control byte. Matches `BaselineTiffEncoder.kt`
/// byte-for-byte.
#[uniffi::export]
pub fn packbits_encode(input: Vec<u8>) -> Vec<u8> {
    let mut out = Vec::with_capacity(input.len());
    packbits_encode_into(&input, &mut out);
    out
}

fn packbits_encode_into(raw: &[u8], out: &mut Vec<u8>) {
    out.clear();
    let length = raw.len();
    if length == 0 {
        return;
    }

    out.reserve(length);
    let mut i = 0usize;

    while let Some(&current) = raw.get(i) {
        // Measure identical-byte run starting at i (max 128).
        let mut run_len = 1usize;
        while run_len < MAX_PACKBITS_CHUNK {
            let next_idx = match i.checked_add(run_len) {
                Some(idx) => idx,
                None => break,
            };
            match raw.get(next_idx) {
                Some(&b) if b == current => run_len += 1,
                _ => break,
            }
        }

        if run_len >= 3 {
            // Replicate run: control byte = (257 - run_len) in unsigned byte.
            let ctrl = 257usize.saturating_sub(run_len) as u8;
            out.push(ctrl);
            out.push(current);
            i = i.saturating_add(run_len);
        } else {
            // Literal sequence until a run of >= 3 identical bytes begins or 128 literals reached.
            let lit_start = i;
            let mut lit_len = 0usize;
            while i < length && lit_len < MAX_PACKBITS_CHUNK {
                if let (Some(&b0), Some(&b1), Some(&b2)) = (
                    raw.get(i),
                    i.checked_add(1).and_then(|idx| raw.get(idx)),
                    i.checked_add(2).and_then(|idx| raw.get(idx)),
                ) {
                    if b0 == b1 && b0 == b2 {
                        break;
                    }
                }
                i = i.saturating_add(1);
                lit_len += 1;
            }
            if lit_len == 0 {
                lit_len = 1;
                i = i.saturating_add(1);
            }
            if let Some(slice) = lit_start
                .checked_add(lit_len)
                .and_then(|end| raw.get(lit_start..end))
            {
                out.push(lit_len.saturating_sub(1) as u8);
                out.extend_from_slice(slice);
            }
        }
    }
}

struct WriterState {
    writer: BufWriter<File>,
    width: u32,
    height: u32,
    dpi: u32,
    rows_per_strip: u32,
    strip_count: u32,
    rows_written: u32,
    pos: u64,
    strip_offsets: Vec<u32>,
    strip_byte_counts: Vec<u32>,
    rgb_scratch: Vec<u8>,
    compressed_scratch: Vec<u8>,
}

impl WriterState {
    fn io_err(err: std::io::Error) -> TiffError {
        TiffError::IoError {
            message: err.to_string(),
        }
    }

    fn checked_u32_offset(offset: u64) -> Result<u32, TiffError> {
        u32::try_from(offset).map_err(|_| TiffError::OffsetOverflow)
    }

    fn open_file(
        output_path: &str,
        width: u32,
        height: u32,
        dpi: u32,
        rows_per_strip: u32,
    ) -> Result<Self, TiffError> {
        if width == 0 || height == 0 || rows_per_strip == 0 {
            return Err(TiffError::InvalidDimensions);
        }

        let safe_dpi = dpi.max(1);
        let strip_count_u64 = (u64::from(height))
            .checked_add(u64::from(rows_per_strip))
            .and_then(|v| v.checked_sub(1))
            .map(|v| v / u64::from(rows_per_strip))
            .ok_or(TiffError::InvalidDimensions)?;
        let strip_count =
            u32::try_from(strip_count_u64).map_err(|_| TiffError::InvalidDimensions)?;

        let max_strip_rows = rows_per_strip.min(height);
        let max_strip_rgb_bytes_u64 = u64::from(max_strip_rows)
            .checked_mul(u64::from(width))
            .and_then(|v| v.checked_mul(u64::from(SAMPLES_PER_PIXEL_RGB)))
            .ok_or(TiffError::InvalidDimensions)?;
        let max_strip_rgb_bytes =
            usize::try_from(max_strip_rgb_bytes_u64).map_err(|_| TiffError::InvalidDimensions)?;
        if max_strip_rgb_bytes == 0 || max_strip_rgb_bytes > i32::MAX as usize {
            return Err(TiffError::InvalidDimensions);
        }

        let file = File::create(output_path).map_err(Self::io_err)?;
        let mut writer = BufWriter::new(file);

        // 1. Reserve 8-byte Little-Endian TIFF header ("II", 42, placeholder IFD offset).
        let [m0, m1] = 42u16.to_le_bytes();
        let header: [u8; 8] = [b'I', b'I', m0, m1, 0, 0, 0, 0];
        writer.write_all(&header).map_err(Self::io_err)?;

        let strip_cap = usize::try_from(strip_count).map_err(|_| TiffError::InvalidDimensions)?;

        Ok(Self {
            writer,
            width,
            height,
            dpi: safe_dpi,
            rows_per_strip,
            strip_count,
            rows_written: 0,
            pos: HEADER_SIZE,
            strip_offsets: Vec::with_capacity(strip_cap),
            strip_byte_counts: Vec::with_capacity(strip_cap),
            rgb_scratch: Vec::with_capacity(max_strip_rgb_bytes),
            compressed_scratch: Vec::with_capacity(max_strip_rgb_bytes),
        })
    }

    fn validate_strip_rows(&self, strip_rows: u32) -> Result<(), TiffError> {
        if strip_rows == 0 {
            return Err(TiffError::InvalidStripData);
        }
        let remaining_rows = self
            .height
            .checked_sub(self.rows_written)
            .ok_or(TiffError::InvalidStripData)?;
        let expected_rows = self.rows_per_strip.min(remaining_rows);
        if strip_rows != expected_rows {
            return Err(TiffError::InvalidStripData);
        }
        Ok(())
    }

    fn write_all_tracked(&mut self, bytes: &[u8]) -> Result<(), TiffError> {
        let next_pos = self
            .pos
            .checked_add(bytes.len() as u64)
            .ok_or(TiffError::OffsetOverflow)?;
        Self::checked_u32_offset(next_pos)?;
        self.writer.write_all(bytes).map_err(Self::io_err)?;
        self.pos = next_pos;
        Ok(())
    }

    fn align_even(&mut self) -> Result<(), TiffError> {
        if (self.pos & 1) != 0 {
            self.write_all_tracked(&[0u8])?;
        }
        Ok(())
    }

    fn write_u16_le(&mut self, value: u16) -> Result<(), TiffError> {
        self.write_all_tracked(&value.to_le_bytes())
    }

    fn write_u32_le(&mut self, value: u32) -> Result<(), TiffError> {
        self.write_all_tracked(&value.to_le_bytes())
    }

    fn write_ifd_entry(
        &mut self,
        tag: u16,
        field_type: u16,
        count: u32,
        value_or_offset: u32,
    ) -> Result<(), TiffError> {
        self.write_u16_le(tag)?;
        self.write_u16_le(field_type)?;
        self.write_u32_le(count)?;
        self.write_u32_le(value_or_offset)
    }

    fn write_compressed_strip_from_rgb(&mut self, rgb_bytes: &[u8], strip_rows: u32) -> Result<(), TiffError> {
        let offset = Self::checked_u32_offset(self.pos)?;
        // Move scratch out temporarily to borrow writer and buffers without extra allocation.
        let mut compressed = std::mem::take(&mut self.compressed_scratch);
        packbits_encode_into(rgb_bytes, &mut compressed);
        let byte_count = Self::checked_u32_offset(compressed.len() as u64)?;
        let write_res = self.write_all_tracked(&compressed);
        self.compressed_scratch = compressed;
        write_res?;

        self.strip_offsets.push(offset);
        self.strip_byte_counts.push(byte_count);
        self.rows_written = self
            .rows_written
            .checked_add(strip_rows)
            .ok_or(TiffError::InvalidStripData)?;
        Ok(())
    }

    fn write_rgb_strip_slice(&mut self, rgb_bytes: &[u8], strip_rows: u32) -> Result<(), TiffError> {
        self.validate_strip_rows(strip_rows)?;
        let expected_bytes = usize::try_from(
            u64::from(self.width)
                .checked_mul(u64::from(strip_rows))
                .and_then(|px| px.checked_mul(u64::from(SAMPLES_PER_PIXEL_RGB)))
                .ok_or(TiffError::InvalidStripData)?,
        )
        .map_err(|_| TiffError::InvalidStripData)?;
        if rgb_bytes.len() != expected_bytes {
            return Err(TiffError::InvalidStripData);
        }
        self.write_compressed_strip_from_rgb(rgb_bytes, strip_rows)
    }

    fn write_argb_native_endian_strip_slice(
        &mut self,
        argb_bytes: &[u8],
        strip_rows: u32,
    ) -> Result<(), TiffError> {
        self.validate_strip_rows(strip_rows)?;
        let expected_bytes = usize::try_from(
            u64::from(self.width)
                .checked_mul(u64::from(strip_rows))
                .and_then(|px| px.checked_mul(4))
                .ok_or(TiffError::InvalidStripData)?,
        )
        .map_err(|_| TiffError::InvalidStripData)?;
        if argb_bytes.len() != expected_bytes {
            return Err(TiffError::InvalidStripData);
        }

        let mut rgb = std::mem::take(&mut self.rgb_scratch);
        rgb.clear();
        for chunk in argb_bytes.chunks_exact(4) {
            if let [b0, b1, b2, b3] = *chunk {
                #[cfg(target_endian = "little")]
                {
                    // Packed Int 0xAARRGGBB in little-endian memory is [B, G, R, A].
                    rgb.push(b2);
                    rgb.push(b1);
                    rgb.push(b0);
                    let _ = b3;
                }
                #[cfg(target_endian = "big")]
                {
                    // Packed Int 0xAARRGGBB in big-endian memory is [A, R, G, B].
                    let _ = b0;
                    rgb.push(b1);
                    rgb.push(b2);
                    rgb.push(b3);
                }
            }
        }
        let res = self.write_compressed_strip_from_rgb(&rgb, strip_rows);
        self.rgb_scratch = rgb;
        res
    }

    fn write_strided_rgba_strip_slice(
        &mut self,
        rgba_bytes: &[u8],
        start_y: u32,
        strip_rows: u32,
        row_bytes: usize,
        stride_bytes: usize,
    ) -> Result<(), TiffError> {
        self.validate_strip_rows(strip_rows)?;
        let mut rgb = std::mem::take(&mut self.rgb_scratch);
        rgb.clear();
        let mut res = Ok(());
        for dy in 0..strip_rows {
            let y = match start_y.checked_add(dy).and_then(|v| usize::try_from(v).ok()) {
                Some(v) => v,
                None => {
                    res = Err(TiffError::InvalidStripData);
                    break;
                }
            };
            let row_start = match y.checked_mul(stride_bytes) {
                Some(v) => v,
                None => {
                    res = Err(TiffError::InvalidStripData);
                    break;
                }
            };
            let row_end = match row_start.checked_add(row_bytes) {
                Some(v) => v,
                None => {
                    res = Err(TiffError::InvalidStripData);
                    break;
                }
            };
            let row_slice = match rgba_bytes.get(row_start..row_end) {
                Some(s) => s,
                None => {
                    res = Err(TiffError::InvalidStripData);
                    break;
                }
            };
            for chunk in row_slice.chunks_exact(4) {
                if let [r, g, b, _a] = *chunk {
                    rgb.push(r);
                    rgb.push(g);
                    rgb.push(b);
                }
            }
        }
        if res.is_ok() {
            res = self.write_compressed_strip_from_rgb(&rgb, strip_rows);
        }
        self.rgb_scratch = rgb;
        res
    }

    fn finalize(mut self) -> Result<(), TiffError> {
        if self.rows_written != self.height {
            return Err(TiffError::InvalidStripData);
        }
        let strip_count_usize =
            usize::try_from(self.strip_count).map_err(|_| TiffError::InvalidDimensions)?;
        if self.strip_offsets.len() != strip_count_usize
            || self.strip_byte_counts.len() != strip_count_usize
        {
            return Err(TiffError::InvalidStripData);
        }

        // 3. Write out-of-line tag values on even byte boundaries per TIFF 6.0.
        self.align_even()?;
        let bits_per_sample_offset = Self::checked_u32_offset(self.pos)?;
        self.write_u16_le(8)?;
        self.write_u16_le(8)?;
        self.write_u16_le(8)?;

        self.align_even()?;
        let x_res_offset = Self::checked_u32_offset(self.pos)?;
        self.write_u32_le(self.dpi)?;
        self.write_u32_le(1)?;

        self.align_even()?;
        let y_res_offset = Self::checked_u32_offset(self.pos)?;
        self.write_u32_le(self.dpi)?;
        self.write_u32_le(1)?;

        let strip_offsets_field_value = if self.strip_count == 1 {
            self.strip_offsets
                .first()
                .copied()
                .ok_or(TiffError::InvalidStripData)?
        } else {
            self.align_even()?;
            let table_offset = Self::checked_u32_offset(self.pos)?;
            let offsets = self.strip_offsets.clone();
            for off in offsets {
                self.write_u32_le(off)?;
            }
            table_offset
        };

        let strip_byte_counts_field_value = if self.strip_count == 1 {
            self.strip_byte_counts
                .first()
                .copied()
                .ok_or(TiffError::InvalidStripData)?
        } else {
            self.align_even()?;
            let table_offset = Self::checked_u32_offset(self.pos)?;
            let counts = self.strip_byte_counts.clone();
            for cnt in counts {
                self.write_u32_le(cnt)?;
            }
            table_offset
        };

        // 4. Write IFD entries in strictly ascending numerical tag ID order (even-aligned).
        self.align_even()?;
        let ifd_offset = Self::checked_u32_offset(self.pos)?;
        self.write_u16_le(IFD_ENTRY_COUNT)?;
        self.write_ifd_entry(TAG_IMAGE_WIDTH, TYPE_LONG, 1, self.width)?;
        self.write_ifd_entry(TAG_IMAGE_LENGTH, TYPE_LONG, 1, self.height)?;
        self.write_ifd_entry(TAG_BITS_PER_SAMPLE, TYPE_SHORT, 3, bits_per_sample_offset)?;
        self.write_ifd_entry(TAG_COMPRESSION, TYPE_SHORT, 1, COMPRESSION_PACKBITS)?;
        self.write_ifd_entry(TAG_PHOTOMETRIC_INTERPRETATION, TYPE_SHORT, 1, PHOTOMETRIC_RGB)?;
        self.write_ifd_entry(
            TAG_STRIP_OFFSETS,
            TYPE_LONG,
            self.strip_count,
            strip_offsets_field_value,
        )?;
        self.write_ifd_entry(TAG_SAMPLES_PER_PIXEL, TYPE_SHORT, 1, SAMPLES_PER_PIXEL_RGB)?;
        self.write_ifd_entry(TAG_ROWS_PER_STRIP, TYPE_LONG, 1, self.rows_per_strip)?;
        self.write_ifd_entry(
            TAG_STRIP_BYTE_COUNTS,
            TYPE_LONG,
            self.strip_count,
            strip_byte_counts_field_value,
        )?;
        self.write_ifd_entry(TAG_X_RESOLUTION, TYPE_RATIONAL, 1, x_res_offset)?;
        self.write_ifd_entry(TAG_Y_RESOLUTION, TYPE_RATIONAL, 1, y_res_offset)?;
        self.write_ifd_entry(TAG_PLANAR_CONFIGURATION, TYPE_SHORT, 1, PLANAR_CHUNKY)?;
        self.write_ifd_entry(TAG_RESOLUTION_UNIT, TYPE_SHORT, 1, RESOLUTION_UNIT_INCH)?;
        // Next IFD offset = 0 (single-page baseline TIFF).
        self.write_u32_le(0)?;

        // 5. Flush, seek to byte 4, patch IFD offset, flush again, and close file handle.
        self.writer.flush().map_err(Self::io_err)?;
        let mut file = self
            .writer
            .into_inner()
            .map_err(|e| TiffError::IoError {
                message: e.into_error().to_string(),
            })?;
        file.seek(SeekFrom::Start(4)).map_err(Self::io_err)?;
        file.write_all(&ifd_offset.to_le_bytes())
            .map_err(Self::io_err)?;
        file.flush().map_err(Self::io_err)?;
        drop(file);
        Ok(())
    }
}

/// Encodes a potentially row-padded `[R, G, B, A]` byte slice (e.g., locked directly via
/// `AndroidBitmap_lockPixels`) strip-by-strip straight to a Baseline TIFF 6.0 PackBits file,
/// keeping only a single strip of RGB and compressed bytes in native scratch memory.
pub fn encode_strided_rgba_slice_to_tiff(
    output_path: &str,
    rgba_bytes: &[u8],
    width: u32,
    height: u32,
    stride_bytes: usize,
    dpi: u32,
    rows_per_strip: u32,
) -> Result<(), TiffError> {
    if width == 0 || height == 0 || dpi == 0 || rows_per_strip == 0 {
        return Err(TiffError::InvalidDimensions);
    }
    let row_bytes = usize::try_from(
        u64::from(width)
            .checked_mul(4)
            .ok_or(TiffError::InvalidDimensions)?,
    )
    .map_err(|_| TiffError::InvalidDimensions)?;
    if stride_bytes < row_bytes {
        return Err(TiffError::InvalidStripData);
    }
    let h_minus_1 = usize::try_from(height.saturating_sub(1))
        .map_err(|_| TiffError::InvalidDimensions)?;
    let min_required = stride_bytes
        .checked_mul(h_minus_1)
        .and_then(|n| n.checked_add(row_bytes))
        .ok_or(TiffError::InvalidStripData)?;
    if rgba_bytes.len() < min_required {
        return Err(TiffError::InvalidStripData);
    }

    let mut state = WriterState::open_file(output_path, width, height, dpi, rows_per_strip)?;
    let mut y = 0u32;
    while y < height {
        let strip_rows = rows_per_strip.min(height.saturating_sub(y));
        state.write_strided_rgba_strip_slice(rgba_bytes, y, strip_rows, row_bytes, stride_bytes)?;
        y = y.saturating_add(strip_rows);
    }
    state.finalize()
}

/// Thread-safe, streaming Little-Endian Baseline TIFF 6.0 RGB PackBits writer.
///
/// Supports both UniFFI (`write_rgb_strip`) and zero-copy JNI `DirectByteBuffer` streaming
/// (`write_argb_native_endian_strip_slice`).
#[derive(uniffi::Object)]
pub struct TiffStreamWriter {
    state: Mutex<Option<WriterState>>,
}

impl TiffStreamWriter {
    pub fn open_native(
        output_path: &str,
        width: u32,
        height: u32,
        dpi: u32,
        rows_per_strip: u32,
    ) -> Result<Self, TiffError> {
        Ok(Self {
            state: Mutex::new(Some(WriterState::open_file(
                output_path,
                width,
                height,
                dpi,
                rows_per_strip,
            )?)),
        })
    }

    pub fn write_argb_native_endian_strip_slice(
        &self,
        argb_bytes: &[u8],
        strip_rows: u32,
    ) -> Result<(), TiffError> {
        let mut guard = self.state.lock().map_err(|_| TiffError::IoError {
            message: "TIFF writer lock poisoned.".to_string(),
        })?;
        let state = guard.as_mut().ok_or(TiffError::AlreadyFinished)?;
        state.write_argb_native_endian_strip_slice(argb_bytes, strip_rows)
    }

    pub fn write_rgb_strip_slice(&self, rgb_bytes: &[u8], strip_rows: u32) -> Result<(), TiffError> {
        let mut guard = self.state.lock().map_err(|_| TiffError::IoError {
            message: "TIFF writer lock poisoned.".to_string(),
        })?;
        let state = guard.as_mut().ok_or(TiffError::AlreadyFinished)?;
        state.write_rgb_strip_slice(rgb_bytes, strip_rows)
    }
}

#[uniffi::export]
impl TiffStreamWriter {
    #[uniffi::constructor]
    pub fn open(
        output_path: String,
        width: u32,
        height: u32,
        dpi: u32,
        rows_per_strip: u32,
    ) -> Result<Self, TiffError> {
        Self::open_native(&output_path, width, height, dpi, rows_per_strip)
    }

    pub fn write_rgb_strip(&self, rgb_bytes: Vec<u8>, strip_rows: u32) -> Result<(), TiffError> {
        self.write_rgb_strip_slice(&rgb_bytes, strip_rows)
    }

    pub fn finish(&self) -> Result<(), TiffError> {
        let mut guard = self.state.lock().map_err(|_| TiffError::IoError {
            message: "TIFF writer lock poisoned.".to_string(),
        })?;
        let state = guard.take().ok_or(TiffError::AlreadyFinished)?;
        state.finalize()
    }

    pub fn abort(&self) {
        if let Ok(mut guard) = self.state.lock() {
            *guard = None;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;
    use std::sync::atomic::{AtomicU64, Ordering};

    static TEST_COUNTER: AtomicU64 = AtomicU64::new(0);

    fn temp_tiff_path(label: &str) -> PathBuf {
        let id = TEST_COUNTER.fetch_add(1, Ordering::Relaxed);
        let pid = std::process::id();
        std::env::temp_dir().join(format!("omnipdf_tiff_test_{label}_{pid}_{id}.tif"))
    }

    fn packbits_decode(encoded: &[u8]) -> Vec<u8> {
        let mut out = Vec::new();
        let mut i = 0;
        while i < encoded.len() {
            let header = encoded[i] as i8;
            i += 1;
            if header >= 0 {
                let count = (header as usize) + 1;
                out.extend_from_slice(&encoded[i..i + count]);
                i += count;
            } else if header > -128 {
                let count = (1 - header as i32) as usize;
                let value = encoded[i];
                i += 1;
                out.extend(std::iter::repeat(value).take(count));
            }
        }
        out
    }

    fn read_u16_le(bytes: &[u8], offset: usize) -> u16 {
        u16::from_le_bytes([bytes[offset], bytes[offset + 1]])
    }

    fn read_u32_le(bytes: &[u8], offset: usize) -> u32 {
        u32::from_le_bytes([
            bytes[offset],
            bytes[offset + 1],
            bytes[offset + 2],
            bytes[offset + 3],
        ])
    }

    #[test]
    fn packbits_empty_and_runs_and_literals_round_trip() {
        assert!(packbits_encode(Vec::new()).is_empty());

        let cases = vec![
            vec![0xFFu8; 350],
            (0..260).map(|i| (i % 127) as u8).collect::<Vec<_>>(),
            (0..200)
                .map(|i| if i % 2 == 0 { 0xAA } else { 0x55 })
                .collect::<Vec<_>>(),
            vec![
                0xFF, 0xFF, 0xFF, 0xFF, 0x10, 0x20, 0x30, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
                0x42, 0x43, 0x42, 0x43, 0xFF, 0xFF,
            ],
            vec![0x7Au8; 128],
            vec![0x7Au8; 129],
            (0..128).map(|i| i as u8).collect::<Vec<_>>(),
            (0..129).map(|i| i as u8).collect::<Vec<_>>(),
        ];

        for raw in cases {
            let encoded = packbits_encode(raw.clone());
            let mut idx = 0;
            while idx < encoded.len() {
                let ctrl = encoded[idx] as i8;
                idx += 1;
                assert_ne!(ctrl, -128, "PackBits must never emit -128");
                idx += if ctrl >= 0 { (ctrl as usize) + 1 } else { 1 };
            }
            assert_eq!(packbits_decode(&encoded), raw);
        }

        assert_eq!(packbits_encode(vec![0x7A; 128]), vec![0x81, 0x7A]);
        assert_eq!(packbits_encode(vec![0x7A; 129]), vec![0x81, 0x7A, 0x00, 0x7A]);
    }

    #[test]
    fn writer_encodes_1x1_image_with_inline_strip_values() {
        let path = temp_tiff_path("1x1");
        let path_str = path.to_string_lossy().to_string();
        let writer = TiffStreamWriter::open(path_str, 1, 1, 300, 64).unwrap();
        writer.write_rgb_strip(vec![0x12, 0x34, 0x56], 1).unwrap();
        writer.finish().unwrap();

        let bytes = std::fs::read(&path).unwrap();
        let _ = std::fs::remove_file(&path);

        assert_eq!(&bytes[0..2], b"II");
        assert_eq!(read_u16_le(&bytes, 2), 42);
        let ifd_offset = read_u32_le(&bytes, 4) as usize;
        assert_eq!(ifd_offset % 2, 0);
        assert_eq!(read_u16_le(&bytes, ifd_offset), 13);

        let strip_off_entry = ifd_offset + 2 + 5 * 12;
        assert_eq!(read_u16_le(&bytes, strip_off_entry), TAG_STRIP_OFFSETS);
        assert_eq!(read_u32_le(&bytes, strip_off_entry + 4), 1);
        assert_eq!(read_u32_le(&bytes, strip_off_entry + 8), 8);

        let strip_cnt_entry = ifd_offset + 2 + 8 * 12;
        assert_eq!(read_u16_le(&bytes, strip_cnt_entry), TAG_STRIP_BYTE_COUNTS);
        assert_eq!(read_u32_le(&bytes, strip_cnt_entry + 4), 1);
        assert_eq!(read_u32_le(&bytes, strip_cnt_entry + 8), 4);
        assert_eq!(&bytes[8..12], &[2, 0x12, 0x34, 0x56]);
    }

    #[test]
    fn writer_aligns_even_offsets_after_odd_length_strips() {
        let path = temp_tiff_path("odd_strip");
        let path_str = path.to_string_lossy().to_string();
        let width = 3u32;
        let height = 65u32;
        let writer = TiffStreamWriter::open(path_str, width, height, 150, 64).unwrap();

        let make_strip = |start_y: u32, rows: u32| -> Vec<u8> {
            let mut rgb = Vec::with_capacity((width * rows * 3) as usize);
            for dy in 0..rows {
                let y = start_y + dy;
                for x in 0..width {
                    let v = (x * 73 + y * 19) & 0xFF;
                    rgb.push(v as u8);
                    rgb.push(((v + 37) & 0xFF) as u8);
                    rgb.push(((v + 91) & 0xFF) as u8);
                }
            }
            rgb
        };

        writer.write_rgb_strip(make_strip(0, 64), 64).unwrap();
        writer.write_rgb_strip(make_strip(64, 1), 1).unwrap();
        writer.finish().unwrap();

        let bytes = std::fs::read(&path).unwrap();
        let _ = std::fs::remove_file(&path);

        let ifd_offset = read_u32_le(&bytes, 4) as usize;
        assert_eq!(ifd_offset % 2, 0);

        for entry_idx in 0..13 {
            let pos = ifd_offset + 2 + entry_idx * 12;
            let tag = read_u16_le(&bytes, pos);
            let val_or_off = read_u32_le(&bytes, pos + 8);
            if matches!(
                tag,
                TAG_BITS_PER_SAMPLE
                    | TAG_STRIP_OFFSETS
                    | TAG_STRIP_BYTE_COUNTS
                    | TAG_X_RESOLUTION
                    | TAG_Y_RESOLUTION
            ) {
                assert_eq!(val_or_off % 2, 0, "tag {tag} offset {val_or_off} must be even");
            }
        }
    }

    #[test]
    fn encode_rgba_slice_and_argb_native_strip_match_rgb_stream_writer_byte_for_byte() {
        let width = 17u32;
        let height = 135u32;
        let dpi = 300u32;
        let rows_per_strip = 64u32;

        let mut rgba = Vec::with_capacity((width * height * 4) as usize);
        let mut argb_ne = Vec::with_capacity((width * height * 4) as usize);
        let mut rgb = Vec::with_capacity((width * height * 3) as usize);
        for y in 0..height {
            for x in 0..width {
                let r = ((x * 23 + y * 11) & 0xFF) as u8;
                let g = ((x * 7 + y * 31) & 0xFF) as u8;
                let b = ((x * 19 + y * 5) & 0xFF) as u8;
                let a = 0xFFu8;
                rgba.extend_from_slice(&[r, g, b, a]);
                let packed = (u32::from(a) << 24)
                    | (u32::from(r) << 16)
                    | (u32::from(g) << 8)
                    | u32::from(b);
                argb_ne.extend_from_slice(&packed.to_ne_bytes());
                rgb.extend_from_slice(&[r, g, b]);
            }
        }

        let path_rgb = temp_tiff_path("parity_rgb");
        let path_rgba = temp_tiff_path("parity_rgba");
        let path_argb = temp_tiff_path("parity_argb");

        let w_rgb = TiffStreamWriter::open_native(
            &path_rgb.to_string_lossy(),
            width,
            height,
            dpi,
            rows_per_strip,
        )
        .unwrap();
        let w_argb = TiffStreamWriter::open_native(
            &path_argb.to_string_lossy(),
            width,
            height,
            dpi,
            rows_per_strip,
        )
        .unwrap();
        let mut y = 0u32;
        while y < height {
            let rows = rows_per_strip.min(height - y);
            let rs = (y * width * 3) as usize;
            let re = ((y + rows) * width * 3) as usize;
            let as_ = (y * width * 4) as usize;
            let ae = ((y + rows) * width * 4) as usize;
            w_rgb.write_rgb_strip_slice(&rgb[rs..re], rows).unwrap();
            w_argb
                .write_argb_native_endian_strip_slice(&argb_ne[as_..ae], rows)
                .unwrap();
            y += rows;
        }
        w_rgb.finish().unwrap();
        w_argb.finish().unwrap();

        let stride_tight = (width * 4) as usize;
        let stride_padded = stride_tight + 16;
        let mut rgba_padded = Vec::with_capacity(stride_padded * (height as usize));
        for y in 0..height as usize {
            let start = y * stride_tight;
            rgba_padded.extend_from_slice(&rgba[start..start + stride_tight]);
            // Fill 16 bytes of row padding with non-zero garbage to verify it is completely ignored.
            rgba_padded.extend(std::iter::repeat(0xA5u8).take(16));
        }

        let path_rgba_padded = temp_tiff_path("parity_rgba_padded");
        encode_strided_rgba_slice_to_tiff(
            &path_rgba.to_string_lossy(),
            &rgba,
            width,
            height,
            stride_tight,
            dpi,
            rows_per_strip,
        )
        .unwrap();
        encode_strided_rgba_slice_to_tiff(
            &path_rgba_padded.to_string_lossy(),
            &rgba_padded,
            width,
            height,
            stride_padded,
            dpi,
            rows_per_strip,
        )
        .unwrap();

        let b_rgb = std::fs::read(&path_rgb).unwrap();
        let b_rgba = std::fs::read(&path_rgba).unwrap();
        let b_rgba_padded = std::fs::read(&path_rgba_padded).unwrap();
        let b_argb = std::fs::read(&path_argb).unwrap();
        let _ = std::fs::remove_file(&path_rgb);
        let _ = std::fs::remove_file(&path_rgba);
        let _ = std::fs::remove_file(&path_rgba_padded);
        let _ = std::fs::remove_file(&path_argb);

        assert_eq!(b_rgb, b_rgba);
        assert_eq!(b_rgb, b_rgba_padded);
        assert_eq!(b_rgb, b_argb);

        // Reject invalid stride (< width * 4), dpi == 0, and truncated slice without panicking.
        let path_err = temp_tiff_path("strided_err");
        assert_eq!(
            encode_strided_rgba_slice_to_tiff(
                &path_err.to_string_lossy(),
                &rgba,
                width,
                height,
                stride_tight - 4,
                dpi,
                rows_per_strip,
            )
            .err(),
            Some(TiffError::InvalidStripData)
        );
        assert_eq!(
            encode_strided_rgba_slice_to_tiff(
                &path_err.to_string_lossy(),
                &rgba[..rgba.len() - 4],
                width,
                height,
                stride_tight,
                dpi,
                rows_per_strip,
            )
            .err(),
            Some(TiffError::InvalidStripData)
        );
        assert_eq!(
            encode_strided_rgba_slice_to_tiff(
                &path_err.to_string_lossy(),
                &rgba,
                width,
                height,
                stride_tight,
                0,
                rows_per_strip,
            )
            .err(),
            Some(TiffError::InvalidDimensions)
        );
        let _ = std::fs::remove_file(&path_err);
    }

    #[test]
    fn writer_validates_dimensions_strip_counts_double_finish_and_abort() {
        let path = temp_tiff_path("errors");
        let path_str = path.to_string_lossy().to_string();

        assert_eq!(
            TiffStreamWriter::open(path_str.clone(), 0, 10, 300, 64).err(),
            Some(TiffError::InvalidDimensions)
        );
        assert_eq!(
            TiffStreamWriter::open(path_str.clone(), 10, 0, 300, 64).err(),
            Some(TiffError::InvalidDimensions)
        );
        assert_eq!(
            TiffStreamWriter::open(path_str.clone(), 10, 10, 300, 0).err(),
            Some(TiffError::InvalidDimensions)
        );

        let writer = TiffStreamWriter::open(path_str.clone(), 2, 3, 300, 2).unwrap();
        assert_eq!(
            writer.write_rgb_strip(vec![0; 6], 1).err(),
            Some(TiffError::InvalidStripData)
        );
        assert_eq!(
            writer.write_rgb_strip(vec![0; 11], 2).err(),
            Some(TiffError::InvalidStripData)
        );
        writer.write_rgb_strip(vec![0; 12], 2).unwrap();
        assert_eq!(writer.finish().err(), Some(TiffError::InvalidStripData));
        assert_eq!(writer.finish().err(), Some(TiffError::AlreadyFinished));

        let abort_writer = TiffStreamWriter::open(path_str.clone(), 2, 2, 150, 64).unwrap();
        abort_writer.abort();
        abort_writer.abort();
        assert_eq!(
            abort_writer.write_rgb_strip(vec![0; 12], 2).err(),
            Some(TiffError::AlreadyFinished)
        );
        assert_eq!(abort_writer.finish().err(), Some(TiffError::AlreadyFinished));
        let _ = std::fs::remove_file(&path);
    }
}
