use thiserror::Error;

#[derive(Debug, Error)]
pub enum CoreError {
    #[error("network error: {0}")]
    Network(#[from] reqwest::Error),
    #[error("database error: {0}")]
    Db(#[from] rusqlite::Error),
    #[error("serialization error: {0}")]
    Json(#[from] serde_json::Error),
    #[error("io error: {0}")]
    Io(#[from] std::io::Error),
    #[error("read-only knowledge base: {0}")]
    ReadOnlyKb(String),
    #[error("legacy html note must be converted to a markdown copy before editing: {0}")]
    LegacyHtmlReadOnly(String),
    #[error("not found: {0}")]
    NotFound(String),
    #[error("server error ({code}): {message}")]
    Server { code: i64, message: String },
    #[error("auth error: {0}")]
    Auth(String),
    #[error("not implemented: {0}")]
    Unimplemented(&'static str),
}

pub type CoreResult<T> = Result<T, CoreError>;
