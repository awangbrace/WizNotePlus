package com.awangbrace.wiznote

import android.app.Application
import android.util.Log
import com.awangbrace.wiznote.data.api.WizHttpClientFactory
import com.awangbrace.wiznote.data.local.SessionStore
import com.awangbrace.wiznote.data.local.WizDatabase
import com.awangbrace.wiznote.data.nativecore.NativeNoteCore
import com.awangbrace.wiznote.data.repository.WizRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class WizNoteApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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
        appScope.launch {
            runCatching {
                if (NativeNoteCore.init(this@WizNoteApp)) {
                    val ver = NativeNoteCore.coreVersion()
                    Log.i("WizNoteApp", "Shared Rust core ready: ${ver.crateName} v${ver.version}")
                } else {
                    Log.w("WizNoteApp", "Shared Rust core unavailable: ${NativeNoteCore.loadError}")
                }
            }.onFailure { err ->
                Log.w("WizNoteApp", "Shared Rust core init failed", err)
            }
        }
    }
}
