use async_trait::async_trait;
use note_core::adapters::wizserver::WizServerAdapter;
use note_core::db::{escape_fts5_query, LocalStore};
use note_core::error::{CoreError, CoreResult};
use note_core::facade::NoteCoreFacade;
use note_core::models::{
    ShareLinkInfo,
    ChangeBatch, Folder, KbKind, LocalNoteUpload, LoginRequest, NoteFormat, NoteRecord,
    NoteSummary, RemoteKb, RemoteNoteBody, RemoteResource, ResourceUpload, RevisionMeta,
    SaveNoteInput, ServerCapabilities, Session, Tag, TagUpsert, UpsertResult,
};
use note_core::sync::SyncAdapter;
use std::collections::{BTreeMap, HashMap};
use std::sync::{Arc, Mutex};

#[derive(Default)]
struct MockAdapter {
    conflict_once: Mutex<bool>,
    fail_upsert: Mutex<bool>,
    last_cursors: Mutex<BTreeMap<String, String>>,
    upsert_calls: Mutex<usize>,
    batch: Mutex<ChangeBatch>,
    /// When set, `upsert_note` returns this server id instead of the client id.
    rekey_map: Mutex<HashMap<String, String>>,
}

#[async_trait]
impl SyncAdapter for MockAdapter {
    async fn login(&self, req: LoginRequest) -> CoreResult<Session> {
        Ok(Session {
            account_id: format!("mock::{}", req.user_id),
            user_id: req.user_id,
            server_url: req.server_url,
            personal_kb_id: "kb-personal".to_string(),
            personal_kb_server: "https://mock".to_string(),
            token: "tok".to_string(),
        })
    }

    fn capabilities(&self) -> ServerCapabilities {
        ServerCapabilities {
            unified_change_cursor: true,
            native_markdown: true,
            optimistic_locking: true,
            idempotency_keys: true,
            content_addressed_resources: false,
        }
    }

    async fn list_kbs(&self, _session: &Session) -> CoreResult<Vec<RemoteKb>> {
        Ok(vec![
            RemoteKb {
                kb_id: "kb-personal".to_string(),
                kind: KbKind::Personal,
                name: "个人笔记".to_string(),
                server_url: "https://mock".to_string(),
                role_level: 0,
                is_read_only: false,
            },
            RemoteKb {
                kb_id: "kb-group-ro".to_string(),
                kind: KbKind::Group,
                name: "只读群组".to_string(),
                server_url: "https://mock".to_string(),
                role_level: 1000,
                is_read_only: true,
            },
        ])
    }

    async fn pull_changes(
        &self,
        _session: &Session,
        _kb: &RemoteKb,
        cursors: &BTreeMap<String, String>,
    ) -> CoreResult<ChangeBatch> {
        *self.last_cursors.lock().unwrap() = cursors.clone();
        Ok(self.batch.lock().unwrap().clone())
    }

    async fn create_folder(&self, _s: &Session, _kb: &RemoteKb, _path: &str) -> CoreResult<()> {
        Ok(())
    }
    async fn rename_folder(&self, _s: &Session, _kb: &RemoteKb, _o: &str, _n: &str) -> CoreResult<()> {
        Ok(())
    }
    async fn delete_folder(&self, _s: &Session, _kb: &RemoteKb, _p: &str) -> CoreResult<()> {
        Ok(())
    }
    async fn upsert_tag(&self, _s: &Session, _kb: &RemoteKb, _t: &TagUpsert) -> CoreResult<Tag> {
        Err(CoreError::Unimplemented("mock"))
    }
    async fn delete_tag(&self, _s: &Session, _kb: &RemoteKb, _id: &str) -> CoreResult<()> {
        Ok(())
    }
    async fn fetch_note(&self, _s: &Session, kb: &RemoteKb, note_id: &str) -> CoreResult<RemoteNoteBody> {
        Ok(RemoteNoteBody {
            kb_id: kb.kb_id.clone(),
            note_id: note_id.to_string(),
            title: "Fetched.md".to_string(),
            folder_path: "/".to_string(),
            format: NoteFormat::Md,
            body: "# Remote Body".to_string(),
            remote_version: 2,
            tag_ids: vec![],
            updated_at: 200,
        })
    }
    async fn upsert_note(
        &self,
        _s: &Session,
        kb: &RemoteKb,
        note: &LocalNoteUpload,
        _base_version: Option<u64>,
        _idempotency_key: &str,
    ) -> CoreResult<UpsertResult> {
        *self.upsert_calls.lock().unwrap() += 1;
        if *self.fail_upsert.lock().unwrap() {
            return Err(CoreError::Server {
                code: 500,
                message: "temporary failure".to_string(),
            });
        }
        let mut conflict = self.conflict_once.lock().unwrap();
        if *conflict {
            *conflict = false;
            return Ok(UpsertResult::Conflict {
                remote_snapshot: RemoteNoteBody {
                    kb_id: kb.kb_id.clone(),
                    note_id: note.note_id.clone(),
                    title: note.title.clone(),
                    folder_path: note.folder_path.clone(),
                    format: NoteFormat::Md,
                    body: "REMOTE VERSION".to_string(),
                    remote_version: 9,
                    tag_ids: note.tag_ids.clone(),
                    updated_at: 999,
                },
            });
        }
        Ok(UpsertResult::Ok {
            note_id: self
                .rekey_map
                .lock()
                .unwrap()
                .get(&note.note_id)
                .cloned()
                .unwrap_or_else(|| note.note_id.clone()),
            remote_version: 5,
        })
    }
    async fn delete_note(&self, _s: &Session, _kb: &RemoteKb, _id: &str, _v: Option<u64>) -> CoreResult<()> {
        Ok(())
    }
    async fn restore_note(&self, _s: &Session, _kb: &RemoteKb, _id: &str) -> CoreResult<()> {
        Ok(())
    }
    async fn upload_resource(&self, _s: &Session, kb: &RemoteKb, id: &str, r: ResourceUpload) -> CoreResult<RemoteResource> {
        Ok(RemoteResource {
            kb_id: kb.kb_id.clone(),
            note_id: id.to_string(),
            name: r.name,
            sha256: r.sha256,
            size: r.bytes.len() as u64,
        })
    }
    async fn download_resource(&self, _s: &Session, _kb: &RemoteKb, _id: &str, _n: &str) -> CoreResult<Vec<u8>> {
        Ok(vec![1, 2, 3, 4])
    }
    async fn list_revisions(&self, _s: &Session, _kb: &RemoteKb, _id: &str) -> CoreResult<Vec<RevisionMeta>> {
        Ok(vec![])
    }
    async fn fetch_revision(&self, _s: &Session, _kb: &RemoteKb, _id: &str, _r: &str) -> CoreResult<RemoteNoteBody> {
        Err(CoreError::Unimplemented("mock"))
    }
    async fn create_share_link(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note_id: &str,
        password: Option<&str>,
        expire_days: Option<u32>,
    ) -> CoreResult<ShareLinkInfo> {
        let base = session.server_url.trim_end_matches('/');
        let sid = format!("sh-{note_id}");
        Ok(ShareLinkInfo {
            kb_id: kb.kb_id.clone(),
            note_id: note_id.to_string(),
            share_id: Some(sid.clone()),
            share_url: format!("{base}/wapp/pages/view/share/s/{sid}"),
            password: password.map(String::from),
            expire_days,
            fallback_web_url: Some(format!("{base}/wapp/pages/view/share/create?kbGuid={}&docGuid={note_id}", kb.kb_id)),
        })
    }

    async fn revoke_share_link(
        &self,
        _session: &Session,
        _kb: &RemoteKb,
        _note_id: &str,
        _share_id: Option<&str>,
    ) -> CoreResult<()> {
        Ok(())
    }

}

#[test]
fn wizserver_helpers_match_protocol() {
    assert!(WizServerAdapter::parse_is_kb_owner(Some(&serde_json::json!("1"))));
    assert!(WizServerAdapter::parse_is_kb_owner(Some(&serde_json::json!("TRUE"))));
    assert!(WizServerAdapter::parse_is_kb_owner(Some(&serde_json::json!(true))));
    assert!(!WizServerAdapter::parse_is_kb_owner(Some(&serde_json::json!("0"))));
    assert!(!WizServerAdapter::parse_is_kb_owner(None));

    assert_eq!(WizServerAdapter::normalize_category("My Notes"), "/My Notes/");
    assert_eq!(WizServerAdapter::normalize_category("/工作/2026"), "/工作/2026/");
    assert_eq!(WizServerAdapter::normalize_category(""), "/");

    let md = "![a](index_files/img_1.webp) <img src=\"index_files/img_2.png?v=1\"> ![](index_files/img_1.webp)";
    assert_eq!(
        WizServerAdapter::extract_index_files_resources(md),
        vec!["img_1.webp".to_string(), "img_2.png".to_string()]
    );
}

#[test]
fn fts5_search_handles_cjk_and_special_chars() {
    let store = LocalStore::open_in_memory().unwrap();
    let kb = RemoteKb {
        kb_id: "kb-1".to_string(),
        kind: KbKind::Personal,
        name: "Personal".to_string(),
        server_url: "https://example".to_string(),
        role_level: 0,
        is_read_only: false,
    };
    store.upsert_kb("acc-1", &kb).unwrap();
    store
        .save_local_note(&NoteRecord {
            kb_id: "kb-1".to_string(),
            note_id: "n-1".to_string(),
            account_id: "acc-1".to_string(),
            folder_path: "/架构".to_string(),
            title: "下一代多平台架构.md".to_string(),
            format: NoteFormat::Md,
            body: "支持中文全文检索 CI/CD 与 C++ 兼容".to_string(),
            remote_version: 1,
            body_version: 1,
            local_rev: 1,
            dirty: false,
            conflict_of: None,
            is_pinned: false,
            is_deleted: false,
            created_at: 1,
            updated_at: 1,
            last_opened_at: None,
            tag_ids: vec![],
        })
        .unwrap();

    // 1-2 char LIKE fallback
    assert_eq!(store.search_notes(Some("kb-1"), "架构", 10).unwrap().len(), 1);
    // 3+ char trigram MATCH
    assert_eq!(store.search_notes(Some("kb-1"), "全文检索", 10).unwrap().len(), 1);
    // Special chars should never fail FTS5 parser
    assert_eq!(escape_fts5_query("a-b \"c\":*"), "\"a-b\" \"\"\"c\"\":*\"");
    let _ = store.search_notes(Some("kb-1"), "CI/CD -broken \"quote\"", 10).unwrap();
}

#[tokio::test]
async fn facade_sync_save_conflict_and_read_only_guards() {
    let adapter = Arc::new(MockAdapter::default());
    let store = LocalStore::open_in_memory().unwrap();
    let facade = NoteCoreFacade::new(store, adapter.clone());

    facade
        .login(LoginRequest {
            server_url: "https://mock".to_string(),
            user_id: "alice".to_string(),
            password: "pw".to_string(),
            tls_ca_pem: None,
            tls_allow_fingerprint: None,
            trust_self_signed: false,
        })
        .await
        .unwrap();

    // Read-only KB blocks writes
    let ro_err = facade.save_note(SaveNoteInput {
        kb_id: "kb-group-ro".to_string(),
        note_id: None,
        folder_path: "/".to_string(),
        title: "nope".to_string(),
        body: "blocked".to_string(),
        tag_ids: vec![],
    });
    assert!(matches!(ro_err, Err(CoreError::ReadOnlyKb(_))));

    // Save note locally + enqueue pending op
    let saved = facade
        .save_note(SaveNoteInput {
            kb_id: "kb-personal".to_string(),
            note_id: None,
            folder_path: "/项目".to_string(),
            title: "测试笔记.md".to_string(),
            body: "# Hello\n\nLocal draft".to_string(),
            tag_ids: vec![],
        })
        .unwrap();
    assert!(saved.dirty);
    assert_eq!(facade.list_pending_ops(Some("kb-personal")).unwrap().len(), 1);

    // Sync advances cursors, preserves dirty local note body, and flushes pending op
    *adapter.batch.lock().unwrap() = ChangeBatch {
        folders: vec![Folder {
            kb_id: "kb-personal".to_string(),
            path: "/项目".to_string(),
            account_id: "mock::alice".to_string(),
            name: "项目".to_string(),
            parent_path: "/".to_string(),
            updated_at: 10,
            is_deleted: false,
        }],
        tags: vec![Tag {
            kb_id: "kb-personal".to_string(),
            tag_id: "t-1".to_string(),
            account_id: "mock::alice".to_string(),
            name: "工作".to_string(),
            parent_tag_id: None,
            version: 1,
            is_deleted: false,
        }],
        notes: vec![NoteSummary {
            kb_id: "kb-personal".to_string(),
            note_id: saved.note_id.clone(),
            account_id: "mock::alice".to_string(),
            folder_path: "/项目".to_string(),
            title: "REMOTE STALE".to_string(),
            format: NoteFormat::Md,
            remote_version: 1,
            local_rev: 1,
            dirty: false,
            conflict_of: None,
            is_pinned: false,
            is_deleted: false,
            updated_at: 5,
            tag_ids: vec!["t-1".to_string()],
        }],
        deleted_note_ids: vec![],
        next_cursors: BTreeMap::from([("note".to_string(), "42".to_string())]),
        has_more: false,
    };

    let sync_report = facade.sync_kb("kb-personal").await.unwrap();
    assert_eq!(sync_report.folders_updated, 1);
    assert_eq!(sync_report.tags_updated, 1);
    assert_eq!(sync_report.ops_flushed, 1);
    assert_eq!(facade.list_pending_ops(Some("kb-personal")).unwrap().len(), 0);

    let after = facade.get_note("kb-personal", &saved.note_id).unwrap().unwrap();
    assert!(!after.dirty);
    assert_eq!(after.remote_version, 5);
    assert_eq!(after.title, "测试笔记.md"); // dirty protected against remote stale overwrite

    // Simulate conflict during next edit -> creates conflict copy linked via conflict_of
    *adapter.conflict_once.lock().unwrap() = true;
    facade
        .save_note(SaveNoteInput {
            kb_id: "kb-personal".to_string(),
            note_id: Some(saved.note_id.clone()),
            folder_path: "/项目".to_string(),
            title: "测试笔记.md".to_string(),
            body: "# Local Conflict Edit".to_string(),
            tag_ids: vec![],
        })
        .unwrap();
    let flush = facade.flush_pending_ops().await.unwrap();
    assert_eq!(flush.conflicts, 1);
    assert_eq!(flush.conflict_copies.len(), 1);
    assert_eq!(flush.conflict_copies[0].original_note_id, saved.note_id);
    let all_notes = facade.list_notes("kb-personal", false).unwrap();
    assert_eq!(all_notes.len(), 2);
    assert!(all_notes.iter().any(|n| n.conflict_of.as_deref() == Some(&saved.note_id)));
    let copy_id = flush.conflict_copies[0].copy_note_id.clone();
    let kept = facade
        .resolve_conflict("kb-personal", &copy_id, "keep_local")
        .unwrap();
    assert_eq!(kept.note_id, saved.note_id);
    assert_eq!(kept.body, "# Local Conflict Edit");
    assert!(facade.get_note("kb-personal", &copy_id).unwrap().is_none());
}

#[test]
fn convert_legacy_html_creates_md_copy_without_touching_original() {
    let store = LocalStore::open_in_memory().unwrap();
    let kb = RemoteKb {
        kb_id: "kb-p".to_string(),
        kind: KbKind::Personal,
        name: "Personal".to_string(),
        server_url: "https://mock".to_string(),
        role_level: 0,
        is_read_only: false,
    };
    store.upsert_kb("acc", &kb).unwrap();
    store
        .save_local_note(&NoteRecord {
            kb_id: "kb-p".to_string(),
            note_id: "legacy-1".to_string(),
            account_id: "acc".to_string(),
            folder_path: "/历史".to_string(),
            title: "旧网页剪藏".to_string(),
            format: NoteFormat::HtmlLegacy,
            body: "<h1>标题</h1><p>正文内容</p>".to_string(),
            remote_version: 1,
            body_version: 1,
            local_rev: 1,
            dirty: false,
            conflict_of: None,
            is_pinned: false,
            is_deleted: false,
            created_at: 1,
            updated_at: 1,
            last_opened_at: None,
            tag_ids: vec![],
        })
        .unwrap();
    let facade = NoteCoreFacade::new(store, Arc::new(MockAdapter::default()));
    // Direct edit on html_legacy must be rejected
    assert!(matches!(
        facade.save_note(SaveNoteInput {
            kb_id: "kb-p".to_string(),
            note_id: Some("legacy-1".to_string()),
            folder_path: "/历史".to_string(),
            title: "旧网页剪藏".to_string(),
            body: "overwrite".to_string(),
            tag_ids: vec![],
        }),
        Err(CoreError::LegacyHtmlReadOnly(_))
    ));
    let copy = facade
        .convert_legacy_note_to_md_copy("kb-p", "legacy-1", "kb-p")
        .unwrap();
    assert_eq!(copy.format, NoteFormat::Md);
    assert!(copy.body.contains("正文内容"));
    let orig = facade.get_note("kb-p", "legacy-1").unwrap().unwrap();
    assert_eq!(orig.format, NoteFormat::HtmlLegacy);
}

#[test]
fn wizserver_unwrap_md_html_roundtrip_and_raw_passthrough() {
    use note_core::adapters::wizserver::WizServerAdapter;

    let original = "# 标题\n\n* a < b && c > d\n* \"quoted\" 'single'";
    let wrapped = format!(
        "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>t.md</title></head><body><pre>{}</pre></body></html>",
        original.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;")
    );
    assert_eq!(WizServerAdapter::unwrap_md_html(&wrapped), original);
    assert_eq!(WizServerAdapter::unwrap_md_html(original), original);
}

#[test]
fn wizserver_normalize_folder_path_strips_trailing_slash() {
    use note_core::adapters::wizserver::WizServerAdapter;

    assert_eq!(WizServerAdapter::normalize_folder_path("/"), "/");
    assert_eq!(WizServerAdapter::normalize_folder_path(""), "/");
    assert_eq!(WizServerAdapter::normalize_folder_path("/工作日志/2026/"), "/工作日志/2026");
    assert_eq!(WizServerAdapter::normalize_folder_path("项目/WizNoteNext"), "/项目/WizNoteNext");
    assert_eq!(WizServerAdapter::normalize_category("/工作日志/2026"), "/工作日志/2026/");
}

#[test]
fn upsert_note_summary_empty_hash_preserves_existing_and_rekey_migrates_all_tables() {
    use note_core::models::{NoteSummary, Tag};

    let store = LocalStore::open_in_memory().unwrap();
    let kb = RemoteKb {
        kb_id: "kb-p".to_string(),
        kind: KbKind::Personal,
        name: "Personal".to_string(),
        server_url: "https://mock".to_string(),
        role_level: 0,
        is_read_only: false,
    };
    store.upsert_kb("acc", &kb).unwrap();
    store
        .upsert_tag(&Tag {
            kb_id: "kb-p".to_string(),
            tag_id: "t1".to_string(),
            account_id: "acc".to_string(),
            name: "架构".to_string(),
            parent_tag_id: None,
            version: 1,
            is_deleted: false,
        })
        .unwrap();
    store
        .save_local_note(&NoteRecord {
            kb_id: "kb-p".to_string(),
            note_id: "local-tmp-id".to_string(),
            account_id: "acc".to_string(),
            folder_path: "/项目".to_string(),
            title: "新建笔记".to_string(),
            format: NoteFormat::Md,
            body: "需要迁移的正文内容".to_string(),
            remote_version: 0,
            body_version: 0,
            local_rev: 1,
            dirty: false,
            conflict_of: None,
            is_pinned: false,
            is_deleted: false,
            created_at: 100,
            updated_at: 100,
            last_opened_at: Some(200),
            tag_ids: vec!["t1".to_string()],
        })
        .unwrap();

    // Empty content_hash from summary sync must not wipe cached hash
    store
        .upsert_note_summary(
            &NoteSummary {
                kb_id: "kb-p".to_string(),
                note_id: "local-tmp-id".to_string(),
                account_id: "acc".to_string(),
                folder_path: "/项目".to_string(),
                title: "新建笔记".to_string(),
                format: NoteFormat::Md,
                remote_version: 1,
                local_rev: 1,
                dirty: false,
                conflict_of: None,
                is_pinned: false,
                is_deleted: false,
                updated_at: 101,
                tag_ids: vec!["t1".to_string()],
            },
            "",
        )
        .unwrap();

    // Rekey to server-assigned docGuid
    store
        .rekey_note_id("kb-p", "local-tmp-id", "srv-doc-guid", 3)
        .unwrap();
    assert!(store.get_note_record("kb-p", "local-tmp-id").unwrap().is_none());
    let migrated = store
        .get_note_record("kb-p", "srv-doc-guid")
        .unwrap()
        .expect("rekeyed note must exist");
    assert_eq!(migrated.body, "需要迁移的正文内容");
    assert_eq!(migrated.remote_version, 3);
    assert_eq!(migrated.tag_ids, vec!["t1".to_string()]);
    assert!(!migrated.dirty);
    let hits = store.search_notes(Some("kb-p"), "迁移的正文", 10).unwrap();
    assert_eq!(hits.len(), 1);
    assert_eq!(hits[0].note_id, "srv-doc-guid");
}

#[test]
fn search_notes_excludes_deleted_and_returns_restored() {
    let store = LocalStore::open_in_memory().unwrap();
    let kb = RemoteKb {
        kb_id: "kb-p".to_string(),
        kind: KbKind::Personal,
        name: "Personal".to_string(),
        server_url: "https://mock".to_string(),
        role_level: 0,
        is_read_only: false,
    };
    store.upsert_kb("acc", &kb).unwrap();
    store
        .save_local_note(&NoteRecord {
            kb_id: "kb-p".to_string(),
            note_id: "n-del".to_string(),
            account_id: "acc".to_string(),
            folder_path: "/".to_string(),
            title: "回收站检索测试".to_string(),
            format: NoteFormat::Md,
            body: "关键词XYZ123正文".to_string(),
            remote_version: 1,
            body_version: 1,
            local_rev: 1,
            dirty: false,
            conflict_of: None,
            is_pinned: false,
            is_deleted: false,
            created_at: 1,
            updated_at: 1,
            last_opened_at: None,
            tag_ids: vec![],
        })
        .unwrap();

    assert_eq!(store.search_notes(Some("kb-p"), "XYZ123", 10).unwrap().len(), 1);
    store.mark_note_deleted("kb-p", "n-del", true, 2, true).unwrap();
    assert_eq!(store.search_notes(Some("kb-p"), "XYZ123", 10).unwrap().len(), 0);
    store.mark_note_deleted("kb-p", "n-del", false, 3, true).unwrap();
    assert_eq!(store.search_notes(Some("kb-p"), "XYZ123", 10).unwrap().len(), 1);
}

#[test]
fn wizserver_unwrap_md_html_ignores_prefix_and_unclosed_pre() {
    use note_core::adapters::wizserver::WizServerAdapter;

    let md_with_prefix = "Explain <prefix> tag usage";
    assert_eq!(WizServerAdapter::unwrap_md_html(md_with_prefix), md_with_prefix);

    let unclosed = "Text with <pre> without closing tag";
    assert_eq!(WizServerAdapter::unwrap_md_html(unclosed), unclosed);
}

#[test]
fn sha256_hex_bytes_hashes_raw_binary_without_utf8_corruption() {
    use note_core::db::sha256_hex_bytes;

    // Two distinct invalid UTF-8 byte sequences must yield distinct digests
    let a = [0xffu8, 0xfe, 0x00, 0x01];
    let b = [0x80u8, 0x81, 0x00, 0x01];
    assert_ne!(sha256_hex_bytes(&a), sha256_hex_bytes(&b));
}

#[test]
fn save_note_coalesces_pending_ops_and_rekey_updates_pending_entity_id() {
    let store = LocalStore::open_in_memory().unwrap();
    let kb = RemoteKb {
        kb_id: "kb-p".to_string(),
        kind: KbKind::Personal,
        name: "Personal".to_string(),
        server_url: "https://mock".to_string(),
        role_level: 0,
        is_read_only: false,
    };
    store.upsert_kb("acc", &kb).unwrap();
    let facade = NoteCoreFacade::new(store, Arc::new(MockAdapter::default()));

    let first = facade
        .save_note(SaveNoteInput {
            kb_id: "kb-p".to_string(),
            note_id: Some("local-1".to_string()),
            folder_path: "/".to_string(),
            title: "草稿".to_string(),
            body: "v1".to_string(),
            tag_ids: vec![],
        })
        .unwrap();
    facade
        .save_note(SaveNoteInput {
            kb_id: "kb-p".to_string(),
            note_id: Some(first.note_id.clone()),
            folder_path: "/".to_string(),
            title: "草稿".to_string(),
            body: "v2".to_string(),
            tag_ids: vec![],
        })
        .unwrap();
    let ops = facade.list_pending_ops(Some("kb-p")).unwrap();
    assert_eq!(ops.len(), 1);
    assert_eq!(ops[0].op_type, "create");
    assert!(ops[0].payload_json.contains("\"v2\""));
}

#[test]
fn wizserver_unwrap_md_html_handles_div_shell_and_numeric_entities() {
    let html = concat!(
        "<!doctype html><html><head>",
        "<meta http-equiv=\"Content-Type\" content=\"text/html; charset=utf-8\">",
        "<style id=\"wiz_custom_css\">.wiz-editor-body { font-size: 12pt; }</style>",
        "</head><body class=\"wiz-editor-body\">",
        "<div># 整理目标</div>",
        "<div><br/></div>",
        "<div>- item &amp; &#123;A&#125; &#x27;ok&#x27; &lt;tag&gt;</div>",
        "</body></html>"
    );
    let md = WizServerAdapter::unwrap_md_html(html);
    assert_eq!(md, "# 整理目标\n\n- item & {A} 'ok' <tag>");
    assert!(WizServerAdapter::looks_like_wiz_html(html));
    assert!(!WizServerAdapter::looks_like_wiz_html("# Plain Markdown\n<prefix>"));

    let fragment = "<div># case fail 跟踪</div><div>台账</div><div><br></div><div>- 还红</div>";
    assert!(WizServerAdapter::looks_like_wiz_html(fragment));
    assert_eq!(
        WizServerAdapter::unwrap_md_html(fragment),
        "# case fail 跟踪\n台账\n\n- 还红"
    );
    let markdown_with_later_div = "# Plain Markdown\n<div>later</div>";
    assert!(!WizServerAdapter::looks_like_wiz_html(markdown_with_later_div));
    assert_eq!(
        WizServerAdapter::unwrap_md_html(markdown_with_later_div),
        markdown_with_later_div
    );
}


#[test]
fn convert_legacy_note_strips_style_and_script_blocks() {
    let store = LocalStore::open_in_memory().unwrap();
    let kb = RemoteKb {
        kb_id: "kb-personal".to_string(),
        kind: KbKind::Personal,
        name: "Personal".to_string(),
        server_url: "https://example.invalid".to_string(),
        role_level: 0,
        is_read_only: false,
    };
    store.upsert_kb("acc-1", &kb).unwrap();
    store
        .save_local_note(&NoteRecord {
            kb_id: "kb-personal".to_string(),
            note_id: "legacy-1".to_string(),
            account_id: "acc-1".to_string(),
            folder_path: "/Docs".to_string(),
            title: "Old Note".to_string(),
            format: NoteFormat::HtmlLegacy,
            body: "<!doctype html><html><head><style id=\"wiz_custom_css\">body{font-size:12pt;}</style><script>alert(1)</script></head><body><div>Hello</div><div>World</div></body></html>".to_string(),
            remote_version: 2,
            body_version: 2,
            local_rev: 1,
            dirty: false,
            conflict_of: None,
            is_pinned: false,
            is_deleted: false,
            created_at: 100,
            updated_at: 100,
            last_opened_at: None,
            tag_ids: vec![],
        })
        .unwrap();
    let adapter = Arc::new(MockAdapter::default());
    let facade = NoteCoreFacade::new(store, adapter);
    let copy = facade
        .convert_legacy_note_to_md_copy("kb-personal", "legacy-1", "kb-personal")
        .unwrap();
    assert!(!copy.body.contains("font-size"), "CSS leaked into converted Markdown: {}", copy.body);
    assert!(!copy.body.contains("alert(1)"), "script leaked into converted Markdown: {}", copy.body);
    assert!(copy.body.contains("Hello") && copy.body.contains("World"));
}

#[test]
fn purge_note_removes_local_record_and_fts() {
    let store = LocalStore::open_in_memory().unwrap();
    let kb = RemoteKb {
        kb_id: "kb-personal".to_string(),
        kind: KbKind::Personal,
        name: "Personal".to_string(),
        server_url: "https://example.invalid".to_string(),
        role_level: 0,
        is_read_only: false,
    };
    store.upsert_kb("acc-1", &kb).unwrap();
    let adapter = Arc::new(MockAdapter::default());
    let facade = NoteCoreFacade::new(store, adapter);
    let created = facade
        .save_note(SaveNoteInput {
            kb_id: "kb-personal".to_string(),
            note_id: None,
            folder_path: "/".to_string(),
            title: "TempTrash.md".to_string(),
            body: "unique_purge_token_xyz".to_string(),
            tag_ids: vec![],
        })
        .unwrap();
    facade.delete_note("kb-personal", &created.note_id).unwrap();
    facade.purge_note("kb-personal", &created.note_id).unwrap();
    assert!(facade.get_note("kb-personal", &created.note_id).unwrap().is_none());
    let hits = facade
        .search_notes(Some("kb-personal"), "unique_purge_token_xyz", 10)
        .unwrap();
    assert!(hits.is_empty());
}


#[test]
fn restore_session_seeds_personal_kb_for_upgrade_users() {
    let store = LocalStore::open_in_memory().unwrap();
    let adapter = Arc::new(MockAdapter::default());
    let facade = NoteCoreFacade::new(store, adapter);
    facade.restore_session(Session {
        account_id: "https://example.invalid:alice".to_string(),
        user_id: "alice".to_string(),
        server_url: "https://example.invalid".to_string(),
        personal_kb_id: "kb-personal-upgrade".to_string(),
        personal_kb_server: "https://example.invalid".to_string(),
        token: "tok-123".to_string(),
    });
    let kbs = facade.list_kbs().unwrap();
    assert_eq!(kbs.len(), 1);
    assert_eq!(kbs[0].kb_id, "kb-personal-upgrade");
}

#[tokio::test]
async fn share_link_create_and_revoke_roundtrip() {
    let store = LocalStore::open_in_memory().unwrap();
    let adapter = Arc::new(MockAdapter::default());
    let facade = NoteCoreFacade::new(store, adapter);
    facade.restore_session(Session {
        account_id: "https://example.invalid:alice".to_string(),
        user_id: "alice".to_string(),
        server_url: "https://example.invalid".to_string(),
        personal_kb_id: "kb-personal".to_string(),
        personal_kb_server: "https://example.invalid".to_string(),
        token: "tok-share".to_string(),
    });
    let info = facade
        .create_share_link("kb-personal", "doc-42", Some("1234"), Some(7))
        .await
        .unwrap();
    assert_eq!(info.kb_id, "kb-personal");
    assert_eq!(info.note_id, "doc-42");
    assert_eq!(info.share_id.as_deref(), Some("sh-doc-42"));
    assert_eq!(info.share_url, "https://example.invalid/wapp/pages/view/share/s/sh-doc-42");
    assert_eq!(info.password.as_deref(), Some("1234"));
    assert_eq!(info.expire_days, Some(7));
    facade
        .revoke_share_link("kb-personal", "doc-42", info.share_id.as_deref())
        .await
        .unwrap();
}

#[tokio::test]
async fn resource_disk_cache_serves_offline_after_download_and_deduplicates() {
    let cache_dir = std::env::temp_dir().join(format!(
        "wiznote_res_cache_test_{}",
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_nanos()
    ));
    let store = LocalStore::open_in_memory_with_cache_dir(&cache_dir).unwrap();
    let adapter = Arc::new(MockAdapter::default());
    let facade = NoteCoreFacade::new(store, adapter);
    facade.restore_session(Session {
        account_id: "https://example.invalid:alice".to_string(),
        user_id: "alice".to_string(),
        server_url: "https://example.invalid".to_string(),
        personal_kb_id: "kb-personal".to_string(),
        personal_kb_server: "https://example.invalid".to_string(),
        token: "tok-cache".to_string(),
    });
    let note = facade
        .save_note(SaveNoteInput {
            kb_id: "kb-personal".to_string(),
            note_id: None,
            folder_path: "/".to_string(),
            title: "ImgTest.md".to_string(),
            body: "![](index_files/pic.png)".to_string(),
            tag_ids: vec![],
        })
        .unwrap();

    // 1. Upload writes through to disk cache immediately
    let payload = vec![0x89, 0x50, 0x4E, 0x47, 1, 2, 3, 4];
    facade
        .upload_resource(
            "kb-personal",
            &note.note_id,
            "pic.png".to_string(),
            "image/png".to_string(),
            payload.clone(),
        )
        .await
        .unwrap();

    // 2. Even after logout (offline / unauthenticated), download_resource serves from local disk cache
    facade.logout();
    let cached = facade
        .download_resource("kb-personal", &note.note_id, "pic.png")
        .await
        .unwrap();
    assert_eq!(cached, payload);

    // 3. Stats reflect deduplicated blob on disk, and clear removes it
    let stats = facade.resource_cache_stats().unwrap();
    assert_eq!(stats.file_count, 1);
    assert_eq!(stats.total_bytes, payload.len() as u64);

    facade.clear_resource_cache().unwrap();
    let after = facade.resource_cache_stats().unwrap();
    assert_eq!(after.file_count, 0);
    assert_eq!(after.total_bytes, 0);
    let _ = std::fs::remove_dir_all(&cache_dir);
}

#[tokio::test]
async fn flush_rekey_reports_server_id_for_same_title_notes() {
    let adapter = Arc::new(MockAdapter::default());
    adapter
        .rekey_map
        .lock()
        .unwrap()
        .insert("local-a".to_string(), "srv-a".to_string());
    adapter
        .rekey_map
        .lock()
        .unwrap()
        .insert("local-b".to_string(), "srv-b".to_string());
    let store = LocalStore::open_in_memory().unwrap();
    let facade = NoteCoreFacade::new(store, adapter);
    facade
        .login(LoginRequest {
            server_url: "https://mock".to_string(),
            user_id: "alice".to_string(),
            password: "pw".to_string(),
            tls_ca_pem: None,
            tls_allow_fingerprint: None,
            trust_self_signed: false,
        })
        .await
        .unwrap();
    for id in ["local-a", "local-b"] {
        facade
            .save_note(SaveNoteInput {
                kb_id: "kb-personal".to_string(),
                note_id: Some(id.to_string()),
                folder_path: "/同名".to_string(),
                title: "同名.md".to_string(),
                body: format!("body-{id}"),
                tag_ids: vec![],
            })
            .unwrap();
    }
    let flush = facade.flush_pending_ops().await.unwrap();
    assert_eq!(flush.rekeyed.len(), 2);
    let mut pairs: Vec<(String, String)> = flush
        .rekeyed
        .iter()
        .map(|r| (r.from_note_id.clone(), r.to_note_id.clone()))
        .collect();
    pairs.sort();
    assert_eq!(
        pairs,
        vec![
            ("local-a".to_string(), "srv-a".to_string()),
            ("local-b".to_string(), "srv-b".to_string()),
        ]
    );
    assert!(facade.get_note("kb-personal", "local-a").unwrap().is_none());
    assert!(facade.get_note("kb-personal", "local-b").unwrap().is_none());
    let a = facade.get_note("kb-personal", "srv-a").unwrap().unwrap();
    let b = facade.get_note("kb-personal", "srv-b").unwrap().unwrap();
    assert_eq!(a.title, b.title);
    assert_eq!(a.body, "body-local-a");
    assert_eq!(b.body, "body-local-b");
}

#[test]
fn sync_summary_keeps_local_pin() {
    let store = LocalStore::open_in_memory().unwrap();
    let kb = RemoteKb {
        kb_id: "kb-p".to_string(),
        kind: KbKind::Personal,
        name: "Personal".to_string(),
        server_url: "https://mock".to_string(),
        role_level: 0,
        is_read_only: false,
    };
    store.upsert_kb("acc", &kb).unwrap();
    store
        .save_local_note(&NoteRecord {
            kb_id: "kb-p".to_string(),
            note_id: "n1".to_string(),
            account_id: "acc".to_string(),
            folder_path: "/".to_string(),
            title: "Pin.md".to_string(),
            format: NoteFormat::Md,
            body: "pinned body".to_string(),
            remote_version: 1,
            body_version: 1,
            local_rev: 1,
            dirty: false,
            conflict_of: None,
            is_pinned: true,
            is_deleted: false,
            created_at: 1,
            updated_at: 1,
            last_opened_at: None,
            tag_ids: vec![],
        })
        .unwrap();
    store
        .upsert_note_summary(
            &NoteSummary {
                kb_id: "kb-p".to_string(),
                note_id: "n1".to_string(),
                account_id: "acc".to_string(),
                folder_path: "/".to_string(),
                title: "Pin.md".to_string(),
                format: NoteFormat::Md,
                remote_version: 2,
                local_rev: 1,
                dirty: false,
                conflict_of: None,
                is_pinned: false,
                is_deleted: false,
                updated_at: 2,
                tag_ids: vec![],
            },
            "",
        )
        .unwrap();
    let note = store.get_note_record("kb-p", "n1").unwrap().unwrap();
    assert!(note.is_pinned);
    assert_eq!(note.remote_version, 2);
}

#[tokio::test]
async fn resolve_conflict_keep_remote_and_keep_both() {
    let adapter = Arc::new(MockAdapter::default());
    let store = LocalStore::open_in_memory().unwrap();
    let facade = NoteCoreFacade::new(store, adapter.clone());
    facade
        .login(LoginRequest {
            server_url: "https://mock".to_string(),
            user_id: "alice".to_string(),
            password: "pw".to_string(),
            tls_ca_pem: None,
            tls_allow_fingerprint: None,
            trust_self_signed: false,
        })
        .await
        .unwrap();
    let saved = facade
        .save_note(SaveNoteInput {
            kb_id: "kb-personal".to_string(),
            note_id: Some("doc-1".to_string()),
            folder_path: "/".to_string(),
            title: "Note.md".to_string(),
            body: "v1".to_string(),
            tag_ids: vec![],
        })
        .unwrap();
    facade.flush_pending_ops().await.unwrap();
    *adapter.conflict_once.lock().unwrap() = true;
    facade
        .save_note(SaveNoteInput {
            kb_id: "kb-personal".to_string(),
            note_id: Some(saved.note_id.clone()),
            folder_path: "/".to_string(),
            title: "Note.md".to_string(),
            body: "local edit".to_string(),
            tag_ids: vec![],
        })
        .unwrap();
    let flush = facade.flush_pending_ops().await.unwrap();
    let copy_id = flush.conflict_copies[0].copy_note_id.clone();
    let both = facade
        .resolve_conflict("kb-personal", &copy_id, "keep_both")
        .unwrap();
    assert!(both.conflict_of.is_none());
    assert_eq!(both.note_id, copy_id);
    assert!(facade.get_note("kb-personal", &saved.note_id).unwrap().is_some());
    facade.flush_pending_ops().await.unwrap();

    *adapter.conflict_once.lock().unwrap() = true;
    facade
        .save_note(SaveNoteInput {
            kb_id: "kb-personal".to_string(),
            note_id: Some(saved.note_id.clone()),
            folder_path: "/".to_string(),
            title: "Note.md".to_string(),
            body: "second local".to_string(),
            tag_ids: vec![],
        })
        .unwrap();
    let flush = facade.flush_pending_ops().await.unwrap();
    let copy_id = flush.conflict_copies[0].copy_note_id.clone();
    let remote = facade
        .resolve_conflict("kb-personal", &copy_id, "keep_remote")
        .unwrap();
    assert_eq!(remote.note_id, saved.note_id);
    assert_eq!(remote.body, "REMOTE VERSION");
    assert!(facade.get_note("kb-personal", &copy_id).unwrap().is_none());
}

#[tokio::test]
async fn pending_ops_are_isolated_per_account() {
    let adapter = Arc::new(MockAdapter::default());
    let store = LocalStore::open_in_memory().unwrap();
    let facade = NoteCoreFacade::new(store, adapter.clone());

    facade
        .login(LoginRequest {
            server_url: "https://mock".to_string(),
            user_id: "alice".to_string(),
            password: "pw".to_string(),
            tls_ca_pem: None,
            tls_allow_fingerprint: None,
            trust_self_signed: false,
        })
        .await
        .unwrap();
    facade
        .save_note(SaveNoteInput {
            kb_id: "kb-personal".to_string(),
            note_id: Some("alice-offline-1".to_string()),
            folder_path: "/".to_string(),
            title: "Alice.md".to_string(),
            body: "secret".to_string(),
            tag_ids: vec![],
        })
        .unwrap();
    assert_eq!(facade.list_pending_ops(None).unwrap().len(), 1);

    // Switch session to another account sharing the same SQLite DB.
    facade.restore_session(Session {
        account_id: "https://mock::bob".to_string(),
        user_id: "bob".to_string(),
        server_url: "https://mock".to_string(),
        personal_kb_id: "kb-bob".to_string(),
        personal_kb_server: "https://mock".to_string(),
        token: "bob-token".to_string(),
    });
    assert_eq!(facade.list_pending_ops(None).unwrap().len(), 0);
    let report = facade.flush_pending_ops().await.unwrap();
    assert_eq!(report.succeeded, 0);
    assert_eq!(*adapter.upsert_calls.lock().unwrap(), 0);
}

#[tokio::test]
async fn resolve_conflict_queues_remote_delete_when_copy_already_synced() {
    let adapter = Arc::new(MockAdapter::default());
    let store = LocalStore::open_in_memory().unwrap();
    let facade = NoteCoreFacade::new(store, adapter.clone());
    facade
        .login(LoginRequest {
            server_url: "https://mock".to_string(),
            user_id: "alice".to_string(),
            password: "pw".to_string(),
            tls_ca_pem: None,
            tls_allow_fingerprint: None,
            trust_self_signed: false,
        })
        .await
        .unwrap();
    let saved = facade
        .save_note(SaveNoteInput {
            kb_id: "kb-personal".to_string(),
            note_id: Some("doc-sync-copy".to_string()),
            folder_path: "/".to_string(),
            title: "Doc.md".to_string(),
            body: "v1".to_string(),
            tag_ids: vec![],
        })
        .unwrap();
    facade.flush_pending_ops().await.unwrap();

    *adapter.conflict_once.lock().unwrap() = true;
    facade
        .save_note(SaveNoteInput {
            kb_id: "kb-personal".to_string(),
            note_id: Some(saved.note_id.clone()),
            folder_path: "/".to_string(),
            title: "Doc.md".to_string(),
            body: "local edit".to_string(),
            tag_ids: vec![],
        })
        .unwrap();
    let first_flush = facade.flush_pending_ops().await.unwrap();
    let copy_id = first_flush.conflict_copies[0].copy_note_id.clone();

    // Flush a second time so the conflict copy itself is uploaded (remote_version > 0).
    let second_flush = facade.flush_pending_ops().await.unwrap();
    assert_eq!(second_flush.succeeded, 1);
    let synced_copy = facade.get_note("kb-personal", &copy_id).unwrap().unwrap();
    assert!(synced_copy.remote_version > 0);

    // Resolving with keep_remote must queue a remote delete op for the synced conflict copy.
    facade
        .resolve_conflict("kb-personal", &copy_id, "keep_remote")
        .unwrap();
    let ops = facade.list_pending_ops(Some("kb-personal")).unwrap();
    assert_eq!(ops.len(), 1);
    assert_eq!(ops[0].entity_id, copy_id);
    assert_eq!(ops[0].op_type, "delete");
}

#[test]
fn parse_sha256_fingerprint_normalizes_and_validates() {
    use note_core::adapters::wizserver::WizServerAdapter;
    let raw = "SHA256:AA:BB:cc:dd:00:11:22:33:44:55:66:77:88:99:aa:bb:cc:dd:ee:ff:01:23:45:67:89:ab:cd:ef:fe:dc:ba:98";
    let parsed = WizServerAdapter::parse_sha256_fingerprint(raw).unwrap();
    assert_eq!(parsed[0], 0xaa);
    assert_eq!(parsed[1], 0xbb);
    assert_eq!(parsed[31], 0x98);
    assert!(WizServerAdapter::parse_sha256_fingerprint("too-short").is_err());
    assert!(WizServerAdapter::parse_sha256_fingerprint(&"zz".repeat(32)).is_err());
}

#[test]
fn wizserver_share_base_and_url_normalization() {
    assert_eq!(
        WizServerAdapter::resolve_share_base("https://120.26.116.164:9005/", None),
        "https://120.26.116.164:9005/share"
    );
    assert_eq!(
        WizServerAdapter::resolve_share_base(
            "https://120.26.116.164:9005",
            Some("http://120.26.116.164:9005/share/")
        ),
        "https://120.26.116.164:9005/share"
    );
    assert_eq!(
        WizServerAdapter::resolve_share_base("https://as.wiz.cn", Some("https://fromwiz.com/share")),
        "https://fromwiz.com/share"
    );
    assert_eq!(
        WizServerAdapter::normalize_share_url(
            "https://120.26.116.164:9005",
            "https://120.26.116.164:9005/share",
            Some("http://120.26.116.164:9005/wapp/pages/view/share/s/abc123"),
            Some("abc123")
        )
        .as_deref(),
        Some("https://120.26.116.164:9005/wapp/pages/view/share/s/abc123")
    );
    assert_eq!(
        WizServerAdapter::normalize_share_url(
            "https://120.26.116.164:9005",
            "https://120.26.116.164:9005/share",
            None,
            Some("abc123")
        )
        .as_deref(),
        Some("https://120.26.116.164:9005/share/s/abc123")
    );
    assert_eq!(
        WizServerAdapter::format_iso8601_utc(1_704_067_200),
        "2024-01-01T00:00:00.000Z"
    );
}


