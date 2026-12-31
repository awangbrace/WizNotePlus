use async_trait::async_trait;
use reqwest::{Certificate, Client};
use std::collections::BTreeMap;
use std::sync::RwLock;

use crate::error::{CoreError, CoreResult};
use crate::models::{
    ChangeBatch, Folder, KbKind, LocalNoteUpload, LoginRequest, NoteFormat, NoteSummary, RemoteKb,
    RemoteNoteBody, RemoteResource, ResourceUpload, RevisionMeta, ServerCapabilities, Session, Tag,
    TagUpsert, UpsertResult,
};
use crate::sync::SyncAdapter;

/// Phase 1 compatibility adapter for existing Docker `wizserver`.
/// - Auth: `POST /as/user/login`
/// - Personal KB routes to `session.personal_kb_server` / `session.personal_kb_id`.
/// - Group KBs discovered via `GET /as/user/groups?kbType=group`.
/// - Read-only rule matches PC WizNotePlus: `!is_kb_owner && user_group >= 1000`.
/// - Multi-stream cursors: `folder`, `tag`, `note`, `deleted`.
pub struct WizServerAdapter {
    client: RwLock<Client>,
}

impl WizServerAdapter {
    pub fn new(tls_ca_pem: Option<&str>) -> CoreResult<Self> {
        Ok(Self {
            client: RwLock::new(Self::build_client(tls_ca_pem, false)?),
        })
    }

    fn build_client(tls_ca_pem: Option<&str>, trust_self_signed: bool) -> CoreResult<Client> {
        let mut builder = Client::builder().use_rustls_tls();
        if let Some(pem) = tls_ca_pem {
            let cert = Certificate::from_pem(pem.as_bytes())?;
            builder = builder.add_root_certificate(cert);
        }
        if trust_self_signed {
            builder = builder.danger_accept_invalid_certs(true);
        }
        Ok(builder.build()?)
    }

    fn current_client(&self) -> Client {
        self.client.read().unwrap_or_else(|e| e.into_inner()).clone()
    }

    #[inline]
    pub fn compute_read_only(is_kb_owner: bool, user_group: i32) -> bool {
        !is_kb_owner && user_group >= 1000
    }

    /// Parses `isKbOwner` from wizserver JSON where it may be `"1"`, `"true"`, `"0"`, or boolean.
    pub fn parse_is_kb_owner(value: Option<&serde_json::Value>) -> bool {
        match value {
            Some(serde_json::Value::Bool(b)) => *b,
            Some(serde_json::Value::Number(n)) => n.as_i64() == Some(1),
            Some(serde_json::Value::String(s)) => {
                let lower = s.trim().to_ascii_lowercase();
                lower == "1" || lower == "true"
            }
            _ => false,
        }
    }

    pub fn normalize_category(path: &str) -> String {
        let trimmed = path.trim();
        if trimmed.is_empty() || trimmed == "/" {
            return "/".to_string();
        }
        let with_leading = if trimmed.starts_with('/') {
            trimmed.to_string()
        } else {
            format!("/{trimmed}")
        };
        if with_leading.ends_with('/') {
            with_leading
        } else {
            format!("{with_leading}/")
        }
    }

    /// Extracts bare filenames referenced under `index_files/` for `wizserver` save payloads.
    pub fn extract_index_files_resources(text: &str) -> Vec<String> {
        let mut names = Vec::new();
        let needle = "index_files/";
        let mut rest = text;
        while let Some(idx) = rest.find(needle) {
            let after = &rest[idx + needle.len()..];
            let end = after
                .find(|c: char| matches!(c, ')' | '"' | '\'' | ' ' | '\n' | '\r' | '\t' | '?' | '#' | '>'))
                .unwrap_or(after.len());
            let name = after[..end].trim();
            if !name.is_empty() && !name.contains('/') && !names.iter().any(|n| n == name) {
                names.push(name.to_string());
            }
            rest = &after[end..];
        }
        names
    }

    fn ensure_wiz_ok(resp: &serde_json::Value, context: &str) -> CoreResult<()> {
        let code = resp.get("returnCode").and_then(|v| v.as_i64()).unwrap_or(-1);
        if code != 200 {
            let msg = resp
                .get("returnMessage")
                .and_then(|v| v.as_str())
                .unwrap_or(context)
                .to_string();
            return Err(CoreError::Server { code, message: msg });
        }
        Ok(())
    }

    #[inline]
    pub fn group_list_url(server_url: &str) -> String {
        format!(
            "{}/as/user/groups?kbType=group",
            server_url.trim_end_matches('/')
        )
    }

    fn normalize_base(base: &str) -> &str {
        base.trim_end_matches('/')
    }

    fn parse_cursor(cursors: &BTreeMap<String, String>, stream: &str) -> i64 {
        cursors
            .get(stream)
            .and_then(|v| v.parse::<i64>().ok())
            .unwrap_or(0)
    }
}

#[async_trait]
impl SyncAdapter for WizServerAdapter {
    async fn login(&self, req: LoginRequest) -> CoreResult<Session> {
        let base = Self::normalize_base(&req.server_url);
        let ca_pem = req.tls_ca_pem.as_deref().map(str::trim).filter(|s| !s.is_empty());
        let custom_client = if ca_pem.is_some() || req.trust_self_signed {
            Some(Self::build_client(ca_pem, req.trust_self_signed)?)
        } else {
            None
        };
        let client = custom_client.clone().unwrap_or_else(|| self.current_client());

        let url = format!("{base}/as/user/login");
        let resp: serde_json::Value = client
            .post(url)
            .json(&serde_json::json!({
                "userId": req.user_id,
                "password": req.password,
            }))
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;

        let return_code = resp.get("returnCode").and_then(|v| v.as_i64()).unwrap_or(-1);
        if return_code != 200 {
            let msg = resp
                .get("returnMessage")
                .and_then(|v| v.as_str())
                .unwrap_or("login failed");
            return Err(CoreError::Auth(format!("{return_code}: {msg}")));
        }

        let result = resp
            .get("result")
            .ok_or_else(|| CoreError::Auth("missing result field".to_string()))?;
        let token = result
            .get("token")
            .and_then(|v| v.as_str())
            .ok_or_else(|| CoreError::Auth("missing token".to_string()))?
            .to_string();
        let personal_kb_id = result
            .get("kbGuid")
            .and_then(|v| v.as_str())
            .ok_or_else(|| CoreError::Auth("missing kbGuid".to_string()))?
            .to_string();
        let personal_kb_server = result
            .get("kbServer")
            .and_then(|v| v.as_str())
            .unwrap_or(base)
            .to_string();

        if let Some(c) = custom_client {
            *self.client.write().unwrap_or_else(|e| e.into_inner()) = c;
        }

        let account_id = format!("{}::{}", base.to_lowercase(), req.user_id.to_lowercase());
        Ok(Session {
            account_id,
            user_id: req.user_id,
            server_url: base.to_string(),
            personal_kb_id,
            personal_kb_server,
            token,
        })
    }

    fn capabilities(&self) -> ServerCapabilities {
        ServerCapabilities {
            unified_change_cursor: false,
            native_markdown: false,
            optimistic_locking: false,
            idempotency_keys: false,
            content_addressed_resources: false,
        }
    }

    async fn list_kbs(&self, session: &Session) -> CoreResult<Vec<RemoteKb>> {
        let mut kbs = vec![RemoteKb {
            kb_id: session.personal_kb_id.clone(),
            kind: KbKind::Personal,
            name: "个人笔记".to_string(),
            server_url: session.personal_kb_server.clone(),
            role_level: 0,
            is_read_only: false,
        }];
        let url = Self::group_list_url(&session.server_url);
        let resp: serde_json::Value = self
            .current_client()
            .get(url)
            .header("X-Wiz-Token", &session.token)
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;

        if let Some(items) = resp.get("result").and_then(|v| v.as_array()) {
            for item in items {
                let Some(kb_id) = item.get("kbGuid").and_then(|v| v.as_str()) else {
                    continue;
                };
                let user_group = item
                    .get("userGroup")
                    .and_then(|v| v.as_i64())
                    .unwrap_or(1000) as i32;
                let is_owner = Self::parse_is_kb_owner(item.get("isKbOwner"));
                kbs.push(RemoteKb {
                    kb_id: kb_id.to_string(),
                    kind: KbKind::Group,
                    name: item
                        .get("name")
                        .and_then(|v| v.as_str())
                        .unwrap_or("共享群组")
                        .to_string(),
                    server_url: item
                        .get("kbServer")
                        .and_then(|v| v.as_str())
                        .unwrap_or(&session.personal_kb_server)
                        .to_string(),
                    role_level: user_group,
                    is_read_only: Self::compute_read_only(is_owner, user_group),
                });
            }
        }
        Ok(kbs)
    }

    async fn pull_changes(
        &self,
        session: &Session,
        kb: &RemoteKb,
        cursors: &BTreeMap<String, String>,
    ) -> CoreResult<ChangeBatch> {
        let kb_base = Self::normalize_base(&kb.server_url);
        let note_cursor = Self::parse_cursor(cursors, "note");
        let deleted_cursor = Self::parse_cursor(cursors, "deleted");
        let mut batch = ChangeBatch::default();

        // 1. Folders
        let folders_url = format!("{kb_base}/ks/category/all/{}", kb.kb_id);
        let folders_resp: serde_json::Value = self
            .current_client()
            .get(&folders_url)
            .header("X-Wiz-Token", &session.token)
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        if let Some(arr) = folders_resp.get("result").and_then(|v| v.as_array()) {
            for item in arr {
                let Some(path) = item.as_str() else { continue };
                let clean = path.trim_end_matches('/');
                let name = clean.rsplit('/').next().unwrap_or(clean).to_string();
                let parent_path = clean
                    .rsplit_once('/')
                    .map(|(p, _)| if p.is_empty() { "/" } else { p })
                    .unwrap_or("/")
                    .to_string();
                batch.folders.push(Folder {
                    kb_id: kb.kb_id.clone(),
                    path: if clean.is_empty() { "/".to_string() } else { clean.to_string() },
                    account_id: session.account_id.clone(),
                    name,
                    parent_path,
                    updated_at: 0,
                    is_deleted: false,
                });
            }
        }

        // 2. Tags
        let tags_url = format!("{kb_base}/ks/tag/all/{}", kb.kb_id);
        let tags_resp: serde_json::Value = self
            .current_client()
            .get(&tags_url)
            .header("X-Wiz-Token", &session.token)
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        if let Some(arr) = tags_resp.get("result").and_then(|v| v.as_array()) {
            for item in arr {
                let Some(tag_id) = item.get("tagGuid").and_then(|v| v.as_str()) else {
                    continue;
                };
                batch.tags.push(Tag {
                    kb_id: kb.kb_id.clone(),
                    tag_id: tag_id.to_string(),
                    account_id: session.account_id.clone(),
                    name: item.get("name").and_then(|v| v.as_str()).unwrap_or("").to_string(),
                    parent_tag_id: item
                        .get("parentGuid")
                        .and_then(|v| v.as_str())
                        .filter(|s| !s.is_empty())
                        .map(|s| s.to_string()),
                    version: item.get("version").and_then(|v| v.as_i64()).unwrap_or(0),
                    is_deleted: false,
                });
            }
        }

        // 3. Notes (incremental by version cursor, paginated)
        let page_size: usize = 100;
        let max_pages: usize = 50;
        let mut max_note_ver = note_cursor;
        for page in 0..max_pages {
            let start = page * page_size;
            let notes_url = format!(
                "{kb_base}/ks/note/list/category/{}?category=/&withAbstract=false&start={start}&count={page_size}&version={note_cursor}",
                kb.kb_id
            );
            let notes_resp: serde_json::Value = self
                .current_client()
                .get(&notes_url)
                .header("X-Wiz-Token", &session.token)
                .send()
                .await?
                .error_for_status()?
                .json()
                .await?;
            let Some(arr) = notes_resp.get("result").and_then(|v| v.as_array()) else {
                break;
            };
            for item in arr {
                let Some(note_id) = item.get("docGuid").and_then(|v| v.as_str()) else {
                    continue;
                };
                let ver = item.get("version").and_then(|v| v.as_i64()).unwrap_or(0);
                if ver > max_note_ver {
                    max_note_ver = ver;
                }
                let title = item.get("title").and_then(|v| v.as_str()).unwrap_or("");
                let format = if title.to_lowercase().ends_with(".md") {
                    NoteFormat::Md
                } else {
                    NoteFormat::HtmlLegacy
                };
                let tag_ids = item
                    .get("tags")
                    .and_then(|v| v.as_str())
                    .map(|s| {
                        s.split('*')
                            .filter(|t| !t.is_empty())
                            .map(|t| t.to_string())
                            .collect()
                    })
                    .unwrap_or_default();
                batch.notes.push(NoteSummary {
                    kb_id: kb.kb_id.clone(),
                    note_id: note_id.to_string(),
                    account_id: session.account_id.clone(),
                    folder_path: Self::normalize_category(
                        item.get("category").and_then(|v| v.as_str()).unwrap_or("/"),
                    ),
                    title: title.to_string(),
                    format,
                    remote_version: ver.max(0) as u64,
                    local_rev: 1,
                    dirty: false,
                    conflict_of: None,
                    is_pinned: false,
                    is_deleted: false,
                    updated_at: item.get("modified").and_then(|v| v.as_i64()).unwrap_or(0),
                    tag_ids,
                });
            }
            if arr.len() < page_size {
                break;
            }
        }
        batch
            .next_cursors
            .insert("note".to_string(), max_note_ver.to_string());

        // 4. Deleted notes stream (paginated)
        let mut max_del_ver = deleted_cursor;
        for page in 0..max_pages {
            let start = page * page_size;
            let del_url = format!(
                "{kb_base}/ks/deleted/list/{}?start={start}&count={page_size}&version={deleted_cursor}",
                kb.kb_id
            );
            let del_resp: serde_json::Value = self
                .current_client()
                .get(&del_url)
                .header("X-Wiz-Token", &session.token)
                .send()
                .await?
                .error_for_status()?
                .json()
                .await?;
            let Some(arr) = del_resp.get("result").and_then(|v| v.as_array()) else {
                break;
            };
            for item in arr {
                let ver = item.get("version").and_then(|v| v.as_i64()).unwrap_or(0);
                if ver > max_del_ver {
                    max_del_ver = ver;
                }
                if let Some(id) = item.get("deletedGuid").and_then(|v| v.as_str()) {
                    batch.deleted_note_ids.push(id.to_string());
                }
            }
            if arr.len() < page_size {
                break;
            }
        }
        batch
            .next_cursors
            .insert("deleted".to_string(), max_del_ver.to_string());
        Ok(batch)
    }

    async fn create_folder(&self, session: &Session, kb: &RemoteKb, path: &str) -> CoreResult<()> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        let clean = path.trim_matches('/');
        let (parent, child) = match clean.rsplit_once('/') {
            Some((p, c)) => (Self::normalize_category(p), c.to_string()),
            None => ("/".to_string(), clean.to_string()),
        };
        if child.is_empty() {
            return Ok(());
        }
        let kb_base = Self::normalize_base(&kb.server_url);
        let url = format!("{kb_base}/ks/category/create/{}", kb.kb_id);
        let resp: serde_json::Value = self
            .current_client()
            .post(&url)
            .header("X-Wiz-Token", &session.token)
            .json(&serde_json::json!({ "parent": parent, "child": child }))
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&resp, "create_folder failed")
    }

    async fn rename_folder(
        &self,
        session: &Session,
        kb: &RemoteKb,
        old_path: &str,
        new_path: &str,
    ) -> CoreResult<()> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        let kb_base = Self::normalize_base(&kb.server_url);
        let url = format!("{kb_base}/ks/category/rename/{}", kb.kb_id);
        let resp: serde_json::Value = self
            .current_client()
            .post(&url)
            .header("X-Wiz-Token", &session.token)
            .json(&serde_json::json!({
                "oldCategory": Self::normalize_category(old_path),
                "newCategory": Self::normalize_category(new_path),
            }))
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&resp, "rename_folder failed")
    }

    async fn delete_folder(&self, _session: &Session, kb: &RemoteKb, _path: &str) -> CoreResult<()> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        Err(CoreError::Unimplemented("WizServerAdapter::delete_folder"))
    }

    async fn upsert_tag(&self, _session: &Session, kb: &RemoteKb, _tag: &TagUpsert) -> CoreResult<Tag> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        Err(CoreError::Unimplemented("WizServerAdapter::upsert_tag"))
    }

    async fn delete_tag(&self, _session: &Session, kb: &RemoteKb, _tag_id: &str) -> CoreResult<()> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        Err(CoreError::Unimplemented("WizServerAdapter::delete_tag"))
    }

    async fn fetch_note(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note_id: &str,
    ) -> CoreResult<RemoteNoteBody> {
        let kb_base = Self::normalize_base(&kb.server_url);
        let url = format!(
            "{kb_base}/ks/note/download/{}/{note_id}?downloadInfo=1&downloadData=1",
            kb.kb_id
        );
        let resp: serde_json::Value = self
            .current_client()
            .get(&url)
            .header("X-Wiz-Token", &session.token)
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&resp, "fetch_note failed")?;
        let info = resp.get("info").cloned().unwrap_or(serde_json::Value::Null);
        let title = info
            .get("title")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .to_string();
        let format = if title.to_lowercase().ends_with(".md") {
            NoteFormat::Md
        } else {
            NoteFormat::HtmlLegacy
        };
        let html = resp
            .get("html")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .to_string();
        let tag_ids = info
            .get("tags")
            .and_then(|v| v.as_str())
            .map(|s| {
                s.split('*')
                    .filter(|t| !t.is_empty())
                    .map(|t| t.to_string())
                    .collect()
            })
            .unwrap_or_default();
        Ok(RemoteNoteBody {
            kb_id: kb.kb_id.clone(),
            note_id: note_id.to_string(),
            title,
            folder_path: Self::normalize_category(
                info.get("category").and_then(|v| v.as_str()).unwrap_or("/"),
            ),
            format,
            body: html,
            remote_version: info.get("version").and_then(|v| v.as_i64()).unwrap_or(0).max(0) as u64,
            tag_ids,
            updated_at: info.get("modified").and_then(|v| v.as_i64()).unwrap_or(0),
        })
    }

    async fn upsert_note(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note: &LocalNoteUpload,
        base_version: Option<u64>,
        _idempotency_key: &str,
    ) -> CoreResult<UpsertResult> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        if note.format == NoteFormat::HtmlLegacy {
            return Err(CoreError::LegacyHtmlReadOnly(note.note_id.clone()));
        }
        let kb_base = Self::normalize_base(&kb.server_url);
        let category = Self::normalize_category(&note.folder_path);
        let resources = Self::extract_index_files_resources(&note.body);
        let title = if note.title.to_lowercase().ends_with(".md") {
            note.title.clone()
        } else {
            format!("{}.md", note.title.trim())
        };
        let html = format!(
            "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>{}</title></head><body><pre>{}</pre></body></html>",
            title.replace('<', "&lt;").replace('>', "&gt;"),
            note.body.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;")
        );
        let payload = serde_json::json!({
            "kbGuid": kb.kb_id,
            "docGuid": note.note_id,
            "title": title,
            "category": category,
            "html": html,
            "resources": resources,
        });

        let (resp, doc_id) = if base_version.is_some() {
            let url = format!("{kb_base}/ks/note/save/{}/{}", kb.kb_id, note.note_id);
            let r: serde_json::Value = self
                .current_client()
                .put(&url)
                .header("X-Wiz-Token", &session.token)
                .json(&payload)
                .send()
                .await?
                .error_for_status()?
                .json()
                .await?;
            (r, note.note_id.clone())
        } else {
            let url = format!("{kb_base}/ks/note/create/{}", kb.kb_id);
            let r: serde_json::Value = self
                .current_client()
                .post(&url)
                .header("X-Wiz-Token", &session.token)
                .json(&payload)
                .send()
                .await?
                .error_for_status()?
                .json()
                .await?;
            let id = r
                .get("result")
                .and_then(|v| v.get("docGuid"))
                .and_then(|v| v.as_str())
                .unwrap_or(&note.note_id)
                .to_string();
            (r, id)
        };
        Self::ensure_wiz_ok(&resp, "upsert_note failed")?;
        let remote_version = resp
            .get("result")
            .and_then(|v| v.get("version"))
            .and_then(|v| v.as_i64())
            .unwrap_or(base_version.unwrap_or(0) as i64 + 1)
            .max(1) as u64;
        Ok(UpsertResult::Ok {
            note_id: doc_id,
            remote_version,
        })
    }

    async fn delete_note(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note_id: &str,
        _base_version: Option<u64>,
    ) -> CoreResult<()> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        let kb_base = Self::normalize_base(&kb.server_url);
        let url = format!("{kb_base}/ks/note/delete/{}/{note_id}/", kb.kb_id);
        let resp: serde_json::Value = self
            .current_client()
            .delete(&url)
            .header("X-Wiz-Token", &session.token)
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&resp, "delete_note failed")
    }

    async fn restore_note(&self, _session: &Session, kb: &RemoteKb, _note_id: &str) -> CoreResult<()> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        Err(CoreError::Unimplemented("WizServerAdapter::restore_note"))
    }

    async fn upload_resource(
        &self,
        _session: &Session,
        kb: &RemoteKb,
        _note_id: &str,
        _res: ResourceUpload,
    ) -> CoreResult<RemoteResource> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        Err(CoreError::Unimplemented("WizServerAdapter::upload_resource"))
    }

    async fn download_resource(
        &self,
        _session: &Session,
        _kb: &RemoteKb,
        _note_id: &str,
        _name: &str,
    ) -> CoreResult<Vec<u8>> {
        Err(CoreError::Unimplemented("WizServerAdapter::download_resource"))
    }

    async fn list_revisions(
        &self,
        _session: &Session,
        _kb: &RemoteKb,
        _note_id: &str,
    ) -> CoreResult<Vec<RevisionMeta>> {
        Err(CoreError::Unimplemented("WizServerAdapter::list_revisions"))
    }

    async fn fetch_revision(
        &self,
        _session: &Session,
        _kb: &RemoteKb,
        _note_id: &str,
        _rev_id: &str,
    ) -> CoreResult<RemoteNoteBody> {
        Err(CoreError::Unimplemented("WizServerAdapter::fetch_revision"))
    }
}
