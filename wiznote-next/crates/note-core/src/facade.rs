use std::sync::{Arc, Mutex};

use crate::db::LocalStore;
use crate::error::{CoreError, CoreResult};
use crate::models::{NoteFormat, SearchHit, ServerCapabilities, SyncReport};
use crate::sync::SyncAdapter;

/// Coarse-grained API boundary exposed to both Tauri 2 IPC (desktop) and
/// future UniFFI Kotlin bindings (Android). Keeps FFI calls simple and avoids
/// exposing raw async trait objects directly across language boundaries.
pub struct NoteCoreFacade {
    store: Mutex<LocalStore>,
    adapter: Arc<dyn SyncAdapter>,
}

impl NoteCoreFacade {
    pub fn new(store: LocalStore, adapter: Arc<dyn SyncAdapter>) -> Self {
        Self {
            store: Mutex::new(store),
            adapter,
        }
    }

    pub fn capabilities(&self) -> ServerCapabilities {
        self.adapter.capabilities()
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

    pub async fn sync_kb(&self, kb_id: &str) -> CoreResult<SyncReport> {
        let _cursors = {
            let store = self.store.lock().expect("store lock poisoned");
            store.load_cursors(kb_id)?
        };
        Ok(SyncReport {
            kb_id: kb_id.to_string(),
            folders_updated: 0,
            tags_updated: 0,
            notes_updated: 0,
            deleted_applied: 0,
            ops_flushed: 0,
        })
    }
}
