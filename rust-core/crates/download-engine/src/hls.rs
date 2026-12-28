//! SY-specific file

use std::collections::HashMap;
use std::path::{Path, PathBuf};

use aes::Aes128;
use cbc::cipher::block_padding::Pkcs7;
use cbc::cipher::{BlockDecryptMut, KeyIvInit};
use tokio::fs::{self, File};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio_util::sync::CancellationToken;
use url::Url;

use crate::error::DownloadError;
use crate::http::HttpFetcher;
use crate::models::{HlsOutputMode, HttpHeader, JobOutput};

type Aes128CbcDec = cbc::Decryptor<Aes128>;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Playlist {
    Master(Vec<VariantStream>),
    Media(MediaPlaylist),
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct VariantStream {
    pub uri: String,
    pub bandwidth: u64,
    pub resolution: Option<(u32, u32)>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum EncryptionMethod {
    None,
    Aes128 {
        key_uri: String,
        iv: Option<[u8; 16]>,
    },
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct InitSegment {
    pub uri: String,
    pub byte_range: Option<(u64, u64)>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MediaSegment {
    pub sequence: u64,
    pub duration_ms: u64,
    pub uri: String,
    pub byte_range: Option<(u64, u64)>,
    pub encryption: EncryptionMethod,
    pub discontinuity: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MediaPlaylist {
    pub media_sequence: u64,
    pub target_duration: u64,
    pub init_segment: Option<InitSegment>,
    pub segments: Vec<MediaSegment>,
    pub is_endlist: bool,
}

pub fn parse_playlist(content: &str, base_url: &str) -> Result<Playlist, DownloadError> {
    let base = Url::parse(base_url).map_err(|source| DownloadError::InvalidUrl {
        url: base_url.to_owned(),
        source,
    })?;

    let mut lines = content
        .lines()
        .map(str::trim)
        .filter(|line| !line.is_empty());

    match lines.next() {
        Some(first) if first.starts_with("#EXTM3U") => {}
        _ => {
            return Err(DownloadError::HlsParse(
                "missing #EXTM3U header".to_owned(),
            ));
        }
    }

    let is_master = content.lines().any(|l| l.trim_start().starts_with("#EXT-X-STREAM-INF:"));
    if is_master {
        parse_master_playlist(content, &base)
    } else {
        parse_media_playlist(content, &base)
    }
}

fn parse_master_playlist(content: &str, base: &Url) -> Result<Playlist, DownloadError> {
    let mut variants = Vec::new();
    let mut pending: Option<(u64, Option<(u32, u32)>)> = None;

    for raw in content.lines().map(str::trim) {
        if raw.is_empty() {
            continue;
        }
        if let Some(attrs) = raw.strip_prefix("#EXT-X-STREAM-INF:") {
            let map = parse_attributes(attrs);
            let bandwidth = map
                .get("BANDWIDTH")
                .and_then(|v| v.parse::<u64>().ok())
                .unwrap_or(0);
            let resolution = map.get("RESOLUTION").and_then(|v| parse_resolution(v));
            pending = Some((bandwidth, resolution));
        } else if !raw.starts_with('#') {
            if let Some((bandwidth, resolution)) = pending.take() {
                let uri = resolve_uri(base, raw)?;
                variants.push(VariantStream {
                    uri,
                    bandwidth,
                    resolution,
                });
            }
        }
    }

    if variants.is_empty() {
        return Err(DownloadError::HlsParse(
            "master playlist contains no stream variants".to_owned(),
        ));
    }

    Ok(Playlist::Master(variants))
}

pub fn select_variant(variants: &[VariantStream], preferred_height: Option<u32>) -> &VariantStream {
    if let Some(target_h) = preferred_height {
        let fitting = variants
            .iter()
            .filter(|v| v.resolution.map(|(_, h)| h <= target_h).unwrap_or(false))
            .max_by_key(|v| (v.resolution.map(|(_, h)| h).unwrap_or(0), v.bandwidth));
        if let Some(best) = fitting {
            return best;
        }

        let closest_above = variants
            .iter()
            .filter_map(|v| v.resolution.map(|(_, h)| (h, v)))
            .min_by_key(|(h, v)| (*h, std::cmp::Reverse(v.bandwidth)))
            .map(|(_, v)| v);
        if let Some(best) = closest_above {
            return best;
        }
    }

    variants
        .iter()
        .max_by_key(|v| (v.resolution.map(|(_, h)| h).unwrap_or(0), v.bandwidth))
        .expect("variants must be non-empty")
}

fn parse_media_playlist(content: &str, base: &Url) -> Result<Playlist, DownloadError> {
    let mut media_sequence: u64 = 0;
    let mut target_duration: u64 = 10;
    let mut init_segment: Option<InitSegment> = None;
    let mut current_key = EncryptionMethod::None;
    let mut next_duration_ms: Option<u64> = None;
    let mut next_byterange: Option<(u64, u64)> = None;
    let mut last_byterange_end: u64 = 0;
    let mut next_discontinuity = false;
    let mut is_endlist = false;
    let mut segments = Vec::new();

    for raw in content.lines().map(str::trim) {
        if raw.is_empty() || raw == "#EXTM3U" {
            continue;
        }
        if let Some(val) = raw.strip_prefix("#EXT-X-MEDIA-SEQUENCE:") {
            media_sequence = val
                .parse::<u64>()
                .map_err(|e| DownloadError::HlsParse(format!("invalid media sequence: {e}")))?;
        } else if let Some(val) = raw.strip_prefix("#EXT-X-TARGETDURATION:") {
            target_duration = val.parse::<u64>().unwrap_or(target_duration);
        } else if raw == "#EXT-X-ENDLIST" {
            is_endlist = true;
        } else if raw == "#EXT-X-DISCONTINUITY" {
            next_discontinuity = true;
        } else if let Some(attrs) = raw.strip_prefix("#EXT-X-MAP:") {
            let map = parse_attributes(attrs);
            let uri_raw = map
                .get("URI")
                .ok_or_else(|| DownloadError::HlsParse("#EXT-X-MAP missing URI".to_owned()))?;
            let uri = resolve_uri(base, uri_raw)?;
            let byte_range = map
                .get("BYTERANGE")
                .map(|br| parse_byterange(br, 0))
                .transpose()?;
            init_segment = Some(InitSegment { uri, byte_range });
        } else if let Some(attrs) = raw.strip_prefix("#EXT-X-KEY:") {
            current_key = parse_key_tag(attrs, base)?;
        } else if let Some(val) = raw.strip_prefix("#EXTINF:") {
            let secs_str = val.split(',').next().unwrap_or("0").trim();
            let secs = secs_str.parse::<f64>().unwrap_or(0.0);
            next_duration_ms = Some((secs * 1000.0).round() as u64);
        } else if let Some(val) = raw.strip_prefix("#EXT-X-BYTERANGE:") {
            let (start, len) = parse_byterange(val, last_byterange_end)?;
            last_byterange_end = start.saturating_add(len);
            next_byterange = Some((start, len));
        } else if !raw.starts_with('#') {
            if let Some(duration_ms) = next_duration_ms.take() {
                let sequence = media_sequence + segments.len() as u64;
                let uri = resolve_uri(base, raw)?;
                segments.push(MediaSegment {
                    sequence,
                    duration_ms,
                    uri,
                    byte_range: next_byterange.take(),
                    encryption: current_key.clone(),
                    discontinuity: next_discontinuity,
                });
                next_discontinuity = false;
            }
        }
    }

    if segments.is_empty() {
        return Err(DownloadError::HlsParse(
            "media playlist contains no segments".to_owned(),
        ));
    }

    Ok(Playlist::Media(MediaPlaylist {
        media_sequence,
        target_duration,
        init_segment,
        segments,
        is_endlist,
    }))
}

fn parse_key_tag(attrs: &str, base: &Url) -> Result<EncryptionMethod, DownloadError> {
    let map = parse_attributes(attrs);
    let method = map.get("METHOD").map(String::as_str).unwrap_or("NONE");
    match method {
        "NONE" => Ok(EncryptionMethod::None),
        "AES-128" => {
            let uri_raw = map
                .get("URI")
                .ok_or_else(|| DownloadError::HlsParse("AES-128 key missing URI".to_owned()))?;
            let key_uri = resolve_uri(base, uri_raw)?;
            let iv = match map.get("IV") {
                Some(raw_iv) => Some(parse_hex_iv(raw_iv)?),
                None => None,
            };
            Ok(EncryptionMethod::Aes128 { key_uri, iv })
        }
        other => Err(DownloadError::HlsParse(format!(
            "unsupported HLS encryption method: {other}"
        ))),
    }
}

pub fn decrypt_aes128_cbc(
    ciphertext: &[u8],
    key: &[u8; 16],
    iv: &[u8; 16],
) -> Result<Vec<u8>, DownloadError> {
    let mut buffer = ciphertext.to_vec();
    let decryptor = Aes128CbcDec::new_from_slices(key, iv)
        .map_err(|e| DownloadError::Crypto(format!("invalid AES-128 key/IV: {e}")))?;
    let decrypted = decryptor
        .decrypt_padded_mut::<Pkcs7>(&mut buffer)
        .map_err(|e| DownloadError::Crypto(format!("AES-128 PKCS7 decrypt failed: {e}")))?;
    Ok(decrypted.to_vec())
}

pub fn sequence_iv(sequence: u64) -> [u8; 16] {
    let mut iv = [0u8; 16];
    iv[8..16].copy_from_slice(&sequence.to_be_bytes());
    iv
}

pub async fn resolve_media_playlist(
    fetcher: &HttpFetcher,
    playlist_url: &str,
    headers: &[HttpHeader],
    preferred_height: Option<u32>,
    cancel: &CancellationToken,
) -> Result<(String, MediaPlaylist), DownloadError> {
    let mut current_url = playlist_url.to_owned();
    // Cap redirects through nested master playlists to avoid cycles.
    for _ in 0..4 {
        let body = fetcher.fetch_text(&current_url, headers, cancel).await?;
        match parse_playlist(&body, &current_url)? {
            Playlist::Master(variants) => {
                current_url = select_variant(&variants, preferred_height).uri.clone();
            }
            Playlist::Media(media) => return Ok((current_url, media)),
        }
    }

    Err(DownloadError::HlsParse(
        "too many nested master playlists".to_owned(),
    ))
}

pub async fn fetch_encryption_keys(
    fetcher: &HttpFetcher,
    playlist: &MediaPlaylist,
    headers: &[HttpHeader],
    cancel: &CancellationToken,
) -> Result<HashMap<String, [u8; 16]>, DownloadError> {
    let mut keys = HashMap::new();
    for segment in &playlist.segments {
        if let EncryptionMethod::Aes128 { key_uri, .. } = &segment.encryption {
            if keys.contains_key(key_uri) {
                continue;
            }
            let bytes = fetcher.fetch_bytes(key_uri, headers, None, cancel).await?;
            let key: [u8; 16] = bytes.try_into().map_err(|v: Vec<u8>| {
                DownloadError::Crypto(format!(
                    "expected 16-byte AES-128 key from {key_uri}, got {} bytes",
                    v.len()
                ))
            })?;
            keys.insert(key_uri.clone(), key);
        }
    }
    Ok(keys)
}

pub async fn finalize_hls_output(
    output_dir: &Path,
    output_stem: &str,
    playlist: &MediaPlaylist,
    init_path: Option<&Path>,
    segment_paths: &[PathBuf],
    output_mode: HlsOutputMode,
) -> Result<JobOutput, DownloadError> {
    match output_mode {
        HlsOutputMode::Segments => {
            let playlist_path = output_dir.join("playlist.m3u8");
            let mut m3u8 = String::new();
            m3u8.push_str("#EXTM3U\n");
            m3u8.push_str("#EXT-X-VERSION:7\n");
            m3u8.push_str(&format!("#EXT-X-TARGETDURATION:{}\n", playlist.target_duration));
            m3u8.push_str(&format!("#EXT-X-MEDIA-SEQUENCE:{}\n", playlist.media_sequence));
            if let Some(init) = init_path {
                if let Some(name) = init.file_name().and_then(|n| n.to_str()) {
                    m3u8.push_str(&format!("#EXT-X-MAP:URI=\"{name}\"\n"));
                }
            }
            for (seg, path) in playlist.segments.iter().zip(segment_paths.iter()) {
                if seg.discontinuity {
                    m3u8.push_str("#EXT-X-DISCONTINUITY\n");
                }
                let secs = (seg.duration_ms as f64) / 1000.0;
                let name = path
                    .file_name()
                    .and_then(|n| n.to_str())
                    .ok_or_else(|| DownloadError::Io(std::io::Error::new(
                        std::io::ErrorKind::InvalidInput,
                        "non-UTF8 segment filename",
                    )))?;
                m3u8.push_str(&format!("#EXTINF:{secs:.3},\n{name}\n"));
            }
            m3u8.push_str("#EXT-X-ENDLIST\n");
            fs::write(&playlist_path, m3u8).await?;

            let mut artifacts = Vec::with_capacity(segment_paths.len() + 2);
            artifacts.push(playlist_path.to_string_lossy().into_owned());
            if let Some(init) = init_path {
                artifacts.push(init.to_string_lossy().into_owned());
            }
            for path in segment_paths {
                artifacts.push(path.to_string_lossy().into_owned());
            }
            Ok(JobOutput {
                primary_path: playlist_path.to_string_lossy().into_owned(),
                needs_remux: false,
                remux_target_path: None,
                artifact_paths: artifacts,
            })
        }
        HlsOutputMode::ConcatenatedTs | HlsOutputMode::ConcatenatedWithRemux => {
            let is_fmp4 = init_path.is_some();
            let ext = if is_fmp4 { "mp4" } else { "ts" };
            let target_path = output_dir.join(format!("{output_stem}.{ext}"));
            let temp_target = output_dir.join(format!("{output_stem}.{ext}.part"));

            let mut out = File::create(&temp_target).await?;
            let mut copy_buf = vec![0u8; 64 * 1024];

            if let Some(init) = init_path {
                append_file(&mut out, init, &mut copy_buf).await?;
            }
            for seg_path in segment_paths {
                append_file(&mut out, seg_path, &mut copy_buf).await?;
            }
            out.flush().await?;
            out.sync_all().await?;
            drop(out);
            fs::rename(&temp_target, &target_path).await?;

            if let Some(init) = init_path {
                let _ = fs::remove_file(init).await;
            }
            for seg_path in segment_paths {
                let _ = fs::remove_file(seg_path).await;
            }

            let primary = target_path.to_string_lossy().into_owned();
            let (needs_remux, remux_target_path) =
                if matches!(output_mode, HlsOutputMode::ConcatenatedWithRemux) && !is_fmp4 {
                    let mp4_path = output_dir.join(format!("{output_stem}.mp4"));
                    (true, Some(mp4_path.to_string_lossy().into_owned()))
                } else {
                    (false, None)
                };

            Ok(JobOutput {
                primary_path: primary.clone(),
                needs_remux,
                remux_target_path,
                artifact_paths: vec![primary],
            })
        }
    }
}

async fn append_file(
    dst: &mut File,
    src_path: &Path,
    buf: &mut [u8],
) -> Result<(), DownloadError> {
    let mut src = File::open(src_path).await?;
    loop {
        let read = src.read(buf).await?;
        if read == 0 {
            break;
        }
        dst.write_all(&buf[..read]).await?;
    }
    Ok(())
}

fn parse_attributes(input: &str) -> HashMap<String, String> {
    let mut attrs = HashMap::new();
    let bytes = input.as_bytes();
    let mut i = 0;

    while i < bytes.len() {
        while i < bytes.len() && (bytes[i] == b' ' || bytes[i] == b',') {
            i += 1;
        }
        let key_start = i;
        while i < bytes.len() && bytes[i] != b'=' {
            i += 1;
        }
        if i >= bytes.len() {
            break;
        }
        let key = input[key_start..i].trim().to_ascii_uppercase();
        i += 1;

        let value = if i < bytes.len() && bytes[i] == b'"' {
            i += 1;
            let val_start = i;
            while i < bytes.len() && bytes[i] != b'"' {
                i += 1;
            }
            let val = input[val_start..i].to_owned();
            if i < bytes.len() {
                i += 1;
            }
            val
        } else {
            let val_start = i;
            while i < bytes.len() && bytes[i] != b',' {
                i += 1;
            }
            input[val_start..i].trim().to_owned()
        };

        attrs.insert(key, value);
    }

    attrs
}

fn parse_resolution(raw: &str) -> Option<(u32, u32)> {
    let (w, h) = raw.split_once('x').or_else(|| raw.split_once('X'))?;
    Some((w.trim().parse().ok()?, h.trim().parse().ok()?))
}

fn parse_byterange(raw: &str, default_offset: u64) -> Result<(u64, u64), DownloadError> {
    let (len_str, offset_str) = match raw.split_once('@') {
        Some((l, o)) => (l, Some(o)),
        None => (raw, None),
    };
    let len = len_str
        .trim()
        .parse::<u64>()
        .map_err(|e| DownloadError::HlsParse(format!("invalid byte range length '{raw}': {e}")))?;
    let start = match offset_str {
        Some(o) => o
            .trim()
            .parse::<u64>()
            .map_err(|e| DownloadError::HlsParse(format!("invalid byte range offset '{raw}': {e}")))?,
        None => default_offset,
    };
    Ok((start, len))
}

fn parse_hex_iv(raw: &str) -> Result<[u8; 16], DownloadError> {
    let stripped = raw
        .strip_prefix("0x")
        .or_else(|| raw.strip_prefix("0X"))
        .unwrap_or(raw);
    if stripped.len() != 32 {
        return Err(DownloadError::HlsParse(format!(
            "AES-128 IV must be 32 hex chars, got '{}'",
            raw
        )));
    }
    let mut out = [0u8; 16];
    for (idx, chunk) in out.iter_mut().enumerate() {
        let start = idx * 2;
        *chunk = u8::from_str_radix(&stripped[start..start + 2], 16)
            .map_err(|e| DownloadError::HlsParse(format!("invalid hex IV '{raw}': {e}")))?;
    }
    Ok(out)
}

fn resolve_uri(base: &Url, raw: &str) -> Result<String, DownloadError> {
    base.join(raw)
        .map(|u| u.to_string())
        .map_err(|source| DownloadError::InvalidUrl {
            url: raw.to_owned(),
            source,
        })
}
