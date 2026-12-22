package com.awangbrace.wiznote

import com.awangbrace.wiznote.data.api.CreateNoteRequest
import com.awangbrace.wiznote.data.api.LoginRequest
import com.awangbrace.wiznote.data.api.SaveNoteRequest
import com.awangbrace.wiznote.data.api.WizApiService
import com.awangbrace.wiznote.data.api.WizTlsHelper
import com.google.gson.GsonBuilder
import com.google.gson.Strictness
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

class WizProtocolIntegrationTest {

    private lateinit var server: MockWebServer
    private lateinit var api: WizApiService
    private var activeToken: String? = null

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val builder = req.newBuilder()
                if (activeToken != null && !req.url.encodedPath.endsWith("/as/user/login")) {
                    builder.header("X-Wiz-Token", activeToken!!)
                }
                chain.proceed(builder.build())
            }
            .build()

        api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(client)
            .addConverterFactory(
                GsonConverterFactory.create(GsonBuilder().setStrictness(Strictness.LENIENT).create())
            )
            .build()
            .create(WizApiService::class.java)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun loginAndFetchCategoriesAndNoteCrud() = runBlocking {
        val base = server.url("").toString().trimEnd('/')

        // 1. Login
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "returnCode": 200,
                  "returnMessage": "OK",
                  "result": {
                    "token": "tok_demo_123",
                    "kbGuid": "kb_001",
                    "kbServer": "http://127.0.0.1:8080",
                    "user": { "displayName": "Wang", "userId": "demo@example.com" }
                  }
                }
                """.trimIndent()
            )
        )
        val loginResp = api.login("$base/as/user/login", LoginRequest("demo@example.com", "secret"))
        assertTrue(loginResp.isSuccess)
        assertEquals("tok_demo_123", loginResp.result?.token)
        assertEquals("kb_001", loginResp.result?.kbGuid)
        activeToken = loginResp.result?.token

        val loginReq = server.takeRequest()
        assertEquals("/as/user/login", loginReq.path)
        assertEquals("POST", loginReq.method)

        // 2. Categories with X-Wiz-Token
        server.enqueue(
            MockResponse().setBody(
                """{"returnCode":200,"result":["/My Notes/","/Tech/Android/"]}"""
            )
        )
        val catsResp = api.getCategories("$base/ks/category/all/kb_001")
        assertTrue(catsResp.isSuccess)
        assertEquals(listOf("/My Notes/", "/Tech/Android/"), catsResp.result)
        val catsReq = server.takeRequest()
        assertEquals("tok_demo_123", catsReq.getHeader("X-Wiz-Token"))

        // 3. Create + Save + Download Note
        server.enqueue(
            MockResponse().setBody(
                """{"returnCode":200,"result":{"docGuid":"doc_99","title":"test.md","category":"/My Notes/"}}"""
            )
        )
        val createResp = api.createNote(
            "$base/ks/note/create/kb_001",
            CreateNoteRequest("kb_001", "test.md", "/My Notes/", "<div># Hi</div>")
        )
        assertEquals("doc_99", createResp.result?.docGuid)
        server.takeRequest()

        server.enqueue(
            MockResponse().setBody(
                """{"returnCode":200,"result":{"docGuid":"doc_99","title":"test.md","category":"/My Notes/"}}"""
            )
        )
        val saveResp = api.saveNote(
            "$base/ks/note/save/kb_001/doc_99",
            SaveNoteRequest("kb_001", "doc_99", "test.md", "/My Notes/", "<div># Updated</div>")
        )
        assertTrue(saveResp.isSuccess)
        assertEquals("PUT", server.takeRequest().method)
    }

    @Test
    fun tlsHelperExtractsPrivateIpHostAndBuildsBundle() {
        val host = WizTlsHelper.extractHost("https://120.26.116.164:9005")
        assertEquals("120.26.116.164", host)

        val bundle = WizTlsHelper.buildTlsBundle(
            serverUrl = "https://120.26.116.164:9005",
            customCaPem = null,
            trustSelfSignedForServer = true
        )
        assertNotNull(bundle.sslSocketFactory)
        assertNotNull(bundle.trustManager)
        assertNotNull(bundle.hostnameVerifier)
    }

    @Test
    fun downloadNoteParsesTopLevelInfoAndHtml() = runBlocking {
        val base = server.url("").toString().trimEnd('/')
        activeToken = "tok_demo_123"
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "returnCode": 200,
                  "returnMessage": "OK",
                  "info": { "docGuid": "doc_1", "title": "个人信息.md", "category": "/My Notes/" },
                  "html": "<!DOCTYPE html><html><body><div># 个人信息</div></body></html>",
                  "resources": []
                }
                """.trimIndent()
            )
        )
        val env = api.downloadNote("$base/ks/note/download/kb_001/doc_1")
        assertTrue(env.isSuccess)
        val dl = env.toDownloadResult()
        assertEquals("个人信息.md", dl.info?.title)
        assertTrue(dl.html!!.contains("# 个人信息"))
    }
}
