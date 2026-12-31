use std::error::Error as StdError;
use thiserror::Error;

fn format_reqwest_chain(err: &reqwest::Error) -> String {
    let mut parts = vec![err.to_string()];
    let mut cur = err.source();
    while let Some(src) = cur {
        let msg = src.to_string();
        if !parts.iter().any(|p| p == &msg) {
            parts.push(msg);
        }
        cur = src.source();
    }
    parts.join(" -> ")
}

#[derive(Debug, Error)]
pub enum CoreError {
    #[error("network error: {}", format_reqwest_chain(.0))]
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
