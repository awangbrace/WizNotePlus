use std::collections::HashSet;
use std::sync::{Arc, Mutex, RwLock};
use std::time::{SystemTime, UNIX_EPOCH};
use uuid::Uuid;

use crate::db::{sha256_hex, sha256_hex_bytes, LocalStore};
use crate::error::{CoreError, CoreResult};
use crate::models::{
    ResourceCacheStats,
    FlushReport, Folder, LocalNoteUpload, LoginRequest, NoteFormat, NoteIdRekey, NoteRecord,
    PendingOpRecord, RemoteKb, RemoteNoteBody, RemoteResource, ResourceUpload, RevisionMeta,
    SaveNoteInput, SearchHit, ServerCapabilities, Session, ShareLinkInfo, SyncReport, Tag,
    TagUpsert, UpsertResult, ConflictCopy,
};
use crate::sync::SyncAdapter;

fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

fn backoff_delay_ms(retry_count: i64) -> i64 {
    let exp = retry_count.clamp(0, 8) as u32;
    (2_000_i64.saturating_mul(1_i64 << exp)).min(600_000)
}

fn strip_html_block(input: &str, tag: &str) -> String {
    let open_pat = format!("<{tag}");
    let close_pat = format!("</{tag}>");
    let mut result = String::with_capacity(input.len());
    let mut rest = input;
    while !rest.is_empty() {
        let lower = rest.to_ascii_lowercase();
        let Some(start) = lower.find(&open_pat) else {
            result.push_str(rest);
            break;
        };
        // Ensure `<style` is followed by whitespace, `>`, or `/` (not `<styled>`).
        let after_open = start + open_pat.len();
        let next_ch = rest.as_bytes().get(after_open).copied();
        if !matches!(next_ch, Some(b' ' | b'\t' | b'\r' | b'\n' | b'>' | b'/')) {
            result.push_str(&rest[..after_open]);
            rest = &rest[after_open..];
            continue;
        }
        result.push_str(&rest[..start]);
        let tail_lower = &lower[after_open..];
        if let Some(end_rel) = tail_lower.find(&close_pat) {
            rest = &rest[after_open + end_rel + close_pat.len()..];
        } else if let Some(gt_rel) = tail_lower.find('>') {
            rest = &rest[after_open + gt_rel + 1..];
        } else {
            break;
        }
    }
    result
}

fn strip_html_tags(html: &str) -> String {
    // Remove non-content head/style/script blocks first so WizNote CSS never leaks into Markdown.
    let no_blocks = strip_html_block(
        &strip_html_block(&strip_html_block(html, "head"), "style"),
        "script",
    );
    // Preserve readable block-level line breaks when converting legacy HTML to Markdown copy.
    let prepared = no_blocks
        .replace("<br>", "\n")
        .replace("<br/>", "\n")
        .replace("<br />", "\n")
        .replace("<li>", "- ")
        .replace("</li>", "\n")
        .replace("</p>", "\n\n")
        .replace("</div>", "\n")
        .replace("</h1>", "\n\n")
        .replace("</h2>", "\n\n")
        .replace("</h3>", "\n\n")
        .replace("</h4>", "\n\n")
        .replace("</tr>", "\n");
    let mut out = String::with_capacity(prepared.len());
    let mut in_tag = false;
    for c in prepared.chars() {
        if c == '<' {
            in_tag = true;
            continue;
        }
        if c == '>' {
            in_tag = false;
            continue;
        }
        if !in_tag {
            out.push(c);
        }
    }
    out.replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&amp;", "&")
        .lines()
        .map(str::trim_end)
        .collect::<Vec<_>>()
        .join("\n")
        .trim()
        .to_string()
}

/// Coarse-grained API boundary exposed to both Tauri 2 IPC (desktop) and
/// future UniFFI Kotlin bindings (Android). Keeps FFI calls simple and avoids
/// exposing raw async trait objects directly across language boundaries.
pub struct NoteCoreFacade {
    store: Mutex<LocalStore>,
    adapter: Arc<dyn SyncAdapter>,
    session: RwLock<Option<Session>>,
}

struct FlushApplied {
    rekey: Option<NoteIdRekey>,
    conflict: Option<ConflictCopy>,
}

fn flush_applied() -> FlushApplied {
    FlushApplied {
        rekey: None,
        conflict: None,
    }
}

fn conflict_copy_title(title: &str) -> String {
    format!("{title}（冲突副本）")
}

fn title_without_conflict_suffix(title: &str) -> String {
    title
        .strip_suffix("（冲突副本）")
        .unwrap_or(title)
        .trim()
        .to_string()
}

impl NoteCoreFacade {
    pub fn new(store: LocalStore, adapter: Arc<dyn SyncAdapter>) -> Self {
        Self {
            store: Mutex::new(store),
            adapter,
            session: RwLock::new(None),
        }
    }

    pub fn current_session(&self) -> Option<Session> {
        self.session.read().unwrap_or_else(|e| e.into_inner()).clone()
    }

    pub async fn login(&self, req: LoginRequest) -> CoreResult<Session> {
        let session = self.adapter.login(req).await?;
        *self.session.write().unwrap_or_else(|e| e.into_inner()) = Some(session.clone());
        let kbs = self.adapter.list_kbs(&session).await.unwrap_or_else(|_| {
            vec![RemoteKb {
                kb_id: session.personal_kb_id.clone(),
                kind: crate::models::KbKind::Personal,
                name: "个人笔记".to_string(),
                server_url: session.personal_kb_server.clone(),
                role_level: 0,
                is_read_only: false,
            }]
        });
        {
            let store = self.store.lock().expect("store lock poisoned");
            for kb in &kbs {
                store.upsert_kb(&session.account_id, kb)?;
            }
        }
        Ok(session)
    }

    pub fn restore_session(&self, session: Session) {
        if !session.personal_kb_id.is_empty() {
            if let Ok(store) = self.store.lock() {
                if store.get_kb(&session.personal_kb_id).ok().flatten().is_none() {
                    let _ = store.upsert_kb(
                        &session.account_id,
                        &RemoteKb {
                            kb_id: session.personal_kb_id.clone(),
                            kind: crate::models::KbKind::Personal,
                            name: "个人笔记".to_string(),
                            server_url: session.personal_kb_server.clone(),
                            role_level: 0,
                            is_read_only: false,
                        },
                    );
                }
            }
        }
        *self.session.write().unwrap_or_else(|e| e.into_inner()) = Some(session);
    }

    pub fn logout(&self) {
        *self.session.write().unwrap_or_else(|e| e.into_inner()) = None;
    }

    pub fn set_session_for_test(&self, session: Session) {
        self.restore_session(session);
    }

    pub fn capabilities(&self) -> ServerCapabilities {
        self.adapter.capabilities()
    }

    pub fn list_kbs(&self) -> CoreResult<Vec<RemoteKb>> {
        let account_id = self.current_session().map(|s| s.account_id);
        let store = self.store.lock().expect("store lock poisoned");
        store.list_kbs(account_id.as_deref())
    }

    pub async fn refresh_kbs(&self) -> CoreResult<Vec<RemoteKb>> {
        let session = self
            .current_session()
            .ok_or_else(|| CoreError::Auth("not logged in".to_string()))?;
        let kbs = self.adapter.list_kbs(&session).await?;
        {
            let store = self.store.lock().expect("store lock poisoned");
            for kb in &kbs {
                store.upsert_kb(&session.account_id, kb)?;
            }
        }
        Ok(kbs)
    }

    pub fn list_folders(&self, kb_id: &str) -> CoreResult<Vec<Folder>> {
        let store = self.store.lock().expect("store lock poisoned");
        store.list_folders(kb_id)
    }

    pub fn list_tags(&self, kb_id: &str) -> CoreResult<Vec<crate::models::Tag>> {
        let store = self.store.lock().expect("store lock poisoned");
        store.list_tags(kb_id)
    }

    pub fn list_notes(&self, kb_id: &str, include_deleted: bool) -> CoreResult<Vec<NoteRecord>> {
        let store = self.store.lock().expect("store lock poisoned");
        store.list_note_records(kb_id, include_deleted)
    }

    pub fn get_note(&self, kb_id: &str, note_id: &str) -> CoreResult<Option<NoteRecord>> {
        let store = self.store.lock().expect("store lock poisoned");
        store.get_note_record(kb_id, note_id)
    }

    pub async fn fetch_note_if_needed(&self, kb_id: &str, note_id: &str) -> CoreResult<NoteRecord> {
        let existing = {
            let store = self.store.lock().expect("store lock poisoned");
            store.get_note_record(kb_id, note_id)?
        };
        if let Some(ref rec) = existing {
            if rec.dirty || (!rec.body.is_empty() && rec.body_version >= rec.remote_version) {
                if !rec.dirty
                    && rec.format == NoteFormat::Md
                    && crate::adapters::wizserver::WizServerAdapter::looks_like_wiz_html(&rec.body)
                {
                    let mut cleaned = rec.clone();
                    cleaned.body =
                        crate::adapters::wizserver::WizServerAdapter::unwrap_md_html(&rec.body);
                    let store = self.store.lock().expect("store lock poisoned");
                    let _ = store.save_local_note(&cleaned);
                    return Ok(cleaned);
                }
                return Ok(rec.clone());
            }
        }
        let session = self
            .current_session()
            .ok_or_else(|| CoreError::Auth("not logged in".to_string()))?;
        let kb = {
            let store = self.store.lock().expect("store lock poisoned");
            store
                .get_kb(kb_id)?
                .ok_or_else(|| CoreError::NotFound(format!("kb {kb_id}")))?
        };
        let remote = self.adapter.fetch_note(&session, &kb, note_id).await?;
        let rec = NoteRecord {
            kb_id: remote.kb_id,
            note_id: remote.note_id,
            account_id: session.account_id,
            folder_path: remote.folder_path,
            title: remote.title,
            format: remote.format,
            body: remote.body,
            remote_version: remote.remote_version,
            body_version: remote.remote_version,
            local_rev: existing.as_ref().map(|e| e.local_rev).unwrap_or(1),
            dirty: false,
            conflict_of: existing.as_ref().and_then(|e| e.conflict_of.clone()),
            is_pinned: existing.as_ref().map(|e| e.is_pinned).unwrap_or(false),
            is_deleted: existing.as_ref().map(|e| e.is_deleted).unwrap_or(false),
            created_at: remote.updated_at,
            updated_at: remote.updated_at,
            last_opened_at: Some(now_ms()),
            tag_ids: remote.tag_ids,
        };
        let store = self.store.lock().expect("store lock poisoned");
        store.save_local_note(&rec)?;
        Ok(rec)
    }

    pub fn mark_note_opened(&self, kb_id: &str, note_id: &str) -> CoreResult<()> {
        let store = self.store.lock().expect("store lock poisoned");
        store.mark_note_opened(kb_id, note_id, now_ms())
    }

    pub fn search_notes(&self, kb_id: Option<&str>, query: &str, limit: usize) -> CoreResult<Vec<SearchHit>> {
        let store = self.store.lock().expect("store lock poisoned");
        store.search_notes(kb_id, query, limit)
    }

    pub fn ensure_note_writable(&self, kb_id: &str, format: NoteFormat, note_id: &str) -> CoreResult<()> {
        let store = self.store.lock().expect("store lock poisoned");
        if store.is_kb_read_only(kb_id)? {
            return Err(CoreError::ReadOnlyKb(kb_id.to_string()));
        }
        if format == NoteFormat::HtmlLegacy {
            return Err(CoreError::LegacyHtmlReadOnly(note_id.to_string()));
        }
        Ok(())
    }

    pub fn list_pending_ops(&self, kb_id: Option<&str>) -> CoreResult<Vec<PendingOpRecord>> {
        let account_id = self.current_session().map(|s| s.account_id);
        let store = self.store.lock().expect("store lock poisoned");
        store.list_pending_ops(kb_id, account_id.as_deref())
    }

    pub fn retry_pending_op(&self, op_id: &str) -> CoreResult<()> {
        let store = self.store.lock().expect("store lock poisoned");
        store.retry_pending_op(op_id)
    }

    pub fn discard_pending_op(&self, op_id: &str) -> CoreResult<()> {
        let store = self.store.lock().expect("store lock poisoned");
        store.delete_pending_op(op_id)
    }

    pub fn rename_folder(&self, kb_id: &str, old_path: &str, new_path: &str) -> CoreResult<()> {
        let ts = now_ms();
        let account_id = self
            .current_session()
            .map(|s| s.account_id)
            .unwrap_or_else(|| "local".to_string());
        let store = self.store.lock().expect("store lock poisoned");
        if store.is_kb_read_only(kb_id)? {
            return Err(CoreError::ReadOnlyKb(kb_id.to_string()));
        }
        store.rename_folder_local(kb_id, old_path, new_path, ts)?;
        let payload = serde_json::json!({ "old_path": old_path, "new_path": new_path });
        let idem_key = format!("folder:rename:{kb_id}:{old_path}:{new_path}:{ts}");
        store.enqueue_pending_op(
            &Uuid::now_v7().to_string(),
            &idem_key,
            &account_id,
            kb_id,
            "folder",
            new_path,
            "move",
            &payload.to_string(),
            ts,
        )?;
        Ok(())
    }

    pub fn delete_folder(&self, kb_id: &str, path: &str) -> CoreResult<()> {
        let ts = now_ms();
        let account_id = self
            .current_session()
            .map(|s| s.account_id)
            .unwrap_or_else(|| "local".to_string());
        let store = self.store.lock().expect("store lock poisoned");
        if store.is_kb_read_only(kb_id)? {
            return Err(CoreError::ReadOnlyKb(kb_id.to_string()));
        }
        store.delete_folder_local(kb_id, path, ts)?;
        let payload = serde_json::json!({ "path": path });
        let idem_key = format!("folder:delete:{kb_id}:{path}:{ts}");
        store.enqueue_pending_op(
            &Uuid::now_v7().to_string(),
            &idem_key,
            &account_id,
            kb_id,
            "folder",
            path,
            "delete",
            &payload.to_string(),
            ts,
        )?;
        Ok(())
    }

    pub async fn upsert_tag(&self, kb_id: &str, tag: TagUpsert) -> CoreResult<Tag> {
        let session = self
            .current_session()
            .ok_or_else(|| CoreError::Auth("not logged in".to_string()))?;
        let kb = {
            let store = self.store.lock().expect("store lock poisoned");
            if store.is_kb_read_only(kb_id)? {
                return Err(CoreError::ReadOnlyKb(kb_id.to_string()));
            }
            store
                .get_kb(kb_id)?
                .ok_or_else(|| CoreError::NotFound(format!("kb {kb_id}")))?
        };
        let remote = self.adapter.upsert_tag(&session, &kb, &tag).await?;
        let store = self.store.lock().expect("store lock poisoned");
        store.upsert_tag(&remote)?;
        Ok(remote)
    }

    pub async fn delete_tag(&self, kb_id: &str, tag_id: &str) -> CoreResult<()> {
        let session = self
            .current_session()
            .ok_or_else(|| CoreError::Auth("not logged in".to_string()))?;
        let kb = {
            let store = self.store.lock().expect("store lock poisoned");
            if store.is_kb_read_only(kb_id)? {
                return Err(CoreError::ReadOnlyKb(kb_id.to_string()));
            }
            store
                .get_kb(kb_id)?
                .ok_or_else(|| CoreError::NotFound(format!("kb {kb_id}")))?
        };
        self.adapter.delete_tag(&session, &kb, tag_id).await?;
        let store = self.store.lock().expect("store lock poisoned");
        store.delete_tag_local(kb_id, tag_id)
    }

    pub async fn list_revisions(&self, kb_id: &str, note_id: &str) -> CoreResult<Vec<RevisionMeta>> {
        let session = self
            .current_session()
            .ok_or_else(|| CoreError::Auth("not logged in".to_string()))?;
        let kb = {
            let store = self.store.lock().expect("store lock poisoned");
            store
                .get_kb(kb_id)?
                .ok_or_else(|| CoreError::NotFound(format!("kb {kb_id}")))?
        };
        self.adapter.list_revisions(&session, &kb, note_id).await
    }

    pub async fn create_share_link(
        &self,
        kb_id: &str,
        note_id: &str,
        password: Option<&str>,
        expire_days: Option<u32>,
    ) -> CoreResult<ShareLinkInfo> {
        let session = self
            .current_session()
            .ok_or_else(|| CoreError::Auth("not logged in".to_string()))?;
        let kb = {
            let store = self.store.lock().expect("store lock poisoned");
            store
                .get_kb(kb_id)?
                .ok_or_else(|| CoreError::NotFound(format!("kb {kb_id}")))?
        };
        self.adapter
            .create_share_link(&session, &kb, note_id, password, expire_days)
            .await
    }

    pub async fn revoke_share_link(
        &self,
        kb_id: &str,
        note_id: &str,
        share_id: Option<&str>,
    ) -> CoreResult<()> {
        let session = self
            .current_session()
            .ok_or_else(|| CoreError::Auth("not logged in".to_string()))?;
        let kb = {
            let store = self.store.lock().expect("store lock poisoned");
            store
                .get_kb(kb_id)?
                .ok_or_else(|| CoreError::NotFound(format!("kb {kb_id}")))?
        };
        self.adapter
            .revoke_share_link(&session, &kb, note_id, share_id)
            .await
    }

    pub async fn fetch_revision(
        &self,
        kb_id: &str,
        note_id: &str,
        rev_id: &str,
    ) -> CoreResult<RemoteNoteBody> {
        let session = self
            .current_session()
            .ok_or_else(|| CoreError::Auth("not logged in".to_string()))?;
        let kb = {
            let store = self.store.lock().expect("store lock poisoned");
            store
                .get_kb(kb_id)?
                .ok_or_else(|| CoreError::NotFound(format!("kb {kb_id}")))?
        };
        self.adapter.fetch_revision(&session, &kb, note_id, rev_id).await
    }

    pub async fn upload_resource(
        &self,
        kb_id: &str,
        note_id: &str,
        name: String,
        mime_type: String,
        bytes: Vec<u8>,
    ) -> CoreResult<RemoteResource> {
        let session = self
            .current_session()
            .ok_or_else(|| CoreError::Auth("not logged in".to_string()))?;
        let kb = {
            let store = self.store.lock().expect("store lock poisoned");
            if store.is_kb_read_only(kb_id)? {
                return Err(CoreError::ReadOnlyKb(kb_id.to_string()));
            }
            store
                .get_kb(kb_id)?
                .ok_or_else(|| CoreError::NotFound(format!("kb {kb_id}")))?
        };
        let sha256 = sha256_hex_bytes(&bytes);
        let orig_name = name.clone();
        let mime_for_cache = mime_type.clone();
        let bytes_for_cache = bytes.clone();
        let uploaded = self
            .adapter
            .upload_resource(
                &session,
                &kb,
                note_id,
                ResourceUpload {
                    name,
                    mime_type,
                    bytes,
                    sha256,
                },
            )
            .await?;
        {
            let store = self.store.lock().expect("store lock poisoned");
            let _ = store.put_cached_resource(
                kb_id,
                note_id,
                &uploaded.name,
                &mime_for_cache,
                &bytes_for_cache,
            );
            if uploaded.name != orig_name {
                let _ = store.put_cached_resource(
                    kb_id,
                    note_id,
                    &orig_name,
                    &mime_for_cache,
                    &bytes_for_cache,
                );
            }
        }
        Ok(uploaded)
    }

    pub async fn download_resource(
        &self,
        kb_id: &str,
        note_id: &str,
        name: &str,
    ) -> CoreResult<Vec<u8>> {
        {
            let store = self.store.lock().expect("store lock poisoned");
            if let Some(cached) = store.read_cached_resource(kb_id, note_id, name)? {
                return Ok(cached);
            }
        }
        let session = self
            .current_session()
            .ok_or_else(|| CoreError::Auth("not logged in".to_string()))?;
        let kb = {
            let store = self.store.lock().expect("store lock poisoned");
            store
                .get_kb(kb_id)?
                .ok_or_else(|| CoreError::NotFound(format!("kb {kb_id}")))?
        };
        let bytes = self
            .adapter
            .download_resource(&session, &kb, note_id, name)
            .await?;
        {
            let store = self.store.lock().expect("store lock poisoned");
            let _ = store.put_cached_resource(
                kb_id,
                note_id,
                name,
                "application/octet-stream",
                &bytes,
            );
        }
        Ok(bytes)
    }

    pub fn resource_cache_stats(&self) -> CoreResult<ResourceCacheStats> {
        let store = self.store.lock().expect("store lock poisoned");
        store.resource_cache_stats()
    }

    pub fn clear_resource_cache(&self) -> CoreResult<()> {
        let store = self.store.lock().expect("store lock poisoned");
        store.clear_resource_cache()
    }

    /// Saves a Markdown note locally first (atomic metadata + body + FTS5) and
    /// enqueues an idempotent background upload operation into `pending_ops`.
    pub fn save_note(&self, input: SaveNoteInput) -> CoreResult<NoteRecord> {
        let ts = now_ms();
        let account_id = self
            .current_session()
            .map(|s| s.account_id)
            .unwrap_or_else(|| "local".to_string());
        let note_id = input
            .note_id
            .filter(|s| !s.trim().is_empty())
            .unwrap_or_else(|| Uuid::now_v7().to_string());

        let store = self.store.lock().expect("store lock poisoned");
        if store.is_kb_read_only(&input.kb_id)? {
            return Err(CoreError::ReadOnlyKb(input.kb_id));
        }

        let existing = store.get_note_record(&input.kb_id, &note_id)?;
        if let Some(ref ex) = existing {
            if ex.format == NoteFormat::HtmlLegacy {
                return Err(CoreError::LegacyHtmlReadOnly(note_id));
            }
        }

        let is_new = existing.is_none() || existing.as_ref().map(|e| e.remote_version).unwrap_or(0) == 0;
        let local_rev = existing.as_ref().map(|e| e.local_rev + 1).unwrap_or(1);
        let remote_version = existing.as_ref().map(|e| e.remote_version).unwrap_or(0);
        let created_at = existing.as_ref().map(|e| e.created_at).unwrap_or(ts);
        let last_opened_at = existing.as_ref().and_then(|e| e.last_opened_at).or(Some(ts));

        let record = NoteRecord {
            kb_id: input.kb_id.clone(),
            note_id: note_id.clone(),
            account_id: existing.as_ref().map(|e| e.account_id.clone()).unwrap_or_else(|| account_id.clone()),
            folder_path: if input.folder_path.trim().is_empty() {
                "/".to_string()
            } else {
                input.folder_path.clone()
            },
            title: if input.title.trim().is_empty() {
                "未命名笔记".to_string()
            } else {
                input.title.trim().to_string()
            },
            format: NoteFormat::Md,
            body: input.body,
            remote_version,
            body_version: remote_version,
            local_rev,
            dirty: true,
            conflict_of: existing.as_ref().and_then(|e| e.conflict_of.clone()),
            is_pinned: existing.as_ref().map(|e| e.is_pinned).unwrap_or(false),
            is_deleted: existing.as_ref().map(|e| e.is_deleted).unwrap_or(false),
            created_at,
            updated_at: ts,
            last_opened_at,
            tag_ids: input.tag_ids,
        };
        store.save_local_note(&record)?;

        let op_type = if is_new { "create" } else { "update" };
        let payload = serde_json::json!({
            "note_id": record.note_id,
            "title": record.title,
            "folder_path": record.folder_path,
            "format": "md",
            "body": record.body,
            "tag_ids": record.tag_ids,
            "base_version": if remote_version > 0 { Some(remote_version) } else { None::<u64> },
        });
        let idem_key = format!(
            "note:{}:{}:{}:{}",
            record.kb_id,
            record.note_id,
            record.local_rev,
            &sha256_hex(&record.body)[..12]
        );
        store.coalesce_or_enqueue_note_op(
            &Uuid::now_v7().to_string(),
            &idem_key,
            &record.account_id,
            &record.kb_id,
            &record.note_id,
            op_type,
            &payload.to_string(),
            ts,
        )?;
        Ok(record)
    }

    pub fn create_folder(&self, kb_id: &str, path: &str) -> CoreResult<Folder> {
        let ts = now_ms();
        let account_id = self
            .current_session()
            .map(|s| s.account_id)
            .unwrap_or_else(|| "local".to_string());
        let clean = path.trim_matches('/');
        let normalized = if clean.is_empty() {
            "/".to_string()
        } else {
            format!("/{clean}")
        };
        let (parent_path, name) = match clean.rsplit_once('/') {
            Some((p, c)) => (format!("/{p}"), c.to_string()),
            None => ("/".to_string(), clean.to_string()),
        };

        let store = self.store.lock().expect("store lock poisoned");
        if store.is_kb_read_only(kb_id)? {
            return Err(CoreError::ReadOnlyKb(kb_id.to_string()));
        }
        let folder = Folder {
            kb_id: kb_id.to_string(),
            path: normalized.clone(),
            account_id: account_id.clone(),
            name,
            parent_path,
            updated_at: ts,
            is_deleted: false,
        };
        store.upsert_folder(&folder)?;
        let payload = serde_json::json!({ "path": normalized });
        let idem_key = format!("folder:create:{kb_id}:{normalized}");
        store.enqueue_pending_op(
            &Uuid::now_v7().to_string(),
            &idem_key,
            &account_id,
            kb_id,
            "folder",
            &normalized,
            "create",
            &payload.to_string(),
            ts,
        )?;
        Ok(folder)
    }

    pub fn delete_note(&self, kb_id: &str, note_id: &str) -> CoreResult<()> {
        let ts = now_ms();
        let account_id = self
            .current_session()
            .map(|s| s.account_id)
            .unwrap_or_else(|| "local".to_string());
        let store = self.store.lock().expect("store lock poisoned");
        if store.is_kb_read_only(kb_id)? {
            return Err(CoreError::ReadOnlyKb(kb_id.to_string()));
        }
        let base_version = store
            .get_note_record(kb_id, note_id)?
            .map(|n| n.remote_version)
            .filter(|v| *v > 0);
        store.mark_note_deleted(kb_id, note_id, true, ts, true)?;
        let payload = serde_json::json!({
            "note_id": note_id,
            "base_version": base_version,
        });
        let idem_key = format!("note:delete:{kb_id}:{note_id}:{ts}");
        store.enqueue_pending_op(
            &Uuid::now_v7().to_string(),
            &idem_key,
            &account_id,
            kb_id,
            "note",
            note_id,
            "delete",
            &payload.to_string(),
            ts,
        )?;
        Ok(())
    }

    pub fn restore_note(&self, kb_id: &str, note_id: &str) -> CoreResult<()> {
        let ts = now_ms();
        let account_id = self
            .current_session()
            .map(|s| s.account_id)
            .unwrap_or_else(|| "local".to_string());
        let store = self.store.lock().expect("store lock poisoned");
        if store.is_kb_read_only(kb_id)? {
            return Err(CoreError::ReadOnlyKb(kb_id.to_string()));
        }
        store.mark_note_deleted(kb_id, note_id, false, ts, true)?;
        let payload = serde_json::json!({ "note_id": note_id });
        let idem_key = format!("note:restore:{kb_id}:{note_id}:{ts}");
        store.enqueue_pending_op(
            &Uuid::now_v7().to_string(),
            &idem_key,
            &account_id,
            kb_id,
            "note",
            note_id,
            "restore",
            &payload.to_string(),
            ts,
        )?;
        Ok(())
    }

    /// Permanently removes a trashed note locally (and queues remote deletion if needed).
    pub fn purge_note(&self, kb_id: &str, note_id: &str) -> CoreResult<()> {
        let ts = now_ms();
        let account_id = self
            .current_session()
            .map(|s| s.account_id)
            .unwrap_or_else(|| "local".to_string());
        let store = self.store.lock().expect("store lock poisoned");
        if store.is_kb_read_only(kb_id)? {
            return Err(CoreError::ReadOnlyKb(kb_id.to_string()));
        }
        if let Some(existing) = store.get_note_record(kb_id, note_id)? {
            if existing.remote_version > 0 && !existing.is_deleted {
                let payload = serde_json::json!({
                    "note_id": note_id,
                    "base_version": existing.remote_version,
                });
                let idem_key = format!("note:delete:{kb_id}:{note_id}:{ts}");
                store.enqueue_pending_op(
                    &Uuid::now_v7().to_string(),
                    &idem_key,
                    &account_id,
                    kb_id,
                    "note",
                    note_id,
                    "delete",
                    &payload.to_string(),
                    ts,
                )?;
            }
        }
        store.purge_note_local(kb_id, note_id)?;
        Ok(())
    }

    pub fn set_note_pinned(&self, kb_id: &str, note_id: &str, pinned: bool) -> CoreResult<NoteRecord> {
        let store = self.store.lock().expect("store lock poisoned");
        store.set_note_pinned(kb_id, note_id, pinned)?;
        store
            .get_note_record(kb_id, note_id)?
            .ok_or_else(|| CoreError::NotFound(format!("note {kb_id}/{note_id}")))
    }

    /// Resolves a conflict copy created by [`Self::flush_pending_ops`].
    /// `keep_local` writes the copy back onto the original and deletes the copy.
    /// `keep_remote` deletes the copy. `keep_both` clears the conflict flag and keeps both notes.
    pub fn resolve_conflict(
        &self,
        kb_id: &str,
        copy_note_id: &str,
        action: &str,
    ) -> CoreResult<NoteRecord> {
        let copy = {
            let store = self.store.lock().expect("store lock poisoned");
            store.get_note_record(kb_id, copy_note_id)?.ok_or_else(|| {
                CoreError::NotFound(format!("conflict copy {kb_id}/{copy_note_id}"))
            })?
        };
        let original_id = copy.conflict_of.clone().ok_or_else(|| {
            CoreError::NotFound(format!("note {copy_note_id} is not a conflict copy"))
        })?;
        match action {
            "keep_local" => {
                let title = title_without_conflict_suffix(&copy.title);
                let saved = self.save_note(SaveNoteInput {
                    kb_id: kb_id.to_string(),
                    note_id: Some(original_id),
                    folder_path: copy.folder_path,
                    title: if title.is_empty() {
                        copy.title
                    } else {
                        title
                    },
                    body: copy.body,
                    tag_ids: copy.tag_ids,
                })?;
                self.discard_conflict_copy(kb_id, copy_note_id)?;
                Ok(saved)
            }
            "keep_remote" => {
                self.discard_conflict_copy(kb_id, copy_note_id)?;
                let store = self.store.lock().expect("store lock poisoned");
                store.get_note_record(kb_id, &original_id)?.ok_or_else(|| {
                    CoreError::NotFound(format!("note {kb_id}/{original_id}"))
                })
            }
            "keep_both" => {
                let store = self.store.lock().expect("store lock poisoned");
                store.clear_conflict_of(kb_id, copy_note_id)?;
                store.get_note_record(kb_id, copy_note_id)?.ok_or_else(|| {
                    CoreError::NotFound(format!("note {kb_id}/{copy_note_id}"))
                })
            }
            other => Err(CoreError::NotFound(format!("unknown conflict action: {other}"))),
        }
    }

    fn discard_conflict_copy(&self, kb_id: &str, copy_note_id: &str) -> CoreResult<()> {
        let ts = now_ms();
        let session_account_id = self
            .current_session()
            .map(|s| s.account_id)
            .unwrap_or_else(|| "local".to_string());
        let store = self.store.lock().expect("store lock poisoned");
        let existing = store.get_note_record(kb_id, copy_note_id)?;
        store.delete_pending_ops_for_note(kb_id, copy_note_id)?;
        if let Some(copy) = existing {
            if copy.remote_version > 0 && !copy.is_deleted {
                let account_id = if copy.account_id.is_empty() {
                    session_account_id
                } else {
                    copy.account_id
                };
                let payload = serde_json::json!({
                    "note_id": copy_note_id,
                    "base_version": copy.remote_version,
                });
                let idem_key = format!("note:delete:{kb_id}:{copy_note_id}:{ts}");
                store.enqueue_pending_op(
                    &Uuid::now_v7().to_string(),
                    &idem_key,
                    &account_id,
                    kb_id,
                    "note",
                    copy_note_id,
                    "delete",
                    &payload.to_string(),
                    ts,
                )?;
            }
        }
        store.purge_note_local(kb_id, copy_note_id)
    }

    /// Creates an editable standard Markdown copy of a legacy read-only HTML note
    /// without modifying or overwriting the original note.
    pub fn convert_legacy_note_to_md_copy(
        &self,
        source_kb_id: &str,
        note_id: &str,
        target_kb_id: &str,
    ) -> CoreResult<NoteRecord> {
        let source = {
            let store = self.store.lock().expect("store lock poisoned");
            store
                .get_note_record(source_kb_id, note_id)?
                .ok_or_else(|| CoreError::NotFound(format!("note {source_kb_id}/{note_id}")))?
        };
        let converted = strip_html_tags(&source.body);
        self.save_note(SaveNoteInput {
            kb_id: target_kb_id.to_string(),
            note_id: None,
            folder_path: source.folder_path,
            title: format!("{}（Markdown 副本）", source.title),
            body: converted,
            tag_ids: source.tag_ids,
        })
    }

    /// Executes ready `pending_ops` with exponential backoff and conflict copy preservation.
    pub async fn flush_pending_ops(&self) -> CoreResult<FlushReport> {
        let session = self
            .current_session()
            .ok_or_else(|| CoreError::Auth("not logged in".to_string()))?;
        let now = now_ms();
        let ops = {
            let store = self.store.lock().expect("store lock poisoned");
            store.list_ready_pending_ops(now, Some(&session.account_id))?
        };

        let mut report = FlushReport::default();
        let mut failed_entities: HashSet<(String, String, String)> = HashSet::new();
        for op in ops {
            let entity_key = (op.kb_id.clone(), op.entity_type.clone(), op.entity_id.clone());
            if failed_entities.contains(&entity_key) {
                report.skipped += 1;
                continue;
            }
            let kb = {
                let store = self.store.lock().expect("store lock poisoned");
                store.get_kb(&op.kb_id)?
            };
            let Some(kb) = kb else {
                report.skipped += 1;
                continue;
            };
            if op.account_id != session.account_id {
                report.skipped += 1;
                continue;
            }
            if kb.is_read_only {
                let store = self.store.lock().expect("store lock poisoned");
                store.mark_op_failed(&op.op_id, "read-only knowledge base", now + 600_000)?;
                report.skipped += 1;
                continue;
            }

            if !matches!(
                (op.entity_type.as_str(), op.op_type.as_str()),
                ("note", "create")
                    | ("note", "update")
                    | ("note", "delete")
                    | ("note", "restore")
                    | ("folder", "create")
                    | ("folder", "move")
                    | ("folder", "delete")
            ) {
                report.skipped += 1;
                continue;
            }

            let res: CoreResult<FlushApplied> = async {
                match (op.entity_type.as_str(), op.op_type.as_str()) {
                ("note", "create") | ("note", "update") => {
                    let v: serde_json::Value = serde_json::from_str(&op.payload_json)?;
                    let upload = LocalNoteUpload {
                        note_id: op.entity_id.clone(),
                        title: v.get("title").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                        folder_path: v.get("folder_path").and_then(|x| x.as_str()).unwrap_or("/").to_string(),
                        format: NoteFormat::Md,
                        body: v.get("body").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                        tag_ids: v
                            .get("tag_ids")
                            .and_then(|x| x.as_array())
                            .map(|arr| {
                                arr.iter()
                                    .filter_map(|t| t.as_str().map(String::from))
                                    .collect()
                            })
                            .unwrap_or_default(),
                    };
                    let base_version = if op.op_type == "update" {
                        v.get("base_version").and_then(|x| x.as_u64())
                    } else {
                        None
                    };
                    let upsert_res = if let Some(base_v) = base_version {
                        if !self.adapter.capabilities().optimistic_locking {
                            match self.adapter.fetch_note(&session, &kb, &upload.note_id).await {
                                Ok(remote) if remote.remote_version > base_v => {
                                    UpsertResult::Conflict {
                                        remote_snapshot: remote,
                                    }
                                }
                                Ok(_) | Err(CoreError::NotFound(_)) => {
                                    self.adapter
                                        .upsert_note(&session, &kb, &upload, base_version, &op.idempotency_key)
                                        .await?
                                }
                                Err(err) => Err(err)?,
                            }
                        } else {
                            self.adapter
                                .upsert_note(&session, &kb, &upload, base_version, &op.idempotency_key)
                                .await?
                        }
                    } else {
                        self.adapter
                            .upsert_note(&session, &kb, &upload, base_version, &op.idempotency_key)
                            .await?
                    };
                    match upsert_res {
                        UpsertResult::Ok {
                            note_id: server_note_id,
                            remote_version,
                        } => {
                            let store = self.store.lock().expect("store lock poisoned");
                            let rekey = if server_note_id != upload.note_id {
                                store.rekey_note_id(
                                    &kb.kb_id,
                                    &upload.note_id,
                                    &server_note_id,
                                    remote_version,
                                )?;
                                Some(NoteIdRekey {
                                    kb_id: kb.kb_id.clone(),
                                    from_note_id: upload.note_id.clone(),
                                    to_note_id: server_note_id,
                                })
                            } else {
                                store.mark_note_synced(
                                    &kb.kb_id,
                                    &upload.note_id,
                                    remote_version,
                                )?;
                                None
                            };
                            Ok(FlushApplied {
                                rekey,
                                conflict: None,
                            })
                        }
                        UpsertResult::Conflict { remote_snapshot } => {
                            let copy_id = Uuid::now_v7().to_string();
                            let kept_pin = {
                                let store = self.store.lock().expect("store lock poisoned");
                                store
                                    .get_note_record(&kb.kb_id, &upload.note_id)?
                                    .map(|n| n.is_pinned)
                                    .unwrap_or(false)
                            };
                            let conflict_copy = NoteRecord {
                                kb_id: kb.kb_id.clone(),
                                note_id: copy_id.clone(),
                                account_id: session.account_id.clone(),
                                folder_path: upload.folder_path.clone(),
                                title: conflict_copy_title(&upload.title),
                                format: NoteFormat::Md,
                                body: upload.body.clone(),
                                remote_version: 0,
                                body_version: 0,
                                local_rev: 1,
                                dirty: true,
                                conflict_of: Some(upload.note_id.clone()),
                                is_pinned: kept_pin,
                                is_deleted: false,
                                created_at: now,
                                updated_at: now,
                                last_opened_at: Some(now),
                                tag_ids: upload.tag_ids.clone(),
                            };
                            let remote_rec = NoteRecord {
                                kb_id: remote_snapshot.kb_id,
                                note_id: remote_snapshot.note_id,
                                account_id: session.account_id.clone(),
                                folder_path: remote_snapshot.folder_path,
                                title: remote_snapshot.title,
                                format: remote_snapshot.format,
                                body: remote_snapshot.body,
                                remote_version: remote_snapshot.remote_version,
                                body_version: remote_snapshot.remote_version,
                                local_rev: 1,
                                dirty: false,
                                conflict_of: None,
                                is_pinned: kept_pin,
                                is_deleted: false,
                                created_at: remote_snapshot.updated_at,
                                updated_at: remote_snapshot.updated_at,
                                last_opened_at: None,
                                tag_ids: remote_snapshot.tag_ids,
                            };
                            let copy_payload = serde_json::json!({
                                "note_id": conflict_copy.note_id,
                                "title": conflict_copy.title,
                                "folder_path": conflict_copy.folder_path,
                                "format": "md",
                                "body": conflict_copy.body,
                                "tag_ids": conflict_copy.tag_ids,
                                "base_version": None::<u64>,
                            });
                            let store = self.store.lock().expect("store lock poisoned");
                            store.save_local_note(&remote_rec)?;
                            store.save_local_note(&conflict_copy)?;
                            let idem_key = format!(
                                "note:conflict-copy:{}:{}:{}",
                                kb.kb_id, upload.note_id, copy_id
                            );
                            store.enqueue_pending_op(
                                &Uuid::now_v7().to_string(),
                                &idem_key,
                                &session.account_id,
                                &kb.kb_id,
                                "note",
                                &copy_id,
                                "create",
                                &copy_payload.to_string(),
                                now,
                            )?;
                            Ok(FlushApplied {
                                rekey: None,
                                conflict: Some(ConflictCopy {
                                    kb_id: kb.kb_id.clone(),
                                    copy_note_id: copy_id,
                                    original_note_id: upload.note_id.clone(),
                                    title: conflict_copy.title,
                                }),
                            })
                        }
                    }
                }
                ("note", "delete") => {
                    let v: serde_json::Value = serde_json::from_str(&op.payload_json)?;
                    let base_version = v.get("base_version").and_then(|x| x.as_u64());
                    self.adapter
                        .delete_note(&session, &kb, &op.entity_id, base_version)
                        .await?;
                    let store = self.store.lock().expect("store lock poisoned");
                    store.mark_note_deleted(&kb.kb_id, &op.entity_id, true, now, false)?;
                    Ok(flush_applied())
                }
                ("note", "restore") => {
                    self.adapter
                        .restore_note(&session, &kb, &op.entity_id)
                        .await?;
                    let store = self.store.lock().expect("store lock poisoned");
                    store.mark_note_deleted(&kb.kb_id, &op.entity_id, false, now, false)?;
                    Ok(flush_applied())
                }
                ("folder", "create") => {
                    let v: serde_json::Value = serde_json::from_str(&op.payload_json)?;
                    let path = v.get("path").and_then(|x| x.as_str()).unwrap_or(&op.entity_id);
                    self.adapter.create_folder(&session, &kb, path).await?;
                    Ok(flush_applied())
                }
                ("folder", "move") => {
                    let v: serde_json::Value = serde_json::from_str(&op.payload_json)?;
                    let old_path = v.get("old_path").and_then(|x| x.as_str()).unwrap_or("");
                    let new_path = v.get("new_path").and_then(|x| x.as_str()).unwrap_or(&op.entity_id);
                    self.adapter.rename_folder(&session, &kb, old_path, new_path).await?;
                    Ok(flush_applied())
                }
                ("folder", "delete") => {
                    let v: serde_json::Value = serde_json::from_str(&op.payload_json)?;
                    let path = v.get("path").and_then(|x| x.as_str()).unwrap_or(&op.entity_id);
                    self.adapter.delete_folder(&session, &kb, path).await?;
                    Ok(flush_applied())
                }
                _ => Ok(flush_applied()),
                }
            }
            .await;

            match res {
                Ok(applied) => {
                    let store = self.store.lock().expect("store lock poisoned");
                    store.delete_pending_op(&op.op_id)?;
                    if let Some(rekey) = applied.rekey {
                        report.rekeyed.push(rekey);
                    }
                    if let Some(conflict) = applied.conflict {
                        report.conflict_copies.push(conflict);
                        report.conflicts += 1;
                    } else {
                        report.succeeded += 1;
                    }
                }
                Err(err) => {
                    failed_entities.insert(entity_key);
                    let next_at = now + backoff_delay_ms(op.retry_count);
                    let store = self.store.lock().expect("store lock poisoned");
                    store.mark_op_failed(&op.op_id, &err.to_string(), next_at)?;
                    report.failed += 1;
                }
            }
        }
        Ok(report)
    }

    pub async fn sync_kb(&self, kb_id: &str) -> CoreResult<SyncReport> {
        let session = self
            .current_session()
            .ok_or_else(|| CoreError::Auth("not logged in".to_string()))?;
        let (kb, cursors) = {
            let store = self.store.lock().expect("store lock poisoned");
            let kb = store
                .get_kb(kb_id)?
                .ok_or_else(|| CoreError::NotFound(format!("kb {kb_id}")))?;
            let cursors = store.load_cursors(kb_id)?;
            (kb, cursors)
        };

        let batch = self.adapter.pull_changes(&session, &kb, &cursors).await?;
        let ts = now_ms();
        let (folders_updated, tags_updated, notes_updated, deleted_applied) = {
            let store = self.store.lock().expect("store lock poisoned");
            for folder in &batch.folders {
                store.upsert_folder(folder)?;
            }
            for tag in &batch.tags {
                store.upsert_tag(tag)?;
            }
            if !self.adapter.capabilities().unified_change_cursor {
                let remote_folder_paths: Vec<String> =
                    batch.folders.iter().map(|f| f.path.clone()).collect();
                let remote_tag_ids: Vec<String> =
                    batch.tags.iter().map(|t| t.tag_id.clone()).collect();
                store.reconcile_folders_and_tags(
                    kb_id,
                    &remote_folder_paths,
                    &remote_tag_ids,
                    ts,
                )?;
            }
            for note in &batch.notes {
                let existing = store.get_note_record(&note.kb_id, &note.note_id)?;
                if existing.as_ref().map(|e| e.dirty).unwrap_or(false) {
                    continue;
                }
                let body_text = existing.as_ref().map(|e| e.body.as_str()).unwrap_or("");
                store.upsert_note_summary(note, "")?;
                store.index_note_fts(
                    &note.kb_id,
                    &note.note_id,
                    &note.title,
                    body_text,
                    &note.folder_path,
                    &note.tag_ids.join(" "),
                )?;
            }
            for del_id in &batch.deleted_note_ids {
                store.mark_note_deleted(kb_id, del_id, true, ts, false)?;
            }
            for (stream, value) in &batch.next_cursors {
                store.save_cursor(kb_id, stream, value, ts)?;
            }
            store.set_kb_synced_at(kb_id, ts)?;
            (
                batch.folders.len(),
                batch.tags.len(),
                batch.notes.len(),
                batch.deleted_note_ids.len(),
            )
        };

        let flush_report = self.flush_pending_ops().await?;
        let ops_flushed = flush_report.succeeded + flush_report.conflicts;

        Ok(SyncReport {
            kb_id: kb_id.to_string(),
            folders_updated,
            tags_updated,
            notes_updated,
            deleted_applied,
            ops_flushed,
        })
    }
}
