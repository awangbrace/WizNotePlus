package com.awangbrace.wiznote

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.awangbrace.wiznote.ui.editor.NoteEditorScreen
import com.awangbrace.wiznote.ui.home.HomeScreen
import com.awangbrace.wiznote.ui.login.LoginScreen
import com.awangbrace.wiznote.ui.settings.SettingsScreen
import com.awangbrace.wiznote.ui.theme.WizNoteTheme
import com.awangbrace.wiznote.ui.viewmodel.PendingShareDraft
import com.awangbrace.wiznote.ui.viewmodel.ScreenRoute
import com.awangbrace.wiznote.ui.viewmodel.WizViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : FragmentActivity() {

    private val viewModel: WizViewModel by viewModels {
        val app = application as WizNoteApp
        WizViewModel.Factory(
            sessionStore = app.sessionStore,
            httpFactory = app.httpFactory,
            repository = app.repository
        )
    }

    private var isUnlocked by mutableStateOf(true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as WizNoteApp
        if (app.sessionStore.biometricLockEnabled && app.sessionStore.isLoggedIn) {
            isUnlocked = false
            promptBiometricUnlock()
        }

        handleIncomingIntent(intent)

        setContent {
            WizNoteTheme {
                if (!isUnlocked) {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(56.dp)
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = "WizNote Plus 已锁定",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(20.dp))
                            Button(onClick = { promptBiometricUnlock() }) {
                                Text("指纹 / 面容解锁")
                            }
                        }
                    }
                } else {
                    val uiState by viewModel.uiState.collectAsState()
                    when (uiState.route) {
                        ScreenRoute.LOGIN -> LoginScreen(viewModel = viewModel, uiState = uiState)
                        ScreenRoute.HOME -> HomeScreen(viewModel = viewModel, uiState = uiState)
                        ScreenRoute.EDITOR -> NoteEditorScreen(viewModel = viewModel, uiState = uiState)
                        ScreenRoute.SETTINGS -> SettingsScreen(viewModel = viewModel, uiState = uiState)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun promptBiometricUnlock() {
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        val manager = BiometricManager.from(this)
        if (manager.canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            isUnlocked = true
            return
        }
        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(
            this,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    isUnlocked = true
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("解锁 WizNote Plus")
            .setSubtitle("验证身份以访问你的私有笔记")
            .setAllowedAuthenticators(authenticators)
            .build()
        prompt.authenticate(info)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            ACTION_NEW_MD_NOTE -> {
                if (viewModel.sessionStore.isLoggedIn) {
                    viewModel.requestShortcutNewNote()
                }
                return
            }
            ACTION_SEARCH_NOTES -> {
                if (viewModel.sessionStore.isLoggedIn) {
                    viewModel.requestShortcutSearch()
                }
                return
            }
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> handleShareIntent(intent)
        }
    }

    private fun handleShareIntent(intent: Intent) {
        val action = intent.action ?: return
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty().trim()
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty().trim()

        val imageUris = mutableListOf<Uri>()
        if (action == Intent.ACTION_SEND) {
            val uri = getParcelableExtraCompat(intent, Intent.EXTRA_STREAM, Uri::class.java)
            if (uri != null) imageUris.add(uri)
        } else if (action == Intent.ACTION_SEND_MULTIPLE) {
            val list = getParcelableArrayListExtraCompat(intent, Intent.EXTRA_STREAM, Uri::class.java)
            if (list != null) imageUris.addAll(list)
        }

        if (subject.isBlank() && sharedText.isBlank() && imageUris.isEmpty()) return

        val timestamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault()).format(Date())
        val firstLine = sharedText.lineSequence().firstOrNull { it.isNotBlank() }?.take(24).orEmpty()
        val rawTitle = when {
            subject.isNotBlank() -> subject.take(40)
            firstLine.isNotBlank() && !firstLine.startsWith("http") -> firstLine
            else -> "速记_$timestamp"
        }.replace("/", "_")
        val suggestedTitle = if (rawTitle.endsWith(".md", ignoreCase = true)) rawTitle else "$rawTitle.md"

        val formattedBody = buildString {
            if (subject.isNotBlank()) {
                append("# ").append(subject).append("\n\n")
            }
            if (sharedText.isNotBlank()) {
                append(sharedText).append("\n")
            }
        }

        viewModel.receiveShareDraft(
            PendingShareDraft(
                suggestedTitle = suggestedTitle,
                textBody = formattedBody,
                imageUris = imageUris
            ),
            context = applicationContext
        )
    }

    @Suppress("DEPRECATION")
    private fun <T : Parcelable> getParcelableExtraCompat(intent: Intent, name: String, clazz: Class<T>): T? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(name, clazz)
        } else {
            intent.getParcelableExtra(name) as? T
        }

    @Suppress("DEPRECATION")
    private fun <T : Parcelable> getParcelableArrayListExtraCompat(
        intent: Intent,
        name: String,
        clazz: Class<T>
    ): ArrayList<T>? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(name, clazz)
        } else {
            intent.getParcelableArrayListExtra(name)
        }

    companion object {
        const val ACTION_NEW_MD_NOTE = "com.awangbrace.wiznote.ACTION_NEW_MD_NOTE"
        const val ACTION_SEARCH_NOTES = "com.awangbrace.wiznote.ACTION_SEARCH_NOTES"
    }
}
