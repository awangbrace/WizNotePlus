#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use note_core::adapters::wizserver::WizServerAdapter;
use note_core::db::LocalStore;
use note_core::facade::NoteCoreFacade;
use note_core::models::{
    FlushReport, Folder, LoginRequest, NoteFormat, NoteRecord, PendingOpRecord, RemoteKb,
    RemoteNoteBody, RemoteResource, ResourceCacheStats, RevisionMeta, SaveNoteInput, SearchHit,
    ServerCapabilities, ShareLinkInfo, SyncReport, Tag, TagUpsert,
};
use serde::{Deserialize, Serialize};
use std::sync::Arc;
use tauri::{Manager, State};

#[derive(Debug, Clone, Serialize, Deserialize)]
struct PersistedSession {
    session: note_core::models::Session,
    tls_ca_pem: Option<String>,
    trust_self_signed: bool,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct AppVersionInfo {
    version: String,
    git_hash: String,
    build_target: String,
}

struct AppState {
    core: NoteCoreFacade,
    adapter: Arc<WizServerAdapter>,
    session_file: std::path::PathBuf,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct LoginPayload {
    server_url: String,
    user_id: String,
    password: String,
    tls_ca_pem: Option<String>,
    tls_fingerprint: Option<String>,
    #[serde(default)]
    trust_self_signed: bool,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct SessionInfo {
    account_id: String,
    server_url: String,
    user_id: String,
    is_offline_demo: bool,
}

#[tauri::command]
fn get_app_version() -> AppVersionInfo {
    AppVersionInfo {
        version: env!("CARGO_PKG_VERSION").to_string(),
        git_hash: option_env!("APP_GIT_HASH").unwrap_or("unknown").to_string(),
        build_target: option_env!("APP_BUILD_TARGET").unwrap_or("unknown").to_string(),
    }
}

#[tauri::command]
fn get_saved_session(state: State<'_, AppState>) -> Option<SessionInfo> {
    state.core.current_session().map(|session| SessionInfo {
        account_id: session.account_id,
        server_url: session.server_url,
        user_id: session.user_id,
        is_offline_demo: false,
    })
}

#[tauri::command]
fn logout(state: State<'_, AppState>) -> Result<(), String> {
    state.core.logout();
    let _ = std::fs::remove_file(&state.session_file);
    Ok(())
}

#[tauri::command]
async fn login(state: State<'_, AppState>, req: LoginPayload) -> Result<SessionInfo, String> {
    let tls_ca_pem = req.tls_ca_pem.clone();
    let trust_self_signed = req.trust_self_signed;
    let session = state
        .core
        .login(LoginRequest {
            server_url: req.server_url,
            user_id: req.user_id,
            password: req.password,
            tls_ca_pem: req.tls_ca_pem,
            tls_allow_fingerprint: req.tls_fingerprint,
            trust_self_signed,
        })
        .await
        .map_err(|e| e.to_string())?;
    // Persist session token & TLS preference (never password) so restarts stay signed in.
    // TODO: migrate token storage to OS credential manager (`keyring`) once added to Cargo.lock.
    let persisted = PersistedSession {
        session: session.clone(),
        tls_ca_pem,
        trust_self_signed,
    };
    match serde_json::to_string_pretty(&persisted) {
        Ok(json) => {
            let tmp_file = state.session_file.with_extension("json.tmp");
            if let Err(err) = std::fs::write(&tmp_file, json) {
                eprintln!("failed to write temp session file: {err}");
            } else {
                #[cfg(unix)]
                {
                    use std::os::unix::fs::PermissionsExt;
                    let perms = std::fs::Permissions::from_mode(0o600);
                    if let Err(err) = std::fs::set_permissions(&tmp_file, perms) {
                        eprintln!("failed to restrict session.json permissions: {err}");
                    }
                }
                if let Err(err) = std::fs::rename(&tmp_file, &state.session_file) {
                    eprintln!("failed to atomically replace session.json: {err}");
                    let _ = std::fs::remove_file(&tmp_file);
                }
            }
        }
        Err(err) => eprintln!("failed to serialize session.json: {err}"),
    }
    Ok(SessionInfo {
        account_id: session.account_id,
        server_url: session.server_url,
        user_id: session.user_id,
        is_offline_demo: false,
    })
}

#[tauri::command]
fn get_capabilities(state: State<'_, AppState>) -> ServerCapabilities {
    state.core.capabilities()
}

#[tauri::command]
fn list_kbs(state: State<'_, AppState>) -> Result<Vec<RemoteKb>, String> {
    state.core.list_kbs().map_err(|e| e.to_string())
}

#[tauri::command]
fn list_folders(state: State<'_, AppState>, kb_id: String) -> Result<Vec<Folder>, String> {
    state.core.list_folders(&kb_id).map_err(|e| e.to_string())
}

#[tauri::command]
fn list_tags(state: State<'_, AppState>, kb_id: String) -> Result<Vec<Tag>, String> {
    state.core.list_tags(&kb_id).map_err(|e| e.to_string())
}

#[tauri::command]
fn list_notes(
    state: State<'_, AppState>,
    kb_id: String,
    include_deleted: Option<bool>,
) -> Result<Vec<NoteRecord>, String> {
    state
        .core
        .list_notes(&kb_id, include_deleted.unwrap_or(true))
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn fetch_note(
    state: State<'_, AppState>,
    kb_id: String,
    note_id: String,
) -> Result<NoteRecord, String> {
    state
        .core
        .fetch_note_if_needed(&kb_id, &note_id)
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn mark_note_opened(
    state: State<'_, AppState>,
    kb_id: String,
    note_id: String,
) -> Result<(), String> {
    state
        .core
        .mark_note_opened(&kb_id, &note_id)
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn save_note(state: State<'_, AppState>, input: SaveNoteInput) -> Result<NoteRecord, String> {
    state.core.save_note(input).map_err(|e| e.to_string())
}

#[tauri::command]
fn create_folder(
    state: State<'_, AppState>,
    kb_id: String,
    path: String,
) -> Result<Folder, String> {
    state
        .core
        .create_folder(&kb_id, &path)
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn delete_note(state: State<'_, AppState>, kb_id: String, note_id: String) -> Result<(), String> {
    state
        .core
        .delete_note(&kb_id, &note_id)
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn restore_note(state: State<'_, AppState>, kb_id: String, note_id: String) -> Result<(), String> {
    state
        .core
        .restore_note(&kb_id, &note_id)
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn purge_note(state: State<'_, AppState>, kb_id: String, note_id: String) -> Result<(), String> {
    state
        .core
        .purge_note(&kb_id, &note_id)
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn convert_legacy_copy(
    state: State<'_, AppState>,
    source_kb_id: String,
    note_id: String,
    target_kb_id: String,
) -> Result<NoteRecord, String> {
    state
        .core
        .convert_legacy_note_to_md_copy(&source_kb_id, &note_id, &target_kb_id)
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn list_pending_ops(
    state: State<'_, AppState>,
    kb_id: Option<String>,
) -> Result<Vec<PendingOpRecord>, String> {
    state
        .core
        .list_pending_ops(kb_id.as_deref())
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn flush_pending_ops(state: State<'_, AppState>) -> Result<FlushReport, String> {
    state
        .core
        .flush_pending_ops()
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn retry_pending_op(state: State<'_, AppState>, op_id: String) -> Result<(), String> {
    state
        .core
        .retry_pending_op(&op_id)
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn discard_pending_op(state: State<'_, AppState>, op_id: String) -> Result<(), String> {
    state
        .core
        .discard_pending_op(&op_id)
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn rename_folder(
    state: State<'_, AppState>,
    kb_id: String,
    old_path: String,
    new_path: String,
) -> Result<(), String> {
    state
        .core
        .rename_folder(&kb_id, &old_path, &new_path)
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn delete_folder(state: State<'_, AppState>, kb_id: String, path: String) -> Result<(), String> {
    state
        .core
        .delete_folder(&kb_id, &path)
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn upsert_tag(
    state: State<'_, AppState>,
    kb_id: String,
    tag: TagUpsert,
) -> Result<Tag, String> {
    state
        .core
        .upsert_tag(&kb_id, tag)
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn delete_tag(
    state: State<'_, AppState>,
    kb_id: String,
    tag_id: String,
) -> Result<(), String> {
    state
        .core
        .delete_tag(&kb_id, &tag_id)
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn list_revisions(
    state: State<'_, AppState>,
    kb_id: String,
    note_id: String,
) -> Result<Vec<RevisionMeta>, String> {
    state
        .core
        .list_revisions(&kb_id, &note_id)
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn fetch_revision(
    state: State<'_, AppState>,
    kb_id: String,
    note_id: String,
    rev_id: String,
) -> Result<RemoteNoteBody, String> {
    state
        .core
        .fetch_revision(&kb_id, &note_id, &rev_id)
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn upload_resource(
    state: State<'_, AppState>,
    kb_id: String,
    note_id: String,
    name: String,
    mime_type: String,
    bytes: Vec<u8>,
) -> Result<RemoteResource, String> {
    state
        .core
        .upload_resource(&kb_id, &note_id, name, mime_type, bytes)
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn download_resource(
    state: State<'_, AppState>,
    kb_id: String,
    note_id: String,
    name: String,
) -> Result<Vec<u8>, String> {
    state
        .core
        .download_resource(&kb_id, &note_id, &name)
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn search_notes(
    state: State<'_, AppState>,
    kb_id: Option<String>,
    query: String,
    limit: Option<usize>,
) -> Result<Vec<SearchHit>, String> {
    state
        .core
        .search_notes(kb_id.as_deref(), &query, limit.unwrap_or(50))
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn check_note_writable(
    state: State<'_, AppState>,
    kb_id: String,
    format: NoteFormat,
    note_id: String,
) -> Result<(), String> {
    state
        .core
        .ensure_note_writable(&kb_id, format, &note_id)
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn sync_kb(state: State<'_, AppState>, kb_id: String) -> Result<SyncReport, String> {
    state.core.sync_kb(&kb_id).await.map_err(|e| e.to_string())
}

#[tauri::command]
fn resource_cache_stats(state: State<'_, AppState>) -> Result<ResourceCacheStats, String> {
    state.core.resource_cache_stats().map_err(|e| e.to_string())
}

#[tauri::command]
fn clear_resource_cache(state: State<'_, AppState>) -> Result<(), String> {
    state.core.clear_resource_cache().map_err(|e| e.to_string())
}

#[tauri::command]
async fn create_share_link(
    state: State<'_, AppState>,
    kb_id: String,
    note_id: String,
    password: Option<String>,
    expire_days: Option<u32>,
) -> Result<ShareLinkInfo, String> {
    state
        .core
        .create_share_link(&kb_id, &note_id, password.as_deref(), expire_days)
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn revoke_share_link(
    state: State<'_, AppState>,
    kb_id: String,
    note_id: String,
    share_id: Option<String>,
) -> Result<(), String> {
    state
        .core
        .revoke_share_link(&kb_id, &note_id, share_id.as_deref())
        .await
        .map_err(|e| e.to_string())
}

fn main() {
    tauri::Builder::default()
        .setup(|app| {
            let data_dir = match app.path().app_data_dir() {
                Ok(dir) => {
                    let _ = std::fs::create_dir_all(&dir);
                    dir
                }
                Err(_) => std::path::PathBuf::from("."),
            };
            let db_path = data_dir.join("wiznote-next.db");
            let session_file = data_dir.join("session.json");
            let store = LocalStore::open(db_path).expect("failed to open sqlite db");
            let adapter =
                Arc::new(WizServerAdapter::new(None).expect("failed to init WizServerAdapter"));
            let core = NoteCoreFacade::new(store, adapter.clone());
            if let Ok(raw) = std::fs::read_to_string(&session_file) {
                match serde_json::from_str::<PersistedSession>(&raw) {
                    Ok(persisted) => {
                        if let Err(err) = adapter.configure_tls(
                            persisted.tls_ca_pem.as_deref(),
                            persisted.trust_self_signed,
                        ) {
                            eprintln!("failed to restore TLS config: {err}");
                        }
                        core.restore_session(persisted.session);
                    }
                    Err(err) => {
                        eprintln!("corrupt session.json ignored and removed: {err}");
                        let _ = std::fs::remove_file(&session_file);
                    }
                }
            }
            app.manage(AppState {
                core,
                adapter,
                session_file,
            });
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            get_app_version,
            get_saved_session,
            logout,
            login,
            get_capabilities,
            list_kbs,
            list_folders,
            list_tags,
            list_notes,
            fetch_note,
            mark_note_opened,
            save_note,
            create_folder,
            delete_note,
            restore_note,
            purge_note,
            convert_legacy_copy,
            list_pending_ops,
            flush_pending_ops,
            retry_pending_op,
            discard_pending_op,
            rename_folder,
            delete_folder,
            upsert_tag,
            delete_tag,
            list_revisions,
            fetch_revision,
            upload_resource,
            download_resource,
            search_notes,
            check_note_writable,
            sync_kb,
            resource_cache_stats,
            clear_resource_cache,
            create_share_link,
            revoke_share_link
        ])
        .run(tauri::generate_context!())
        .expect("error while running tauri application");
}
