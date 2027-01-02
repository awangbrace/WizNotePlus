use async_trait::async_trait;
use std::collections::BTreeMap;

use crate::error::CoreResult;
use crate::models::{
    ChangeBatch, LocalNoteUpload, LoginRequest, RemoteKb, RemoteNoteBody, RemoteResource,
    ResourceUpload, RevisionMeta, ServerCapabilities, Session, ShareLinkInfo, TagUpsert, UpsertResult, Tag,
};

/// Unified backend protocol trait implemented by:
/// - `WizServerAdapter` (Phase 1 compatibility with existing Docker wizserver)
/// - `CustomServerAdapter` (future self-built server with unified seq cursor + CAS + Idempotency-Key)
#[async_trait]
pub trait SyncAdapter: Send + Sync {
    async fn login(&self, req: LoginRequest) -> CoreResult<Session>;
    fn capabilities(&self) -> ServerCapabilities;

    async fn list_kbs(&self, session: &Session) -> CoreResult<Vec<RemoteKb>>;
    async fn pull_changes(
        &self,
        session: &Session,
        kb: &RemoteKb,
        cursors: &BTreeMap<String, String>,
    ) -> CoreResult<ChangeBatch>;

    async fn create_folder(&self, session: &Session, kb: &RemoteKb, path: &str) -> CoreResult<()>;
    async fn rename_folder(
        &self,
        session: &Session,
        kb: &RemoteKb,
        old_path: &str,
        new_path: &str,
    ) -> CoreResult<()>;
    async fn delete_folder(&self, session: &Session, kb: &RemoteKb, path: &str) -> CoreResult<()>;

    async fn upsert_tag(
        &self,
        session: &Session,
        kb: &RemoteKb,
        tag: &TagUpsert,
    ) -> CoreResult<Tag>;
    async fn delete_tag(&self, session: &Session, kb: &RemoteKb, tag_id: &str) -> CoreResult<()>;

    async fn fetch_note(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note_id: &str,
    ) -> CoreResult<RemoteNoteBody>;
    async fn upsert_note(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note: &LocalNoteUpload,
        base_version: Option<u64>,
        idempotency_key: &str,
    ) -> CoreResult<UpsertResult>;
    async fn delete_note(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note_id: &str,
        base_version: Option<u64>,
    ) -> CoreResult<()>;
    async fn restore_note(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note_id: &str,
    ) -> CoreResult<()>;

    async fn upload_resource(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note_id: &str,
        res: ResourceUpload,
    ) -> CoreResult<RemoteResource>;
    async fn download_resource(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note_id: &str,
        name: &str,
    ) -> CoreResult<Vec<u8>>;

    async fn list_revisions(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note_id: &str,
    ) -> CoreResult<Vec<RevisionMeta>>;
    async fn fetch_revision(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note_id: &str,
        rev_id: &str,
    ) -> CoreResult<RemoteNoteBody>;

    async fn create_share_link(
        &self,
        _session: &Session,
        _kb: &RemoteKb,
        _note_id: &str,
        _password: Option<&str>,
        _expire_days: Option<u32>,
    ) -> CoreResult<ShareLinkInfo> {
        Err(crate::error::CoreError::Unimplemented(
            "create_share_link is not supported by this adapter",
        ))
    }

    async fn revoke_share_link(
        &self,
        _session: &Session,
        _kb: &RemoteKb,
        _note_id: &str,
        _share_id: Option<&str>,
    ) -> CoreResult<()> {
        Err(crate::error::CoreError::Unimplemented(
            "revoke_share_link is not supported by this adapter",
        ))
    }
}
