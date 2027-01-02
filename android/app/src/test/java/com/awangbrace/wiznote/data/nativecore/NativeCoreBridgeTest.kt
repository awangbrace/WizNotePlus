package com.awangbrace.wiznote.data.nativecore

import com.google.gson.reflect.TypeToken
import com.awangbrace.wiznote.data.local.NoteEntity
import com.awangbrace.wiznote.ui.viewmodel.WizViewModel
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


    @Test
    fun parsePendingOpsEnvelope() {
        val raw = """
            {
              "ok": true,
              "data": [
                {
                  "op_id": "op-1",
                  "idempotency_key": "k-1",
                  "kb_id": "kb-1",
                  "entity_type": "note",
                  "entity_id": "doc-1",
                  "op_type": "upsert_note",
                  "retry_count": 2,
                  "last_error": "timeout"
                }
              ]
            }
        """.trimIndent()
        val type = object : com.google.gson.reflect.TypeToken<List<NativePendingOp>>() {}.type
        val ops: List<NativePendingOp> = NativeNoteCore.parseEnvelope(raw, type)
        assertEquals(1, ops.size)
        assertEquals("op-1", ops[0].opId)
        assertEquals(2, ops[0].retryCount)
        assertEquals("timeout", ops[0].lastError)
    }

    @Test
    fun findBacklinksMatchesTitleAndAlias() {
        val target = NoteEntity(
            docGuid = "d-target",
            title = "架构设计.md",
            category = "/Docs/",
            abstractText = "",
            htmlContent = null,
            markdownContent = "# 架构设计",
            created = 1L,
            modified = 10L,
            isMarkdown = true
        )
        val linker1 = target.copy(docGuid = "d-1", title = "日报.md", markdownContent = "参考 [[架构设计]] 实现", modified = 20L)
        val linker2 = target.copy(docGuid = "d-2", title = "周报.md", markdownContent = "详见 [[架构设计|总览]]", modified = 30L)
        val unrelated = target.copy(docGuid = "d-3", title = "杂记.md", markdownContent = "无引用", modified = 40L)

        val hits = WizViewModel.findBacklinksForNote(target, listOf(target, linker1, linker2, unrelated))
        assertEquals(listOf("d-2", "d-1"), hits.map { it.docGuid })
    }

}
