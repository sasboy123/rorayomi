//! SY-specific file

use std::path::PathBuf;

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct HttpHeader {
    pub name: String,
    pub value: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum MediaKind {
    Manga,
    Anime,
}

/// Controls how completed HLS downloads are materialized on disk.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
pub enum HlsOutputMode {
    /// Keep decrypted segment files alongside a rewritten local `playlist.m3u8`.
    Segments,
    /// Concatenate MPEG-TS segments into `<stem>.ts` (or fMP4 init + segments into `<stem>.mp4`).
    #[default]
    ConcatenatedTs,
    /// Concatenate as above and flag `<stem>.ts` outputs as needing a host remux to `<stem>.mp4`.
    /// fMP4 streams already produce `.mp4` directly and do not require remuxing.
    ConcatenatedWithRemux,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PageRequest {
    pub index: u32,
    pub url: String,
    pub headers: Vec<HttpHeader>,
    pub filename: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub enum JobPayload {
    MangaPages {
        pages: Vec<PageRequest>,
        output_dir: String,
    },
    DirectFile {
        url: String,
        headers: Vec<HttpHeader>,
        output_path: String,
    },
    HlsStream {
        playlist_url: String,
        headers: Vec<HttpHeader>,
        output_dir: String,
        output_stem: String,
        preferred_height: Option<u32>,
        output_mode: HlsOutputMode,
    },
}

impl JobPayload {
    pub fn media_kind(&self) -> MediaKind {
        match self {
            Self::MangaPages { .. } => MediaKind::Manga,
            Self::DirectFile { .. } | Self::HlsStream { .. } => MediaKind::Anime,
        }
    }

    pub fn primary_url(&self) -> Option<&str> {
        match self {
            Self::MangaPages { pages, .. } => pages.first().map(|p| p.url.as_str()),
            Self::DirectFile { url, .. } => Some(url.as_str()),
            Self::HlsStream { playlist_url, .. } => Some(playlist_url.as_str()),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct JobRequest {
    pub id: String,
    pub label: String,
    #[serde(default)]
    pub priority: i32,
    pub payload: JobPayload,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub enum JobState {
    Queued,
    Running,
    Paused,
    Completed,
    Cancelled,
    Failed { retryable: bool, message: String },
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct JobProgress {
    pub completed_units: u32,
    pub total_units: u32,
    pub downloaded_bytes: u64,
    pub total_bytes: Option<u64>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct JobOutput {
    pub primary_path: String,
    pub needs_remux: bool,
    pub remux_target_path: Option<String>,
    pub artifact_paths: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DownloadJobRecord {
    pub id: String,
    pub label: String,
    pub media_kind: MediaKind,
    pub priority: i32,
    pub created_order: u64,
    pub state: JobState,
    pub progress: JobProgress,
    pub output: Option<JobOutput>,
    pub attempt: u32,
    pub payload: JobPayload,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum DownloadEvent {
    JobAdded(DownloadJobRecord),
    JobRemoved {
        job_id: String,
    },
    Progress {
        job_id: String,
        progress: JobProgress,
    },
    StateChanged {
        job_id: String,
        state: JobState,
        output: Option<JobOutput>,
    },
}

#[derive(Debug, Clone)]
pub struct EngineConfig {
    pub state_file: PathBuf,
    pub max_concurrent_jobs: usize,
    pub max_concurrent_per_host: usize,
    pub max_segments_per_job: usize,
    pub max_retries: u32,
    pub retry_base_delay_ms: u64,
    pub connect_timeout_ms: u64,
    pub read_timeout_ms: u64,
}

impl EngineConfig {
    pub fn new(state_file: impl Into<PathBuf>) -> Self {
        Self {
            state_file: state_file.into(),
            max_concurrent_jobs: 3,
            max_concurrent_per_host: 2,
            max_segments_per_job: 4,
            max_retries: 3,
            retry_base_delay_ms: 500,
            connect_timeout_ms: 15_000,
            read_timeout_ms: 30_000,
        }
    }
}
