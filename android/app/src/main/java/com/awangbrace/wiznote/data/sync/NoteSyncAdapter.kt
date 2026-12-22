package com.awangbrace.wiznote.data.sync

/**
 * Sync adapter abstraction defined in doc/STANDARD_MARKDOWN_SPEC.md §6.2.
 *
 * Keeps editor, local storage (Room), folder tree, and search decoupled from
 * the underlying backend protocol (`wizserver`, WebDAV/S3, or a future pure
 * Markdown sync service).
 */
data class NoteSyncMeta(
    val id: String,
    val title: String,
    val category: String,
    val isMarkdown: Boolean,
    val modifiedMs: Long,
    val version: Long = 0L
)

data class NoteSyncPayload(
    val meta: NoteSyncMeta,
    val markdown: String,
    val assets: List<String> = emptyList()
)

sealed interface NoteSyncSaveResult {
    data class Saved(val meta: NoteSyncMeta) : NoteSyncSaveResult
    data class Conflict(
        val id: String,
        val baseModifiedMs: Long,
        val remoteModifiedMs: Long,
        val remoteMeta: NoteSyncMeta? = null
    ) : NoteSyncSaveResult
}

interface NoteSyncAdapter {
    suspend fun listCategories(): List<String>

    suspend fun listNotes(category: String, sinceVersion: Long = 0L): List<NoteSyncMeta>

    suspend fun fetchNote(id: String): NoteSyncPayload

    suspend fun saveNote(
        id: String,
        meta: NoteSyncMeta,
        markdown: String,
        baseModifiedMs: Long
    ): NoteSyncSaveResult

    suspend fun uploadAsset(
        noteId: String,
        filename: String,
        bytes: ByteArray,
        mimeType: String = "application/octet-stream"
    ): String

    suspend fun deleteNote(id: String)
}
