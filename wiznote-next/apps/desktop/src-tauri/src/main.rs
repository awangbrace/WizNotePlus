#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use note_core::adapters::wizserver::WizServerAdapter;
use note_core::db::LocalStore;
use note_core::facade::NoteCoreFacade;
use note_core::models::{NoteFormat, SearchHit, ServerCapabilities, SyncReport};
use std::sync::Arc;
use tauri::State;

struct AppState {
    core: NoteCoreFacade,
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
            get_capabilities,
            search_notes,
            check_note_writable,
            sync_kb
        ])
        .run(tauri::generate_context!())
        .expect("error while running tauri application");
}
