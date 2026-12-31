use async_trait::async_trait;
use std::collections::BTreeMap;

use crate::error::{CoreError, CoreResult};
use crate::models::{
    ChangeBatch, LocalNoteUpload, LoginRequest, RemoteKb, RemoteNoteBody, RemoteResource,
    ResourceUpload, RevisionMeta, ServerCapabilities, Session, Tag, TagUpsert, UpsertResult,
};
use crate::sync::SyncAdapter;

/// Target adapter for the future self-built server:
/// - Unified monotonic change stream: `GET /v1/kbs/{kb_id}/changes?since={seq}`
/// - Native UTF-8 Markdown storage + SHA-256 content-addressed resources (CAS)
/// - Optimistic locking (`If-Match` / `base_version` -> `409 Conflict`)
/// - Native `Idempotency-Key` support on mutating endpoints
pub struct CustomServerAdapter {
    pub base_url: String,
}

impl CustomServerAdapter {
    pub fn new(base_url: impl Into<String>) -> Self {
        Self {
            base_url: base_url.into().trim_end_matches('/').to_string(),
        }
    }
}

#[async_trait]
impl SyncAdapter for CustomServerAdapter {
    async fn login(&self, _req: LoginRequest) -> CoreResult<Session> {
        Err(CoreError::Unimplemented("CustomServerAdapter::login"))
    }

    fn capabilities(&self) -> ServerCapabilities {
        ServerCapabilities {
            unified_change_cursor: true,
            native_markdown: true,
            optimistic_locking: true,
            idempotency_keys: true,
            content_addressed_resources: true,
        }
    }

    async fn list_kbs(&self, _session: &Session) -> CoreResult<Vec<RemoteKb>> {
        Err(CoreError::Unimplemented("CustomServerAdapter::list_kbs"))
    }

    async fn pull_changes(
        &self,
        _session: &Session,
        _kb: &RemoteKb,
        _cursors: &BTreeMap<String, String>,
    ) -> CoreResult<ChangeBatch> {
        Err(CoreError::Unimplemented("CustomServerAdapter::pull_changes"))
    }

    async fn create_folder(&self, _s: &Session, _kb: &RemoteKb, _path: &str) -> CoreResult<()> {
        Err(CoreError::Unimplemented("CustomServerAdapter::create_folder"))
    }

    async fn rename_folder(
        &self,
        _s: &Session,
        _kb: &RemoteKb,
        _old_path: &str,
        _new_path: &str,
    ) -> CoreResult<()> {
        Err(CoreError::Unimplemented("CustomServerAdapter::rename_folder"))
    }

    async fn delete_folder(&self, _s: &Session, _kb: &RemoteKb, _path: &str) -> CoreResult<()> {
        Err(CoreError::Unimplemented("CustomServerAdapter::delete_folder"))
    }

    async fn upsert_tag(&self, _s: &Session, _kb: &RemoteKb, _tag: &TagUpsert) -> CoreResult<Tag> {
        Err(CoreError::Unimplemented("CustomServerAdapter::upsert_tag"))
    }

    async fn delete_tag(&self, _s: &Session, _kb: &RemoteKb, _tag_id: &str) -> CoreResult<()> {
        Err(CoreError::Unimplemented("CustomServerAdapter::delete_tag"))
    }

    async fn fetch_note(&self, _s: &Session, _kb: &RemoteKb, _note_id: &str) -> CoreResult<RemoteNoteBody> {
        Err(CoreError::Unimplemented("CustomServerAdapter::fetch_note"))
    }

    async fn upsert_note(
        &self,
        _s: &Session,
        _kb: &RemoteKb,
        _note: &LocalNoteUpload,
        _base_version: Option<u64>,
        _idempotency_key: &str,
    ) -> CoreResult<UpsertResult> {
        Err(CoreError::Unimplemented("CustomServerAdapter::upsert_note"))
    }

    async fn delete_note(&self, _s: &Session, _kb: &RemoteKb, _note_id: &str, _base_version: Option<u64>) -> CoreResult<()> {
        Err(CoreError::Unimplemented("CustomServerAdapter::delete_note"))
    }

    async fn restore_note(&self, _s: &Session, _kb: &RemoteKb, _note_id: &str) -> CoreResult<()> {
        Err(CoreError::Unimplemented("CustomServerAdapter::restore_note"))
    }

    async fn upload_resource(&self, _s: &Session, _kb: &RemoteKb, _note_id: &str, _res: ResourceUpload) -> CoreResult<RemoteResource> {
        Err(CoreError::Unimplemented("CustomServerAdapter::upload_resource"))
    }

    async fn download_resource(&self, _s: &Session, _kb: &RemoteKb, _note_id: &str, _name: &str) -> CoreResult<Vec<u8>> {
        Err(CoreError::Unimplemented("CustomServerAdapter::download_resource"))
    }

    async fn list_revisions(&self, _s: &Session, _kb: &RemoteKb, _note_id: &str) -> CoreResult<Vec<RevisionMeta>> {
        Err(CoreError::Unimplemented("CustomServerAdapter::list_revisions"))
    }

    async fn fetch_revision(&self, _s: &Session, _kb: &RemoteKb, _note_id: &str, _rev_id: &str) -> CoreResult<RemoteNoteBody> {
        Err(CoreError::Unimplemented("CustomServerAdapter::fetch_revision"))
    }
}
