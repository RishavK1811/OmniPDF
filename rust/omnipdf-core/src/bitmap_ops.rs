#![forbid(unsafe_code)]

//! Pure-`std` zero-dependency bitmap alpha bounding-box scanner.
//!
//! Matches `SignatureVaultManager.cropTransparentBounds`:
//! - Strict greater-than predicate: `alpha > alpha_threshold`.
//! - Returns inclusive `[min_x, min_y, max_x, max_y]`, or `None` if empty/transparent/invalid.
//! - Scans inward from top/bottom to locate `min_y..=max_y`, then shrinks `min_x`/`max_x`
//!   only outside the already-discovered horizontal span to skip transparent interiors.

/// Scans strided Android `RGBA_8888` pixel bytes (`[R, G, B, A]`, alpha at byte offset `x * 4 + 3`).
pub fn find_alpha_bounds_rgba(
    bytes: &[u8],
    width: usize,
    height: usize,
    stride: usize,
    alpha_threshold: u8,
) -> Option<[i32; 4]> {
    if width == 0 || height == 0 || width > i32::MAX as usize || height > i32::MAX as usize {
        return None;
    }
    let row_bytes = width.checked_mul(4)?;
    if stride < row_bytes {
        return None;
    }
    let min_required = height
        .checked_sub(1)?
        .checked_mul(stride)?
        .checked_add(row_bytes)?;
    if bytes.len() < min_required {
        return None;
    }

    let mut min_y: Option<usize> = None;
    for y in 0..height {
        let start = y.checked_mul(stride)?;
        let row = bytes.get(start..start.checked_add(row_bytes)?)?;
        if row.chunks_exact(4).any(|px| px[3] > alpha_threshold) {
            min_y = Some(y);
            break;
        }
    }
    let top = min_y?;

    let mut bottom = top;
    for y in (top + 1..height).rev() {
        let start = y.checked_mul(stride)?;
        let row = bytes.get(start..start.checked_add(row_bytes)?)?;
        if row.chunks_exact(4).any(|px| px[3] > alpha_threshold) {
            bottom = y;
            break;
        }
    }

    let seed_start = top.checked_mul(stride)?;
    let seed_row = bytes.get(seed_start..seed_start.checked_add(row_bytes)?)?;
    let mut min_x = width;
    let mut max_x = 0usize;
    for (x, px) in seed_row.chunks_exact(4).enumerate() {
        if px[3] > alpha_threshold {
            min_x = x;
            break;
        }
    }
    for (x, px) in seed_row.chunks_exact(4).enumerate().rev() {
        if px[3] > alpha_threshold {
            max_x = x;
            break;
        }
    }
    if min_x >= width {
        return None;
    }

    for y in (top + 1)..=bottom {
        if min_x == 0 && max_x + 1 == width {
            break;
        }
        let start = y.checked_mul(stride)?;
        let row = bytes.get(start..start.checked_add(row_bytes)?)?;
        if min_x > 0 {
            let left_end = min_x.checked_mul(4)?;
            if let Some(left_slice) = row.get(..left_end) {
                for (x, px) in left_slice.chunks_exact(4).enumerate() {
                    if px[3] > alpha_threshold {
                        min_x = x;
                        break;
                    }
                }
            }
        }
        if max_x + 1 < width {
            let right_start = (max_x + 1).checked_mul(4)?;
            if let Some(right_slice) = row.get(right_start..) {
                for (off, px) in right_slice.chunks_exact(4).enumerate().rev() {
                    if px[3] > alpha_threshold {
                        max_x = max_x + 1 + off;
                        break;
                    }
                }
            }
        }
    }

    Some([min_x as i32, top as i32, max_x as i32, bottom as i32])
}

/// Scans packed `ARGB_8888` `i32` pixels (`alpha = ((p as u32) >> 24) as u8`).
pub fn find_alpha_bounds_argb(
    pixels: &[i32],
    width: usize,
    height: usize,
    alpha_threshold: u8,
) -> Option<[i32; 4]> {
    if width == 0 || height == 0 || width > i32::MAX as usize || height > i32::MAX as usize {
        return None;
    }
    let expected = width.checked_mul(height)?;
    if pixels.len() != expected {
        return None;
    }

    #[inline]
    fn alpha_of(p: i32) -> u8 {
        ((p as u32) >> 24) as u8
    }

    let mut min_y: Option<usize> = None;
    for (y, row) in pixels.chunks_exact(width).enumerate() {
        if row.iter().any(|&p| alpha_of(p) > alpha_threshold) {
            min_y = Some(y);
            break;
        }
    }
    let top = min_y?;

    let mut bottom = top;
    for (y, row) in pixels.chunks_exact(width).enumerate().skip(top + 1).rev() {
        if row.iter().any(|&p| alpha_of(p) > alpha_threshold) {
            bottom = y;
            break;
        }
    }

    let seed_row = pixels.get(top.checked_mul(width)?..top.checked_add(1)?.checked_mul(width)?)?;
    let mut min_x = width;
    let mut max_x = 0usize;
    for (x, &p) in seed_row.iter().enumerate() {
        if alpha_of(p) > alpha_threshold {
            min_x = x;
            break;
        }
    }
    for (x, &p) in seed_row.iter().enumerate().rev() {
        if alpha_of(p) > alpha_threshold {
            max_x = x;
            break;
        }
    }
    if min_x >= width {
        return None;
    }

    for y in (top + 1)..=bottom {
        if min_x == 0 && max_x + 1 == width {
            break;
        }
        let row_start = y.checked_mul(width)?;
        let row = pixels.get(row_start..row_start.checked_add(width)?)?;
        if min_x > 0 {
            if let Some(left_slice) = row.get(..min_x) {
                for (x, &p) in left_slice.iter().enumerate() {
                    if alpha_of(p) > alpha_threshold {
                        min_x = x;
                        break;
                    }
                }
            }
        }
        if max_x + 1 < width {
            if let Some(right_slice) = row.get((max_x + 1)..) {
                for (off, &p) in right_slice.iter().enumerate().rev() {
                    if alpha_of(p) > alpha_threshold {
                        max_x = max_x + 1 + off;
                        break;
                    }
                }
            }
        }
    }

    Some([min_x as i32, top as i32, max_x as i32, bottom as i32])
}

#[cfg(test)]
mod tests {
    use super::*;

    fn rgba_pixel(bytes: &mut [u8], stride: usize, x: usize, y: usize, a: u8) {
        let off = y * stride + x * 4;
        bytes[off] = 10;
        bytes[off + 1] = 20;
        bytes[off + 2] = 30;
        bytes[off + 3] = a;
    }

    fn argb(a: u8) -> i32 {
        (((a as u32) << 24) | 0x00102030) as i32
    }

    #[test]
    fn centered_stroke_matches_rgba_and_argb_with_padding() {
        let w = 120usize;
        let h = 80usize;
        let stride = w * 4 + 24;
        let mut rgba = vec![0xFFu8; h * stride];
        // Clear valid pixel region alpha to 0, leaving garbage 0xFF in row padding bytes.
        for y in 0..h {
            for x in 0..w {
                rgba_pixel(&mut rgba, stride, x, y, 0);
            }
        }
        let mut px = vec![0i32; w * h];

        for y in 15..=60 {
            for x in 20..=95 {
                if (x + y) % 5 == 0 {
                    rgba_pixel(&mut rgba, stride, x, y, 255);
                    px[y * w + x] = argb(255);
                }
            }
        }

        let r_bounds = find_alpha_bounds_rgba(&rgba, w, h, stride, 8);
        let a_bounds = find_alpha_bounds_argb(&px, w, h, 8);
        assert_eq!(r_bounds, a_bounds);
        assert!(r_bounds.is_some());
        // Verify exact match against naive full scan
        let mut exp = [w as i32, h as i32, -1i32, -1i32];
        for y in 0..h {
            for x in 0..w {
                if ((px[y * w + x] as u32) >> 24) as u8 > 8 {
                    exp[0] = exp[0].min(x as i32);
                    exp[1] = exp[1].min(y as i32);
                    exp[2] = exp[2].max(x as i32);
                    exp[3] = exp[3].max(y as i32);
                }
            }
        }
        assert_eq!(r_bounds, Some(exp));
    }

    #[test]
    fn single_pixel_corners_and_single_row_stroke() {
        let w = 64usize;
        let h = 48usize;
        let mut rgba = vec![0u8; w * h * 4];
        let mut px = vec![0i32; w * h];

        // Corner pixels (0,0) and (w-1, h-1)
        rgba_pixel(&mut rgba, w * 4, 0, 0, 9);
        rgba_pixel(&mut rgba, w * 4, w - 1, h - 1, 255);
        px[0] = argb(9);
        px[(h - 1) * w + (w - 1)] = argb(255);
        assert_eq!(find_alpha_bounds_rgba(&rgba, w, h, w * 4, 8), Some([0, 0, 63, 47]));
        assert_eq!(find_alpha_bounds_argb(&px, w, h, 8), Some([0, 0, 63, 47]));

        // Single-row stroke
        rgba.fill(0);
        px.fill(0);
        for x in 10..=25 {
            rgba_pixel(&mut rgba, w * 4, x, 12, 200);
            px[12 * w + x] = argb(200);
        }
        assert_eq!(find_alpha_bounds_rgba(&rgba, w, h, w * 4, 8), Some([10, 12, 25, 12]));
        assert_eq!(find_alpha_bounds_argb(&px, w, h, 8), Some([10, 12, 25, 12]));
    }

    #[test]
    fn transparent_and_threshold_boundary_and_invalid_inputs() {
        let w = 32usize;
        let h = 24usize;
        let mut rgba = vec![0u8; w * h * 4];
        let mut px = vec![0i32; w * h];
        assert_eq!(find_alpha_bounds_rgba(&rgba, w, h, w * 4, 8), None);
        assert_eq!(find_alpha_bounds_argb(&px, w, h, 8), None);

        // Threshold boundary: exact threshold (8) excluded, threshold + 1 (9) included.
        rgba_pixel(&mut rgba, w * 4, 5, 6, 8);
        px[6 * w + 5] = argb(8);
        assert_eq!(find_alpha_bounds_rgba(&rgba, w, h, w * 4, 8), None);
        assert_eq!(find_alpha_bounds_argb(&px, w, h, 8), None);

        rgba_pixel(&mut rgba, w * 4, 15, 16, 9);
        px[16 * w + 15] = argb(9);
        assert_eq!(find_alpha_bounds_rgba(&rgba, w, h, w * 4, 8), Some([15, 16, 15, 16]));
        assert_eq!(find_alpha_bounds_argb(&px, w, h, 8), Some([15, 16, 15, 16]));

        // Zero, overflow, bad stride, truncated buffers -> None with zero panics
        assert_eq!(find_alpha_bounds_rgba(&[], 0, 10, 40, 8), None);
        assert_eq!(find_alpha_bounds_rgba(&rgba, 10, 0, 40, 8), None);
        assert_eq!(find_alpha_bounds_rgba(&rgba, w, h, w * 4 - 4, 8), None);
        assert_eq!(find_alpha_bounds_rgba(&rgba[..10], w, h, w * 4, 8), None);
        assert_eq!(find_alpha_bounds_rgba(&rgba, usize::MAX, 2, usize::MAX, 8), None);
        assert_eq!(find_alpha_bounds_argb(&[], 0, 10, 8), None);
        assert_eq!(find_alpha_bounds_argb(&px[..5], w, h, 8), None);
        assert_eq!(find_alpha_bounds_argb(&px, usize::MAX, 2, 8), None);
    }
}
