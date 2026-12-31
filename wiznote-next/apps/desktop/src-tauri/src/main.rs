#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use note_core::adapters::wizserver::WizServerAdapter;
use note_core::db::LocalStore;
use note_core::facade::NoteCoreFacade;
use note_core::models::{
    FlushReport, Folder, LoginRequest, NoteFormat, NoteRecord, PendingOpRecord, RemoteKb,
    SaveNoteInput, SearchHit, ServerCapabilities, SyncReport, Tag,
};
use serde::{Deserialize, Serialize};
use std::sync::Arc;
use tauri::{Manager, State};

struct AppState {
    core: NoteCoreFacade,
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
async fn login(state: State<'_, AppState>, req: LoginPayload) -> Result<SessionInfo, String> {
    let session = state
        .core
        .login(LoginRequest {
            server_url: req.server_url,
            user_id: req.user_id,
            password: req.password,
            tls_ca_pem: req.tls_ca_pem,
            tls_allow_fingerprint: req.tls_fingerprint,
            trust_self_signed: req.trust_self_signed,
        })
        .await
        .map_err(|e| e.to_string())?;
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

fn main() {
    tauri::Builder::default()
        .setup(|app| {
            let db_path = match app.path().app_data_dir() {
                Ok(dir) => {
                    let _ = std::fs::create_dir_all(&dir);
                    dir.join("wiznote-next.db")
                }
                Err(_) => std::path::PathBuf::from("wiznote-next.db"),
            };
            let store = LocalStore::open(db_path).expect("failed to open sqlite db");
            let adapter =
                Arc::new(WizServerAdapter::new(None).expect("failed to init WizServerAdapter"));
            app.manage(AppState {
                core: NoteCoreFacade::new(store, adapter),
            });
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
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
            convert_legacy_copy,
            list_pending_ops,
            flush_pending_ops,
            search_notes,
            check_note_writable,
            sync_kb
        ])
        .run(tauri::generate_context!())
        .expect("error while running tauri application");
}
