-- WizNote Next Local-First SQLite Schema (v1)
-- Single source of truth for metadata, sync cursors, offline ops, and CJK full-text search.

PRAGMA foreign_keys = ON;
PRAGMA journal_mode = WAL;

CREATE TABLE IF NOT EXISTS knowledge_bases (
    kb_id           TEXT PRIMARY KEY,
    account_id      TEXT NOT NULL,
    kind            TEXT NOT NULL CHECK (kind IN ('personal', 'group')),
    name            TEXT NOT NULL,
    server_url      TEXT NOT NULL,
    role_level      INTEGER NOT NULL DEFAULT 0,
    is_read_only    INTEGER NOT NULL DEFAULT 0 CHECK (is_read_only IN (0, 1)),
    last_synced_at  INTEGER
);

CREATE TABLE IF NOT EXISTS sync_cursors (
    kb_id           TEXT NOT NULL,
    stream_name     TEXT NOT NULL, -- wizserver: 'folder'|'tag'|'note'|'deleted'; custom: 'global'
    cursor_value    TEXT NOT NULL,
    updated_at      INTEGER NOT NULL,
    PRIMARY KEY (kb_id, stream_name),
    FOREIGN KEY (kb_id) REFERENCES knowledge_bases (kb_id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS folders (
    kb_id           TEXT NOT NULL,
    path            TEXT NOT NULL,
    account_id      TEXT NOT NULL,
    name            TEXT NOT NULL,
    parent_path     TEXT NOT NULL DEFAULT '/',
    updated_at      INTEGER NOT NULL,
    is_deleted      INTEGER NOT NULL DEFAULT 0 CHECK (is_deleted IN (0, 1)),
    PRIMARY KEY (kb_id, path),
    FOREIGN KEY (kb_id) REFERENCES knowledge_bases (kb_id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS tags (
    kb_id           TEXT NOT NULL,
    tag_id          TEXT NOT NULL,
    account_id      TEXT NOT NULL,
    name            TEXT NOT NULL,
    parent_tag_id   TEXT,
    version         INTEGER NOT NULL DEFAULT 0,
    is_deleted      INTEGER NOT NULL DEFAULT 0 CHECK (is_deleted IN (0, 1)),
    PRIMARY KEY (kb_id, tag_id),
    FOREIGN KEY (kb_id) REFERENCES knowledge_bases (kb_id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS notes (
    kb_id               TEXT NOT NULL,
    note_id             TEXT NOT NULL, -- UUIDv7 for new notes, or wizserver docGuid
    account_id          TEXT NOT NULL,
    folder_path         TEXT NOT NULL DEFAULT '/',
    title               TEXT NOT NULL,
    format              TEXT NOT NULL DEFAULT 'md' CHECK (format IN ('md', 'html_legacy')),
    remote_version      INTEGER NOT NULL DEFAULT 0,
    body_version        INTEGER NOT NULL DEFAULT 0,
    local_rev           INTEGER NOT NULL DEFAULT 1,
    content_hash        TEXT NOT NULL DEFAULT '',
    dirty               INTEGER NOT NULL DEFAULT 0 CHECK (dirty IN (0, 1)),
    conflict_of         TEXT,
    is_pinned           INTEGER NOT NULL DEFAULT 0 CHECK (is_pinned IN (0, 1)),
    is_deleted          INTEGER NOT NULL DEFAULT 0 CHECK (is_deleted IN (0, 1)),
    created_at          INTEGER NOT NULL,
    updated_at          INTEGER NOT NULL,
    last_opened_at      INTEGER, -- NULL means unread locally
    body_cached_path    TEXT,
    PRIMARY KEY (kb_id, note_id),
    FOREIGN KEY (kb_id) REFERENCES knowledge_bases (kb_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_notes_kb_folder_deleted
    ON notes (kb_id, folder_path, is_deleted, updated_at DESC);

CREATE TABLE IF NOT EXISTS note_bodies (
    kb_id       TEXT NOT NULL,
    note_id     TEXT NOT NULL,
    body        TEXT NOT NULL DEFAULT '',
    updated_at  INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (kb_id, note_id),
    FOREIGN KEY (kb_id, note_id) REFERENCES notes (kb_id, note_id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS note_tags (
    kb_id       TEXT NOT NULL,
    note_id     TEXT NOT NULL,
    tag_id      TEXT NOT NULL,
    PRIMARY KEY (kb_id, note_id, tag_id),
    FOREIGN KEY (kb_id, note_id) REFERENCES notes (kb_id, note_id) ON DELETE CASCADE,
    FOREIGN KEY (kb_id, tag_id) REFERENCES tags (kb_id, tag_id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS resources (
    kb_id       TEXT NOT NULL,
    note_id     TEXT NOT NULL,
    name        TEXT NOT NULL,
    local_path  TEXT,
    mime_type   TEXT NOT NULL DEFAULT 'application/octet-stream',
    sha256      TEXT NOT NULL DEFAULT '',
    size        INTEGER NOT NULL DEFAULT 0,
    sync_state  TEXT NOT NULL DEFAULT 'remote_only'
                CHECK (sync_state IN ('remote_only', 'synced', 'pending_upload')),
    PRIMARY KEY (kb_id, note_id, name),
    FOREIGN KEY (kb_id, note_id) REFERENCES notes (kb_id, note_id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS pending_ops (
    op_id           TEXT PRIMARY KEY,
    idempotency_key TEXT NOT NULL UNIQUE,
    account_id      TEXT NOT NULL,
    kb_id           TEXT NOT NULL,
    entity_type     TEXT NOT NULL CHECK (entity_type IN ('note', 'folder', 'tag', 'resource')),
    entity_id       TEXT NOT NULL,
    op_type         TEXT NOT NULL CHECK (op_type IN ('create', 'update', 'delete', 'restore', 'move')),
    payload_json    TEXT NOT NULL,
    retry_count     INTEGER NOT NULL DEFAULT 0,
    next_retry_at   INTEGER NOT NULL DEFAULT 0,
    last_error      TEXT,
    created_at      INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_pending_ops_ready
    ON pending_ops (next_retry_at, created_at);

-- CJK-friendly full-text search (SQLite >= 3.34 supports trigram tokenizer out of the box)
CREATE VIRTUAL TABLE IF NOT EXISTS notes_fts USING fts5(
    kb_id UNINDEXED,
    note_id UNINDEXED,
    title,
    body_text,
    folder_path,
    tag_names,
    tokenize = 'trigram'
);
