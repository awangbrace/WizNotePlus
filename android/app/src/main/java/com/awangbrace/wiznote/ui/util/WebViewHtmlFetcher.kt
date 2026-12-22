package com.awangbrace.wiznote.ui.util

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONTokener
import kotlin.coroutines.resume

/**
 * Loads a URL inside a real offscreen Android WebView (Chromium JS engine + cookies)
 * as a fallback when direct OkHttp fetching hits WeChat/web JS challenges.
 */
object WebViewHtmlFetcher {

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun fetchRenderedHtml(context: Context, url: String, timeoutMs: Long = 12_000L): String? {
        return withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    val appCtx = context.applicationContext
                    val handler = Handler(Looper.getMainLooper())
                    var finished = false
                    val webView = WebView(appCtx)

                    fun finish(result: String?) {
                        if (finished) return
                        finished = true
                        handler.removeCallbacksAndMessages(null)
                        runCatching {
                            webView.stopLoading()
                            webView.destroy()
                        }
                        if (cont.isActive) cont.resume(result)
                    }

                    cont.invokeOnCancellation {
                        handler.post { finish(null) }
                    }

                    webView.settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        loadsImagesAutomatically = false
                        blockNetworkImage = true
                    }

                    fun pollDom(attempt: Int) {
                        if (finished) return
                        webView.evaluateJavascript(
                            "(function(){ var c = document.getElementById('js_content') || document.querySelector('article') || document.body; return { ready: !!(document.getElementById('js_content') || (c && (c.innerText || '').trim().length > 120)), html: document.documentElement ? document.documentElement.outerHTML : '' }; })()"
                        ) { raw ->
                            if (finished) return@evaluateJavascript
                            val parsed = runCatching {
                                val obj = JSONTokener(raw).nextValue() as? org.json.JSONObject
                                val ready = obj?.optBoolean("ready", false) == true
                                val html = obj?.optString("html", "").orEmpty()
                                ready to html
                            }.getOrNull()

                            if (parsed != null && (parsed.first || attempt >= 6) && parsed.second.length > 200) {
                                finish(parsed.second)
                            } else if (attempt < 6) {
                                handler.postDelayed({ pollDom(attempt + 1) }, 700L)
                            } else {
                                finish(parsed?.second?.takeIf { it.isNotBlank() })
                            }
                        }
                    }

                    webView.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                            handler.postDelayed({ pollDom(0) }, 600L)
                        }
                    }

                    webView.loadUrl(url)
                }
            }
        }
    }
}
