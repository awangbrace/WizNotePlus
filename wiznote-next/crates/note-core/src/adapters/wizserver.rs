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

    pub fn configure_tls(&self, tls_ca_pem: Option<&str>, trust_self_signed: bool) -> CoreResult<()> {
        let ca_pem = tls_ca_pem.map(str::trim).filter(|s| !s.is_empty());
        let client = Self::build_client(ca_pem, trust_self_signed)?;
        *self.client.write().unwrap_or_else(|e| e.into_inner()) = client;
        Ok(())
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

    /// Outgoing HTTP category format required by `wizserver` (leading & trailing slash).
    pub fn normalize_category(path: &str) -> String {
        let normalized = Self::normalize_folder_path(path);
        if normalized == "/" {
            "/".to_string()
        } else {
            format!("{normalized}/")
        }
    }

    /// Canonical internal folder path format (leading slash, no trailing slash except root `/`).
    pub fn normalize_folder_path(path: &str) -> String {
        let parts: Vec<&str> = path
            .trim()
            .split('/')
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .collect();
        if parts.is_empty() {
            "/".to_string()
        } else {
            format!("/{}", parts.join("/"))
        }
    }

    /// Unwraps the `<!DOCTYPE html>...<body><pre>...</pre></body></html>` shell used when
    /// storing standard Markdown inside `wizserver`, and unescapes HTML entities.
    /// Requires a strict `<pre>` / `<pre ...>` opening tag AND a matching `</pre>` closing tag
    /// so plain Markdown containing `<prefix>` or unclosed `<pre` is returned verbatim.
    pub fn unwrap_md_html(raw_html: &str) -> String {
        let lower = raw_html.to_ascii_lowercase();
        let bytes = lower.as_bytes();
        let mut search_from = 0;
        while let Some(rel) = lower[search_from..].find("<pre") {
            let pre_open = search_from + rel;
            let next_byte = bytes.get(pre_open + 4).copied();
            let valid_tag_boundary =
                matches!(next_byte, Some(b'>' | b' ' | b'\t' | b'\r' | b'\n'));
            if valid_tag_boundary {
                let after_open = &raw_html[pre_open..];
                if let Some(gt) = after_open.find('>') {
                    let inner_start = pre_open + gt + 1;
                    let inner_lower = &lower[inner_start..];
                    if let Some(close_rel) = inner_lower.rfind("</pre>") {
                        let inner_end = inner_start + close_rel;
                        let inner = &raw_html[inner_start..inner_end];
                        return Self::unescape_html_entities(inner);
                    }
                }
                break;
            }
            search_from = pre_open + 4;
        }
        raw_html.to_string()
    }

    fn percent_encode_segment(seg: &str) -> String {
        let mut out = String::with_capacity(seg.len());
        for b in seg.bytes() {
            if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
                out.push(b as char);
            } else {
                out.push_str(&format!("%{b:02X}"));
            }
        }
        out
    }

    fn unescape_html_entities(s: &str) -> String {
        s.replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")
            .replace("&amp;", "&")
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
            let raw_msg = resp
                .get("returnMessage")
                .and_then(|v| v.as_str())
                .map(str::trim)
                .unwrap_or("");
            let message = if raw_msg.is_empty() {
                context.to_string()
            } else {
                format!("{context}: {raw_msg}")
            };
            return Err(CoreError::Server { code, message });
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
        // Always prefer the user-configured server_url for self-hosted Docker wizserver,
        // because wizserver frequently returns an internal or plain http:// kbServer.
        let personal_kb_server = base.to_string();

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
                    server_url: session.personal_kb_server.clone(),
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
        Self::ensure_wiz_ok(&folders_resp, "pull_changes folders failed")?;
        if let Some(arr) = folders_resp.get("result").and_then(|v| v.as_array()) {
            for item in arr {
                let Some(path) = item.as_str() else { continue };
                let normalized = Self::normalize_folder_path(path);
                let name = if normalized == "/" {
                    "/".to_string()
                } else {
                    normalized.rsplit('/').next().unwrap_or(&normalized).to_string()
                };
                let parent_path = normalized
                    .rsplit_once('/')
                    .map(|(p, _)| if p.is_empty() { "/" } else { p })
                    .unwrap_or("/")
                    .to_string();
                batch.folders.push(Folder {
                    kb_id: kb.kb_id.clone(),
                    path: normalized,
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
        Self::ensure_wiz_ok(&tags_resp, "pull_changes tags failed")?;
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

        // 3. Notes: iterate all categories (wizserver `/ks/note/list/category` is non-recursive)
        let page_size: usize = 100;
        let max_pages: usize = 50;
        let mut max_note_ver = note_cursor;
        let mut seen_ids = std::collections::HashSet::new();
        let mut categories: Vec<String> = Vec::new();
        for f in &batch.folders {
            let cat = Self::normalize_category(&f.path);
            if !categories.iter().any(|c| c == &cat) {
                categories.push(cat);
            }
        }
        for category in categories {
            for page in 0..max_pages {
                let start = page * page_size;
                let notes_url = format!("{kb_base}/ks/note/list/category/{}", kb.kb_id);
                let notes_resp: serde_json::Value = self
                    .current_client()
                    .get(&notes_url)
                    .header("X-Wiz-Token", &session.token)
                    .query(&[
                        ("category", category.as_str()),
                        ("withAbstract", "false"),
                        ("start", &start.to_string()),
                        ("count", &page_size.to_string()),
                        ("orderBy", "modified"),
                        ("ascending", "desc"),
                    ])
                    .send()
                    .await?
                    .error_for_status()?
                    .json()
                    .await?;
                let ctx = format!("pull_changes notes ({category}) failed");
                Self::ensure_wiz_ok(&notes_resp, &ctx)?;
                let Some(arr) = notes_resp.get("result").and_then(|v| v.as_array()) else {
                    break;
                };
                for item in arr {
                    let Some(note_id) = item.get("docGuid").and_then(|v| v.as_str()) else {
                        continue;
                    };
                    if !seen_ids.insert(note_id.to_string()) {
                        continue;
                    }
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
                        folder_path: Self::normalize_folder_path(
                            item.get("category")
                                .and_then(|v| v.as_str())
                                .unwrap_or(&category),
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
        }
        batch
            .next_cursors
            .insert("note".to_string(), max_note_ver.to_string());

        // 4. Deleted notes stream (version-paginated per WizKMServer.cpp `/ks/deleted/list/version/{kbGuid}`)
        let mut max_del_ver = deleted_cursor;
        let mut next_del_cursor = deleted_cursor;
        for _page in 0..max_pages {
            let del_url = format!(
                "{kb_base}/ks/deleted/list/version/{}?version={next_del_cursor}&count={page_size}&pageSize={page_size}",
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
            Self::ensure_wiz_ok(&del_resp, "pull_changes deleted failed")?;
            let Some(arr) = del_resp.get("result").and_then(|v| v.as_array()) else {
                break;
            };
            let mut page_max_ver = next_del_cursor;
            for item in arr {
                let ver = item.get("version").and_then(|v| v.as_i64()).unwrap_or(0);
                if ver > page_max_ver {
                    page_max_ver = ver;
                }
                if ver > max_del_ver {
                    max_del_ver = ver;
                }
                if let Some(id) = item.get("deletedGuid").and_then(|v| v.as_str()) {
                    batch.deleted_note_ids.push(id.to_string());
                }
            }
            if arr.len() < page_size || page_max_ver <= next_del_cursor {
                break;
            }
            next_del_cursor = page_max_ver + 1;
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

    async fn delete_folder(&self, session: &Session, kb: &RemoteKb, path: &str) -> CoreResult<()> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        let kb_base = Self::normalize_base(&kb.server_url);
        let category = Self::normalize_category(path);
        let url = format!("{kb_base}/ks/category/delete/{}", kb.kb_id);
        let resp: serde_json::Value = self
            .current_client()
            .delete(&url)
            .header("X-Wiz-Token", &session.token)
            .query(&[("category", category)])
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&resp, "delete_folder failed")
    }

    async fn upsert_tag(&self, session: &Session, kb: &RemoteKb, tag: &TagUpsert) -> CoreResult<Tag> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        let kb_base = Self::normalize_base(&kb.server_url);
        let (resp, fallback_id) = if let Some(ref tid) = tag.tag_id.as_deref().filter(|s| !s.is_empty()) {
            let url = format!("{kb_base}/ks/tag/modify/{}/{tid}", kb.kb_id);
            let r: serde_json::Value = self
                .current_client()
                .put(&url)
                .header("X-Wiz-Token", &session.token)
                .json(&serde_json::json!({
                    "tagGuid": tid,
                    "name": tag.name,
                    "parentGuid": tag.parent_tag_id.as_deref().unwrap_or(""),
                }))
                .send()
                .await?
                .error_for_status()?
                .json()
                .await?;
            (r, (*tid).to_string())
        } else {
            let url = format!("{kb_base}/ks/tag/create/{}", kb.kb_id);
            let r: serde_json::Value = self
                .current_client()
                .post(&url)
                .header("X-Wiz-Token", &session.token)
                .json(&serde_json::json!({
                    "name": tag.name,
                    "parentGuid": tag.parent_tag_id.as_deref().unwrap_or(""),
                }))
                .send()
                .await?
                .error_for_status()?
                .json()
                .await?;
            (r, String::new())
        };
        Self::ensure_wiz_ok(&resp, "upsert_tag failed")?;
        let res = resp.get("result").cloned().unwrap_or(serde_json::Value::Null);
        let tag_id = res
            .get("tagGuid")
            .and_then(|v| v.as_str())
            .filter(|s| !s.is_empty())
            .map(String::from)
            .unwrap_or(fallback_id);
        Ok(Tag {
            kb_id: kb.kb_id.clone(),
            tag_id,
            account_id: session.account_id.clone(),
            name: res
                .get("name")
                .and_then(|v| v.as_str())
                .unwrap_or(&tag.name)
                .to_string(),
            parent_tag_id: res
                .get("parentGuid")
                .and_then(|v| v.as_str())
                .filter(|s| !s.is_empty())
                .map(String::from)
                .or_else(|| tag.parent_tag_id.clone()),
            version: res.get("version").and_then(|v| v.as_i64()).unwrap_or(0),
            is_deleted: false,
        })
    }

    async fn delete_tag(&self, session: &Session, kb: &RemoteKb, tag_id: &str) -> CoreResult<()> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        let kb_base = Self::normalize_base(&kb.server_url);
        let url = format!("{kb_base}/ks/tag/delete/{}/{tag_id}", kb.kb_id);
        let resp: serde_json::Value = self
            .current_client()
            .delete(&url)
            .header("X-Wiz-Token", &session.token)
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&resp, "delete_tag failed")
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
        let raw_html = resp
            .get("html")
            .and_then(|v| v.as_str())
            .unwrap_or("");
        let body = if format == NoteFormat::Md {
            Self::unwrap_md_html(raw_html)
        } else {
            raw_html.to_string()
        };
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
            folder_path: Self::normalize_folder_path(
                info.get("category").and_then(|v| v.as_str()).unwrap_or("/"),
            ),
            format,
            body,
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

    async fn restore_note(&self, session: &Session, kb: &RemoteKb, note_id: &str) -> CoreResult<()> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        let kb_base = Self::normalize_base(&kb.server_url);
        let url = format!("{kb_base}/ks/deleted/restore/{}/{note_id}", kb.kb_id);
        let resp: serde_json::Value = self
            .current_client()
            .post(&url)
            .header("X-Wiz-Token", &session.token)
            .json(&serde_json::json!({
                "kbGuid": kb.kb_id,
                "docGuid": note_id,
            }))
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&resp, "restore_note failed")
    }

    async fn upload_resource(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note_id: &str,
        res: ResourceUpload,
    ) -> CoreResult<RemoteResource> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        let kb_base = Self::normalize_base(&kb.server_url);
        let url = format!("{kb_base}/ks/resource/upload/{}/{note_id}", kb.kb_id);
        let size = res.bytes.len() as u64;
        let part = reqwest::multipart::Part::bytes(res.bytes)
            .file_name(res.name.clone())
            .mime_str(&res.mime_type)
            .map_err(|e| CoreError::Server { code: -1, message: e.to_string() })?;
        let form = reqwest::multipart::Form::new()
            .text("kbGuid", kb.kb_id.clone())
            .text("docGuid", note_id.to_string())
            .part("data", part);
        let resp: serde_json::Value = self
            .current_client()
            .post(&url)
            .header("X-Wiz-Token", &session.token)
            .multipart(form)
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&resp, "upload_resource failed")?;
        let name = resp
            .get("result")
            .and_then(|v| v.get("name"))
            .and_then(|v| v.as_str())
            .unwrap_or(&res.name)
            .to_string();
        Ok(RemoteResource {
            kb_id: kb.kb_id.clone(),
            note_id: note_id.to_string(),
            name,
            sha256: res.sha256,
            size,
        })
    }

    async fn download_resource(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note_id: &str,
        name: &str,
    ) -> CoreResult<Vec<u8>> {
        let kb_base = Self::normalize_base(&kb.server_url);
        let encoded = Self::percent_encode_segment(name);
        let url = format!(
            "{kb_base}/ks/note/view/{}/{note_id}/index_files/{encoded}",
            kb.kb_id
        );
        let bytes = self
            .current_client()
            .get(&url)
            .header("X-Wiz-Token", &session.token)
            .send()
            .await?
            .error_for_status()?
            .bytes()
            .await?;
        Ok(bytes.to_vec())
    }

    async fn list_revisions(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note_id: &str,
    ) -> CoreResult<Vec<RevisionMeta>> {
        let kb_base = Self::normalize_base(&kb.server_url);
        let url = format!("{kb_base}/ks/history/list/{}/{note_id}", kb.kb_id);
        let resp: serde_json::Value = self
            .current_client()
            .get(&url)
            .header("X-Wiz-Token", &session.token)
            .query(&[("objType", "document"), ("objGuid", note_id)])
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&resp, "list_revisions failed")?;
        let mut out = Vec::new();
        if let Some(arr) = resp.get("result").and_then(|v| v.as_array()) {
            for item in arr {
                let Some(rev_id) = item
                    .get("version")
                    .or_else(|| item.get("revId"))
                    .and_then(|v| v.as_str().map(String::from).or_else(|| v.as_i64().map(|n| n.to_string())))
                else {
                    continue;
                };
                let version = item
                    .get("version")
                    .and_then(|v| v.as_u64().or_else(|| v.as_str().and_then(|s| s.parse().ok())))
                    .unwrap_or(0);
                out.push(RevisionMeta {
                    rev_id,
                    version,
                    created_at: item
                        .get("modified")
                        .or_else(|| item.get("created"))
                        .and_then(|v| v.as_i64())
                        .unwrap_or(0),
                    author: item
                        .get("author")
                        .or_else(|| item.get("userId"))
                        .and_then(|v| v.as_str())
                        .map(String::from),
                });
            }
        }
        Ok(out)
    }

    async fn fetch_revision(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note_id: &str,
        rev_id: &str,
    ) -> CoreResult<RemoteNoteBody> {
        let kb_base = Self::normalize_base(&kb.server_url);
        let url = format!("{kb_base}/ks/note/version/download/{}/{note_id}/{rev_id}", kb.kb_id);
        let resp: serde_json::Value = self
            .current_client()
            .get(&url)
            .header("X-Wiz-Token", &session.token)
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&resp, "fetch_revision failed")?;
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
        let raw_html = resp.get("html").and_then(|v| v.as_str()).unwrap_or("");
        let body = if format == NoteFormat::Md {
            Self::unwrap_md_html(raw_html)
        } else {
            raw_html.to_string()
        };
        Ok(RemoteNoteBody {
            kb_id: kb.kb_id.clone(),
            note_id: note_id.to_string(),
            title,
            folder_path: Self::normalize_folder_path(
                info.get("category").and_then(|v| v.as_str()).unwrap_or("/"),
            ),
            format,
            body,
            remote_version: info
                .get("version")
                .and_then(|v| v.as_i64())
                .unwrap_or(0)
                .max(0) as u64,
            tag_ids: Vec::new(),
            updated_at: info.get("modified").and_then(|v| v.as_i64()).unwrap_or(0),
        })
    }
}
