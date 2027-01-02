use rusqlite::{params, Connection, OptionalExtension};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use std::path::{Path, PathBuf};

use crate::error::{CoreError, CoreResult};
use crate::models::{
    Folder, KbKind, NoteFormat, NoteRecord, NoteSummary, PendingOpRecord, RemoteKb,
    ResourceCacheStats, SearchHit, Tag,
};

pub const SCHEMA_SQL: &str = include_str!("../sql/schema.sql");

pub fn sha256_hex_bytes(input: &[u8]) -> String {
    let mut hasher = Sha256::new();
    hasher.update(input);
    let digest = hasher.finalize();
    let mut out = String::with_capacity(digest.len() * 2);
    for b in digest {
        out.push_str(&format!("{b:02x}"));
    }
    out
}

pub fn sha256_hex(input: &str) -> String {
    sha256_hex_bytes(input.as_bytes())
}

pub fn escape_fts5_query(query: &str) -> String {
    query
        .split_whitespace()
        .filter(|t| !t.is_empty())
        .map(|term| format!("\"{}\"", term.replace('"', "\"\"")))
        .collect::<Vec<_>>()
        .join(" ")
}

fn format_to_str(fmt: NoteFormat) -> &'static str {
    match fmt {
        NoteFormat::Md => "md",
        NoteFormat::HtmlLegacy => "html_legacy",
    }
}

fn str_to_format(s: &str) -> NoteFormat {
    match s {
        "html_legacy" => NoteFormat::HtmlLegacy,
        _ => NoteFormat::Md,
    }
}

pub struct LocalStore {
    conn: Connection,
    cache_dir: Option<PathBuf>,
}

impl LocalStore {
    fn ensure_migrations(conn: &Connection) -> CoreResult<()> {
        let mut stmt = conn.prepare("PRAGMA table_info(notes)")?;
        let cols: Vec<String> = stmt
            .query_map([], |r| r.get::<_, String>(1))?
            .collect::<rusqlite::Result<_>>()?;
        if !cols.iter().any(|c| c == "body_version") {
            conn.execute(
                "ALTER TABLE notes ADD COLUMN body_version INTEGER NOT NULL DEFAULT 0",
                [],
            )?;
        }
        Ok(())
    }

    pub fn open(path: impl AsRef<Path>) -> CoreResult<Self> {
        let db_path = path.as_ref();
        let conn = Connection::open(db_path)?;
        conn.execute_batch(SCHEMA_SQL)?;
        Self::ensure_migrations(&conn)?;
        let cache_dir = db_path
            .parent()
            .map(|p| p.join("resource_cache"))
            .or_else(|| Some(PathBuf::from("resource_cache")));
        Ok(Self { conn, cache_dir })
    }

    pub fn open_in_memory() -> CoreResult<Self> {
        let conn = Connection::open_in_memory()?;
        conn.execute_batch(SCHEMA_SQL)?;
        Self::ensure_migrations(&conn)?;
        Ok(Self {
            conn,
            cache_dir: None,
        })
    }

    pub fn open_in_memory_with_cache_dir(dir: impl AsRef<Path>) -> CoreResult<Self> {
        let conn = Connection::open_in_memory()?;
        conn.execute_batch(SCHEMA_SQL)?;
        Self::ensure_migrations(&conn)?;
        Ok(Self {
            conn,
            cache_dir: Some(dir.as_ref().to_path_buf()),
        })
    }

    fn resource_blob_path(&self, sha256: &str) -> Option<PathBuf> {
        let dir = self.cache_dir.as_ref()?;
        if sha256.len() < 4 || !sha256.bytes().all(|b| b.is_ascii_hexdigit()) {
            return None;
        }
        Some(dir.join(&sha256[..2]).join(format!("{sha256}.bin")))
    }

    pub fn read_cached_resource(
        &self,
        kb_id: &str,
        note_id: &str,
        name: &str,
    ) -> CoreResult<Option<Vec<u8>>> {
        let row: Option<(Option<String>, String)> = self
            .conn
            .query_row(
                "SELECT local_path, sha256 FROM resources WHERE kb_id = ?1 AND note_id = ?2 AND name = ?3",
                params![kb_id, note_id, name],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        let Some((local_path, sha256)) = row else {
            return Ok(None);
        };
        if let Some(lp) = local_path {
            if let Ok(bytes) = std::fs::read(&lp) {
                return Ok(Some(bytes));
            }
        }
        if let Some(blob) = self.resource_blob_path(&sha256) {
            if let Ok(bytes) = std::fs::read(&blob) {
                return Ok(Some(bytes));
            }
        }
        Ok(None)
    }

    pub fn put_cached_resource(
        &self,
        kb_id: &str,
        note_id: &str,
        name: &str,
        mime_type: &str,
        bytes: &[u8],
    ) -> CoreResult<Option<String>> {
        let sha256 = sha256_hex_bytes(bytes);
        let Some(blob) = self.resource_blob_path(&sha256) else {
            return Ok(None);
        };
        if let Some(parent) = blob.parent() {
            std::fs::create_dir_all(parent)?;
        }
        if !blob.exists() {
            let tmp = blob.with_extension("tmp");
            std::fs::write(&tmp, bytes)?;
            std::fs::rename(&tmp, &blob)?;
        }
        let path_str = blob.to_string_lossy().to_string();
        let _ = self.conn.execute(
            "INSERT INTO resources (kb_id, note_id, name, local_path, mime_type, sha256, size, sync_state)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, 'synced')
             ON CONFLICT(kb_id, note_id, name) DO UPDATE SET
               local_path = excluded.local_path,
               mime_type = excluded.mime_type,
               sha256 = excluded.sha256,
               size = excluded.size,
               sync_state = 'synced'",
            params![
                kb_id,
                note_id,
                name,
                path_str,
                mime_type,
                sha256,
                bytes.len() as i64
            ],
        );
        Ok(Some(path_str))
    }

    pub fn resource_cache_stats(&self) -> CoreResult<ResourceCacheStats> {
        let Some(dir) = self.cache_dir.as_ref() else {
            return Ok(ResourceCacheStats::default());
        };
        if !dir.exists() {
            return Ok(ResourceCacheStats::default());
        }
        let mut stats = ResourceCacheStats::default();
        if let Ok(shards) = std::fs::read_dir(dir) {
            for shard in shards.flatten() {
                let p = shard.path();
                if p.is_dir() {
                    if let Ok(files) = std::fs::read_dir(&p) {
                        for entry in files.flatten() {
                            if entry.path().extension().and_then(|e| e.to_str()) == Some("bin") {
                                if let Ok(meta) = entry.metadata() {
                                    if meta.is_file() {
                                        stats.file_count += 1;
                                        stats.total_bytes += meta.len();
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        Ok(stats)
    }

    pub fn clear_resource_cache(&self) -> CoreResult<()> {
        if let Some(dir) = self.cache_dir.as_ref() {
            if dir.exists() {
                let _ = std::fs::remove_dir_all(dir);
            }
        }
        self.conn.execute(
            "UPDATE resources SET local_path = NULL, sync_state = 'remote_only'",
            [],
        )?;
        Ok(())
    }

    pub fn upsert_kb(&self, account_id: &str, kb: &RemoteKb) -> CoreResult<()> {
        let kind = match kb.kind {
            KbKind::Personal => "personal",
            KbKind::Group => "group",
        };
        self.conn.execute(
            "INSERT INTO knowledge_bases (kb_id, account_id, kind, name, server_url, role_level, is_read_only)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
             ON CONFLICT(kb_id) DO UPDATE SET
               account_id = excluded.account_id,
               kind = excluded.kind,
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

    pub fn get_kb(&self, kb_id: &str) -> CoreResult<Option<RemoteKb>> {
        let row = self
            .conn
            .query_row(
                "SELECT kb_id, kind, name, server_url, role_level, is_read_only
                 FROM knowledge_bases WHERE kb_id = ?1",
                params![kb_id],
                |r| {
                    let kind_str: String = r.get(1)?;
                    Ok(RemoteKb {
                        kb_id: r.get(0)?,
                        kind: if kind_str == "group" {
                            KbKind::Group
                        } else {
                            KbKind::Personal
                        },
                        name: r.get(2)?,
                        server_url: r.get(3)?,
                        role_level: r.get(4)?,
                        is_read_only: r.get::<_, i64>(5)? != 0,
                    })
                },
            )
            .optional()?;
        Ok(row)
    }

    pub fn list_kbs(&self, account_id: Option<&str>) -> CoreResult<Vec<RemoteKb>> {
        let map_row = |r: &rusqlite::Row<'_>| {
            let kind_str: String = r.get(1)?;
            Ok(RemoteKb {
                kb_id: r.get(0)?,
                kind: if kind_str == "group" {
                    KbKind::Group
                } else {
                    KbKind::Personal
                },
                name: r.get(2)?,
                server_url: r.get(3)?,
                role_level: r.get(4)?,
                is_read_only: r.get::<_, i64>(5)? != 0,
            })
        };
        if let Some(acc) = account_id {
            let mut stmt = self.conn.prepare(
                "SELECT kb_id, kind, name, server_url, role_level, is_read_only
                 FROM knowledge_bases WHERE account_id = ?1
                 ORDER BY CASE kind WHEN 'personal' THEN 0 ELSE 1 END, name ASC",
            )?;
            let rows = stmt
                .query_map(params![acc], map_row)?
                .collect::<rusqlite::Result<_>>()?;
            Ok(rows)
        } else {
            let mut stmt = self.conn.prepare(
                "SELECT kb_id, kind, name, server_url, role_level, is_read_only
                 FROM knowledge_bases
                 ORDER BY CASE kind WHEN 'personal' THEN 0 ELSE 1 END, name ASC",
            )?;
            let rows = stmt
                .query_map([], map_row)?
                .collect::<rusqlite::Result<_>>()?;
            Ok(rows)
        }
    }

    pub fn set_kb_synced_at(&self, kb_id: &str, now_ms: i64) -> CoreResult<()> {
        self.conn.execute(
            "UPDATE knowledge_bases SET last_synced_at = ?2 WHERE kb_id = ?1",
            params![kb_id, now_ms],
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
        let flag: Option<i64> = self
            .conn
            .query_row(
                "SELECT is_read_only FROM knowledge_bases WHERE kb_id = ?1",
                params![kb_id],
                |r| r.get(0),
            )
            .optional()?;
        Ok(flag.unwrap_or(0) != 0)
    }

    pub fn upsert_folder(&self, folder: &Folder) -> CoreResult<()> {
        self.conn.execute(
            "INSERT INTO folders (kb_id, path, account_id, name, parent_path, updated_at, is_deleted)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
             ON CONFLICT(kb_id, path) DO UPDATE SET
               name = excluded.name,
               parent_path = excluded.parent_path,
               updated_at = excluded.updated_at,
               is_deleted = excluded.is_deleted",
            params![
                folder.kb_id,
                folder.path,
                folder.account_id,
                folder.name,
                folder.parent_path,
                folder.updated_at,
                if folder.is_deleted { 1 } else { 0 }
            ],
        )?;
        Ok(())
    }

    pub fn list_folders(&self, kb_id: &str) -> CoreResult<Vec<Folder>> {
        let mut stmt = self.conn.prepare(
            "SELECT kb_id, path, account_id, name, parent_path, updated_at, is_deleted
             FROM folders WHERE kb_id = ?1 AND is_deleted = 0 ORDER BY path ASC",
        )?;
        let rows = stmt
            .query_map(params![kb_id], |r| {
                Ok(Folder {
                    kb_id: r.get(0)?,
                    path: r.get(1)?,
                    account_id: r.get(2)?,
                    name: r.get(3)?,
                    parent_path: r.get(4)?,
                    updated_at: r.get(5)?,
                    is_deleted: r.get::<_, i64>(6)? != 0,
                })
            })?
            .collect::<rusqlite::Result<_>>()?;
        Ok(rows)
    }

    pub fn upsert_tag(&self, tag: &Tag) -> CoreResult<()> {
        self.conn.execute(
            "INSERT INTO tags (kb_id, tag_id, account_id, name, parent_tag_id, version, is_deleted)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
             ON CONFLICT(kb_id, tag_id) DO UPDATE SET
               name = excluded.name,
               parent_tag_id = excluded.parent_tag_id,
               version = excluded.version,
               is_deleted = excluded.is_deleted",
            params![
                tag.kb_id,
                tag.tag_id,
                tag.account_id,
                tag.name,
                tag.parent_tag_id,
                tag.version,
                if tag.is_deleted { 1 } else { 0 }
            ],
        )?;
        Ok(())
    }

    pub fn list_tags(&self, kb_id: &str) -> CoreResult<Vec<Tag>> {
        let mut stmt = self.conn.prepare(
            "SELECT kb_id, tag_id, account_id, name, parent_tag_id, version, is_deleted
             FROM tags WHERE kb_id = ?1 AND is_deleted = 0 ORDER BY name ASC",
        )?;
        let rows = stmt
            .query_map(params![kb_id], |r| {
                Ok(Tag {
                    kb_id: r.get(0)?,
                    tag_id: r.get(1)?,
                    account_id: r.get(2)?,
                    name: r.get(3)?,
                    parent_tag_id: r.get(4)?,
                    version: r.get(5)?,
                    is_deleted: r.get::<_, i64>(6)? != 0,
                })
            })?
            .collect::<rusqlite::Result<_>>()?;
        Ok(rows)
    }

    pub fn set_note_tags(&self, kb_id: &str, note_id: &str, tag_ids: &[String]) -> CoreResult<()> {
        self.conn.execute(
            "DELETE FROM note_tags WHERE kb_id = ?1 AND note_id = ?2",
            params![kb_id, note_id],
        )?;
        for tag_id in tag_ids {
            if tag_id.is_empty() {
                continue;
            }
            // Only insert if the tag row exists in this KB to satisfy FK constraint.
            let exists: Option<i64> = self
                .conn
                .query_row(
                    "SELECT 1 FROM tags WHERE kb_id = ?1 AND tag_id = ?2",
                    params![kb_id, tag_id],
                    |r| r.get(0),
                )
                .optional()?;
            if exists.is_some() {
                self.conn.execute(
                    "INSERT OR IGNORE INTO note_tags (kb_id, note_id, tag_id) VALUES (?1, ?2, ?3)",
                    params![kb_id, note_id, tag_id],
                )?;
            }
        }
        Ok(())
    }

    pub fn get_note_tags(&self, kb_id: &str, note_id: &str) -> CoreResult<Vec<String>> {
        let mut stmt = self
            .conn
            .prepare("SELECT tag_id FROM note_tags WHERE kb_id = ?1 AND note_id = ?2 ORDER BY tag_id")?;
        let rows = stmt
            .query_map(params![kb_id, note_id], |r| r.get::<_, String>(0))?
            .collect::<rusqlite::Result<_>>()?;
        Ok(rows)
    }

    pub fn upsert_note_summary(&self, note: &NoteSummary, content_hash: &str) -> CoreResult<()> {
        let fmt = format_to_str(note.format);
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
               content_hash = CASE
                 WHEN excluded.content_hash = '' THEN notes.content_hash
                 ELSE excluded.content_hash
               END,
               is_pinned = notes.is_pinned,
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
        self.set_note_tags(&note.kb_id, &note.note_id, &note.tag_ids)?;
        Ok(())
    }

    pub fn upsert_note_body(&self, kb_id: &str, note_id: &str, body: &str, updated_at: i64) -> CoreResult<()> {
        self.conn.execute(
            "INSERT INTO note_bodies (kb_id, note_id, body, updated_at)
             VALUES (?1, ?2, ?3, ?4)
             ON CONFLICT(kb_id, note_id) DO UPDATE SET
               body = excluded.body,
               updated_at = excluded.updated_at",
            params![kb_id, note_id, body, updated_at],
        )?;
        Ok(())
    }

    pub fn save_local_note(&self, note: &NoteRecord) -> CoreResult<()> {
        let fmt = format_to_str(note.format);
        let hash = sha256_hex(&note.body);
        self.conn.execute(
            "INSERT INTO notes (
                kb_id, note_id, account_id, folder_path, title, format,
                remote_version, body_version, local_rev, content_hash, dirty, conflict_of,
                is_pinned, is_deleted, created_at, updated_at, last_opened_at
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17)
             ON CONFLICT(kb_id, note_id) DO UPDATE SET
               folder_path = excluded.folder_path,
               title = excluded.title,
               format = excluded.format,
               remote_version = excluded.remote_version,
               body_version = excluded.body_version,
               local_rev = excluded.local_rev,
               content_hash = excluded.content_hash,
               dirty = excluded.dirty,
               conflict_of = excluded.conflict_of,
               is_pinned = excluded.is_pinned,
               is_deleted = excluded.is_deleted,
               updated_at = excluded.updated_at,
               last_opened_at = COALESCE(excluded.last_opened_at, notes.last_opened_at)",
            params![
                note.kb_id,
                note.note_id,
                note.account_id,
                note.folder_path,
                note.title,
                fmt,
                note.remote_version as i64,
                note.body_version as i64,
                note.local_rev as i64,
                hash,
                if note.dirty { 1 } else { 0 },
                note.conflict_of,
                if note.is_pinned { 1 } else { 0 },
                if note.is_deleted { 1 } else { 0 },
                note.created_at,
                note.updated_at,
                note.last_opened_at
            ],
        )?;
        self.upsert_note_body(&note.kb_id, &note.note_id, &note.body, note.updated_at)?;
        self.set_note_tags(&note.kb_id, &note.note_id, &note.tag_ids)?;
        self.index_note_fts(
            &note.kb_id,
            &note.note_id,
            &note.title,
            &note.body,
            &note.folder_path,
            &note.tag_ids.join(" "),
        )?;
        Ok(())
    }

    pub fn get_note_record(&self, kb_id: &str, note_id: &str) -> CoreResult<Option<NoteRecord>> {
        let mut record = self
            .conn
            .query_row(
                "SELECT n.kb_id, n.note_id, n.account_id, n.folder_path, n.title, n.format,
                        COALESCE(b.body, ''), n.remote_version, n.body_version, n.local_rev, n.dirty,
                        n.conflict_of, n.is_pinned, n.is_deleted, n.created_at, n.updated_at,
                        n.last_opened_at
                 FROM notes n
                 LEFT JOIN note_bodies b ON b.kb_id = n.kb_id AND b.note_id = n.note_id
                 WHERE n.kb_id = ?1 AND n.note_id = ?2",
                params![kb_id, note_id],
                |r| {
                    Ok(NoteRecord {
                        kb_id: r.get(0)?,
                        note_id: r.get(1)?,
                        account_id: r.get(2)?,
                        folder_path: r.get(3)?,
                        title: r.get(4)?,
                        format: str_to_format(&r.get::<_, String>(5)?),
                        body: r.get(6)?,
                        remote_version: r.get::<_, i64>(7)?.max(0) as u64,
                        body_version: r.get::<_, i64>(8)?.max(0) as u64,
                        local_rev: r.get::<_, i64>(9)?.max(1) as u64,
                        dirty: r.get::<_, i64>(10)? != 0,
                        conflict_of: r.get(11)?,
                        is_pinned: r.get::<_, i64>(12)? != 0,
                        is_deleted: r.get::<_, i64>(13)? != 0,
                        created_at: r.get(14)?,
                        updated_at: r.get(15)?,
                        last_opened_at: r.get(16)?,
                        tag_ids: Vec::new(),
                    })
                },
            )
            .optional()?;
        if let Some(ref mut rec) = record {
            rec.tag_ids = self.get_note_tags(&rec.kb_id, &rec.note_id)?;
        }
        Ok(record)
    }

    pub fn list_note_records(&self, kb_id: &str, include_deleted: bool) -> CoreResult<Vec<NoteRecord>> {
        let sql = if include_deleted {
            "SELECT n.kb_id, n.note_id, n.account_id, n.folder_path, n.title, n.format,
                    COALESCE(b.body, ''), n.remote_version, n.body_version, n.local_rev, n.dirty,
                    n.conflict_of, n.is_pinned, n.is_deleted, n.created_at, n.updated_at,
                    n.last_opened_at
             FROM notes n
             LEFT JOIN note_bodies b ON b.kb_id = n.kb_id AND b.note_id = n.note_id
             WHERE n.kb_id = ?1
             ORDER BY n.is_pinned DESC, n.updated_at DESC"
        } else {
            "SELECT n.kb_id, n.note_id, n.account_id, n.folder_path, n.title, n.format,
                    COALESCE(b.body, ''), n.remote_version, n.body_version, n.local_rev, n.dirty,
                    n.conflict_of, n.is_pinned, n.is_deleted, n.created_at, n.updated_at,
                    n.last_opened_at
             FROM notes n
             LEFT JOIN note_bodies b ON b.kb_id = n.kb_id AND b.note_id = n.note_id
             WHERE n.kb_id = ?1 AND n.is_deleted = 0
             ORDER BY n.is_pinned DESC, n.updated_at DESC"
        };
        let mut stmt = self.conn.prepare(sql)?;
        let mut items: Vec<NoteRecord> = stmt
            .query_map(params![kb_id], |r| {
                Ok(NoteRecord {
                    kb_id: r.get(0)?,
                    note_id: r.get(1)?,
                    account_id: r.get(2)?,
                    folder_path: r.get(3)?,
                    title: r.get(4)?,
                    format: str_to_format(&r.get::<_, String>(5)?),
                    body: r.get(6)?,
                    remote_version: r.get::<_, i64>(7)?.max(0) as u64,
                    body_version: r.get::<_, i64>(8)?.max(0) as u64,
                    local_rev: r.get::<_, i64>(9)?.max(1) as u64,
                    dirty: r.get::<_, i64>(10)? != 0,
                    conflict_of: r.get(11)?,
                    is_pinned: r.get::<_, i64>(12)? != 0,
                    is_deleted: r.get::<_, i64>(13)? != 0,
                    created_at: r.get(14)?,
                    updated_at: r.get(15)?,
                    last_opened_at: r.get(16)?,
                    tag_ids: Vec::new(),
                })
            })?
            .collect::<rusqlite::Result<_>>()?;
        for rec in &mut items {
            rec.tag_ids = self.get_note_tags(&rec.kb_id, &rec.note_id)?;
        }
        Ok(items)
    }

    pub fn mark_note_deleted(&self, kb_id: &str, note_id: &str, deleted: bool, now_ms: i64, dirty: bool) -> CoreResult<()> {
        self.conn.execute(
            "UPDATE notes SET is_deleted = ?3, dirty = ?4, updated_at = ?5 WHERE kb_id = ?1 AND note_id = ?2",
            params![kb_id, note_id, if deleted { 1 } else { 0 }, if dirty { 1 } else { 0 }, now_ms],
        )?;
        Ok(())
    }

    /// Permanently removes a trashed note from local SQLite tables and FTS index.
    pub fn purge_note_local(&self, kb_id: &str, note_id: &str) -> CoreResult<()> {
        let tx = self.conn.unchecked_transaction()?;
        tx.execute(
            "DELETE FROM note_tags WHERE kb_id = ?1 AND note_id = ?2",
            params![kb_id, note_id],
        )?;
        tx.execute(
            "DELETE FROM note_bodies WHERE kb_id = ?1 AND note_id = ?2",
            params![kb_id, note_id],
        )?;
        tx.execute(
            "DELETE FROM resources WHERE kb_id = ?1 AND note_id = ?2",
            params![kb_id, note_id],
        )?;
        tx.execute(
            "DELETE FROM notes_fts WHERE kb_id = ?1 AND note_id = ?2",
            params![kb_id, note_id],
        )?;
        tx.execute(
            "DELETE FROM notes WHERE kb_id = ?1 AND note_id = ?2",
            params![kb_id, note_id],
        )?;
        tx.commit()?;
        Ok(())
    }

    pub fn mark_note_opened(&self, kb_id: &str, note_id: &str, now_ms: i64) -> CoreResult<()> {
        self.conn.execute(
            "UPDATE notes SET last_opened_at = ?3 WHERE kb_id = ?1 AND note_id = ?2",
            params![kb_id, note_id, now_ms],
        )?;
        Ok(())
    }

    pub fn set_note_pinned(&self, kb_id: &str, note_id: &str, pinned: bool) -> CoreResult<()> {
        let changed = self.conn.execute(
            "UPDATE notes SET is_pinned = ?3 WHERE kb_id = ?1 AND note_id = ?2",
            params![kb_id, note_id, if pinned { 1 } else { 0 }],
        )?;
        if changed == 0 {
            return Err(CoreError::NotFound(format!("note {kb_id}/{note_id}")));
        }
        Ok(())
    }

    pub fn clear_conflict_of(&self, kb_id: &str, note_id: &str) -> CoreResult<()> {
        self.conn.execute(
            "UPDATE notes SET conflict_of = NULL WHERE kb_id = ?1 AND note_id = ?2",
            params![kb_id, note_id],
        )?;
        Ok(())
    }

    pub fn delete_pending_ops_for_note(&self, kb_id: &str, note_id: &str) -> CoreResult<()> {
        self.conn.execute(
            "DELETE FROM pending_ops WHERE kb_id = ?1 AND entity_type = 'note' AND entity_id = ?2",
            params![kb_id, note_id],
        )?;
        Ok(())
    }

    pub fn mark_note_synced(&self, kb_id: &str, note_id: &str, remote_version: u64) -> CoreResult<()> {
        self.conn.execute(
            "UPDATE notes SET dirty = 0, remote_version = ?3, body_version = ?3 WHERE kb_id = ?1 AND note_id = ?2",
            params![kb_id, note_id, remote_version as i64],
        )?;
        Ok(())
    }

    /// Migrates a locally created note (metadata, body, tags, resources, FTS5) to the
    /// server-assigned `docGuid` so subsequent syncs do not produce duplicate entries.
    pub fn rekey_note_id(
        &self,
        kb_id: &str,
        old_note_id: &str,
        new_note_id: &str,
        remote_version: u64,
    ) -> CoreResult<()> {
        if old_note_id == new_note_id {
            return self.mark_note_synced(kb_id, old_note_id, remote_version);
        }
        let Some(mut rec) = self.get_note_record(kb_id, old_note_id)? else {
            return Ok(());
        };
        let old_tags = rec.tag_ids.clone();
        rec.note_id = new_note_id.to_string();
        rec.remote_version = remote_version;
        rec.dirty = false;

        let tx = self.conn.unchecked_transaction()?;
        tx.execute(
            "DELETE FROM notes_fts WHERE kb_id = ?1 AND note_id = ?2",
            params![kb_id, old_note_id],
        )?;
        tx.execute(
            "INSERT INTO notes (
                kb_id, note_id, account_id, folder_path, title, format,
                remote_version, body_version, local_rev, content_hash, dirty, conflict_of,
                is_pinned, is_deleted, created_at, updated_at, last_opened_at
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?7, ?8, ?9, 0, ?10, ?11, ?12, ?13, ?14, ?15)
             ON CONFLICT(kb_id, note_id) DO UPDATE SET
               folder_path = excluded.folder_path,
               title = excluded.title,
               format = excluded.format,
               remote_version = excluded.remote_version,
               body_version = excluded.body_version,
               local_rev = excluded.local_rev,
               content_hash = excluded.content_hash,
               dirty = 0,
               conflict_of = excluded.conflict_of,
               is_pinned = excluded.is_pinned,
               is_deleted = excluded.is_deleted,
               updated_at = excluded.updated_at,
               last_opened_at = COALESCE(excluded.last_opened_at, notes.last_opened_at)",
            params![
                rec.kb_id,
                rec.note_id,
                rec.account_id,
                rec.folder_path,
                rec.title,
                format_to_str(rec.format),
                rec.remote_version as i64,
                rec.local_rev as i64,
                sha256_hex(&rec.body),
                rec.conflict_of,
                if rec.is_pinned { 1 } else { 0 },
                if rec.is_deleted { 1 } else { 0 },
                rec.created_at,
                rec.updated_at,
                rec.last_opened_at,
            ],
        )?;
        tx.execute(
            "INSERT INTO note_bodies (kb_id, note_id, body, updated_at)
             VALUES (?1, ?2, ?3, ?4)
             ON CONFLICT(kb_id, note_id) DO UPDATE SET
               body = excluded.body,
               updated_at = excluded.updated_at",
            params![rec.kb_id, rec.note_id, rec.body, rec.updated_at],
        )?;
        tx.execute(
            "DELETE FROM note_tags WHERE kb_id = ?1 AND note_id = ?2",
            params![rec.kb_id, rec.note_id],
        )?;
        for tag_id in &old_tags {
            tx.execute(
                "INSERT OR IGNORE INTO note_tags (kb_id, note_id, tag_id) VALUES (?1, ?2, ?3)",
                params![rec.kb_id, rec.note_id, tag_id],
            )?;
        }
        tx.execute(
            "UPDATE OR REPLACE resources SET note_id = ?3 WHERE kb_id = ?1 AND note_id = ?2",
            params![kb_id, old_note_id, new_note_id],
        )?;
        tx.execute(
            "INSERT INTO notes_fts (kb_id, note_id, title, body_text, folder_path, tag_names)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
            params![
                rec.kb_id,
                rec.note_id,
                rec.title,
                rec.body,
                rec.folder_path,
                old_tags.join(" "),
            ],
        )?;
        // Keep queued follow-up ops pointing at the new server-assigned docGuid.
        let queued: Vec<(String, String)> = {
            let mut stmt = tx.prepare(
                "SELECT op_id, payload_json FROM pending_ops
                 WHERE kb_id = ?1 AND entity_type = 'note' AND entity_id = ?2",
            )?;
            let rows = stmt
                .query_map(params![kb_id, old_note_id], |r| {
                    Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?))
                })?
                .collect::<rusqlite::Result<_>>()?;
            rows
        };
        for (op_id, payload_json) in queued {
            let next_payload = match serde_json::from_str::<serde_json::Value>(&payload_json) {
                Ok(mut v) => {
                    if let Some(obj) = v.as_object_mut() {
                        obj.insert(
                            "note_id".to_string(),
                            serde_json::Value::String(new_note_id.to_string()),
                        );
                    }
                    v.to_string()
                }
                Err(_) => payload_json,
            };
            tx.execute(
                "UPDATE pending_ops SET entity_id = ?2, payload_json = ?3 WHERE op_id = ?1",
                params![op_id, new_note_id, next_payload],
            )?;
        }
        tx.execute(
            "DELETE FROM notes WHERE kb_id = ?1 AND note_id = ?2",
            params![kb_id, old_note_id],
        )?;
        tx.commit()?;
        Ok(())
    }

    /// Coalesces repeated local edits into an existing queued `create`/`update` op
    /// for the same note so typing continuously does not flood `pending_ops`.
    pub fn coalesce_or_enqueue_note_op(
        &self,
        op_id: &str,
        idempotency_key: &str,
        account_id: &str,
        kb_id: &str,
        note_id: &str,
        op_type: &str,
        payload_json: &str,
        now_ms: i64,
    ) -> CoreResult<bool> {
        let existing: Option<(String, String)> = self
            .conn
            .query_row(
                "SELECT op_id, op_type FROM pending_ops
                 WHERE kb_id = ?1 AND entity_type = 'note' AND entity_id = ?2
                   AND op_type IN ('create', 'update')
                 ORDER BY created_at DESC LIMIT 1",
                params![kb_id, note_id],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        if let Some((existing_op_id, _existing_type)) = existing {
            self.conn.execute(
                "UPDATE pending_ops
                 SET idempotency_key = ?2, payload_json = ?3, retry_count = 0,
                     next_retry_at = 0, last_error = NULL, created_at = ?4
                 WHERE op_id = ?1",
                params![existing_op_id, idempotency_key, payload_json, now_ms],
            )?;
            return Ok(true);
        }
        self.enqueue_pending_op(
            op_id,
            idempotency_key,
            account_id,
            kb_id,
            "note",
            note_id,
            op_type,
            payload_json,
            now_ms,
        )
    }

    pub fn enqueue_pending_op(
        &self,
        op_id: &str,
        idempotency_key: &str,
        account_id: &str,
        kb_id: &str,
        entity_type: &str,
        entity_id: &str,
        op_type: &str,
        payload_json: &str,
        now_ms: i64,
    ) -> CoreResult<bool> {
        let changed = self.conn.execute(
            "INSERT OR IGNORE INTO pending_ops (
                op_id, idempotency_key, account_id, kb_id,
                entity_type, entity_id, op_type, payload_json,
                retry_count, next_retry_at, last_error, created_at
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, 0, 0, NULL, ?9)",
            params![
                op_id,
                idempotency_key,
                account_id,
                kb_id,
                entity_type,
                entity_id,
                op_type,
                payload_json,
                now_ms
            ],
        )?;
        Ok(changed > 0)
    }

    pub fn list_pending_ops(
        &self,
        kb_id: Option<&str>,
        account_id: Option<&str>,
    ) -> CoreResult<Vec<PendingOpRecord>> {
        let map_row = |r: &rusqlite::Row<'_>| {
            Ok(PendingOpRecord {
                op_id: r.get(0)?,
                idempotency_key: r.get(1)?,
                account_id: r.get(2)?,
                kb_id: r.get(3)?,
                entity_type: r.get(4)?,
                entity_id: r.get(5)?,
                op_type: r.get(6)?,
                payload_json: r.get(7)?,
                retry_count: r.get(8)?,
                next_retry_at: r.get(9)?,
                last_error: r.get(10)?,
                created_at: r.get(11)?,
            })
        };
        match (kb_id, account_id) {
            (Some(kb), Some(acc)) => {
                let mut stmt = self.conn.prepare(
                    "SELECT op_id, idempotency_key, account_id, kb_id, entity_type, entity_id,
                            op_type, payload_json, retry_count, next_retry_at, last_error, created_at
                     FROM pending_ops WHERE kb_id = ?1 AND account_id = ?2 ORDER BY created_at ASC",
                )?;
                let rows = stmt
                    .query_map(params![kb, acc], map_row)?
                    .collect::<rusqlite::Result<_>>()?;
                Ok(rows)
            }
            (Some(kb), None) => {
                let mut stmt = self.conn.prepare(
                    "SELECT op_id, idempotency_key, account_id, kb_id, entity_type, entity_id,
                            op_type, payload_json, retry_count, next_retry_at, last_error, created_at
                     FROM pending_ops WHERE kb_id = ?1 ORDER BY created_at ASC",
                )?;
                let rows = stmt
                    .query_map(params![kb], map_row)?
                    .collect::<rusqlite::Result<_>>()?;
                Ok(rows)
            }
            (None, Some(acc)) => {
                let mut stmt = self.conn.prepare(
                    "SELECT op_id, idempotency_key, account_id, kb_id, entity_type, entity_id,
                            op_type, payload_json, retry_count, next_retry_at, last_error, created_at
                     FROM pending_ops WHERE account_id = ?1 ORDER BY created_at ASC",
                )?;
                let rows = stmt
                    .query_map(params![acc], map_row)?
                    .collect::<rusqlite::Result<_>>()?;
                Ok(rows)
            }
            (None, None) => {
                let mut stmt = self.conn.prepare(
                    "SELECT op_id, idempotency_key, account_id, kb_id, entity_type, entity_id,
                            op_type, payload_json, retry_count, next_retry_at, last_error, created_at
                     FROM pending_ops ORDER BY created_at ASC",
                )?;
                let rows = stmt
                    .query_map([], map_row)?
                    .collect::<rusqlite::Result<_>>()?;
                Ok(rows)
            }
        }
    }

    pub fn list_ready_pending_ops(
        &self,
        now_ms: i64,
        account_id: Option<&str>,
    ) -> CoreResult<Vec<PendingOpRecord>> {
        let map_row = |r: &rusqlite::Row<'_>| {
            Ok(PendingOpRecord {
                op_id: r.get(0)?,
                idempotency_key: r.get(1)?,
                account_id: r.get(2)?,
                kb_id: r.get(3)?,
                entity_type: r.get(4)?,
                entity_id: r.get(5)?,
                op_type: r.get(6)?,
                payload_json: r.get(7)?,
                retry_count: r.get(8)?,
                next_retry_at: r.get(9)?,
                last_error: r.get(10)?,
                created_at: r.get(11)?,
            })
        };
        if let Some(acc) = account_id {
            let mut stmt = self.conn.prepare(
                "SELECT op_id, idempotency_key, account_id, kb_id, entity_type, entity_id,
                        op_type, payload_json, retry_count, next_retry_at, last_error, created_at
                 FROM pending_ops
                 WHERE account_id = ?1 AND next_retry_at <= ?2 AND retry_count < 8
                 ORDER BY created_at ASC",
            )?;
            let rows = stmt
                .query_map(params![acc, now_ms], map_row)?
                .collect::<rusqlite::Result<_>>()?;
            Ok(rows)
        } else {
            let mut stmt = self.conn.prepare(
                "SELECT op_id, idempotency_key, account_id, kb_id, entity_type, entity_id,
                        op_type, payload_json, retry_count, next_retry_at, last_error, created_at
                 FROM pending_ops WHERE next_retry_at <= ?1 AND retry_count < 8 ORDER BY created_at ASC",
            )?;
            let rows = stmt
                .query_map(params![now_ms], map_row)?
                .collect::<rusqlite::Result<_>>()?;
            Ok(rows)
        }
    }

    pub fn mark_op_failed(&self, op_id: &str, err: &str, next_retry_at: i64) -> CoreResult<()> {
        self.conn.execute(
            "UPDATE pending_ops
             SET retry_count = retry_count + 1, next_retry_at = ?2, last_error = ?3
             WHERE op_id = ?1",
            params![op_id, next_retry_at, err],
        )?;
        Ok(())
    }

    pub fn delete_pending_op(&self, op_id: &str) -> CoreResult<()> {
        self.conn
            .execute("DELETE FROM pending_ops WHERE op_id = ?1", params![op_id])?;
        Ok(())
    }

    pub fn retry_pending_op(&self, op_id: &str) -> CoreResult<()> {
        self.conn.execute(
            "UPDATE pending_ops SET retry_count = 0, next_retry_at = 0, last_error = NULL WHERE op_id = ?1",
            params![op_id],
        )?;
        Ok(())
    }

    pub fn rename_folder_local(
        &self,
        kb_id: &str,
        old_path: &str,
        new_path: &str,
        now_ms: i64,
    ) -> CoreResult<()> {
        let old_clean = old_path.trim_end_matches('/');
        let new_clean = new_path.trim_end_matches('/');
        if old_clean.is_empty() || new_clean.is_empty() || old_clean == new_clean {
            return Ok(());
        }
        let prefix = format!("{old_clean}/%");
        let tx = self.conn.unchecked_transaction()?;
        let affected: Vec<(String, String)> = {
            let mut stmt = tx.prepare(
                "SELECT path, account_id FROM folders WHERE kb_id = ?1 AND (path = ?2 OR path LIKE ?3)",
            )?;
            let rows = stmt
                .query_map(params![kb_id, old_clean, prefix], |r| {
                    Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?))
                })?
                .collect::<rusqlite::Result<_>>()?;
            rows
        };
        for (p, acc) in affected {
            let target = if p == old_clean {
                new_clean.to_string()
            } else {
                format!("{new_clean}{}", &p[old_clean.len()..])
            };
            let name = target.rsplit('/').next().unwrap_or(&target).to_string();
            let parent_path = target
                .rsplit_once('/')
                .map(|(par, _)| if par.is_empty() { "/" } else { par })
                .unwrap_or("/")
                .to_string();
            tx.execute(
                "DELETE FROM folders WHERE kb_id = ?1 AND path = ?2",
                params![kb_id, p],
            )?;
            tx.execute(
                "INSERT INTO folders (kb_id, path, account_id, name, parent_path, updated_at, is_deleted)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, 0)
                 ON CONFLICT(kb_id, path) DO UPDATE SET
                   name = excluded.name, parent_path = excluded.parent_path,
                   updated_at = excluded.updated_at, is_deleted = 0",
                params![kb_id, target, acc, name, parent_path, now_ms],
            )?;
        }
        let note_prefix = format!("{old_clean}/%");
        tx.execute(
            "UPDATE notes SET folder_path = ?3, updated_at = ?4
             WHERE kb_id = ?1 AND folder_path = ?2",
            params![kb_id, old_clean, new_clean, now_ms],
        )?;
        tx.execute(
            "UPDATE notes SET folder_path = ?3 || substr(folder_path, ?4), updated_at = ?5
             WHERE kb_id = ?1 AND folder_path LIKE ?2",
            params![kb_id, note_prefix, new_clean, (old_clean.len() + 1) as i64, now_ms],
        )?;
        // Refresh notes_fts.folder_path for notes moved under the renamed folder.
        let new_prefix = format!("{new_clean}/%");
        let moved_notes: Vec<(String, String, String, String)> = {
            let mut stmt = tx.prepare(
                "SELECT n.note_id, n.title, COALESCE(b.body, ''), n.folder_path
                 FROM notes n
                 LEFT JOIN note_bodies b ON b.kb_id = n.kb_id AND b.note_id = n.note_id
                 WHERE n.kb_id = ?1 AND (n.folder_path = ?2 OR n.folder_path LIKE ?3)",
            )?;
            let rows = stmt
                .query_map(params![kb_id, new_clean, new_prefix], |r| {
                    Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?))
                })?
                .collect::<rusqlite::Result<_>>()?;
            rows
        };
        for (nid, title, body, fpath) in moved_notes {
            let tag_names: String = {
                let mut tstmt = tx.prepare(
                    "SELECT tag_id FROM note_tags WHERE kb_id = ?1 AND note_id = ?2 ORDER BY tag_id",
                )?;
                let tids: Vec<String> = tstmt
                    .query_map(params![kb_id, nid], |r| r.get(0))?
                    .collect::<rusqlite::Result<_>>()?;
                tids.join(" ")
            };
            tx.execute(
                "DELETE FROM notes_fts WHERE kb_id = ?1 AND note_id = ?2",
                params![kb_id, nid],
            )?;
            tx.execute(
                "INSERT INTO notes_fts (kb_id, note_id, title, body_text, folder_path, tag_names)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
                params![kb_id, nid, title, body, fpath, tag_names],
            )?;
        }
        tx.commit()?;
        Ok(())
    }

    pub fn delete_folder_local(&self, kb_id: &str, path: &str, now_ms: i64) -> CoreResult<()> {
        let clean = path.trim_end_matches('/');
        if clean.is_empty() {
            return Ok(());
        }
        let prefix = format!("{clean}/%");
        self.conn.execute(
            "UPDATE folders SET is_deleted = 1, updated_at = ?4
             WHERE kb_id = ?1 AND (path = ?2 OR path LIKE ?3)",
            params![kb_id, clean, prefix, now_ms],
        )?;
        Ok(())
    }

    pub fn delete_tag_local(&self, kb_id: &str, tag_id: &str) -> CoreResult<()> {
        let tx = self.conn.unchecked_transaction()?;
        tx.execute(
            "DELETE FROM note_tags WHERE kb_id = ?1 AND tag_id = ?2",
            params![kb_id, tag_id],
        )?;
        tx.execute(
            "UPDATE tags SET is_deleted = 1 WHERE kb_id = ?1 AND tag_id = ?2",
            params![kb_id, tag_id],
        )?;
        tx.commit()?;
        Ok(())
    }

    /// Marks local zombie folders/tags as deleted when absent from a full remote snapshot.
    pub fn reconcile_folders_and_tags(
        &self,
        kb_id: &str,
        remote_folder_paths: &[String],
        remote_tag_ids: &[String],
        now_ms: i64,
    ) -> CoreResult<()> {
        let local_folders = self.list_folders(kb_id)?;
        for f in local_folders {
            if !remote_folder_paths.iter().any(|p| p == &f.path) {
                let pending: Option<i64> = self
                    .conn
                    .query_row(
                        "SELECT 1 FROM pending_ops WHERE kb_id = ?1 AND entity_type = 'folder' AND entity_id = ?2 LIMIT 1",
                        params![kb_id, f.path],
                        |r| r.get(0),
                    )
                    .optional()?;
                if pending.is_none() {
                    self.conn.execute(
                        "UPDATE folders SET is_deleted = 1, updated_at = ?3 WHERE kb_id = ?1 AND path = ?2",
                        params![kb_id, f.path, now_ms],
                    )?;
                }
            }
        }
        let local_tags = self.list_tags(kb_id)?;
        for t in local_tags {
            if !remote_tag_ids.iter().any(|id| id == &t.tag_id) {
                let pending: Option<i64> = self
                    .conn
                    .query_row(
                        "SELECT 1 FROM pending_ops WHERE kb_id = ?1 AND entity_type = 'tag' AND entity_id = ?2 LIMIT 1",
                        params![kb_id, t.tag_id],
                        |r| r.get(0),
                    )
                    .optional()?;
                if pending.is_none() {
                    self.conn.execute(
                        "UPDATE tags SET is_deleted = 1 WHERE kb_id = ?1 AND tag_id = ?2",
                        params![kb_id, t.tag_id],
                    )?;
                }
            }
        }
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

    /// CJK-safe search powered by SQLite FTS5 trigram tokenizer with safe query escaping.
    pub fn search_notes(&self, kb_id: Option<&str>, query: &str, limit: usize) -> CoreResult<Vec<SearchHit>> {
        let trimmed = query.trim();
        if trimmed.is_empty() {
            return Ok(Vec::new());
        }
        // Fallback to LIKE for 1-2 char queries where trigram index cannot match directly.
        if trimmed.chars().count() < 3 {
            let pattern = format!("%{}%", trimmed);
            let sql = if kb_id.is_some() {
                "SELECT f.kb_id, f.note_id, f.title, f.folder_path, substr(f.body_text, 1, 140)
                 FROM notes_fts f
                 INNER JOIN notes n ON n.kb_id = f.kb_id AND n.note_id = f.note_id
                 WHERE n.is_deleted = 0 AND f.kb_id = ?1 AND (f.title LIKE ?2 OR f.body_text LIKE ?2)
                 LIMIT ?3"
            } else {
                "SELECT f.kb_id, f.note_id, f.title, f.folder_path, substr(f.body_text, 1, 140)
                 FROM notes_fts f
                 INNER JOIN notes n ON n.kb_id = f.kb_id AND n.note_id = f.note_id
                 WHERE n.is_deleted = 0 AND (f.title LIKE ?1 OR f.body_text LIKE ?1)
                 LIMIT ?2"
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

        let safe_query = escape_fts5_query(trimmed);
        if safe_query.is_empty() {
            return Ok(Vec::new());
        }

        let sql = if kb_id.is_some() {
            "SELECT f.kb_id, f.note_id, f.title, f.folder_path, snippet(notes_fts, 3, '[', ']', '…', 20)
             FROM notes_fts f
             INNER JOIN notes n ON n.kb_id = f.kb_id AND n.note_id = f.note_id
             WHERE n.is_deleted = 0 AND f.kb_id = ?1 AND notes_fts MATCH ?2
             LIMIT ?3"
        } else {
            "SELECT f.kb_id, f.note_id, f.title, f.folder_path, snippet(notes_fts, 3, '[', ']', '…', 20)
             FROM notes_fts f
             INNER JOIN notes n ON n.kb_id = f.kb_id AND n.note_id = f.note_id
             WHERE n.is_deleted = 0 AND notes_fts MATCH ?1
             LIMIT ?2"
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
            stmt.query_map(params![kb, safe_query, limit as i64], map_row)?
                .collect::<rusqlite::Result<_>>()?
        } else {
            stmt.query_map(params![safe_query, limit as i64], map_row)?
                .collect::<rusqlite::Result<_>>()?
        };
        Ok(rows)
    }
}
