package com.awangbrace.wiznote.data.api

import com.awangbrace.wiznote.BuildConfig
import com.awangbrace.wiznote.data.local.SessionStore
import com.google.gson.GsonBuilder
import com.google.gson.Strictness
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

class WizHttpClientFactory(
    private val sessionStore: SessionStore
) {
    @Volatile
    private var cachedClient: OkHttpClient? = null

    @Volatile
    private var cachedApi: WizApiService? = null

    @Volatile
    private var lastConfigSignature: String? = null

    private fun currentSignature(): String = listOf(
        sessionStore.serverUrl,
        sessionStore.trustSelfSigned.toString(),
        sessionStore.customCaPem?.hashCode()?.toString() ?: "none"
    ).joinToString("|")

    @Synchronized
    fun getOkHttpClient(): OkHttpClient {
        val sig = currentSignature()
        cachedClient?.let { existing ->
            if (lastConfigSignature == sig) return existing
        }

        val tls = WizTlsHelper.buildTlsBundle(
            serverUrl = sessionStore.serverUrl,
            customCaPem = sessionStore.customCaPem,
            trustSelfSignedForServer = sessionStore.trustSelfSigned
        )

        val builder = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .sslSocketFactory(tls.sslSocketFactory, tls.trustManager)
            .hostnameVerifier(tls.hostnameVerifier)
            .addInterceptor { chain ->
                val original = chain.request()
                val reqBuilder = original.newBuilder()
                    .header("Accept", "application/json")
                val token = sessionStore.token
                if (!token.isNullOrBlank() && !original.url.encodedPath.endsWith("/as/user/login")) {
                    reqBuilder.header("X-Wiz-Token", token)
                }
                chain.proceed(reqBuilder.build())
            }

        if (BuildConfig.DEBUG) {
            val logger = HttpLoggingInterceptor().apply {
                level = HttpLoggingInterceptor.Level.BASIC
                redactHeader("X-Wiz-Token")
            }
            builder.addInterceptor(logger)
        }

        val client = builder.build()
        cachedClient = client
        cachedApi = null
        lastConfigSignature = sig
        return client
    }

    @Synchronized
    fun getApiService(): WizApiService {
        val client = getOkHttpClient()
        cachedApi?.let { return it }

        val gson = GsonBuilder()
            .setStrictness(Strictness.LENIENT)
            .create()

        val retrofit = Retrofit.Builder()
            .baseUrl("https://localhost/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create(gson))
            .build()

        return retrofit.create(WizApiService::class.java).also { cachedApi = it }
    }

    fun invalidate() {
        synchronized(this) {
            cachedClient = null
            cachedApi = null
            lastConfigSignature = null
        }
    }
}
