package com.awangbrace.wiznote

import com.awangbrace.wiznote.data.local.SessionStore
import com.awangbrace.wiznote.data.repository.WizAccountTransferManager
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
}
