package com.awangbrace.wiznote.data.local

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.awangbrace.wiznote.BuildConfig
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

data class SavedAccount(
    val id: String,
    val serverUrl: String,
    val kbServerUrl: String = "",
    val userId: String,
    val password: String,
    val displayName: String = "",
    val token: String? = null,
    val kbGuid: String = "",
    val forcePrivateServerUrl: Boolean = true,
    val trustSelfSigned: Boolean = true
) {
    val label: String
        get() = buildString {
            append(displayName.ifBlank { userId })
            if (serverUrl.isNotBlank()) {
                append(" (")
                append(serverUrl.removePrefix("https://").removePrefix("http://"))
                append(")")
            }
        }
}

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

    val currentAccountId: String
        get() = accountIdFor(serverUrl, userId)

    private val gson = Gson()

    fun getSavedAccounts(): List<SavedAccount> {
        val raw = prefs.getString(KEY_SAVED_ACCOUNTS, null) ?: return emptyList()
        return runCatching {
            val type = object : TypeToken<List<SavedAccount>>() {}.type
            gson.fromJson<List<SavedAccount>>(raw, type) ?: emptyList()
        }.getOrDefault(emptyList())
    }

    fun getOtherSavedAccounts(): List<SavedAccount> {
        val curId = currentAccountId
        return getSavedAccounts().filter { it.id != curId }
    }

    fun saveOrUpdateCurrentAccount() {
        if (userId.isBlank() || serverUrl.isBlank()) return
        upsertSavedAccount(
            SavedAccount(
                id = currentAccountId,
                serverUrl = serverUrl,
                kbServerUrl = kbServerUrl,
                userId = userId,
                password = password,
                displayName = displayName,
                token = token,
                kbGuid = kbGuid,
                forcePrivateServerUrl = forcePrivateServerUrl,
                trustSelfSigned = trustSelfSigned
            )
        )
    }

    fun upsertSavedAccount(account: SavedAccount) {
        val updated = getSavedAccounts()
            .filterNot { it.id == account.id }
            .toMutableList()
        updated.add(0, account)
        prefs.edit().putString(KEY_SAVED_ACCOUNTS, gson.toJson(updated)).apply()
    }

    fun removeSavedAccount(accountId: String) {
        val updated = getSavedAccounts().filterNot { it.id == accountId }
        prefs.edit().putString(KEY_SAVED_ACCOUNTS, gson.toJson(updated)).apply()
    }

    fun activateSavedAccount(account: SavedAccount) {
        prefs.edit().apply {
            putString(KEY_SERVER_URL, account.serverUrl.trim().trimEnd('/'))
            putString(KEY_KB_SERVER_URL, account.kbServerUrl.trim().trimEnd('/'))
            putString(KEY_USER_ID, account.userId.trim())
            putString(KEY_PASSWORD, account.password)
            putString(KEY_DISPLAY_NAME, account.displayName)
            putString(KEY_TOKEN, account.token)
            putString(KEY_KB_GUID, account.kbGuid)
            putBoolean(KEY_FORCE_PRIVATE_SERVER, account.forcePrivateServerUrl)
            putBoolean(KEY_TRUST_SELF_SIGNED, account.trustSelfSigned)
        }.apply()
    }

    companion object {
        fun accountIdFor(serverUrl: String, userId: String): String =
            "${serverUrl.trim().trimEnd('/').lowercase()}|${userId.trim().lowercase()}"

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
        private const val KEY_SAVED_ACCOUNTS = "saved_accounts_json"
    }
}
