//! SY-specific file

use std::sync::{Arc, Mutex};

use rorayomi_download_engine as core;
use thiserror::Error;
use tokio::runtime::Runtime;
use tokio::task::JoinHandle;

mod adblock_engine;
pub use adblock_engine::AdblockEngineHandle;
mod image_decoder;
pub use image_decoder::{decode_extended_image, detect_extended_image_format, FfiDecodedImage};

uniffi::setup_scaffolding!();

#[derive(Debug, Error, uniffi::Error)]
pub enum FfiDownloadError {
    #[error("{detail}")]
    Engine { detail: String },
}

impl From<core::DownloadError> for FfiDownloadError {
    fn from(err: core::DownloadError) -> Self {
        Self::Engine {
            detail: err.to_string(),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiHttpHeader {
    pub name: String,
    pub value: String,
}

#[derive(Debug, Clone, Copy, uniffi::Enum)]
pub enum FfiMediaKind {
    Manga,
    Anime,
}

#[derive(Debug, Clone, Copy, uniffi::Enum)]
pub enum FfiHlsOutputMode {
    Segments,
    ConcatenatedTs,
    ConcatenatedWithRemux,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiPageRequest {
    pub index: u32,
    pub url: String,
    pub headers: Vec<FfiHttpHeader>,
    pub filename: String,
}

#[derive(Debug, Clone, uniffi::Enum)]
pub enum FfiJobPayload {
    MangaPages {
        pages: Vec<FfiPageRequest>,
        output_dir: String,
    },
    DirectFile {
        url: String,
        headers: Vec<FfiHttpHeader>,
        output_path: String,
    },
    HlsStream {
        playlist_url: String,
        headers: Vec<FfiHttpHeader>,
        output_dir: String,
        output_stem: String,
        preferred_height: Option<u32>,
        output_mode: FfiHlsOutputMode,
    },
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiJobRequest {
    pub id: String,
    pub label: String,
    pub priority: i32,
    pub payload: FfiJobPayload,
}

#[derive(Debug, Clone, uniffi::Enum)]
pub enum FfiJobState {
    Queued,
    Running,
    Paused,
    Completed,
    Cancelled,
    Failed { retryable: bool, message: String },
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiJobProgress {
    pub completed_units: u32,
    pub total_units: u32,
    pub downloaded_bytes: u64,
    pub total_bytes: Option<u64>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiJobOutput {
    pub primary_path: String,
    pub needs_remux: bool,
    pub remux_target_path: Option<String>,
    pub artifact_paths: Vec<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiDownloadJobRecord {
    pub id: String,
    pub label: String,
    pub media_kind: FfiMediaKind,
    pub priority: i32,
    pub created_order: u64,
    pub state: FfiJobState,
    pub progress: FfiJobProgress,
    pub output: Option<FfiJobOutput>,
    pub attempt: u32,
}

#[derive(Debug, Clone, uniffi::Enum)]
pub enum FfiDownloadEvent {
    JobAdded {
        job: FfiDownloadJobRecord,
    },
    JobRemoved {
        job_id: String,
    },
    Progress {
        job_id: String,
        progress: FfiJobProgress,
    },
    StateChanged {
        job_id: String,
        state: FfiJobState,
        output: Option<FfiJobOutput>,
    },
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiEngineConfig {
    pub state_file: String,
    pub max_concurrent_jobs: u32,
    pub max_concurrent_per_host: u32,
    pub max_segments_per_job: u32,
    pub max_retries: u32,
    pub retry_base_delay_ms: u64,
    pub connect_timeout_ms: u64,
    pub read_timeout_ms: u64,
}

#[uniffi::export(callback_interface)]
pub trait DownloadEventListener: Send + Sync {
    fn on_event(&self, event: FfiDownloadEvent);
}

#[derive(uniffi::Object)]
pub struct DownloadEngineHandle {
    runtime: Runtime,
    engine: Arc<core::DownloadEngine>,
    listener_task: Mutex<Option<JoinHandle<()>>>,
}

#[uniffi::export]
impl DownloadEngineHandle {
    #[uniffi::constructor]
    pub fn open(config: FfiEngineConfig) -> Result<Arc<Self>, FfiDownloadError> {
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()
            .map_err(|e| FfiDownloadError::Engine {
                detail: format!("failed to build tokio runtime: {e}"),
            })?;

        let core_config = core::EngineConfig {
            state_file: config.state_file.into(),
            max_concurrent_jobs: config.max_concurrent_jobs as usize,
            max_concurrent_per_host: config.max_concurrent_per_host as usize,
            max_segments_per_job: config.max_segments_per_job as usize,
            max_retries: config.max_retries,
            retry_base_delay_ms: config.retry_base_delay_ms,
            connect_timeout_ms: config.connect_timeout_ms,
            read_timeout_ms: config.read_timeout_ms,
        };

        let engine = runtime.block_on(core::DownloadEngine::open(core_config))?;
        Ok(Arc::new(Self {
            runtime,
            engine,
            listener_task: Mutex::new(None),
        }))
    }

    pub fn set_event_listener(&self, listener: Option<Box<dyn DownloadEventListener>>) {
        let mut slot = self.listener_task.lock().expect("listener mutex poisoned");
        if let Some(prev) = slot.take() {
            prev.abort();
        }
        if let Some(cb) = listener {
            let mut rx = self.engine.subscribe();
            let handle = self.runtime.spawn(async move {
                loop {
                    match rx.recv().await {
                        Ok(event) => cb.on_event(event.into()),
                        Err(tokio::sync::broadcast::error::RecvError::Lagged(_)) => continue,
                        Err(tokio::sync::broadcast::error::RecvError::Closed) => break,
                    }
                }
            });
            *slot = Some(handle);
        }
    }

    pub fn start(&self) {
        self.runtime.block_on(self.engine.start());
    }

    pub fn shutdown(&self) {
        if let Some(task) = self
            .listener_task
            .lock()
            .expect("listener mutex poisoned")
            .take()
        {
            task.abort();
        }
        self.runtime.block_on(self.engine.shutdown());
    }

    pub fn enqueue(&self, request: FfiJobRequest) -> Result<FfiDownloadJobRecord, FfiDownloadError> {
        let record = self.runtime.block_on(self.engine.enqueue(request.into()))?;
        Ok(record.into())
    }

    pub fn pause(&self, job_id: String) -> Result<(), FfiDownloadError> {
        self.runtime.block_on(self.engine.pause(&job_id))?;
        Ok(())
    }

    pub fn resume(&self, job_id: String) -> Result<(), FfiDownloadError> {
        self.runtime.block_on(self.engine.resume(&job_id))?;
        Ok(())
    }

    pub fn cancel(&self, job_id: String) -> Result<(), FfiDownloadError> {
        self.runtime.block_on(self.engine.cancel(&job_id))?;
        Ok(())
    }

    pub fn remove(&self, job_id: String) -> Result<(), FfiDownloadError> {
        self.runtime.block_on(self.engine.remove(&job_id))?;
        Ok(())
    }

    pub fn list_jobs(&self) -> Vec<FfiDownloadJobRecord> {
        self.runtime
            .block_on(self.engine.list_jobs())
            .into_iter()
            .map(Into::into)
            .collect()
    }

    pub fn get_job(&self, job_id: String) -> Option<FfiDownloadJobRecord> {
        self.runtime
            .block_on(self.engine.get_job(&job_id))
            .map(Into::into)
    }
}

impl From<FfiHttpHeader> for core::HttpHeader {
    fn from(h: FfiHttpHeader) -> Self {
        Self {
            name: h.name,
            value: h.value,
        }
    }
}

impl From<FfiHlsOutputMode> for core::HlsOutputMode {
    fn from(m: FfiHlsOutputMode) -> Self {
        match m {
            FfiHlsOutputMode::Segments => Self::Segments,
            FfiHlsOutputMode::ConcatenatedTs => Self::ConcatenatedTs,
            FfiHlsOutputMode::ConcatenatedWithRemux => Self::ConcatenatedWithRemux,
        }
    }
}

impl From<FfiPageRequest> for core::PageRequest {
    fn from(p: FfiPageRequest) -> Self {
        Self {
            index: p.index,
            url: p.url,
            headers: p.headers.into_iter().map(Into::into).collect(),
            filename: p.filename,
        }
    }
}

impl From<FfiJobPayload> for core::JobPayload {
    fn from(p: FfiJobPayload) -> Self {
        match p {
            FfiJobPayload::MangaPages { pages, output_dir } => Self::MangaPages {
                pages: pages.into_iter().map(Into::into).collect(),
                output_dir,
            },
            FfiJobPayload::DirectFile {
                url,
                headers,
                output_path,
            } => Self::DirectFile {
                url,
                headers: headers.into_iter().map(Into::into).collect(),
                output_path,
            },
            FfiJobPayload::HlsStream {
                playlist_url,
                headers,
                output_dir,
                output_stem,
                preferred_height,
                output_mode,
            } => Self::HlsStream {
                playlist_url,
                headers: headers.into_iter().map(Into::into).collect(),
                output_dir,
                output_stem,
                preferred_height,
                output_mode: output_mode.into(),
            },
        }
    }
}

impl From<FfiJobRequest> for core::JobRequest {
    fn from(r: FfiJobRequest) -> Self {
        Self {
            id: r.id,
            label: r.label,
            priority: r.priority,
            payload: r.payload.into(),
        }
    }
}

impl From<core::MediaKind> for FfiMediaKind {
    fn from(k: core::MediaKind) -> Self {
        match k {
            core::MediaKind::Manga => Self::Manga,
            core::MediaKind::Anime => Self::Anime,
        }
    }
}

impl From<core::JobState> for FfiJobState {
    fn from(s: core::JobState) -> Self {
        match s {
            core::JobState::Queued => Self::Queued,
            core::JobState::Running => Self::Running,
            core::JobState::Paused => Self::Paused,
            core::JobState::Completed => Self::Completed,
            core::JobState::Cancelled => Self::Cancelled,
            core::JobState::Failed { retryable, message } => Self::Failed { retryable, message },
        }
    }
}

impl From<core::JobProgress> for FfiJobProgress {
    fn from(p: core::JobProgress) -> Self {
        Self {
            completed_units: p.completed_units,
            total_units: p.total_units,
            downloaded_bytes: p.downloaded_bytes,
            total_bytes: p.total_bytes,
        }
    }
}

impl From<core::JobOutput> for FfiJobOutput {
    fn from(o: core::JobOutput) -> Self {
        Self {
            primary_path: o.primary_path,
            needs_remux: o.needs_remux,
            remux_target_path: o.remux_target_path,
            artifact_paths: o.artifact_paths,
        }
    }
}

impl From<core::DownloadJobRecord> for FfiDownloadJobRecord {
    fn from(j: core::DownloadJobRecord) -> Self {
        Self {
            id: j.id,
            label: j.label,
            media_kind: j.media_kind.into(),
            priority: j.priority,
            created_order: j.created_order,
            state: j.state.into(),
            progress: j.progress.into(),
            output: j.output.map(Into::into),
            attempt: j.attempt,
        }
    }
}

impl From<core::DownloadEvent> for FfiDownloadEvent {
    fn from(e: core::DownloadEvent) -> Self {
        match e {
            core::DownloadEvent::JobAdded(job) => Self::JobAdded { job: job.into() },
            core::DownloadEvent::JobRemoved { job_id } => Self::JobRemoved { job_id },
            core::DownloadEvent::Progress { job_id, progress } => Self::Progress {
                job_id,
                progress: progress.into(),
            },
            core::DownloadEvent::StateChanged {
                job_id,
                state,
                output,
            } => Self::StateChanged {
                job_id,
                state: state.into(),
                output: output.map(Into::into),
            },
        }
    }
}
