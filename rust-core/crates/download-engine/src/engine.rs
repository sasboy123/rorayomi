//! SY-specific file

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;

use tokio::fs;
use tokio::sync::{broadcast, Mutex, Notify, Semaphore};
use tokio::task::JoinSet;
use tokio_util::sync::CancellationToken;
use url::Url;

use crate::error::DownloadError;
use crate::hls::{
    decrypt_aes128_cbc, fetch_encryption_keys, finalize_hls_output, resolve_media_playlist,
    sequence_iv, EncryptionMethod,
};
use crate::http::{parse_url, part_path_for, HttpFetcher};
use crate::models::{
    DownloadEvent, DownloadJobRecord, EngineConfig, HlsOutputMode, HttpHeader, JobOutput,
    JobPayload, JobProgress, JobRequest, JobState, PageRequest,
};
use crate::store::{QueueSnapshot, QueueStore};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum StopIntent {
    Pause,
    Cancel,
}

struct RunningJob {
    token: CancellationToken,
    intent: Option<StopIntent>,
}

struct EngineState {
    next_order: u64,
    jobs: HashMap<String, DownloadJobRecord>,
    running: HashMap<String, RunningJob>,
    host_limits: HashMap<String, Arc<Semaphore>>,
    started: bool,
}

impl EngineState {
    fn to_snapshot(&self) -> QueueSnapshot {
        let mut jobs: Vec<DownloadJobRecord> = self.jobs.values().cloned().collect();
        jobs.sort_by_key(|j| (std::cmp::Reverse(j.priority), j.created_order));
        QueueSnapshot {
            version: QueueSnapshot::CURRENT_VERSION,
            next_order: self.next_order,
            jobs,
        }
    }

    fn host_semaphore(&mut self, host: &str, max_per_host: usize) -> Arc<Semaphore> {
        self.host_limits
            .entry(host.to_owned())
            .or_insert_with(|| Arc::new(Semaphore::new(max_per_host.max(1))))
            .clone()
    }
}

pub struct DownloadEngine {
    config: EngineConfig,
    fetcher: HttpFetcher,
    store: QueueStore,
    state: Arc<Mutex<EngineState>>,
    events: broadcast::Sender<DownloadEvent>,
    scheduler_wake: Arc<Notify>,
    shutdown: CancellationToken,
}

impl DownloadEngine {
    pub async fn open(config: EngineConfig) -> Result<Arc<Self>, DownloadError> {
        let fetcher = HttpFetcher::new(&config)?;
        let store = QueueStore::new(&config.state_file);
        let snapshot = store.load().await?;
        let jobs = snapshot
            .jobs
            .into_iter()
            .map(|job| (job.id.clone(), job))
            .collect();

        let (events, _) = broadcast::channel(256);
        let engine = Arc::new(Self {
            config,
            fetcher,
            store,
            state: Arc::new(Mutex::new(EngineState {
                next_order: snapshot.next_order,
                jobs,
                running: HashMap::new(),
                host_limits: HashMap::new(),
                started: false,
            })),
            events,
            scheduler_wake: Arc::new(Notify::new()),
            shutdown: CancellationToken::new(),
        });

        Ok(engine)
    }

    pub fn subscribe(&self) -> broadcast::Receiver<DownloadEvent> {
        self.events.subscribe()
    }

    pub async fn start(self: &Arc<Self>) {
        let mut state = self.state.lock().await;
        if state.started {
            return;
        }
        state.started = true;
        drop(state);

        let engine = Arc::clone(self);
        tokio::spawn(async move {
            engine.scheduler_loop().await;
        });
        self.scheduler_wake.notify_one();
    }

    pub async fn shutdown(&self) {
        self.shutdown.cancel();
        let tokens: Vec<CancellationToken> = {
            let mut state = self.state.lock().await;
            state
                .running
                .values_mut()
                .map(|r| {
                    r.intent = Some(StopIntent::Pause);
                    r.token.clone()
                })
                .collect()
        };
        for token in tokens {
            token.cancel();
        }
        self.scheduler_wake.notify_waiters();
    }

    pub async fn enqueue(&self, request: JobRequest) -> Result<DownloadJobRecord, DownloadError> {
        validate_request(&request)?;

        let (record, snapshot) = {
            let mut state = self.state.lock().await;
            if let Some(existing) = state.jobs.get(&request.id) {
                return Ok(existing.clone());
            }

            let created_order = state.next_order;
            state.next_order = state.next_order.saturating_add(1);
            let total_units = match &request.payload {
                JobPayload::MangaPages { pages, .. } => pages.len() as u32,
                JobPayload::DirectFile { .. } => 1,
                JobPayload::HlsStream { .. } => 0,
            };

            let record = DownloadJobRecord {
                id: request.id,
                label: request.label,
                media_kind: request.payload.media_kind(),
                priority: request.priority,
                created_order,
                state: JobState::Queued,
                progress: JobProgress {
                    completed_units: 0,
                    total_units,
                    downloaded_bytes: 0,
                    total_bytes: None,
                },
                output: None,
                attempt: 0,
                payload: request.payload,
            };
            state.jobs.insert(record.id.clone(), record.clone());
            (record, state.to_snapshot())
        };

        self.store.save(&snapshot).await?;
        let _ = self.events.send(DownloadEvent::JobAdded(record.clone()));
        self.scheduler_wake.notify_one();
        Ok(record)
    }

    pub async fn pause(&self, job_id: &str) -> Result<(), DownloadError> {
        let snapshot = {
            let mut state = self.state.lock().await;
            let job = state
                .jobs
                .get_mut(job_id)
                .ok_or_else(|| DownloadError::NotFound(job_id.to_owned()))?;
            match job.state {
                JobState::Queued => {
                    job.state = JobState::Paused;
                    Some(state.to_snapshot())
                }
                JobState::Running => {
                    if let Some(running) = state.running.get_mut(job_id) {
                        running.intent = Some(StopIntent::Pause);
                        running.token.cancel();
                    }
                    None
                }
                JobState::Paused => None,
                _ => {
                    return Err(DownloadError::InvalidState {
                        job_id: job_id.to_owned(),
                        reason: format!("cannot pause job in state {:?}", job.state),
                    });
                }
            }
        };

        if let Some(snap) = snapshot {
            self.store.save(&snap).await?;
            let _ = self.events.send(DownloadEvent::StateChanged {
                job_id: job_id.to_owned(),
                state: JobState::Paused,
                output: None,
            });
        }
        Ok(())
    }

    pub async fn resume(&self, job_id: &str) -> Result<(), DownloadError> {
        let snapshot = {
            let mut state = self.state.lock().await;
            let job = state
                .jobs
                .get_mut(job_id)
                .ok_or_else(|| DownloadError::NotFound(job_id.to_owned()))?;
            match job.state {
                JobState::Paused | JobState::Failed { .. } | JobState::Cancelled => {
                    job.state = JobState::Queued;
                    state.to_snapshot()
                }
                JobState::Queued | JobState::Running => return Ok(()),
                JobState::Completed => {
                    return Err(DownloadError::InvalidState {
                        job_id: job_id.to_owned(),
                        reason: "job is already completed".to_owned(),
                    });
                }
            }
        };

        self.store.save(&snapshot).await?;
        let _ = self.events.send(DownloadEvent::StateChanged {
            job_id: job_id.to_owned(),
            state: JobState::Queued,
            output: None,
        });
        self.scheduler_wake.notify_one();
        Ok(())
    }

    pub async fn cancel(&self, job_id: &str) -> Result<(), DownloadError> {
        let snapshot = {
            let mut state = self.state.lock().await;
            let job = state
                .jobs
                .get_mut(job_id)
                .ok_or_else(|| DownloadError::NotFound(job_id.to_owned()))?;
            match job.state {
                JobState::Running => {
                    if let Some(running) = state.running.get_mut(job_id) {
                        running.intent = Some(StopIntent::Cancel);
                        running.token.cancel();
                    }
                    None
                }
                JobState::Queued | JobState::Paused | JobState::Failed { .. } => {
                    job.state = JobState::Cancelled;
                    Some(state.to_snapshot())
                }
                JobState::Cancelled => None,
                JobState::Completed => {
                    return Err(DownloadError::InvalidState {
                        job_id: job_id.to_owned(),
                        reason: "cannot cancel completed job".to_owned(),
                    });
                }
            }
        };

        if let Some(snap) = snapshot {
            self.store.save(&snap).await?;
            let _ = self.events.send(DownloadEvent::StateChanged {
                job_id: job_id.to_owned(),
                state: JobState::Cancelled,
                output: None,
            });
        }
        Ok(())
    }

    pub async fn remove(&self, job_id: &str) -> Result<(), DownloadError> {
        let (snapshot, cancel_token) = {
            let mut state = self.state.lock().await;
            if !state.jobs.contains_key(job_id) {
                return Err(DownloadError::NotFound(job_id.to_owned()));
            }
            let token = state.running.remove(job_id).map(|r| r.token);
            state.jobs.remove(job_id);
            (state.to_snapshot(), token)
        };

        if let Some(token) = cancel_token {
            token.cancel();
        }
        self.store.save(&snapshot).await?;
        let _ = self.events.send(DownloadEvent::JobRemoved {
            job_id: job_id.to_owned(),
        });
        Ok(())
    }

    pub async fn list_jobs(&self) -> Vec<DownloadJobRecord> {
        self.state.lock().await.to_snapshot().jobs
    }

    pub async fn get_job(&self, job_id: &str) -> Option<DownloadJobRecord> {
        self.state.lock().await.jobs.get(job_id).cloned()
    }

    async fn scheduler_loop(self: Arc<Self>) {
        loop {
            if self.shutdown.is_cancelled() {
                break;
            }

            let to_spawn = self.pick_next_jobs().await;
            for (job, token, host_sem) in to_spawn {
                let engine = Arc::clone(&self);
                tokio::spawn(async move {
                    let _permit = tokio::select! {
                        _ = token.cancelled() => None,
                        permit = host_sem.acquire_owned() => permit.ok(),
                    };

                    if _permit.is_none() || token.is_cancelled() {
                        engine
                            .finish_job(&job.id, Err(DownloadError::Cancelled))
                            .await;
                        return;
                    }

                    let result = engine.execute_job(&job, &token).await;
                    engine.finish_job(&job.id, result).await;
                });
            }

            tokio::select! {
                _ = self.shutdown.cancelled() => break,
                _ = self.scheduler_wake.notified() => {}
            }
        }
    }

    async fn pick_next_jobs(&self) -> Vec<(DownloadJobRecord, CancellationToken, Arc<Semaphore>)> {
        let mut selected = Vec::new();
        let snapshot = {
            let mut state = self.state.lock().await;
            let capacity = self
                .config
                .max_concurrent_jobs
                .saturating_sub(state.running.len());
            if capacity == 0 {
                return selected;
            }

            let mut candidates: Vec<(String, i32, u64)> = state
                .jobs
                .values()
                .filter(|j| matches!(j.state, JobState::Queued) && !state.running.contains_key(&j.id))
                .map(|j| (j.id.clone(), j.priority, j.created_order))
                .collect();
            candidates.sort_by_key(|(_, prio, order)| (std::cmp::Reverse(*prio), *order));

            for (job_id, _, _) in candidates.into_iter().take(capacity) {
                let token = CancellationToken::new();
                let (job_clone, host_key) = {
                    let job = state.jobs.get_mut(&job_id).expect("candidate exists");
                    job.state = JobState::Running;
                    job.attempt = job.attempt.saturating_add(1);
                    let host = job
                        .payload
                        .primary_url()
                        .and_then(|u| Url::parse(u).ok())
                        .and_then(|u| u.host_str().map(str::to_owned))
                        .unwrap_or_else(|| "default".to_owned());
                    (job.clone(), host)
                };
                let sem = state.host_semaphore(&host_key, self.config.max_concurrent_per_host);
                state.running.insert(
                    job_id.clone(),
                    RunningJob {
                        token: token.clone(),
                        intent: None,
                    },
                );
                selected.push((job_clone, token, sem));
            }

            if selected.is_empty() {
                None
            } else {
                Some(state.to_snapshot())
            }
        };

        if let Some(snap) = snapshot {
            let _ = self.store.save(&snap).await;
            for (job, _, _) in &selected {
                let _ = self.events.send(DownloadEvent::StateChanged {
                    job_id: job.id.clone(),
                    state: JobState::Running,
                    output: None,
                });
            }
        }

        selected
    }

    async fn finish_job(&self, job_id: &str, result: Result<JobOutput, DownloadError>) {
        let update = {
            let mut state = self.state.lock().await;
            let stop_intent = state.running.remove(job_id).and_then(|r| r.intent);
            let Some(job) = state.jobs.get_mut(job_id) else {
                return;
            };

            let (new_state, output) = match result {
                Ok(out) => {
                    if job.progress.total_units > 0 {
                        job.progress.completed_units = job.progress.total_units;
                    }
                    job.output = Some(out.clone());
                    (JobState::Completed, Some(out))
                }
                Err(DownloadError::Cancelled) => match stop_intent {
                    Some(StopIntent::Pause) => (JobState::Paused, None),
                    Some(StopIntent::Cancel) | None => (JobState::Cancelled, None),
                },
                Err(err) => (
                    JobState::Failed {
                        retryable: err.is_retryable(),
                        message: err.to_string(),
                    },
                    None,
                ),
            };
            job.state = new_state.clone();
            (new_state, output, state.to_snapshot())
        };

        let _ = self.store.save(&update.2).await;
        let _ = self.events.send(DownloadEvent::StateChanged {
            job_id: job_id.to_owned(),
            state: update.0,
            output: update.1,
        });
        self.scheduler_wake.notify_one();
    }

    async fn emit_progress(&self, job_id: &str, progress: JobProgress) {
        {
            let mut state = self.state.lock().await;
            if let Some(job) = state.jobs.get_mut(job_id) {
                job.progress = progress.clone();
            }
        }
        let _ = self.events.send(DownloadEvent::Progress {
            job_id: job_id.to_owned(),
            progress,
        });
    }

    async fn execute_job(
        &self,
        job: &DownloadJobRecord,
        cancel: &CancellationToken,
    ) -> Result<JobOutput, DownloadError> {
        match &job.payload {
            JobPayload::MangaPages { pages, output_dir } => {
                self.execute_manga_pages(&job.id, pages, Path::new(output_dir), cancel)
                    .await
            }
            JobPayload::DirectFile {
                url,
                headers,
                output_path,
            } => {
                self.execute_direct_file(&job.id, url, headers, Path::new(output_path), cancel)
                    .await
            }
            JobPayload::HlsStream {
                playlist_url,
                headers,
                output_dir,
                output_stem,
                preferred_height,
                output_mode,
            } => {
                self.execute_hls_stream(
                    &job.id,
                    playlist_url,
                    headers,
                    Path::new(output_dir),
                    output_stem,
                    *preferred_height,
                    *output_mode,
                    cancel,
                )
                .await
            }
        }
    }

    async fn execute_manga_pages(
        &self,
        job_id: &str,
        pages: &[PageRequest],
        output_dir: &Path,
        cancel: &CancellationToken,
    ) -> Result<JobOutput, DownloadError> {
        fs::create_dir_all(output_dir).await?;
        let total_units = pages.len() as u32;
        let completed_units = Arc::new(AtomicU64::new(0));
        let total_bytes = Arc::new(AtomicU64::new(0));
        let sem = Arc::new(Semaphore::new(self.config.max_segments_per_job.max(1)));

        let mut join_set = JoinSet::new();
        for page in pages.iter().cloned() {
            let fetcher = self.fetcher.clone();
            let dir = output_dir.to_path_buf();
            let cancel = cancel.clone();
            let permit_sem = Arc::clone(&sem);
            let completed = Arc::clone(&completed_units);
            let bytes = Arc::clone(&total_bytes);
            let events = self.events.clone();
            let state = Arc::clone(&self.state);
            let job_id = job_id.to_owned();

            join_set.spawn(async move {
                let _permit = tokio::select! {
                    _ = cancel.cancelled() => return Err(DownloadError::Cancelled),
                    p = permit_sem.acquire_owned() => p.map_err(|_| DownloadError::Cancelled)?,
                };
                let target = dir.join(&page.filename);
                let res = fetcher
                    .download_to_file(&page.url, &page.headers, &target, None, &cancel, |_, _| {})
                    .await?;
                let done = completed.fetch_add(1, Ordering::SeqCst) + 1;
                let dl_bytes = bytes.fetch_add(res.bytes_on_disk, Ordering::SeqCst) + res.bytes_on_disk;
                let progress = JobProgress {
                    completed_units: done as u32,
                    total_units,
                    downloaded_bytes: dl_bytes,
                    total_bytes: None,
                };
                {
                    let mut st = state.lock().await;
                    if let Some(j) = st.jobs.get_mut(&job_id) {
                        j.progress = progress.clone();
                    }
                }
                let _ = events.send(DownloadEvent::Progress { job_id, progress });
                Ok::<(u32, String), DownloadError>((page.index, target.to_string_lossy().into_owned()))
            });
        }

        let mut artifacts = Vec::with_capacity(pages.len());
        while let Some(joined) = join_set.join_next().await {
            match joined {
                Ok(Ok(pair)) => artifacts.push(pair),
                Ok(Err(err)) => {
                    join_set.abort_all();
                    return Err(err);
                }
                Err(err) => {
                    join_set.abort_all();
                    return Err(DownloadError::InvalidState {
                        job_id: job_id.to_owned(),
                        reason: format!("page task panicked: {err}"),
                    });
                }
            }
        }

        artifacts.sort_by_key(|(idx, _)| *idx);
        let paths: Vec<String> = artifacts.into_iter().map(|(_, p)| p).collect();
        Ok(JobOutput {
            primary_path: output_dir.to_string_lossy().into_owned(),
            needs_remux: false,
            remux_target_path: None,
            artifact_paths: paths,
        })
    }

    async fn execute_direct_file(
        &self,
        job_id: &str,
        url: &str,
        headers: &[HttpHeader],
        output_path: &Path,
        cancel: &CancellationToken,
    ) -> Result<JobOutput, DownloadError> {
        let last_reported = std::sync::atomic::AtomicU64::new(0);
        let result = self
            .fetcher
            .download_to_file(
                url,
                headers,
                output_path,
                None,
                cancel,
                |downloaded, total| {
                    let prev = last_reported.load(Ordering::Relaxed);
                    // Throttle event churn to 64 KiB steps or final byte.
                    let is_final = total.map(|t| downloaded >= t).unwrap_or(false);
                    if is_final || downloaded.saturating_sub(prev) >= 64 * 1024 {
                        last_reported.store(downloaded, Ordering::Relaxed);
                        let progress = JobProgress {
                            completed_units: u32::from(is_final),
                            total_units: 1,
                            downloaded_bytes: downloaded,
                            total_bytes: total,
                        };
                        let _ = self.events.send(DownloadEvent::Progress {
                            job_id: job_id.to_owned(),
                            progress,
                        });
                    }
                },
            )
            .await?;

        self.emit_progress(
            job_id,
            JobProgress {
                completed_units: 1,
                total_units: 1,
                downloaded_bytes: result.bytes_on_disk,
                total_bytes: result.total_bytes,
            },
        )
        .await;

        let path_str = output_path.to_string_lossy().into_owned();
        Ok(JobOutput {
            primary_path: path_str.clone(),
            needs_remux: false,
            remux_target_path: None,
            artifact_paths: vec![path_str],
        })
    }

    #[allow(clippy::too_many_arguments)]
    async fn execute_hls_stream(
        &self,
        job_id: &str,
        playlist_url: &str,
        headers: &[HttpHeader],
        output_dir: &Path,
        output_stem: &str,
        preferred_height: Option<u32>,
        output_mode: HlsOutputMode,
        cancel: &CancellationToken,
    ) -> Result<JobOutput, DownloadError> {
        fs::create_dir_all(output_dir).await?;
        let (_media_url, playlist) =
            resolve_media_playlist(&self.fetcher, playlist_url, headers, preferred_height, cancel)
                .await?;
        let keys = fetch_encryption_keys(&self.fetcher, &playlist, headers, cancel).await?;

        let total_units = playlist.segments.len() as u32 + u32::from(playlist.init_segment.is_some());
        self.emit_progress(
            job_id,
            JobProgress {
                completed_units: 0,
                total_units,
                downloaded_bytes: 0,
                total_bytes: None,
            },
        )
        .await;

        let completed_units = Arc::new(AtomicU64::new(0));
        let downloaded_bytes = Arc::new(AtomicU64::new(0));

        let init_path = if let Some(init) = &playlist.init_segment {
            let path = output_dir.join(format!("{output_stem}_init.mp4"));
            let res = self
                .fetcher
                .download_to_file(&init.uri, headers, &path, init.byte_range, cancel, |_, _| {})
                .await?;
            let done = completed_units.fetch_add(1, Ordering::SeqCst) + 1;
            let bytes =
                downloaded_bytes.fetch_add(res.bytes_on_disk, Ordering::SeqCst) + res.bytes_on_disk;
            self.emit_progress(
                job_id,
                JobProgress {
                    completed_units: done as u32,
                    total_units,
                    downloaded_bytes: bytes,
                    total_bytes: None,
                },
            )
            .await;
            Some(path)
        } else {
            None
        };

        let seg_ext = if init_path.is_some() { "m4s" } else { "ts" };
        let sem = Arc::new(Semaphore::new(self.config.max_segments_per_job.max(1)));
        let keys = Arc::new(keys);
        let headers = Arc::new(headers.to_vec());

        let mut join_set = JoinSet::new();
        for (idx, segment) in playlist.segments.iter().cloned().enumerate() {
            let fetcher = self.fetcher.clone();
            let dir = output_dir.to_path_buf();
            let stem = output_stem.to_owned();
            let cancel = cancel.clone();
            let permit_sem = Arc::clone(&sem);
            let keys = Arc::clone(&keys);
            let headers = Arc::clone(&headers);
            let completed = Arc::clone(&completed_units);
            let bytes_acc = Arc::clone(&downloaded_bytes);
            let events = self.events.clone();
            let state = Arc::clone(&self.state);
            let job_id = job_id.to_owned();

            join_set.spawn(async move {
                let _permit = tokio::select! {
                    _ = cancel.cancelled() => return Err(DownloadError::Cancelled),
                    p = permit_sem.acquire_owned() => p.map_err(|_| DownloadError::Cancelled)?,
                };
                let target = dir.join(format!("{stem}_seg_{idx:05}.{seg_ext}"));
                let byte_count = match &segment.encryption {
                    EncryptionMethod::None => {
                        fetcher
                            .download_to_file(
                                &segment.uri,
                                &headers,
                                &target,
                                segment.byte_range,
                                &cancel,
                                |_, _| {},
                            )
                            .await?
                            .bytes_on_disk
                    }
                    EncryptionMethod::Aes128 { key_uri, iv } => {
                        if let Ok(meta) = fs::metadata(&target).await {
                            if meta.is_file() && meta.len() > 0 {
                                meta.len()
                            } else {
                                fetch_and_decrypt_segment(
                                    &fetcher,
                                    &segment.uri,
                                    &headers,
                                    segment.byte_range,
                                    key_uri,
                                    iv.unwrap_or_else(|| sequence_iv(segment.sequence)),
                                    &keys,
                                    &target,
                                    &cancel,
                                )
                                .await?
                            }
                        } else {
                            fetch_and_decrypt_segment(
                                &fetcher,
                                &segment.uri,
                                &headers,
                                segment.byte_range,
                                key_uri,
                                iv.unwrap_or_else(|| sequence_iv(segment.sequence)),
                                &keys,
                                &target,
                                &cancel,
                            )
                            .await?
                        }
                    }
                };

                let done = completed.fetch_add(1, Ordering::SeqCst) + 1;
                let total_dl = bytes_acc.fetch_add(byte_count, Ordering::SeqCst) + byte_count;
                let progress = JobProgress {
                    completed_units: done as u32,
                    total_units,
                    downloaded_bytes: total_dl,
                    total_bytes: None,
                };
                {
                    let mut st = state.lock().await;
                    if let Some(j) = st.jobs.get_mut(&job_id) {
                        j.progress = progress.clone();
                    }
                }
                let _ = events.send(DownloadEvent::Progress { job_id, progress });
                Ok::<(usize, PathBuf), DownloadError>((idx, target))
            });
        }

        let mut downloaded_segments = Vec::with_capacity(playlist.segments.len());
        while let Some(joined) = join_set.join_next().await {
            match joined {
                Ok(Ok(pair)) => downloaded_segments.push(pair),
                Ok(Err(err)) => {
                    join_set.abort_all();
                    return Err(err);
                }
                Err(err) => {
                    join_set.abort_all();
                    return Err(DownloadError::InvalidState {
                        job_id: job_id.to_owned(),
                        reason: format!("segment task panicked: {err}"),
                    });
                }
            }
        }

        downloaded_segments.sort_by_key(|(idx, _)| *idx);
        let ordered_paths: Vec<PathBuf> = downloaded_segments.into_iter().map(|(_, p)| p).collect();

        finalize_hls_output(
            output_dir,
            output_stem,
            &playlist,
            init_path.as_deref(),
            &ordered_paths,
            output_mode,
        )
        .await
    }
}

#[allow(clippy::too_many_arguments)]
async fn fetch_and_decrypt_segment(
    fetcher: &HttpFetcher,
    uri: &str,
    headers: &[HttpHeader],
    byte_range: Option<(u64, u64)>,
    key_uri: &str,
    iv: [u8; 16],
    keys: &HashMap<String, [u8; 16]>,
    target: &Path,
    cancel: &CancellationToken,
) -> Result<u64, DownloadError> {
    let key = keys
        .get(key_uri)
        .ok_or_else(|| DownloadError::Crypto(format!("missing cached key for {key_uri}")))?;
    let ciphertext = fetcher.fetch_bytes(uri, headers, byte_range, cancel).await?;
    let plaintext = decrypt_aes128_cbc(&ciphertext, key, &iv)?;
    let part = part_path_for(target);
    fs::write(&part, &plaintext).await?;
    fs::rename(&part, target).await?;
    Ok(plaintext.len() as u64)
}

fn validate_request(req: &JobRequest) -> Result<(), DownloadError> {
    if req.id.trim().is_empty() {
        return Err(DownloadError::InvalidRequest("job id is empty".to_owned()));
    }
    match &req.payload {
        JobPayload::MangaPages { pages, output_dir } => {
            if pages.is_empty() {
                return Err(DownloadError::InvalidRequest(
                    "manga job has no pages".to_owned(),
                ));
            }
            if output_dir.trim().is_empty() {
                return Err(DownloadError::InvalidRequest(
                    "manga output_dir is empty".to_owned(),
                ));
            }
            for page in pages {
                parse_url(&page.url)?;
                if page.filename.trim().is_empty() {
                    return Err(DownloadError::InvalidRequest(
                        "page filename is empty".to_owned(),
                    ));
                }
            }
        }
        JobPayload::DirectFile {
            url, output_path, ..
        } => {
            parse_url(url)?;
            if output_path.trim().is_empty() {
                return Err(DownloadError::InvalidRequest(
                    "direct file output_path is empty".to_owned(),
                ));
            }
        }
        JobPayload::HlsStream {
            playlist_url,
            output_dir,
            output_stem,
            ..
        } => {
            parse_url(playlist_url)?;
            if output_dir.trim().is_empty() || output_stem.trim().is_empty() {
                return Err(DownloadError::InvalidRequest(
                    "HLS output_dir or output_stem is empty".to_owned(),
                ));
            }
        }
    }
    Ok(())
}
