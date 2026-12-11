use carplay_core::vehicle::frame::{Gray, Rgba};
use carplay_core::vehicle::lane_vision::pixels_read;

pub(super) fn for_lanes(rgba: &[u8], width: usize, height: usize, stride: usize) -> Option<Gray> {
    let rgba = Rgba::new(rgba, width, height, stride)?;
    let mut data = vec![0; width.checked_mul(height)?];
    #[cfg(target_arch = "aarch64")]
    let neon = std::arch::is_aarch64_feature_detected!("neon");
    let read = pixels_read(width, height);
    for region in &read.regions {
        for y in region.y..region.y + region.h {
            let src = &rgba.row(y)[region.x * 4..(region.x + region.w) * 4];
            let dst = &mut data[y * width + region.x..y * width + region.x + region.w];
            #[cfg(target_arch = "aarch64")]
            if neon {
                unsafe { rgba_row_neon(src, dst) };
                continue;
            }
            rgba_row_scalar(src, dst);
        }
    }
    let (step_x, step_y) = read.sample_step;
    for y in (0..height).step_by(step_y) {
        let src = rgba.row(y);
        let dst = &mut data[y * width..(y + 1) * width];
        for x in (0..width).step_by(step_x) {
            let pixel = &src[x * 4..x * 4 + 3];
            dst[x] = pixel[0].max(pixel[1]).max(pixel[2]);
        }
    }
    Some(Gray {
        width,
        height,
        data,
    })
}

#[cfg(test)]
pub(super) fn from_rgba(rgba: &[u8], width: usize, height: usize, stride: usize) -> Option<Gray> {
    let rgba = Rgba::new(rgba, width, height, stride)?;
    let mut data = vec![0; width.checked_mul(height)?];
    #[cfg(target_arch = "aarch64")]
    let neon = std::arch::is_aarch64_feature_detected!("neon");
    for (src, dst) in rgba.rows().zip(data.chunks_exact_mut(width)) {
        #[cfg(target_arch = "aarch64")]
        if neon {
            unsafe { rgba_row_neon(src, dst) };
            continue;
        }
        rgba_row_scalar(src, dst);
    }
    Some(Gray {
        width,
        height,
        data,
    })
}

fn rgba_row_scalar(src: &[u8], dst: &mut [u8]) {
    for (pixel, value) in src.chunks_exact(4).zip(dst) {
        *value = pixel[0].max(pixel[1]).max(pixel[2]);
    }
}

#[cfg(target_arch = "aarch64")]
#[target_feature(enable = "neon")]
unsafe fn rgba_row_neon(src: &[u8], dst: &mut [u8]) {
    use std::arch::aarch64::{vld4q_u8, vmaxq_u8, vst1q_u8};

    let mut chunks = dst.chunks_exact_mut(16);
    for (pixels, values) in src.chunks_exact(64).zip(chunks.by_ref()) {
        unsafe {
            let channels = vld4q_u8(pixels.as_ptr());
            let gray = vmaxq_u8(vmaxq_u8(channels.0, channels.1), channels.2);
            vst1q_u8(values.as_mut_ptr(), gray);
        }
    }
    let tail = chunks.into_remainder();
    let tail_start = src.len() - tail.len() * 4;
    rgba_row_scalar(&src[tail_start..], tail);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rgba_matches_scalar_with_row_padding_and_tail_pixels() {
        for width in [1, 15, 16, 17, 97] {
            let row_bytes = width * 4;
            let stride = row_bytes + 28;
            let height = 3;
            let rgba: Vec<u8> = (0..(height - 1) * stride + row_bytes)
                .map(|i| (i * 19 + (i >> 3)) as u8)
                .collect();
            let image = from_rgba(&rgba, width, height, stride).unwrap();
            let mut expected = vec![0; width * height];
            for (src, dst) in rgba.chunks(stride).zip(expected.chunks_exact_mut(width)) {
                rgba_row_scalar(&src[..row_bytes], dst);
            }
            assert_eq!((image.width, image.height), (width, height));
            assert_eq!(image.data, expected);
        }
        let mut value = [0];
        rgba_row_scalar(&[3, 40, 8, 255], &mut value);
        assert_eq!(value, [40]);
    }

    #[test]
    fn lane_conversion_fills_exactly_the_pixels_recognition_reads() {
        let (width, height) = (1920, 1080);
        let stride = width * 4 + 64;
        let rgba: Vec<u8> = (0..(height - 1) * stride + width * 4)
            .map(|i| (i * 31 + (i >> 5)) as u8 | 1)
            .collect();
        let full = from_rgba(&rgba, width, height, stride).unwrap();
        let lanes = for_lanes(&rgba, width, height, stride).unwrap();
        let read = pixels_read(width, height);
        let mut expected = vec![0; width * height];
        for r in &read.regions {
            for y in r.y..r.y + r.h {
                expected[y * width + r.x..y * width + r.x + r.w]
                    .copy_from_slice(&full.data[y * width + r.x..y * width + r.x + r.w]);
            }
        }
        for y in (0..height).step_by(read.sample_step.1) {
            for x in (0..width).step_by(read.sample_step.0) {
                expected[y * width + x] = full.data[y * width + x];
            }
        }
        assert_eq!(lanes.data, expected);
        let converted = lanes.data.iter().filter(|&&v| v != 0).count();
        assert!(converted * 10 < width * height * 7, "converted {converted}");
    }

    #[test]
    fn rgba_rejects_invalid_layout_before_reading() {
        assert!(from_rgba(&[0; 31], 4, 2, 16).is_none());
        assert!(from_rgba(&[0; 32], 4, 2, 15).is_none());
        assert!(from_rgba(&[], 0, 1, 0).is_none());
        assert!(from_rgba(&[], 1, 0, 4).is_none());
        assert!(from_rgba(&[], usize::MAX, 1, 4).is_none());
        assert!(from_rgba(&[], 1, 2, usize::MAX).is_none());
        assert!(for_lanes(&[0; 31], 4, 2, 16).is_none());
        assert!(for_lanes(&[], usize::MAX, 1, 4).is_none());
        let small = for_lanes(&[9; 32], 4, 2, 16).unwrap();
        assert_eq!((small.width, small.height), (4, 2));
    }
}
