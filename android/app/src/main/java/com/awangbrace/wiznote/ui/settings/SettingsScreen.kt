package com.awangbrace.wiznote.ui.settings

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.awangbrace.wiznote.ui.viewmodel.ScreenRoute
import com.awangbrace.wiznote.ui.viewmodel.WizUiState
import com.awangbrace.wiznote.ui.viewmodel.WizViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: WizViewModel,
    uiState: WizUiState
) {
    val context = LocalContext.current
    var serverUrl by remember { mutableStateOf(viewModel.sessionStore.serverUrl) }
    var trustSelfSigned by remember { mutableStateOf(viewModel.sessionStore.trustSelfSigned) }
    var forcePrivateServer by remember { mutableStateOf(viewModel.sessionStore.forcePrivateServerUrl) }
    var customCaPem by remember { mutableStateOf(viewModel.sessionStore.customCaPem.orEmpty()) }
    LaunchedEffect(Unit) { viewModel.refreshResourceCacheStats() }

    var biometricEnabled by remember { mutableStateOf(viewModel.sessionStore.biometricLockEnabled) }

    val pemPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val text = context.contentResolver.openInputStream(uri)
                ?.bufferedReader()
                ?.use { it.readText() }
            if (!text.isNullOrBlank()) {
                customCaPem = text
            }
        }
    }

    BackHandler {
        viewModel.navigateTo(ScreenRoute.HOME)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("服务器与证书设置") },
                navigationIcon = {
                    IconButton(onClick = { viewModel.navigateTo(ScreenRoute.HOME) }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            OutlinedTextField(
                value = serverUrl,
                onValueChange = { serverUrl = it },
                label = { Text("私有服务器地址") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("信任私有服务器自签名证书", fontWeight = FontWeight.Medium)
                    Text("仅对当前服务器 IP/域名生效", style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = trustSelfSigned, onCheckedChange = { trustSelfSigned = it })
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("强制使用当前地址访问知识库", fontWeight = FontWeight.Medium)
                    Text("覆盖服务端返回的 kbServer", style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = forcePrivateServer, onCheckedChange = { forcePrivateServer = it })
            }

            OutlinedTextField(
                value = customCaPem,
                onValueChange = { customCaPem = it },
                label = { Text("私有 CA 证书 PEM（对应 WizNotePlus private-ca.pem）") },
                minLines = 4,
                maxLines = 8,
                modifier = Modifier.fillMaxWidth()
            )

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = { pemPicker.launch(arrayOf("*/*")) }) {
                    Text("从文件导入 .pem")
                }
                Button(onClick = {
                    viewModel.updateTlsSettings(
                        serverUrl = serverUrl,
                        trustSelfSigned = trustSelfSigned,
                        forcePrivateServerUrl = forcePrivateServer,
                        customCaPem = customCaPem.ifBlank { null }
                    )
                }) {
                    Text("保存配置")
                }
            }

            if (!uiState.statusMessage.isNullOrBlank()) {
                Text(
                    text = uiState.statusMessage,
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("应用生物识别锁（指纹 / 面容 / 锁屏密码）", fontWeight = FontWeight.Medium)
                    Text("打开应用时验证身份以保护隐私笔记", style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = biometricEnabled,
                    onCheckedChange = {
                        biometricEnabled = it
                        viewModel.sessionStore.biometricLockEnabled = it
                    }
                )
            }

            HorizontalDivider()

            val savedAccounts = remember(uiState.statusMessage) { viewModel.getSavedAccounts() }
            Text(
                text = "多账号管理（已保存 ${savedAccounts.size} 个）",
                style = MaterialTheme.typography.titleSmall
            )
            if (savedAccounts.isEmpty()) {
                Text(
                    text = "登录新账号后会自动加入此列表，用于快捷切换和跨账号复制/移动笔记。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                savedAccounts.forEach { acc ->
                    val isCurrent = acc.id == viewModel.sessionStore.currentAccountId
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = acc.label,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            if (isCurrent) {
                                Text(
                                    text = "当前账号",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        if (!isCurrent) {
                            TextButton(onClick = { viewModel.switchToAccount(acc) }) {
                                Text("切换")
                            }
                            TextButton(onClick = { viewModel.removeSavedAccount(acc.id) }) {
                                Text("移除", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }

            HorizontalDivider()

            Text(
                text = "本地离线缓存：已缓存 ${uiState.cachedNoteCount} 篇笔记",
                style = MaterialTheme.typography.bodyMedium
            )

            val cacheSizeText = when {
                uiState.resourceCacheBytes < 1024L -> "${uiState.resourceCacheBytes} B"
                uiState.resourceCacheBytes < 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f KB", uiState.resourceCacheBytes / 1024.0)
                else -> String.format(java.util.Locale.US, "%.2f MB", uiState.resourceCacheBytes / (1024.0 * 1024.0))
            }
            Text(
                text = "离线图片/资源缓存：${uiState.resourceCacheFileCount} 个文件（$cacheSizeText）",
                style = MaterialTheme.typography.bodyMedium
            )

            OutlinedButton(
                onClick = { viewModel.clearResourceCache() },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("清理图片/资源缓存")
            }

            OutlinedButton(
                onClick = { viewModel.clearLocalCache() },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("清除本地缓存")
            }

            Spacer(modifier = Modifier.height(8.dp))

            Button(
                onClick = { viewModel.logout() },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("退出登录")
            }
        }
    }
}
