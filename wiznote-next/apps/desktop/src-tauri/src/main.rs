#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use note_core::adapters::wizserver::WizServerAdapter;
use note_core::db::LocalStore;
use note_core::facade::NoteCoreFacade;
use note_core::models::{LoginRequest, NoteFormat, SearchHit, ServerCapabilities, SyncReport};
use serde::{Deserialize, Serialize};
use std::sync::Arc;
use tauri::State;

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
    let store = LocalStore::open("wiznote-next.db").expect("failed to open sqlite db");
    let adapter = Arc::new(WizServerAdapter::new(None).expect("failed to init WizServerAdapter"));
    let state = AppState {
        core: NoteCoreFacade::new(store, adapter),
    };

    tauri::Builder::default()
        .manage(state)
        .invoke_handler(tauri::generate_handler![
            login,
            get_capabilities,
            search_notes,
            check_note_writable,
            sync_kb
        ])
        .run(tauri::generate_context!())
        .expect("error while running tauri application");
}
