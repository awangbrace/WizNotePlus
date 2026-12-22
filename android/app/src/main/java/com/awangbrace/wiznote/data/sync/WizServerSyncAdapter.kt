package com.awangbrace.wiznote.data.sync

import com.awangbrace.wiznote.data.api.NoteConflictException
import com.awangbrace.wiznote.data.local.NoteEntity
import com.awangbrace.wiznote.data.repository.WizRepository
import kotlinx.coroutines.flow.first

/**
 * Concrete [NoteSyncAdapter] backed by the existing `wizserver` [WizRepository].
 */
class WizServerSyncAdapter(
    private val repository: WizRepository
) : NoteSyncAdapter {

    override suspend fun listCategories(): List<String> {
        return repository.observeFolders().first().map { it.path }
    }

    override suspend fun listNotes(category: String, sinceVersion: Long): List<NoteSyncMeta> {
        val notes = if (category.isBlank()) {
            repository.observeAllNotes().first()
        } else {
            repository.observeNotesByCategory(category).first()
        }
        return notes
            .filter { sinceVersion <= 0L || it.serverDataModified >= sinceVersion || it.modified >= sinceVersion }
            .map { it.toSyncMeta() }
    }

    override suspend fun fetchNote(id: String): NoteSyncPayload {
        val entity = repository.loadNoteDetail(id, forceRefresh = true)
        val md = entity.markdownContent ?: entity.htmlContent.orEmpty()
        return NoteSyncPayload(
            meta = entity.toSyncMeta(),
            markdown = md,
            assets = extractRelativeAssets(md)
        )
    }

    override suspend fun saveNote(
        id: String,
        meta: NoteSyncMeta,
        markdown: String,
        baseModifiedMs: Long
    ): NoteSyncSaveResult {
        return try {
            val outcome = repository.saveNote(
                docGuid = id,
                title = meta.title,
                category = meta.category,
                content = markdown,
                isMarkdown = meta.isMarkdown,
                forceOverwrite = false
            )
            NoteSyncSaveResult.Saved(outcome.note.toSyncMeta())
        } catch (conflict: NoteConflictException) {
            NoteSyncSaveResult.Conflict(
                id = conflict.docGuid,
                baseModifiedMs = baseModifiedMs,
                remoteModifiedMs = conflict.remoteModified,
                remoteMeta = null
            )
        }
    }

    override suspend fun uploadAsset(
        noteId: String,
        filename: String,
        bytes: ByteArray,
        mimeType: String
    ): String {
        val result = repository.uploadImageResource(noteId, filename, mimeType, bytes)
        val safeName = result.name.ifBlank { filename }
        return "index_files/$safeName"
    }

    override suspend fun deleteNote(id: String) {
        repository.deleteNote(id)
    }

    private fun NoteEntity.toSyncMeta(): NoteSyncMeta = NoteSyncMeta(
        id = docGuid,
        title = title,
        category = category,
        isMarkdown = isMarkdown,
        modifiedMs = if (serverDataModified > 0L) serverDataModified else modified,
        version = serverDataModified
    )

    private fun extractRelativeAssets(markdown: String): List<String> {
        val regex = Regex("""index_files/[^\s)"']+""")
        return regex.findAll(markdown).map { it.value }.distinct().toList()
    }
}
