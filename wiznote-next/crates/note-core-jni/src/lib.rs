use std::path::PathBuf;
use std::sync::{Arc, OnceLock, RwLock};

use base64::engine::general_purpose::STANDARD as BASE64;
use base64::Engine;
use jni::objects::{JClass, JString};
use jni::sys::jstring;
use jni::JNIEnv;
use note_core::adapters::wizserver::WizServerAdapter;
use note_core::db::LocalStore;
use note_core::facade::NoteCoreFacade;
use note_core::models::{LoginRequest, SaveNoteInput, Session, TagUpsert};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

pub struct CoreInstance {
    pub db_path: String,
    pub facade: NoteCoreFacade,
    pub adapter: Arc<WizServerAdapter>,
}

struct NativeRuntime {
    rt: tokio::runtime::Runtime,
    instance: RwLock<Option<Arc<CoreInstance>>>,
}

static RUNTIME: OnceLock<NativeRuntime> = OnceLock::new();

fn runtime() -> &'static NativeRuntime {
    RUNTIME.get_or_init(|| {
        let rt = tokio::runtime::Builder::new_multi_thread()
            .enable_all()
            .worker_threads(2)
            .build()
            .expect("failed to build tokio runtime for note-core-jni");
        NativeRuntime {
            rt,
            instance: RwLock::new(None),
        }
    })
}

#[derive(Debug, Serialize)]
struct RpcEnvelope {
    ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    data: Option<Value>,
    #[serde(skip_serializing_if = "Option::is_none")]
    error: Option<String>,
}

fn ok_envelope(data: Value) -> String {
    serde_json::to_string(&RpcEnvelope {
        ok: true,
        data: Some(data),
        error: None,
    })
    .unwrap_or_else(|e| format!("{{\"ok\":false,\"error\":\"serialize error: {e}\"}}"))
}

fn err_envelope(msg: impl Into<String>) -> String {
    serde_json::to_string(&RpcEnvelope {
        ok: false,
        data: None,
        error: Some(msg.into()),
    })
    .unwrap_or_else(|_| "{\"ok\":false,\"error\":\"unknown error\"}".to_string())
}

pub fn init_core(db_path: &str) -> Result<Arc<CoreInstance>, String> {
    {
        let guard = runtime()
            .instance
            .read()
            .unwrap_or_else(|e| e.into_inner());
        if let Some(existing) = guard.as_ref() {
            if existing.db_path == db_path {
                return Ok(existing.clone());
            }
        }
    }
    let path = PathBuf::from(db_path);
    if let Some(parent) = path.parent() {
        if !parent.as_os_str().is_empty() {
            std::fs::create_dir_all(parent)
                .map_err(|e| format!("failed to create db parent dir: {e}"))?;
        }
    }
    let store = LocalStore::open(path).map_err(|e| e.to_string())?;
    let adapter = Arc::new(WizServerAdapter::new(None).map_err(|e| e.to_string())?);
    let facade = NoteCoreFacade::new(store, adapter.clone());
    let inst = Arc::new(CoreInstance {
        db_path: db_path.to_string(),
        facade,
        adapter,
    });
    let mut guard = runtime()
        .instance
        .write()
        .unwrap_or_else(|e| e.into_inner());
    if let Some(existing) = guard.as_ref() {
        if existing.db_path == db_path {
            return Ok(existing.clone());
        }
    }
    *guard = Some(inst.clone());
    Ok(inst)
}

fn current_instance() -> Result<Arc<CoreInstance>, String> {
    runtime()
        .instance
        .read()
        .unwrap_or_else(|e| e.into_inner())
        .clone()
        .ok_or_else(|| "note-core is not initialized; call nativeInit(dbPath) first".to_string())
}

#[derive(Debug, Deserialize)]
struct LoginParams {
    server_url: String,
    user_id: String,
    password: String,
    tls_ca_pem: Option<String>,
    tls_fingerprint: Option<String>,
    #[serde(default)]
    trust_self_signed: bool,
}

#[derive(Debug, Deserialize)]
struct RestoreSessionParams {
    session: Session,
    tls_ca_pem: Option<String>,
    #[serde(default)]
    trust_self_signed: bool,
}

#[derive(Debug, Deserialize)]
struct KbIdParams {
    kb_id: String,
}

#[derive(Debug, Deserialize)]
struct ListNotesParams {
    kb_id: String,
    #[serde(default = "default_true")]
    include_deleted: bool,
}

fn default_true() -> bool {
    true
}

#[derive(Debug, Deserialize)]
struct NoteKeyParams {
    kb_id: String,
    note_id: String,
}

#[derive(Debug, Deserialize)]
struct ConvertLegacyParams {
    source_kb_id: String,
    note_id: String,
    target_kb_id: String,
}

#[derive(Debug, Deserialize)]
struct FolderPathParams {
    kb_id: String,
    path: String,
}

#[derive(Debug, Deserialize)]
struct RenameFolderParams {
    kb_id: String,
    old_path: String,
    new_path: String,
}

#[derive(Debug, Deserialize)]
struct UpsertTagParams {
    kb_id: String,
    tag: TagUpsert,
}

#[derive(Debug, Deserialize)]
struct DeleteTagParams {
    kb_id: String,
    tag_id: String,
}

#[derive(Debug, Deserialize)]
struct FetchRevisionParams {
    kb_id: String,
    note_id: String,
    rev_id: String,
}

#[derive(Debug, Deserialize)]
struct UploadResourceParams {
    kb_id: String,
    note_id: String,
    name: String,
    mime_type: String,
    bytes_base64: String,
}

#[derive(Debug, Deserialize)]
struct DownloadResourceParams {
    kb_id: String,
    note_id: String,
    name: String,
}

#[derive(Debug, Deserialize)]
struct SearchNotesParams {
    kb_id: Option<String>,
    query: String,
    #[serde(default = "default_search_limit")]
    limit: usize,
}

fn default_search_limit() -> usize {
    50
}

#[derive(Debug, Deserialize)]
struct OptionalKbParams {
    kb_id: Option<String>,
}

#[derive(Debug, Deserialize)]
struct OpIdParams {
    op_id: String,
}

#[derive(Debug, Deserialize)]
struct CreateShareLinkParams {
    kb_id: String,
    note_id: String,
    password: Option<String>,
    expire_days: Option<u32>,
}

#[derive(Debug, Deserialize)]
struct RevokeShareLinkParams {
    kb_id: String,
    note_id: String,
    share_id: Option<String>,
}

#[derive(Debug, Deserialize)]
struct SetPinnedParams {
    kb_id: String,
    note_id: String,
    pinned: bool,
}

#[derive(Debug, Deserialize)]
struct ResolveConflictParams {
    kb_id: String,
    copy_note_id: String,
    action: String,
}

/// Pure-Rust JSON RPC dispatcher shared between Android JNI and host unit tests.
pub async fn dispatch_async(
    inst: &CoreInstance,
    method: &str,
    payload_json: &str,
) -> Result<Value, String> {
    let raw = if payload_json.trim().is_empty() {
        "{}"
    } else {
        payload_json
    };
    let to_val = |v: Result<Value, serde_json::Error>| v.map_err(|e| e.to_string());

    match method {
        "core_version" => Ok(json!({
            "crate": "note-core-jni",
            "version": env!("CARGO_PKG_VERSION"),
        })),
        "get_capabilities" => to_val(serde_json::to_value(inst.facade.capabilities())),
        "current_session" => to_val(serde_json::to_value(inst.facade.current_session())),
        "logout" => {
            inst.facade.logout();
            Ok(json!({ "logged_out": true }))
        }
        "restore_session" => {
            let p: RestoreSessionParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            inst.adapter
                .configure_tls(p.tls_ca_pem.as_deref(), p.trust_self_signed)
                .map_err(|e| e.to_string())?;
            inst.facade.restore_session(p.session.clone());
            to_val(serde_json::to_value(p.session))
        }
        "login" => {
            let p: LoginParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            let session = inst
                .facade
                .login(LoginRequest {
                    server_url: p.server_url,
                    user_id: p.user_id,
                    password: p.password,
                    tls_ca_pem: p.tls_ca_pem,
                    tls_allow_fingerprint: p.tls_fingerprint,
                    trust_self_signed: p.trust_self_signed,
                })
                .await
                .map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(session))
        }
        "list_kbs" => {
            let kbs = inst.facade.list_kbs().map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(kbs))
        }
        "refresh_kbs" => {
            let kbs = inst.facade.refresh_kbs().await.map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(kbs))
        }
        "list_folders" => {
            let p: KbIdParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            let folders = inst.facade.list_folders(&p.kb_id).map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(folders))
        }
        "list_tags" => {
            let p: KbIdParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            let tags = inst.facade.list_tags(&p.kb_id).map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(tags))
        }
        "list_notes" => {
            let p: ListNotesParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            let notes = inst
                .facade
                .list_notes(&p.kb_id, p.include_deleted)
                .map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(notes))
        }
        "get_note" => {
            let p: NoteKeyParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            let note = inst
                .facade
                .get_note(&p.kb_id, &p.note_id)
                .map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(note))
        }
        "fetch_note" => {
            let p: NoteKeyParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            let note = inst
                .facade
                .fetch_note_if_needed(&p.kb_id, &p.note_id)
                .await
                .map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(note))
        }
        "mark_note_opened" => {
            let p: NoteKeyParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            inst.facade
                .mark_note_opened(&p.kb_id, &p.note_id)
                .map_err(|e| e.to_string())?;
            Ok(json!({ "ok": true }))
        }
        "save_note" => {
            let input: SaveNoteInput = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            let saved = inst.facade.save_note(input).map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(saved))
        }
        "delete_note" => {
            let p: NoteKeyParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            inst.facade
                .delete_note(&p.kb_id, &p.note_id)
                .map_err(|e| e.to_string())?;
            Ok(json!({ "ok": true }))
        }
        "restore_note" => {
            let p: NoteKeyParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            inst.facade
                .restore_note(&p.kb_id, &p.note_id)
                .map_err(|e| e.to_string())?;
            Ok(json!({ "ok": true }))
        }
        "purge_note" => {
            let p: NoteKeyParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            inst.facade
                .purge_note(&p.kb_id, &p.note_id)
                .map_err(|e| e.to_string())?;
            Ok(json!({ "ok": true }))
        }
        "convert_legacy_copy" => {
            let p: ConvertLegacyParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            let copy = inst
                .facade
                .convert_legacy_note_to_md_copy(&p.source_kb_id, &p.note_id, &p.target_kb_id)
                .map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(copy))
        }
        "create_folder" => {
            let p: FolderPathParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            let folder = inst
                .facade
                .create_folder(&p.kb_id, &p.path)
                .map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(folder))
        }
        "rename_folder" => {
            let p: RenameFolderParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            inst.facade
                .rename_folder(&p.kb_id, &p.old_path, &p.new_path)
                .map_err(|e| e.to_string())?;
            Ok(json!({ "ok": true }))
        }
        "delete_folder" => {
            let p: FolderPathParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            inst.facade
                .delete_folder(&p.kb_id, &p.path)
                .map_err(|e| e.to_string())?;
            Ok(json!({ "ok": true }))
        }
        "upsert_tag" => {
            let p: UpsertTagParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            let tag = inst
                .facade
                .upsert_tag(&p.kb_id, p.tag)
                .await
                .map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(tag))
        }
        "delete_tag" => {
            let p: DeleteTagParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            inst.facade
                .delete_tag(&p.kb_id, &p.tag_id)
                .await
                .map_err(|e| e.to_string())?;
            Ok(json!({ "ok": true }))
        }
        "list_revisions" => {
            let p: NoteKeyParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            let revs = inst
                .facade
                .list_revisions(&p.kb_id, &p.note_id)
                .await
                .map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(revs))
        }
        "fetch_revision" => {
            let p: FetchRevisionParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            let body = inst
                .facade
                .fetch_revision(&p.kb_id, &p.note_id, &p.rev_id)
                .await
                .map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(body))
        }
        "upload_resource" => {
            let p: UploadResourceParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            let bytes = BASE64
                .decode(&p.bytes_base64)
                .map_err(|e| format!("invalid base64 payload: {e}"))?;
            let res = inst
                .facade
                .upload_resource(&p.kb_id, &p.note_id, p.name, p.mime_type, bytes)
                .await
                .map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(res))
        }
        "download_resource" => {
            let p: DownloadResourceParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            let bytes = inst
                .facade
                .download_resource(&p.kb_id, &p.note_id, &p.name)
                .await
                .map_err(|e| e.to_string())?;
            Ok(json!({ "bytes_base64": BASE64.encode(bytes) }))
        }
        "search_notes" => {
            let p: SearchNotesParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            let hits = inst
                .facade
                .search_notes(p.kb_id.as_deref(), &p.query, p.limit)
                .map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(hits))
        }
        "list_pending_ops" => {
            let p: OptionalKbParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            let ops = inst
                .facade
                .list_pending_ops(p.kb_id.as_deref())
                .map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(ops))
        }
        "flush_pending_ops" => {
            let report = inst
                .facade
                .flush_pending_ops()
                .await
                .map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(report))
        }
        "retry_pending_op" => {
            let p: OpIdParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            inst.facade
                .retry_pending_op(&p.op_id)
                .map_err(|e| e.to_string())?;
            Ok(json!({ "ok": true }))
        }
        "discard_pending_op" => {
            let p: OpIdParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            inst.facade
                .discard_pending_op(&p.op_id)
                .map_err(|e| e.to_string())?;
            Ok(json!({ "ok": true }))
        }
        "sync_kb" => {
            let p: KbIdParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            let report = inst
                .facade
                .sync_kb(&p.kb_id)
                .await
                .map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(report))
        }
        "create_share_link" => {
            let p: CreateShareLinkParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            let info = inst
                .facade
                .create_share_link(&p.kb_id, &p.note_id, p.password.as_deref(), p.expire_days)
                .await
                .map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(info))
        }
        "resource_cache_stats" => {
            let stats = inst.facade.resource_cache_stats().map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(stats))
        }
        "clear_resource_cache" => {
            inst.facade.clear_resource_cache().map_err(|e| e.to_string())?;
            Ok(json!({ "ok": true }))
        }
        "revoke_share_link" => {
            let p: RevokeShareLinkParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            inst.facade
                .revoke_share_link(&p.kb_id, &p.note_id, p.share_id.as_deref())
                .await
                .map_err(|e| e.to_string())?;
            Ok(json!({ "ok": true }))
        }
        "set_note_pinned" => {
            let p: SetPinnedParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            let note = inst
                .facade
                .set_note_pinned(&p.kb_id, &p.note_id, p.pinned)
                .map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(note))
        }
        "resolve_conflict" => {
            let p: ResolveConflictParams = serde_json::from_str(raw).map_err(|e| e.to_string())?;
            let note = inst
                .facade
                .resolve_conflict(&p.kb_id, &p.copy_note_id, &p.action)
                .map_err(|e| e.to_string())?;
            to_val(serde_json::to_value(note))
        }
        other => Err(format!("unknown native core method: {other}")),
    }
}

fn to_jstring(env: &mut JNIEnv, s: String) -> jstring {
    env.new_string(s)
        .map(|js| js.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

fn format_panic(payload: Box<dyn std::any::Any + Send>) -> String {
    if let Some(s) = payload.downcast_ref::<&str>() {
        format!("native panic: {s}")
    } else if let Some(s) = payload.downcast_ref::<String>() {
        format!("native panic: {s}")
    } else {
        "native panic: unknown payload".to_string()
    }
}

#[no_mangle]
pub extern "system" fn Java_com_awangbrace_wiznote_data_nativecore_NativeNoteCore_nativeInit(
    mut env: JNIEnv,
    _class: JClass,
    db_path: JString,
) -> jstring {
    let path: String = match env.get_string(&db_path) {
        Ok(s) => s.into(),
        Err(e) => return to_jstring(&mut env, err_envelope(format!("invalid dbPath string: {e}"))),
    };
    let response = match std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| init_core(&path))) {
        Ok(Ok(_)) => ok_envelope(json!({ "initialized": true, "db_path": path })),
        Ok(Err(err)) => err_envelope(err),
        Err(panic_payload) => err_envelope(format_panic(panic_payload)),
    };
    to_jstring(&mut env, response)
}

#[no_mangle]
pub extern "system" fn Java_com_awangbrace_wiznote_data_nativecore_NativeNoteCore_nativeInvoke(
    mut env: JNIEnv,
    _class: JClass,
    method: JString,
    payload_json: JString,
) -> jstring {
    let method_str: String = match env.get_string(&method) {
        Ok(s) => s.into(),
        Err(e) => return to_jstring(&mut env, err_envelope(format!("invalid method string: {e}"))),
    };
    let payload_str: String = match env.get_string(&payload_json) {
        Ok(s) => s.into(),
        Err(e) => return to_jstring(&mut env, err_envelope(format!("invalid payload string: {e}"))),
    };

    let response = match std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        match current_instance() {
            Ok(inst) => match runtime()
                .rt
                .block_on(dispatch_async(&inst, &method_str, &payload_str))
            {
                Ok(data) => ok_envelope(data),
                Err(err) => err_envelope(err),
            },
            Err(err) => err_envelope(err),
        }
    })) {
        Ok(resp) => resp,
        Err(panic_payload) => err_envelope(format_panic(panic_payload)),
    };
    to_jstring(&mut env, response)
}

#[cfg(test)]
mod tests {
    use super::*;
    use note_core::models::{KbKind, RemoteKb};

    #[tokio::test]
    async fn dispatch_roundtrip_save_search_and_purge() {
        let store = LocalStore::open_in_memory().unwrap();
        store
            .upsert_kb(
                "acc-jni",
                &RemoteKb {
                    kb_id: "kb-1".to_string(),
                    kind: KbKind::Personal,
                    name: "Personal".to_string(),
                    server_url: "https://example.invalid".to_string(),
                    role_level: 0,
                    is_read_only: false,
                },
            )
            .unwrap();
        let adapter = Arc::new(WizServerAdapter::new(None).unwrap());
        let inst = CoreInstance {
            db_path: ":memory:".to_string(),
            facade: NoteCoreFacade::new(store, adapter.clone()),
            adapter,
        };

        let ver = dispatch_async(&inst, "core_version", "{}").await.unwrap();
        assert_eq!(ver["crate"], "note-core-jni");

        let saved = dispatch_async(
            &inst,
            "save_note",
            r#"{"kb_id":"kb-1","note_id":null,"folder_path":"/","title":"JNI Test.md","body":"hello shared rust core","tag_ids":[]}"#,
        )
        .await
        .unwrap();
        let note_id = saved["note_id"].as_str().unwrap().to_string();

        let hits = dispatch_async(
            &inst,
            "search_notes",
            r#"{"kb_id":"kb-1","query":"shared","limit":10}"#,
        )
        .await
        .unwrap();
        assert_eq!(hits.as_array().unwrap().len(), 1);

        dispatch_async(
            &inst,
            "purge_note",
            &json!({ "kb_id": "kb-1", "note_id": note_id }).to_string(),
        )
        .await
        .unwrap();

        let after = dispatch_async(
            &inst,
            "get_note",
            &json!({ "kb_id": "kb-1", "note_id": note_id }).to_string(),
        )
        .await
        .unwrap();
        assert!(after.is_null());
    }

    #[tokio::test]
    async fn dispatch_unknown_method_returns_error() {
        let store = LocalStore::open_in_memory().unwrap();
        let adapter = Arc::new(WizServerAdapter::new(None).unwrap());
        let inst = CoreInstance {
            db_path: ":memory:".to_string(),
            facade: NoteCoreFacade::new(store, adapter.clone()),
            adapter,
        };
        let err = dispatch_async(&inst, "non_existent_method", "{}")
            .await
            .unwrap_err();
        assert!(err.contains("unknown native core method"));
    }
}
