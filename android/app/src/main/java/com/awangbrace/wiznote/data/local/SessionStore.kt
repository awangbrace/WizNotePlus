package com.awangbrace.wiznote.data.local

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.awangbrace.wiznote.BuildConfig

class SessionStore(context: Context) {

    private val prefs: SharedPreferences = runCatching {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "wiznote_secure_prefs",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }.getOrElse {
        context.getSharedPreferences("wiznote_fallback_prefs", Context.MODE_PRIVATE)
    }

    var serverUrl: String
        get() = prefs.getString(KEY_SERVER_URL, BuildConfig.DEFAULT_SERVER_URL)
            ?.trimEnd('/')
            ?.ifBlank { BuildConfig.DEFAULT_SERVER_URL }
            ?: BuildConfig.DEFAULT_SERVER_URL
        set(value) {
            prefs.edit().putString(KEY_SERVER_URL, value.trim().trimEnd('/')).apply()
        }

    var kbServerUrl: String
        get() = prefs.getString(KEY_KB_SERVER_URL, "")?.trimEnd('/') ?: ""
        set(value) {
            prefs.edit().putString(KEY_KB_SERVER_URL, value.trim().trimEnd('/')).apply()
        }

    /**
     * Self-hosted wizserver Docker instances behind a private IP:port often return an internal
     * kbServer URL (e.g. http://localhost or missing port). Enabling this forces /ks/... calls
     * to use the user-configured serverUrl.
     */
    var forcePrivateServerUrl: Boolean
        get() = prefs.getBoolean(KEY_FORCE_PRIVATE_SERVER, true)
        set(value) {
            prefs.edit().putBoolean(KEY_FORCE_PRIVATE_SERVER, value).apply()
        }

    var trustSelfSigned: Boolean
        get() = prefs.getBoolean(KEY_TRUST_SELF_SIGNED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_TRUST_SELF_SIGNED, value).apply()
        }

    var customCaPem: String?
        get() = prefs.getString(KEY_CUSTOM_CA_PEM, null)
        set(value) {
            prefs.edit().putString(KEY_CUSTOM_CA_PEM, value?.trim()?.ifBlank { null }).apply()
        }

    var userId: String
        get() = prefs.getString(KEY_USER_ID, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_USER_ID, value.trim()).apply()
        }

    var password: String
        get() = prefs.getString(KEY_PASSWORD, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_PASSWORD, value).apply()
        }

    var displayName: String
        get() = prefs.getString(KEY_DISPLAY_NAME, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_DISPLAY_NAME, value).apply()
        }

    var token: String?
        get() = prefs.getString(KEY_TOKEN, null)
        set(value) {
            prefs.edit().putString(KEY_TOKEN, value).apply()
        }

    var kbGuid: String
        get() = prefs.getString(KEY_KB_GUID, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_KB_GUID, value).apply()
        }

    val effectiveKbBaseUrl: String
        get() = if (forcePrivateServerUrl || kbServerUrl.isBlank()) {
            serverUrl
        } else {
            kbServerUrl
        }

    var biometricLockEnabled: Boolean
        get() = prefs.getBoolean(KEY_BIOMETRIC_LOCK, false)
        set(value) {
            prefs.edit().putBoolean(KEY_BIOMETRIC_LOCK, value).apply()
        }

    val isLoggedIn: Boolean
        get() = !token.isNullOrBlank() && kbGuid.isNotBlank()

    fun clearSession(keepServerAndAccount: Boolean = true) {
        prefs.edit().apply {
            remove(KEY_TOKEN)
            remove(KEY_KB_GUID)
            remove(KEY_KB_SERVER_URL)
            if (!keepServerAndAccount) {
                remove(KEY_USER_ID)
                remove(KEY_PASSWORD)
                remove(KEY_DISPLAY_NAME)
            }
        }.apply()
    }

    companion object {
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_KB_SERVER_URL = "kb_server_url"
        private const val KEY_FORCE_PRIVATE_SERVER = "force_private_server"
        private const val KEY_TRUST_SELF_SIGNED = "trust_self_signed"
        private const val KEY_CUSTOM_CA_PEM = "custom_ca_pem"
        private const val KEY_USER_ID = "user_id"
        private const val KEY_PASSWORD = "password"
        private const val KEY_DISPLAY_NAME = "display_name"
        private const val KEY_TOKEN = "token"
        private const val KEY_KB_GUID = "kb_guid"
        private const val KEY_BIOMETRIC_LOCK = "biometric_lock"
    }
}
