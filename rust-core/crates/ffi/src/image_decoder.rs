//! SY-specific file
//! Pure-Rust extended raster image decoder (BMP, TIFF, ICO, TGA, QOI, PNM, Farbfeld, HDR)
//! exposed via UniFFI for the experimental reader image viewer.

use std::io::Cursor;

use image::imageops::FilterType;
use image::{ImageFormat, ImageReader};

use crate::FfiDownloadError;

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiDecodedImage {
    pub width: u32,
    pub height: u32,
    pub format: String,
    pub rgba_bytes: Vec<u8>,
}

fn format_label(format: ImageFormat) -> &'static str {
    match format {
        ImageFormat::Bmp => "bmp",
        ImageFormat::Tiff => "tiff",
        ImageFormat::Ico => "ico",
        ImageFormat::Tga => "tga",
        ImageFormat::Qoi => "qoi",
        ImageFormat::Pnm => "pnm",
        ImageFormat::Farbfeld => "ff",
        ImageFormat::Hdr => "hdr",
        ImageFormat::Png => "png",
        ImageFormat::Jpeg => "jpeg",
        ImageFormat::Gif => "gif",
        ImageFormat::WebP => "webp",
        ImageFormat::Avif => "avif",
        _ => "unknown",
    }
}

fn parse_hint(hint: Option<&str>) -> Option<ImageFormat> {
    match hint?.to_ascii_lowercase().as_str() {
        "bmp" => Some(ImageFormat::Bmp),
        "tif" | "tiff" => Some(ImageFormat::Tiff),
        "ico" => Some(ImageFormat::Ico),
        "tga" => Some(ImageFormat::Tga),
        "qoi" => Some(ImageFormat::Qoi),
        "pnm" | "pbm" | "pgm" | "ppm" | "pam" => Some(ImageFormat::Pnm),
        "ff" | "farbfeld" => Some(ImageFormat::Farbfeld),
        "hdr" | "rgbe" => Some(ImageFormat::Hdr),
        _ => None,
    }
}

#[uniffi::export]
pub fn detect_extended_image_format(bytes: Vec<u8>) -> Option<String> {
    let reader = ImageReader::new(Cursor::new(bytes))
        .with_guessed_format()
        .ok()?;
    let format = reader.format()?;
    match format {
        ImageFormat::Bmp
        | ImageFormat::Tiff
        | ImageFormat::Ico
        | ImageFormat::Tga
        | ImageFormat::Qoi
        | ImageFormat::Pnm
        | ImageFormat::Farbfeld
        | ImageFormat::Hdr => Some(format_label(format).to_string()),
        _ => None,
    }
}

#[uniffi::export]
pub fn decode_extended_image(
    bytes: Vec<u8>,
    format_hint: Option<String>,
    max_width: u32,
    max_height: u32,
) -> Result<FfiDecodedImage, FfiDownloadError> {
    let cursor = Cursor::new(bytes);
    let mut reader = ImageReader::new(cursor)
        .with_guessed_format()
        .map_err(|e| FfiDownloadError::Engine {
            detail: format!("failed to guess image format: {e}"),
        })?;

    let detected_format = match reader.format() {
        Some(fmt) => fmt,
        None => {
            let fallback = parse_hint(format_hint.as_deref()).ok_or_else(|| {
                FfiDownloadError::Engine {
                    detail: "unsupported or unrecognized image format".to_string(),
                }
            })?;
            reader.set_format(fallback);
            fallback
        }
    };

    // Guard against huge uncompressed images exhausting mobile RAM.
    let mut limits = image::Limits::default();
    limits.max_image_width = Some(16_384);
    limits.max_image_height = Some(32_768);
    limits.max_alloc = Some(256 * 1024 * 1024);
    reader.limits(limits);

    let mut decoded = reader.decode().map_err(|e| FfiDownloadError::Engine {
        detail: format!("failed to decode {} image: {e}", format_label(detected_format)),
    })?;

    let target_w = max_width.max(1);
    let target_h = max_height.max(1);
    if decoded.width() > target_w || decoded.height() > target_h {
        decoded = decoded.resize(target_w, target_h, FilterType::Triangle);
    }

    let rgba = decoded.to_rgba8();
    let (width, height) = rgba.dimensions();
    Ok(FfiDecodedImage {
        width,
        height,
        format: format_label(detected_format).to_string(),
        rgba_bytes: rgba.into_raw(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::{ImageBuffer, Rgba};

    #[test]
    fn decodes_bmp_and_qoi_and_farbfeld() {
        let img: ImageBuffer<Rgba<u8>, Vec<u8>> = ImageBuffer::from_fn(8, 6, |x, y| {
            Rgba([(x * 30) as u8, (y * 40) as u8, 200, 255])
        });

        for fmt in [ImageFormat::Bmp, ImageFormat::Qoi, ImageFormat::Tiff] {
            let mut buf = Cursor::new(Vec::new());
            img.write_to(&mut buf, fmt).expect("encode failed");
            let bytes = buf.into_inner();
            let detected = detect_extended_image_format(bytes.clone());
            assert_eq!(detected.as_deref(), Some(format_label(fmt)));
            let decoded = decode_extended_image(bytes, None, 4096, 4096).expect("decode failed");
            assert_eq!(decoded.width, 8);
            assert_eq!(decoded.height, 6);
            assert_eq!(decoded.rgba_bytes.len(), 8 * 6 * 4);
        }

        // Farbfeld uses 16-bit RGBA channels on encode; verify decode outputs RGBA8.
        let ff_img: ImageBuffer<Rgba<u16>, Vec<u16>> = ImageBuffer::from_pixel(4, 3, Rgba([1000, 2000, 3000, u16::MAX]));
        let mut ff_buf = Cursor::new(Vec::new());
        ff_img.write_to(&mut ff_buf, ImageFormat::Farbfeld).expect("farbfeld encode failed");
        let ff_bytes = ff_buf.into_inner();
        assert_eq!(detect_extended_image_format(ff_bytes.clone()).as_deref(), Some("ff"));
        let ff_decoded = decode_extended_image(ff_bytes, None, 4096, 4096).expect("farbfeld decode failed");
        assert_eq!(ff_decoded.width, 4);
        assert_eq!(ff_decoded.height, 3);
        assert_eq!(ff_decoded.rgba_bytes.len(), 4 * 3 * 4);
    }

    #[test]
    fn downscales_image_to_requested_bounds() {
        let img: ImageBuffer<Rgba<u8>, Vec<u8>> = ImageBuffer::from_pixel(40, 20, Rgba([10, 20, 30, 255]));
        let mut buf = Cursor::new(Vec::new());
        img.write_to(&mut buf, ImageFormat::Bmp).expect("encode failed");
        let decoded = decode_extended_image(buf.into_inner(), None, 20, 20).expect("decode failed");
        assert!(decoded.width <= 20);
        assert!(decoded.height <= 20);
    }

    #[test]
    fn uses_format_hint_for_tga() {
        let img: ImageBuffer<Rgba<u8>, Vec<u8>> = ImageBuffer::from_pixel(4, 4, Rgba([255, 0, 0, 255]));
        let mut buf = Cursor::new(Vec::new());
        img.write_to(&mut buf, ImageFormat::Tga).expect("encode failed");
        let decoded =
            decode_extended_image(buf.into_inner(), Some("tga".to_string()), 4096, 4096).expect("tga decode failed");
        assert_eq!(decoded.format, "tga");
        assert_eq!(decoded.width, 4);
        assert_eq!(decoded.height, 4);
    }
}
