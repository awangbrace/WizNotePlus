use rusqlite::{params, Connection};
use std::collections::BTreeMap;
use std::path::Path;

use crate::error::CoreResult;
use crate::models::{NoteFormat, NoteSummary, RemoteKb, SearchHit};

pub const SCHEMA_SQL: &str = include_str!("../sql/schema.sql");

pub struct LocalStore {
    conn: Connection,
}

impl LocalStore {
    pub fn open(path: impl AsRef<Path>) -> CoreResult<Self> {
        let conn = Connection::open(path)?;
        conn.execute_batch(SCHEMA_SQL)?;
        Ok(Self { conn })
    }

    pub fn open_in_memory() -> CoreResult<Self> {
        let conn = Connection::open_in_memory()?;
        conn.execute_batch(SCHEMA_SQL)?;
        Ok(Self { conn })
    }

    pub fn upsert_kb(&self, account_id: &str, kb: &RemoteKb) -> CoreResult<()> {
        let kind = match kb.kind {
            crate::models::KbKind::Personal => "personal",
            crate::models::KbKind::Group => "group",
        };
        self.conn.execute(
            "INSERT INTO knowledge_bases (kb_id, account_id, kind, name, server_url, role_level, is_read_only)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
             ON CONFLICT(kb_id) DO UPDATE SET
               name = excluded.name,
               server_url = excluded.server_url,
               role_level = excluded.role_level,
               is_read_only = excluded.is_read_only",
            params![
                kb.kb_id,
                account_id,
                kind,
                kb.name,
                kb.server_url,
                kb.role_level,
                if kb.is_read_only { 1 } else { 0 }
            ],
        )?;
        Ok(())
    }

    pub fn load_cursors(&self, kb_id: &str) -> CoreResult<BTreeMap<String, String>> {
        let mut stmt = self
            .conn
            .prepare("SELECT stream_name, cursor_value FROM sync_cursors WHERE kb_id = ?1")?;
        let rows = stmt.query_map(params![kb_id], |r| {
            Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?))
        })?;
        let mut out = BTreeMap::new();
        for row in rows {
            let (k, v) = row?;
            out.insert(k, v);
        }
        Ok(out)
    }

    pub fn save_cursor(
        &self,
        kb_id: &str,
        stream_name: &str,
        cursor_value: &str,
        now_ms: i64,
    ) -> CoreResult<()> {
        self.conn.execute(
            "INSERT INTO sync_cursors (kb_id, stream_name, cursor_value, updated_at)
             VALUES (?1, ?2, ?3, ?4)
             ON CONFLICT(kb_id, stream_name) DO UPDATE SET
               cursor_value = excluded.cursor_value,
               updated_at = excluded.updated_at",
            params![kb_id, stream_name, cursor_value, now_ms],
        )?;
        Ok(())
    }

    pub fn is_kb_read_only(&self, kb_id: &str) -> CoreResult<bool> {
        let flag: i64 = self.conn.query_row(
            "SELECT is_read_only FROM knowledge_bases WHERE kb_id = ?1",
            params![kb_id],
            |r| r.get(0),
        )?;
        Ok(flag != 0)
    }

    pub fn upsert_note_summary(&self, note: &NoteSummary, content_hash: &str) -> CoreResult<()> {
        let fmt = match note.format {
            NoteFormat::Md => "md",
            NoteFormat::HtmlLegacy => "html_legacy",
        };
        self.conn.execute(
            "INSERT INTO notes (
                kb_id, note_id, account_id, folder_path, title, format,
                remote_version, local_rev, content_hash, dirty, conflict_of,
                is_pinned, is_deleted, created_at, updated_at
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?14)
             ON CONFLICT(kb_id, note_id) DO UPDATE SET
               folder_path = excluded.folder_path,
               title = excluded.title,
               format = excluded.format,
               remote_version = excluded.remote_version,
               content_hash = excluded.content_hash,
               is_pinned = excluded.is_pinned,
               is_deleted = excluded.is_deleted,
               updated_at = excluded.updated_at
             WHERE notes.dirty = 0",
            params![
                note.kb_id,
                note.note_id,
                note.account_id,
                note.folder_path,
                note.title,
                fmt,
                note.remote_version as i64,
                note.local_rev as i64,
                content_hash,
                if note.dirty { 1 } else { 0 },
                note.conflict_of,
                if note.is_pinned { 1 } else { 0 },
                if note.is_deleted { 1 } else { 0 },
                note.updated_at
            ],
        )?;
        Ok(())
    }

    pub fn index_note_fts(
        &self,
        kb_id: &str,
        note_id: &str,
        title: &str,
        body_text: &str,
        folder_path: &str,
        tag_names: &str,
    ) -> CoreResult<()> {
        self.conn.execute(
            "DELETE FROM notes_fts WHERE kb_id = ?1 AND note_id = ?2",
            params![kb_id, note_id],
        )?;
        self.conn.execute(
            "INSERT INTO notes_fts (kb_id, note_id, title, body_text, folder_path, tag_names)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
            params![kb_id, note_id, title, body_text, folder_path, tag_names],
        )?;
        Ok(())
    }

    /// CJK-safe search powered by SQLite FTS5 trigram tokenizer.
    pub fn search_notes(&self, kb_id: Option<&str>, query: &str, limit: usize) -> CoreResult<Vec<SearchHit>> {
        let trimmed = query.trim();
        if trimmed.is_empty() {
            return Ok(Vec::new());
        }
        // Fallback to LIKE for 1-2 char queries where trigram index cannot match directly.
        if trimmed.chars().count() < 3 {
            let pattern = format!("%{}%", trimmed);
            let sql = if kb_id.is_some() {
                "SELECT kb_id, note_id, title, folder_path, substr(body_text, 1, 140)
                 FROM notes_fts WHERE kb_id = ?1 AND (title LIKE ?2 OR body_text LIKE ?2) LIMIT ?3"
            } else {
                "SELECT kb_id, note_id, title, folder_path, substr(body_text, 1, 140)
                 FROM notes_fts WHERE title LIKE ?1 OR body_text LIKE ?1 LIMIT ?2"
            };
            let mut stmt = self.conn.prepare(sql)?;
            let map_row = |r: &rusqlite::Row<'_>| {
                Ok(SearchHit {
                    kb_id: r.get(0)?,
                    note_id: r.get(1)?,
                    title: r.get(2)?,
                    folder_path: r.get(3)?,
                    snippet: r.get(4)?,
                })
            };
            let rows: Vec<SearchHit> = if let Some(kb) = kb_id {
                stmt.query_map(params![kb, pattern, limit as i64], map_row)?
                    .collect::<rusqlite::Result<_>>()?
            } else {
                stmt.query_map(params![pattern, limit as i64], map_row)?
                    .collect::<rusqlite::Result<_>>()?
            };
            return Ok(rows);
        }

        let sql = if kb_id.is_some() {
            "SELECT kb_id, note_id, title, folder_path, snippet(notes_fts, 3, '[', ']', '…', 20)
             FROM notes_fts WHERE kb_id = ?1 AND notes_fts MATCH ?2 LIMIT ?3"
        } else {
            "SELECT kb_id, note_id, title, folder_path, snippet(notes_fts, 3, '[', ']', '…', 20)
             FROM notes_fts WHERE notes_fts MATCH ?1 LIMIT ?2"
        };
        let mut stmt = self.conn.prepare(sql)?;
        let map_row = |r: &rusqlite::Row<'_>| {
            Ok(SearchHit {
                kb_id: r.get(0)?,
                note_id: r.get(1)?,
                title: r.get(2)?,
                folder_path: r.get(3)?,
                snippet: r.get(4)?,
            })
        };
        let rows: Vec<SearchHit> = if let Some(kb) = kb_id {
            stmt.query_map(params![kb, trimmed, limit as i64], map_row)?
                .collect::<rusqlite::Result<_>>()?
        } else {
            stmt.query_map(params![trimmed, limit as i64], map_row)?
                .collect::<rusqlite::Result<_>>()?
        };
        Ok(rows)
    }
}
