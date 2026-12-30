#![forbid(unsafe_code)]

//! Pure-`std` offline document edge detector (cache-optimized & SIMD-friendly).
//!
//! Mirrors `DocumentEdgeDetector.kt` exactly:
//! 1. Bounds check & downscale (`<= 320px` live preview, `<= 480px` still capture).
//! 2. Luma extraction from Y-plane bytes, strided Android `RGBA_8888` pixels, or packed `ARGB` ints
//!    using a precomputed `sx_lut` (zero per-pixel integer division).
//! 3. 3x3 Gaussian blur (`[1,2,1; 2,4,2; 1,2,1] / 16`) over `u8` rows using `windows(3)`.
//! 4. Sobel `|Gx| + |Gy|` (`u16`) + 256-bin histogram + adaptive Otsu/noise-floor threshold.
//! 5. Outer border margin suppression (`max(3, min(w, h) / 40)`) when seeding edges so vignette
//!    and frame boundaries never seed fake document borders.
//! 6. Independent candidate generation (no global edge merge):
//!    - Path A: top-5 4-connected dilated edge components (`bbox in 0.08..=0.90`, `< 3` borders).
//!    - Path B: Otsu bright & dark masks with 3x3 morphological close (top-3 each,
//!      `area in 0.10..=0.88`, `< 3` borders, not spanning `>= 92%` W & H).
//! 7. Andrew's monotone-chain convex hull on exact row min/max extrema + 4-gon approximation
//!    (picking whichever of Visvalingam-Whyatt or coordinate ascent achieves the higher score).
//! 8. Strict frame-hugging rejection + 4-side gradient edge-support + inside/outside contrast
//!    scoring + canonical TL/TR/BR/BL ordering.

use std::f64::consts::PI;

const MIN_ANALYSIS_EDGE: usize = 16;
const MIN_ALLOWED_MAX_EDGE: usize = 64;
const MAX_ALLOWED_MAX_EDGE: usize = 640;

const MIN_GRADIENT_MAX: u16 = 24;
const MIN_GRADIENT_THRESHOLD: u16 = 40;
const MIN_LUMA_RANGE: u8 = 25;

const BORDER_MARGIN_MIN: usize = 3;
const BORDER_MARGIN_DIVISOR: usize = 40;

const MIN_QUAD_AREA_FRACTION: f32 = 0.10;
const MAX_QUAD_AREA_FRACTION: f32 = 0.88;
const MIN_PATH_A_BBOX_AREA: f32 = 0.08;
const MAX_PATH_A_BBOX_AREA: f32 = 0.90;
const MAX_PATH_B_SPAN_FRACTION: f32 = 0.92;
const TOP_EDGE_COMPONENTS: usize = 5;
const TOP_REGION_COMPONENTS: usize = 3;

const CORNER_HUG_MARGIN: f32 = 0.025;
const EDGE_HUG_MARGIN: f32 = 0.03;
const EDGE_SUPPORT_SAMPLES: usize = 24;
const EDGE_SUPPORT_WINDOW: i32 = 2;
const MIN_EDGE_SUPPORT_THRESHOLD: f32 = 28.0;
const EDGE_SUPPORT_THRESH_SCALE: f32 = 0.65;
const MIN_SINGLE_EDGE_SUPPORT: f32 = 0.25;
const STRONG_EDGE_SUPPORT: f32 = 0.45;
const MIN_STRONG_EDGES: usize = 3;
const MIN_MEAN_EDGE_SUPPORT: f32 = 0.48;
const HIGH_CONFIDENCE_EDGE_SUPPORT: f32 = 0.68;
const MIN_CONTRAST_DELTA: f32 = 14.0;
const CONTRAST_EDGE_SAMPLES: usize = 12;
const STRONG_PATH_A_SCORE: f32 = 0.72;

const MIN_EDGE_SPAN_NORMALIZED: f32 = 0.15;
const MIN_INTERIOR_ANGLE_DEG: f64 = 45.0;
const MAX_INTERIOR_ANGLE_DEG: f64 = 135.0;
const MAX_HULL_SIMPLIFY_VERTICES: usize = 48;

const BIT_RAW: u8 = 1;
const BIT_DILATED: u8 = 2;

const DX4: [isize; 4] = [1, -1, 0, 0];
const DY4: [isize; 4] = [0, 0, 1, -1];

/// Canonical clockwise screen-space quad: `[tl_x, tl_y, tr_x, tr_y, br_x, br_y, bl_x, bl_y]`.
pub type QuadCoords = [f32; 8];

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
struct IntPoint {
    x: i32,
    y: i32,
}

#[derive(Clone, Copy, Debug, PartialEq)]
struct NormPoint {
    x: f32,
    y: f32,
}

struct CompCandidate {
    rank_score: f32,
    row_min_x: Vec<i32>,
    row_max_x: Vec<i32>,
}

#[inline]
fn border_margin(width: usize, height: usize) -> usize {
    BORDER_MARGIN_MIN.max(width.min(height) / BORDER_MARGIN_DIVISOR)
}

#[inline]
fn compute_target_dims(src_w: usize, src_h: usize, max_analysis_edge: i32) -> Option<(usize, usize)> {
    if src_w < MIN_ANALYSIS_EDGE || src_h < MIN_ANALYSIS_EDGE {
        return None;
    }
    let target_max = max_analysis_edge.clamp(MIN_ALLOWED_MAX_EDGE as i32, MAX_ALLOWED_MAX_EDGE as i32) as usize;
    let longest = src_w.max(src_h);
    let factor = if longest > target_max {
        target_max as f32 / longest as f32
    } else {
        1.0
    };
    let dst_w = ((src_w as f32 * factor).round() as usize).clamp(MIN_ANALYSIS_EDGE, target_max);
    let dst_h = ((src_h as f32 * factor).round() as usize).clamp(MIN_ANALYSIS_EDGE, target_max);
    Some((dst_w, dst_h))
}

#[inline]
fn sample_coord(dst_idx: usize, src_len: usize, dst_len: usize) -> usize {
    let denom = dst_len.saturating_sub(1).max(1) as u64;
    let num = (dst_idx as u64).saturating_mul(src_len.saturating_sub(1) as u64);
    (num / denom) as usize
}

fn build_x_lut(src_w: usize, dst_w: usize, stride_per_px: usize) -> Option<Vec<usize>> {
    let mut lut = Vec::with_capacity(dst_w);
    for dx in 0..dst_w {
        let sx = sample_coord(dx, src_w, dst_w);
        lut.push(sx.checked_mul(stride_per_px)?);
    }
    Some(lut)
}

/// Detects document corners directly from a CameraX Y-plane byte slice without YUV->RGB conversion.
/// Returned normalized coordinates are rotated clockwise by `rotation_degrees` (`0/90/180/270`).
pub fn detect_from_y_plane(
    y_slice: &[u8],
    width: i32,
    height: i32,
    row_stride: i32,
    pixel_stride: i32,
    rotation_degrees: i32,
    max_analysis_edge: i32,
) -> Option<QuadCoords> {
    if width < MIN_ANALYSIS_EDGE as i32 || height < MIN_ANALYSIS_EDGE as i32 {
        return None;
    }
    if row_stride < width || pixel_stride < 1 || y_slice.is_empty() {
        return None;
    }
    let w = width as usize;
    let h = height as usize;
    let r_stride = row_stride as usize;
    let p_stride = pixel_stride as usize;

    let min_required = h
        .checked_sub(1)?
        .checked_mul(r_stride)?
        .checked_add(w.checked_sub(1)?.checked_mul(p_stride)?)?
        .checked_add(1)?;
    if y_slice.len() < min_required {
        return None;
    }

    let (dst_w, dst_h) = compute_target_dims(w, h, max_analysis_edge)?;
    let total = dst_w.checked_mul(dst_h)?;
    let mut luma = vec![0u8; total];
    let mut min_l = 255u8;
    let mut max_l = 0u8;

    let sx_lut = build_x_lut(w, dst_w, p_stride)?;
    for (dy, dst_row) in luma.chunks_exact_mut(dst_w).enumerate() {
        let sy = sample_coord(dy, h, dst_h);
        let row_start = sy.checked_mul(r_stride)?;
        let src_row = y_slice.get(row_start..)?;
        if p_stride == 1 {
            for (dst_px, &sx) in dst_row.iter_mut().zip(sx_lut.iter()) {
                let v = *src_row.get(sx)?;
                *dst_px = v;
                if v < min_l {
                    min_l = v;
                }
                if v > max_l {
                    max_l = v;
                }
            }
        } else {
            for (dst_px, &sx_off) in dst_row.iter_mut().zip(sx_lut.iter()) {
                let v = *src_row.get(sx_off)?;
                *dst_px = v;
                if v < min_l {
                    min_l = v;
                }
                if v > max_l {
                    max_l = v;
                }
            }
        }
    }

    if max_l.saturating_sub(min_l) < MIN_LUMA_RANGE {
        return None;
    }

    let raw = detect_from_luma_u8(&luma, dst_w, dst_h)?;
    rotate_and_order_corners(raw, rotation_degrees, dst_w, dst_h)
}

/// Detects document corners directly from strided Android `RGBA_8888` pixel bytes (`[R, G, B, A]`).
pub fn detect_from_rgba_stride(
    rgba_slice: &[u8],
    width: u32,
    height: u32,
    stride_bytes: usize,
    max_analysis_edge: i32,
) -> Option<QuadCoords> {
    let w = usize::try_from(width).ok()?;
    let h = usize::try_from(height).ok()?;
    if w < MIN_ANALYSIS_EDGE || h < MIN_ANALYSIS_EDGE {
        return None;
    }
    let row_bytes = w.checked_mul(4)?;
    if stride_bytes < row_bytes {
        return None;
    }
    let min_required = h
        .checked_sub(1)?
        .checked_mul(stride_bytes)?
        .checked_add(row_bytes)?;
    if rgba_slice.len() < min_required {
        return None;
    }

    let (dst_w, dst_h) = compute_target_dims(w, h, max_analysis_edge)?;
    let total = dst_w.checked_mul(dst_h)?;
    let mut luma = vec![0u8; total];
    let mut min_l = 255u8;
    let mut max_l = 0u8;
    let sx_lut = build_x_lut(w, dst_w, 4)?;

    for (dy, dst_row) in luma.chunks_exact_mut(dst_w).enumerate() {
        let sy = sample_coord(dy, h, dst_h);
        let row_start = sy.checked_mul(stride_bytes)?;
        let src_row = rgba_slice.get(row_start..row_start.checked_add(row_bytes)?)?;
        for (dst_px, &px_off) in dst_row.iter_mut().zip(sx_lut.iter()) {
            let px = src_row.get(px_off..px_off.checked_add(3)?)?;
            let r = px[0] as u32;
            let g = px[1] as u32;
            let b = px[2] as u32;
            let v = ((77 * r + 150 * g + 29 * b) >> 8) as u8;
            *dst_px = v;
            if v < min_l {
                min_l = v;
            }
            if v > max_l {
                max_l = v;
            }
        }
    }

    if max_l.saturating_sub(min_l) < MIN_LUMA_RANGE {
        return None;
    }

    detect_from_luma_u8(&luma, dst_w, dst_h)
}

/// Detects document corners from packed `ARGB_8888` `i32` pixels (used on host JVM / non-`ARGB_8888`).
pub fn detect_from_argb_pixels(
    pixels: &[i32],
    width: i32,
    height: i32,
    max_analysis_edge: i32,
) -> Option<QuadCoords> {
    if width < MIN_ANALYSIS_EDGE as i32 || height < MIN_ANALYSIS_EDGE as i32 {
        return None;
    }
    let w = width as usize;
    let h = height as usize;
    let expected = w.checked_mul(h)?;
    if pixels.len() != expected {
        return None;
    }

    let (dst_w, dst_h) = compute_target_dims(w, h, max_analysis_edge)?;
    let total = dst_w.checked_mul(dst_h)?;
    let mut luma = vec![0u8; total];
    let mut min_l = 255u8;
    let mut max_l = 0u8;

    if dst_w == w && dst_h == h {
        for (dst_px, &p_i32) in luma.iter_mut().zip(pixels.iter()) {
            let p = p_i32 as u32;
            let r = (p >> 16) & 0xFF;
            let g = (p >> 8) & 0xFF;
            let b = p & 0xFF;
            let v = ((77 * r + 150 * g + 29 * b) >> 8) as u8;
            *dst_px = v;
            if v < min_l {
                min_l = v;
            }
            if v > max_l {
                max_l = v;
            }
        }
    } else {
        let sx_lut = build_x_lut(w, dst_w, 1)?;
        for (dy, dst_row) in luma.chunks_exact_mut(dst_w).enumerate() {
            let sy = sample_coord(dy, h, dst_h);
            let row_start = sy.checked_mul(w)?;
            let src_row = pixels.get(row_start..row_start.checked_add(w)?)?;
            for (dst_px, &sx) in dst_row.iter_mut().zip(sx_lut.iter()) {
                let p = (*src_row.get(sx)?) as u32;
                let r = (p >> 16) & 0xFF;
                let g = (p >> 8) & 0xFF;
                let b = p & 0xFF;
                let v = ((77 * r + 150 * g + 29 * b) >> 8) as u8;
                *dst_px = v;
                if v < min_l {
                    min_l = v;
                }
                if v > max_l {
                    max_l = v;
                }
            }
        }
    }

    if max_l.saturating_sub(min_l) < MIN_LUMA_RANGE {
        return None;
    }

    detect_from_luma_u8(&luma, dst_w, dst_h)
}

/// Core pure edge/region detector operating on row-major grayscale `u8` values (`[0..=255]`).
fn detect_from_luma_u8(luma: &[u8], width: usize, height: usize) -> Option<QuadCoords> {
    if width < MIN_ANALYSIS_EDGE || height < MIN_ANALYSIS_EDGE {
        return None;
    }
    let total = width.checked_mul(height)?;
    if total == 0 || luma.len() != total {
        return None;
    }

    // 1. 3x3 Gaussian blur ([1,2,1; 2,4,2; 1,2,1] / 16)
    let blurred = gaussian_blur_3x3(luma, width, height)?;

    // 2. Sobel gradient magnitude (|Gx| + |Gy|) stored as u16; suppress outer border margin
    //    when building histogram and seeding edges so vignette/frame edges never seed borders.
    let margin = border_margin(width, height);
    let mut mag = vec![0u16; total];
    let mut grad_hist = [0u32; 256];
    let mut max_mag = 0u16;
    let mut seeded_pixels = 0usize;

    for y in 1..height - 1 {
        let r0 = &blurred[(y - 1) * width..y * width];
        let r1 = &blurred[y * width..(y + 1) * width];
        let r2 = &blurred[(y + 1) * width..(y + 2) * width];
        let out_row = &mut mag[y * width + 1..(y + 1) * width - 1];
        let row_in_margin = y >= margin && y < height.saturating_sub(margin);

        for (x_off, (((w0, w1), w2), dst)) in r0
            .windows(3)
            .zip(r1.windows(3))
            .zip(r2.windows(3))
            .zip(out_row.iter_mut())
            .enumerate()
        {
            let p00 = w0[0] as i32;
            let p01 = w0[1] as i32;
            let p02 = w0[2] as i32;
            let p10 = w1[0] as i32;
            let p12 = w1[2] as i32;
            let p20 = w2[0] as i32;
            let p21 = w2[1] as i32;
            let p22 = w2[2] as i32;

            let gx = -p00 + p02 - (p10 << 1) + (p12 << 1) - p20 + p22;
            let gy = -p00 - (p01 << 1) - p02 + p20 + (p21 << 1) + p22;
            let g = (gx.abs() + gy.abs()) as u16;
            *dst = g;
            let x = x_off + 1;
            if row_in_margin && x >= margin && x < width.saturating_sub(margin) {
                if g > max_mag {
                    max_mag = g;
                }
                let bin = (g >> 3).min(255) as usize;
                grad_hist[bin] = grad_hist[bin].saturating_add(1);
                seeded_pixels += 1;
            }
        }
    }
    if max_mag < MIN_GRADIENT_MAX || seeded_pixels == 0 {
        return None;
    }

    let otsu_bin = compute_otsu_threshold(&grad_hist, seeded_pixels);
    let threshold = ((otsu_bin as u16) << 3).max(MIN_GRADIENT_THRESHOLD);

    // 3. Fused threshold + 3x3 morphological dilation into a single bit-packed u8 mask
    //    strictly outside the suppressed outer border margin.
    let mut edge_mask = vec![0u8; total];
    let mut edge_count = 0usize;
    let y_end = height.saturating_sub(margin);
    let x_end = width.saturating_sub(margin);
    for y in margin..y_end {
        let row = y * width;
        let prev = row - width;
        let next = row + width;
        for x in margin..x_end {
            if mag[row + x] >= threshold {
                edge_count += 1;
                edge_mask[row + x] |= BIT_RAW | BIT_DILATED;
                edge_mask[prev + x - 1] |= BIT_DILATED;
                edge_mask[prev + x] |= BIT_DILATED;
                edge_mask[prev + x + 1] |= BIT_DILATED;
                edge_mask[row + x - 1] |= BIT_DILATED;
                edge_mask[row + x + 1] |= BIT_DILATED;
                edge_mask[next + x - 1] |= BIT_DILATED;
                edge_mask[next + x] |= BIT_DILATED;
                edge_mask[next + x + 1] |= BIT_DILATED;
            }
        }
    }
    if edge_count < width.saturating_add(height) {
        return None;
    }

    // 4a. Path A: score top-5 independent edge components (no global merge).
    let mut best = extract_path_a_best(&edge_mask, &mag, threshold, &blurred, width, height, margin);
    if let Some((quad, score)) = best {
        if score >= STRONG_PATH_A_SCORE {
            return Some(quad);
        }
    }

    // 4b. Path B: Otsu bright & dark masks with 3x3 morphological close (top-3 each).
    if let Some((quad_b, score_b)) =
        extract_path_b_best(&blurred, &mag, threshold, width, height)
    {
        if best.map(|(_, s)| score_b > s).unwrap_or(true) {
            best = Some((quad_b, score_b));
        }
    }

    best.map(|(quad, _)| quad)
}

/// Rotates normalized corners clockwise by `rotation_degrees` (`0/90/180/270`) and
/// reorders them canonically as `(topLeft, topRight, bottomRight, bottomLeft)`.
pub fn rotate_and_order_corners(
    corners: QuadCoords,
    rotation_degrees: i32,
    src_width: usize,
    src_height: usize,
) -> Option<QuadCoords> {
    let norm_rot = ((rotation_degrees % 360) + 360) % 360;
    let rot = |x: f32, y: f32| -> NormPoint {
        match norm_rot {
            90 => NormPoint { x: 1.0 - y, y: x },
            180 => NormPoint { x: 1.0 - x, y: 1.0 - y },
            270 => NormPoint { x: y, y: 1.0 - x },
            _ => NormPoint { x, y },
        }
    };
    let pts = [
        rot(corners[0], corners[1]),
        rot(corners[2], corners[3]),
        rot(corners[4], corners[5]),
        rot(corners[6], corners[7]),
    ];
    let (out_w, out_h) = if norm_rot == 90 || norm_rot == 270 {
        (src_height, src_width)
    } else {
        (src_width, src_height)
    };
    order_and_validate_quad(&pts, out_w, out_h)
}

fn gaussian_blur_3x3(src: &[u8], width: usize, height: usize) -> Option<Vec<u8>> {
    let total = width.checked_mul(height)?;
    let mut dst = vec![0u8; total];

    // Interior rows: slice-windowed so LLVM auto-vectorizes cleanly with zero per-pixel checks.
    for y in 1..height - 1 {
        let r0 = &src[(y - 1) * width..y * width];
        let r1 = &src[y * width..(y + 1) * width];
        let r2 = &src[(y + 1) * width..(y + 2) * width];
        let out_row = &mut dst[y * width..(y + 1) * width];

        // Left border pixel (clamped x-1 -> 0)
        out_row[0] = ((r0[0] as u32) * 3
            + (r0[1] as u32)
            + (r1[0] as u32) * 6
            + (r1[1] as u32) * 2
            + (r2[0] as u32) * 3
            + (r2[1] as u32)
            >> 4) as u8;

        for (((w0, w1), w2), d) in r0
            .windows(3)
            .zip(r1.windows(3))
            .zip(r2.windows(3))
            .zip(out_row[1..width - 1].iter_mut())
        {
            let sum = (w0[0] as u32)
                + ((w0[1] as u32) << 1)
                + (w0[2] as u32)
                + ((w1[0] as u32) << 1)
                + ((w1[1] as u32) << 2)
                + ((w1[2] as u32) << 1)
                + (w2[0] as u32)
                + ((w2[1] as u32) << 1)
                + (w2[2] as u32);
            *d = (sum >> 4) as u8;
        }

        // Right border pixel (clamped x+1 -> width-1)
        let last = width - 1;
        out_row[last] = ((r0[last - 1] as u32)
            + (r0[last] as u32) * 3
            + (r1[last - 1] as u32) * 2
            + (r1[last] as u32) * 6
            + (r2[last - 1] as u32)
            + (r2[last] as u32) * 3
            >> 4) as u8;
    }

    // Top and bottom border rows (edge-clamped)
    for y in [0usize, height - 1] {
        let ym = y.saturating_sub(1) * width;
        let y0 = y * width;
        let yp = (y + 1).min(height - 1) * width;
        for x in 0..width {
            let xm = x.saturating_sub(1);
            let xp = (x + 1).min(width - 1);
            let sum = (src[ym + xm] as u32)
                + ((src[ym + x] as u32) << 1)
                + (src[ym + xp] as u32)
                + ((src[y0 + xm] as u32) << 1)
                + ((src[y0 + x] as u32) << 2)
                + ((src[y0 + xp] as u32) << 1)
                + (src[yp + xm] as u32)
                + ((src[yp + x] as u32) << 1)
                + (src[yp + xp] as u32);
            dst[y0 + x] = (sum >> 4) as u8;
        }
    }

    Some(dst)
}

fn compute_otsu_threshold(hist: &[u32; 256], total: usize) -> i32 {
    if total == 0 {
        return 0;
    }
    let mut sum_all = 0.0f64;
    for (i, &count) in hist.iter().enumerate() {
        sum_all += (i as f64) * (count as f64);
    }

    let mut sum_b = 0.0f64;
    let mut w_b = 0usize;
    let mut max_var = -1.0f64;
    let mut best_t = 0i32;

    for (t, &count_u32) in hist.iter().enumerate() {
        let count = count_u32 as usize;
        w_b = w_b.saturating_add(count);
        if w_b == 0 {
            continue;
        }
        let w_f = match total.checked_sub(w_b) {
            Some(v) if v > 0 => v,
            _ => break,
        };
        sum_b += (t as f64) * (count as f64);
        let m_b = sum_b / (w_b as f64);
        let m_f = (sum_all - sum_b) / (w_f as f64);
        let diff = m_b - m_f;
        let between = (w_b as f64) * (w_f as f64) * diff * diff;
        if between > max_var {
            max_var = between;
            best_t = t as i32;
        }
    }
    best_t
}

/// Path A: single-pass connected-component BFS over the bit-packed `edge_mask`.
/// Independently keeps the top-5 components (`bbox in 0.08..=0.90`, touching `< 3` outer frame
/// borders) and picks the highest `score_quad_candidate` result (no global edge merge).
fn extract_path_a_best(
    edge_mask: &[u8],
    grad_mag: &[u16],
    grad_thresh: u16,
    luma: &[u8],
    width: usize,
    height: usize,
    margin: usize,
) -> Option<(QuadCoords, f32)> {
    let size = width.checked_mul(height)?;
    let mut visited = vec![false; size];
    let mut queue = Vec::with_capacity(size.min(4096));
    let frame_area = (width as f32) * (height as f32);
    let w_i32 = width as i32;
    let right_border = width.saturating_sub(1).saturating_sub(margin);
    let bottom_border = height.saturating_sub(1).saturating_sub(margin);

    let mut top5: Vec<CompCandidate> = Vec::with_capacity(TOP_EDGE_COMPONENTS + 1);
    let mut comp_min_x = vec![w_i32; height];
    let mut comp_max_x = vec![-1i32; height];

    for start in 0..size {
        if (edge_mask[start] & BIT_DILATED) == 0 || visited[start] {
            continue;
        }
        visited[start] = true;
        queue.clear();
        queue.push(start);
        let mut head = 0usize;
        let mut min_x = width;
        let mut max_x = 0usize;
        let mut min_y = height;
        let mut max_y = 0usize;
        let mut raw_count = 0usize;
        let mut t_top = false;
        let mut t_bot = false;
        let mut t_left = false;
        let mut t_right = false;

        while head < queue.len() {
            let idx = queue[head];
            head += 1;
            let y = idx / width;
            let x = idx - y * width;
            if (edge_mask[idx] & BIT_RAW) != 0 {
                raw_count += 1;
                let xi = x as i32;
                if xi < comp_min_x[y] {
                    comp_min_x[y] = xi;
                }
                if xi > comp_max_x[y] {
                    comp_max_x[y] = xi;
                }
                if y <= margin {
                    t_top = true;
                }
                if y >= bottom_border {
                    t_bot = true;
                }
                if x <= margin {
                    t_left = true;
                }
                if x >= right_border {
                    t_right = true;
                }
            }
            if x < min_x {
                min_x = x;
            }
            if x > max_x {
                max_x = x;
            }
            if y < min_y {
                min_y = y;
            }
            if y > max_y {
                max_y = y;
            }

            if x + 1 < width {
                let n = idx + 1;
                if (edge_mask[n] & BIT_DILATED) != 0 && !visited[n] {
                    visited[n] = true;
                    queue.push(n);
                }
            }
            if x > 0 {
                let n = idx - 1;
                if (edge_mask[n] & BIT_DILATED) != 0 && !visited[n] {
                    visited[n] = true;
                    queue.push(n);
                }
            }
            if y + 1 < height {
                let n = idx + width;
                if (edge_mask[n] & BIT_DILATED) != 0 && !visited[n] {
                    visited[n] = true;
                    queue.push(n);
                }
            }
            if y > 0 {
                let n = idx - width;
                if (edge_mask[n] & BIT_DILATED) != 0 && !visited[n] {
                    visited[n] = true;
                    queue.push(n);
                }
            }
        }

        let border_touches =
            (t_top as u8) + (t_bot as u8) + (t_left as u8) + (t_right as u8);
        let bbox_area =
            (((max_x - min_x + 1) as f32) * ((max_y - min_y + 1) as f32)) / frame_area;
        if raw_count >= 24
            && border_touches < 3
            && bbox_area >= MIN_PATH_A_BBOX_AREA
            && bbox_area <= MAX_PATH_A_BBOX_AREA
        {
            let rank_score = (raw_count as f32) * bbox_area.sqrt();
            let dominates_worst = top5.len() < TOP_EDGE_COMPONENTS
                || top5.last().map(|c| rank_score > c.rank_score).unwrap_or(true);
            if dominates_worst {
                top5.push(CompCandidate {
                    rank_score,
                    row_min_x: comp_min_x.clone(),
                    row_max_x: comp_max_x.clone(),
                });
                top5.sort_by(|a, b| b.rank_score.total_cmp(&a.rank_score));
                top5.truncate(TOP_EDGE_COMPONENTS);
            }
        }

        for y in min_y..=max_y {
            comp_min_x[y] = w_i32;
            comp_max_x[y] = -1;
        }
    }

    let mut best: Option<(QuadCoords, f32)> = None;
    for comp in &top5 {
        let hull = convex_hull_from_row_extrema(&comp.row_min_x, &comp.row_max_x, width, height);
        if let Some((quad, score)) =
            fit_and_score_quad(&hull, grad_mag, grad_thresh, luma, width, height)
        {
            if best.map(|(_, s)| score > s).unwrap_or(true) {
                best = Some((quad, score));
            }
        }
    }
    best
}

fn morphological_close_3x3(mask: &[bool], width: usize, height: usize) -> Option<Vec<bool>> {
    let size = width.checked_mul(height)?;
    if mask.len() != size {
        return None;
    }
    let mut dilated = vec![false; size];
    for y in 0..height {
        let row = y * width;
        let y0 = y.saturating_sub(1);
        let y1 = (y + 1).min(height - 1);
        for x in 0..width {
            if mask[row + x] {
                let x0 = x.saturating_sub(1);
                let x1 = (x + 1).min(width - 1);
                for ny in y0..=y1 {
                    let nrow = ny * width;
                    for nx in x0..=x1 {
                        dilated[nrow + nx] = true;
                    }
                }
            }
        }
    }

    // Standard false-padded 3x3 erosion keeps interior closed while keeping outer 1px clean.
    let mut closed = vec![false; size];
    for y in 1..height - 1 {
        let prev = (y - 1) * width;
        let row = y * width;
        let next = (y + 1) * width;
        for x in 1..width - 1 {
            closed[row + x] = dilated[prev + x - 1]
                && dilated[prev + x]
                && dilated[prev + x + 1]
                && dilated[row + x - 1]
                && dilated[row + x]
                && dilated[row + x + 1]
                && dilated[next + x - 1]
                && dilated[next + x]
                && dilated[next + x + 1];
        }
    }
    Some(closed)
}

/// Path B: Otsu luma segmentation (bright foreground and dark foreground) with 3x3 morphological
/// close so thin dark text lines inside a white page don't split the region. Evaluates top-3
/// qualifying regions (`area in 0.10..=0.88`, `< 3` borders, not `>= 92%` W & H) per polarity.
fn extract_path_b_best(
    blurred: &[u8],
    grad_mag: &[u16],
    grad_thresh: u16,
    width: usize,
    height: usize,
) -> Option<(QuadCoords, f32)> {
    let mut hist = [0u32; 256];
    for &v in blurred {
        hist[v as usize] = hist[v as usize].saturating_add(1);
    }
    let otsu = compute_otsu_threshold(&hist, blurred.len()).clamp(0, 255) as u8;

    let bright_raw: Vec<bool> = blurred.iter().map(|&v| v >= otsu).collect();
    let dark_raw: Vec<bool> = blurred.iter().map(|&v| v < otsu).collect();

    let mut best: Option<(QuadCoords, f32)> = None;
    for raw_mask in [&bright_raw, &dark_raw] {
        let closed = morphological_close_3x3(raw_mask, width, height)?;
        if let Some((quad, score)) =
            score_top_regions(&closed, grad_mag, grad_thresh, blurred, width, height)
        {
            if best.map(|(_, s)| score > s).unwrap_or(true) {
                best = Some((quad, score));
            }
        }
    }
    best
}

fn score_top_regions(
    mask: &[bool],
    grad_mag: &[u16],
    grad_thresh: u16,
    luma: &[u8],
    width: usize,
    height: usize,
) -> Option<(QuadCoords, f32)> {
    let size = width.checked_mul(height)?;
    let mut visited = vec![false; size];
    let mut queue = Vec::with_capacity(size.min(4096));
    let frame_area = (width as f32) * (height as f32);
    let min_area_px = (frame_area * MIN_QUAD_AREA_FRACTION) as usize;
    let max_area_px = (frame_area * MAX_QUAD_AREA_FRACTION) as usize;
    let max_span_w = (width as f32) * MAX_PATH_B_SPAN_FRACTION;
    let max_span_h = (height as f32) * MAX_PATH_B_SPAN_FRACTION;
    let w_i32 = width as i32;

    let mut top3: Vec<CompCandidate> = Vec::with_capacity(TOP_REGION_COMPONENTS + 1);
    let mut comp_min_x = vec![w_i32; height];
    let mut comp_max_x = vec![-1i32; height];

    for start in 0..size {
        if !mask[start] || visited[start] {
            continue;
        }
        visited[start] = true;
        queue.clear();
        queue.push(start);
        let mut head = 0usize;
        let mut min_x = width;
        let mut max_x = 0usize;
        let mut min_y = height;
        let mut max_y = 0usize;
        let mut t_top = false;
        let mut t_bot = false;
        let mut t_left = false;
        let mut t_right = false;

        while head < queue.len() {
            let idx = queue[head];
            head += 1;
            let y = idx / width;
            let x = idx - y * width;
            let xi = x as i32;
            if xi < comp_min_x[y] {
                comp_min_x[y] = xi;
            }
            if xi > comp_max_x[y] {
                comp_max_x[y] = xi;
            }
            if x < min_x {
                min_x = x;
            }
            if x > max_x {
                max_x = x;
            }
            if y < min_y {
                min_y = y;
            }
            if y > max_y {
                max_y = y;
            }
            // Erosion leaves the outer 1px ring false, so border touch checks index <= 1 / >= dim - 2.
            if y <= 1 {
                t_top = true;
            }
            if y >= height.saturating_sub(2) {
                t_bot = true;
            }
            if x <= 1 {
                t_left = true;
            }
            if x >= width.saturating_sub(2) {
                t_right = true;
            }

            for d in 0..4 {
                let nx = x as isize + DX4[d];
                let ny = y as isize + DY4[d];
                if nx >= 0 && ny >= 0 && (nx as usize) < width && (ny as usize) < height {
                    let n_idx = (ny as usize) * width + (nx as usize);
                    if mask[n_idx] && !visited[n_idx] {
                        visited[n_idx] = true;
                        queue.push(n_idx);
                    }
                }
            }
        }

        let border_touches =
            (t_top as u8) + (t_bot as u8) + (t_left as u8) + (t_right as u8);
        let span_w = (max_x - min_x + 1) as f32;
        let span_h = (max_y - min_y + 1) as f32;
        let spans_full_frame = span_w >= max_span_w && span_h >= max_span_h;
        let count = queue.len();

        if count >= min_area_px
            && count <= max_area_px
            && border_touches < 3
            && !spans_full_frame
        {
            let rank_score = count as f32;
            let dominates_worst = top3.len() < TOP_REGION_COMPONENTS
                || top3.last().map(|c| rank_score > c.rank_score).unwrap_or(true);
            if dominates_worst {
                top3.push(CompCandidate {
                    rank_score,
                    row_min_x: comp_min_x.clone(),
                    row_max_x: comp_max_x.clone(),
                });
                top3.sort_by(|a, b| b.rank_score.total_cmp(&a.rank_score));
                top3.truncate(TOP_REGION_COMPONENTS);
            }
        }

        for y in min_y..=max_y {
            comp_min_x[y] = w_i32;
            comp_max_x[y] = -1;
        }
    }

    let mut best: Option<(QuadCoords, f32)> = None;
    for comp in &top3 {
        let hull = convex_hull_from_row_extrema(&comp.row_min_x, &comp.row_max_x, width, height);
        if let Some((quad, score)) =
            fit_and_score_quad(&hull, grad_mag, grad_thresh, luma, width, height)
        {
            if best.map(|(_, s)| score > s).unwrap_or(true) {
                best = Some((quad, score));
            }
        }
    }
    best
}

fn convex_hull_from_row_extrema(
    row_min_x: &[i32],
    row_max_x: &[i32],
    width: usize,
    height: usize,
) -> Vec<IntPoint> {
    let w_i32 = width as i32;
    let mut pts = Vec::with_capacity(height.saturating_mul(2));
    for y in 0..height {
        let min_x = row_min_x.get(y).copied().unwrap_or(w_i32);
        let max_x = row_max_x.get(y).copied().unwrap_or(-1);
        if max_x >= min_x && min_x >= 0 && min_x < w_i32 && max_x >= 0 && max_x < w_i32 {
            let yi = y as i32;
            pts.push(IntPoint { x: min_x, y: yi });
            if max_x != min_x {
                pts.push(IntPoint { x: max_x, y: yi });
            }
        }
    }
    if pts.len() < 4 {
        return Vec::new();
    }

    pts.sort_unstable_by_key(|p| (p.x, p.y));

    let mut lower: Vec<IntPoint> = Vec::with_capacity(pts.len());
    for &p in &pts {
        while lower.len() >= 2 {
            let a = lower[lower.len() - 2];
            let b = lower[lower.len() - 1];
            if cross_i64(a, b, p) <= 0 {
                lower.pop();
            } else {
                break;
            }
        }
        lower.push(p);
    }

    let mut upper: Vec<IntPoint> = Vec::with_capacity(pts.len());
    for &p in pts.iter().rev() {
        while upper.len() >= 2 {
            let a = upper[upper.len() - 2];
            let b = upper[upper.len() - 1];
            if cross_i64(a, b, p) <= 0 {
                upper.pop();
            } else {
                break;
            }
        }
        upper.push(p);
    }

    lower.pop();
    upper.pop();
    lower.extend(upper);
    lower
}

#[inline]
fn cross_i64(a: IntPoint, b: IntPoint, c: IntPoint) -> i64 {
    let bx = (b.x - a.x) as i64;
    let by = (b.y - a.y) as i64;
    let cx = (c.x - a.x) as i64;
    let cy = (c.y - a.y) as i64;
    bx.saturating_mul(cy).saturating_sub(by.saturating_mul(cx))
}

#[inline]
fn triangle_area2(a: IntPoint, b: IntPoint, c: IntPoint) -> i64 {
    cross_i64(a, b, c).saturating_abs()
}

#[inline]
fn quad_area2(a: IntPoint, b: IntPoint, c: IntPoint, d: IntPoint) -> i64 {
    let s1 = (a.x as i64) * (b.y as i64) - (b.x as i64) * (a.y as i64);
    let s2 = (b.x as i64) * (c.y as i64) - (c.x as i64) * (b.y as i64);
    let s3 = (c.x as i64) * (d.y as i64) - (d.x as i64) * (c.y as i64);
    let s4 = (d.x as i64) * (a.y as i64) - (a.x as i64) * (d.y as i64);
    s1.saturating_add(s2)
        .saturating_add(s3)
        .saturating_add(s4)
        .saturating_abs()
}

fn fit_and_score_quad(
    hull: &[IntPoint],
    grad_mag: &[u16],
    grad_thresh: u16,
    luma: &[u8],
    width: usize,
    height: usize,
) -> Option<(QuadCoords, f32)> {
    if hull.len() < 4 {
        return None;
    }

    let working_owned;
    let working: &[IntPoint] = if hull.len() > MAX_HULL_SIMPLIFY_VERTICES {
        working_owned = simplify_by_min_area(hull, MAX_HULL_SIMPLIFY_VERTICES);
        &working_owned
    } else {
        hull
    };

    let w_denom = width.saturating_sub(1).max(1) as f32;
    let h_denom = height.saturating_sub(1).max(1) as f32;
    let eval = |pts: [IntPoint; 4]| -> Option<(QuadCoords, f32)> {
        let normalized = [
            NormPoint {
                x: (pts[0].x as f32 / w_denom).clamp(0.0, 1.0),
                y: (pts[0].y as f32 / h_denom).clamp(0.0, 1.0),
            },
            NormPoint {
                x: (pts[1].x as f32 / w_denom).clamp(0.0, 1.0),
                y: (pts[1].y as f32 / h_denom).clamp(0.0, 1.0),
            },
            NormPoint {
                x: (pts[2].x as f32 / w_denom).clamp(0.0, 1.0),
                y: (pts[2].y as f32 / h_denom).clamp(0.0, 1.0),
            },
            NormPoint {
                x: (pts[3].x as f32 / w_denom).clamp(0.0, 1.0),
                y: (pts[3].y as f32 / h_denom).clamp(0.0, 1.0),
            },
        ];
        let ordered = order_and_validate_quad(&normalized, width, height)?;
        let score = score_quad_candidate(&ordered, grad_mag, grad_thresh, luma, width, height)?;
        Some((ordered, score))
    };

    let vw_quad = simplify_by_min_area(working, 4);
    let asc_quad = max_area_quad_coordinate_ascent(working);

    let vw_res = if vw_quad.len() == 4 {
        eval([
            *vw_quad.first()?,
            *vw_quad.get(1)?,
            *vw_quad.get(2)?,
            *vw_quad.get(3)?,
        ])
    } else {
        None
    };
    let asc_res = asc_quad.and_then(eval);

    match (vw_res, asc_res) {
        (Some(v), Some(a)) => {
            if a.1 >= v.1 {
                Some(a)
            } else {
                Some(v)
            }
        }
        (Some(v), None) => Some(v),
        (None, Some(a)) => Some(a),
        (None, None) => None,
    }
}

/// Validates frame-hugging bounds, 4-side Sobel gradient edge support, and inside-vs-outside
/// luma contrast, returning a composite quality score (`> 0`) or `None` if rejected.
fn score_quad_candidate(
    quad: &QuadCoords,
    grad_mag: &[u16],
    grad_thresh: u16,
    luma: &[u8],
    width: usize,
    height: usize,
) -> Option<f32> {
    let total = width.checked_mul(height)?;
    if width < MIN_ANALYSIS_EDGE || height < MIN_ANALYSIS_EDGE || grad_mag.len() != total || luma.len() != total {
        return None;
    }

    let pts = [
        NormPoint { x: quad[0], y: quad[1] },
        NormPoint { x: quad[2], y: quad[3] },
        NormPoint { x: quad[4], y: quad[5] },
        NormPoint { x: quad[6], y: quad[7] },
    ];

    // Strict frame-hugging rejection: >= 3 corners near border, or >= 2 full edges hugging borders.
    let mut hugging_corners = 0usize;
    for p in &pts {
        if p.x <= CORNER_HUG_MARGIN
            || p.x >= 1.0 - CORNER_HUG_MARGIN
            || p.y <= CORNER_HUG_MARGIN
            || p.y >= 1.0 - CORNER_HUG_MARGIN
        {
            hugging_corners += 1;
        }
    }
    if hugging_corners >= 3 {
        return None;
    }

    let mut hugging_edges = 0usize;
    for i in 0..4 {
        let a = pts[i];
        let b = pts[(i + 1) % 4];
        let same_left = a.x <= EDGE_HUG_MARGIN && b.x <= EDGE_HUG_MARGIN;
        let same_right = a.x >= 1.0 - EDGE_HUG_MARGIN && b.x >= 1.0 - EDGE_HUG_MARGIN;
        let same_top = a.y <= EDGE_HUG_MARGIN && b.y <= EDGE_HUG_MARGIN;
        let same_bottom = a.y >= 1.0 - EDGE_HUG_MARGIN && b.y >= 1.0 - EDGE_HUG_MARGIN;
        if same_left || same_right || same_top || same_bottom {
            hugging_edges += 1;
        }
    }
    if hugging_edges >= 2 {
        return None;
    }

    let w_denom = width.saturating_sub(1).max(1) as f32;
    let h_denom = height.saturating_sub(1).max(1) as f32;
    let max_x_i = (width - 1) as i32;
    let max_y_i = (height - 1) as i32;
    let support_thresh = ((grad_thresh as f32) * EDGE_SUPPORT_THRESH_SCALE).max(MIN_EDGE_SUPPORT_THRESHOLD);

    let mut edge_supports = [0.0f32; 4];
    let mut in_sum = 0.0f32;
    let mut in_count = 0usize;
    let mut out_sum = 0.0f32;
    let mut out_count = 0usize;

    for i in 0..4 {
        let a = pts[i];
        let b = pts[(i + 1) % 4];
        let ax = a.x * w_denom;
        let ay = a.y * h_denom;
        let bx = b.x * w_denom;
        let by = b.y * h_denom;
        let dx = bx - ax;
        let dy = by - ay;
        let len = dx.hypot(dy);
        if !len.is_finite() || len < 1.0 {
            return None;
        }
        // Outward unit normal for clockwise screen-space polygon (+y downward).
        let nx = dy / len;
        let ny = -dx / len;

        let mut hits = 0usize;
        let denom_s = (EDGE_SUPPORT_SAMPLES.saturating_sub(1)).max(1) as f32;
        for s in 0..EDGE_SUPPORT_SAMPLES {
            let t = 0.10 + 0.80 * (s as f32 / denom_s);
            let px = ax + dx * t;
            let py = ay + dy * t;
            let mut found = false;
            for d in -EDGE_SUPPORT_WINDOW..=EDGE_SUPPORT_WINDOW {
                let df = d as f32;
                let sx = (px + nx * df).round() as i32;
                let sy = (py + ny * df).round() as i32;
                if sx >= 0 && sx <= max_x_i && sy >= 0 && sy <= max_y_i {
                    let idx = (sy as usize) * width + (sx as usize);
                    if let Some(&g) = grad_mag.get(idx) {
                        if (g as f32) >= support_thresh {
                            found = true;
                            break;
                        }
                    }
                }
            }
            if found {
                hits += 1;
            }
        }
        edge_supports[i] = hits as f32 / EDGE_SUPPORT_SAMPLES as f32;

        // Contrast sampling: interior (4, 6 px inward) vs exterior (4, 6, 8 px outward, clamped).
        let denom_c = (CONTRAST_EDGE_SAMPLES.saturating_sub(1)).max(1) as f32;
        for s in 0..CONTRAST_EDGE_SAMPLES {
            let t = 0.15 + 0.70 * (s as f32 / denom_c);
            let px = ax + dx * t;
            let py = ay + dy * t;
            for d in [4.0f32, 6.0f32] {
                let ix = ((px - nx * d).round() as i32).clamp(0, max_x_i) as usize;
                let iy = ((py - ny * d).round() as i32).clamp(0, max_y_i) as usize;
                if let Some(&v) = luma.get(iy * width + ix) {
                    in_sum += v as f32;
                    in_count += 1;
                }
            }
            for d in [4.0f32, 6.0f32, 8.0f32] {
                let ox = ((px + nx * d).round() as i32).clamp(0, max_x_i) as usize;
                let oy = ((py + ny * d).round() as i32).clamp(0, max_y_i) as usize;
                if let Some(&v) = luma.get(oy * width + ox) {
                    out_sum += v as f32;
                    out_count += 1;
                }
            }
        }
    }

    let min_support = edge_supports[0]
        .min(edge_supports[1])
        .min(edge_supports[2])
        .min(edge_supports[3]);
    let strong_edges = edge_supports
        .iter()
        .filter(|&&s| s >= STRONG_EDGE_SUPPORT)
        .count();
    let mean_support =
        (edge_supports[0] + edge_supports[1] + edge_supports[2] + edge_supports[3]) * 0.25;

    if min_support < MIN_SINGLE_EDGE_SUPPORT
        || strong_edges < MIN_STRONG_EDGES
        || mean_support < MIN_MEAN_EDGE_SUPPORT
    {
        return None;
    }

    if in_count == 0 || out_count == 0 {
        return None;
    }
    let contrast = ((in_sum / in_count as f32) - (out_sum / out_count as f32)).abs();
    if contrast < MIN_CONTRAST_DELTA && mean_support < HIGH_CONFIDENCE_EDGE_SUPPORT {
        return None;
    }

    let contrast_factor = (contrast / 48.0).clamp(0.45, 1.35);

    let wf = width as f64;
    let hf = height as f64;
    let mut angle_err_sum = 0.0f64;
    for i in 0..4 {
        let prev = pts[(i + 3) % 4];
        let curr = pts[i];
        let next = pts[(i + 1) % 4];
        let ux = (prev.x - curr.x) as f64 * wf;
        let uy = (prev.y - curr.y) as f64 * hf;
        let vx = (next.x - curr.x) as f64 * wf;
        let vy = (next.y - curr.y) as f64 * hf;
        let denom = ux.hypot(uy) * vx.hypot(vy);
        if denom <= 1e-6 {
            return None;
        }
        let deg = ((ux * vx + uy * vy) / denom).clamp(-1.0, 1.0).acos() * (180.0 / PI);
        angle_err_sum += (deg - 90.0).abs();
    }
    let avg_angle_err = (angle_err_sum * 0.25) as f32;
    let rectangularity_factor = (1.0 - (avg_angle_err / 90.0) * 0.5).clamp(0.5, 1.0);

    let score = mean_support * (0.6 + 0.4 * min_support) * contrast_factor * rectangularity_factor;
    if score.is_finite() && score > 0.0 {
        Some(score)
    } else {
        None
    }
}

fn simplify_by_min_area(hull: &[IntPoint], target_vertices: usize) -> Vec<IntPoint> {
    if hull.len() <= target_vertices {
        return hull.to_vec();
    }
    let mut poly = hull.to_vec();
    while poly.len() > target_vertices {
        let n = poly.len();
        let mut min_idx = 0usize;
        let mut min_area = i64::MAX;
        for i in 0..n {
            let a = poly[(i + n - 1) % n];
            let b = poly[i];
            let c = poly[(i + 1) % n];
            let area = triangle_area2(a, b, c);
            if area < min_area {
                min_area = area;
                min_idx = i;
            }
        }
        poly.remove(min_idx);
    }
    poly
}

fn max_area_quad_coordinate_ascent(hull: &[IntPoint]) -> Option<[IntPoint; 4]> {
    let n = hull.len();
    if n < 4 {
        return None;
    }
    if n == 4 {
        return Some([hull[0], hull[1], hull[2], hull[3]]);
    }

    let i0 = hull.iter().enumerate().min_by_key(|(_, p)| p.x + p.y)?.0;
    let i1 = hull.iter().enumerate().max_by_key(|(_, p)| p.x - p.y)?.0;
    let i2 = hull.iter().enumerate().max_by_key(|(_, p)| p.x + p.y)?.0;
    let i3 = hull.iter().enumerate().min_by_key(|(_, p)| p.x - p.y)?.0;

    let mut seeds = vec![i0, i1, i2, i3];
    seeds.sort_unstable();
    seeds.dedup();

    let mut idx = if seeds.len() == 4 {
        [seeds[0], seeds[1], seeds[2], seeds[3]]
    } else {
        [0, n / 4, n / 2, (3 * n) / 4]
    };

    let mut best_area = quad_area2(
        *hull.get(idx[0])?,
        *hull.get(idx[1])?,
        *hull.get(idx[2])?,
        *hull.get(idx[3])?,
    );

    for _ in 0..4 {
        let mut improved = false;
        for k in 0..4 {
            let prev = idx[(k + 3) % 4];
            let next = idx[(k + 1) % 4];
            let mut cur = (prev + 1) % n;
            let mut best_idx = idx[k];
            while cur != next {
                let p0 = *hull.get(if k == 0 { cur } else { idx[0] })?;
                let p1 = *hull.get(if k == 1 { cur } else { idx[1] })?;
                let p2 = *hull.get(if k == 2 { cur } else { idx[2] })?;
                let p3 = *hull.get(if k == 3 { cur } else { idx[3] })?;
                let area = quad_area2(p0, p1, p2, p3);
                if area > best_area {
                    best_area = area;
                    best_idx = cur;
                    improved = true;
                }
                cur = (cur + 1) % n;
            }
            idx[k] = best_idx;
        }
        if !improved {
            break;
        }
    }

    Some([
        *hull.get(idx[0])?,
        *hull.get(idx[1])?,
        *hull.get(idx[2])?,
        *hull.get(idx[3])?,
    ])
}

fn is_strictly_convex_quad(pts: &[NormPoint; 4]) -> bool {
    let mut sign = 0.0f32;
    for i in 0..4 {
        let a = pts[i];
        let b = pts[(i + 1) % 4];
        let c = pts[(i + 2) % 4];
        let cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x);
        if !cross.is_finite() || cross == 0.0 {
            return false;
        }
        if sign == 0.0 {
            sign = cross;
        } else if (cross > 0.0) != (sign > 0.0) {
            return false;
        }
    }
    true
}

fn order_and_validate_quad(
    points: &[NormPoint; 4],
    pixel_width: usize,
    pixel_height: usize,
) -> Option<QuadCoords> {
    if pixel_width == 0 || pixel_height == 0 {
        return None;
    }
    if points.iter().any(|p| !p.x.is_finite() || !p.y.is_finite()) {
        return None;
    }

    let mut clamped = [
        NormPoint { x: points[0].x.clamp(0.0, 1.0), y: points[0].y.clamp(0.0, 1.0) },
        NormPoint { x: points[1].x.clamp(0.0, 1.0), y: points[1].y.clamp(0.0, 1.0) },
        NormPoint { x: points[2].x.clamp(0.0, 1.0), y: points[2].y.clamp(0.0, 1.0) },
        NormPoint { x: points[3].x.clamp(0.0, 1.0), y: points[3].y.clamp(0.0, 1.0) },
    ];

    let cx = (clamped[0].x as f64 + clamped[1].x as f64 + clamped[2].x as f64 + clamped[3].x as f64) / 4.0;
    let cy = (clamped[0].y as f64 + clamped[1].y as f64 + clamped[2].y as f64 + clamped[3].y as f64) / 4.0;

    clamped.sort_by(|a, b| {
        let ang_a = (a.y as f64 - cy).atan2(a.x as f64 - cx);
        let ang_b = (b.y as f64 - cy).atan2(b.x as f64 - cx);
        ang_a.total_cmp(&ang_b)
    });

    let tl_index = clamped
        .iter()
        .enumerate()
        .min_by(|(_, a), (_, b)| (a.x + a.y).total_cmp(&(b.x + b.y)))?
        .0;
    let ordered = [
        clamped[tl_index],
        clamped[(tl_index + 1) % 4],
        clamped[(tl_index + 2) % 4],
        clamped[(tl_index + 3) % 4],
    ];

    if !is_strictly_convex_quad(&ordered) {
        return None;
    }

    let mut shoelace = 0.0f64;
    for i in 0..4 {
        let a = ordered[i];
        let b = ordered[(i + 1) % 4];
        shoelace += (a.x as f64) * (b.y as f64) - (b.x as f64) * (a.y as f64);
    }
    let area_fraction = (shoelace.abs() * 0.5) as f32;
    if !area_fraction.is_finite()
        || area_fraction < MIN_QUAD_AREA_FRACTION
        || area_fraction > MAX_QUAD_AREA_FRACTION
    {
        return None;
    }

    for i in 0..4 {
        let a = ordered[i];
        let b = ordered[(i + 1) % 4];
        let edge_len = (b.x - a.x).hypot(b.y - a.y);
        if !edge_len.is_finite() || edge_len < MIN_EDGE_SPAN_NORMALIZED {
            return None;
        }
    }

    let wf = pixel_width as f64;
    let hf = pixel_height as f64;
    for i in 0..4 {
        let prev = ordered[(i + 3) % 4];
        let curr = ordered[i];
        let next = ordered[(i + 1) % 4];
        let ux = (prev.x - curr.x) as f64 * wf;
        let uy = (prev.y - curr.y) as f64 * hf;
        let vx = (next.x - curr.x) as f64 * wf;
        let vy = (next.y - curr.y) as f64 * hf;
        let u_len = ux.hypot(uy);
        let v_len = vx.hypot(vy);
        if u_len <= 1e-6 || v_len <= 1e-6 {
            return None;
        }
        let cos_theta = ((ux * vx + uy * vy) / (u_len * v_len)).clamp(-1.0, 1.0);
        let deg = cos_theta.acos() * (180.0 / PI);
        if !deg.is_finite() || deg < MIN_INTERIOR_ANGLE_DEG || deg > MAX_INTERIOR_ANGLE_DEG {
            return None;
        }
    }

    Some([
        ordered[0].x,
        ordered[0].y,
        ordered[1].x,
        ordered[1].y,
        ordered[2].x,
        ordered[2].y,
        ordered[3].x,
        ordered[3].y,
    ])
}

#[cfg(test)]
mod tests {
    use super::*;

    fn assert_corner_close(label: &str, expected: (f32, f32), actual: (f32, f32), tol: f32) {
        let dx = (expected.0 - actual.0).abs();
        let dy = (expected.1 - actual.1).abs();
        assert!(
            dx <= tol && dy <= tol,
            "{label} mismatch: expected={expected:?} actual={actual:?} (dx={dx}, dy={dy}, tol={tol})"
        );
    }

    fn point_in_quad(px: f32, py: f32, quad: &[(f32, f32); 4]) -> bool {
        let mut sign = 0.0f32;
        for i in 0..4 {
            let (ax, ay) = quad[i];
            let (bx, by) = quad[(i + 1) % 4];
            let cross = (bx - ax) * (py - ay) - (by - ay) * (px - ax);
            if cross != 0.0 {
                if sign == 0.0 {
                    sign = cross;
                } else if (cross > 0.0) != (sign > 0.0) {
                    return false;
                }
            }
        }
        true
    }

    #[test]
    fn detects_centered_white_page_with_text_lines() {
        let w = 800usize;
        let h = 1000usize;
        let mut rgba = vec![0u8; w * h * 4];
        for y in 0..h {
            for x in 0..w {
                let in_page = (120..=680).contains(&x) && (140..=860).contains(&y);
                let in_text = in_page
                    && (170..=630).contains(&x)
                    && (0..8).any(|i| {
                        let ty = 240 + i * 65;
                        y >= ty && y <= ty + 10
                    });
                let (r, g, b) = if in_text {
                    (40, 40, 45)
                } else if in_page {
                    (245, 245, 242)
                } else {
                    (32, 34, 38)
                };
                let off = (y * w + x) * 4;
                rgba[off] = r;
                rgba[off + 1] = g;
                rgba[off + 2] = b;
                rgba[off + 3] = 255;
            }
        }

        let res = detect_from_rgba_stride(&rgba, w as u32, h as u32, w * 4, 480)
            .expect("expected centered page detection");
        assert_corner_close("TL", (120.0 / 799.0, 140.0 / 999.0), (res[0], res[1]), 0.04);
        assert_corner_close("TR", (680.0 / 799.0, 140.0 / 999.0), (res[2], res[3]), 0.04);
        assert_corner_close("BR", (680.0 / 799.0, 860.0 / 999.0), (res[4], res[5]), 0.04);
        assert_corner_close("BL", (120.0 / 799.0, 860.0 / 999.0), (res[6], res[7]), 0.04);
    }

    #[test]
    fn detects_tilted_trapezoid_page() {
        let w = 640usize;
        let h = 800usize;
        let tl = (0.20f32, 0.16f32);
        let tr = (0.82f32, 0.21f32);
        let br = (0.90f32, 0.84f32);
        let bl = (0.10f32, 0.81f32);
        let quad = [
            (tl.0 * w as f32, tl.1 * h as f32),
            (tr.0 * w as f32, tr.1 * h as f32),
            (br.0 * w as f32, br.1 * h as f32),
            (bl.0 * w as f32, bl.1 * h as f32),
        ];

        let mut argb = vec![0i32; w * h];
        for y in 0..h {
            for x in 0..w {
                argb[y * w + x] = if point_in_quad(x as f32, y as f32, &quad) {
                    (0xFFu32 << 24 | 242 << 16 | 240 << 8 | 236) as i32
                } else {
                    (0xFFu32 << 24 | 28 << 16 | 30 << 8 | 34) as i32
                };
            }
        }

        let res = detect_from_argb_pixels(&argb, w as i32, h as i32, 480)
            .expect("expected trapezoid detection");
        assert_corner_close("TL", tl, (res[0], res[1]), 0.04);
        assert_corner_close("TR", tr, (res[2], res[3]), 0.04);
        assert_corner_close("BR", br, (res[4], res[5]), 0.04);
        assert_corner_close("BL", bl, (res[6], res[7]), 0.04);
    }

    #[test]
    fn returns_none_on_uniform_blank_frames() {
        for lum in [0u8, 128u8, 255u8] {
            let y_plane = vec![lum; 320 * 240];
            assert!(detect_from_y_plane(&y_plane, 320, 240, 320, 1, 0, 320).is_none());
        }
    }

    #[test]
    fn handles_y_plane_strides_and_rotations() {
        let w = 320usize;
        let h = 240usize;
        let pixel_stride = 2usize;
        let row_stride = w * pixel_stride + 16;
        let mut y_bytes = vec![0u8; h * row_stride];
        let x0 = (w as f32 * 0.20) as usize;
        let x1 = (w as f32 * 0.80) as usize;
        let y0 = (h as f32 * 0.15) as usize;
        let y1 = (h as f32 * 0.85) as usize;

        for y in 0..h {
            for x in 0..w {
                let lum = if (x0..=x1).contains(&x) && (y0..=y1).contains(&y) {
                    240
                } else {
                    30
                };
                let idx = y * row_stride + x * pixel_stride;
                y_bytes[idx] = lum;
                y_bytes[idx + 1] = ((x * 37 + y * 13) & 0xFF) as u8;
            }
        }

        let r90 = detect_from_y_plane(&y_bytes, w as i32, h as i32, row_stride as i32, pixel_stride as i32, 90, 320)
            .expect("rot 90");
        assert_corner_close("90 TL", (0.15, 0.20), (r90[0], r90[1]), 0.04);
        assert_corner_close("90 BR", (0.85, 0.80), (r90[4], r90[5]), 0.04);

        let r180 = detect_from_y_plane(&y_bytes, w as i32, h as i32, row_stride as i32, pixel_stride as i32, 180, 320)
            .expect("rot 180");
        assert_corner_close("180 TL", (0.20, 0.15), (r180[0], r180[1]), 0.04);
        assert_corner_close("180 BR", (0.80, 0.85), (r180[4], r180[5]), 0.04);

        let r270 = detect_from_y_plane(&y_bytes, w as i32, h as i32, row_stride as i32, pixel_stride as i32, 270, 320)
            .expect("rot 270");
        assert_corner_close("270 TL", (0.15, 0.20), (r270[0], r270[1]), 0.04);
        assert_corner_close("270 BR", (0.85, 0.80), (r270[4], r270[5]), 0.04);
    }

    #[test]
    fn safely_rejects_invalid_dimensions_strides_and_truncated_buffers() {
        assert!(detect_from_y_plane(&[], 0, 0, 0, 1, 0, 320).is_none());
        assert!(detect_from_y_plane(&[200u8; 100], 10, 12, 10, 1, 0, 320).is_none());
        assert!(detect_from_y_plane(&[200u8; 100], 64, 64, 64, 1, 0, 320).is_none());
        assert!(detect_from_y_plane(&[200u8; 10_000], 64, 64, 32, 1, 0, 320).is_none());
        assert!(detect_from_y_plane(&[200u8; 10_000], 64, 64, 64, 0, 0, 320).is_none());
        assert!(detect_from_y_plane(&[200u8; 10_000], 64, 64, i32::MAX, i32::MAX, 0, 320).is_none());
        assert!(detect_from_rgba_stride(&[255u8; 100], 64, 64, 64 * 4, 480).is_none());
        assert!(detect_from_rgba_stride(&[255u8; 64 * 64 * 4], 64, 64, 10, 480).is_none());
        assert!(detect_from_argb_pixels(&[0i32; 10], 64, 64, 480).is_none());
        assert!(detect_from_argb_pixels(&[0i32; 100], -64, 64, 480).is_none());
    }

    #[test]
    fn rejects_cluttered_desk_with_no_document() {
        let w = 480usize;
        let h = 640usize;
        let mut luma = vec![78u8; w * h];

        // Textured wood grain / noise + dark frame border hugging screen edges.
        for y in 0..h {
            for x in 0..w {
                let grain = (((x * 17 + y * 5) % 23) as i32 - 11) * 2;
                let border = x < 10 || x >= w - 10 || y < 12 || y >= h - 12;
                let base = if border { 18i32 } else { 82i32 + grain };
                luma[y * w + x] = base.clamp(0, 255) as u8;
            }
        }

        // High-contrast corner objects (pen/cup/coaster fragments in corners, no page).
        for y in 16..96 {
            for x in 18..102 {
                luma[y * w + x] = 235;
            }
        }
        for y in 540..624 {
            for x in 360..462 {
                luma[y * w + x] = 228;
            }
        }
        for y in 26..90 {
            for x in 390..460 {
                luma[y * w + x] = 20;
            }
        }
        // Scattered diagonal/horizontal desk clutter lines across middle.
        for i in 0..220 {
            let x = 80 + i;
            let y = 180 + (i * 3) / 4;
            if x < w && y < h {
                for dy in 0..3 {
                    luma[(y + dy) * w + x] = 215;
                }
            }
        }
        for x in 120..360 {
            for dy in 0..3 {
                luma[(410 + dy) * w + x] = 15;
            }
        }

        let res = detect_from_y_plane(&luma, w as i32, h as i32, w as i32, 1, 0, 480);
        assert!(res.is_none(), "expected None on cluttered desk without document, got {res:?}");
    }

    #[test]
    fn locks_onto_inner_text_page_on_noisy_desk_with_border_lines() {
        let w = 480usize;
        let h = 640usize;
        let mut luma = vec![70u8; w * h];

        for y in 0..h {
            for x in 0..w {
                let noise = (((x * 13 + y * 29) % 19) as i32 - 9) * 2;
                let border = x < 9 || x >= w - 9 || y < 10 || y >= h - 10;
                luma[y * w + x] = if border {
                    16
                } else {
                    (66 + noise).clamp(0, 255) as u8
                };
            }
        }

        let x0 = 86usize;
        let x1 = 398usize;
        let y0 = 112usize;
        let y1 = 516usize;
        for y in y0..=y1 {
            for x in x0..=x1 {
                luma[y * w + x] = 242;
            }
        }
        // Dense dark text lines inside the page.
        for row in 0..16 {
            let ty = y0 + 28 + row * 22;
            if ty + 6 < y1 - 18 {
                for y in ty..ty + 6 {
                    for x in (x0 + 24)..(x1 - 24) {
                        if ((x + row * 11) % 17) < 13 {
                            luma[y * w + x] = 32;
                        }
                    }
                }
            }
        }

        let res = detect_from_y_plane(&luma, w as i32, h as i32, w as i32, 1, 0, 480)
            .expect("expected inner page detection");
        assert_corner_close("TL", (x0 as f32 / (w - 1) as f32, y0 as f32 / (h - 1) as f32), (res[0], res[1]), 0.06);
        assert_corner_close("TR", (x1 as f32 / (w - 1) as f32, y0 as f32 / (h - 1) as f32), (res[2], res[3]), 0.06);
        assert_corner_close("BR", (x1 as f32 / (w - 1) as f32, y1 as f32 / (h - 1) as f32), (res[4], res[5]), 0.06);
        assert_corner_close("BL", (x0 as f32 / (w - 1) as f32, y1 as f32 / (h - 1) as f32), (res[6], res[7]), 0.06);
    }

    #[test]
    fn detects_off_center_smaller_page_around_20_percent_area() {
        let w = 480usize;
        let h = 640usize;
        let mut luma = vec![122u8; w * h];
        // Box ~0.46 x 0.44 = 20.2% of frame area, shifted right & down.
        let x0 = 202usize;
        let x1 = 422usize;
        let y0 = 192usize;
        let y1 = 474usize;
        for y in y0..=y1 {
            for x in x0..=x1 {
                luma[y * w + x] = 246;
            }
        }
        for row in 0..8 {
            let ty = y0 + 24 + row * 28;
            for y in ty..ty + 6 {
                for x in (x0 + 20)..(x1 - 20) {
                    luma[y * w + x] = 38;
                }
            }
        }

        let res = detect_from_y_plane(&luma, w as i32, h as i32, w as i32, 1, 0, 480)
            .expect("expected smaller off-center page detection");
        assert_corner_close("TL", (x0 as f32 / (w - 1) as f32, y0 as f32 / (h - 1) as f32), (res[0], res[1]), 0.06);
        assert_corner_close("TR", (x1 as f32 / (w - 1) as f32, y0 as f32 / (h - 1) as f32), (res[2], res[3]), 0.06);
        assert_corner_close("BR", (x1 as f32 / (w - 1) as f32, y1 as f32 / (h - 1) as f32), (res[4], res[5]), 0.06);
        assert_corner_close("BL", (x0 as f32 / (w - 1) as f32, y1 as f32 / (h - 1) as f32), (res[6], res[7]), 0.06);
    }
}
