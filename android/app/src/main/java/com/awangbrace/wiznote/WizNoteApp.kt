package com.awangbrace.wiznote

import android.app.Application
import com.awangbrace.wiznote.data.api.WizHttpClientFactory
import com.awangbrace.wiznote.data.local.SessionStore
import com.awangbrace.wiznote.data.local.WizDatabase
import com.awangbrace.wiznote.data.repository.WizRepository

class WizNoteApp : Application() {

    lateinit var sessionStore: SessionStore
        private set

    lateinit var httpFactory: WizHttpClientFactory
        private set

    lateinit var repository: WizRepository
        private set

    override fun onCreate() {
        super.onCreate()
        sessionStore = SessionStore(this)
        httpFactory = WizHttpClientFactory(sessionStore)
        val db = WizDatabase.getInstance(this)
        repository = WizRepository(sessionStore, httpFactory, db.wizDao())
    }
}
