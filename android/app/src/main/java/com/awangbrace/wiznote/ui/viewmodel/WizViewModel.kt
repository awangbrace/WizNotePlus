package com.awangbrace.wiznote.ui.viewmodel

import com.awangbrace.wiznote.domain.WebArticleClipper
import com.awangbrace.wiznote.domain.WizHtmlMarkdownConverter

import android.content.Context
import android.net.Uri
import com.awangbrace.wiznote.ui.util.WebViewHtmlFetcher
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.awangbrace.wiznote.data.api.AttachmentDto
import com.awangbrace.wiznote.data.api.HistoryVersionDto
import com.awangbrace.wiznote.data.api.NoteConflictException
import com.awangbrace.wiznote.data.nativecore.NativeConflictException
import com.awangbrace.wiznote.data.api.WizHttpClientFactory
import com.awangbrace.wiznote.data.local.FolderEntity
import com.awangbrace.wiznote.data.local.GroupEntity
import com.awangbrace.wiznote.data.local.TagEntity
import com.awangbrace.wiznote.data.nativecore.NativeAlignment
import com.awangbrace.wiznote.data.local.NoteEntity
import com.awangbrace.wiznote.data.local.SavedAccount
import com.awangbrace.wiznote.data.local.SessionStore
import com.awangbrace.wiznote.data.repository.SharedImagePayload
import com.awangbrace.wiznote.data.repository.WizAccountTransferManager
import com.awangbrace.wiznote.data.nativecore.NativeNoteRecord
import com.awangbrace.wiznote.data.nativecore.NativePendingOp
import com.awangbrace.wiznote.data.nativecore.NativeShareLinkInfo
import com.awangbrace.wiznote.data.repository.WizRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import java.io.File
import kotlinx.coroutines.launch

enum class ScreenRoute { LOGIN, HOME, EDITOR, SETTINGS }

sealed interface NoteFilter {
    data object All : NoteFilter
    data object Starred : NoteFilter
    data class Category(val path: String) : NoteFilter
    data class Tag(val tagGuid: String, val name: String) : NoteFilter
}

enum class NoteSortOrder(val label: String) {
    MODIFIED_DESC("按修改时间（新→旧）"),
    MODIFIED_ASC("按修改时间（旧→新）"),
    CREATED_DESC("按创建时间（新→旧）"),
    TITLE_ASC("按标题（A→Z）")
}

data class PendingShareDraft(
    val suggestedTitle: String,
    val textBody: String,
    val imageUris: List<Uri> = emptyList(),
    val detectedUrl: String? = WebArticleClipper.extractFirstUrl(textBody),
    val originalTextBody: String = textBody,
    val isClipping: Boolean = false,
    val clippedRemoteImages: List<String> = emptyList(),
    val clipStatus: String? = null,
    val clipError: String? = null
)

data class PendingConflict(
    val docGuid: String,
    val title: String,
    val category: String,
    val content: String,
    val isMarkdown: Boolean,
    val remoteModified: Long,
    val nativeCopyId: String? = null,
    val nativeCopyTitle: String? = null
)

data class WizUiState(
    val route: ScreenRoute = ScreenRoute.LOGIN,
    val isLoading: Boolean = false,
    val isSyncing: Boolean = false,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
    val selectedCategory: String? = null,
    val sortOrder: NoteSortOrder = NoteSortOrder.MODIFIED_DESC,
    val searchQuery: String = "",
    val searchResults: List<NoteEntity>? = null,
    val activeNote: NoteEntity? = null,
    val cachedNoteCount: Int = 0,
    val pendingShareDraft: PendingShareDraft? = null,
    val activeConflict: PendingConflict? = null,
    val activeFilter: NoteFilter = NoteFilter.All,
    val activeAttachments: List<AttachmentDto> = emptyList(),
    val activeHistory: List<HistoryVersionDto> = emptyList(),
    val shortcutOpenNewNote: Boolean = false,
    val shortcutOpenSearch: Boolean = false,
    val activeKbGuid: String = "",
    val activeGroupName: String? = null,
    val activeGroupReadOnly: Boolean = false,
    val activeShareLink: NativeShareLinkInfo? = null,
    val isShareLoading: Boolean = false,
    val shareError: String? = null,
    val trashedNotes: List<NativeNoteRecord> = emptyList(),
    val isTrashLoading: Boolean = false,
    val pendingOps: List<NativePendingOp> = emptyList(),
    val isPendingOpsLoading: Boolean = false,
    val activeBacklinks: List<NoteEntity> = emptyList(),
    val resourceCacheFileCount: Long = 0L,
    val resourceCacheBytes: Long = 0L,
    val revisionPreviewTitle: String? = null,
    val revisionPreview: String? = null,
    val isRevisionLoading: Boolean = false,
    val editorEpoch: Int = 0
)

@OptIn(ExperimentalCoroutinesApi::class)
class WizViewModel(
    val sessionStore: SessionStore,
    val httpFactory: WizHttpClientFactory,
    private val repository: WizRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        WizUiState(
            route = if (sessionStore.isLoggedIn) ScreenRoute.HOME else ScreenRoute.LOGIN,
            activeKbGuid = sessionStore.kbGuid
        )
    )
    val uiState: StateFlow<WizUiState> = _uiState.asStateFlow()

    private val activeKbGuidFlow = MutableStateFlow(sessionStore.kbGuid)
    private val selectedCategoryFlow = MutableStateFlow<String?>(null)
    private val activeFilterFlow = MutableStateFlow<NoteFilter>(NoteFilter.All)
    private val sortOrderFlow = MutableStateFlow(NoteSortOrder.MODIFIED_DESC)

    val groups: StateFlow<List<GroupEntity>> = repository.observeGroups()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val folders: StateFlow<List<FolderEntity>> = activeKbGuidFlow
        .flatMapLatest { kb -> repository.observeFolders(kb) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val tags: StateFlow<List<TagEntity>> = activeKbGuidFlow
        .flatMapLatest { kb -> repository.observeTags(kb) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val pendingUploadCount: StateFlow<Int> = repository.observePendingCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val notes: StateFlow<List<NoteEntity>> = combine(
        combine(activeKbGuidFlow, activeFilterFlow) { kb, filter -> kb to filter }
            .flatMapLatest { (kb, filter) ->
                when (filter) {
                    is NoteFilter.All -> repository.observeAllNotes(kb)
                    is NoteFilter.Starred -> repository.observeStarredNotes(kb)
                    is NoteFilter.Category -> repository.observeNotesByCategory(filter.path, kb)
                    is NoteFilter.Tag -> repository.observeNotesByTag(filter.tagGuid, kb)
                }
            },
        sortOrderFlow
    ) { list, sort ->
        val comparator = when (sort) {
            NoteSortOrder.MODIFIED_DESC -> compareByDescending<NoteEntity> { it.isStarred }.thenByDescending { it.modified }
            NoteSortOrder.MODIFIED_ASC -> compareByDescending<NoteEntity> { it.isStarred }.thenBy { it.modified }
            NoteSortOrder.CREATED_DESC -> compareByDescending<NoteEntity> { it.isStarred }.thenByDescending { it.created }
            NoteSortOrder.TITLE_ASC -> compareByDescending<NoteEntity> { it.isStarred }.thenBy { it.title.lowercase() }
        }
        list.sortedWith(comparator)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        if (sessionStore.isLoggedIn) {
            syncAll(full = true)
        }
    }

    fun clearBanner() {
        _uiState.update { it.copy(errorMessage = null, statusMessage = null) }
    }

    fun setSortOrder(order: NoteSortOrder) {
        sortOrderFlow.value = order
        _uiState.update { it.copy(sortOrder = order) }
    }

    fun receiveShareDraft(draft: PendingShareDraft, context: Context? = null) {
        val url = draft.detectedUrl ?: WebArticleClipper.extractFirstUrl(draft.textBody)
        val normalized = draft.copy(
            detectedUrl = url,
            originalTextBody = draft.textBody,
            isClipping = url != null
        )
        _uiState.update {
            it.copy(
                route = if (sessionStore.isLoggedIn) ScreenRoute.HOME else it.route,
                pendingShareDraft = normalized
            )
        }
        if (url != null) {
            clipPendingShareUrl(url, context)
        }
    }

    fun clipPendingShareUrl(url: String, context: Context? = null) {
        viewModelScope.launch {
            _uiState.update { state ->
                val cur = state.pendingShareDraft ?: return@update state
                state.copy(pendingShareDraft = cur.copy(isClipping = true, clipError = null, clipStatus = "正在抓取网页/微信正文..."))
            }
            val fallback: (suspend () -> String?)? = context?.let { ctx ->
                { WebViewHtmlFetcher.fetchRenderedHtml(ctx, url) }
            }
            runCatching {
                repository.clipWebArticle(url, fallback)
            }.onSuccess { clipped ->
                _uiState.update { state ->
                    val cur = state.pendingShareDraft ?: return@update state
                    val safeTitle = clipped.title.replace("/", "_").take(80).let {
                        if (it.endsWith(".md", true)) it else "$it.md"
                    }
                    state.copy(
                        pendingShareDraft = cur.copy(
                            suggestedTitle = safeTitle,
                            textBody = clipped.markdown,
                            isClipping = false,
                            clippedRemoteImages = clipped.remoteImageUrls,
                            clipStatus = "已抓取正文（检测到 ${clipped.remoteImageUrls.size} 张图片）",
                            clipError = null
                        )
                    )
                }
            }.onFailure { err ->
                _uiState.update { state ->
                    val cur = state.pendingShareDraft ?: return@update state
                    state.copy(
                        pendingShareDraft = cur.copy(
                            isClipping = false,
                            clipStatus = null,
                            clipError = err.message ?: "正文抓取失败，已保留原链接"
                        )
                    )
                }
            }
        }
    }

    fun clipUrlIntoActiveNote(url: String, context: Context) {
        val note = _uiState.value.activeNote ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, statusMessage = "正在抓取网页/微信正文并本地化图片...") }
            runCatching {
                repository.clipUrlIntoExistingNote(note.docGuid, url) {
                    WebViewHtmlFetcher.fetchRenderedHtml(context, url)
                }
            }.onSuccess { outcome ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        activeNote = outcome.note,
                        statusMessage = "已抓取正文并本地化图片"
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = "正文抓取失败: ${err.message}"
                    )
                }
            }
        }
    }

    fun restoreRawShareText() {
        _uiState.update { state ->
            val cur = state.pendingShareDraft ?: return@update state
            state.copy(
                pendingShareDraft = cur.copy(
                    textBody = cur.originalTextBody,
                    clippedRemoteImages = emptyList(),
                    clipStatus = "已切换回原始分享文本",
                    clipError = null
                )
            )
        }
    }

    fun dismissShareDraft() {
        _uiState.update { it.copy(pendingShareDraft = null) }
    }

    fun saveSharedQuickNote(
        title: String,
        category: String,
        markdownBody: String,
        images: List<SharedImagePayload>,
        remoteImageUrls: List<String> = emptyList(),
        sourcePageUrl: String? = null,
        localizeRemoteImages: Boolean = true,
        openAfterSave: Boolean = true
    ) {
        viewModelScope.launch {
            val savingMsg = if (localizeRemoteImages && remoteImageUrls.isNotEmpty()) {
                "正在保存笔记并本地化 ${remoteImageUrls.size} 张图片..."
            } else {
                null
            }
            _uiState.update { it.copy(isLoading = true, errorMessage = null, statusMessage = savingMsg, pendingShareDraft = null) }
            runCatching {
                repository.saveSharedQuickNote(
                    title = title,
                    category = category,
                    markdownBody = markdownBody,
                    images = images,
                    remoteImageUrls = remoteImageUrls,
                    sourcePageUrl = sourcePageUrl,
                    localizeRemoteImages = localizeRemoteImages
                )
            }.onSuccess { outcome ->
                val msg = when {
                    outcome.queuedOffline -> "已离线暂存速记，联网后自动同步"
                    localizeRemoteImages && remoteImageUrls.isNotEmpty() -> "已剪藏正文并本地化图片到 $category"
                    else -> "速记已保存到 $category"
                }
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        activeNote = if (openAfterSave) outcome.note else it.activeNote,
                        route = if (openAfterSave) ScreenRoute.EDITOR else ScreenRoute.HOME,
                        statusMessage = msg
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isLoading = false, errorMessage = "速记保存失败: ${err.message}")
                }
            }
        }
    }

    fun login(
        serverUrl: String,
        userId: String,
        password: String,
        trustSelfSigned: Boolean,
        forcePrivateServerUrl: Boolean,
        customCaPem: String?
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            runCatching {
                repository.login(
                    serverUrl = serverUrl,
                    userId = userId,
                    password = password,
                    trustSelfSigned = trustSelfSigned,
                    forcePrivateServerUrl = forcePrivateServerUrl,
                    customCaPem = customCaPem
                )
            }.onSuccess {
                sessionStore.saveOrUpdateCurrentAccount()
                val personalKb = sessionStore.kbGuid
                activeKbGuidFlow.value = personalKb
                selectedCategoryFlow.value = null
                activeFilterFlow.value = NoteFilter.All
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        route = ScreenRoute.HOME,
                        activeKbGuid = personalKb,
                        activeGroupName = null,
                        activeGroupReadOnly = false,
                        selectedCategory = null,
                        activeFilter = NoteFilter.All
                    )
                }
                syncAll(full = true)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = err.message ?: "登录失败，请检查服务器地址、证书配置或账号密码"
                    )
                }
            }
        }
    }

    fun selectPersonalKb() {
        val personalKb = sessionStore.kbGuid
        activeKbGuidFlow.value = personalKb
        selectedCategoryFlow.value = null
        activeFilterFlow.value = NoteFilter.All
        _uiState.update {
            it.copy(
                activeKbGuid = personalKb,
                activeGroupName = null,
                activeGroupReadOnly = false,
                selectedCategory = null,
                activeFilter = NoteFilter.All,
                searchQuery = "",
                searchResults = null
            )
        }
    }

    fun selectGroupKb(group: GroupEntity) {
        activeKbGuidFlow.value = group.kbGuid
        selectedCategoryFlow.value = null
        activeFilterFlow.value = NoteFilter.All
        _uiState.update {
            it.copy(
                activeKbGuid = group.kbGuid,
                activeGroupName = group.name,
                activeGroupReadOnly = group.isReadOnly,
                selectedCategory = null,
                activeFilter = NoteFilter.All,
                searchQuery = "",
                searchResults = null
            )
        }
        syncAll(full = true)
    }

    fun syncAll(full: Boolean = false) {
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncing = true, errorMessage = null) }
            runCatching {
                if (full) {
                    runCatching { repository.syncGroups() }
                }
                val kb = activeKbGuidFlow.value.ifBlank { sessionStore.kbGuid }
                val scopeCategory = if (full) null else selectedCategoryFlow.value
                repository.syncFoldersAndNotes(scopeCategory, kb)
            }.onSuccess { flushedCount ->
                val count = repository.getCachedNoteCount()
                val msg = if (flushedCount > 0) "已同步 $flushedCount 篇离线待上传笔记" else null
                _uiState.update {
                    it.copy(isSyncing = false, cachedNoteCount = count, statusMessage = msg ?: it.statusMessage)
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isSyncing = false, errorMessage = "同步失败: ${err.message}")
                }
            }
        }
    }

    fun selectCategory(category: String?) {
        selectedCategoryFlow.value = category
        val filter = if (category == null) NoteFilter.All else NoteFilter.Category(category)
        activeFilterFlow.value = filter
        _uiState.update {
            it.copy(
                selectedCategory = category,
                activeFilter = filter,
                searchQuery = "",
                searchResults = null
            )
        }
    }

    fun selectStarred() {
        selectedCategoryFlow.value = null
        activeFilterFlow.value = NoteFilter.Starred
        _uiState.update {
            it.copy(
                selectedCategory = null,
                activeFilter = NoteFilter.Starred,
                searchQuery = "",
                searchResults = null
            )
        }
    }

    fun selectTag(tag: TagEntity) {
        selectedCategoryFlow.value = null
        val filter = NoteFilter.Tag(tag.tagGuid, tag.name)
        activeFilterFlow.value = filter
        _uiState.update {
            it.copy(
                selectedCategory = null,
                activeFilter = filter,
                searchQuery = "",
                searchResults = null
            )
        }
    }

    fun toggleStar(note: NoteEntity) {
        viewModelScope.launch {
            val next = !note.isStarred
            runCatching { repository.toggleStar(note.docGuid, next) }
                .onSuccess {
                    _uiState.update { state ->
                        state.copy(
                            activeNote = if (state.activeNote?.docGuid == note.docGuid) {
                                state.activeNote.copy(isStarred = next)
                            } else state.activeNote
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(errorMessage = "星标失败: ${err.message}") }
                }
        }
    }

    fun loadActiveNoteAttachments() {
        val docGuid = _uiState.value.activeNote?.docGuid ?: return
        viewModelScope.launch {
            val list = repository.getNoteAttachments(docGuid)
            _uiState.update { it.copy(activeAttachments = list) }
        }
    }

    fun downloadAttachment(att: AttachmentDto, cacheDir: File, onReady: (File) -> Unit) {
        val docGuid = _uiState.value.activeNote?.docGuid ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            runCatching { repository.downloadAttachmentToFile(docGuid, att, cacheDir) }
                .onSuccess { file ->
                    _uiState.update { it.copy(isLoading = false, statusMessage = "已下载附件: ${file.name}") }
                    onReady(file)
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isLoading = false, errorMessage = "下载附件失败: ${err.message}") }
                }
        }
    }

    fun loadActiveNoteHistory() {
        val docGuid = _uiState.value.activeNote?.docGuid ?: return
        viewModelScope.launch {
            val list = repository.getHistoryVersions(docGuid)
            _uiState.update { it.copy(activeHistory = list) }
        }
    }

    suspend fun fetchImageBytes(url: String): ByteArray? = repository.fetchImageBytes(url)

    fun requestShortcutNewNote() {
        _uiState.update { it.copy(route = ScreenRoute.HOME, shortcutOpenNewNote = true) }
    }

    fun consumeShortcutNewNote() {
        _uiState.update { it.copy(shortcutOpenNewNote = false) }
    }

    fun requestShortcutSearch() {
        _uiState.update { it.copy(route = ScreenRoute.HOME, shortcutOpenSearch = true) }
    }

    fun consumeShortcutSearch() {
        _uiState.update { it.copy(shortcutOpenSearch = false) }
    }

    fun updateSearch(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        if (query.isBlank()) {
            _uiState.update { it.copy(searchResults = null) }
            return
        }
        viewModelScope.launch {
            runCatching { repository.searchNotes(query, activeKbGuidFlow.value) }
                .onSuccess { results -> _uiState.update { it.copy(searchResults = results) } }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = "搜索失败: ${err.message}") } }
        }
    }

    fun createFolder(parent: String, child: String) {
        if (child.isBlank()) return
        if (_uiState.value.activeGroupReadOnly) {
            _uiState.update { it.copy(errorMessage = "当前共享目录为只读权限，无法新建文件夹") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncing = true, errorMessage = null) }
            runCatching { repository.createFolder(parent, child, activeKbGuidFlow.value) }
                .onSuccess {
                    _uiState.update { it.copy(isSyncing = false, statusMessage = "已创建文件夹: $child") }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isSyncing = false, errorMessage = "创建文件夹失败: ${err.message}") }
                }
        }
    }

    fun renameFolder(oldCategory: String, newName: String) {
        if (newName.isBlank()) return
        if (_uiState.value.activeGroupReadOnly) {
            _uiState.update { it.copy(errorMessage = "当前共享目录为只读权限，无法重命名文件夹") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncing = true, errorMessage = null) }
            runCatching { repository.renameFolder(oldCategory, newName, activeKbGuidFlow.value) }
                .onSuccess {
                    if (selectedCategoryFlow.value == oldCategory) {
                        selectedCategoryFlow.value = null
                    }
                    _uiState.update {
                        it.copy(
                            isSyncing = false,
                            selectedCategory = selectedCategoryFlow.value,
                            statusMessage = "目录已重命名为: $newName"
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isSyncing = false, errorMessage = "重命名失败: ${err.message}") }
                }
        }
    }

    fun deleteFolder(category: String) {
        if (_uiState.value.activeGroupReadOnly) {
            _uiState.update { it.copy(errorMessage = "当前共享目录为只读权限，无法删除文件夹") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncing = true, errorMessage = null) }
            runCatching { repository.deleteFolder(category, activeKbGuidFlow.value) }
                .onSuccess {
                    if (selectedCategoryFlow.value == category) {
                        selectedCategoryFlow.value = null
                    }
                    _uiState.update {
                        it.copy(
                            isSyncing = false,
                            selectedCategory = selectedCategoryFlow.value,
                            statusMessage = "已删除目录"
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isSyncing = false, errorMessage = "删除目录失败: ${err.message}") }
                }
        }
    }

    fun createTag(name: String) {
        if (name.isBlank()) return
        if (_uiState.value.activeGroupReadOnly) {
            _uiState.update { it.copy(errorMessage = "当前共享目录为只读权限，无法新建标签") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncing = true, errorMessage = null) }
            runCatching { repository.createTag(name, activeKbGuidFlow.value) }
                .onSuccess {
                    _uiState.update { it.copy(isSyncing = false, statusMessage = "已创建标签: ${name.trim()}") }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isSyncing = false, errorMessage = "创建标签失败: ${err.message}") }
                }
        }
    }

    fun deleteTag(tag: TagEntity) {
        if (_uiState.value.activeGroupReadOnly) {
            _uiState.update { it.copy(errorMessage = "当前共享目录为只读权限，无法删除标签") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncing = true, errorMessage = null) }
            runCatching { repository.deleteTag(tag.tagGuid, tag.kbGuid.ifBlank { activeKbGuidFlow.value }) }
                .onSuccess {
                    val filter = activeFilterFlow.value
                    if (filter is NoteFilter.Tag && filter.tagGuid == tag.tagGuid) {
                        activeFilterFlow.value = NoteFilter.All
                    }
                    _uiState.update {
                        it.copy(
                            isSyncing = false,
                            activeFilter = activeFilterFlow.value,
                            statusMessage = "已删除标签: ${tag.name}"
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isSyncing = false, errorMessage = "删除标签失败: ${err.message}") }
                }
        }
    }

    fun convertActiveNoteToMarkdown() {
        val note = _uiState.value.activeNote ?: return
        if (!NativeAlignment.shouldOfferLegacyConvert(note.isMarkdown)) return
        if (_uiState.value.activeGroupReadOnly) {
            _uiState.update { it.copy(errorMessage = "当前共享目录为只读权限，无法创建副本") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            runCatching { repository.convertLegacyToMarkdownCopy(note.docGuid, note.kbGuid) }
                .onSuccess { outcome ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            activeNote = outcome.note,
                            statusMessage = if (outcome.queuedOffline) {
                                "已离线创建 Markdown 副本，原文未改"
                            } else {
                                "已创建 Markdown 副本，原文未改"
                            }
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isLoading = false, errorMessage = "转换失败: ${err.message}") }
                }
        }
    }

    fun previewHistoryRevision(docGuid: String, item: HistoryVersionDto) {
        val revId = NativeAlignment.revisionLookupId(item.version, item.revId) ?: run {
            _uiState.update { it.copy(errorMessage = "这个历史版本没有可读取的编号") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isRevisionLoading = true, revisionPreview = null, revisionPreviewTitle = null) }
            runCatching { repository.fetchRevision(docGuid, revId, _uiState.value.activeNote?.kbGuid) }
                .onSuccess { body ->
                    _uiState.update {
                        it.copy(
                            isRevisionLoading = false,
                            revisionPreviewTitle = body.title.ifBlank { "版本 $revId" },
                            revisionPreview = body.body
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isRevisionLoading = false, errorMessage = "读取历史版本失败: ${err.message}") }
                }
        }
    }

    fun dismissRevisionPreview() {
        _uiState.update {
            it.copy(revisionPreview = null, revisionPreviewTitle = null, isRevisionLoading = false)
        }
    }

    fun moveNote(docGuid: String, targetCategory: String) {
        if (_uiState.value.activeGroupReadOnly) {
            _uiState.update { it.copy(errorMessage = "当前共享目录为只读权限，无法移动笔记") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            runCatching { repository.moveNote(docGuid, targetCategory) }
                .onSuccess { outcome ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            activeNote = if (it.activeNote?.docGuid == docGuid) outcome.note else it.activeNote,
                            statusMessage = if (outcome.queuedOffline) "已离线标记移动至 $targetCategory" else "已移动到 $targetCategory"
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isLoading = false, errorMessage = "移动失败: ${err.message}") }
                }
        }
    }

    fun openNote(note: NoteEntity) {
        _uiState.update {
            it.copy(
                activeNote = note,
                route = ScreenRoute.EDITOR,
                isLoading = true,
                errorMessage = null,
                activeConflict = null
            )
        }
        viewModelScope.launch {
            runCatching { repository.loadNoteDetail(note.docGuid, forceRefresh = true) }
                .onSuccess { full ->
                    _uiState.update { it.copy(activeNote = full, isLoading = false, editorEpoch = it.editorEpoch + 1) }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = if (note.htmlContent != null) {
                                "离线模式：显示本地缓存 (${err.message})"
                            } else {
                                "加载笔记失败: ${err.message}"
                            }
                        )
                    }
                }
        }
    }

    fun openNoteByGuid(docGuid: String) {
        val cleanGuid = docGuid.trim()
        if (cleanGuid.isEmpty()) return
        _uiState.update {
            it.copy(
                isLoading = true,
                errorMessage = null,
                activeConflict = null
            )
        }
        viewModelScope.launch {
            runCatching { repository.loadNoteDetail(cleanGuid, forceRefresh = true) }
                .onSuccess { full ->
                    _uiState.update {
                        it.copy(
                            activeNote = full,
                            route = ScreenRoute.EDITOR,
                            isLoading = false
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = "打开链接笔记失败: ${err.message}"
                        )
                    }
                }
        }
    }

    fun createNewNote(title: String, category: String, asMarkdown: Boolean) {
        if (_uiState.value.activeGroupReadOnly) {
            _uiState.update { it.copy(errorMessage = "当前共享目录为只读权限，无法新建笔记") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            val initialBody = if (asMarkdown) "# ${title.removeSuffix(".md")}\n\n" else "<p></p>"
            runCatching {
                repository.createNote(
                    title = title.ifBlank { "未命名笔记" },
                    category = category.ifBlank { "/My Notes/" },
                    bodyText = initialBody,
                    asMarkdown = asMarkdown,
                    targetKbGuid = activeKbGuidFlow.value
                )
            }.onSuccess { outcome ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        activeNote = outcome.note,
                        route = ScreenRoute.EDITOR,
                        statusMessage = if (outcome.queuedOffline) "离线新建成功（联网后自动上传）" else "已新建笔记"
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isLoading = false, errorMessage = "新建笔记失败: ${err.message}")
                }
            }
        }
    }

    fun saveActiveNote(
        title: String,
        category: String,
        content: String,
        isMarkdown: Boolean,
        forceOverwrite: Boolean = false
    ) {
        val current = _uiState.value.activeNote ?: return
        if (_uiState.value.activeGroupReadOnly) {
            _uiState.update { it.copy(errorMessage = "当前共享目录为只读权限，无法保存修改") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, activeConflict = null) }
            runCatching {
                repository.saveNote(
                    docGuid = current.docGuid,
                    title = title,
                    category = category,
                    content = content,
                    isMarkdown = isMarkdown,
                    forceOverwrite = forceOverwrite
                )
            }.onSuccess { outcome ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        activeNote = outcome.note,
                        statusMessage = if (outcome.queuedOffline) {
                            "网络不可用：已存入本地待同步队列"
                        } else {
                            "已保存到服务器"
                        }
                    )
                }
            }.onFailure { err ->
                when (err) {
                    is NativeConflictException -> {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                editorEpoch = it.editorEpoch + 1,
                                activeConflict = PendingConflict(
                                    docGuid = err.originalDocGuid,
                                    title = title,
                                    category = category,
                                    content = content,
                                    isMarkdown = isMarkdown,
                                    remoteModified = System.currentTimeMillis(),
                                    nativeCopyId = err.copyDocGuid,
                                    nativeCopyTitle = err.copyTitle
                                )
                            )
                        }
                    }
                    is NoteConflictException -> {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                activeConflict = PendingConflict(
                                    docGuid = current.docGuid,
                                    title = title,
                                    category = category,
                                    content = content,
                                    isMarkdown = isMarkdown,
                                    remoteModified = err.remoteModified
                                )
                            )
                        }
                    }
                    else -> {
                        _uiState.update {
                            it.copy(isLoading = false, errorMessage = "保存失败: ${err.message}")
                        }
                    }
                }
            }
        }
    }

    fun resolveConflictForceOverwrite() {
        val c = _uiState.value.activeConflict ?: return
        if (c.nativeCopyId != null) {
            resolveNativeConflict(c, "keep_local")
            return
        }
        saveActiveNote(c.title, c.category, c.content, c.isMarkdown, forceOverwrite = true)
    }

    fun resolveConflictSaveCopy() {
        val c = _uiState.value.activeConflict ?: return
        if (c.nativeCopyId != null) {
            resolveNativeConflict(c, "keep_both")
            return
        }
        val copyTitle = WizHtmlMarkdownConverter.formatConflictCopyTitle(c.title, c.isMarkdown)
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, activeConflict = null) }
            runCatching {
                repository.createNote(copyTitle, c.category, c.content, c.isMarkdown)
            }.onSuccess { outcome ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        activeNote = outcome.note,
                        editorEpoch = it.editorEpoch + 1,
                        statusMessage = "已另存为冲突副本：$copyTitle"
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isLoading = false, errorMessage = "另存副本失败: ${err.message}") }
            }
        }
    }

    fun resolveConflictReloadServer() {
        val c = _uiState.value.activeConflict
        if (c?.nativeCopyId != null) {
            resolveNativeConflict(c, "keep_remote")
            return
        }
        val current = _uiState.value.activeNote ?: return
        _uiState.update { it.copy(activeConflict = null) }
        openNote(current)
    }

    private fun resolveNativeConflict(conflict: PendingConflict, action: String) {
        val copyId = conflict.nativeCopyId ?: return
        val kbGuid = _uiState.value.activeNote?.kbGuid?.ifBlank { null } ?: _uiState.value.activeKbGuid
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, activeConflict = null) }
            runCatching { repository.resolveNativeConflict(kbGuid, copyId, action) }
                .onSuccess { note ->
                    val message = when (action) {
                        "keep_local" -> "已用本地版本覆盖服务器"
                        "keep_remote" -> "已采用服务器版本"
                        else -> "两份笔记都保留"
                    }
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            activeNote = note,
                            editorEpoch = it.editorEpoch + 1,
                            statusMessage = message
                        )
                    }
                }
                .onFailure { err ->
                    if (err is NativeConflictException) {
                        val note = _uiState.value.activeNote
                        val body = if (note?.isMarkdown == true) {
                            note.markdownContent ?: conflict.content
                        } else {
                            note?.htmlContent ?: conflict.content
                        }
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                editorEpoch = it.editorEpoch + 1,
                                activeConflict = PendingConflict(
                                    docGuid = err.originalDocGuid,
                                    title = note?.title ?: conflict.title,
                                    category = note?.category ?: conflict.category,
                                    content = body,
                                    isMarkdown = note?.isMarkdown ?: conflict.isMarkdown,
                                    remoteModified = System.currentTimeMillis(),
                                    nativeCopyId = err.copyDocGuid,
                                    nativeCopyTitle = err.copyTitle
                                )
                            )
                        }
                    } else {
                        _uiState.update { it.copy(isLoading = false, errorMessage = "处理冲突失败: ${err.message}") }
                    }
                }
        }
    }

    fun exportActiveKb(cacheDir: File, onReady: (File) -> Unit) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            runCatching { repository.exportKbZip(_uiState.value.activeKbGuid, cacheDir) }
                .onSuccess { file ->
                    _uiState.update { it.copy(isLoading = false, statusMessage = "已导出 ${file.name}") }
                    onReady(file)
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isLoading = false, errorMessage = "导出失败: ${err.message}") }
                }
        }
    }

    fun dismissConflict() {
        _uiState.update { it.copy(activeConflict = null) }
    }

    fun deleteActiveNote() {
        val current = _uiState.value.activeNote ?: return
        deleteNoteById(current.docGuid, navigateHome = true)
    }

    fun deleteNoteById(docGuid: String, navigateHome: Boolean = false) {
        if (_uiState.value.activeGroupReadOnly) {
            _uiState.update { it.copy(errorMessage = "当前共享目录为只读权限，无法删除笔记") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            runCatching { repository.deleteNote(docGuid) }
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            activeNote = if (it.activeNote?.docGuid == docGuid) null else it.activeNote,
                            route = if (navigateHome) ScreenRoute.HOME else it.route,
                            statusMessage = "已删除笔记"
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(isLoading = false, errorMessage = "删除失败: ${err.message}")
                    }
                }
        }
    }

    fun uploadImageForActiveNote(
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
        onUploaded: (markdownSnippet: String) -> Unit
    ) {
        val current = _uiState.value.activeNote ?: return
        if (_uiState.value.activeGroupReadOnly) {
            _uiState.update { it.copy(errorMessage = "当前共享目录为只读权限，无法上传图片") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            runCatching {
                repository.uploadImageResource(current.docGuid, fileName, mimeType, bytes)
            }.onSuccess { res ->
                val relativePath = "index_files/${res.name.ifBlank { fileName }}"
                onUploaded("![]($relativePath)")
                _uiState.update { it.copy(isLoading = false, statusMessage = "图片已上传: ${res.name}") }
            }.onFailure { err ->
                _uiState.update { it.copy(isLoading = false, errorMessage = "图片上传失败: ${err.message}") }
            }
        }
    }

    fun noteViewBaseUrl(docGuid: String): String = repository.noteViewBaseUrl(docGuid, _uiState.value.activeNote?.kbGuid ?: activeKbGuidFlow.value)

    fun navigateTo(route: ScreenRoute) {
        _uiState.update { it.copy(route = route, errorMessage = null, statusMessage = null) }
        if (route == ScreenRoute.SETTINGS) {
            viewModelScope.launch {
                val count = repository.getCachedNoteCount()
                _uiState.update { it.copy(cachedNoteCount = count) }
            }
        }
    }

    fun updateTlsSettings(
        serverUrl: String,
        trustSelfSigned: Boolean,
        forcePrivateServerUrl: Boolean,
        customCaPem: String?
    ) {
        sessionStore.serverUrl = serverUrl
        sessionStore.trustSelfSigned = trustSelfSigned
        sessionStore.forcePrivateServerUrl = forcePrivateServerUrl
        sessionStore.customCaPem = customCaPem
        httpFactory.invalidate()
        _uiState.update { it.copy(statusMessage = "连接与证书配置已保存") }
    }

    fun clearLocalCache() {
        viewModelScope.launch {
            repository.clearLocalCache()
            _uiState.update { it.copy(cachedNoteCount = 0, statusMessage = "本地缓存已清除") }
        }
    }

    fun logout() {
        viewModelScope.launch {
            repository.clearLocalCache()
            sessionStore.clearSession(keepServerAndAccount = true)
            httpFactory.invalidate()
            activeKbGuidFlow.value = ""
            selectedCategoryFlow.value = null
            activeFilterFlow.value = NoteFilter.All
            _uiState.update {
                WizUiState(route = ScreenRoute.LOGIN)
            }
        }
    }

    fun getSavedAccounts(): List<SavedAccount> = sessionStore.getSavedAccounts()

    fun getOtherSavedAccounts(): List<SavedAccount> = sessionStore.getOtherSavedAccounts()

    fun switchToAccount(account: SavedAccount) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            runCatching {
                sessionStore.saveOrUpdateCurrentAccount()
                repository.clearLocalCache()
                sessionStore.activateSavedAccount(account)
                httpFactory.invalidate()
                if (account.token.isNullOrBlank() || account.kbGuid.isBlank()) {
                    repository.login(
                        serverUrl = account.serverUrl,
                        userId = account.userId,
                        password = account.password,
                        trustSelfSigned = account.trustSelfSigned,
                        forcePrivateServerUrl = account.forcePrivateServerUrl,
                        customCaPem = sessionStore.customCaPem
                    )
                    sessionStore.saveOrUpdateCurrentAccount()
                }
            }.onSuccess {
                val personalKb = sessionStore.kbGuid
                activeKbGuidFlow.value = personalKb
                selectedCategoryFlow.value = null
                activeFilterFlow.value = NoteFilter.All
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        route = ScreenRoute.HOME,
                        activeKbGuid = personalKb,
                        activeGroupName = null,
                        activeGroupReadOnly = false,
                        selectedCategory = null,
                        activeFilter = NoteFilter.All,
                        searchQuery = "",
                        searchResults = null,
                        activeNote = null,
                        statusMessage = "已切换到账号：${account.label}"
                    )
                }
                syncAll(full = true)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        route = ScreenRoute.LOGIN,
                        errorMessage = "切换账号失败：${err.message}"
                    )
                }
            }
        }
    }

    fun removeSavedAccount(accountId: String) {
        sessionStore.removeSavedAccount(accountId)
        _uiState.update { it.copy(statusMessage = "已移除保存的账号") }
    }

    fun loadTargetAccountFolders(
        target: SavedAccount,
        onResult: (List<String>) -> Unit
    ) {
        viewModelScope.launch {
            runCatching {
                WizAccountTransferManager.listTargetFolders(target, sessionStore)
            }.onSuccess { folders ->
                onResult(folders)
            }.onFailure {
                onResult(listOf("/My Notes/"))
            }
        }
    }

    fun transferActiveNoteToAccount(
        target: SavedAccount,
        targetCategory: String,
        move: Boolean,
        onDone: (() -> Unit)? = null
    ) {
        val note = _uiState.value.activeNote ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            runCatching {
                WizAccountTransferManager.transferNote(
                    sourceRepo = repository,
                    sessionStore = sessionStore,
                    note = note,
                    target = target,
                    targetCategory = targetCategory,
                    move = move
                )
            }.onSuccess {
                val action = if (move) "移动" else "复制"
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        activeNote = if (move) null else it.activeNote,
                        route = if (move) ScreenRoute.HOME else it.route,
                        statusMessage = "已${action}到 ${target.label} ($targetCategory)"
                    )
                }
                onDone?.invoke()
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isLoading = false, errorMessage = "跨账号传输失败：${err.message}")
                }
            }
        }
    }

    fun transferFolderToAccount(
        srcCategory: String,
        target: SavedAccount,
        targetParentCategory: String,
        move: Boolean,
        onDone: (() -> Unit)? = null
    ) {
        val normSrc = WizAccountTransferManager.normalizeCategory(srcCategory)
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            runCatching {
                val allNotes = repository.observeAllNotes().first()
                val matchingNotes = allNotes.filter { note ->
                    val noteCat = WizAccountTransferManager.normalizeCategory(note.category)
                    noteCat == normSrc || noteCat.startsWith(normSrc)
                }
                WizAccountTransferManager.transferFolder(
                    sourceRepo = repository,
                    sessionStore = sessionStore,
                    srcCategory = normSrc,
                    notesInFolder = matchingNotes,
                    target = target,
                    targetParentCategory = targetParentCategory,
                    move = move
                )
            }.onSuccess { count ->
                val action = if (move) "移动" else "复制"
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        statusMessage = "目录 $normSrc：已${action} $count 篇笔记到 ${target.label}"
                    )
                }
                if (move) {
                    syncAll(full = false)
                }
                onDone?.invoke()
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isLoading = false, errorMessage = "跨账号目录传输失败：${err.message}")
                }
            }
        }
    }

    fun clearActiveShareLinkState() {
        _uiState.update { it.copy(activeShareLink = null, isShareLoading = false, shareError = null) }
    }

    fun createActiveNoteShareLink(password: String?, expireDays: Int?) {
        val note = _uiState.value.activeNote ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isShareLoading = true, shareError = null) }
            runCatching {
                repository.createShareLink(
                    docGuid = note.docGuid,
                    targetKbGuid = note.kbGuid.ifBlank { _uiState.value.activeKbGuid },
                    password = password,
                    expireDays = expireDays
                )
            }.onSuccess { info ->
                _uiState.update {
                    it.copy(
                        isShareLoading = false,
                        activeShareLink = info,
                        shareError = null,
                        statusMessage = "已生成共享外链"
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isShareLoading = false,
                        shareError = "生成共享外链失败：${err.message}"
                    )
                }
            }
        }
    }

    fun revokeActiveNoteShareLink() {
        val note = _uiState.value.activeNote ?: return
        val shareId = _uiState.value.activeShareLink?.shareId
        viewModelScope.launch {
            _uiState.update { it.copy(isShareLoading = true, shareError = null) }
            runCatching {
                repository.revokeShareLink(
                    docGuid = note.docGuid,
                    targetKbGuid = note.kbGuid.ifBlank { _uiState.value.activeKbGuid },
                    shareId = shareId
                )
            }.onSuccess {
                _uiState.update {
                    it.copy(
                        isShareLoading = false,
                        activeShareLink = null,
                        shareError = null,
                        statusMessage = "已撤销共享外链"
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isShareLoading = false,
                        shareError = "撤销共享外链失败：${err.message}"
                    )
                }
            }
        }
    }

    fun loadTrashedNotes() {
        val kbGuid = _uiState.value.activeKbGuid
        viewModelScope.launch {
            _uiState.update { it.copy(isTrashLoading = true) }
            runCatching { repository.listTrashedNotes(kbGuid) }
                .onSuccess { list ->
                    _uiState.update { it.copy(isTrashLoading = false, trashedNotes = list) }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isTrashLoading = false, errorMessage = "加载回收站失败：${err.message}") }
                }
        }
    }

    fun restoreTrashedNote(kbId: String, noteId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isTrashLoading = true) }
            runCatching { repository.restoreTrashedNote(noteId, kbId) }
                .onSuccess {
                    val refreshed = runCatching { repository.listTrashedNotes(kbId) }.getOrDefault(emptyList())
                    _uiState.update {
                        it.copy(
                            isTrashLoading = false,
                            trashedNotes = refreshed,
                            statusMessage = "已从回收站恢复笔记"
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isTrashLoading = false, errorMessage = "恢复失败：${err.message}") }
                }
        }
    }

    fun purgeTrashedNote(kbId: String, noteId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isTrashLoading = true) }
            runCatching { repository.purgeTrashedNote(noteId, kbId) }
                .onSuccess {
                    val refreshed = runCatching { repository.listTrashedNotes(kbId) }.getOrDefault(emptyList())
                    _uiState.update {
                        it.copy(
                            isTrashLoading = false,
                            trashedNotes = refreshed,
                            statusMessage = "已彻底删除本地记录"
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isTrashLoading = false, errorMessage = "彻底删除失败：${err.message}") }
                }
        }
    }

    fun loadPendingOps() {
        viewModelScope.launch {
            _uiState.update { it.copy(isPendingOpsLoading = true) }
            runCatching { repository.listPendingOps(null) }
                .onSuccess { ops ->
                    _uiState.update { it.copy(isPendingOpsLoading = false, pendingOps = ops) }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isPendingOpsLoading = false, errorMessage = "加载同步队列失败：${err.message}") }
                }
        }
    }

    fun retryPendingOp(opId: String) {
        val kbGuid = _uiState.value.activeKbGuid
        viewModelScope.launch {
            _uiState.update { it.copy(isPendingOpsLoading = true) }
            runCatching { repository.retryPendingOp(opId, kbGuid) }
                .onSuccess {
                    val ops = runCatching { repository.listPendingOps(null) }.getOrDefault(emptyList())
                    _uiState.update {
                        it.copy(
                            isPendingOpsLoading = false,
                            pendingOps = ops,
                            statusMessage = "已重新触发该同步任务"
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isPendingOpsLoading = false, errorMessage = "重试失败：${err.message}") }
                }
        }
    }

    fun discardPendingOp(opId: String) {
        val kbGuid = _uiState.value.activeKbGuid
        viewModelScope.launch {
            _uiState.update { it.copy(isPendingOpsLoading = true) }
            runCatching { repository.discardPendingOp(opId, kbGuid) }
                .onSuccess {
                    val ops = runCatching { repository.listPendingOps(null) }.getOrDefault(emptyList())
                    _uiState.update {
                        it.copy(
                            isPendingOpsLoading = false,
                            pendingOps = ops,
                            statusMessage = "已丢弃该待同步任务"
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isPendingOpsLoading = false, errorMessage = "丢弃失败：${err.message}") }
                }
        }
    }

    fun flushAllPendingOps() {
        viewModelScope.launch {
            _uiState.update { it.copy(isPendingOpsLoading = true) }
            runCatching { repository.flushPendingUploads() }
                .onSuccess { flushed ->
                    val ops = runCatching { repository.listPendingOps(null) }.getOrDefault(emptyList())
                    _uiState.update {
                        it.copy(
                            isPendingOpsLoading = false,
                            pendingOps = ops,
                            statusMessage = "同步队列已执行（成功 $flushed 条，剩余 ${ops.size} 条）"
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isPendingOpsLoading = false, errorMessage = "执行同步队列失败：${err.message}") }
                }
        }
    }

    fun loadActiveNoteBacklinks() {
        val note = _uiState.value.activeNote ?: return
        val kbGuid = note.kbGuid.ifBlank { _uiState.value.activeKbGuid }
        viewModelScope.launch {
            val allNotes = runCatching { repository.observeAllNotes(kbGuid).first() }.getOrDefault(emptyList())
            val backlinks = findBacklinksForNote(note, allNotes)
            _uiState.update { it.copy(activeBacklinks = backlinks) }
        }
    }

    companion object {
        internal fun findBacklinksForNote(target: NoteEntity, candidates: List<NoteEntity>): List<NoteEntity> {
            val rawTitle = target.title.trim()
            if (rawTitle.isBlank()) return emptyList()
            val strippedTitle = rawTitle.removeSuffix(".md").removeSuffix(".MD").trim()
            val needles = buildSet {
                add("[[${rawTitle.lowercase()}]]")
                if (strippedTitle.isNotBlank()) {
                    add("[[${strippedTitle.lowercase()}]]")
                    add("[[${strippedTitle.lowercase()}|")
                }
                add("[[${rawTitle.lowercase()}|")
            }
            return candidates.filter { cand ->
                if (cand.docGuid == target.docGuid) return@filter false
                val haystack = (cand.markdownContent ?: cand.htmlContent ?: cand.abstractText).lowercase()
                needles.any { haystack.contains(it) }
            }.sortedByDescending { it.modified }
        }
    }

    fun refreshResourceCacheStats() {
        viewModelScope.launch {
            val stats = runCatching { repository.getResourceCacheStats() }.getOrNull() ?: return@launch
            _uiState.update {
                it.copy(
                    resourceCacheFileCount = stats.fileCount,
                    resourceCacheBytes = stats.totalBytes
                )
            }
        }
    }

    fun clearResourceCache() {
        viewModelScope.launch {
            runCatching { repository.clearResourceCache() }
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            resourceCacheFileCount = 0L,
                            resourceCacheBytes = 0L,
                            statusMessage = "已清理离线图片/资源缓存"
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(errorMessage = "清理资源缓存失败：${err.message}") }
                }
        }
    }

    class Factory(
        private val sessionStore: SessionStore,
        private val httpFactory: WizHttpClientFactory,
        private val repository: WizRepository
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            WizViewModel(sessionStore, httpFactory, repository) as T
    }
}
