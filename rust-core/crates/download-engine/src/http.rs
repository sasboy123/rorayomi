//! SY-specific file

use std::path::{Path, PathBuf};
use std::time::Duration;

use futures_util::StreamExt;
use reqwest::header::{HeaderMap, HeaderName, HeaderValue, CONTENT_RANGE, RANGE};
use reqwest::{Client, StatusCode};
use tokio::fs::{self, OpenOptions};
use tokio::io::AsyncWriteExt;
use tokio_util::sync::CancellationToken;
use url::Url;

use crate::error::DownloadError;
use crate::models::{EngineConfig, HttpHeader};

#[derive(Clone)]
pub struct HttpFetcher {
    client: Client,
    max_retries: u32,
    retry_base_delay: Duration,
}

#[derive(Debug, Clone, Copy)]
pub struct TransferResult {
    pub bytes_on_disk: u64,
    pub total_bytes: Option<u64>,
    pub reused_existing: bool,
}

impl HttpFetcher {
    pub fn new(config: &EngineConfig) -> Result<Self, DownloadError> {
        let client = Client::builder()
            .connect_timeout(Duration::from_millis(config.connect_timeout_ms))
            .read_timeout(Duration::from_millis(config.read_timeout_ms))
            .build()?;

        Ok(Self {
            client,
            max_retries: config.max_retries,
            retry_base_delay: Duration::from_millis(config.retry_base_delay_ms),
        })
    }

    pub async fn fetch_text(
        &self,
        url: &str,
        headers: &[HttpHeader],
        cancel: &CancellationToken,
    ) -> Result<String, DownloadError> {
        let bytes = self.fetch_bytes(url, headers, None, cancel).await?;
        Ok(String::from_utf8_lossy(&bytes).into_owned())
    }

    pub async fn fetch_bytes(
        &self,
        url: &str,
        headers: &[HttpHeader],
        byte_range: Option<(u64, u64)>,
        cancel: &CancellationToken,
    ) -> Result<Vec<u8>, DownloadError> {
        let parsed_url = parse_url(url)?;
        let header_map = build_header_map(headers)?;

        let mut attempt = 0;
        loop {
            if cancel.is_cancelled() {
                return Err(DownloadError::Cancelled);
            }

            let mut request = self.client.get(parsed_url.clone()).headers(header_map.clone());
            if let Some((start, len)) = byte_range {
                let end = start.saturating_add(len.saturating_sub(1));
                request = request.header(RANGE, format!("bytes={start}-{end}"));
            }

            let outcome = tokio::select! {
                _ = cancel.cancelled() => Err(DownloadError::Cancelled),
                res = async {
                    let response = request.send().await?;
                    let status = response.status();
                    if !status.is_success() {
                        return Err(DownloadError::from_status(status.as_u16(), url.to_owned()));
                    }
                    let body = response.bytes().await?;
                    Ok(body.to_vec())
                } => res,
            };

            match outcome {
                Ok(data) => return Ok(data),
                Err(err) if err.is_retryable() && attempt < self.max_retries => {
                    attempt += 1;
                    sleep_backoff(self.retry_base_delay, attempt, cancel).await?;
                }
                Err(err) => return Err(err),
            }
        }
    }

    pub async fn download_to_file<F>(
        &self,
        url: &str,
        headers: &[HttpHeader],
        target_path: &Path,
        byte_range: Option<(u64, u64)>,
        cancel: &CancellationToken,
        mut on_progress: F,
    ) -> Result<TransferResult, DownloadError>
    where
        F: FnMut(u64, Option<u64>),
    {
        if cancel.is_cancelled() {
            return Err(DownloadError::Cancelled);
        }

        if let Ok(meta) = fs::metadata(target_path).await {
            if meta.is_file() && meta.len() > 0 {
                on_progress(meta.len(), Some(meta.len()));
                return Ok(TransferResult {
                    bytes_on_disk: meta.len(),
                    total_bytes: Some(meta.len()),
                    reused_existing: true,
                });
            }
        }

        if let Some(parent) = target_path.parent() {
            if !parent.as_os_str().is_empty() {
                fs::create_dir_all(parent).await?;
            }
        }

        let parsed_url = parse_url(url)?;
        let header_map = build_header_map(headers)?;
        let part_path = part_path_for(target_path);

        let mut attempt = 0;
        let mut reset_range_once = false;
        loop {
            if cancel.is_cancelled() {
                return Err(DownloadError::Cancelled);
            }

            let existing_len = match fs::metadata(&part_path).await {
                Ok(meta) if meta.is_file() => meta.len(),
                _ => 0,
            };

            let result = self
                .download_attempt(
                    &parsed_url,
                    url,
                    &header_map,
                    &part_path,
                    target_path,
                    existing_len,
                    byte_range,
                    cancel,
                    &mut on_progress,
                )
                .await;

            match result {
                Ok(res) => return Ok(res),
                Err(DownloadError::HttpStatus { status: 416, .. }) if !reset_range_once => {
                    reset_range_once = true;
                    let _ = fs::remove_file(&part_path).await;
                }
                Err(err) if err.is_retryable() && attempt < self.max_retries => {
                    attempt += 1;
                    sleep_backoff(self.retry_base_delay, attempt, cancel).await?;
                }
                Err(err) => return Err(err),
            }
        }
    }

    #[allow(clippy::too_many_arguments)]
    async fn download_attempt<F>(
        &self,
        parsed_url: &Url,
        raw_url: &str,
        header_map: &HeaderMap,
        part_path: &Path,
        target_path: &Path,
        existing_len: u64,
        byte_range: Option<(u64, u64)>,
        cancel: &CancellationToken,
        on_progress: &mut F,
    ) -> Result<TransferResult, DownloadError>
    where
        F: FnMut(u64, Option<u64>),
    {
        let mut request = self.client.get(parsed_url.clone()).headers(header_map.clone());
        let range_header = match byte_range {
            Some((start, len)) => {
                let effective_start = start.saturating_add(existing_len);
                let end = start.saturating_add(len.saturating_sub(1));
                if effective_start > end {
                    let _ = fs::remove_file(part_path).await;
                    Some(format!("bytes={start}-{end}"))
                } else {
                    Some(format!("bytes={effective_start}-{end}"))
                }
            }
            None if existing_len > 0 => Some(format!("bytes={existing_len}-")),
            None => None,
        };

        if let Some(value) = range_header {
            request = request.header(RANGE, value);
        }

        let response = tokio::select! {
            _ = cancel.cancelled() => return Err(DownloadError::Cancelled),
            res = request.send() => res?,
        };

        let status = response.status();
        if status == StatusCode::RANGE_NOT_SATISFIABLE {
            return Err(DownloadError::HttpStatus {
                status: 416,
                url: raw_url.to_owned(),
                retryable: false,
            });
        }
        if !status.is_success() {
            return Err(DownloadError::from_status(status.as_u16(), raw_url.to_owned()));
        }

        let append = status == StatusCode::PARTIAL_CONTENT && existing_len > 0;
        let mut downloaded = if append { existing_len } else { 0 };
        let total_bytes = if let Some((_, len)) = byte_range {
            Some(len)
        } else if append {
            parse_content_range_total(response.headers().get(CONTENT_RANGE))
                .or_else(|| response.content_length().map(|rem| existing_len + rem))
        } else {
            response.content_length()
        };

        let mut file = if append {
            OpenOptions::new()
                .create(true)
                .append(true)
                .open(part_path)
                .await?
        } else {
            OpenOptions::new()
                .create(true)
                .write(true)
                .truncate(true)
                .open(part_path)
                .await?
        };

        on_progress(downloaded, total_bytes);

        let mut stream = response.bytes_stream();
        loop {
            let next_chunk = tokio::select! {
                _ = cancel.cancelled() => {
                    let _ = file.flush().await;
                    return Err(DownloadError::Cancelled);
                }
                chunk = stream.next() => chunk,
            };

            match next_chunk {
                Some(Ok(bytes)) => {
                    file.write_all(&bytes).await?;
                    downloaded = downloaded.saturating_add(bytes.len() as u64);
                    on_progress(downloaded, total_bytes);
                }
                Some(Err(err)) => {
                    let _ = file.flush().await;
                    return Err(err.into());
                }
                None => break,
            }
        }

        file.flush().await?;
        file.sync_all().await?;
        drop(file);

        fs::rename(part_path, target_path).await?;
        Ok(TransferResult {
            bytes_on_disk: downloaded,
            total_bytes: total_bytes.or(Some(downloaded)),
            reused_existing: false,
        })
    }
}

pub fn part_path_for(target: &Path) -> PathBuf {
    let mut os_name = target.file_name().unwrap_or_default().to_os_string();
    os_name.push(".part");
    target.with_file_name(os_name)
}

pub fn parse_url(raw: &str) -> Result<Url, DownloadError> {
    Url::parse(raw).map_err(|source| DownloadError::InvalidUrl {
        url: raw.to_owned(),
        source,
    })
}

pub fn build_header_map(headers: &[HttpHeader]) -> Result<HeaderMap, DownloadError> {
    let mut map = HeaderMap::new();
    for header in headers {
        let name = HeaderName::from_bytes(header.name.trim().as_bytes())
            .map_err(|e| DownloadError::InvalidRequest(format!("invalid header name '{}': {e}", header.name)))?;
        let value = HeaderValue::from_str(&header.value)
            .map_err(|e| DownloadError::InvalidRequest(format!("invalid header value for '{}': {e}", header.name)))?;
        map.append(name, value);
    }
    Ok(map)
}

fn parse_content_range_total(header: Option<&HeaderValue>) -> Option<u64> {
    let value = header?.to_str().ok()?;
    let total = value.rsplit('/').next()?;
    if total == "*" {
        None
    } else {
        total.parse::<u64>().ok()
    }
}

async fn sleep_backoff(
    base_delay: Duration,
    attempt: u32,
    cancel: &CancellationToken,
) -> Result<(), DownloadError> {
    let shift = attempt.saturating_sub(1).min(5);
    let delay = base_delay.saturating_mul(1u32 << shift);
    tokio::select! {
        _ = cancel.cancelled() => Err(DownloadError::Cancelled),
        _ = tokio::time::sleep(delay) => Ok(()),
    }
}
