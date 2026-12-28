//! SY-specific file

use thiserror::Error;

#[derive(Debug, Error)]
pub enum DownloadError {
    #[error("invalid download request: {0}")]
    InvalidRequest(String),

    #[error("job not found: {0}")]
    NotFound(String),

    #[error("invalid job state transition for {job_id}: {reason}")]
    InvalidState { job_id: String, reason: String },

    #[error("network error: {0}")]
    Network(#[from] reqwest::Error),

    #[error("HTTP status {status} for {url}")]
    HttpStatus {
        status: u16,
        url: String,
        retryable: bool,
    },

    #[error("invalid URL '{url}': {source}")]
    InvalidUrl {
        url: String,
        #[source]
        source: url::ParseError,
    },

    #[error("I/O error: {0}")]
    Io(#[from] std::io::Error),

    #[error("HLS playlist error: {0}")]
    HlsParse(String),

    #[error("HLS decryption error: {0}")]
    Crypto(String),

    #[error("persistence error: {0}")]
    Persistence(#[from] serde_json::Error),

    #[error("download cancelled")]
    Cancelled,
}

impl DownloadError {
    pub fn from_status(status: u16, url: String) -> Self {
        let retryable = matches!(status, 408 | 425 | 429 | 500..=599);
        Self::HttpStatus {
            status,
            url,
            retryable,
        }
    }

    pub fn is_retryable(&self) -> bool {
        match self {
            Self::Network(err) => err.is_timeout() || err.is_connect() || err.is_body() || err.is_request(),
            Self::HttpStatus { retryable, .. } => *retryable,
            Self::Io(err) => matches!(
                err.kind(),
                std::io::ErrorKind::TimedOut
                    | std::io::ErrorKind::Interrupted
                    | std::io::ErrorKind::UnexpectedEof
                    | std::io::ErrorKind::ConnectionReset
                    | std::io::ErrorKind::ConnectionAborted
            ),
            Self::InvalidRequest(_)
            | Self::NotFound(_)
            | Self::InvalidState { .. }
            | Self::InvalidUrl { .. }
            | Self::HlsParse(_)
            | Self::Crypto(_)
            | Self::Persistence(_)
            | Self::Cancelled => false,
        }
    }
}
