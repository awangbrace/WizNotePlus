package com.awangbrace.wiznote.data.nativecore

import android.content.Context
import android.util.Base64
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.lang.reflect.Type
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Shared Rust `note-core` JNI client for Android.
 *
 * All heavy I/O and SQLite/sync operations execute on [Dispatchers.IO] via the
 * Rust `note-core-jni` shared library (`libnote_core_jni.so`), keeping PC and
 * Android protocol/sync behavior strictly unified.
 */
object NativeNoteCore {
    private val gson = Gson()
    private val initStarted = AtomicBoolean(false)

    @Volatile
    private var initDeferred: CompletableDeferred<Boolean> = CompletableDeferred()

    @Volatile
    var isLibraryLoaded: Boolean = false
        private set

    @Volatile
    var loadError: String? = null
        private set

    @Volatile
    var isInitialized: Boolean = false
        private set

    init {
        try {
            System.loadLibrary("note_core_jni")
            isLibraryLoaded = true
        } catch (t: Throwable) {
            isLibraryLoaded = false
            loadError = t.message ?: t::class.java.simpleName
        }
    }

    @JvmStatic
    private external fun nativeInit(dbPath: String): String

    @JvmStatic
    private external fun nativeInvoke(method: String, payloadJson: String): String

    internal fun <T> parseEnvelope(rawJson: String, dataType: Type): T {
        val env = gson.fromJson(rawJson, NativeRpcEnvelope::class.java)
            ?: throw NativeCoreException("Empty response from native core")
        if (!env.ok) {
            throw NativeCoreException(env.error ?: "Native core call failed")
        }
        return gson.fromJson(env.data, dataType)
    }

    internal fun <T> parseNullableEnvelope(rawJson: String, dataType: Type): T? {
        val env = gson.fromJson(rawJson, NativeRpcEnvelope::class.java)
            ?: throw NativeCoreException("Empty response from native core")
        if (!env.ok) {
            throw NativeCoreException(env.error ?: "Native core call failed")
        }
        val data = env.data
        if (data == null || data.isJsonNull) return null
        return gson.fromJson(data, dataType)
    }

    internal fun parseVoidEnvelope(rawJson: String) {
        val env = gson.fromJson(rawJson, NativeRpcEnvelope::class.java)
            ?: throw NativeCoreException("Empty response from native core")
        if (!env.ok) {
            throw NativeCoreException(env.error ?: "Native core call failed")
        }
    }

    private suspend fun awaitReady() {
        if (!isLibraryLoaded) {
            throw NativeCoreException(
                "libnote_core_jni.so is not loaded (${loadError ?: "unavailable"})"
            )
        }
        if (isInitialized) return
        if (initStarted.get()) {
            val ready = withTimeoutOrNull(10_000L) { initDeferred.await() } ?: false
            if (ready && isInitialized) return
        }
        throw NativeCoreException("note-core is not initialized; call NativeNoteCore.init(context) first")
    }

    suspend fun init(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (!isLibraryLoaded) {
            initDeferred.complete(false)
            return@withContext false
        }
        if (isInitialized) return@withContext true
        if (!initStarted.compareAndSet(false, true)) {
            return@withContext initDeferred.await()
        }
        try {
            val dbFile = File(context.filesDir, "wiznote-core.db")
            val raw = nativeInit(dbFile.absolutePath)
            parseVoidEnvelope(raw)
            isInitialized = true
            initDeferred.complete(true)
            true
        } catch (t: Throwable) {
            initDeferred.complete(false)
            initStarted.set(false)
            initDeferred = CompletableDeferred()
            throw t
        }
    }

    private suspend fun <T> call(
        method: String,
        payload: Any? = null,
        dataType: Type
    ): T = withContext(Dispatchers.IO) {
        awaitReady()
        val jsonPayload = if (payload == null) "{}" else gson.toJson(payload)
        val raw = nativeInvoke(method, jsonPayload)
        parseEnvelope(raw, dataType)
    }

    private suspend fun <T> callNullable(
        method: String,
        payload: Any? = null,
        dataType: Type
    ): T? = withContext(Dispatchers.IO) {
        awaitReady()
        val jsonPayload = if (payload == null) "{}" else gson.toJson(payload)
        val raw = nativeInvoke(method, jsonPayload)
        parseNullableEnvelope(raw, dataType)
    }

    private suspend fun callVoid(method: String, payload: Any? = null) = withContext(Dispatchers.IO) {
        awaitReady()
        val jsonPayload = if (payload == null) "{}" else gson.toJson(payload)
        val raw = nativeInvoke(method, jsonPayload)
        parseVoidEnvelope(raw)
    }

    suspend fun coreVersion(): NativeCoreVersion =
        call("core_version", null, NativeCoreVersion::class.java)

    suspend fun currentSession(): NativeSession? =
        callNullable("current_session", null, NativeSession::class.java)

    suspend fun login(
        serverUrl: String,
        userId: String,
        password: String,
        tlsCaPem: String? = null,
        tlsFingerprint: String? = null,
        trustSelfSigned: Boolean = false
    ): NativeSession = call(
        "login",
        mapOf(
            "server_url" to serverUrl,
            "user_id" to userId,
            "password" to password,
            "tls_ca_pem" to tlsCaPem,
            "tls_fingerprint" to tlsFingerprint,
            "trust_self_signed" to trustSelfSigned
        ),
        NativeSession::class.java
    )

    suspend fun restoreSession(
        session: NativeSession,
        tlsCaPem: String? = null,
        trustSelfSigned: Boolean = false
    ): NativeSession = call(
        "restore_session",
        mapOf(
            "session" to session,
            "tls_ca_pem" to tlsCaPem,
            "trust_self_signed" to trustSelfSigned
        ),
        NativeSession::class.java
    )

    suspend fun logout() = callVoid("logout")

    suspend fun listKbs(): List<NativeKb> = call(
        "list_kbs",
        null,
        object : TypeToken<List<NativeKb>>() {}.type
    )

    suspend fun refreshKbs(): List<NativeKb> = call(
        "refresh_kbs",
        null,
        object : TypeToken<List<NativeKb>>() {}.type
    )

    suspend fun listFolders(kbId: String): List<NativeFolder> = call(
        "list_folders",
        mapOf("kb_id" to kbId),
        object : TypeToken<List<NativeFolder>>() {}.type
    )

    suspend fun listTags(kbId: String): List<NativeTag> = call(
        "list_tags",
        mapOf("kb_id" to kbId),
        object : TypeToken<List<NativeTag>>() {}.type
    )

    suspend fun upsertTag(
        kbId: String,
        name: String,
        tagId: String? = null,
        parentTagId: String? = null
    ): NativeTag = call(
        "upsert_tag",
        mapOf(
            "kb_id" to kbId,
            "tag" to mapOf(
                "tag_id" to tagId,
                "name" to name,
                "parent_tag_id" to parentTagId
            )
        ),
        NativeTag::class.java
    )

    suspend fun deleteTag(kbId: String, tagId: String) =
        callVoid("delete_tag", mapOf("kb_id" to kbId, "tag_id" to tagId))

    suspend fun listNotes(kbId: String, includeDeleted: Boolean = true): List<NativeNoteRecord> = call(
        "list_notes",
        mapOf("kb_id" to kbId, "include_deleted" to includeDeleted),
        object : TypeToken<List<NativeNoteRecord>>() {}.type
    )

    suspend fun getNote(kbId: String, noteId: String): NativeNoteRecord? =
        callNullable("get_note", mapOf("kb_id" to kbId, "note_id" to noteId), NativeNoteRecord::class.java)

    suspend fun fetchNote(kbId: String, noteId: String): NativeNoteRecord = call(
        "fetch_note",
        mapOf("kb_id" to kbId, "note_id" to noteId),
        NativeNoteRecord::class.java
    )

    suspend fun markNoteOpened(kbId: String, noteId: String) =
        callVoid("mark_note_opened", mapOf("kb_id" to kbId, "note_id" to noteId))

    suspend fun saveNote(
        kbId: String,
        noteId: String?,
        folderPath: String,
        title: String,
        body: String,
        tagIds: List<String> = emptyList()
    ): NativeNoteRecord = call(
        "save_note",
        mapOf(
            "kb_id" to kbId,
            "note_id" to noteId,
            "folder_path" to folderPath,
            "title" to title,
            "body" to body,
            "tag_ids" to tagIds
        ),
        NativeNoteRecord::class.java
    )

    suspend fun deleteNote(kbId: String, noteId: String) =
        callVoid("delete_note", mapOf("kb_id" to kbId, "note_id" to noteId))

    suspend fun restoreNote(kbId: String, noteId: String) =
        callVoid("restore_note", mapOf("kb_id" to kbId, "note_id" to noteId))

    suspend fun purgeNote(kbId: String, noteId: String) =
        callVoid("purge_note", mapOf("kb_id" to kbId, "note_id" to noteId))

    suspend fun convertLegacyCopy(
        sourceKbId: String,
        noteId: String,
        targetKbId: String
    ): NativeNoteRecord = call(
        "convert_legacy_copy",
        mapOf(
            "source_kb_id" to sourceKbId,
            "note_id" to noteId,
            "target_kb_id" to targetKbId
        ),
        NativeNoteRecord::class.java
    )

    suspend fun createFolder(kbId: String, path: String): NativeFolder = call(
        "create_folder",
        mapOf("kb_id" to kbId, "path" to path),
        NativeFolder::class.java
    )

    suspend fun renameFolder(kbId: String, oldPath: String, newPath: String) = callVoid(
        "rename_folder",
        mapOf("kb_id" to kbId, "old_path" to oldPath, "new_path" to newPath)
    )

    suspend fun deleteFolder(kbId: String, path: String) = callVoid(
        "delete_folder",
        mapOf("kb_id" to kbId, "path" to path)
    )

    suspend fun searchNotes(kbId: String?, query: String, limit: Int = 50): List<NativeSearchHit> = call(
        "search_notes",
        mapOf("kb_id" to kbId, "query" to query, "limit" to limit),
        object : TypeToken<List<NativeSearchHit>>() {}.type
    )

    suspend fun listPendingOps(kbId: String? = null): List<NativePendingOp> = call(
        "list_pending_ops",
        mapOf("kb_id" to kbId),
        object : TypeToken<List<NativePendingOp>>() {}.type
    )

    suspend fun flushPendingOps(): NativeFlushReport =
        call("flush_pending_ops", null, NativeFlushReport::class.java)

    suspend fun setNotePinned(kbId: String, noteId: String, pinned: Boolean): NativeNoteRecord = call(
        "set_note_pinned",
        mapOf("kb_id" to kbId, "note_id" to noteId, "pinned" to pinned),
        NativeNoteRecord::class.java
    )

    suspend fun resolveConflict(kbId: String, copyNoteId: String, action: String): NativeNoteRecord = call(
        "resolve_conflict",
        mapOf("kb_id" to kbId, "copy_note_id" to copyNoteId, "action" to action),
        NativeNoteRecord::class.java
    )

    suspend fun retryPendingOp(opId: String) =
        callVoid("retry_pending_op", mapOf("op_id" to opId))

    suspend fun discardPendingOp(opId: String) =
        callVoid("discard_pending_op", mapOf("op_id" to opId))

    suspend fun syncKb(kbId: String): NativeSyncReport =
        call("sync_kb", mapOf("kb_id" to kbId), NativeSyncReport::class.java)

    suspend fun listRevisions(kbId: String, noteId: String): List<NativeRevisionMeta> = call(
        "list_revisions",
        mapOf("kb_id" to kbId, "note_id" to noteId),
        object : TypeToken<List<NativeRevisionMeta>>() {}.type
    )

    suspend fun fetchRevision(kbId: String, noteId: String, revId: String): NativeRemoteNoteBody = call(
        "fetch_revision",
        mapOf("kb_id" to kbId, "note_id" to noteId, "rev_id" to revId),
        NativeRemoteNoteBody::class.java
    )

    suspend fun uploadResource(
        kbId: String,
        noteId: String,
        name: String,
        mimeType: String,
        bytes: ByteArray
    ): NativeRemoteResource = call(
        "upload_resource",
        mapOf(
            "kb_id" to kbId,
            "note_id" to noteId,
            "name" to name,
            "mime_type" to mimeType,
            "bytes_base64" to Base64.encodeToString(bytes, Base64.NO_WRAP)
        ),
        NativeRemoteResource::class.java
    )

    suspend fun createShareLink(
        kbId: String,
        noteId: String,
        password: String? = null,
        expireDays: Int? = null
    ): NativeShareLinkInfo = call(
        "create_share_link",
        mapOf(
            "kb_id" to kbId,
            "note_id" to noteId,
            "password" to password?.trim()?.takeIf { it.isNotEmpty() },
            "expire_days" to expireDays?.takeIf { it > 0 }
        ),
        NativeShareLinkInfo::class.java
    )

    suspend fun revokeShareLink(
        kbId: String,
        noteId: String,
        shareId: String? = null
    ) = callVoid(
        "revoke_share_link",
        mapOf(
            "kb_id" to kbId,
            "note_id" to noteId,
            "share_id" to shareId?.trim()?.takeIf { it.isNotEmpty() }
        )
    )

    suspend fun resourceCacheStats(): NativeResourceCacheStats =
        call("resource_cache_stats", null, NativeResourceCacheStats::class.java)

    suspend fun clearResourceCache() = callVoid("clear_resource_cache")

    suspend fun downloadResource(kbId: String, noteId: String, name: String): ByteArray {
        val resp: Map<String, String> = call(
            "download_resource",
            mapOf("kb_id" to kbId, "note_id" to noteId, "name" to name),
            object : TypeToken<Map<String, String>>() {}.type
        )
        val encoded = resp["bytes_base64"].orEmpty()
        return if (encoded.isEmpty()) ByteArray(0) else Base64.decode(encoded, Base64.DEFAULT)
    }
}
