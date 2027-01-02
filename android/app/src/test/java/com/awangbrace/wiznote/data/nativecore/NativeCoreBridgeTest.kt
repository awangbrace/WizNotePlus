package com.awangbrace.wiznote.data.nativecore

import com.google.gson.reflect.TypeToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeCoreBridgeTest {

    @Test
    fun parseEnvelope_decodesSyncReport() {
        val json = """
            {
              "ok": true,
              "data": {
                "kb_id": "kb-personal",
                "folders_updated": 4,
                "tags_updated": 2,
                "notes_updated": 18,
                "deleted_applied": 1,
                "ops_flushed": 3
              }
            }
        """.trimIndent()
        val report: NativeSyncReport = NativeNoteCore.parseEnvelope(json, NativeSyncReport::class.java)
        assertEquals("kb-personal", report.kbId)
        assertEquals(4, report.foldersUpdated)
        assertEquals(18, report.notesUpdated)
        assertEquals(3, report.opsFlushed)
    }

    @Test
    fun parseEnvelope_decodesNoteRecordList() {
        val json = """
            {
              "ok": true,
              "data": [
                {
                  "kb_id": "kb-1",
                  "note_id": "doc-1",
                  "folder_path": "/Docs",
                  "title": "Hello.md",
                  "format": "md",
                  "body": "# Hi",
                  "remote_version": 5,
                  "body_version": 5,
                  "dirty": false,
                  "is_deleted": false,
                  "tag_ids": ["t1", "t2"]
                }
              ]
            }
        """.trimIndent()
        val listType = object : TypeToken<List<NativeNoteRecord>>() {}.type
        val notes: List<NativeNoteRecord> = NativeNoteCore.parseEnvelope(json, listType)
        assertEquals(1, notes.size)
        assertEquals("Hello.md", notes[0].title)
        assertEquals(listOf("t1", "t2"), notes[0].tagIds)
        assertFalse(notes[0].dirty)
    }

    @Test
    fun parseEnvelope_throwsNativeCoreExceptionOnError() {
        val json = """{"ok":false,"error":"auth expired (301)"}"""
        val thrown = runCatching {
            NativeNoteCore.parseVoidEnvelope(json)
        }.exceptionOrNull()
        assertTrue(thrown is NativeCoreException)
        assertTrue(thrown!!.message!!.contains("301"))
    }

    @Test
    fun adapter_normalizesFolderPathsBetweenCoreAndAndroid() {
        assertEquals("/", NativeCoreRepositoryAdapter.toAndroidCategory("/"))
        assertEquals("/Docs/Sub/", NativeCoreRepositoryAdapter.toAndroidCategory("/Docs/Sub"))
        assertEquals("/Docs/Sub", NativeCoreRepositoryAdapter.stripTrailingSlashForCore("/Docs/Sub/"))
        assertEquals("/Docs/New", NativeCoreRepositoryAdapter.toCoreFolderPath("/Docs/", "New"))
        assertEquals("/RootChild", NativeCoreRepositoryAdapter.toCoreFolderPath("/", "RootChild"))
    }

    @Test
    fun adapter_mapsNativeNoteRecordPreservingStarredAndTags() {
        val rec = NativeNoteRecord(
            kbId = "kb-1",
            noteId = "doc-42",
            folderPath = "/Work/AI",
            title = "Spec.md",
            format = "md",
            body = "# Heading\nContent",
            remoteVersion = 7L,
            dirty = false,
            updatedAt = 1_700_000_000_000L,
            tagIds = listOf("tagA", "tagB")
        )
        val entity = NativeCoreRepositoryAdapter.toNoteEntity(rec, existing = null)
        assertEquals("doc-42", entity.docGuid)
        assertEquals("/Work/AI/", entity.category)
        assertEquals("# Heading\nContent", entity.markdownContent)
        assertEquals("tagA*tagB", entity.tags)
        assertTrue(entity.isMarkdown)
        assertFalse(entity.hasPendingUpload)
    }

    @Test
    fun parseShareLinkInfoEnvelope() {
        val raw = """
            {
              "ok": true,
              "data": {
                "kb_id": "kb-1",
                "note_id": "doc-1",
                "share_id": "sh-1",
                "share_url": "https://example.invalid/wapp/pages/view/share/s/sh-1",
                "password": "abcd",
                "expire_days": 7,
                "fallback_web_url": "https://example.invalid/wapp/pages/view/share/create?kbGuid=kb-1&docGuid=doc-1"
              }
            }
        """.trimIndent()
        val info: NativeShareLinkInfo = NativeNoteCore.parseEnvelope(raw, NativeShareLinkInfo::class.java)
        assertEquals("kb-1", info.kbId)
        assertEquals("doc-1", info.noteId)
        assertEquals("sh-1", info.shareId)
        assertEquals("https://example.invalid/wapp/pages/view/share/s/sh-1", info.shareUrl)
        assertEquals("abcd", info.password)
        assertEquals(7, info.expireDays)
    }

}
