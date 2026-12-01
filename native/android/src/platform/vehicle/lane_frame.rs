use carplay_core::vehicle::lane_vision::Gray;

pub(super) fn from_rgba(rgba: &[u8], width: usize, height: usize, stride: usize) -> Option<Gray> {
    let row_bytes = width.checked_mul(4)?;
    if row_bytes == 0 || stride < row_bytes {
        return None;
    }
    let used = height
        .checked_sub(1)?
        .checked_mul(stride)?
        .checked_add(row_bytes)?;
    let rgba = rgba.get(..used)?;
    let mut data = vec![0; width.checked_mul(height)?];
    #[cfg(target_arch = "aarch64")]
    let neon = std::arch::is_aarch64_feature_detected!("neon");
    for (src, dst) in rgba.chunks(stride).zip(data.chunks_exact_mut(width)) {
        let src = &src[..row_bytes];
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
    fn rgba_rejects_invalid_layout_before_reading() {
        assert!(from_rgba(&[0; 31], 4, 2, 16).is_none());
        assert!(from_rgba(&[0; 32], 4, 2, 15).is_none());
        assert!(from_rgba(&[], 0, 1, 0).is_none());
        assert!(from_rgba(&[], 1, 0, 4).is_none());
        assert!(from_rgba(&[], usize::MAX, 1, 4).is_none());
        assert!(from_rgba(&[], 1, 2, usize::MAX).is_none());
    }
}
