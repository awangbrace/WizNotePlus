package com.awangbrace.wiznote.data.repository

import com.awangbrace.wiznote.data.api.CreateNoteRequest
import com.awangbrace.wiznote.data.api.LoginRequest
import com.awangbrace.wiznote.data.api.SaveNoteRequest
import com.awangbrace.wiznote.data.api.WizApiException
import com.awangbrace.wiznote.data.api.WizApiService
import com.awangbrace.wiznote.data.api.WizTlsHelper
import com.awangbrace.wiznote.data.local.NoteEntity
import com.awangbrace.wiznote.data.local.SavedAccount
import com.awangbrace.wiznote.data.local.SessionStore
import com.awangbrace.wiznote.domain.WizHtmlMarkdownConverter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

/**
 * Transfers notes and folders between saved WizServer accounts directly over REST API
 * without disrupting the active UI session or Room database cache.
 */
object WizAccountTransferManager {

    private val RESOURCE_REGEX = Regex("""index_files/([^\s)"'>]+)""")

    private data class TargetSession(
        val api: WizApiService,
        val kbBase: String,
        val kbGuid: String,
        val token: String
    )

    private fun buildApiFor(
        target: SavedAccount,
        customCaPem: String?,
        tokenProvider: () -> String?
    ): WizApiService {
        val tls = WizTlsHelper.buildTlsBundle(
            serverUrl = target.serverUrl,
            customCaPem = customCaPem,
            trustSelfSignedForServer = target.trustSelfSigned
        )
        val okHttp = OkHttpClient.Builder()
            .sslSocketFactory(tls.sslSocketFactory, tls.trustManager)
            .hostnameVerifier(tls.hostnameVerifier)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .writeTimeout(40, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val reqBuilder = chain.request().newBuilder()
                tokenProvider()?.takeIf { it.isNotBlank() }?.let {
                    reqBuilder.header("X-Wiz-Token", it)
                }
                chain.proceed(reqBuilder.build())
            }
            .build()

        val base = target.serverUrl.trimEnd('/') + "/"
        return Retrofit.Builder()
            .baseUrl(base)
            .client(okHttp)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(WizApiService::class.java)
    }

    private suspend fun ensureTargetSession(
        target: SavedAccount,
        sessionStore: SessionStore,
        forceRelogin: Boolean = false
    ): TargetSession {
        var currentToken = if (forceRelogin) null else target.token
        var currentKbGuid = if (forceRelogin) "" else target.kbGuid
        var currentKbServer = if (forceRelogin) "" else target.kbServerUrl

        val api = buildApiFor(target, sessionStore.customCaPem) { currentToken }

        if (currentToken.isNullOrBlank() || currentKbGuid.isBlank()) {
            val loginResp = api.login(
                url = "${target.serverUrl.trimEnd('/')}/as/user/login",
                request = LoginRequest(target.userId, target.password)
            )
            if (!loginResp.isSuccess || loginResp.result == null) {
                throw WizApiException(
                    loginResp.returnCode,
                    loginResp.externCode,
                    loginResp.returnMessage ?: "目标账号登录失败"
                )
            }
            val result = loginResp.result
            currentToken = result.token
            currentKbGuid = result.kbGuid
            currentKbServer = result.kbServer.trimEnd('/')

            // Persist refreshed token/kbGuid back to saved account list.
            sessionStore.upsertSavedAccount(
                target.copy(
                    token = currentToken,
                    kbGuid = currentKbGuid,
                    kbServerUrl = currentKbServer
                )
            )
        }

        val kbBase = if (target.forcePrivateServerUrl || currentKbServer.isBlank()) {
            target.serverUrl.trimEnd('/')
        } else {
            currentKbServer
        }
        return TargetSession(api = api, kbBase = kbBase, kbGuid = currentKbGuid, token = currentToken)
    }

    suspend fun listTargetFolders(
        target: SavedAccount,
        sessionStore: SessionStore
    ): List<String> = withContext(Dispatchers.IO) {
        val session = ensureTargetSession(target, sessionStore)
        var resp = session.api.getCategories("${session.kbBase}/ks/category/all/${session.kbGuid}")
        if (resp.returnCode == 301) {
            val refreshed = ensureTargetSession(target, sessionStore, forceRelogin = true)
            resp = refreshed.api.getCategories("${refreshed.kbBase}/ks/category/all/${refreshed.kbGuid}")
        }
        if (!resp.isSuccess) {
            throw WizApiException(resp.returnCode, resp.externCode, resp.returnMessage ?: "读取目标目录失败")
        }
        resp.result.orEmpty()
            .map { normalizeCategory(it) }
            .distinct()
            .sorted()
            .ifEmpty { listOf("/My Notes/") }
    }

    suspend fun transferNote(
        sourceRepo: WizRepository,
        sessionStore: SessionStore,
        note: NoteEntity,
        target: SavedAccount,
        targetCategory: String,
        move: Boolean
    ): String = withContext(Dispatchers.IO) {
        val fullNote = runCatching {
            sourceRepo.loadNoteDetail(note.docGuid, forceRefresh = false)
        }.getOrDefault(note)

        val rawContent = if (fullNote.isMarkdown) {
            fullNote.markdownContent
                ?: WizHtmlMarkdownConverter.extractMarkdownFromWizHtml(fullNote.htmlContent.orEmpty())
        } else {
            fullNote.htmlContent.orEmpty()
        }
        val htmlToUpload = if (fullNote.isMarkdown) {
            WizHtmlMarkdownConverter.wrapMarkdownAsWizHtml(fullNote.title, rawContent)
        } else {
            rawContent
        }

        val normalizedDest = normalizeCategory(targetCategory)
        var session = ensureTargetSession(target, sessionStore)
        var createResp = session.api.createNote(
            url = "${session.kbBase}/ks/note/create/${session.kbGuid}",
            request = CreateNoteRequest(
                kbGuid = session.kbGuid,
                title = fullNote.title,
                category = normalizedDest,
                html = htmlToUpload
            )
        )
        if (createResp.returnCode == 301) {
            session = ensureTargetSession(target, sessionStore, forceRelogin = true)
            createResp = session.api.createNote(
                url = "${session.kbBase}/ks/note/create/${session.kbGuid}",
                request = CreateNoteRequest(
                    kbGuid = session.kbGuid,
                    title = fullNote.title,
                    category = normalizedDest,
                    html = htmlToUpload
                )
            )
        }
        if (!createResp.isSuccess || createResp.result == null) {
            throw WizApiException(
                createResp.returnCode,
                createResp.externCode,
                createResp.returnMessage ?: "目标账号创建笔记失败"
            )
        }

        val newDocGuid = createResp.result.docGuid
        // Best-effort copy of embedded index_files/ images.
        val sourceBase = sourceRepo.noteViewBaseUrl(fullNote.docGuid).trimEnd('/')
        val resourceNames = RESOURCE_REGEX.findAll(rawContent).map { it.groupValues[1] }.distinct().toList()
        val uploadedNames = mutableListOf<String>()
        var updatedContent = rawContent
        for (resName in resourceNames) {
            val bytes = sourceRepo.fetchImageBytes("$sourceBase/index_files/$resName") ?: continue
            val mime = guessMimeType(resName)
            val kbPart = session.kbGuid.toRequestBody("text/plain".toMediaTypeOrNull())
            val docPart = newDocGuid.toRequestBody("text/plain".toMediaTypeOrNull())
            val filePart = MultipartBody.Part.createFormData(
                "data",
                resName,
                bytes.toRequestBody(mime.toMediaTypeOrNull())
            )
            val uploadResp = runCatching {
                session.api.uploadResource(
                    url = "${session.kbBase}/ks/resource/upload/${session.kbGuid}/$newDocGuid",
                    kbGuid = kbPart,
                    docGuid = docPart,
                    data = filePart
                )
            }.getOrNull()
            val savedName = uploadResp?.result?.name?.ifBlank { null } ?: resName
            if (uploadResp?.isSuccess == true) {
                uploadedNames.add(savedName)
                if (savedName != resName) {
                    updatedContent = updatedContent.replace("index_files/$resName", "index_files/$savedName")
                }
            }
        }

        if (uploadedNames.isNotEmpty()) {
            val finalHtml = if (fullNote.isMarkdown) {
                WizHtmlMarkdownConverter.wrapMarkdownAsWizHtml(fullNote.title, updatedContent)
            } else {
                updatedContent
            }
            session.api.saveNote(
                url = "${session.kbBase}/ks/note/save/${session.kbGuid}/$newDocGuid",
                request = SaveNoteRequest(
                    kbGuid = session.kbGuid,
                    docGuid = newDocGuid,
                    title = fullNote.title,
                    category = normalizedDest,
                    html = finalHtml,
                    resources = uploadedNames.distinct()
                )
            )
        }

        if (move) {
            sourceRepo.deleteNote(fullNote.docGuid)
        }
        newDocGuid
    }

    suspend fun transferFolder(
        sourceRepo: WizRepository,
        sessionStore: SessionStore,
        srcCategory: String,
        notesInFolder: List<NoteEntity>,
        target: SavedAccount,
        targetParentCategory: String,
        move: Boolean
    ): Int = withContext(Dispatchers.IO) {
        val normSrc = normalizeCategory(srcCategory)
        val normParent = normalizeCategory(targetParentCategory)
        val leafName = normSrc.trimEnd('/').substringAfterLast('/')
        val baseDest = if (leafName.isBlank()) normParent else normalizeCategory("$normParent$leafName/")

        var transferred = 0
        for (note in notesInFolder) {
            val noteCat = normalizeCategory(note.category)
            val relSub = if (noteCat.startsWith(normSrc, ignoreCase = true)) {
                noteCat.substring(normSrc.length)
            } else {
                ""
            }
            val destCat = normalizeCategory("$baseDest$relSub")
            transferNote(sourceRepo, sessionStore, note, target, destCat, move)
            transferred++
        }
        transferred
    }

    fun normalizeCategory(raw: String): String {
        var out = raw.trim()
        if (out.isEmpty()) return "/My Notes/"
        if (!out.startsWith("/")) out = "/$out"
        if (!out.endsWith("/")) out = "$out/"
        while (out.contains("//")) out = out.replace("//", "/")
        return out
    }

    private fun guessMimeType(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "svg" -> "image/svg+xml"
        else -> "application/octet-stream"
    }
}
