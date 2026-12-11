use nav_vision::lane::matcher::descriptor_soft;
use std::io::{self, Read, Write};

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let mut data = Vec::new();
    io::stdin().read_to_end(&mut data)?;
    let pixels = 44 * 44;
    let glyphs = data.chunks_exact(pixels * 2);
    if data.is_empty() || !glyphs.remainder().is_empty() {
        return Err("expected pairs of 44x44 occupancy and recommendation channels".into());
    }
    let mut output = io::BufWriter::new(io::stdout().lock());
    for channels in glyphs {
        let descriptor = descriptor_soft(&channels[..pixels], &channels[pixels..], 44, 44)
            .ok_or("glyph contains no foreground")?;
        writeln!(
            output,
            "{};{}",
            descriptor.aspect_q7,
            descriptor
                .cells
                .iter()
                .map(u8::to_string)
                .collect::<Vec<_>>()
                .join(",")
        )?;
    }
    output.flush()?;
    Ok(())
}
