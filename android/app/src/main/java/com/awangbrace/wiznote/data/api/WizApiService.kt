package com.awangbrace.wiznote.data.api

import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Part
import retrofit2.http.Query
import retrofit2.http.Url

interface WizApiService {

    @POST
    suspend fun login(
        @Url url: String,
        @Body request: LoginRequest
    ): WizResponse<LoginResult>

    @GET
    suspend fun keepAlive(
        @Url url: String
    ): WizResponse<Any>

    @GET
    suspend fun getGroups(
        @Url url: String
    ): WizResponse<List<GroupDto>>

    @GET
    suspend fun getCategories(
        @Url url: String
    ): WizResponse<List<String>>

    @POST
    suspend fun createCategory(
        @Url url: String,
        @Body request: CreateCategoryRequest
    ): WizResponse<Any>

    @PUT
    suspend fun renameCategory(
        @Url url: String,
        @Body request: RenameCategoryRequest
    ): WizResponse<Any>

    @DELETE
    suspend fun deleteCategory(
        @Url url: String,
        @Query("category") category: String
    ): WizResponse<Any>

    @GET
    suspend fun getTags(
        @Url url: String
    ): WizResponse<List<TagDto>>

    @POST
    suspend fun createTag(
        @Url url: String,
        @Body request: CreateTagRequest
    ): WizResponse<TagDto>

    @DELETE
    suspend fun deleteTag(
        @Url url: String
    ): WizResponse<Any>

    @GET
    suspend fun getNotesByTag(
        @Url url: String,
        @Query("tag") tagGuid: String,
        @Query("withAbstract") withAbstract: Boolean = true,
        @Query("start") start: Int = 0,
        @Query("count") count: Int = 100,
        @Query("orderBy") orderBy: String = "modified",
        @Query("ascending") ascending: String = "desc"
    ): WizResponse<List<NoteInfoDto>>

    @GET
    suspend fun getCategoryNotes(
        @Url url: String,
        @Query("category") category: String,
        @Query("withAbstract") withAbstract: Boolean = true,
        @Query("start") start: Int = 0,
        @Query("count") count: Int = 100,
        @Query("orderBy") orderBy: String = "modified",
        @Query("ascending") ascending: String = "desc"
    ): WizResponse<List<NoteInfoDto>>

    @GET
    suspend fun searchNotes(
        @Url url: String,
        @Query("ss") query: String,
        @Query("start") start: Int = 0,
        @Query("count") count: Int = 50
    ): WizResponse<List<NoteInfoDto>>

    @GET
    suspend fun getNoteInfo(
        @Url url: String
    ): WizResponse<NoteInfoDto>

    @GET
    suspend fun getNoteAttachments(
        @Url url: String
    ): WizResponse<List<AttachmentDto>>

    @GET
    suspend fun getHistoryList(
        @Url url: String,
        @Query("objType") objType: String = "document",
        @Query("objGuid") objGuid: String
    ): WizResponse<List<HistoryVersionDto>>

    @GET
    suspend fun downloadObject(
        @Url url: String,
        @Query("objType") objType: String,
        @Query("objId") objId: String? = null
    ): ResponseBody

    @GET
    suspend fun downloadNote(
        @Url url: String,
        @Query("downloadInfo") downloadInfo: Int = 1,
        @Query("downloadData") downloadData: Int = 1
    ): NoteDownloadEnvelope

    @GET
    suspend fun viewNoteHtml(
        @Url url: String
    ): ResponseBody

    @POST
    suspend fun createNote(
        @Url url: String,
        @Body request: CreateNoteRequest
    ): WizResponse<NoteInfoDto>

    @PUT
    suspend fun saveNote(
        @Url url: String,
        @Body request: SaveNoteRequest
    ): WizResponse<NoteInfoDto>

    @DELETE
    suspend fun deleteNote(
        @Url url: String
    ): WizResponse<Any>

    @Multipart
    @POST
    suspend fun uploadResource(
        @Url url: String,
        @Part("kbGuid") kbGuid: RequestBody,
        @Part("docGuid") docGuid: RequestBody,
        @Part data: MultipartBody.Part
    ): WizResponse<ResourceUploadResult>
}
