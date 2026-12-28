//! SY-specific file

use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};
use tokio::fs;
use tokio::io::AsyncWriteExt;
use tokio::sync::Mutex;

use crate::error::DownloadError;
use crate::models::{DownloadJobRecord, JobState};

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct QueueSnapshot {
    pub version: u32,
    pub next_order: u64,
    pub jobs: Vec<DownloadJobRecord>,
}

impl QueueSnapshot {
    pub const CURRENT_VERSION: u32 = 1;
}

pub struct QueueStore {
    path: PathBuf,
    // Serialize atomic writes so concurrent saves cannot race on the temp file
    // or overwrite a newer snapshot with an older one.
    save_lock: Mutex<()>,
}

impl QueueStore {
    pub fn new(path: impl Into<PathBuf>) -> Self {
        Self {
            path: path.into(),
            save_lock: Mutex::new(()),
        }
    }

    pub fn path(&self) -> &Path {
        &self.path
    }

    pub async fn load(&self) -> Result<QueueSnapshot, DownloadError> {
        match fs::read(&self.path).await {
            Ok(bytes) => {
                let mut snapshot: QueueSnapshot = serde_json::from_slice(&bytes)?;
                // Interrupted in-flight jobs restart from the queue on the next launch.
                for job in &mut snapshot.jobs {
                    if matches!(job.state, JobState::Running) {
                        job.state = JobState::Queued;
                    }
                }
                Ok(snapshot)
            }
            Err(err) if err.kind() == std::io::ErrorKind::NotFound => Ok(QueueSnapshot {
                version: QueueSnapshot::CURRENT_VERSION,
                next_order: 0,
                jobs: Vec::new(),
            }),
            Err(err) => Err(err.into()),
        }
    }

    pub async fn save(&self, snapshot: &QueueSnapshot) -> Result<(), DownloadError> {
        let _guard = self.save_lock.lock().await;
        if let Some(parent) = self.path.parent() {
            if !parent.as_os_str().is_empty() {
                fs::create_dir_all(parent).await?;
            }
        }

        let payload = serde_json::to_vec_pretty(snapshot)?;
        let temp_path = self.path.with_extension("json.tmp");
        let mut file = fs::File::create(&temp_path).await?;
        file.write_all(&payload).await?;
        file.sync_all().await?;
        drop(file);
        fs::rename(&temp_path, &self.path).await?;
        Ok(())
    }
}
