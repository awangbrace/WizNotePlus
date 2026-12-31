use std::sync::{Arc, Mutex, RwLock};
use std::time::{SystemTime, UNIX_EPOCH};
use uuid::Uuid;

use crate::db::{sha256_hex, LocalStore};
use crate::error::{CoreError, CoreResult};
use crate::models::{
    FlushReport, Folder, LocalNoteUpload, LoginRequest, NoteFormat, NoteRecord, PendingOpRecord,
    RemoteKb, SaveNoteInput, SearchHit, ServerCapabilities, Session, SyncReport, UpsertResult,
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

fn strip_html_tags(html: &str) -> String {
    let mut out = String::with_capacity(html.len());
    let mut in_tag = false;
    let mut chars = html.chars().peekable();
    while let Some(c) = chars.next() {
        if c == '<' {
            in_tag = true;
            continue;
        }
        if c == '>' {
            in_tag = false;
            out.push(' ');
            continue;
        }
        if !in_tag {
            out.push(c);
        }
    }
    out.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// Coarse-grained API boundary exposed to both Tauri 2 IPC (desktop) and
/// future UniFFI Kotlin bindings (Android). Keeps FFI calls simple and avoids
/// exposing raw async trait objects directly across language boundaries.
pub struct NoteCoreFacade {
    store: Mutex<LocalStore>,
    adapter: Arc<dyn SyncAdapter>,
    session: RwLock<Option<Session>>,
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

    pub fn set_session_for_test(&self, session: Session) {
        *self.session.write().unwrap_or_else(|e| e.into_inner()) = Some(session);
    }

    pub fn capabilities(&self) -> ServerCapabilities {
        self.adapter.capabilities()
    }

    pub fn list_kbs(&self) -> CoreResult<Vec<RemoteKb>> {
        let account_id = self.current_session().map(|s| s.account_id);
        let store = self.store.lock().expect("store lock poisoned");
        store.list_kbs(account_id.as_deref())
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
            if rec.dirty || !rec.body.is_empty() {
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
            local_rev: existing.as_ref().map(|e| e.local_rev).unwrap_or(1),
            dirty: false,
            conflict_of: existing.and_then(|e| e.conflict_of),
            is_pinned: false,
            is_deleted: false,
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
        let store = self.store.lock().expect("store lock poisoned");
        store.list_pending_ops(kb_id)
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
            local_rev,
            dirty: true,
            conflict_of: existing.and_then(|e| e.conflict_of),
            is_pinned: false,
            is_deleted: false,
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
        store.enqueue_pending_op(
            &Uuid::now_v7().to_string(),
            &idem_key,
            &record.account_id,
            &record.kb_id,
            "note",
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
            store.list_ready_pending_ops(now)?
        };

        let mut report = FlushReport::default();
        for op in ops {
            let kb = {
                let store = self.store.lock().expect("store lock poisoned");
                store.get_kb(&op.kb_id)?
            };
            let Some(kb) = kb else {
                report.skipped += 1;
                continue;
            };
            if kb.is_read_only {
                let store = self.store.lock().expect("store lock poisoned");
                store.mark_op_failed(&op.op_id, "read-only knowledge base", now + 600_000)?;
                report.skipped += 1;
                continue;
            }

            let res: CoreResult<Option<NoteRecord>> = match (op.entity_type.as_str(), op.op_type.as_str()) {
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
                    match self
                        .adapter
                        .upsert_note(&session, &kb, &upload, base_version, &op.idempotency_key)
                        .await?
                    {
                        UpsertResult::Ok { remote_version, .. } => {
                            let store = self.store.lock().expect("store lock poisoned");
                            store.mark_note_synced(&kb.kb_id, &upload.note_id, remote_version)?;
                            Ok(None)
                        }
                        UpsertResult::Conflict { remote_snapshot } => {
                            let conflict_copy = NoteRecord {
                                kb_id: kb.kb_id.clone(),
                                note_id: Uuid::now_v7().to_string(),
                                account_id: session.account_id.clone(),
                                folder_path: upload.folder_path.clone(),
                                title: format!("{}（冲突副本）", upload.title),
                                format: NoteFormat::Md,
                                body: upload.body.clone(),
                                remote_version: 0,
                                local_rev: 1,
                                dirty: true,
                                conflict_of: Some(upload.note_id.clone()),
                                is_pinned: false,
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
                                local_rev: 1,
                                dirty: false,
                                conflict_of: None,
                                is_pinned: false,
                                is_deleted: false,
                                created_at: remote_snapshot.updated_at,
                                updated_at: remote_snapshot.updated_at,
                                last_opened_at: None,
                                tag_ids: remote_snapshot.tag_ids,
                            };
                            let store = self.store.lock().expect("store lock poisoned");
                            store.save_local_note(&remote_rec)?;
                            store.save_local_note(&conflict_copy)?;
                            Ok(Some(conflict_copy))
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
                    Ok(None)
                }
                ("note", "restore") => {
                    self.adapter
                        .restore_note(&session, &kb, &op.entity_id)
                        .await?;
                    let store = self.store.lock().expect("store lock poisoned");
                    store.mark_note_deleted(&kb.kb_id, &op.entity_id, false, now, false)?;
                    Ok(None)
                }
                ("folder", "create") => {
                    let v: serde_json::Value = serde_json::from_str(&op.payload_json)?;
                    let path = v.get("path").and_then(|x| x.as_str()).unwrap_or(&op.entity_id);
                    self.adapter.create_folder(&session, &kb, path).await?;
                    Ok(None)
                }
                _ => {
                    report.skipped += 1;
                    continue;
                }
            };

            match res {
                Ok(None) => {
                    let store = self.store.lock().expect("store lock poisoned");
                    store.delete_pending_op(&op.op_id)?;
                    report.succeeded += 1;
                }
                Ok(Some(_copy)) => {
                    let store = self.store.lock().expect("store lock poisoned");
                    store.delete_pending_op(&op.op_id)?;
                    report.conflicts += 1;
                }
                Err(err) => {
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

        let ops_flushed = self
            .flush_pending_ops()
            .await
            .map(|r| r.succeeded + r.conflicts)
            .unwrap_or(0);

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
