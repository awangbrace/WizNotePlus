package com.awangbrace.wiznote.data.api

import com.google.gson.annotations.SerializedName

data class WizResponse<T>(
    @SerializedName("returnCode") val returnCode: Int = 0,
    @SerializedName("returnMessage") val returnMessage: String? = null,
    @SerializedName("externCode") val externCode: String? = null,
    @SerializedName("result") val result: T? = null
) {
    val isSuccess: Boolean get() = returnCode == 200
}

data class NoteDownloadEnvelope(
    @SerializedName("returnCode") val returnCode: Int = 0,
    @SerializedName("returnMessage") val returnMessage: String? = null,
    @SerializedName("externCode") val externCode: String? = null,
    @SerializedName("info") val info: NoteInfoDto? = null,
    @SerializedName("html") val html: String? = null,
    @SerializedName("resources") val resources: List<NoteResourceDto>? = null,
    @SerializedName("result") val result: NoteDownloadResult? = null
) {
    val isSuccess: Boolean get() = returnCode == 200

    fun toDownloadResult(): NoteDownloadResult = NoteDownloadResult(
        info = info ?: result?.info,
        html = html ?: result?.html,
        resources = resources ?: result?.resources
    )
}

data class LoginRequest(
    @SerializedName("userId") val userId: String,
    @SerializedName("password") val password: String
)

data class LoginResult(
    @SerializedName("token") val token: String = "",
    @SerializedName("kbGuid") val kbGuid: String = "",
    @SerializedName("kbServer") val kbServer: String = "",
    @SerializedName("userGuid") val userGuid: String = "",
    @SerializedName("user") val user: WizUserDto? = null
)

data class WizUserDto(
    @SerializedName("userGuid") val userGuid: String? = null,
    @SerializedName("userId") val userId: String? = null,
    @SerializedName("displayName") val displayName: String? = null,
    @SerializedName("email") val email: String? = null
)

data class NoteInfoDto(
    @SerializedName("docGuid") val docGuid: String = "",
    @SerializedName("title") val title: String = "",
    @SerializedName("category") val category: String = "/",
    @SerializedName("abstractText") val abstractText: String? = null,
    @SerializedName("created") val created: Long = 0L,
    @SerializedName("modified") val modified: Long = 0L,
    @SerializedName("dataModified") val dataModified: Long = 0L,
    @SerializedName("tags") val tags: String? = null,
    @SerializedName("type") val type: String? = null,
    @SerializedName("attachmentCount") val attachmentCount: Int = 0
)

data class NoteDownloadResult(
    @SerializedName("info") val info: NoteInfoDto? = null,
    @SerializedName("html") val html: String? = null,
    @SerializedName("resources") val resources: List<NoteResourceDto>? = null
)

data class NoteResourceDto(
    @SerializedName("name") val name: String = "",
    @SerializedName("url") val url: String? = null
)

data class AttachmentDto(
    @SerializedName("attGuid") val attGuid: String = "",
    @SerializedName("name") val name: String = "",
    @SerializedName("size") val size: Long = 0L,
    @SerializedName("modified") val modified: Long = 0L
)

data class HistoryVersionDto(
    @SerializedName("version") val version: Long = 0L,
    @SerializedName("modified") val modified: Long = 0L,
    @SerializedName("editor") val editor: String? = null,
    @SerializedName("dataMd5") val dataMd5: String? = null,
    /** Core rev id when it is not the numeric version. Not sent by the classic HTTP list. */
    val revId: String = ""
)

data class GroupDto(
    @SerializedName("kbGuid") val kbGuid: String = "",
    @SerializedName("name") val name: String = "",
    @SerializedName("kbServer") val kbServer: String? = null,
    @SerializedName("bizGuid") val bizGuid: String? = null,
    @SerializedName("bizName") val bizName: String? = null,
    @SerializedName("note") val note: String? = null,
    @SerializedName("type") val type: String? = null,
    @SerializedName("ownerGuid") val ownerGuid: String? = null,
    @SerializedName("userGroup") val userGroup: Int = 1000,
    @SerializedName("isKbOwner") val isKbOwner: String? = null,
    @SerializedName("isEncrypt") val isEncrypt: String? = null
) {
    val isOwner: Boolean get() = isKbOwner.equals("1", true) || isKbOwner.equals("true", true)
    val isEncrypted: Boolean get() = isEncrypt.equals("1", true) || isEncrypt.equals("true", true)
    // WIZ_USERGROUP_READER = 1000 in PC client (src/share/WizObject.h)
    val isReadOnly: Boolean get() = !isOwner && userGroup >= 1000
}

data class TagDto(
    @SerializedName("tagGuid") val tagGuid: String = "",
    @SerializedName("name") val name: String = "",
    @SerializedName("parentTagGuid") val parentTagGuid: String? = null
)

data class CreateCategoryRequest(
    @SerializedName("parent") val parent: String,
    @SerializedName("child") val child: String
)

data class RenameCategoryRequest(
    @SerializedName("oldCategory") val oldCategory: String,
    @SerializedName("newCategory") val newCategory: String
)

data class CreateTagRequest(
    @SerializedName("name") val name: String,
    @SerializedName("parentGuid") val parentGuid: String = ""
)

data class CreateNoteRequest(
    @SerializedName("kbGuid") val kbGuid: String,
    @SerializedName("title") val title: String,
    @SerializedName("category") val category: String,
    @SerializedName("html") val html: String
)

data class SaveNoteRequest(
    @SerializedName("kbGuid") val kbGuid: String,
    @SerializedName("docGuid") val docGuid: String,
    @SerializedName("title") val title: String,
    @SerializedName("category") val category: String,
    @SerializedName("html") val html: String,
    @SerializedName("tags") val tags: String? = null,
    @SerializedName("resources") val resources: List<String> = emptyList()
)

data class ResourceUploadResult(
    @SerializedName("name") val name: String = "",
    @SerializedName("url") val url: String? = null
)

class WizApiException(
    val returnCode: Int,
    val externCode: String?,
    override val message: String
) : Exception(message)

class NoteConflictException(
    val docGuid: String,
    val remoteModified: Long,
    val localBaseModified: Long
) : Exception("服务端存在较新的版本，请确认如何处理冲突")
