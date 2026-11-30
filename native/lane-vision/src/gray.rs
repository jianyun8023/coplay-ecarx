pub struct Gray {
    pub width: usize,
    pub height: usize,
    pub data: Vec<u8>,
}

#[cfg(feature = "image-io")]
pub fn load(path: &str) -> Result<Gray, String> {
    let bytes = std::fs::read(path).map_err(|e| format!("{path}: {e}"))?;
    if bytes.starts_with(&[0xFF, 0xD8]) {
        return load_jpeg(&bytes);
    }
    let decoder = png::Decoder::new(std::io::Cursor::new(bytes));
    let mut reader = decoder.read_info().map_err(|e| e.to_string())?;
    let size = reader
        .output_buffer_size()
        .ok_or("png buffer size unknown")?;
    let mut buf = vec![0u8; size];
    let info = reader.next_frame(&mut buf).map_err(|e| e.to_string())?;
    let width = info.width as usize;
    let height = info.height as usize;
    let bpp = match info.color_type {
        png::ColorType::Grayscale => 1,
        png::ColorType::GrayscaleAlpha => 2,
        png::ColorType::Rgb => 3,
        png::ColorType::Rgba => 4,
        other => return Err(format!("unsupported color type {other:?}")),
    };
    let mut data = Vec::with_capacity(width * height);
    for i in 0..width * height {
        let p = &buf[i * bpp..];
        data.push(match bpp {
            1 | 2 => p[0],
            _ => p[0].max(p[1]).max(p[2]),
        });
    }
    Ok(Gray {
        width,
        height,
        data,
    })
}

impl Gray {
    pub fn at(&self, x: usize, y: usize) -> u8 {
        self.data[y * self.width + x]
    }

    pub fn row(&self, y: usize) -> &[u8] {
        &self.data[y * self.width..(y + 1) * self.width]
    }
}

pub fn histogram(gray: &Gray) -> [usize; 256] {
    let mut hist = [0usize; 256];
    for &v in &gray.data {
        hist[v as usize] += 1;
    }
    hist
}

pub fn percentile(hist: &[usize; 256], total: usize, q: f32) -> u8 {
    let want = (total as f32 * q) as usize;
    let mut acc = 0usize;
    for (v, &c) in hist.iter().enumerate() {
        acc += c;
        if acc >= want {
            return v as u8;
        }
    }
    u8::MAX
}

#[cfg(feature = "image-io")]
fn load_jpeg(bytes: &[u8]) -> Result<Gray, String> {
    let mut decoder = zune_jpeg::JpegDecoder::new(bytes);
    let pixels = decoder.decode().map_err(|e| format!("jpeg: {e}"))?;
    let info = decoder.info().ok_or("jpeg: missing info")?;
    let width = info.width as usize;
    let height = info.height as usize;
    let components = info.components as usize;
    let mut data = Vec::with_capacity(width * height);
    match components {
        1 => data.extend_from_slice(&pixels[..width * height]),
        _ => {
            for i in 0..width * height {
                let p = &pixels[i * components..];
                data.push(p[0].max(p[1]).max(p[2]));
            }
        }
    }
    Ok(Gray {
        width,
        height,
        data,
    })
}
