package com.awangbrace.wiznote

import com.awangbrace.wiznote.data.local.SessionStore
import com.awangbrace.wiznote.data.repository.WizAccountTransferManager
import com.awangbrace.wiznote.data.repository.WizRepository
import org.junit.Assert.assertEquals
import org.junit.Test

class AccountTransferTest {

    @Test
    fun normalizesCategoryPathsConsistently() {
        assertEquals("/My Notes/", WizAccountTransferManager.normalizeCategory(""))
        assertEquals("/Work/Specs/", WizAccountTransferManager.normalizeCategory("Work/Specs"))
        assertEquals("/Work/Specs/", WizAccountTransferManager.normalizeCategory("/Work//Specs/"))
    }

    @Test
    fun buildsStableCaseInsensitiveAccountId() {
        assertEquals(
            SessionStore.accountIdFor("https://120.26.116.164:9005/", "User@Example.COM"),
            SessionStore.accountIdFor("https://120.26.116.164:9005", "user@example.com")
        )
    }

    @Test
    fun extractsBareIndexFilesResourceNames() {
        val md = """
            ![cover](index_files/img_20261222_010203_abcdef.webp)
            ![dup](index_files/img_20261222_010203_abcdef.webp)
            [file](index_files/spec.pdf)
            <img src="index_files/clip_123_0.jpg" />
        """.trimIndent()
        assertEquals(
            listOf("img_20261222_010203_abcdef.webp", "spec.pdf", "clip_123_0.jpg"),
            WizRepository.extractResourceNames(md)
        )
    }
}
