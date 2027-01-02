package com.awangbrace.wiznote.data.nativecore

import com.google.gson.JsonElement
import com.google.gson.annotations.SerializedName

/**
 * Envelope returned by `note-core-jni` for every JNI invocation.
 */
data class NativeRpcEnvelope(
    @SerializedName("ok") val ok: Boolean = false,
    @SerializedName("data") val data: JsonElement? = null,
    @SerializedName("error") val error: String? = null
)

data class NativeCoreVersion(
    @SerializedName("crate") val crateName: String = "",
    @SerializedName("version") val version: String = ""
)

data class NativeSession(
    @SerializedName("account_id") val accountId: String = "",
    @SerializedName("user_id") val userId: String = "",
    @SerializedName("server_url") val serverUrl: String = "",
    @SerializedName("personal_kb_id") val personalKbId: String = "",
    @SerializedName("personal_kb_server") val personalKbServer: String = "",
    @SerializedName("token") val token: String = ""
)

data class NativeKb(
    @SerializedName("kb_id") val kbId: String = "",
    @SerializedName("kind") val kind: String = "personal",
    @SerializedName("name") val name: String = "",
    @SerializedName("server_url") val serverUrl: String = "",
    @SerializedName("role_level") val roleLevel: Int = 0,
    @SerializedName("is_read_only") val isReadOnly: Boolean = false
)

data class NativeFolder(
    @SerializedName("kb_id") val kbId: String = "",
    @SerializedName("path") val path: String = "/",
    @SerializedName("account_id") val accountId: String = "",
    @SerializedName("name") val name: String = "",
    @SerializedName("parent_path") val parentPath: String = "/",
    @SerializedName("updated_at") val updatedAt: Long = 0L,
    @SerializedName("is_deleted") val isDeleted: Boolean = false
)

data class NativeTag(
    @SerializedName("kb_id") val kbId: String = "",
    @SerializedName("tag_id") val tagId: String = "",
    @SerializedName("account_id") val accountId: String = "",
    @SerializedName("name") val name: String = "",
    @SerializedName("parent_tag_id") val parentTagId: String? = null,
    @SerializedName("version") val version: Long = 0L,
    @SerializedName("is_deleted") val isDeleted: Boolean = false
)

data class NativeNoteRecord(
    @SerializedName("kb_id") val kbId: String = "",
    @SerializedName("note_id") val noteId: String = "",
    @SerializedName("account_id") val accountId: String = "",
    @SerializedName("folder_path") val folderPath: String = "/",
    @SerializedName("title") val title: String = "",
    @SerializedName("format") val format: String = "md",
    @SerializedName("body") val body: String = "",
    @SerializedName("remote_version") val remoteVersion: Long = 0L,
    @SerializedName("body_version") val bodyVersion: Long = 0L,
    @SerializedName("local_rev") val localRev: Long = 0L,
    @SerializedName("dirty") val dirty: Boolean = false,
    @SerializedName("conflict_of") val conflictOf: String? = null,
    @SerializedName("is_pinned") val isPinned: Boolean = false,
    @SerializedName("is_deleted") val isDeleted: Boolean = false,
    @SerializedName("created_at") val createdAt: Long = 0L,
    @SerializedName("updated_at") val updatedAt: Long = 0L,
    @SerializedName("last_opened_at") val lastOpenedAt: Long? = null,
    @SerializedName("tag_ids") val tagIds: List<String> = emptyList()
)

data class NativeSearchHit(
    @SerializedName("kb_id") val kbId: String = "",
    @SerializedName("note_id") val noteId: String = "",
    @SerializedName("title") val title: String = "",
    @SerializedName("folder_path") val folderPath: String = "/",
    @SerializedName("snippet") val snippet: String = ""
)

data class NativeSyncReport(
    @SerializedName("kb_id") val kbId: String = "",
    @SerializedName("folders_updated") val foldersUpdated: Int = 0,
    @SerializedName("tags_updated") val tagsUpdated: Int = 0,
    @SerializedName("notes_updated") val notesUpdated: Int = 0,
    @SerializedName("deleted_applied") val deletedApplied: Int = 0,
    @SerializedName("ops_flushed") val opsFlushed: Int = 0
)

data class NativeFlushReport(
    @SerializedName("succeeded") val succeeded: Int = 0,
    @SerializedName("failed") val failed: Int = 0,
    @SerializedName("conflicts") val conflicts: Int = 0,
    @SerializedName("skipped") val skipped: Int = 0,
    @SerializedName("rekeyed") val rekeyed: List<NativeNoteIdRekey>? = emptyList(),
    @SerializedName("conflict_copies") val conflictCopies: List<NativeConflictCopy>? = emptyList()
)

data class NativeNoteIdRekey(
    @SerializedName("kb_id") val kbId: String = "",
    @SerializedName("from_note_id") val fromNoteId: String = "",
    @SerializedName("to_note_id") val toNoteId: String = ""
)

data class NativeConflictCopy(
    @SerializedName("kb_id") val kbId: String = "",
    @SerializedName("copy_note_id") val copyNoteId: String = "",
    @SerializedName("original_note_id") val originalNoteId: String = "",
    @SerializedName("title") val title: String = ""
)

class NativeConflictException(
    val originalDocGuid: String,
    val copyDocGuid: String,
    val copyTitle: String
) : Exception("检测到同步冲突，本地修改已暂存为「$copyTitle」")

data class NativePendingOp(
    @SerializedName("op_id") val opId: String = "",
    @SerializedName("idempotency_key") val idempotencyKey: String = "",
    @SerializedName("kb_id") val kbId: String = "",
    @SerializedName("entity_type") val entityType: String = "",
    @SerializedName("entity_id") val entityId: String = "",
    @SerializedName("op_type") val opType: String = "",
    @SerializedName("retry_count") val retryCount: Int = 0,
    @SerializedName("last_error") val lastError: String? = null
)

data class NativeRemoteResource(
    @SerializedName("kb_id") val kbId: String = "",
    @SerializedName("note_id") val noteId: String = "",
    @SerializedName("name") val name: String = "",
    @SerializedName("sha256") val sha256: String = "",
    @SerializedName("size") val size: Long = 0L
)

data class NativeRevisionMeta(
    @SerializedName("rev_id") val revId: String = "",
    @SerializedName("version") val version: Long = 0L,
    @SerializedName("created_at") val createdAt: Long = 0L,
    @SerializedName("author") val author: String? = null
)

data class NativeRemoteNoteBody(
    @SerializedName("kb_id") val kbId: String = "",
    @SerializedName("note_id") val noteId: String = "",
    @SerializedName("title") val title: String = "",
    @SerializedName("folder_path") val folderPath: String = "/",
    @SerializedName("format") val format: String = "md",
    @SerializedName("body") val body: String = "",
    @SerializedName("remote_version") val remoteVersion: Long = 0L,
    @SerializedName("tag_ids") val tagIds: List<String> = emptyList(),
    @SerializedName("updated_at") val updatedAt: Long = 0L
)

data class NativeShareLinkInfo(
    @SerializedName("kb_id") val kbId: String = "",
    @SerializedName("note_id") val noteId: String = "",
    @SerializedName("share_id") val shareId: String? = null,
    @SerializedName("share_url") val shareUrl: String = "",
    @SerializedName("password") val password: String? = null,
    @SerializedName("expire_days") val expireDays: Int? = null,
    @SerializedName("fallback_web_url") val fallbackWebUrl: String? = null
)

data class NativeResourceCacheStats(
    @SerializedName("file_count") val fileCount: Long = 0L,
    @SerializedName("total_bytes") val totalBytes: Long = 0L
)

class NativeCoreException(message: String) : RuntimeException(message)
