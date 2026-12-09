pub struct Gray {
    pub width: usize,
    pub height: usize,
    pub data: Vec<u8>,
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

#[derive(Clone, Copy, Debug)]
pub struct Rgba<'a> {
    data: &'a [u8],
    width: usize,
    height: usize,
    stride: usize,
}

impl<'a> Rgba<'a> {
    pub fn new(data: &'a [u8], width: usize, height: usize, stride: usize) -> Option<Self> {
        let row_bytes = width.checked_mul(4)?;
        if row_bytes == 0 || stride < row_bytes {
            return None;
        }
        let used = height
            .checked_sub(1)?
            .checked_mul(stride)?
            .checked_add(row_bytes)?;
        Some(Self {
            data: data.get(..used)?,
            width,
            height,
            stride,
        })
    }

    pub fn width(&self) -> usize {
        self.width
    }

    pub fn height(&self) -> usize {
        self.height
    }

    pub fn rgb(&self, x: usize, y: usize) -> Option<[u8; 3]> {
        if x >= self.width || y >= self.height {
            return None;
        }
        let index = y * self.stride + x * 4;
        let pixel = self.data.get(index..index + 3)?;
        Some([pixel[0], pixel[1], pixel[2]])
    }

    pub fn row(&self, y: usize) -> &'a [u8] {
        let start = y * self.stride;
        &self.data[start..start + self.width * 4]
    }

    pub fn rows(&self) -> impl Iterator<Item = &'a [u8]> {
        let row_bytes = self.width * 4;
        self.data
            .chunks(self.stride)
            .map(move |row| &row[..row_bytes])
    }
}

#[cfg(feature = "image-io")]
pub struct RgbaImage {
    pub width: usize,
    pub height: usize,
    pub data: Vec<u8>,
}

#[cfg(feature = "image-io")]
impl RgbaImage {
    pub fn frame(&self) -> Rgba<'_> {
        Rgba::new(&self.data, self.width, self.height, self.width * 4)
            .expect("decoded image has a valid layout")
    }
}

#[cfg(feature = "image-io")]
struct Decoded {
    width: usize,
    height: usize,
    channels: usize,
    pixels: Vec<u8>,
}

#[cfg(feature = "image-io")]
impl Decoded {
    fn pixels(&self) -> impl Iterator<Item = &[u8]> {
        self.pixels
            .chunks_exact(self.channels)
            .take(self.width * self.height)
    }
}

#[cfg(feature = "image-io")]
pub fn load_gray(path: &str) -> Result<Gray, String> {
    let image = decode(path)?;
    let data = image
        .pixels()
        .map(|p| match p {
            [value] | [value, _] => *value,
            _ => p[0].max(p[1]).max(p[2]),
        })
        .collect();
    Ok(Gray {
        width: image.width,
        height: image.height,
        data,
    })
}

#[cfg(feature = "image-io")]
pub fn load_rgba(path: &str) -> Result<RgbaImage, String> {
    let image = decode(path)?;
    let mut data = Vec::with_capacity(image.width * image.height * 4);
    for p in image.pixels() {
        match p {
            [value] | [value, _] => data.extend_from_slice(&[*value, *value, *value]),
            _ => data.extend_from_slice(&p[..3]),
        }
        data.push(u8::MAX);
    }
    Ok(RgbaImage {
        width: image.width,
        height: image.height,
        data,
    })
}

#[cfg(feature = "image-io")]
fn decode(path: &str) -> Result<Decoded, String> {
    let bytes = std::fs::read(path).map_err(|e| format!("{path}: {e}"))?;
    if bytes.starts_with(&[0xFF, 0xD8]) {
        return decode_jpeg(&bytes);
    }
    let decoder = png::Decoder::new(std::io::Cursor::new(bytes));
    let mut reader = decoder.read_info().map_err(|e| e.to_string())?;
    let size = reader
        .output_buffer_size()
        .ok_or("png buffer size unknown")?;
    let mut pixels = vec![0u8; size];
    let info = reader.next_frame(&mut pixels).map_err(|e| e.to_string())?;
    let channels = match info.color_type {
        png::ColorType::Grayscale => 1,
        png::ColorType::GrayscaleAlpha => 2,
        png::ColorType::Rgb => 3,
        png::ColorType::Rgba => 4,
        other => return Err(format!("unsupported color type {other:?}")),
    };
    Ok(Decoded {
        width: info.width as usize,
        height: info.height as usize,
        channels,
        pixels,
    })
}

#[cfg(feature = "image-io")]
fn decode_jpeg(bytes: &[u8]) -> Result<Decoded, String> {
    let mut decoder = zune_jpeg::JpegDecoder::new(bytes);
    let pixels = decoder.decode().map_err(|e| format!("jpeg: {e}"))?;
    let info = decoder.info().ok_or("jpeg: missing info")?;
    Ok(Decoded {
        width: info.width as usize,
        height: info.height as usize,
        channels: info.components as usize,
        pixels,
    })
}
