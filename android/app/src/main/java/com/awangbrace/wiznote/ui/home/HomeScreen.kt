package com.awangbrace.wiznote.ui.home

import android.content.Intent
import android.widget.Toast
import java.io.File
import androidx.core.content.FileProvider

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.awangbrace.wiznote.data.local.FolderEntity
import com.awangbrace.wiznote.data.local.NoteEntity
import com.awangbrace.wiznote.data.local.TagEntity
import com.awangbrace.wiznote.data.nativecore.NativeAlignment
import com.awangbrace.wiznote.data.repository.SharedImagePayload
import com.awangbrace.wiznote.ui.viewmodel.NoteFilter
import com.awangbrace.wiznote.ui.viewmodel.NoteSortOrder
import com.awangbrace.wiznote.ui.viewmodel.PendingShareDraft
import com.awangbrace.wiznote.ui.viewmodel.ScreenRoute
import com.awangbrace.wiznote.ui.viewmodel.WizUiState
import com.awangbrace.wiznote.ui.viewmodel.WizViewModel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class FolderTreeNode(
    val path: String,
    val name: String,
    val depth: Int,
    val ownNoteCount: Int,
    val totalNoteCount: Int,
    val children: List<FolderTreeNode>
) {
    val hasChildren: Boolean get() = children.isNotEmpty()
}

internal fun buildFolderTree(folders: List<FolderEntity>): List<FolderTreeNode> {
    class MutableNode(
        val path: String,
        val name: String,
        val depth: Int,
        var ownCount: Int = 0,
        val children: LinkedHashMap<String, MutableNode> = linkedMapOf()
    )

    val roots = linkedMapOf<String, MutableNode>()

    for (folder in folders) {
        val segments = folder.path.trim('/').split('/').filter { it.isNotBlank() }
        if (segments.isEmpty()) continue

        var currentMap = roots
        var currentPath = "/"
        var lastNode: MutableNode? = null

        segments.forEachIndexed { idx, seg ->
            currentPath += "$seg/"
            val node = currentMap.getOrPut(currentPath) {
                MutableNode(path = currentPath, name = seg, depth = idx)
            }
            lastNode = node
            currentMap = node.children
        }
        lastNode?.ownCount = folder.noteCount
    }

    fun toImmutable(node: MutableNode): FolderTreeNode {
        val childList = node.children.values
            .sortedBy { it.name.lowercase(Locale.getDefault()) }
            .map { toImmutable(it) }
        val total = node.ownCount + childList.sumOf { it.totalNoteCount }
        return FolderTreeNode(
            path = node.path,
            name = node.name,
            depth = node.depth,
            ownNoteCount = node.ownCount,
            totalNoteCount = total,
            children = childList
        )
    }

    return roots.values
        .sortedBy { it.name.lowercase(Locale.getDefault()) }
        .map { toImmutable(it) }
}

private fun flattenVisibleTree(
    nodes: List<FolderTreeNode>,
    expandedMap: Map<String, Boolean>,
    out: MutableList<FolderTreeNode> = mutableListOf()
): List<FolderTreeNode> {
    for (node in nodes) {
        out.add(node)
        if (node.hasChildren && expandedMap[node.path] == true) {
            flattenVisibleTree(node.children, expandedMap, out)
        }
    }
    return out
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: WizViewModel,
    uiState: WizUiState
) {
    val folders by viewModel.folders.collectAsState()
    val tags by viewModel.tags.collectAsState()
    val groups by viewModel.groups.collectAsState()
    val notes by viewModel.notes.collectAsState()
    val pendingUploadCount by viewModel.pendingUploadCount.collectAsState()
    val context = LocalContext.current
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    var showSearch by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showCreateNoteDialog by remember { mutableStateOf(false) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var createFolderParent by remember { mutableStateOf("/") }
    var renameTargetFolder by remember { mutableStateOf<FolderTreeNode?>(null) }
    var deleteTargetFolder by remember { mutableStateOf<FolderTreeNode?>(null) }
    var transferTargetFolder by remember { mutableStateOf<FolderTreeNode?>(null) }
    var moveTargetNote by remember { mutableStateOf<NoteEntity?>(null) }
    var deleteTargetNote by remember { mutableStateOf<NoteEntity?>(null) }
    var showCreateTagDialog by remember { mutableStateOf(false) }
    var newTagName by remember { mutableStateOf("") }
    var deleteTargetTag by remember { mutableStateOf<TagEntity?>(null) }
    var showTrashDialog by remember { mutableStateOf(false) }
    var showPendingOpsDialog by remember { mutableStateOf(false) }

    val expandedFolders = remember { mutableStateMapOf<String, Boolean>() }
    val folderTree = remember(folders) { buildFolderTree(folders) }
    val visibleNodes = flattenVisibleTree(folderTree, expandedFolders)

    val displayedNotes = uiState.searchResults ?: notes

    LaunchedEffect(uiState.shortcutOpenNewNote) {
        if (uiState.shortcutOpenNewNote) {
            showCreateNoteDialog = true
            viewModel.consumeShortcutNewNote()
        }
    }
    LaunchedEffect(uiState.shortcutOpenSearch) {
        if (uiState.shortcutOpenSearch) {
            showSearch = true
            viewModel.consumeShortcutSearch()
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(modifier = Modifier.width(308.dp)) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = viewModel.sessionStore.displayName.ifBlank { viewModel.sessionStore.userId },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = viewModel.sessionStore.serverUrl,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                HorizontalDivider()

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 8.dp, horizontal = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (uiState.activeGroupName != null) {
                        item {
                            NavigationDrawerItem(
                                icon = { Icon(Icons.Default.Description, null) },
                                label = { Text("返回个人笔记", fontWeight = FontWeight.Medium) },
                                selected = false,
                                onClick = {
                                    viewModel.selectPersonalKb()
                                    scope.launch { drawerState.close() }
                                }
                            )
                        }
                    }
                    item {
                        NavigationDrawerItem(
                            icon = { Icon(Icons.Default.Description, null) },
                            label = {
                                Text(
                                    text = uiState.activeGroupName?.let { "$it · 全部笔记" } ?: "全部笔记",
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            badge = {
                                val total = folderTree.sumOf { it.totalNoteCount }
                                if (total > 0) Text(total.toString())
                            },
                            selected = uiState.activeFilter is NoteFilter.All,
                            onClick = {
                                viewModel.selectCategory(null)
                                scope.launch { drawerState.close() }
                            }
                        )
                    }
                    item {
                        NavigationDrawerItem(
                            icon = { Icon(Icons.Default.Star, null, tint = MaterialTheme.colorScheme.tertiary) },
                            label = { Text("星标收藏", fontWeight = FontWeight.Medium) },
                            selected = uiState.activeFilter is NoteFilter.Starred,
                            onClick = {
                                viewModel.selectStarred()
                                scope.launch { drawerState.close() }
                            }
                        )
                    }

                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "目录（长按可重命名）",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val anyExpanded = expandedFolders.values.any { it }
                            if (folderTree.any { it.hasChildren }) {
                                Text(
                                    text = if (anyExpanded) "全部收起" else "全部展开",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.clickable {
                                        if (anyExpanded) {
                                            expandedFolders.clear()
                                        } else {
                                            fun expandAll(list: List<FolderTreeNode>) {
                                                list.forEach {
                                                    if (it.hasChildren) {
                                                        expandedFolders[it.path] = true
                                                        expandAll(it.children)
                                                    }
                                                }
                                            }
                                            expandAll(folderTree)
                                        }
                                    }
                                )
                            }
                        }
                    }

                    items(visibleNodes, key = { it.path }) { node ->
                        val isExpanded = expandedFolders[node.path] == true
                        val isSelected = uiState.selectedCategory == node.path
                        FolderTreeRow(
                            node = node,
                            isExpanded = isExpanded,
                            isSelected = isSelected,
                            onToggleExpand = {
                                expandedFolders[node.path] = !isExpanded
                            },
                            onSelect = {
                                viewModel.selectCategory(node.path)
                                scope.launch { drawerState.close() }
                            },
                            onLongClick = {
                                renameTargetFolder = node
                            }
                        )
                    }

                    if (groups.isNotEmpty()) {
                        item {
                            Text(
                                text = "共享目录 / 群组",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                        items(groups, key = { "group_${it.kbGuid}" }) { group ->
                            val selected = uiState.activeKbGuid == group.kbGuid
                            NavigationDrawerItem(
                                icon = { Icon(Icons.Default.Groups, null, modifier = Modifier.size(18.dp)) },
                                label = { Text(group.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                badge = if (group.isReadOnly) {
                                    { Text("只读", style = MaterialTheme.typography.labelSmall) }
                                } else null,
                                selected = selected,
                                onClick = {
                                    viewModel.selectGroupKb(group)
                                    scope.launch { drawerState.close() }
                                }
                            )
                        }
                    }

                    if (tags.isNotEmpty()) {
                        item {
                            Text(
                                text = "标签",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                        items(tags, key = { "tag_${it.tagGuid}" }) { tag ->
                            val selected = (uiState.activeFilter as? NoteFilter.Tag)?.tagGuid == tag.tagGuid
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                NavigationDrawerItem(
                                    icon = { Icon(Icons.Default.Label, null, modifier = Modifier.size(18.dp)) },
                                    label = { Text(tag.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    selected = selected,
                                    onClick = {
                                        viewModel.selectTag(tag)
                                        scope.launch { drawerState.close() }
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                if (!uiState.activeGroupReadOnly) {
                                    IconButton(onClick = { deleteTargetTag = tag }) {
                                        Icon(Icons.Default.Delete, contentDescription = "删除标签", modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider()
                NavigationDrawerItem(
                    icon = { Icon(Icons.Default.Delete, null) },
                    label = { Text("回收站") },
                    selected = false,
                    onClick = {
                        scope.launch { drawerState.close() }
                        viewModel.loadTrashedNotes()
                        showTrashDialog = true
                    },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                )
                NavigationDrawerItem(
                    icon = { Icon(Icons.Default.CloudUpload, null) },
                    label = { Text("待同步队列") },
                    badge = run {
                        val badgeCount = maxOf(pendingUploadCount, uiState.pendingOps.size)
                        if (badgeCount > 0) ({ Text(badgeCount.toString()) }) else null
                    },
                    selected = false,
                    onClick = {
                        scope.launch { drawerState.close() }
                        viewModel.loadPendingOps()
                        showPendingOpsDialog = true
                    },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                )
                if (!uiState.activeGroupReadOnly) NavigationDrawerItem(
                    icon = { Icon(Icons.Default.CreateNewFolder, null) },
                    label = { Text("新建文件夹") },
                    selected = false,
                    onClick = {
                        scope.launch { drawerState.close() }
                        createFolderParent = uiState.selectedCategory ?: "/"
                        showCreateFolderDialog = true
                    },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
                if (!uiState.activeGroupReadOnly) NavigationDrawerItem(
                    icon = { Icon(Icons.Default.Label, null) },
                    label = { Text("新建标签") },
                    selected = false,
                    onClick = {
                        scope.launch { drawerState.close() }
                        showCreateTagDialog = true
                    },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                )
                NavigationDrawerItem(
                    icon = { Icon(Icons.Default.Share, null) },
                    label = { Text("导出当前库") },
                    selected = false,
                    onClick = {
                        scope.launch { drawerState.close() }
                        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
                        viewModel.exportActiveKb(exportDir) { file ->
                            runCatching {
                                val uri = FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    file
                                )
                                val send = Intent(Intent.ACTION_SEND).apply {
                                    type = "application/zip"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(send, "导出知识库"))
                            }.onFailure {
                                Toast.makeText(context, "无法分享导出文件: ${it.message}", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                )
                NavigationDrawerItem(
                    icon = { Icon(Icons.Default.Settings, null) },
                    label = { Text("服务器与证书设置") },
                    selected = false,
                    onClick = {
                        scope.launch { drawerState.close() }
                        viewModel.navigateTo(ScreenRoute.SETTINGS)
                    },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }
        }
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        if (showSearch) {
                            OutlinedTextField(
                                value = uiState.searchQuery,
                                onValueChange = { viewModel.updateSearch(it) },
                                placeholder = { Text("搜索笔记标题或正文...") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            val baseTitle = when (val f = uiState.activeFilter) {
                                is NoteFilter.All -> "全部笔记"
                                is NoteFilter.Starred -> "星标收藏"
                                is NoteFilter.Tag -> "# ${f.name}"
                                is NoteFilter.Category -> f.path.trim('/').split('/').lastOrNull { it.isNotBlank() } ?: "全部笔记"
                            }
                            val titleText = uiState.activeGroupName?.let { "$it · $baseTitle" } ?: baseTitle
                            Text(
                                text = titleText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Icon(Icons.Default.Menu, contentDescription = "目录")
                        }
                    },
                    actions = {
                        IconButton(onClick = {
                            if (showSearch) {
                                showSearch = false
                                viewModel.updateSearch("")
                            } else {
                                showSearch = true
                            }
                        }) {
                            Icon(
                                imageVector = if (showSearch) Icons.Default.Close else Icons.Default.Search,
                                contentDescription = "搜索"
                            )
                        }
                        Box {
                            IconButton(onClick = { showSortMenu = true }) {
                                Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "排序")
                            }
                            DropdownMenu(
                                expanded = showSortMenu,
                                onDismissRequest = { showSortMenu = false }
                            ) {
                                NoteSortOrder.entries.forEach { order ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = if (uiState.sortOrder == order) "✓ ${order.label}" else order.label,
                                                fontWeight = if (uiState.sortOrder == order) FontWeight.SemiBold else FontWeight.Normal
                                            )
                                        },
                                        onClick = {
                                            showSortMenu = false
                                            viewModel.setSortOrder(order)
                                        }
                                    )
                                }
                            }
                        }
                        IconButton(onClick = { viewModel.syncAll(full = false) }, enabled = !uiState.isSyncing) {
                            Icon(Icons.Default.Refresh, contentDescription = "增量同步")
                        }
                    }
                )
            },
            floatingActionButton = {
                if (!uiState.activeGroupReadOnly) {
                    FloatingActionButton(onClick = { showCreateNoteDialog = true }) {
                        Icon(Icons.Default.Add, contentDescription = "新建笔记")
                    }
                }
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (uiState.isSyncing) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                if (pendingUploadCount > 0) {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                viewModel.loadPendingOps()
                                showPendingOpsDialog = true
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Default.CloudUpload,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "有 $pendingUploadCount 篇离线编辑待上传，点击立即同步",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                    }
                }

                if (!uiState.errorMessage.isNullOrBlank()) {
                    Text(
                        text = uiState.errorMessage,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                } else if (!uiState.statusMessage.isNullOrBlank()) {
                    Text(
                        text = uiState.statusMessage,
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                    )
                }

                if (displayedNotes.isEmpty() && !uiState.isSyncing) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (uiState.searchQuery.isNotBlank()) "未找到匹配的笔记" else "当前目录下暂无笔记，点击右下角 + 新建",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(displayedNotes, key = { it.docGuid }) { note ->
                            NoteCard(
                                note = note,
                                onClick = { viewModel.openNote(note) },
                                onToggleStar = { viewModel.toggleStar(note) },
                                onMove = { moveTargetNote = note },
                                onDelete = { deleteTargetNote = note }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showCreateNoteDialog) {
        CreateNoteDialog(
            defaultCategory = uiState.selectedCategory ?: folders.firstOrNull()?.path ?: "/My Notes/",
            onDismiss = { showCreateNoteDialog = false },
            onConfirm = { title, category, asMarkdown ->
                showCreateNoteDialog = false
                viewModel.createNewNote(title, category, asMarkdown)
            }
        )
    }

    if (showCreateFolderDialog) {
        CreateFolderDialog(
            defaultParent = createFolderParent,
            onDismiss = { showCreateFolderDialog = false },
            onConfirm = { parent, child ->
                showCreateFolderDialog = false
                viewModel.createFolder(parent, child)
            }
        )
    }

    renameTargetFolder?.let { target ->
        RenameFolderDialog(
            node = target,
            onDismiss = { renameTargetFolder = null },
            onCreateSubfolder = {
                renameTargetFolder = null
                createFolderParent = target.path
                showCreateFolderDialog = true
            },
            onTransferToAccount = {
                renameTargetFolder = null
                transferTargetFolder = target
            },
            onDeleteFolder = if (NativeAlignment.canDeleteFolder(target.path) && !uiState.activeGroupReadOnly) {
                {
                    renameTargetFolder = null
                    deleteTargetFolder = target
                }
            } else {
                null
            },
            onConfirmRename = { newName ->
                renameTargetFolder = null
                viewModel.renameFolder(target.path, newName)
            }
        )
    }

    deleteTargetFolder?.let { folder ->
        AlertDialog(
            onDismissRequest = { deleteTargetFolder = null },
            title = { Text("删除目录「${folder.name}」？") },
            text = { Text("目录会从知识库移除。其中的笔记不会被直接删除，之后可以在全部笔记里找到。") },
            confirmButton = {
                TextButton(onClick = {
                    deleteTargetFolder = null
                    viewModel.deleteFolder(folder.path)
                }) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTargetFolder = null }) { Text("取消") }
            }
        )
    }

    if (showCreateTagDialog) {
        AlertDialog(
            onDismissRequest = { showCreateTagDialog = false },
            title = { Text("新建标签") },
            text = {
                OutlinedTextField(
                    value = newTagName,
                    onValueChange = { newTagName = it },
                    label = { Text("标签名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val name = newTagName
                        newTagName = ""
                        showCreateTagDialog = false
                        viewModel.createTag(name)
                    },
                    enabled = newTagName.isNotBlank()
                ) { Text("创建") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateTagDialog = false }) { Text("取消") }
            }
        )
    }

    deleteTargetTag?.let { tag ->
        AlertDialog(
            onDismissRequest = { deleteTargetTag = null },
            title = { Text("删除标签「${tag.name}」？") },
            text = { Text("只删除标签本身，笔记会保留。") },
            confirmButton = {
                TextButton(onClick = {
                    deleteTargetTag = null
                    viewModel.deleteTag(tag)
                }) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTargetTag = null }) { Text("取消") }
            }
        )
    }

    transferTargetFolder?.let { folder ->
        val otherAccounts = remember { viewModel.getOtherSavedAccounts() }
        var selectedAccount by remember { mutableStateOf(otherAccounts.firstOrNull()) }
        var targetParent by remember { mutableStateOf("/") }
        var targetFolders by remember { mutableStateOf<List<String>>(listOf("/", "/My Notes/")) }
        var isMoveMode by remember { mutableStateOf(false) }

        LaunchedEffect(selectedAccount?.id) {
            val acc = selectedAccount ?: return@LaunchedEffect
            viewModel.loadTargetAccountFolders(acc) { loaded ->
                targetFolders = (listOf("/") + loaded).distinct()
            }
        }

        AlertDialog(
            onDismissRequest = { transferTargetFolder = null },
            title = { Text("复制 / 移动目录「${folder.name}」") },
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
                            value = targetParent,
                            onValueChange = { targetParent = it },
                            label = { Text("目标父目录") },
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
                            Text("移动（删除源目录笔记）", modifier = Modifier.clickable { isMoveMode = true })
                        }
                    }
                }
            },
            confirmButton = {
                if (otherAccounts.isNotEmpty()) {
                    TextButton(
                        onClick = {
                            val acc = selectedAccount ?: return@TextButton
                            transferTargetFolder = null
                            viewModel.transferFolderToAccount(
                                srcCategory = folder.path,
                                target = acc,
                                targetParentCategory = targetParent,
                                move = isMoveMode
                            )
                        }
                    ) { Text(if (isMoveMode) "移动" else "复制") }
                }
            },
            dismissButton = {
                TextButton(onClick = { transferTargetFolder = null }) { Text("取消") }
            }
        )
    }

    moveTargetNote?.let { target ->
        MoveNoteFolderDialog(
            noteTitle = target.title,
            currentCategory = target.category,
            folders = folders.map { it.path }.distinct().sorted(),
            onDismiss = { moveTargetNote = null },
            onSelectFolder = { dest ->
                moveTargetNote = null
                viewModel.moveNote(target.docGuid, dest)
            }
        )
    }

    deleteTargetNote?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTargetNote = null },
            title = { Text("删除笔记") },
            text = { Text("确定要删除「${target.title}」吗？") },
            confirmButton = {
                TextButton(onClick = {
                    deleteTargetNote = null
                    viewModel.deleteNoteById(target.docGuid)
                }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTargetNote = null }) { Text("取消") }
            }
        )
    }

    if (showTrashDialog) {
        AlertDialog(
            onDismissRequest = { showTrashDialog = false },
            title = { Text("回收站 (${uiState.trashedNotes.size})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (uiState.isTrashLoading) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    if (uiState.trashedNotes.isEmpty() && !uiState.isTrashLoading) {
                        Text(
                            "回收站为空",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    } else {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.height(300.dp)
                        ) {
                            items(uiState.trashedNotes, key = { "${it.kbId}:${it.noteId}" }) { item ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(10.dp)) {
                                        Text(
                                            item.title.ifBlank { "无标题" },
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            item.folderPath,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            TextButton(
                                                enabled = !uiState.isTrashLoading && !uiState.activeGroupReadOnly,
                                                onClick = { viewModel.restoreTrashedNote(item.kbId, item.noteId) }
                                            ) {
                                                Text("恢复")
                                            }
                                            TextButton(
                                                enabled = !uiState.isTrashLoading && !uiState.activeGroupReadOnly,
                                                onClick = { viewModel.purgeTrashedNote(item.kbId, item.noteId) }
                                            ) {
                                                Text("彻底删除", color = MaterialTheme.colorScheme.error)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.loadTrashedNotes() }) { Text("刷新") }
            },
            dismissButton = {
                TextButton(onClick = { showTrashDialog = false }) { Text("关闭") }
            }
        )
    }

    if (showPendingOpsDialog) {
        AlertDialog(
            onDismissRequest = { showPendingOpsDialog = false },
            title = { Text("待同步队列 (${uiState.pendingOps.size})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (uiState.isPendingOpsLoading) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    if (uiState.pendingOps.isEmpty() && !uiState.isPendingOpsLoading) {
                        Text(
                            "当前没有待同步任务，所有修改已与服务器同步。",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    } else {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.height(300.dp)
                        ) {
                            items(uiState.pendingOps, key = { it.opId }) { op ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(10.dp)) {
                                        Text(
                                            "${op.opType} · ${op.entityType}",
                                            fontWeight = FontWeight.SemiBold,
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                        Text(
                                            "对象：${op.entityId} · 重试次数：${op.retryCount}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        op.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                                            Text(
                                                "最近错误：$err",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.error,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            TextButton(
                                                enabled = !uiState.isPendingOpsLoading,
                                                onClick = { viewModel.retryPendingOp(op.opId) }
                                            ) {
                                                Text("重试")
                                            }
                                            TextButton(
                                                enabled = !uiState.isPendingOpsLoading,
                                                onClick = { viewModel.discardPendingOp(op.opId) }
                                            ) {
                                                Text("丢弃", color = MaterialTheme.colorScheme.error)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !uiState.isPendingOpsLoading,
                    onClick = { viewModel.flushAllPendingOps() }
                ) {
                    Text("立即全部同步")
                }
            },
            dismissButton = {
                TextButton(onClick = { showPendingOpsDialog = false }) { Text("关闭") }
            }
        )
    }

    val homeContext = LocalContext.current
    uiState.pendingShareDraft?.let { draft ->
        ShareQuickCaptureDialog(
            draft = draft,
            folders = folders.map { it.path }.distinct().sorted().ifEmpty { listOf("/My Notes/") },
            defaultCategory = uiState.selectedCategory ?: "/My Notes/",
            onRetryClip = { url -> viewModel.clipPendingShareUrl(url, homeContext) },
            onUseRawText = { viewModel.restoreRawShareText() },
            onDismiss = { viewModel.dismissShareDraft() },
            onSave = { title, category, body, images, remoteImgs, srcUrl, localizeImgs ->
                viewModel.saveSharedQuickNote(
                    title = title,
                    category = category,
                    markdownBody = body,
                    images = images,
                    remoteImageUrls = remoteImgs,
                    sourcePageUrl = srcUrl,
                    localizeRemoteImages = localizeImgs,
                    openAfterSave = true
                )
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderTreeRow(
    node: FolderTreeNode,
    isExpanded: Boolean,
    isSelected: Boolean,
    onToggleExpand: () -> Unit,
    onSelect: () -> Unit,
    onLongClick: () -> Unit
) {
    val bgColor = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
    val contentColor = if (isSelected) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val indentDp = (node.depth * 18).dp

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(bgColor)
            .combinedClickable(onClick = onSelect, onLongClick = onLongClick)
            .padding(start = 6.dp + indentDp, end = 14.dp, top = 6.dp, bottom = 6.dp)
    ) {
        if (node.depth > 0) {
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .height(18.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            )
            Spacer(modifier = Modifier.width(6.dp))
        }

        if (node.hasChildren) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(onClick = onToggleExpand)
            ) {
                Icon(
                    imageVector = if (isExpanded) Icons.Default.ExpandMore else Icons.Default.ChevronRight,
                    contentDescription = if (isExpanded) "收起子目录" else "展开子目录",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        } else {
            Spacer(modifier = Modifier.width(28.dp))
        }

        Icon(
            imageVector = if (node.hasChildren && isExpanded) Icons.Default.FolderOpen else Icons.Default.Folder,
            contentDescription = null,
            tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )

        Spacer(modifier = Modifier.width(10.dp))

        Text(
            text = node.name,
            color = contentColor,
            style = if (node.depth == 0) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
            fontWeight = if (node.depth == 0 || isSelected) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )

        if (node.totalNoteCount > 0) {
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                else MaterialTheme.colorScheme.surfaceVariant
            ) {
                Text(
                    text = node.totalNoteCount.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun NoteCard(
    note: NoteEntity,
    onClick: () -> Unit,
    onToggleStar: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val dateStr = remember(note.modified) {
        if (note.modified > 0) {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(note.modified))
        } else {
            ""
        }
    }

    Card(
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = note.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (note.hasPendingUpload) {
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Default.CloudUpload,
                        contentDescription = "待上传",
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(16.dp)
                    )
                }
                if (note.attachmentCount > 0) {
                    Icon(
                        imageVector = Icons.Default.AttachFile,
                        contentDescription = "附件",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                }
                IconButton(onClick = onToggleStar, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = if (note.isStarred) Icons.Default.Star else Icons.Default.StarBorder,
                        contentDescription = "星标",
                        tint = if (note.isStarred) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
                if (note.isMarkdown) {
                    Spacer(modifier = Modifier.width(4.dp))
                    AssistChip(
                        onClick = onClick,
                        label = { Text("MD", style = MaterialTheme.typography.labelSmall) }
                    )
                }
                Box {
                    IconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Default.MoreVert, contentDescription = "更多操作", modifier = Modifier.size(18.dp))
                    }
                    DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.DriveFileMove, null) },
                            text = { Text("移动到目录") },
                            onClick = {
                                menuExpanded = false
                                onMove()
                            }
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error) },
                            text = { Text("删除笔记", color = MaterialTheme.colorScheme.error) },
                            onClick = {
                                menuExpanded = false
                                onDelete()
                            }
                        )
                    }
                }
            }

            if (note.abstractText.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = note.abstractText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(end = 8.dp)
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 8.dp)
            ) {
                Text(
                    text = note.category.trim('/').replace("/", " / ").ifBlank { "根目录" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = dateStr,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun RenameFolderDialog(
    node: FolderTreeNode,
    onDismiss: () -> Unit,
    onCreateSubfolder: () -> Unit,
    onTransferToAccount: () -> Unit,
    onDeleteFolder: (() -> Unit)? = null,
    onConfirmRename: (String) -> Unit
) {
    var newName by remember { mutableStateOf(node.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("管理目录「${node.name}」") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("重命名为") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                TextButton(onClick = onCreateSubfolder) {
                    Icon(Icons.Default.CreateNewFolder, null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("在此目录下新建子文件夹")
                }
                TextButton(onClick = onTransferToAccount) {
                    Icon(Icons.AutoMirrored.Filled.DriveFileMove, null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("复制 / 移动到其他账号...")
                }
                if (onDeleteFolder != null) {
                    TextButton(onClick = onDeleteFolder) {
                        Icon(Icons.Default.Delete, null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("删除此目录", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirmRename(newName) },
                enabled = newName.isNotBlank() && newName != node.name
            ) {
                Text("保存名称")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
fun MoveNoteFolderDialog(
    noteTitle: String,
    currentCategory: String,
    folders: List<String>,
    onDismiss: () -> Unit,
    onSelectFolder: (String) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("移动「$noteTitle」至目录", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.height(300.dp)
            ) {
                items(folders) { path ->
                    val selected = path == currentCategory
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (selected) MaterialTheme.colorScheme.primaryContainer
                                else Color.Transparent
                            )
                            .clickable { onSelectFolder(path) }
                            .padding(horizontal = 10.dp, vertical = 10.dp)
                    ) {
                        Icon(Icons.Default.Folder, null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = path.trim('/').replace("/", " / ").ifBlank { "/" },
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun ShareQuickCaptureDialog(
    draft: PendingShareDraft,
    folders: List<String>,
    defaultCategory: String,
    onRetryClip: (String) -> Unit,
    onUseRawText: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (
        title: String,
        category: String,
        body: String,
        images: List<SharedImagePayload>,
        remoteImageUrls: List<String>,
        sourcePageUrl: String?,
        localizeRemoteImages: Boolean
    ) -> Unit
) {
    val context = LocalContext.current
    var title by remember(draft.suggestedTitle) { mutableStateOf(draft.suggestedTitle) }
    var category by remember(defaultCategory) { mutableStateOf(defaultCategory) }
    var body by remember(draft.textBody) { mutableStateOf(draft.textBody) }
    var localizeRemoteImages by remember(draft.detectedUrl) { mutableStateOf(true) }
    var folderMenuExpanded by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (draft.detectedUrl != null) "微信 / 网页剪藏保存" else "速记保存到 WizNote") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (draft.isClipping) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        androidx.compose.material3.CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                        Text(
                            text = draft.clipStatus ?: "正在抓取微信/网页正文...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                } else if (!draft.clipError.isNullOrBlank()) {
                    Text(
                        text = draft.clipError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                } else if (!draft.clipStatus.isNullOrBlank()) {
                    Text(
                        text = draft.clipStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                if (draft.detectedUrl != null && !draft.isClipping) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { onRetryClip(draft.detectedUrl) }) {
                            Text("重新抓取正文")
                        }
                        if (draft.textBody != draft.originalTextBody) {
                            TextButton(onClick = onUseRawText) {
                                Text("仅保留链接")
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("笔记标题 (.md)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Box {
                    OutlinedTextField(
                        value = category,
                        onValueChange = { category = it },
                        label = { Text("保存目录") },
                        singleLine = true,
                        trailingIcon = {
                            IconButton(onClick = { folderMenuExpanded = true }) {
                                Icon(Icons.Default.Edit, contentDescription = "选择目录")
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    DropdownMenu(
                        expanded = folderMenuExpanded,
                        onDismissRequest = { folderMenuExpanded = false }
                    ) {
                        folders.forEach { path ->
                            DropdownMenuItem(
                                text = { Text(path.trim('/').replace("/", " / ")) },
                                onClick = {
                                    category = path
                                    folderMenuExpanded = false
                                }
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = body,
                    onValueChange = { body = it },
                    label = { Text("正文内容（标准 Markdown）") },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth()
                )
                if (draft.clippedRemoteImages.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { localizeRemoteImages = !localizeRemoteImages }
                    ) {
                        androidx.compose.material3.Checkbox(
                            checked = localizeRemoteImages,
                            onCheckedChange = { localizeRemoteImages = it }
                        )
                        Text(
                            text = "本地化保存 ${draft.clippedRemoteImages.size} 张文章图片（防外链失效）",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                if (draft.imageUris.isNotEmpty()) {
                    Text(
                        text = "已附带 ${draft.imageUris.size} 张分享图片（保存时自动上传并嵌入正文）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !draft.isClipping,
                onClick = {
                    val payloads = draft.imageUris.mapIndexedNotNull { idx, uri ->
                        runCatching {
                            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            if (bytes != null) {
                                val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
                                val ext = mime.substringAfter("/", "jpg")
                                SharedImagePayload(
                                    fileName = "share_${System.currentTimeMillis()}_$idx.$ext",
                                    mimeType = mime,
                                    bytes = bytes
                                )
                            } else null
                        }.getOrNull()
                    }
                    onSave(
                        title.ifBlank { draft.suggestedTitle },
                        category,
                        body,
                        payloads,
                        draft.clippedRemoteImages,
                        draft.detectedUrl,
                        localizeRemoteImages
                    )
                }
            ) {
                Text("立即保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun CreateNoteDialog(
    defaultCategory: String,
    onDismiss: () -> Unit,
    onConfirm: (title: String, category: String, asMarkdown: Boolean) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var category by remember { mutableStateOf(defaultCategory) }
    var asMarkdown by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新建笔记") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("标题") },
                    placeholder = { Text("例如：周报.md") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = category,
                    onValueChange = { category = it },
                    label = { Text("目录") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = asMarkdown, onCheckedChange = { asMarkdown = it })
                    Text("Markdown 笔记（自动附加 .md 后缀）")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(title, category, asMarkdown) }) {
                Text("创建")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun CreateFolderDialog(
    defaultParent: String,
    onDismiss: () -> Unit,
    onConfirm: (parent: String, child: String) -> Unit
) {
    var parent by remember { mutableStateOf(defaultParent) }
    var child by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新建文件夹") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = parent,
                    onValueChange = { parent = it },
                    label = { Text("父目录") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = child,
                    onValueChange = { child = it },
                    label = { Text("文件夹名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(parent, child) },
                enabled = child.isNotBlank()
            ) {
                Text("创建")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
