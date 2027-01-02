package com.awangbrace.wiznote.ui.editor

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.net.http.SslError
import android.webkit.JavascriptInterface
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import android.os.Build
import android.os.Environment
import android.print.PrintAttributes
import android.print.PrintManager
import android.provider.MediaStore
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.core.content.FileProvider
import java.io.File
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.automirrored.filled.Toc
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.awangbrace.wiznote.data.api.WizTlsHelper
import com.awangbrace.wiznote.data.nativecore.NativeAlignment
import com.awangbrace.wiznote.domain.WebArticleClipper
import com.awangbrace.wiznote.domain.WizHtmlMarkdownConverter
import com.awangbrace.wiznote.ui.home.MoveNoteFolderDialog
import com.awangbrace.wiznote.ui.viewmodel.ScreenRoute
import com.awangbrace.wiznote.ui.viewmodel.WizUiState
import com.awangbrace.wiznote.ui.viewmodel.WizViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class EditorMode(val label: String) {
    READ("阅读"),
    EDIT("编辑"),
    SPLIT("分屏")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoteEditorScreen(
    viewModel: WizViewModel,
    uiState: WizUiState
) {
    val note = uiState.activeNote
    val context = LocalContext.current
    val isDark = isSystemInDarkTheme()
    val scope = rememberCoroutineScope()

    val editorKey = note?.docGuid to uiState.editorEpoch
    var title by remember(editorKey) { mutableStateOf(note?.title.orEmpty()) }
    var category by remember(editorKey) { mutableStateOf(note?.category ?: "/My Notes/") }
    var bodyField by remember(editorKey) {
        mutableStateOf(
            TextFieldValue(
                WizHtmlMarkdownConverter.markdownBodyForEditor(
                    note?.isMarkdown == true,
                    note?.markdownContent,
                    note?.htmlContent
                )
            )
        )
    }
    var savedTitle by remember(editorKey) { mutableStateOf(note?.title.orEmpty()) }
    var savedBody by remember(editorKey) {
        mutableStateOf(
            WizHtmlMarkdownConverter.markdownBodyForEditor(
                note?.isMarkdown == true,
                note?.markdownContent,
                note?.htmlContent
            )
        )
    }

    var mode by remember(note?.docGuid) { mutableStateOf(EditorMode.READ) }
    var fontSizePx by remember { mutableIntStateOf(16) }
    var showTocSheet by remember { mutableStateOf(false) }
    var showFontSheet by remember { mutableStateOf(false) }
    val folders by viewModel.folders.collectAsState()
    var showMoveDialog by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showAccountTransferDialog by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showAttachmentsSheet by remember { mutableStateOf(false) }
    var showHistorySheet by remember { mutableStateOf(false) }
    var showShareLinkDialog by remember { mutableStateOf(false) }
    var showBacklinksSheet by remember { mutableStateOf(false) }
    var sharePasswordInput by remember { mutableStateOf("") }
    var shareExpireDaysInput by remember { mutableStateOf("") }
    var previewImageUrl by remember { mutableStateOf<String?>(null) }
    var showUnsavedDialog by remember { mutableStateOf(false) }

    // Debounced preview text for smooth Split mode editing
    var previewSourceText by remember(note?.docGuid) { mutableStateOf(bodyField.text) }
    LaunchedEffect(bodyField.text, mode) {
        if (mode == EditorMode.SPLIT) {
            delay(250)
            previewSourceText = bodyField.text
        } else {
            previewSourceText = bodyField.text
        }
    }

    // Undo / Redo stacks
    val undoStack = remember(note?.docGuid) { mutableStateListOf<TextFieldValue>() }
    val redoStack = remember(note?.docGuid) { mutableStateListOf<TextFieldValue>() }

    fun pushBodyChange(next: TextFieldValue) {
        if (next.text != bodyField.text) {
            if (undoStack.size >= 50) undoStack.removeAt(0)
            undoStack.add(bodyField)
            redoStack.clear()
        }
        bodyField = next
    }

    fun undo() {
        if (undoStack.isNotEmpty()) {
            redoStack.add(bodyField)
            bodyField = undoStack.removeAt(undoStack.lastIndex)
        }
    }

    fun redo() {
        if (redoStack.isNotEmpty()) {
            undoStack.add(bodyField)
            bodyField = redoStack.removeAt(redoStack.lastIndex)
        }
    }

    // Reference to WebView and Editor scroll/layout state for TOC quick jump across all modes
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    val editorScrollState = rememberScrollState()
    val editorFocusRequester = remember { FocusRequester() }
    var bodyTextLayoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    var bodyTopOffsetPx by remember { mutableFloatStateOf(0f) }

    val isDirty = title != savedTitle || bodyField.text != savedBody
    val isMd = WizHtmlMarkdownConverter.isMarkdownTitle(title) || (note?.isMarkdown == true)
    val headings = remember(bodyField.text, isMd) {
        if (isMd) WizHtmlMarkdownConverter.extractHeadings(bodyField.text) else emptyList()
    }
    val activeHeadingId = remember(headings, bodyField.selection.start) {
        val cursor = bodyField.selection.start
        headings.lastOrNull { it.charOffset <= cursor }?.id
    }

    // Sync local editor buffer when full note finishes downloading
    LaunchedEffect(note?.htmlContent, note?.markdownContent) {
        if (note != null && !isDirty) {
            val loadedBody = WizHtmlMarkdownConverter.markdownBodyForEditor(
                note.isMarkdown,
                note.markdownContent,
                note.htmlContent
            )
            title = note.title
            category = note.category
            savedTitle = note.title
            savedBody = loadedBody
            bodyField = TextFieldValue(loadedBody)
            previewSourceText = loadedBody
        }
    }

    fun saveNow(exitAfter: Boolean = false) {
        val currentIsMd = WizHtmlMarkdownConverter.isMarkdownTitle(title) || (note?.isMarkdown == true)
        savedTitle = title
        savedBody = bodyField.text
        viewModel.saveActiveNote(title, category, bodyField.text, currentIsMd)
        if (exitAfter) {
            viewModel.navigateTo(ScreenRoute.HOME)
        }
    }

    fun handleBack() {
        if (isDirty) showUnsavedDialog = true else viewModel.navigateTo(ScreenRoute.HOME)
    }

    // Cursor-aware insert/wrap helper
    fun applyMarkdownWrap(prefix: String, suffix: String = "", placeholder: String = "") {
        val text = bodyField.text
        val sel = bodyField.selection
        val start = minOf(sel.start, sel.end).coerceIn(0, text.length)
        val end = maxOf(sel.start, sel.end).coerceIn(0, text.length)
        val selected = text.substring(start, end)
        val inner = selected.ifEmpty { placeholder }
        val replacement = prefix + inner + suffix
        val newText = text.substring(0, start) + replacement + text.substring(end)
        val cursorStart = start + prefix.length
        val cursorEnd = cursorStart + inner.length
        pushBodyChange(
            TextFieldValue(
                text = newText,
                selection = if (selected.isEmpty() && placeholder.isNotEmpty()) {
                    TextRange(cursorStart, cursorEnd)
                } else {
                    TextRange(start + replacement.length)
                }
            )
        )
    }

    fun applyLinePrefix(prefix: String) {
        val text = bodyField.text
        val cursor = bodyField.selection.start.coerceIn(0, text.length)
        val lineStart = text.lastIndexOf('\n', (cursor - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
        val newText = text.substring(0, lineStart) + prefix + text.substring(lineStart)
        pushBodyChange(TextFieldValue(newText, TextRange(cursor + prefix.length)))
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            if (bytes != null) {
                val rawMime = context.contentResolver.getType(uri) ?: "image/png"
                val (uploadBytes, uploadMime) = compressImageIfNeeded(bytes, rawMime)
                val name = WizHtmlMarkdownConverter.generateStandardImageFileName(uploadMime)
                viewModel.uploadImageForActiveNote(name, uploadMime, uploadBytes) { snippet ->
                    applyMarkdownWrap("\n$snippet\n")
                }
            }
        }
    }

    BackHandler { handleBack() }

    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = title.ifBlank { "未命名笔记" },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (isDirty) {
                            Badge(containerColor = MaterialTheme.colorScheme.tertiary) {
                                Text("未保存")
                            }
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { handleBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (isMd) {
                        IconButton(onClick = { showTocSheet = true }) {
                            Icon(Icons.AutoMirrored.Filled.Toc, contentDescription = "目录大纲")
                        }
                    }
                    if (mode == EditorMode.READ && isMd) {
                        IconButton(onClick = { showFontSheet = true }) {
                            Icon(Icons.Default.FormatSize, contentDescription = "字体大小")
                        }
                    }
                    if (isDirty || mode != EditorMode.READ) {
                        IconButton(
                            onClick = { saveNow(exitAfter = false) },
                            enabled = !uiState.isLoading
                        ) {
                            Icon(Icons.Default.Save, contentDescription = "保存")
                        }
                    }
                    if (note != null) {
                        IconButton(onClick = { viewModel.toggleStar(note) }) {
                            Icon(
                                imageVector = if (note.isStarred) Icons.Default.Star else Icons.Default.StarBorder,
                                contentDescription = "星标",
                                tint = if (note.isStarred) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Box {
                        IconButton(onClick = { showMoreMenu = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "更多功能")
                        }
                        DropdownMenu(expanded = showMoreMenu, onDismissRequest = { showMoreMenu = false }) {
                            val detectedNoteUrl = WebArticleClipper.extractFirstUrl(bodyField.text)
                            if (detectedNoteUrl != null) {
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Default.Download, null) },
                                    text = { Text("抓取链接正文并本地化图片") },
                                    onClick = {
                                        showMoreMenu = false
                                        viewModel.clipUrlIntoActiveNote(detectedNoteUrl, context)
                                    }
                                )
                            }
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Default.AttachFile, null) },
                                text = { Text("查看附件") },
                                onClick = {
                                    showMoreMenu = false
                                    viewModel.loadActiveNoteAttachments()
                                    showAttachmentsSheet = true
                                }
                            )
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Default.History, null) },
                                text = { Text("历史版本") },
                                onClick = {
                                    showMoreMenu = false
                                    viewModel.loadActiveNoteHistory()
                                    showHistorySheet = true
                                }
                            )
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Default.Link, null) },
                                text = { Text("共享外链") },
                                onClick = {
                                    showMoreMenu = false
                                    viewModel.clearActiveShareLinkState()
                                    sharePasswordInput = ""
                                    shareExpireDaysInput = ""
                                    showShareLinkDialog = true
                                }
                            )
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.Toc, null) },
                                text = { Text("反向链接 (双链)") },
                                onClick = {
                                    showMoreMenu = false
                                    viewModel.loadActiveNoteBacklinks()
                                    showBacklinksSheet = true
                                }
                            )
                            if (note != null &&
                                NativeAlignment.shouldOfferLegacyConvert(note.isMarkdown) &&
                                !uiState.activeGroupReadOnly
                            ) {
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Default.Edit, null) },
                                    text = { Text("转为 Markdown 副本") },
                                    onClick = {
                                        showMoreMenu = false
                                        viewModel.convertActiveNoteToMarkdown()
                                    }
                                )
                            }
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Default.Share, null) },
                                text = { Text("导出为 Markdown (.md)") },
                                onClick = {
                                    showMoreMenu = false
                                    runCatching {
                                        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
                                        val safeName = title.ifBlank { "note" }.replace("/", "_").let {
                                            if (it.endsWith(".md", true)) it else "$it.md"
                                        }
                                        val file = File(exportDir, safeName)
                                        file.writeText(bodyField.text, Charsets.UTF_8)
                                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/markdown"
                                            putExtra(Intent.EXTRA_STREAM, uri)
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(Intent.createChooser(shareIntent, "导出 Markdown"))
                                    }.onFailure {
                                        Toast.makeText(context, "导出失败: ${it.message}", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            )
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Default.PictureAsPdf, null) },
                                text = { Text("导出 / 打印为 PDF") },
                                onClick = {
                                    showMoreMenu = false
                                    val wv = webViewRef
                                    if (wv == null) {
                                        Toast.makeText(context, "请先切换到阅读或分屏模式再导出 PDF", Toast.LENGTH_SHORT).show()
                                    } else {
                                        val pm = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
                                        val jobName = title.ifBlank { "WizNote" }.removeSuffix(".md")
                                        val adapter = wv.createPrintDocumentAdapter(jobName)
                                        pm.print(jobName, adapter, PrintAttributes.Builder().build())
                                    }
                                }
                            )
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Default.DriveFileMove, null) },
                                text = { Text("复制 / 移动到其他账号...") },
                                onClick = {
                                    showMoreMenu = false
                                    showAccountTransferDialog = true
                                }
                            )
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error) },
                                text = { Text("删除笔记", color = MaterialTheme.colorScheme.error) },
                                onClick = {
                                    showMoreMenu = false
                                    showDeleteConfirm = true
                                }
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (uiState.isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            // Tri-mode switcher (阅读 | 编辑 | 分屏) + compact metadata strip
            Surface(tonalElevation = 1.dp) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        EditorMode.entries.forEachIndexed { index, item ->
                            SegmentedButton(
                                selected = mode == item,
                                onClick = { mode = item },
                                shape = SegmentedButtonDefaults.itemShape(
                                    index = index,
                                    count = EditorMode.entries.size
                                )
                            ) {
                                Text(item.label)
                            }
                        }
                    }

                    NoteMetaStrip(
                        category = category,
                        isMarkdown = isMd,
                        modifiedMillis = note?.modified ?: 0L,
                        charCount = bodyField.text.length,
                        onClickCategory = { showMoveDialog = true }
                    )
                }
            }

            val quickClipUrl = remember(bodyField.text) {
                if (bodyField.text.trim().length <= 260) WebArticleClipper.extractFirstUrl(bodyField.text) else null
            }
            if (quickClipUrl != null && !uiState.isLoading) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "检测到网页/微信链接，可一键抓取正文防失效",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { viewModel.clipUrlIntoActiveNote(quickClipUrl, context) }) {
                            Text("立即抓取")
                        }
                    }
                }
            }

            if (!uiState.errorMessage.isNullOrBlank()) {
                Text(
                    text = uiState.errorMessage,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
            } else if (!uiState.statusMessage.isNullOrBlank()) {
                Text(
                    text = uiState.statusMessage,
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }

            val renderedHtml = remember(previewSourceText, isMd, isDark, fontSizePx) {
                if (isMd) {
                    WizHtmlMarkdownConverter.renderMarkdownToPreviewHtml(previewSourceText, isDark, fontSizePx)
                } else {
                    WizHtmlMarkdownConverter.wrapRawHtmlForMobile(previewSourceText, isDark, fontSizePx)
                }
            }
            val baseUrl = remember(note?.docGuid) {
                note?.docGuid?.let { viewModel.noteViewBaseUrl(it) } ?: viewModel.sessionStore.serverUrl
            }

            when (mode) {
                EditorMode.READ -> {
                    WizNoteWebView(
                        html = renderedHtml,
                        baseUrl = baseUrl,
                        viewModel = viewModel,
                        onWebViewReady = { webViewRef = it },
                        onToggleTask = { lineIdx ->
                            if (isMd) {
                                val updated = WizHtmlMarkdownConverter.toggleTaskCheckbox(bodyField.text, lineIdx)
                                if (updated != bodyField.text) {
                                    pushBodyChange(TextFieldValue(updated))
                                    previewSourceText = updated
                                    saveNow(exitAfter = false)
                                }
                            }
                        },
                        onCopyText = { text ->
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("code", text))
                            Toast.makeText(context, "代码已复制到剪贴板", Toast.LENGTH_SHORT).show()
                        },
                        onImageClick = { imgUrl -> previewImageUrl = imgUrl },
                        modifier = Modifier.fillMaxSize()
                    )
                }

                EditorMode.EDIT -> {
                    EditorialCanvas(
                        title = title,
                        onTitleChange = { title = it },
                        bodyField = bodyField,
                        onBodyChange = { pushBodyChange(it) },
                        scrollState = editorScrollState,
                        bodyFocusRequester = editorFocusRequester,
                        onBodyTextLayout = { bodyTextLayoutResult = it },
                        onBodyTopOffset = { bodyTopOffsetPx = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )
                    RichMarkdownToolbar(
                        showToc = isMd,
                        onToc = { showTocSheet = true },
                        canUndo = undoStack.isNotEmpty(),
                        canRedo = redoStack.isNotEmpty(),
                        onUndo = { undo() },
                        onRedo = { redo() },
                        onH1 = { applyLinePrefix("# ") },
                        onH2 = { applyLinePrefix("## ") },
                        onBold = { applyMarkdownWrap("**", "**", "加粗文本") },
                        onItalic = { applyMarkdownWrap("*", "*", "斜体文本") },
                        onCode = { applyMarkdownWrap("`", "`", "code") },
                        onCodeBlock = { applyMarkdownWrap("\n```\n", "\n```\n", "代码内容") },
                        onCheckbox = { applyLinePrefix("- [ ] ") },
                        onBullet = { applyLinePrefix("- ") },
                        onQuote = { applyLinePrefix("> ") },
                        onLink = { applyMarkdownWrap("[", "](https://)", "链接文字") },
                        onTable = { applyMarkdownWrap("\n| 列1 | 列2 |\n| --- | --- |\n| 值1 | 值2 |\n") },
                        onImage = { imagePicker.launch("image/*") }
                    )
                }

                EditorMode.SPLIT -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        WizNoteWebView(
                            html = renderedHtml,
                            baseUrl = baseUrl,
                            viewModel = viewModel,
                            onWebViewReady = { webViewRef = it },
                            onToggleTask = { lineIdx ->
                                if (isMd) {
                                    val updated = WizHtmlMarkdownConverter.toggleTaskCheckbox(bodyField.text, lineIdx)
                                    if (updated != bodyField.text) {
                                        pushBodyChange(TextFieldValue(updated))
                                    }
                                }
                            },
                            onCopyText = { text ->
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("code", text))
                                Toast.makeText(context, "代码已复制到剪贴板", Toast.LENGTH_SHORT).show()
                            },
                            onImageClick = { imgUrl -> previewImageUrl = imgUrl },
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(0.45f)
                        )
                        HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.outlineVariant)
                        EditorialCanvas(
                            title = title,
                            onTitleChange = { title = it },
                            bodyField = bodyField,
                            onBodyChange = { pushBodyChange(it) },
                            scrollState = editorScrollState,
                            bodyFocusRequester = editorFocusRequester,
                            onBodyTextLayout = { bodyTextLayoutResult = it },
                            onBodyTopOffset = { bodyTopOffsetPx = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(0.55f)
                        )
                        RichMarkdownToolbar(
                            showToc = isMd,
                            onToc = { showTocSheet = true },
                            canUndo = undoStack.isNotEmpty(),
                            canRedo = redoStack.isNotEmpty(),
                            onUndo = { undo() },
                            onRedo = { redo() },
                            onH1 = { applyLinePrefix("# ") },
                            onH2 = { applyLinePrefix("## ") },
                            onBold = { applyMarkdownWrap("**", "**", "加粗文本") },
                            onItalic = { applyMarkdownWrap("*", "*", "斜体文本") },
                            onCode = { applyMarkdownWrap("`", "`", "code") },
                            onCodeBlock = { applyMarkdownWrap("\n```\n", "\n```\n", "代码内容") },
                            onCheckbox = { applyLinePrefix("- [ ] ") },
                            onBullet = { applyLinePrefix("- ") },
                            onQuote = { applyLinePrefix("> ") },
                            onLink = { applyMarkdownWrap("[", "](https://)", "链接文字") },
                            onTable = { applyMarkdownWrap("\n| 列1 | 列2 |\n| --- | --- |\n| 值1 | 值2 |\n") },
                            onImage = { imagePicker.launch("image/*") }
                        )
                    }
                }
            }
        }
    }

    // TOC BottomSheet
    if (showTocSheet) {
        ModalBottomSheet(onDismissRequest = { showTocSheet = false }) {
            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                Text(
                    text = "文档目录 (${headings.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(10.dp))
                if (headings.isEmpty()) {
                    Text(
                        text = "当前笔记未检测到 Markdown 标题（# / ## / ###）",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 24.dp)
                    )
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(bottom = 24.dp)
                    ) {
                        items(headings, key = { it.id }) { h ->
                            val isActive = mode != EditorMode.READ && h.id == activeHeadingId
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (isActive) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                                else Color.Transparent,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            showTocSheet = false
                                            scope.launch {
                                                if (mode == EditorMode.READ || mode == EditorMode.SPLIT) {
                                                    webViewRef?.evaluateJavascript(
                                                        "document.getElementById('${h.id}')?.scrollIntoView({behavior:'smooth'});",
                                                        null
                                                    )
                                                }
                                                if (mode == EditorMode.EDIT || mode == EditorMode.SPLIT) {
                                                    val textLen = bodyField.text.length
                                                    val targetOffset = h.charOffset.coerceIn(0, textLen)
                                                    bodyField = bodyField.copy(selection = TextRange(targetOffset))
                                                    val layout = bodyTextLayoutResult
                                                    val targetY = if (layout != null && textLen > 0) {
                                                        val safeIdx = targetOffset.coerceIn(0, textLen - 1)
                                                        val visualLine = layout.getLineForOffset(safeIdx)
                                                        (bodyTopOffsetPx + layout.getLineTop(visualLine) - 48f).toInt()
                                                    } else {
                                                        val ratio = if (textLen > 0) targetOffset.toFloat() / textLen else 0f
                                                        (editorScrollState.maxValue * ratio).toInt()
                                                    }
                                                    editorScrollState.animateScrollTo(
                                                        targetY.coerceIn(0, editorScrollState.maxValue)
                                                    )
                                                    runCatching { editorFocusRequester.requestFocus() }
                                                }
                                            }
                                        }
                                        .padding(
                                            start = (8 + (h.level - 1) * 14).dp,
                                            end = 8.dp,
                                            top = 9.dp,
                                            bottom = 9.dp
                                        )
                                ) {
                                    Text(
                                        text = h.text,
                                        style = if (h.level == 1) MaterialTheme.typography.titleSmall
                                        else MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (h.level <= 2 || isActive) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (isActive) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "L${h.lineIndex + 1}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Font Size BottomSheet
    if (showFontSheet) {
        ModalBottomSheet(onDismissRequest = { showFontSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("阅读字号：${fontSizePx}px", style = MaterialTheme.typography.titleMedium)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    listOf(14, 16, 18, 20, 22).forEach { size ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (fontSizePx == size) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .weight(1f)
                                .clickable { fontSizePx = size }
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(vertical = 10.dp)
                            ) {
                                Text("${size}px", fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    if (showUnsavedDialog) {
        AlertDialog(
            onDismissRequest = { showUnsavedDialog = false },
            title = { Text("有未保存的修改") },
            text = { Text("离开前是否将当前修改同步保存到服务器？") },
            confirmButton = {
                TextButton(onClick = {
                    showUnsavedDialog = false
                    saveNow(exitAfter = true)
                }) { Text("保存并退出") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        showUnsavedDialog = false
                        viewModel.navigateTo(ScreenRoute.HOME)
                    }) { Text("放弃修改", color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { showUnsavedDialog = false }) { Text("继续编辑") }
                }
            }
        )
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("删除笔记") },
            text = { Text("确定要从服务器删除「$title」吗？") },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    viewModel.deleteActiveNote()
                }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("取消") }
            }
        )
    }

    if (showAccountTransferDialog && note != null) {
        val otherAccounts = remember { viewModel.getOtherSavedAccounts() }
        var selectedAccount by remember { mutableStateOf(otherAccounts.firstOrNull()) }
        var targetFolder by remember { mutableStateOf("/My Notes/") }
        var targetFolders by remember { mutableStateOf<List<String>>(listOf("/My Notes/")) }
        var isMoveMode by remember { mutableStateOf(false) }

        LaunchedEffect(selectedAccount?.id) {
            val acc = selectedAccount ?: return@LaunchedEffect
            viewModel.loadTargetAccountFolders(acc) { loaded ->
                targetFolders = loaded
                if (targetFolder !in loaded && loaded.isNotEmpty()) {
                    targetFolder = loaded.first()
                }
            }
        }

        AlertDialog(
            onDismissRequest = { showAccountTransferDialog = false },
            title = { Text("复制 / 移动到其他账号") },
            text = {
                if (otherAccounts.isEmpty()) {
                    Text("尚未保存其他账号。请先在设置或登录页登录过至少两个账号。")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("目标账号：", style = MaterialTheme.typography.labelMedium)
                        otherAccounts.forEach { acc ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selectedAccount = acc }
                            ) {
                                RadioButton(
                                    selected = selectedAccount?.id == acc.id,
                                    onClick = { selectedAccount = acc }
                                )
                                Text(acc.label, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        OutlinedTextField(
                            value = targetFolder,
                            onValueChange = { targetFolder = it },
                            label = { Text("目标目录") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (targetFolders.isNotEmpty()) {
                            Text(
                                text = "可选：${targetFolders.take(4).joinToString("、")}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = !isMoveMode, onClick = { isMoveMode = false })
                            Text("复制", modifier = Modifier.clickable { isMoveMode = false })
                            Spacer(modifier = Modifier.width(12.dp))
                            RadioButton(selected = isMoveMode, onClick = { isMoveMode = true })
                            Text("移动（删除源笔记）", modifier = Modifier.clickable { isMoveMode = true })
                        }
                    }
                }
            },
            confirmButton = {
                if (otherAccounts.isNotEmpty()) {
                    TextButton(
                        onClick = {
                            val acc = selectedAccount ?: return@TextButton
                            showAccountTransferDialog = false
                            viewModel.transferActiveNoteToAccount(
                                target = acc,
                                targetCategory = targetFolder,
                                move = isMoveMode
                            )
                        }
                    ) { Text(if (isMoveMode) "移动" else "复制") }
                }
            },
            dismissButton = {
                TextButton(onClick = { showAccountTransferDialog = false }) { Text("取消") }
            }
        )
    }

    if (showMoveDialog && note != null) {
        MoveNoteFolderDialog(
            noteTitle = title,
            currentCategory = category,
            folders = folders.map { it.path }.distinct().sorted().ifEmpty { listOf("/My Notes/") },
            onDismiss = { showMoveDialog = false },
            onSelectFolder = { dest ->
                showMoveDialog = false
                category = dest
                viewModel.moveNote(note.docGuid, dest)
            }
        )
    }

    uiState.activeConflict?.let { conflict ->
        val remoteTime = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            .format(Date(conflict.remoteModified))
        val nativeCopy = conflict.nativeCopyId != null
        AlertDialog(
            onDismissRequest = { viewModel.dismissConflict() },
            title = { Text("检测到同步冲突") },
            text = {
                Text(
                    if (nativeCopy) {
                        "服务器已有较新版本。你的修改已暂存为「${conflict.nativeCopyTitle ?: "冲突副本"}」。"
                    } else {
                        "服务端在 $remoteTime 有更新的版本（可能来自 PC 端 WizNotePlus）。请选择处理方式："
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = { viewModel.resolveConflictSaveCopy() }) {
                    Text(if (nativeCopy) "两个都留" else "另存为冲突副本")
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { viewModel.resolveConflictForceOverwrite() }) {
                        Text(if (nativeCopy) "保留本地" else "覆盖服务端", color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(onClick = { viewModel.resolveConflictReloadServer() }) {
                        Text(if (nativeCopy) "采用远端" else "拉取最新")
                    }
                }
            }
        )
    }

    if (showAttachmentsSheet) {
        ModalBottomSheet(onDismissRequest = { showAttachmentsSheet = false }) {
            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                Text("笔记附件 (${uiState.activeAttachments.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(10.dp))
                if (uiState.activeAttachments.isEmpty()) {
                    Text("当前笔记没有附件", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 24.dp))
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 24.dp)) {
                        items(uiState.activeAttachments, key = { it.attGuid }) { att ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        showAttachmentsSheet = false
                                        viewModel.downloadAttachment(att, context.cacheDir) { file ->
                                            runCatching {
                                                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                                                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                                                    setDataAndType(uri, context.contentResolver.getType(uri) ?: "*/*")
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                                context.startActivity(Intent.createChooser(viewIntent, "打开附件"))
                                            }.onFailure {
                                                Toast.makeText(context, "无法打开附件: ${it.message}", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(att.name, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        if (att.size > 0) {
                                            Text("${att.size / 1024} KB", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                    Icon(Icons.Default.Download, contentDescription = "下载打开")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showHistorySheet) {
        ModalBottomSheet(onDismissRequest = { showHistorySheet = false }) {
            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                Text("历史版本 (${uiState.activeHistory.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(10.dp))
                if (uiState.activeHistory.isEmpty()) {
                    Text("暂无历史版本记录", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 24.dp))
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 24.dp)) {
                        items(uiState.activeHistory, key = { it.version }) { item ->
                            val timeStr = if (item.modified > 0) {
                                SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(item.modified))
                            } else "未知时间"
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val current = note
                                        if (current != null) {
                                            viewModel.previewHistoryRevision(current.docGuid, item)
                                        }
                                    }
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text("版本 #${item.version}", fontWeight = FontWeight.SemiBold)
                                    Text("时间：$timeStr" + if (!item.editor.isNullOrBlank()) " · ${item.editor}" else "", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (uiState.revisionPreview != null || uiState.isRevisionLoading) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissRevisionPreview() },
            title = { Text(uiState.revisionPreviewTitle ?: "历史版本") },
            text = {
                if (uiState.isRevisionLoading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    Text(
                        text = uiState.revisionPreview.orEmpty().ifBlank { "（空正文）" },
                        modifier = Modifier
                            .height(320.dp)
                            .verticalScroll(rememberScrollState())
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.dismissRevisionPreview() }) { Text("关闭") }
            }
        )
    }

    if (showBacklinksSheet) {
        ModalBottomSheet(onDismissRequest = { showBacklinksSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "反向链接 (${uiState.activeBacklinks.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                if (uiState.activeBacklinks.isEmpty()) {
                    Text(
                        "暂无其他笔记通过 [[${title.removeSuffix(".md")}]] 引用当前笔记。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 24.dp)
                    )
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(bottom = 24.dp)
                    ) {
                        items(uiState.activeBacklinks, key = { it.docGuid }) { linked ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        showBacklinksSheet = false
                                        viewModel.openNote(linked)
                                    }
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text(
                                        linked.title.ifBlank { "无标题" },
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        linked.category,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showShareLinkDialog) {
        val shareInfo = uiState.activeShareLink
        AlertDialog(
            onDismissRequest = { showShareLinkDialog = false },
            title = { Text("共享外链") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "通过共享内核向 WizServer 生成公开或加密外链。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    androidx.compose.material3.OutlinedTextField(
                        value = sharePasswordInput,
                        onValueChange = { sharePasswordInput = it },
                        label = { Text("访问密码（可选）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    androidx.compose.material3.OutlinedTextField(
                        value = shareExpireDaysInput,
                        onValueChange = { s -> shareExpireDaysInput = s.filter { it.isDigit() } },
                        label = { Text("有效天数（留空为永久）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (uiState.isShareLoading) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    uiState.shareError?.let { err ->
                        Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    if (shareInfo != null) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text("外链地址：", style = MaterialTheme.typography.labelSmall)
                                Text(
                                    shareInfo.shareUrl,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace
                                )
                                shareInfo.password?.takeIf { it.isNotBlank() }?.let { pwd ->
                                    Text("提取密码：$pwd", style = MaterialTheme.typography.bodySmall)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = {
                                        val shareText = if (!shareInfo.password.isNullOrBlank()) {
                                            "${shareInfo.shareUrl} (密码: ${shareInfo.password})"
                                        } else {
                                            shareInfo.shareUrl
                                        }
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                        cm.setPrimaryClip(android.content.ClipData.newPlainText("WizNote Share Link", shareText))
                                        Toast.makeText(context, "已复制共享外链", Toast.LENGTH_SHORT).show()
                                    }) {
                                        Text("复制")
                                    }
                                    TextButton(onClick = {
                                        val shareText = if (!shareInfo.password.isNullOrBlank()) {
                                            "${shareInfo.shareUrl} (密码: ${shareInfo.password})"
                                        } else {
                                            shareInfo.shareUrl
                                        }
                                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_SUBJECT, title)
                                            putExtra(Intent.EXTRA_TEXT, shareText)
                                        }
                                        context.startActivity(Intent.createChooser(sendIntent, "分享外链"))
                                    }) {
                                        Text("分享")
                                    }
                                    TextButton(
                                        enabled = !uiState.isShareLoading,
                                        onClick = { viewModel.revokeActiveNoteShareLink() }
                                    ) {
                                        Text("撤销", color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !uiState.isShareLoading,
                    onClick = {
                        val days = shareExpireDaysInput.toIntOrNull()?.takeIf { it > 0 }
                        viewModel.createActiveNoteShareLink(
                            password = sharePasswordInput.trim().ifBlank { null },
                            expireDays = days
                        )
                    }
                ) {
                    Text(if (shareInfo == null) "生成外链" else "重新生成")
                }
            },
            dismissButton = {
                TextButton(onClick = { showShareLinkDialog = false }) {
                    Text("关闭")
                }
            }
        )
    }

    previewImageUrl?.let { imgUrl ->
        FullScreenImageViewerDialog(
            imageUrl = imgUrl,
            viewModel = viewModel,
            onDismiss = { previewImageUrl = null }
        )
    }
}

@Composable
private fun FullScreenImageViewerDialog(
    imageUrl: String,
    viewModel: WizViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var imageBytes by remember(imageUrl) { mutableStateOf<ByteArray?>(null) }
    var scale by remember { mutableStateOf(1f) }
    var offsetX by remember { mutableStateOf(0f) }
    var offsetY by remember { mutableStateOf(0f) }

    LaunchedEffect(imageUrl) {
        imageBytes = viewModel.fetchImageBytes(imageUrl)
    }

    val bitmap = remember(imageBytes) {
        imageBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
    }

    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.95f))
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, 5f)
                        if (scale > 1f) {
                            offsetX += pan.x
                            offsetY += pan.y
                        } else {
                            offsetX = 0f
                            offsetY = 0f
                        }
                    }
                }
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = "图片预览",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = offsetX,
                            translationY = offsetY
                        )
                )
            } else {
                Text(
                    text = "正在加载原图...",
                    color = Color.White,
                    modifier = Modifier.align(Alignment.Center)
                )
            }

            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (imageBytes != null) {
                    IconButton(onClick = {
                        scope.launch {
                            val bytes = imageBytes ?: return@launch
                            val saved = runCatching {
                                val name = "WizNote_${System.currentTimeMillis()}.png"
                                val values = ContentValues().apply {
                                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/WizNote")
                                    }
                                }
                                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                                if (uri != null) {
                                    context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                                }
                                uri != null
                            }.getOrDefault(false)
                            Toast.makeText(context, if (saved) "已保存到相册 Pictures/WizNote" else "保存失败", Toast.LENGTH_SHORT).show()
                        }
                    }) {
                        Icon(Icons.Default.Download, contentDescription = "保存到相册", tint = Color.White)
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "关闭", tint = Color.White)
                }
            }
        }
    }
}

@Composable
private fun NoteMetaStrip(
    category: String,
    isMarkdown: Boolean,
    modifiedMillis: Long,
    charCount: Int,
    onClickCategory: () -> Unit
) {
    val dateStr = remember(modifiedMillis) {
        if (modifiedMillis > 0) {
            SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(modifiedMillis))
        } else ""
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Text(
                    text = if (isMarkdown) "MD" else "HTML",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Text(
                text = category.trim('/').replace("/", " / ").ifBlank { "/" } + " ▾",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable(onClick = onClickCategory)
            )
        }
        Text(
            text = buildString {
                append("$charCount 字")
                if (dateStr.isNotEmpty()) append(" · $dateStr")
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun EditorialCanvas(
    title: String,
    onTitleChange: (String) -> Unit,
    bodyField: TextFieldValue,
    onBodyChange: (TextFieldValue) -> Unit,
    scrollState: ScrollState,
    bodyFocusRequester: FocusRequester,
    onBodyTextLayout: (TextLayoutResult) -> Unit,
    onBodyTopOffset: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val fgColor = MaterialTheme.colorScheme.onBackground
    val hintColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)

    Column(
        modifier = modifier
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(scrollState)
            .padding(horizontal = 18.dp, vertical = 12.dp)
    ) {
        BasicTextField(
            value = title,
            onValueChange = onTitleChange,
            singleLine = true,
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            textStyle = TextStyle(
                color = fgColor,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold
            ),
            decorationBox = { inner ->
                if (title.isEmpty()) {
                    Text("输入标题（例如 笔记.md）", color = hintColor, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                }
                inner()
            },
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(10.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        Spacer(modifier = Modifier.height(12.dp))

        BasicTextField(
            value = bodyField,
            onValueChange = onBodyChange,
            onTextLayout = onBodyTextLayout,
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            textStyle = TextStyle(
                color = fgColor,
                fontFamily = FontFamily.Monospace,
                fontSize = 15.sp,
                lineHeight = 24.sp
            ),
            decorationBox = { inner ->
                if (bodyField.text.isEmpty()) {
                    Text(
                        "开始输入 Markdown 内容...",
                        color = hintColor,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 15.sp
                    )
                }
                inner()
            },
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(bodyFocusRequester)
                .onGloballyPositioned { coords -> onBodyTopOffset(coords.positionInParent().y) }
                .padding(bottom = 120.dp)
        )
    }
}

@Composable
private fun RichMarkdownToolbar(
    showToc: Boolean,
    onToc: () -> Unit,
    canUndo: Boolean,
    canRedo: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onH1: () -> Unit,
    onH2: () -> Unit,
    onBold: () -> Unit,
    onItalic: () -> Unit,
    onCode: () -> Unit,
    onCodeBlock: () -> Unit,
    onCheckbox: () -> Unit,
    onBullet: () -> Unit,
    onQuote: () -> Unit,
    onLink: () -> Unit,
    onTable: () -> Unit,
    onImage: () -> Unit
) {
    Surface(tonalElevation = 3.dp) {
        Column {
            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (showToc) {
                    ToolbarIcon(Icons.AutoMirrored.Filled.Toc, "目录跳转", onClick = onToc)
                }
                ToolbarIcon(Icons.AutoMirrored.Filled.Undo, "撤销", enabled = canUndo, onClick = onUndo)
                ToolbarIcon(Icons.AutoMirrored.Filled.Redo, "重做", enabled = canRedo, onClick = onRedo)
                ToolbarText("H1", onH1)
                ToolbarText("H2", onH2)
                ToolbarIcon(Icons.Default.FormatBold, "加粗", onClick = onBold)
                ToolbarIcon(Icons.Default.FormatItalic, "斜体", onClick = onItalic)
                ToolbarIcon(Icons.Default.CheckBox, "待办", onClick = onCheckbox)
                ToolbarIcon(Icons.AutoMirrored.Filled.FormatListBulleted, "列表", onClick = onBullet)
                ToolbarIcon(Icons.Default.FormatQuote, "引用", onClick = onQuote)
                ToolbarIcon(Icons.Default.Code, "行内代码", onClick = onCode)
                ToolbarText("{ }", onCodeBlock)
                ToolbarIcon(Icons.Default.Link, "链接", onClick = onLink)
                ToolbarIcon(Icons.Default.TableChart, "表格", onClick = onTable)
                ToolbarIcon(Icons.Default.Image, "上传图片", onClick = onImage)
            }
        }
    }
}

@Composable
private fun ToolbarIcon(
    icon: ImageVector,
    description: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(40.dp)) {
        Icon(imageVector = icon, contentDescription = description, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun ToolbarText(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.width(44.dp)) {
        Text(label, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

private class WizJsBridge(
    private val onToggleTaskCallback: (Int) -> Unit,
    private val onCopyTextCallback: (String) -> Unit,
    private val onImageClickCallback: (String) -> Unit
) {
    @JavascriptInterface
    fun onToggleTask(lineIdx: Int) {
        onToggleTaskCallback(lineIdx)
    }

    @JavascriptInterface
    fun onCopyText(text: String) {
        onCopyTextCallback(text)
    }

    @JavascriptInterface
    fun onImageClick(srcUrl: String) {
        onImageClickCallback(srcUrl)
    }
}

@SuppressLint("SetJavaScriptEnabled", "WebViewClientOnReceivedSslError")
@Composable
private fun WizNoteWebView(
    html: String,
    baseUrl: String,
    viewModel: WizViewModel,
    onWebViewReady: (WebView) -> Unit,
    onToggleTask: (Int) -> Unit,
    onCopyText: (String) -> Unit,
    onImageClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val allowedHost = remember(viewModel.sessionStore.serverUrl) {
        WizTlsHelper.extractHost(viewModel.sessionStore.serverUrl)
    }
    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }

    AndroidView(
        modifier = modifier,
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = false
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                addJavascriptInterface(
                    WizJsBridge(
                        onToggleTaskCallback = { idx -> mainHandler.post { onToggleTask(idx) } },
                        onCopyTextCallback = { txt -> mainHandler.post { onCopyText(txt) } },
                        onImageClickCallback = { url -> mainHandler.post { onImageClick(url) } }
                    ),
                    "WizBridge"
                )
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val url = request?.url?.toString() ?: return false
                        if (url.startsWith("#") || url.startsWith("about:")) {
                            return false
                        }
                        val docGuid = WizHtmlMarkdownConverter.extractInternalDocGuidFromUrl(url)
                        if (!docGuid.isNullOrBlank()) {
                            mainHandler.post { viewModel.openNoteByGuid(docGuid) }
                            return true
                        }
                        if (url.startsWith("http://", ignoreCase = true) ||
                            url.startsWith("https://", ignoreCase = true)
                        ) {
                            runCatching {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                            }
                            return true
                        }
                        return false
                    }

                    override fun onReceivedSslError(
                        view: WebView?,
                        handler: SslErrorHandler?,
                        error: SslError?
                    ) {
                        val host = error?.url?.let { WizTlsHelper.extractHost(it) }
                        val allow = (viewModel.sessionStore.trustSelfSigned ||
                            !viewModel.sessionStore.customCaPem.isNullOrBlank()) &&
                            allowedHost != null &&
                            host.equals(allowedHost, ignoreCase = true)
                        if (allow) handler?.proceed() else handler?.cancel()
                    }

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? {
                        val reqUrl = request?.url?.toString() ?: return null
                        val host = request.url.host ?: return null
                        if (allowedHost != null && host.equals(allowedHost, ignoreCase = true)) {
                            return runCatching {
                                val okReq = Request.Builder().url(reqUrl).get().build()
                                val resp = viewModel.httpFactory.getOkHttpClient().newCall(okReq).execute()
                                val contentType = resp.header("Content-Type") ?: "application/octet-stream"
                                val mime = contentType.substringBefore(";").trim()
                                val charset = contentType.substringAfter("charset=", "UTF-8").trim()
                                WebResourceResponse(mime, charset, resp.body?.byteStream())
                            }.getOrNull()
                        }
                        return super.shouldInterceptRequest(view, request)
                    }
                }
                onWebViewReady(this)
            }
        },
        update = { webView ->
            onWebViewReady(webView)
            webView.loadDataWithBaseURL(baseUrl, html, "text/html", "UTF-8", null)
        }
    )
}

/**
 * Resizes images whose longest edge exceeds 2048px and compresses them to WebP
 * (quality 85%) per doc/STANDARD_MARKDOWN_SPEC.md §4.3. Falls back to original
 * bytes for animated/vector formats (GIF, SVG) or if decoding fails.
 */
@Suppress("DEPRECATION")
private fun compressImageIfNeeded(
    originalBytes: ByteArray,
    mimeType: String,
    maxLongEdgePx: Int = 2048,
    quality: Int = 85
): Pair<ByteArray, String> {
    val lowerMime = mimeType.lowercase()
    if (lowerMime.contains("gif") || lowerMime.contains("svg")) {
        return originalBytes to mimeType
    }
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(originalBytes, 0, originalBytes.size, bounds)
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) {
            return@runCatching originalBytes to mimeType
        }

        val longEdge = maxOf(srcW, srcH)
        var sampleSize = 1
        while (longEdge / (sampleSize * 2) >= maxLongEdgePx) {
            sampleSize *= 2
        }

        val decoded = BitmapFactory.decodeByteArray(
            originalBytes,
            0,
            originalBytes.size,
            BitmapFactory.Options().apply { inSampleSize = sampleSize }
        ) ?: return@runCatching originalBytes to mimeType

        val decodedLongEdge = maxOf(decoded.width, decoded.height)
        val needsResize = decodedLongEdge > maxLongEdgePx
        val finalBitmap = if (needsResize) {
            val scale = maxLongEdgePx.toFloat() / decodedLongEdge.toFloat()
            val targetW = (decoded.width * scale).toInt().coerceAtLeast(1)
            val targetH = (decoded.height * scale).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                if (it !== decoded) decoded.recycle()
            }
        } else {
            decoded
        }

        val out = ByteArrayOutputStream()
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            Bitmap.CompressFormat.WEBP
        }
        val ok = finalBitmap.compress(format, quality, out)
        finalBitmap.recycle()

        if (!ok) {
            originalBytes to mimeType
        } else {
            val compressed = out.toByteArray()
            if (needsResize || compressed.size < originalBytes.size) {
                compressed to "image/webp"
            } else {
                originalBytes to mimeType
            }
        }
    }.getOrDefault(originalBytes to mimeType)
}
