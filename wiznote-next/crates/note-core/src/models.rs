use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum KbKind {
    Personal,
    Group,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum NoteFormat {
    Md,
    HtmlLegacy,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Session {
    pub account_id: String,
    pub user_id: String,
    pub server_url: String,
    pub personal_kb_id: String,
    pub personal_kb_server: String,
    /// Auth token. Present on the in-memory / IPC session.
    /// Desktop disk files must omit it; see `session_file`.
    #[serde(default)]
    pub token: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LoginRequest {
    pub server_url: String,
    pub user_id: String,
    pub password: String,
    /// Optional SHA-256 certificate fingerprint or custom CA PEM for self-signed wizserver.
    pub tls_ca_pem: Option<String>,
    pub tls_allow_fingerprint: Option<String>,
    #[serde(default)]
    pub trust_self_signed: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ServerCapabilities {
    pub unified_change_cursor: bool,
    pub native_markdown: bool,
    pub optimistic_locking: bool,
    pub idempotency_keys: bool,
    pub content_addressed_resources: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RemoteKb {
    pub kb_id: String,
    pub kind: KbKind,
    pub name: String,
    pub server_url: String,
    pub role_level: i32,
    pub is_read_only: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Folder {
    pub kb_id: String,
    pub path: String,
    pub account_id: String,
    pub name: String,
    pub parent_path: String,
    pub updated_at: i64,
    pub is_deleted: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Tag {
    pub kb_id: String,
    pub tag_id: String,
    pub account_id: String,
    pub name: String,
    pub parent_tag_id: Option<String>,
    pub version: i64,
    pub is_deleted: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TagUpsert {
    pub tag_id: Option<String>,
    pub name: String,
    pub parent_tag_id: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct NoteSummary {
    pub kb_id: String,
    pub note_id: String,
    pub account_id: String,
    pub folder_path: String,
    pub title: String,
    pub format: NoteFormat,
    pub remote_version: u64,
    pub local_rev: u64,
    pub dirty: bool,
    pub conflict_of: Option<String>,
    pub is_pinned: bool,
    pub is_deleted: bool,
    pub updated_at: i64,
    pub tag_ids: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RemoteNoteBody {
    pub kb_id: String,
    pub note_id: String,
    pub title: String,
    pub folder_path: String,
    pub format: NoteFormat,
    pub body: String,
    pub remote_version: u64,
    pub tag_ids: Vec<String>,
    pub updated_at: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LocalNoteUpload {
    pub note_id: String,
    pub title: String,
    pub folder_path: String,
    pub format: NoteFormat,
    pub body: String,
    pub tag_ids: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "status", rename_all = "snake_case")]
pub enum UpsertResult {
    Ok {
        note_id: String,
        remote_version: u64,
    },
    Conflict {
        remote_snapshot: RemoteNoteBody,
    },
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ResourceUpload {
    pub name: String,
    pub mime_type: String,
    pub bytes: Vec<u8>,
    pub sha256: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RemoteResource {
    pub kb_id: String,
    pub note_id: String,
    pub name: String,
    pub sha256: String,
    pub size: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RevisionMeta {
    pub rev_id: String,
    pub version: u64,
    pub created_at: i64,
    pub author: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct ChangeBatch {
    pub folders: Vec<Folder>,
    pub tags: Vec<Tag>,
    pub notes: Vec<NoteSummary>,
    pub deleted_note_ids: Vec<String>,
    pub next_cursors: BTreeMap<String, String>,
    pub has_more: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SearchHit {
    pub kb_id: String,
    pub note_id: String,
    pub title: String,
    pub folder_path: String,
    pub snippet: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SyncReport {
    pub kb_id: String,
    pub folders_updated: usize,
    pub tags_updated: usize,
    pub notes_updated: usize,
    pub deleted_applied: usize,
    pub ops_flushed: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct NoteRecord {
    pub kb_id: String,
    pub note_id: String,
    pub account_id: String,
    pub folder_path: String,
    pub title: String,
    pub format: NoteFormat,
    pub body: String,
    pub remote_version: u64,
    #[serde(default)]
    pub body_version: u64,
    pub local_rev: u64,
    pub dirty: bool,
    pub conflict_of: Option<String>,
    pub is_pinned: bool,
    pub is_deleted: bool,
    pub created_at: i64,
    pub updated_at: i64,
    pub last_opened_at: Option<i64>,
    pub tag_ids: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SaveNoteInput {
    pub kb_id: String,
    pub note_id: Option<String>,
    pub folder_path: String,
    pub title: String,
    pub body: String,
    #[serde(default)]
    pub tag_ids: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PendingOpRecord {
    pub op_id: String,
    pub idempotency_key: String,
    pub account_id: String,
    pub kb_id: String,
    pub entity_type: String,
    pub entity_id: String,
    pub op_type: String,
    pub payload_json: String,
    pub retry_count: i64,
    pub next_retry_at: i64,
    pub last_error: Option<String>,
    pub created_at: i64,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct FlushReport {
    pub succeeded: usize,
    pub failed: usize,
    pub conflicts: usize,
    pub skipped: usize,
    /// Local id replaced by the server docGuid during this flush.
    #[serde(default)]
    pub rekeyed: Vec<NoteIdRekey>,
    /// Conflict copies created during this flush. The original note now holds the remote body.
    #[serde(default)]
    pub conflict_copies: Vec<ConflictCopy>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct NoteIdRekey {
    pub kb_id: String,
    pub from_note_id: String,
    pub to_note_id: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct ConflictCopy {
    pub kb_id: String,
    pub copy_note_id: String,
    pub original_note_id: String,
    pub title: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ConflictAction {
    KeepLocal,
    KeepRemote,
    KeepBoth,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ShareLinkInfo {
    pub kb_id: String,
    pub note_id: String,
    pub share_id: Option<String>,
    pub share_url: String,
    pub password: Option<String>,
    pub expire_days: Option<u32>,
    pub fallback_web_url: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq)]
pub struct ResourceCacheStats {
    pub file_count: u64,
    pub total_bytes: u64,
}
