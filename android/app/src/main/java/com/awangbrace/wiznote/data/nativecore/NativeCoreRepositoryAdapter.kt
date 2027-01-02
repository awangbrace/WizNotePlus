package com.awangbrace.wiznote.data.nativecore

import android.util.Log
import com.awangbrace.wiznote.data.api.HistoryVersionDto
import com.awangbrace.wiznote.data.api.LoginResult
import com.awangbrace.wiznote.data.api.ResourceUploadResult
import com.awangbrace.wiznote.data.api.WizUserDto
import com.awangbrace.wiznote.data.local.FolderEntity
import com.awangbrace.wiznote.data.local.GroupEntity
import com.awangbrace.wiznote.data.local.NoteEntity
import com.awangbrace.wiznote.data.local.SessionStore
import com.awangbrace.wiznote.data.local.TagEntity
import com.awangbrace.wiznote.data.local.WizDao
import com.awangbrace.wiznote.data.repository.SaveOutcome
import com.awangbrace.wiznote.domain.WizHtmlMarkdownConverter

/**
 * Bridges Android's [WizRepository] to the shared Rust [NativeNoteCore] engine while
 * projecting authoritative state into Room [WizDao] so existing Compose `Flow` UI
 * stays reactive with zero UI regressions.
 */
class NativeCoreRepositoryAdapter(
    private val sessionStore: SessionStore,
    private val dao: WizDao
) {
    val isAvailable: Boolean
        get() = NativeNoteCore.isLibraryLoaded

    suspend fun ensureSession() {
        val savedToken = sessionStore.token?.takeIf { it.isNotBlank() }
        val savedKbGuid = sessionStore.kbGuid.takeIf { it.isNotBlank() }
        val savedUserId = sessionStore.userId.takeIf { it.isNotBlank() }
        val normalizedServer = sessionStore.serverUrl.trim().trimEnd('/')
        val expectedAccountId = savedUserId?.let {
            "${normalizedServer.lowercase()}::${it.trim().lowercase()}"
        }

        val current = runCatching { NativeNoteCore.currentSession() }.getOrNull()
        if (current != null && current.token.isNotBlank()) {
            val tokenMatches = savedToken == null || current.token == savedToken
            val accountMatches = expectedAccountId == null || current.accountId == expectedAccountId
            val kbMatches = savedKbGuid == null || current.personalKbId == savedKbGuid
            if (tokenMatches && accountMatches && kbMatches) {
                return
            }
        }

        if (savedToken != null && savedKbGuid != null && savedUserId != null && expectedAccountId != null) {
            val restored = NativeSession(
                accountId = expectedAccountId,
                userId = savedUserId,
                serverUrl = normalizedServer,
                personalKbId = savedKbGuid,
                personalKbServer = sessionStore.effectiveKbBaseUrl.trim().trimEnd('/'),
                token = savedToken
            )
            NativeNoteCore.restoreSession(
                session = restored,
                tlsCaPem = sessionStore.customCaPem,
                trustSelfSigned = sessionStore.trustSelfSigned
            )
            return
        }

        if (savedUserId != null && sessionStore.password.isNotBlank()) {
            val session = NativeNoteCore.login(
                serverUrl = sessionStore.serverUrl,
                userId = savedUserId,
                password = sessionStore.password,
                tlsCaPem = sessionStore.customCaPem,
                trustSelfSigned = sessionStore.trustSelfSigned
            )
            persistSessionToStore(session)
        }
    }

    private fun persistSessionToStore(session: NativeSession) {
        sessionStore.userId = session.userId
        sessionStore.token = session.token
        sessionStore.kbGuid = session.personalKbId
        sessionStore.kbServerUrl = session.personalKbServer
        if (sessionStore.displayName.isBlank()) {
            sessionStore.displayName = session.userId
        }
    }

    private fun isAuthError(err: Throwable): Boolean {
        val msg = err.message.orEmpty().lowercase()
        return msg.contains("301") ||
            msg.contains("unauthorized") ||
            msg.contains("not logged in") ||
            msg.contains("token") ||
            msg.contains("auth")
    }

    private suspend fun <T> withNativeAutoReauth(block: suspend () -> T): T {
        ensureSession()
        return try {
            block()
        } catch (err: Throwable) {
            if (!isAuthError(err) || sessionStore.userId.isBlank() || sessionStore.password.isBlank()) {
                throw err
            }
            val refreshed = NativeNoteCore.login(
                serverUrl = sessionStore.serverUrl,
                userId = sessionStore.userId,
                password = sessionStore.password,
                tlsCaPem = sessionStore.customCaPem,
                trustSelfSigned = sessionStore.trustSelfSigned
            )
            persistSessionToStore(refreshed)
            block()
        }
    }

    suspend fun login(
        serverUrl: String,
        userId: String,
        password: String,
        trustSelfSigned: Boolean,
        forcePrivateServerUrl: Boolean,
        customCaPem: String?
    ): LoginResult {
        sessionStore.serverUrl = serverUrl
        sessionStore.trustSelfSigned = trustSelfSigned
        sessionStore.forcePrivateServerUrl = forcePrivateServerUrl
        if (customCaPem != null) {
            sessionStore.customCaPem = customCaPem
        }

        val session = NativeNoteCore.login(
            serverUrl = sessionStore.serverUrl,
            userId = userId.trim(),
            password = password,
            tlsCaPem = sessionStore.customCaPem,
            trustSelfSigned = trustSelfSigned
        )
        sessionStore.password = password
        persistSessionToStore(session)

        return LoginResult(
            token = session.token,
            kbGuid = session.personalKbId,
            kbServer = session.personalKbServer,
            userGuid = session.accountId,
            user = WizUserDto(
                userGuid = session.accountId,
                userId = session.userId,
                displayName = sessionStore.displayName.ifBlank { session.userId },
                email = session.userId
            )
        )
    }

    suspend fun syncGroups(): List<GroupEntity> {
        val kbs = runCatching {
            withNativeAutoReauth { NativeNoteCore.refreshKbs() }
        }.getOrElse {
            ensureSession()
            NativeNoteCore.listKbs()
        }
        val groups = kbs
            .filter { it.kind.equals("group", ignoreCase = true) && it.kbId.isNotBlank() }
            .map { toGroupEntity(it) }
        dao.clearGroups()
        if (groups.isNotEmpty()) {
            dao.upsertGroups(groups)
        }
        return groups
    }

    suspend fun flushPendingUploads(targetKbGuid: String): Int {
        ensureSession()
        val report = NativeNoteCore.flushPendingOps()
        if (report.succeeded > 0 || report.conflicts > 0) {
            projectKbToRoom(targetKbGuid, includeLegacyFlag(targetKbGuid))
        }
        return report.succeeded
    }

    suspend fun syncFoldersAndNotes(kbGuid: String): Int {
        val report = withNativeAutoReauth { NativeNoteCore.syncKb(kbGuid) }
        projectKbToRoom(kbGuid, includeLegacyFlag(kbGuid))
        return report.opsFlushed
    }

    suspend fun createFolder(parent: String, child: String, kbGuid: String) {
        ensureSession()
        val corePath = toCoreFolderPath(parent, child)
        NativeNoteCore.createFolder(kbGuid, corePath)
        runCatching { NativeNoteCore.flushPendingOps() }
            .onFailure { Log.w(TAG, "createFolder flush deferred: ${it.message}") }
        projectKbToRoom(kbGuid, includeLegacyFlag(kbGuid))
    }

    suspend fun renameFolder(oldCategory: String, newName: String, kbGuid: String) {
        ensureSession()
        val oldCore = NativeAlignment.stripTrailingSlashForCore(oldCategory)
        val newCore = NativeAlignment.renamedFolderCorePath(oldCategory, newName)
        NativeNoteCore.renameFolder(kbGuid, oldCore, newCore)
        runCatching { NativeNoteCore.flushPendingOps() }
            .onFailure { Log.w(TAG, "renameFolder flush deferred: ${it.message}") }
        projectKbToRoom(kbGuid, includeLegacyFlag(kbGuid))
    }

    suspend fun deleteFolder(category: String, kbGuid: String) {
        ensureSession()
        val corePath = NativeAlignment.stripTrailingSlashForCore(category)
        if (!NativeAlignment.canDeleteFolder(category)) {
            throw IllegalArgumentException("不能删除根目录")
        }
        NativeNoteCore.deleteFolder(kbGuid, corePath)
        runCatching { NativeNoteCore.flushPendingOps() }
            .onFailure { Log.w(TAG, "deleteFolder flush deferred: ${it.message}") }
        projectKbToRoom(kbGuid, includeLegacyFlag(kbGuid))
    }

    suspend fun createTag(name: String, kbGuid: String) {
        ensureSession()
        NativeNoteCore.upsertTag(kbGuid, name.trim())
        projectKbToRoom(kbGuid, includeLegacyFlag(kbGuid))
    }

    suspend fun deleteTag(tagId: String, kbGuid: String) {
        ensureSession()
        NativeNoteCore.deleteTag(kbGuid, tagId)
        projectKbToRoom(kbGuid, includeLegacyFlag(kbGuid))
    }

    suspend fun convertLegacyToMarkdownCopy(docGuid: String, kbGuid: String): SaveOutcome {
        ensureSession()
        val saved = NativeNoteCore.convertLegacyCopy(kbGuid, docGuid, kbGuid)
        val flushOk = runCatching { NativeNoteCore.flushPendingOps().failed == 0 }.getOrDefault(false)
        projectKbToRoom(kbGuid, includeLegacyFlag(kbGuid))
        val latest = runCatching { NativeNoteCore.getNote(kbGuid, saved.noteId) }.getOrNull() ?: saved
        val entity = toNoteEntity(latest, existing = null).copy(
            hasPendingUpload = !flushOk || latest.dirty
        )
        dao.upsertNote(entity)
        return SaveOutcome(note = entity, queuedOffline = !flushOk)
    }

    suspend fun fetchRevisionBody(docGuid: String, revId: String, kbGuid: String): NativeRemoteNoteBody {
        ensureSession()
        return NativeNoteCore.fetchRevision(kbGuid, docGuid, revId)
    }

    suspend fun downloadResourceBytes(docGuid: String, name: String, kbGuid: String): ByteArray {
        ensureSession()
        return NativeNoteCore.downloadResource(kbGuid, docGuid, name)
    }

    suspend fun loadNoteDetail(docGuid: String, kbGuid: String): NoteEntity {
        val existing = dao.getNoteById(docGuid)
        val rec = withNativeAutoReauth { NativeNoteCore.fetchNote(kbGuid, docGuid) }
        runCatching { NativeNoteCore.markNoteOpened(kbGuid, docGuid) }
        val entity = toNoteEntity(rec, existing)
        dao.upsertNote(entity)
        return entity
    }

    suspend fun createMarkdownNote(
        title: String,
        category: String,
        bodyText: String,
        kbGuid: String
    ): SaveOutcome {
        ensureSession()
        val finalTitle = if (!WizHtmlMarkdownConverter.isMarkdownTitle(title)) {
            "${title.trim()}.md"
        } else {
            title.trim()
        }
        val saved = NativeNoteCore.saveNote(
            kbId = kbGuid,
            noteId = null,
            folderPath = stripTrailingSlashForCore(category),
            title = finalTitle,
            body = bodyText,
            tagIds = emptyList()
        )
        val report = runCatching { NativeNoteCore.flushPendingOps() }.getOrNull()
        val flushOk = report?.failed == 0
        val resolvedId = report?.rekeyed.orEmpty()
            .firstOrNull { it.fromNoteId == saved.noteId }
            ?.toNoteId
            ?: saved.noteId
        if (resolvedId != saved.noteId) {
            dao.deleteNote(saved.noteId)
        }
        val includeLegacy = includeLegacyFlag(kbGuid)
        projectKbToRoom(kbGuid, includeLegacy)
        val latest = runCatching { NativeNoteCore.getNote(kbGuid, resolvedId) }.getOrNull() ?: saved
        val entity = toNoteEntity(latest, existing = null).copy(
            hasPendingUpload = !flushOk || latest.dirty
        )
        dao.upsertNote(entity)
        return SaveOutcome(note = entity, queuedOffline = !flushOk)
    }

    suspend fun saveMarkdownNote(
        docGuid: String,
        title: String,
        category: String,
        content: String,
        kbGuid: String
    ): SaveOutcome {
        ensureSession()
        val existing = dao.getNoteById(docGuid)
        val existingTags = existing?.tags
            ?.split('*')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: emptyList()
        val saved = NativeNoteCore.saveNote(
            kbId = kbGuid,
            noteId = docGuid,
            folderPath = stripTrailingSlashForCore(category),
            title = title,
            body = content,
            tagIds = existingTags
        )
        val report = runCatching { NativeNoteCore.flushPendingOps() }.getOrNull()
        val flushOk = report?.failed == 0
        val conflict = report?.conflictCopies.orEmpty().lastOrNull { it.originalNoteId == docGuid }
        val includeLegacy = includeLegacyFlag(kbGuid)
        projectKbToRoom(kbGuid, includeLegacy)
        if (conflict != null) {
            throw NativeConflictException(
                originalDocGuid = docGuid,
                copyDocGuid = conflict.copyNoteId,
                copyTitle = conflict.title
            )
        }
        val latest = runCatching { NativeNoteCore.getNote(kbGuid, saved.noteId) }.getOrNull() ?: saved
        val entity = toNoteEntity(latest, existing).copy(
            hasPendingUpload = !flushOk || latest.dirty
        )
        dao.upsertNote(entity)
        return SaveOutcome(note = entity, queuedOffline = !flushOk)
    }

    suspend fun setPinned(docGuid: String, kbGuid: String, pinned: Boolean): NoteEntity {
        ensureSession()
        val existing = dao.getNoteById(docGuid)
        val saved = NativeNoteCore.setNotePinned(kbGuid, docGuid, pinned)
        val entity = toNoteEntity(saved, existing)
        dao.upsertNote(entity)
        return entity
    }

    suspend fun resolveConflict(kbGuid: String, copyNoteId: String, action: String): NoteEntity {
        ensureSession()
        val saved = NativeNoteCore.resolveConflict(kbGuid, copyNoteId, action)
        if (action != "keep_both") {
            dao.deleteNote(copyNoteId)
        }
        val report = runCatching { NativeNoteCore.flushPendingOps() }.getOrNull()
        val conflict = report?.conflictCopies.orEmpty().lastOrNull()
        val includeLegacy = includeLegacyFlag(kbGuid)
        projectKbToRoom(kbGuid, includeLegacy)
        if (conflict != null) {
            throw NativeConflictException(
                originalDocGuid = conflict.originalNoteId,
                copyDocGuid = conflict.copyNoteId,
                copyTitle = conflict.title
            )
        }
        val latestId = saved.noteId
        val latest = runCatching { NativeNoteCore.getNote(kbGuid, latestId) }.getOrNull() ?: saved
        val entity = toNoteEntity(latest, dao.getNoteById(latest.noteId)).copy(
            hasPendingUpload = report == null || report.failed > 0 || latest.dirty
        )
        dao.upsertNote(entity)
        return entity
    }

    suspend fun deleteNote(docGuid: String, kbGuid: String) {
        ensureSession()
        NativeNoteCore.deleteNote(kbGuid, docGuid)
        runCatching { NativeNoteCore.flushPendingOps() }
            .onFailure { Log.w(TAG, "deleteNote flush deferred: ${it.message}") }
        dao.deleteNote(docGuid)
    }

    suspend fun listNotesForExport(kbGuid: String): List<NativeNoteRecord> {
        ensureSession()
        return NativeNoteCore.listNotes(kbGuid, includeDeleted = false)
    }

    suspend fun searchNotes(query: String, kbGuid: String): List<NoteEntity> {
        ensureSession()
        val hits = NativeNoteCore.searchNotes(kbGuid, query, 50)
        return hits.map { hit ->
            val cached = dao.getNoteById(hit.noteId)
            cached ?: NoteEntity(
                docGuid = hit.noteId,
                title = hit.title,
                category = toAndroidCategory(hit.folderPath),
                abstractText = hit.snippet,
                htmlContent = null,
                markdownContent = null,
                created = 0L,
                modified = System.currentTimeMillis(),
                isMarkdown = WizHtmlMarkdownConverter.isMarkdownTitle(hit.title),
                lastSyncedAt = System.currentTimeMillis(),
                kbGuid = hit.kbId.ifBlank { kbGuid }
            )
        }
    }

    suspend fun uploadImageResource(
        docGuid: String,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
        kbGuid: String
    ): ResourceUploadResult {
        val uploaded = withNativeAutoReauth {
            NativeNoteCore.uploadResource(
            kbId = kbGuid,
            noteId = docGuid,
            name = fileName,
            mimeType = mimeType,
            bytes = bytes
        )
        }
        return ResourceUploadResult(
            name = uploaded.name,
            url = "index_files/${uploaded.name}"
        )
    }

    suspend fun getHistoryVersions(docGuid: String, kbGuid: String): List<HistoryVersionDto> {
        ensureSession()
        return NativeNoteCore.listRevisions(kbGuid, docGuid).map { rev ->
            HistoryVersionDto(
                version = rev.version,
                modified = rev.createdAt,
                editor = rev.author,
                revId = rev.revId
            )
        }
    }

    suspend fun logout() {
        runCatching { NativeNoteCore.logout() }
    }

    private suspend fun projectKbToRoom(kbGuid: String, includeLegacy: Int) {
        val folders = NativeNoteCore.listFolders(kbGuid).filter { !it.isDeleted }
        val tags = NativeNoteCore.listTags(kbGuid).filter { !it.isDeleted }
        val notes = NativeNoteCore.listNotes(kbGuid, includeDeleted = false).filter { !it.isDeleted }

        val countsByCategory = notes.groupingBy { toAndroidCategory(it.folderPath) }.eachCount()

        val folderEntities = folders.map { f ->
            val androidPath = toAndroidCategory(f.path)
            FolderEntity(
                path = androidPath,
                noteCount = countsByCategory[androidPath] ?: 0,
                kbGuid = kbGuid
            )
        }
        dao.clearFoldersByKb(kbGuid, includeLegacy)
        if (folderEntities.isNotEmpty()) {
            dao.upsertFolders(folderEntities)
        }

        val tagEntities = tags.map { t ->
            TagEntity(tagGuid = t.tagId, name = t.name, kbGuid = kbGuid)
        }
        dao.clearTagsByKb(kbGuid, includeLegacy)
        if (tagEntities.isNotEmpty()) {
            dao.upsertTags(tagEntities)
        }

        val noteEntities = mutableListOf<NoteEntity>()
        for (rec in notes) {
            val existing = dao.getNoteById(rec.noteId)
            var current = rec
            if (existing?.isStarred == true && !rec.isPinned) {
                current = runCatching { NativeNoteCore.setNotePinned(kbGuid, rec.noteId, true) }.getOrDefault(rec)
            }
            noteEntities.add(toNoteEntity(current, existing))
        }
        val activeIds = noteEntities.map { it.docGuid }.toSet()
        val existingSyncedIds = dao.getSyncedNoteIdsByKb(kbGuid, includeLegacy)
        for (staleId in existingSyncedIds) {
            if (staleId !in activeIds) {
                dao.deleteNote(staleId)
            }
        }
        if (noteEntities.isNotEmpty()) {
            dao.upsertNotes(noteEntities)
        }
    }

    suspend fun createShareLink(
        docGuid: String,
        kbGuid: String,
        password: String? = null,
        expireDays: Int? = null
    ): NativeShareLinkInfo = withNativeAutoReauth {
        NativeNoteCore.createShareLink(
            kbId = kbGuid,
            noteId = docGuid,
            password = password,
            expireDays = expireDays
        )
    }

    suspend fun revokeShareLink(
        docGuid: String,
        kbGuid: String,
        shareId: String? = null
    ) = withNativeAutoReauth {
        NativeNoteCore.revokeShareLink(
            kbId = kbGuid,
            noteId = docGuid,
            shareId = shareId
        )
    }

    suspend fun listTrashedNotes(kbGuid: String): List<NativeNoteRecord> {
        ensureSession()
        return NativeNoteCore.listNotes(kbGuid, includeDeleted = true)
            .filter { it.isDeleted }
            .sortedByDescending { it.updatedAt }
    }

    suspend fun restoreNote(docGuid: String, kbGuid: String) {
        ensureSession()
        NativeNoteCore.restoreNote(kbGuid, docGuid)
        runCatching { NativeNoteCore.flushPendingOps() }
            .onFailure { Log.w(TAG, "restoreNote flush deferred: ${it.message}") }
        projectKbToRoom(kbGuid, includeLegacyFlag(kbGuid))
    }

    suspend fun purgeNote(docGuid: String, kbGuid: String) {
        ensureSession()
        NativeNoteCore.purgeNote(kbGuid, docGuid)
        dao.deleteNote(docGuid)
    }

    suspend fun listPendingOps(kbGuid: String? = null): List<NativePendingOp> {
        ensureSession()
        return NativeNoteCore.listPendingOps(kbGuid)
    }

    suspend fun retryPendingOp(opId: String, kbGuid: String) {
        ensureSession()
        NativeNoteCore.retryPendingOp(opId)
        runCatching { NativeNoteCore.flushPendingOps() }
            .onFailure { Log.w(TAG, "retryPendingOp flush deferred: ${it.message}") }
        projectKbToRoom(kbGuid, includeLegacyFlag(kbGuid))
    }

    suspend fun discardPendingOp(opId: String, kbGuid: String) {
        ensureSession()
        NativeNoteCore.discardPendingOp(opId)
        projectKbToRoom(kbGuid, includeLegacyFlag(kbGuid))
    }

    suspend fun resourceCacheStats(): NativeResourceCacheStats =
        NativeNoteCore.resourceCacheStats()

    suspend fun clearResourceCache() {
        NativeNoteCore.clearResourceCache()
    }

    private fun includeLegacyFlag(kbGuid: String): Int =
        if (kbGuid.isBlank() || kbGuid == sessionStore.kbGuid) 1 else 0

    companion object {
        private const val TAG = "NativeCoreAdapter"

        internal fun toAndroidCategory(corePath: String): String =
            NativeAlignment.toAndroidCategory(corePath)

        internal fun stripTrailingSlashForCore(androidCategory: String): String =
            NativeAlignment.stripTrailingSlashForCore(androidCategory)

        internal fun toCoreFolderPath(parent: String, child: String): String =
            NativeAlignment.toCoreFolderPath(parent, child)

        internal fun toGroupEntity(kb: NativeKb): GroupEntity = GroupEntity(
            kbGuid = kb.kbId,
            name = kb.name,
            kbServer = kb.serverUrl.trim().trimEnd('/'),
            bizName = "",
            note = "",
            userGroup = kb.roleLevel,
            isOwner = !kb.isReadOnly && kb.roleLevel <= 0,
            isEncrypted = false
        )

        internal fun toNoteEntity(rec: NativeNoteRecord, existing: NoteEntity?): NoteEntity {
            val isMd = rec.format.equals("md", ignoreCase = true) ||
                WizHtmlMarkdownConverter.isMarkdownTitle(rec.title)
            val hasBody = rec.body.isNotEmpty()
            val normalizedMd = if (isMd && hasBody) {
                WizHtmlMarkdownConverter.normalizeMarkdownSource(rec.body)
            } else {
                null
            }
            val mdContent = when {
                normalizedMd != null -> normalizedMd
                isMd -> existing?.markdownContent?.let(WizHtmlMarkdownConverter::normalizeMarkdownSource)
                else -> null
            }
            val htmlContent = when {
                !isMd && hasBody -> rec.body
                normalizedMd != null -> WizHtmlMarkdownConverter.wrapMarkdownAsWizHtml(rec.title, normalizedMd)
                else -> existing?.htmlContent
            }
            val abstractSource = normalizedMd ?: if (hasBody) rec.body else ""
            val abstractText = if (abstractSource.isNotEmpty()) {
                abstractSource.replace(Regex("[#>*`\\-\\n\\r]+"), " ").trim().take(120)
            } else {
                existing?.abstractText.orEmpty()
            }
            return NoteEntity(
                docGuid = rec.noteId,
                title = rec.title,
                category = toAndroidCategory(rec.folderPath),
                abstractText = abstractText,
                htmlContent = htmlContent,
                markdownContent = mdContent,
                created = if (rec.createdAt > 0L) rec.createdAt else (existing?.created ?: rec.updatedAt),
                modified = if (rec.updatedAt > 0L) rec.updatedAt else (existing?.modified ?: 0L),
                isMarkdown = isMd,
                lastSyncedAt = System.currentTimeMillis(),
                serverDataModified = rec.remoteVersion,
                hasPendingUpload = rec.dirty,
                isLocalOnly = rec.remoteVersion == 0L && rec.dirty,
                isStarred = rec.isPinned,
                tags = rec.tagIds.joinToString("*"),
                attachmentCount = existing?.attachmentCount ?: 0,
                kbGuid = rec.kbId
            )
        }
    }
}
