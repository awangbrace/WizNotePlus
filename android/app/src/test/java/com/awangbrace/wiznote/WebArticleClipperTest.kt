package com.awangbrace.wiznote

import com.awangbrace.wiznote.domain.WebArticleClipper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebArticleClipperTest {

    @Test
    fun extractsUrlFromWeChatShareText() {
        val shared = "深度解析大模型推理优化 https://mp.weixin.qq.com/s/AbCdEf123456"
        assertEquals(
            "https://mp.weixin.qq.com/s/AbCdEf123456",
            WebArticleClipper.extractFirstUrl(shared)
        )
    }

    @Test
    fun clipsWeChatArticleWithLazyImagesToStandardMarkdown() {
        val html = """
            <!DOCTYPE html>
            <html>
            <head><title>Ignored Title</title></head>
            <body>
              <h1 id="activity-name">GPU 调度架构实战</h1>
              <a id="js_name">架构师笔记</a>
              <div id="js_content">
                <p>第一段包含<strong>重点内容</strong>与<a href="https://example.com">参考链接</a>。</p>
                <h2>核心流程</h2>
                <section>
                  <img data-src="https://mmbiz.qpic.cn/mmbiz_png/demo1/640?wx_fmt=png" alt="架构图" />
                </section>
                <pre><code class="language-kotlin">val x = 42</code></pre>
                <ul>
                  <li>步骤一</li>
                  <li>步骤二</li>
                </ul>
              </div>
            </body>
            </html>
        """.trimIndent()

        val clipped = WebArticleClipper.parseHtmlToMarkdown("https://mp.weixin.qq.com/s/test123", html)
        assertEquals("GPU 调度架构实战", clipped.title)
        assertEquals("架构师笔记", clipped.author)
        assertEquals(1, clipped.remoteImageUrls.size)
        assertEquals("https://mmbiz.qpic.cn/mmbiz_png/demo1/640?wx_fmt=png", clipped.remoteImageUrls[0])
        assertTrue(clipped.markdown.startsWith("---\ntitle: GPU 调度架构实战\nauthor: 架构师笔记\nsource: https://mp.weixin.qq.com/s/test123"))
        assertTrue(clipped.markdown.contains("## 核心流程"))
        assertTrue(clipped.markdown.contains("**重点内容**"))
        assertTrue(clipped.markdown.contains("![架构图](https://mmbiz.qpic.cn/mmbiz_png/demo1/640?wx_fmt=png)"))
        assertTrue(clipped.markdown.contains("```kotlin\nval x = 42\n```"))
        assertTrue(clipped.markdown.contains("- 步骤一"))
    }

    @Test(expected = IllegalStateException::class)
    fun throwsClearErrorOnWeChatVerificationPage() {
        val blockedHtml = "<html><body><div>当前环境异常，完成验证后即可继续访问</div></body></html>"
        WebArticleClipper.parseHtmlToMarkdown("https://mp.weixin.qq.com/s/blocked", blockedHtml)
    }

    @Test
    fun parsesRealFetchedWeChatHtmlIfPresent() {
        val f = java.io.File("/tmp/wx_test.html")
        if (!f.exists()) return
        val html = f.readText(Charsets.UTF_8)
        val clipped = WebArticleClipper.parseHtmlToMarkdown("https://mp.weixin.qq.com/s/9Qblsn7BzB1dFiNGxo-qLQ", html)
        assertTrue(clipped.title.contains("Anthropic"))
        assertEquals("机智流", clipped.author)
        assertTrue(clipped.markdown.length > 1000)
        assertTrue(clipped.remoteImageUrls.isNotEmpty())
        println("Real WeChat clip OK: title=" + clipped.title + ", chars=" + clipped.markdown.length + ", imgs=" + clipped.remoteImageUrls.size)
    }
}
