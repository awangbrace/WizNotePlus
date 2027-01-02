package com.awangbrace.wiznote.data.repository

import com.awangbrace.wiznote.data.api.AttachmentDto
import com.awangbrace.wiznote.data.api.CreateCategoryRequest
import com.awangbrace.wiznote.data.api.CreateTagRequest
import com.awangbrace.wiznote.data.api.HistoryVersionDto
import com.awangbrace.wiznote.data.api.CreateNoteRequest
import com.awangbrace.wiznote.data.api.LoginRequest
import com.awangbrace.wiznote.data.api.LoginResult
import com.awangbrace.wiznote.data.api.NoteConflictException
import com.awangbrace.wiznote.data.api.NoteDownloadEnvelope
import com.awangbrace.wiznote.data.api.NoteDownloadResult
import com.awangbrace.wiznote.data.api.NoteInfoDto
import com.awangbrace.wiznote.data.api.RenameCategoryRequest
import com.awangbrace.wiznote.data.api.ResourceUploadResult
import com.awangbrace.wiznote.data.api.SaveNoteRequest
import com.awangbrace.wiznote.data.api.WizApiException
import com.awangbrace.wiznote.data.api.WizHttpClientFactory
import com.awangbrace.wiznote.data.api.WizResponse
import com.awangbrace.wiznote.data.local.FolderEntity
import com.awangbrace.wiznote.data.local.GroupEntity
import com.awangbrace.wiznote.data.local.TagEntity
import com.awangbrace.wiznote.data.local.NoteEntity
import com.awangbrace.wiznote.data.local.SessionStore
import com.awangbrace.wiznote.data.local.WizDao
import com.awangbrace.wiznote.data.nativecore.NativeAlignment
import com.awangbrace.wiznote.data.nativecore.NativeCoreRepositoryAdapter
import com.awangbrace.wiznote.data.nativecore.NativeNoteRecord
import com.awangbrace.wiznote.data.nativecore.NativePendingOp
import com.awangbrace.wiznote.data.nativecore.NativeRemoteNoteBody
import com.awangbrace.wiznote.data.nativecore.NativeResourceCacheStats
import com.awangbrace.wiznote.data.nativecore.NativeShareLinkInfo
import com.awangbrace.wiznote.domain.ClippedArticle
import com.awangbrace.wiznote.domain.KbMarkdownZip
import com.awangbrace.wiznote.domain.KbZipNote
import com.awangbrace.wiznote.domain.WebArticleClipper
import com.awangbrace.wiznote.domain.WizHtmlMarkdownConverter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

data class SharedImagePayload(
    val fileName: String,
    val mimeType: String,
    val bytes: ByteArray
)

data class SaveOutcome(
    val note: NoteEntity,
    val queuedOffline: Boolean
)

class WizRepository(
    private val sessionStore: SessionStore,
    private val httpFactory: WizHttpClientFactory,
    private val dao: WizDao
) {
    private val groupKbServerCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val nativeAdapter = NativeCoreRepositoryAdapter(sessionStore, dao)

    private fun effectiveKbGuid(kbGuid: String?): String =
        kbGuid?.takeIf { it.isNotBlank() } ?: sessionStore.kbGuid

    private fun includeLegacyFlag(kbGuid: String): Int =
        if (kbGuid.isBlank() || kbGuid == sessionStore.kbGuid) 1 else 0

    private suspend fun resolveKbBase(kbGuid: String): String {
        if (sessionStore.forcePrivateServerUrl || kbGuid.isBlank() || kbGuid == sessionStore.kbGuid) {
            return sessionStore.effectiveKbBaseUrl
        }
        val cached = groupKbServerCache[kbGuid]?.takeIf { it.isNotBlank() }
        if (cached != null) return cached
        val group = dao.getGroups().firstOrNull { it.kbGuid == kbGuid }
        val resolved = group?.kbServer?.trim()?.trimEnd('/')?.takeIf { it.isNotBlank() }
        if (resolved != null) {
            groupKbServerCache[kbGuid] = resolved
            return resolved
        }
        return sessionStore.effectiveKbBaseUrl
    }

    fun observeGroups(): Flow<List<GroupEntity>> = dao.observeGroups()

    fun observeFolders(kbGuid: String? = null): Flow<List<FolderEntity>> {
        val target = effectiveKbGuid(kbGuid)
        return if (kbGuid == null) dao.observeFolders() else dao.observeFoldersByKb(target, includeLegacyFlag(target))
    }

    fun observeAllNotes(kbGuid: String? = null): Flow<List<NoteEntity>> {
        val target = effectiveKbGuid(kbGuid)
        return if (kbGuid == null) dao.observeAllNotes() else dao.observeAllNotesByKb(target, includeLegacyFlag(target))
    }

    fun observeNotesByCategory(category: String, kbGuid: String? = null): Flow<List<NoteEntity>> {
        val target = effectiveKbGuid(kbGuid)
        return if (kbGuid == null) dao.observeNotesByCategory(category) else dao.observeNotesByCategoryAndKb(target, includeLegacyFlag(target), category)
    }

    fun observePendingCount(): Flow<Int> = dao.observePendingCount()

    fun observeTags(kbGuid: String? = null): Flow<List<TagEntity>> {
        val target = effectiveKbGuid(kbGuid)
        return if (kbGuid == null) dao.observeTags() else dao.observeTagsByKb(target, includeLegacyFlag(target))
    }

    fun observeStarredNotes(kbGuid: String? = null): Flow<List<NoteEntity>> {
        val target = effectiveKbGuid(kbGuid)
        return if (kbGuid == null) dao.observeStarredNotes() else dao.observeStarredNotesByKb(target, includeLegacyFlag(target))
    }

    fun observeNotesByTag(tagGuid: String, kbGuid: String? = null): Flow<List<NoteEntity>> {
        val target = effectiveKbGuid(kbGuid)
        return if (kbGuid == null) dao.observeNotesByTag(tagGuid) else dao.observeNotesByTagAndKb(target, includeLegacyFlag(target), tagGuid)
    }

    suspend fun syncGroups(): List<GroupEntity> = withContext(Dispatchers.IO) {
        if (nativeAdapter.isAvailable) {
            val nativeGroups = runCatching { nativeAdapter.syncGroups() }.getOrNull()
            if (nativeGroups != null) {
                groupKbServerCache.clear()
                nativeGroups.forEach { g ->
                    if (g.kbServer.isNotBlank()) groupKbServerCache[g.kbGuid] = g.kbServer
                }
                return@withContext nativeGroups
            }
        }
        val url = "${sessionStore.serverUrl}/as/user/groups?kbType=group"
        val dtos = runCatching {
            withAutoReauth { httpFactory.getApiService().getGroups(url) }
        }.getOrNull()
        if (dtos == null) {
            val cached = dao.getGroups()
            cached.forEach { g ->
                val server = g.kbServer.trim().trimEnd('/')
                if (server.isNotBlank()) groupKbServerCache[g.kbGuid] = server
            }
            return@withContext cached
        }
        val entities = dtos
            .filter { it.kbGuid.isNotBlank() && it.name.isNotBlank() }
            .map { dto ->
                GroupEntity(
                    kbGuid = dto.kbGuid,
                    name = dto.name,
                    kbServer = dto.kbServer.orEmpty().trim().trimEnd('/'),
                    bizName = dto.bizName.orEmpty(),
                    note = dto.note.orEmpty(),
                    userGroup = dto.userGroup,
                    isOwner = dto.isOwner,
                    isEncrypted = dto.isEncrypted
                )
            }
        groupKbServerCache.clear()
        entities.forEach { g ->
            if (g.kbServer.isNotBlank()) groupKbServerCache[g.kbGuid] = g.kbServer
        }
        dao.clearGroups()
        if (entities.isNotEmpty()) {
            dao.upsertGroups(entities)
        }
        entities
    }

    suspend fun toggleStar(docGuid: String, starred: Boolean) = withContext(Dispatchers.IO) {
        val existing = dao.getNoteById(docGuid)
        val kbGuid = effectiveKbGuid(existing?.kbGuid)
        if (nativeAdapter.isAvailable && kbGuid.isNotBlank()) {
            nativeAdapter.setPinned(docGuid, kbGuid, starred)
        } else {
            dao.setNoteStarred(docGuid, starred)
        }
    }

    suspend fun resolveNativeConflict(kbGuid: String, copyNoteId: String, action: String): NoteEntity =
        withContext(Dispatchers.IO) {
            nativeAdapter.resolveConflict(kbGuid, copyNoteId, action)
        }

    suspend fun exportKbZip(targetKbGuid: String?, destDir: File): File = withContext(Dispatchers.IO) {
        val kbGuid = effectiveKbGuid(targetKbGuid)
        val includeLegacy = includeLegacyFlag(kbGuid)
        val zipNotes = if (nativeAdapter.isAvailable && kbGuid.isNotBlank()) {
            nativeAdapter.listNotesForExport(kbGuid)
                .filter { !it.isDeleted }
                .map { rec ->
                    val markdown = rec.format.equals("md", ignoreCase = true)
                    KbZipNote(
                        folderPath = rec.folderPath,
                        title = rec.title,
                        noteId = rec.noteId,
                        markdown = markdown,
                        body = rec.body
                    )
                }
        } else {
            dao.listNotesByKb(kbGuid, includeLegacy).map { note ->
                val body = if (note.isMarkdown) {
                    note.markdownContent ?: note.htmlContent.orEmpty()
                } else {
                    note.htmlContent.orEmpty()
                }
                KbZipNote(
                    folderPath = note.category,
                    title = note.title,
                    noteId = note.docGuid,
                    markdown = note.isMarkdown,
                    body = body
                )
            }
        }
        val manifest = buildString {
            append("{\n  \"kbGuid\": \"")
            append(kbGuid.replace("\"", ""))
            append("\",\n  \"noteCount\": ")
            append(zipNotes.size)
            append("\n}\n")
        }
        destDir.mkdirs()
        val out = File(destDir, "wiznote-export-$kbGuid.zip")
        KbMarkdownZip.write(out, zipNotes, manifest)
        out
    }

    suspend fun login(
        serverUrl: String,
        userId: String,
        password: String,
        trustSelfSigned: Boolean,
        forcePrivateServerUrl: Boolean,
        customCaPem: String?
    ): LoginResult = withContext(Dispatchers.IO) {
        if (nativeAdapter.isAvailable) {
            httpFactory.invalidate()
            return@withContext nativeAdapter.login(
                serverUrl = serverUrl,
                userId = userId,
                password = password,
                trustSelfSigned = trustSelfSigned,
                forcePrivateServerUrl = forcePrivateServerUrl,
                customCaPem = customCaPem
            )
        }
        sessionStore.serverUrl = serverUrl
        sessionStore.trustSelfSigned = trustSelfSigned
        sessionStore.forcePrivateServerUrl = forcePrivateServerUrl
        if (customCaPem != null) {
            sessionStore.customCaPem = customCaPem
        }
        httpFactory.invalidate()

        val url = "${sessionStore.serverUrl}/as/user/login"
        val response = httpFactory.getApiService().login(url, LoginRequest(userId.trim(), password))
        val result = unwrap(response)

        sessionStore.userId = userId.trim()
        sessionStore.password = password
        sessionStore.token = result.token
        sessionStore.kbGuid = result.kbGuid
        sessionStore.kbServerUrl = result.kbServer
        sessionStore.displayName = result.user?.displayName ?: userId.trim()
        result
    }

    private suspend fun <T> withAutoReauth(block: suspend () -> WizResponse<T>): T {
        val first = block()
        if (first.returnCode == 301 &&
            sessionStore.userId.isNotBlank() &&
            sessionStore.password.isNotBlank()
        ) {
            reloginSilent()
            return unwrap(block())
        }
        return unwrap(first)
    }

    private suspend fun <T> withAutoReauthNullable(block: suspend () -> WizResponse<T>): T? {
        val first = block()
        if (first.returnCode == 301 &&
            sessionStore.userId.isNotBlank() &&
            sessionStore.password.isNotBlank()
        ) {
            reloginSilent()
            val retry = block()
            ensureSuccess(retry.returnCode, retry.externCode, retry.returnMessage)
            return retry.result
        }
        ensureSuccess(first.returnCode, first.externCode, first.returnMessage)
        return first.result
    }

    private suspend fun withAutoReauthDownload(block: suspend () -> NoteDownloadEnvelope): NoteDownloadResult {
        val first = block()
        val env = if (first.returnCode == 301 &&
            sessionStore.userId.isNotBlank() &&
            sessionStore.password.isNotBlank()
        ) {
            reloginSilent()
            block()
        } else {
            first
        }
        ensureSuccess(env.returnCode, env.externCode, env.returnMessage)
        return env.toDownloadResult()
    }

    private suspend fun reloginSilent() {
        val url = "${sessionStore.serverUrl}/as/user/login"
        val response = httpFactory.getApiService().login(
            url,
            LoginRequest(sessionStore.userId, sessionStore.password)
        )
        val result = unwrap(response)
        sessionStore.token = result.token
        sessionStore.kbGuid = result.kbGuid
        sessionStore.kbServerUrl = result.kbServer
    }

    /**
     * Flushes all locally queued offline edits/creations to wizserver.
     * Returns the count of successfully synced pending notes.
     */
    suspend fun flushPendingUploads(): Int = withContext(Dispatchers.IO) {
        if (nativeAdapter.isAvailable) {
            return@withContext nativeAdapter.flushPendingUploads(effectiveKbGuid(null))
        }
        val pending = dao.getPendingNotes()
        if (pending.isEmpty()) return@withContext 0

        var uploaded = 0

        for (item in pending) {
            val kbGuid = effectiveKbGuid(item.kbGuid)
            val kbBase = resolveKbBase(kbGuid)
            val normalizedCategory = WizAccountTransferManager.normalizeCategory(item.category)
            val html = item.htmlContent ?: if (item.isMarkdown) {
                WizHtmlMarkdownConverter.wrapMarkdownAsWizHtml(item.title, item.markdownContent.orEmpty())
            } else {
                ""
            }
            val result = runCatching {
                if (item.isLocalOnly) {
                    val created = withAutoReauth {
                        httpFactory.getApiService().createNote(
                            url = "$kbBase/ks/note/create/$kbGuid",
                            request = CreateNoteRequest(
                                kbGuid = kbGuid,
                                title = item.title,
                                category = normalizedCategory,
                                html = html
                            )
                        )
                    }
                    dao.deleteNote(item.docGuid)
                    val remoteMod = created.dataModified.takeIf { it > 0 }
                        ?: created.modified.takeIf { it > 0 }
                        ?: System.currentTimeMillis()
                    dao.upsertNote(
                        item.copy(
                            docGuid = created.docGuid,
                            category = created.category.ifBlank { normalizedCategory },
                            modified = remoteMod,
                            serverDataModified = remoteMod,
                            hasPendingUpload = false,
                            isLocalOnly = false,
                            lastSyncedAt = System.currentTimeMillis()
                        )
                    )
                } else {
                    val resourceNames = extractResourceNames(
                        if (item.isMarkdown) (item.markdownContent ?: html) else html
                    )
                    val saved = withAutoReauthNullable {
                        httpFactory.getApiService().saveNote(
                            url = "$kbBase/ks/note/save/$kbGuid/${item.docGuid}",
                            request = SaveNoteRequest(
                                kbGuid = kbGuid,
                                docGuid = item.docGuid,
                                title = item.title,
                                category = normalizedCategory,
                                html = html,
                                resources = resourceNames
                            )
                        )
                    }
                    val remoteMod = saved?.dataModified?.takeIf { it > 0 }
                        ?: saved?.modified?.takeIf { it > 0 }
                        ?: System.currentTimeMillis()
                    dao.upsertNote(
                        item.copy(
                            modified = remoteMod,
                            serverDataModified = remoteMod,
                            hasPendingUpload = false,
                            lastSyncedAt = System.currentTimeMillis()
                        )
                    )
                }
            }
            if (result.isSuccess) uploaded++
        }
        uploaded
    }

    /**
     * Smart incremental sync:
     * 1. Flushes any offline pending edits first.
     * 2. If a specific folder is selected, only refreshes that folder subtree instead of all folders.
     * 3. Preserves cached HTML/Markdown when remote modified timestamp hasn't changed, and never
     *    clobbers notes that still have local pending edits.
     */
    suspend fun syncFoldersAndNotes(
        selectedCategory: String? = null,
        targetKbGuid: String? = null
    ): Int =
        withContext(Dispatchers.IO) {
            if (nativeAdapter.isAvailable) {
                return@withContext nativeAdapter.syncFoldersAndNotes(effectiveKbGuid(targetKbGuid))
            }
            val flushed = runCatching { flushPendingUploads() }.getOrDefault(0)

            val kbGuid = effectiveKbGuid(targetKbGuid)
            val kbBase = resolveKbBase(kbGuid)
            val includeLegacy = includeLegacyFlag(kbGuid)

            runCatching {
                val remoteTags = withAutoReauth {
                    httpFactory.getApiService().getTags("$kbBase/ks/tag/all/$kbGuid")
                }
                if (remoteTags.isNotEmpty()) {
                    dao.clearTagsByKb(kbGuid, includeLegacy)
                    dao.upsertTags(remoteTags.map { TagEntity(tagGuid = it.tagGuid, name = it.name, kbGuid = kbGuid) })
                }
            }

            val rawFolders = withAutoReauth {
                httpFactory.getApiService().getCategories("$kbBase/ks/category/all/$kbGuid")
            }

            val folders = rawFolders.distinct().sorted()
            val targetFolders = if (selectedCategory != null) {
                folders.filter { it == selectedCategory || it.startsWith(selectedCategory) }
                    .ifEmpty { listOf(selectedCategory) }
            } else {
                folders
            }

            val updatedCounts = mutableMapOf<String, Int>()
            for (path in targetFolders) {
                val notes = runCatching { fetchAllCategoryNotes(kbBase, kbGuid, path) }
                    .getOrDefault(emptyList())
                cacheNoteSummaries(notes, kbGuid)
                updatedCounts[path] = notes.size
            }

            if (selectedCategory == null) {
                val folderEntities = folders.map { path ->
                    FolderEntity(path = path, noteCount = updatedCounts[path] ?: 0, kbGuid = kbGuid)
                }
                dao.clearFoldersByKb(kbGuid, includeLegacy)
                dao.upsertFolders(folderEntities)
            } else {
                val existingToUpdate = updatedCounts.map { (path, count) ->
                    FolderEntity(path = path, noteCount = count, kbGuid = kbGuid)
                }
                if (existingToUpdate.isNotEmpty()) {
                    dao.upsertFolders(existingToUpdate)
                }
            }
            flushed
        }

    private suspend fun fetchAllCategoryNotes(
        kbBase: String,
        kbGuid: String,
        category: String
    ): List<NoteInfoDto> {
        val all = mutableListOf<NoteInfoDto>()
        var start = 0
        val pageSize = 100
        while (true) {
            val page = withAutoReauth {
                httpFactory.getApiService().getCategoryNotes(
                    url = "$kbBase/ks/note/list/category/$kbGuid",
                    category = category,
                    withAbstract = true,
                    start = start,
                    count = pageSize
                )
            }
            all.addAll(page)
            if (page.size < pageSize) break
            start += pageSize
        }
        return all
    }

    private suspend fun cacheNoteSummaries(dtos: List<NoteInfoDto>, kbGuid: String = sessionStore.kbGuid) {
        val now = System.currentTimeMillis()
        val entities = mutableListOf<NoteEntity>()
        for (dto in dtos) {
            val existing = dao.getNoteById(dto.docGuid)
            // Never overwrite unsynced local offline edits
            if (existing?.hasPendingUpload == true) continue

            val remoteMod = dto.dataModified.takeIf { it > 0 } ?: dto.modified
            val cacheStillFresh = existing != null && existing.serverDataModified >= remoteMod && existing.htmlContent != null

            entities.add(
                NoteEntity(
                    docGuid = dto.docGuid,
                    title = dto.title,
                    category = dto.category,
                    abstractText = dto.abstractText.orEmpty(),
                    htmlContent = if (cacheStillFresh) existing?.htmlContent else existing?.htmlContent,
                    markdownContent = if (cacheStillFresh) existing?.markdownContent else existing?.markdownContent,
                    created = dto.created,
                    modified = dto.modified,
                    isMarkdown = WizHtmlMarkdownConverter.isMarkdownTitle(dto.title),
                    lastSyncedAt = now,
                    serverDataModified = if (cacheStillFresh) existing!!.serverDataModified else existing?.serverDataModified ?: 0L,
                    hasPendingUpload = false,
                    isLocalOnly = false,
                    isStarred = existing?.isStarred ?: false,
                    tags = dto.tags.orEmpty(),
                    attachmentCount = dto.attachmentCount,
                    kbGuid = kbGuid
                )
            )
        }
        if (entities.isNotEmpty()) {
            dao.upsertNotes(entities)
        }
    }

    suspend fun createFolder(parent: String, child: String, targetKbGuid: String? = null) = withContext(Dispatchers.IO) {
        val kbGuid = effectiveKbGuid(targetKbGuid)
        if (nativeAdapter.isAvailable) {
            nativeAdapter.createFolder(parent, child, kbGuid)
            return@withContext
        }
        val kbBase = resolveKbBase(kbGuid)
        val normalizedParent = if (parent.endsWith("/")) parent else "$parent/"
        withAutoReauthNullable {
            httpFactory.getApiService().createCategory(
                url = "$kbBase/ks/category/create/$kbGuid",
                request = CreateCategoryRequest(parent = normalizedParent, child = child.trim())
            )
        }
        syncFoldersAndNotes(null, kbGuid)
    }

    suspend fun renameFolder(oldCategory: String, newName: String, targetKbGuid: String? = null) = withContext(Dispatchers.IO) {
        val kbGuid = effectiveKbGuid(targetKbGuid)
        if (nativeAdapter.isAvailable) {
            nativeAdapter.renameFolder(oldCategory, newName, kbGuid)
            return@withContext
        }
        val kbBase = resolveKbBase(kbGuid)
        val trimmedOld = oldCategory.trim('/')
        val parentPath = trimmedOld.substringBeforeLast('/', "")
        val newCategory = if (parentPath.isBlank()) {
            "/${newName.trim()}/"
        } else {
            "/$parentPath/${newName.trim()}/"
        }
        withAutoReauthNullable {
            httpFactory.getApiService().renameCategory(
                url = "$kbBase/ks/category/rename/$kbGuid",
                request = RenameCategoryRequest(oldCategory = oldCategory, newCategory = newCategory)
            )
        }
        syncFoldersAndNotes(null, kbGuid)
    }

    suspend fun deleteFolder(category: String, targetKbGuid: String? = null) = withContext(Dispatchers.IO) {
        if (!NativeAlignment.canDeleteFolder(category)) {
            throw IllegalArgumentException("不能删除根目录")
        }
        val kbGuid = effectiveKbGuid(targetKbGuid)
        if (nativeAdapter.isAvailable) {
            nativeAdapter.deleteFolder(category, kbGuid)
            return@withContext
        }
        val kbBase = resolveKbBase(kbGuid)
        withAutoReauthNullable {
            httpFactory.getApiService().deleteCategory(
                url = "$kbBase/ks/category/delete/$kbGuid",
                category = NativeAlignment.toAndroidCategory(category)
            )
        }
        syncFoldersAndNotes(null, kbGuid)
    }

    suspend fun createTag(name: String, targetKbGuid: String? = null) = withContext(Dispatchers.IO) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("标签名不能为空")
        val kbGuid = effectiveKbGuid(targetKbGuid)
        if (nativeAdapter.isAvailable) {
            nativeAdapter.createTag(trimmed, kbGuid)
            return@withContext
        }
        val kbBase = resolveKbBase(kbGuid)
        withAutoReauth {
            httpFactory.getApiService().createTag(
                url = "$kbBase/ks/tag/create/$kbGuid",
                request = CreateTagRequest(name = trimmed)
            )
        }
        syncFoldersAndNotes(null, kbGuid)
    }

    suspend fun deleteTag(tagGuid: String, targetKbGuid: String? = null) = withContext(Dispatchers.IO) {
        val kbGuid = effectiveKbGuid(targetKbGuid)
        if (nativeAdapter.isAvailable) {
            nativeAdapter.deleteTag(tagGuid, kbGuid)
            return@withContext
        }
        val kbBase = resolveKbBase(kbGuid)
        withAutoReauthNullable {
            httpFactory.getApiService().deleteTag("$kbBase/ks/tag/delete/$kbGuid/$tagGuid")
        }
        syncFoldersAndNotes(null, kbGuid)
    }

    suspend fun convertLegacyToMarkdownCopy(docGuid: String, targetKbGuid: String? = null): SaveOutcome =
        withContext(Dispatchers.IO) {
            val existing = dao.getNoteById(docGuid) ?: throw IllegalArgumentException("笔记不存在")
            if (!NativeAlignment.shouldOfferLegacyConvert(existing.isMarkdown)) {
                throw IllegalArgumentException("这篇已经是 Markdown")
            }
            val kbGuid = effectiveKbGuid(targetKbGuid ?: existing.kbGuid)
            if (nativeAdapter.isAvailable) {
                return@withContext nativeAdapter.convertLegacyToMarkdownCopy(docGuid, kbGuid)
            }
            val html = existing.htmlContent.orEmpty()
            val markdown = WizHtmlMarkdownConverter.extractMarkdownFromWizHtml(html).ifBlank { html }
            createNote(
                title = NativeAlignment.markdownCopyTitle(existing.title),
                category = existing.category,
                bodyText = markdown,
                asMarkdown = true,
                targetKbGuid = kbGuid
            )
        }

    suspend fun loadNoteDetail(
        docGuid: String,
        forceRefresh: Boolean = true,
        targetKbGuid: String? = null
    ): NoteEntity =
        withContext(Dispatchers.IO) {
            val cached = dao.getNoteById(docGuid)
            if (nativeAdapter.isAvailable) {
                val kbGuid = effectiveKbGuid(targetKbGuid ?: cached?.kbGuid)
                if (cached?.hasPendingUpload == true || (!forceRefresh && cached?.htmlContent != null)) {
                    return@withContext cached
                }
                return@withContext nativeAdapter.loadNoteDetail(docGuid, kbGuid)
            }
            if (cached?.hasPendingUpload == true || (!forceRefresh && cached?.htmlContent != null)) {
                return@withContext cached
            }

            val kbGuid = effectiveKbGuid(targetKbGuid ?: cached?.kbGuid)
            val kbBase = resolveKbBase(kbGuid)
            val downloaded = withAutoReauthDownload {
                httpFactory.getApiService().downloadNote(
                    url = "$kbBase/ks/note/download/$kbGuid/$docGuid",
                    downloadInfo = 1,
                    downloadData = 1
                )
            }

            val info = downloaded.info
            val title = info?.title?.ifBlank { null } ?: cached?.title ?: "Untitled"
            var html = downloaded.html.orEmpty()

            if (html.isBlank()) {
                html = runCatching {
                    httpFactory.getApiService()
                        .viewNoteHtml("$kbBase/ks/note/view/$kbGuid/$docGuid/")
                        .string()
                }.getOrDefault("")
            }

            val isMd = WizHtmlMarkdownConverter.isMarkdownTitle(title)
            val md = if (isMd) WizHtmlMarkdownConverter.extractMarkdownFromWizHtml(html) else null
            val remoteMod = info?.dataModified?.takeIf { it > 0 }
                ?: info?.modified?.takeIf { it > 0 }
                ?: cached?.modified
                ?: System.currentTimeMillis()

            val entity = NoteEntity(
                docGuid = docGuid,
                title = title,
                category = info?.category?.ifBlank { null } ?: cached?.category ?: "/My Notes/",
                abstractText = info?.abstractText ?: cached?.abstractText.orEmpty(),
                htmlContent = html,
                markdownContent = md,
                created = info?.created?.takeIf { it > 0 } ?: cached?.created ?: System.currentTimeMillis(),
                modified = info?.modified?.takeIf { it > 0 } ?: remoteMod,
                isMarkdown = isMd,
                lastSyncedAt = System.currentTimeMillis(),
                serverDataModified = remoteMod,
                hasPendingUpload = false,
                isLocalOnly = false,
                isStarred = cached?.isStarred ?: false,
                tags = info?.tags ?: cached?.tags.orEmpty(),
                attachmentCount = info?.attachmentCount ?: cached?.attachmentCount ?: 0,
                kbGuid = kbGuid
            )
            dao.upsertNote(entity)
            entity
        }

    suspend fun createNote(
        title: String,
        category: String,
        bodyText: String,
        asMarkdown: Boolean,
        targetKbGuid: String? = null
    ): SaveOutcome = withContext(Dispatchers.IO) {
        val kbGuid = effectiveKbGuid(targetKbGuid)
        if (nativeAdapter.isAvailable && asMarkdown) {
            return@withContext nativeAdapter.createMarkdownNote(title, category, bodyText, kbGuid)
        }
        val kbBase = resolveKbBase(kbGuid)
        val normalizedCategory = WizAccountTransferManager.normalizeCategory(category)
        val finalTitle = if (asMarkdown && !WizHtmlMarkdownConverter.isMarkdownTitle(title)) {
            "${title.trim()}.md"
        } else {
            title.trim()
        }
        val html = if (asMarkdown) {
            WizHtmlMarkdownConverter.wrapMarkdownAsWizHtml(finalTitle, bodyText)
        } else {
            bodyText
        }
        val now = System.currentTimeMillis()

        try {
            val created = withAutoReauth {
                httpFactory.getApiService().createNote(
                    url = "$kbBase/ks/note/create/$kbGuid",
                    request = CreateNoteRequest(
                        kbGuid = kbGuid,
                        title = finalTitle,
                        category = normalizedCategory,
                        html = html
                    )
                )
            }

            val remoteMod = created.dataModified.takeIf { it > 0 }
                ?: created.modified.takeIf { it > 0 }
                ?: now
            val entity = NoteEntity(
                docGuid = created.docGuid,
                title = created.title.ifBlank { finalTitle },
                category = created.category.ifBlank { normalizedCategory },
                abstractText = bodyText.take(160),
                htmlContent = html,
                markdownContent = if (asMarkdown) bodyText else null,
                created = created.created.takeIf { it > 0 } ?: now,
                modified = remoteMod,
                isMarkdown = asMarkdown,
                lastSyncedAt = now,
                serverDataModified = remoteMod,
                hasPendingUpload = false,
                isLocalOnly = false,
                kbGuid = kbGuid
            )
            dao.upsertNote(entity)
            SaveOutcome(entity, queuedOffline = false)
        } catch (io: IOException) {
            // Queue locally when offline
            val localId = "local_${UUID.randomUUID()}"
            val entity = NoteEntity(
                docGuid = localId,
                title = finalTitle,
                category = normalizedCategory,
                abstractText = bodyText.take(160),
                htmlContent = html,
                markdownContent = if (asMarkdown) bodyText else null,
                created = now,
                modified = now,
                isMarkdown = asMarkdown,
                lastSyncedAt = 0L,
                serverDataModified = 0L,
                hasPendingUpload = true,
                isLocalOnly = true,
                kbGuid = kbGuid
            )
            dao.upsertNote(entity)
            SaveOutcome(entity, queuedOffline = true)
        }
    }

    /**
     * Saves a note with server conflict detection (`dataModified` check) and offline queue fallback.
     */
    suspend fun saveNote(
        docGuid: String,
        title: String,
        category: String,
        content: String,
        isMarkdown: Boolean,
        forceOverwrite: Boolean = false,
        targetKbGuid: String? = null
    ): SaveOutcome = withContext(Dispatchers.IO) {
        val normalizedCategory = WizAccountTransferManager.normalizeCategory(category)
        val existing = dao.getNoteById(docGuid)
        val kbGuid = effectiveKbGuid(targetKbGuid ?: existing?.kbGuid)
        if (nativeAdapter.isAvailable && isMarkdown) {
            return@withContext nativeAdapter.saveMarkdownNote(docGuid, title, normalizedCategory, content, kbGuid)
        }
        val kbBase = resolveKbBase(kbGuid)
        val html = if (isMarkdown) {
            WizHtmlMarkdownConverter.wrapMarkdownAsWizHtml(title, content)
        } else {
            content
        }
        val now = System.currentTimeMillis()

        // If this note was created offline and hasn't been assigned a server docGuid yet, create it now
        if (existing?.isLocalOnly == true) {
            val createdOutcome = createNote(title, normalizedCategory, content, isMarkdown, kbGuid)
            if (!createdOutcome.queuedOffline) {
                dao.deleteNote(docGuid)
            }
            return@withContext createdOutcome
        }

        try {
            // Conflict detection: compare server dataModified against our last-loaded timestamp
            if (!forceOverwrite && existing != null && existing.serverDataModified > 0L) {
                val remoteInfo = runCatching {
                    withAutoReauthNullable {
                        httpFactory.getApiService().getNoteInfo("$kbBase/ks/note/info/$kbGuid/$docGuid")
                    }
                }.getOrNull()
                val remoteMod = remoteInfo?.dataModified?.takeIf { it > 0 }
                    ?: remoteInfo?.modified?.takeIf { it > 0 }
                    ?: 0L
                if (remoteMod > existing.serverDataModified + 1_000L) {
                    throw NoteConflictException(
                        docGuid = docGuid,
                        remoteModified = remoteMod,
                        localBaseModified = existing.serverDataModified
                    )
                }
            }

            val resourceNames = extractResourceNames(content)
            val saved = withAutoReauthNullable {
                httpFactory.getApiService().saveNote(
                    url = "$kbBase/ks/note/save/$kbGuid/$docGuid",
                    request = SaveNoteRequest(
                        kbGuid = kbGuid,
                        docGuid = docGuid,
                        title = title,
                        category = normalizedCategory,
                        html = html,
                        resources = resourceNames
                    )
                )
            }

            val remoteMod = saved?.dataModified?.takeIf { it > 0 }
                ?: saved?.modified?.takeIf { it > 0 }
                ?: now
            val entity = NoteEntity(
                docGuid = docGuid,
                title = saved?.title?.ifBlank { null } ?: title,
                category = saved?.category?.ifBlank { null } ?: normalizedCategory,
                abstractText = content.take(160),
                htmlContent = html,
                markdownContent = if (isMarkdown) content else null,
                created = existing?.created ?: now,
                modified = remoteMod,
                isMarkdown = isMarkdown,
                lastSyncedAt = now,
                serverDataModified = remoteMod,
                hasPendingUpload = false,
                isLocalOnly = false,
                kbGuid = kbGuid
            )
            dao.upsertNote(entity)
            SaveOutcome(entity, queuedOffline = false)
        } catch (conflict: NoteConflictException) {
            throw conflict
        } catch (io: IOException) {
            val queued = (existing ?: NoteEntity(
                docGuid = docGuid,
                title = title,
                category = normalizedCategory,
                abstractText = content.take(160),
                htmlContent = html,
                markdownContent = if (isMarkdown) content else null,
                created = now,
                modified = now,
                isMarkdown = isMarkdown,
                lastSyncedAt = 0L,
                kbGuid = kbGuid
            )).copy(
                title = title,
                category = normalizedCategory,
                abstractText = content.take(160),
                htmlContent = html,
                markdownContent = if (isMarkdown) content else null,
                modified = now,
                isMarkdown = isMarkdown,
                hasPendingUpload = true
            )
            dao.upsertNote(queued)
            SaveOutcome(queued, queuedOffline = true)
        }
    }

    suspend fun moveNote(docGuid: String, targetCategory: String): SaveOutcome =
        withContext(Dispatchers.IO) {
            val full = loadNoteDetail(docGuid, forceRefresh = false)
            val content = if (full.isMarkdown) {
                full.markdownContent ?: WizHtmlMarkdownConverter.extractMarkdownFromWizHtml(full.htmlContent.orEmpty())
            } else {
                full.htmlContent.orEmpty()
            }
            saveNote(
                docGuid = full.docGuid,
                title = full.title,
                category = WizAccountTransferManager.normalizeCategory(targetCategory),
                content = content,
                isMarkdown = full.isMarkdown,
                forceOverwrite = true
            )
        }

    /**
     * Quick-capture a shared text/link/image payload from Android Share Intent.
     */
    private val publicClipperClient: OkHttpClient by lazy {
        val cookieStore = java.util.concurrent.ConcurrentHashMap<String, List<Cookie>>()
        OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .cookieJar(object : CookieJar {
                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                    cookieStore[url.host] = cookies
                }
                override fun loadForRequest(url: HttpUrl): List<Cookie> {
                    return cookieStore[url.host].orEmpty()
                }
            })
            .build()
    }

    suspend fun clipWebArticle(
        url: String,
        fallbackHtmlProvider: (suspend () -> String?)? = null
    ): ClippedArticle = withContext(Dispatchers.IO) {
        val firstAttempt = runCatching {
            WebArticleClipper.clipUrl(url, publicClipperClient)
        }
        if (firstAttempt.isSuccess) {
            return@withContext firstAttempt.getOrThrow()
        }
        if (fallbackHtmlProvider != null) {
            val renderedHtml = runCatching { fallbackHtmlProvider() }.getOrNull()
            if (!renderedHtml.isNullOrBlank()) {
                return@withContext WebArticleClipper.parseHtmlToMarkdown(url, renderedHtml)
            }
        }
        throw firstAttempt.exceptionOrNull() ?: IllegalStateException("网页正文抓取失败")
    }

    suspend fun clipUrlIntoExistingNote(
        docGuid: String,
        url: String,
        fallbackHtmlProvider: (suspend () -> String?)? = null
    ): SaveOutcome = withContext(Dispatchers.IO) {
        val existing = dao.getNoteById(docGuid)
            ?: throw IllegalStateException("当前笔记不存在")
        val clipped = clipWebArticle(url, fallbackHtmlProvider)
        var workingBody = clipped.markdown
        val timestamp = System.currentTimeMillis()
        clipped.remoteImageUrls.distinct().take(40).forEachIndexed { idx, imgUrl ->
            val downloaded = WebArticleClipper.downloadImageForClipping(imgUrl, url, publicClipperClient)
            if (downloaded != null) {
                val (mime, bytes) = downloaded
                val ext = WebArticleClipper.inferExtensionFromMimeOrUrl(mime, imgUrl)
                val fileName = "clip_${timestamp}_$idx.$ext"
                val res = runCatching {
                    uploadImageResource(docGuid, fileName, mime, bytes)
                }.getOrNull()
                if (res != null) {
                    val resName = res.name.ifBlank { fileName }
                    workingBody = workingBody.replace(imgUrl, "index_files/$resName")
                }
            }
        }
        val newTitle = clipped.title.replace("/", "_").take(80).let {
            if (it.endsWith(".md", true)) it else "$it.md"
        }
        saveNote(
            docGuid = docGuid,
            title = newTitle,
            category = existing.category,
            content = workingBody,
            isMarkdown = true,
            forceOverwrite = true
        )
    }

    suspend fun saveSharedQuickNote(
        title: String,
        category: String,
        markdownBody: String,
        images: List<SharedImagePayload>,
        remoteImageUrls: List<String> = emptyList(),
        sourcePageUrl: String? = null,
        localizeRemoteImages: Boolean = true
    ): SaveOutcome = withContext(Dispatchers.IO) {
        val initial = createNote(title, category, markdownBody, asMarkdown = true)
        val shouldLocalize = localizeRemoteImages && remoteImageUrls.isNotEmpty()
        if ((images.isEmpty() && !shouldLocalize) || initial.queuedOffline) {
            return@withContext initial
        }

        var workingBody = markdownBody
        if (shouldLocalize) {
            val timestamp = System.currentTimeMillis()
            remoteImageUrls.distinct().take(40).forEachIndexed { idx, imgUrl ->
                val downloaded = WebArticleClipper.downloadImageForClipping(imgUrl, sourcePageUrl, publicClipperClient)
                if (downloaded != null) {
                    val (mime, bytes) = downloaded
                    val ext = WebArticleClipper.inferExtensionFromMimeOrUrl(mime, imgUrl)
                    val fileName = "clip_${timestamp}_$idx.$ext"
                    val res = runCatching {
                        uploadImageResource(initial.note.docGuid, fileName, mime, bytes)
                    }.getOrNull()
                    if (res != null) {
                        val resName = res.name.ifBlank { fileName }
                        workingBody = workingBody.replace(imgUrl, "index_files/$resName")
                    }
                }
            }
        }

        val appended = StringBuilder(workingBody)
        for (img in images) {
            val res = runCatching {
                uploadImageResource(initial.note.docGuid, img.fileName, img.mimeType, img.bytes)
            }.getOrNull()
            if (res != null) {
                val resName = res.name.ifBlank { img.fileName }
                if (appended.isNotEmpty() && !appended.endsWith("\n")) appended.append("\n")
                appended.append("\n![](index_files/").append(resName).append(")\n")
            }
        }
        saveNote(
            docGuid = initial.note.docGuid,
            title = initial.note.title,
            category = initial.note.category,
            content = appended.toString(),
            isMarkdown = true,
            forceOverwrite = true
        )
    }

    suspend fun deleteNote(docGuid: String) = withContext(Dispatchers.IO) {
        val existing = dao.getNoteById(docGuid)
        if (nativeAdapter.isAvailable) {
            nativeAdapter.deleteNote(docGuid, effectiveKbGuid(existing?.kbGuid))
            return@withContext
        }
        if (existing?.isLocalOnly != true) {
            val kbGuid = effectiveKbGuid(existing?.kbGuid)
            val kbBase = resolveKbBase(kbGuid)
            withAutoReauthNullable {
                httpFactory.getApiService().deleteNote("$kbBase/ks/note/delete/$kbGuid/$docGuid/")
            }
        }
        dao.deleteNote(docGuid)
    }

    suspend fun uploadImageResource(
        docGuid: String,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
        targetKbGuid: String? = null
    ): ResourceUploadResult = withContext(Dispatchers.IO) {
        val existing = dao.getNoteById(docGuid)
        val kbGuid = effectiveKbGuid(targetKbGuid ?: existing?.kbGuid)
        if (nativeAdapter.isAvailable) {
            return@withContext nativeAdapter.uploadImageResource(docGuid, fileName, mimeType, bytes, kbGuid)
        }
        val kbBase = resolveKbBase(kbGuid)
        val kbPart = kbGuid.toRequestBody("text/plain".toMediaTypeOrNull())
        val docPart = docGuid.toRequestBody("text/plain".toMediaTypeOrNull())
        val fileBody = bytes.toRequestBody(mimeType.toMediaTypeOrNull())
        val filePart = MultipartBody.Part.createFormData("data", fileName, fileBody)

        withAutoReauth {
            httpFactory.getApiService().uploadResource(
                url = "$kbBase/ks/resource/upload/$kbGuid/$docGuid",
                kbGuid = kbPart,
                docGuid = docPart,
                data = filePart
            )
        }
    }

    suspend fun searchNotes(query: String, targetKbGuid: String? = null): List<NoteEntity> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val kbGuid = effectiveKbGuid(targetKbGuid)
        if (nativeAdapter.isAvailable) {
            val nativeHits = runCatching { nativeAdapter.searchNotes(query, kbGuid) }.getOrNull()
            if (!nativeHits.isNullOrEmpty()) {
                return@withContext nativeHits
            }
        }
        val kbBase = resolveKbBase(kbGuid)

        val remote = runCatching {
            withAutoReauth {
                httpFactory.getApiService().searchNotes(
                    url = "$kbBase/ks/note/search/$kbGuid",
                    query = query
                )
            }
        }.getOrNull()

        if (!remote.isNullOrEmpty()) {
            cacheNoteSummaries(remote, kbGuid)
            remote.map { dto ->
                NoteEntity(
                    docGuid = dto.docGuid,
                    title = dto.title,
                    category = dto.category,
                    abstractText = dto.abstractText.orEmpty(),
                    htmlContent = null,
                    markdownContent = null,
                    created = dto.created,
                    modified = dto.modified,
                    isMarkdown = WizHtmlMarkdownConverter.isMarkdownTitle(dto.title),
                    lastSyncedAt = System.currentTimeMillis(),
                    kbGuid = kbGuid
                )
            }
        } else {
            dao.searchLocalNotesByKb(kbGuid, includeLegacyFlag(kbGuid), query)
        }
    }

    fun noteViewBaseUrl(docGuid: String, targetKbGuid: String? = null): String {
        val kbGuid = effectiveKbGuid(targetKbGuid)
        val kbBase = if (sessionStore.forcePrivateServerUrl || kbGuid.isBlank() || kbGuid == sessionStore.kbGuid) {
            sessionStore.effectiveKbBaseUrl
        } else {
            groupKbServerCache[kbGuid]?.takeIf { it.isNotBlank() } ?: sessionStore.effectiveKbBaseUrl
        }
        return "$kbBase/ks/note/view/$kbGuid/$docGuid/"
    }

    suspend fun getNoteAttachments(docGuid: String, targetKbGuid: String? = null): List<AttachmentDto> = withContext(Dispatchers.IO) {
        val existing = dao.getNoteById(docGuid)
        val kbGuid = effectiveKbGuid(targetKbGuid ?: existing?.kbGuid)
        val kbBase = resolveKbBase(kbGuid)
        runCatching {
            withAutoReauth {
                httpFactory.getApiService().getNoteAttachments("$kbBase/ks/note/attachments/$kbGuid/$docGuid")
            }
        }.getOrDefault(emptyList())
    }

    suspend fun downloadAttachmentToFile(docGuid: String, att: AttachmentDto, cacheDir: File, targetKbGuid: String? = null): File =
        withContext(Dispatchers.IO) {
            val existing = dao.getNoteById(docGuid)
            val kbGuid = effectiveKbGuid(targetKbGuid ?: existing?.kbGuid)
            val safeName = att.name.ifBlank { "${att.attGuid}.bin" }.replace("/", "_")
            val attDir = File(cacheDir, "attachments").apply { mkdirs() }
            val outFile = File(attDir, safeName)
            if (nativeAdapter.isAvailable && att.name.isNotBlank()) {
                val bytes = runCatching {
                    nativeAdapter.downloadResourceBytes(docGuid, att.name, kbGuid)
                }.getOrNull()
                if (bytes != null && bytes.isNotEmpty()) {
                    outFile.writeBytes(bytes)
                    return@withContext outFile
                }
            }
            val kbBase = resolveKbBase(kbGuid)
            val body = httpFactory.getApiService().downloadObject(
                url = "$kbBase/ks/object/download/$kbGuid/$docGuid",
                objType = "attachment",
                objId = att.attGuid
            )
            body.byteStream().use { input ->
                outFile.outputStream().use { output -> input.copyTo(output) }
            }
            outFile
        }

    suspend fun getHistoryVersions(docGuid: String, targetKbGuid: String? = null): List<HistoryVersionDto> = withContext(Dispatchers.IO) {
        val existing = dao.getNoteById(docGuid)
        val kbGuid = effectiveKbGuid(targetKbGuid ?: existing?.kbGuid)
        if (nativeAdapter.isAvailable) {
            return@withContext runCatching { nativeAdapter.getHistoryVersions(docGuid, kbGuid) }.getOrDefault(emptyList())
        }
        val kbBase = resolveKbBase(kbGuid)
        runCatching {
            withAutoReauth {
                httpFactory.getApiService().getHistoryList(
                    url = "$kbBase/ks/history/list/$kbGuid/$docGuid",
                    objType = "document",
                    objGuid = docGuid
                )
            }
        }.getOrDefault(emptyList())
    }

    suspend fun fetchRevision(docGuid: String, revId: String, targetKbGuid: String? = null): NativeRemoteNoteBody =
        withContext(Dispatchers.IO) {
            val existing = dao.getNoteById(docGuid)
            val kbGuid = effectiveKbGuid(targetKbGuid ?: existing?.kbGuid)
            if (nativeAdapter.isAvailable) {
                return@withContext nativeAdapter.fetchRevisionBody(docGuid, revId, kbGuid)
            }
            val kbBase = resolveKbBase(kbGuid)
            val downloaded = withAutoReauthDownload {
                httpFactory.getApiService().downloadNote(
                    url = "$kbBase/ks/note/version/download/$kbGuid/$docGuid/$revId",
                    downloadInfo = 1,
                    downloadData = 1
                )
            }
            val info = downloaded.info
            val title = info?.title.orEmpty()
            val html = downloaded.html.orEmpty()
            val isMd = WizHtmlMarkdownConverter.isMarkdownTitle(title)
            val body = if (isMd) {
                WizHtmlMarkdownConverter.extractMarkdownFromWizHtml(html).ifBlank { html }
            } else {
                html
            }
            NativeRemoteNoteBody(
                kbId = kbGuid,
                noteId = docGuid,
                title = title,
                folderPath = info?.category ?: existing?.category ?: "/",
                format = if (isMd) "md" else "html_legacy",
                body = body,
                remoteVersion = info?.dataModified ?: 0L,
                updatedAt = info?.modified ?: 0L
            )
        }

    suspend fun createShareLink(
        docGuid: String,
        targetKbGuid: String? = null,
        password: String? = null,
        expireDays: Int? = null
    ): NativeShareLinkInfo = withContext(Dispatchers.IO) {
        val existing = dao.getNoteById(docGuid)
        val kbGuid = effectiveKbGuid(targetKbGuid ?: existing?.kbGuid)
        if (nativeAdapter.isAvailable) {
            return@withContext nativeAdapter.createShareLink(docGuid, kbGuid, password, expireDays)
        }
        val base = sessionStore.serverUrl.trim().trimEnd('/')
        val webUrl = "$base/wapp/pages/view/share/create?kbGuid=$kbGuid&docGuid=$docGuid"
        NativeShareLinkInfo(
            kbId = kbGuid,
            noteId = docGuid,
            shareId = null,
            shareUrl = webUrl,
            password = password?.trim()?.takeIf { it.isNotEmpty() },
            expireDays = expireDays?.takeIf { it > 0 },
            fallbackWebUrl = webUrl
        )
    }

    suspend fun revokeShareLink(
        docGuid: String,
        targetKbGuid: String? = null,
        shareId: String? = null
    ) = withContext(Dispatchers.IO) {
        val existing = dao.getNoteById(docGuid)
        val kbGuid = effectiveKbGuid(targetKbGuid ?: existing?.kbGuid)
        if (nativeAdapter.isAvailable) {
            nativeAdapter.revokeShareLink(docGuid, kbGuid, shareId)
        } else {
            throw IllegalStateException("共享外链撤销需要共享内核（libnote_core_jni）")
        }
    }

    suspend fun listTrashedNotes(targetKbGuid: String? = null): List<NativeNoteRecord> = withContext(Dispatchers.IO) {
        val kbGuid = effectiveKbGuid(targetKbGuid)
        if (!nativeAdapter.isAvailable) return@withContext emptyList()
        nativeAdapter.listTrashedNotes(kbGuid)
    }

    suspend fun restoreTrashedNote(docGuid: String, targetKbGuid: String? = null) = withContext(Dispatchers.IO) {
        val kbGuid = effectiveKbGuid(targetKbGuid)
        if (!nativeAdapter.isAvailable) {
            throw IllegalStateException("回收站恢复需要共享内核（libnote_core_jni）")
        }
        nativeAdapter.restoreNote(docGuid, kbGuid)
    }

    suspend fun purgeTrashedNote(docGuid: String, targetKbGuid: String? = null) = withContext(Dispatchers.IO) {
        val kbGuid = effectiveKbGuid(targetKbGuid)
        if (!nativeAdapter.isAvailable) {
            dao.deleteNote(docGuid)
            return@withContext
        }
        nativeAdapter.purgeNote(docGuid, kbGuid)
    }

    suspend fun listPendingOps(targetKbGuid: String? = null): List<NativePendingOp> = withContext(Dispatchers.IO) {
        if (!nativeAdapter.isAvailable) return@withContext emptyList()
        nativeAdapter.listPendingOps(targetKbGuid?.takeIf { it.isNotBlank() })
    }

    suspend fun retryPendingOp(opId: String, targetKbGuid: String? = null) = withContext(Dispatchers.IO) {
        if (!nativeAdapter.isAvailable) return@withContext
        nativeAdapter.retryPendingOp(opId, effectiveKbGuid(targetKbGuid))
    }

    suspend fun discardPendingOp(opId: String, targetKbGuid: String? = null) = withContext(Dispatchers.IO) {
        if (!nativeAdapter.isAvailable) return@withContext
        nativeAdapter.discardPendingOp(opId, effectiveKbGuid(targetKbGuid))
    }

    suspend fun fetchImageBytes(url: String): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url(url).get().build()
            httpFactory.getOkHttpClient().newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.bytes() else null
            }
        }.getOrNull()
    }

    suspend fun clearLocalCache() = withContext(Dispatchers.IO) {
        groupKbServerCache.clear()
        if (nativeAdapter.isAvailable) {
            nativeAdapter.logout()
        }
        dao.clearNotes()
        dao.clearFolders()
        dao.clearTags()
        dao.clearGroups()
    }

    suspend fun getResourceCacheStats(): NativeResourceCacheStats = withContext(Dispatchers.IO) {
        if (!nativeAdapter.isAvailable) return@withContext NativeResourceCacheStats()
        runCatching { nativeAdapter.resourceCacheStats() }.getOrDefault(NativeResourceCacheStats())
    }

    suspend fun clearResourceCache() = withContext(Dispatchers.IO) {
        if (nativeAdapter.isAvailable) {
            nativeAdapter.clearResourceCache()
        }
    }

    suspend fun getCachedNoteCount(): Int = withContext(Dispatchers.IO) {
        dao.countNotes()
    }

    private fun ensureSuccess(returnCode: Int, externCode: String?, returnMessage: String?) {
        if (returnCode != 200) {
            throw WizApiException(
                returnCode = returnCode,
                externCode = externCode,
                message = returnMessage ?: "WizServer error ($returnCode)"
            )
        }
    }

    private fun <T> unwrap(response: WizResponse<T>): T {
        ensureSuccess(response.returnCode, response.externCode, response.returnMessage)
        return response.result
            ?: throw WizApiException(response.returnCode, response.externCode, "Empty server response")
    }

    companion object {
        private val RESOURCE_REF_REGEX = Regex("""index_files/([^\s)"'<>\\]+)""")

        /**
         * Extracts distinct bare resource filenames referenced via `index_files/<name>`
         * so `PUT /ks/note/save` reports them to `wizserver` and they are included in
         * the `.ziw` package downloaded by desktop clients.
         */
        fun extractResourceNames(content: String): List<String> {
            return RESOURCE_REF_REGEX.findAll(content)
                .map { it.groupValues[1].trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .toList()
        }
    }
}
