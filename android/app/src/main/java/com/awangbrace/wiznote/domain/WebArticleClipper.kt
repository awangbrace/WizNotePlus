package com.awangbrace.wiznote.domain

import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ClippedArticle(
    val title: String,
    val author: String?,
    val sourceUrl: String,
    val markdown: String,
    val remoteImageUrls: List<String>
)

/**
 * Clips WeChat Official Account (`mp.weixin.qq.com`) and general web articles
 * into Standard Markdown (CommonMark/GFM + YAML Frontmatter) and collects remote
 * image URLs so they can be localized into `index_files/` on wizserver.
 */
object WebArticleClipper {

    private val URL_REGEX = Regex("""https?://[^\s<>"'\]）)]+""", RegexOption.IGNORE_CASE)
    private val MULTI_NEWLINE_REGEX = Regex("""\n{3,}""")
    private val WX_FMT_REGEX = Regex("""[?&]wx_fmt=([a-zA-Z0-9]+)""", RegexOption.IGNORE_CASE)

    private const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    fun extractFirstUrl(text: String): String? {
        return URL_REGEX.find(text)?.value?.trimEnd('.', ',', ';', '。', '，', '！', '？')
    }

    fun clipUrl(url: String, client: OkHttpClient): ClippedArticle {
        val reqBuilder = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", MOBILE_UA)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")

        client.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("网页抓取失败 (HTTP ${resp.code})")
            }
            val html = resp.body?.string().orEmpty()
            if (html.isBlank()) {
                throw IllegalStateException("网页返回空内容")
            }
            return parseHtmlToMarkdown(url, html)
        }
    }

    fun downloadImageForClipping(
        imageUrl: String,
        pageUrl: String?,
        client: OkHttpClient
    ): Pair<String, ByteArray>? {
        val reqBuilder = Request.Builder()
            .url(imageUrl)
            .get()
            .header("User-Agent", MOBILE_UA)
            .header("Accept", "image/webp,image/apng,image/*,*/*;q=0.8")
        if (!pageUrl.isNullOrBlank()) {
            reqBuilder.header("Referer", pageUrl)
        } else if (imageUrl.contains("qpic.cn", ignoreCase = true)) {
            reqBuilder.header("Referer", "https://mp.weixin.qq.com/")
        }
        return runCatching {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val bytes = resp.body?.bytes() ?: return null
                // Skip tiny tracking pixels (< 512 bytes) or oversized > 15MB files
                if (bytes.size < 512 || bytes.size > 15 * 1024 * 1024) return null
                val rawMime = resp.header("Content-Type")?.substringBefore(";")?.trim().orEmpty()
                val mime = if (rawMime.startsWith("image/", ignoreCase = true)) {
                    rawMime.lowercase(Locale.ROOT)
                } else {
                    inferMimeFromUrl(imageUrl)
                }
                mime to bytes
            }
        }.getOrNull()
    }

    fun inferExtensionFromMimeOrUrl(mime: String, url: String): String {
        val wxFmt = WX_FMT_REGEX.find(url)?.groupValues?.getOrNull(1)?.lowercase(Locale.ROOT)
        if (!wxFmt.isNullOrBlank()) {
            return when (wxFmt) {
                "jpeg" -> "jpg"
                else -> wxFmt
            }
        }
        return when (mime.lowercase(Locale.ROOT)) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/svg+xml" -> "svg"
            "image/bmp" -> "bmp"
            else -> "jpg"
        }
    }

    private fun inferMimeFromUrl(url: String): String {
        val ext = inferExtensionFromMimeOrUrl("", url)
        return when (ext) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            else -> "image/jpeg"
        }
    }

    fun parseHtmlToMarkdown(url: String, html: String): ClippedArticle {
        val doc = Jsoup.parse(html, url)
        val isWeChat = url.contains("mp.weixin.qq.com", ignoreCase = true)

        val pageTitleRaw = doc.title().trim()
        val bodyTextPreview = doc.body()?.text()?.take(300).orEmpty()
        if (isWeChat && (
                doc.selectFirst("#js_content") == null && (
                    bodyTextPreview.contains("环境异常") ||
                    bodyTextPreview.contains("请在微信客户端打开") ||
                    html.contains("secitptpage")
                )
            )
        ) {
            throw IllegalStateException("微信触发了访问验证，请先在微信内复制全文或用系统浏览器打开后再分享")
        }

        val title = listOfNotNull(
            doc.selectFirst("#activity-name")?.text()?.trim(),
            doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim(),
            doc.selectFirst("h1")?.text()?.trim(),
            pageTitleRaw
        ).firstOrNull { it.isNotBlank() } ?: "网页剪藏"

        val author = listOfNotNull(
            doc.selectFirst("#js_name")?.text()?.trim(),
            doc.selectFirst("meta[name=author]")?.attr("content")?.trim(),
            doc.selectFirst("meta[property=og:site_name]")?.attr("content")?.trim()
        ).firstOrNull { it.isNotBlank() }

        val contentRoot: Element = if (isWeChat) {
            doc.selectFirst("#js_content")
                ?: doc.selectFirst(".rich_media_content")
                ?: doc.body()
        } else {
            doc.selectFirst("article")
                ?: doc.selectFirst("main")
                ?: doc.selectFirst(".article-content, .post-content, .entry-content, #content, .markdown-body")
                ?: doc.body()
        }

        // Remove non-content noise nodes
        contentRoot.select("script, style, noscript, iframe, nav, footer, aside, .qr_code_pc, .reward_area, .like_area").remove()

        val imageUrls = LinkedHashSet<String>()
        val mdBuilder = StringBuilder()
        renderChildren(contentRoot, mdBuilder, imageUrls, listDepth = 0)

        val cleanedBody = MULTI_NEWLINE_REGEX.replace(
            mdBuilder.toString()
                .replace("\r\n", "\n")
                .lines()
                .joinToString("\n") { it.trimEnd() }
                .trim(),
            "\n\n"
        )

        if (cleanedBody.isBlank()) {
            throw IllegalStateException("未能提取到有效正文内容")
        }

        val nowStr = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.getDefault()).format(Date())
        val finalMd = buildString {
            append("---\n")
            append("title: ").append(escapeYamlScalar(title)).append("\n")
            if (!author.isNullOrBlank()) {
                append("author: ").append(escapeYamlScalar(author)).append("\n")
            }
            append("source: ").append(url).append("\n")
            append("clipped_at: ").append(nowStr).append("\n")
            append("---\n\n")
            append("# ").append(title).append("\n\n")
            append(cleanedBody)
        }

        return ClippedArticle(
            title = title,
            author = author,
            sourceUrl = url,
            markdown = finalMd,
            remoteImageUrls = imageUrls.toList()
        )
    }

    private fun escapeYamlScalar(value: String): String {
        val clean = value.replace("\n", " ").replace("\r", " ").trim()
        return if (clean.any { it in ":#{}[],&*?|-<>=!%@`\"'" }) {
            "\"${clean.replace("\\", "\\\\").replace("\"", "\\\"")}\""
        } else {
            clean
        }
    }

    private fun renderChildren(
        parent: Element,
        out: StringBuilder,
        imageUrls: MutableSet<String>,
        listDepth: Int
    ) {
        for (node in parent.childNodes()) {
            renderNode(node, out, imageUrls, listDepth)
        }
    }

    private fun renderNode(
        node: Node,
        out: StringBuilder,
        imageUrls: MutableSet<String>,
        listDepth: Int
    ) {
        when (node) {
            is TextNode -> {
                val text = node.text().replace("\u00A0", " ")
                if (text.isNotBlank()) {
                    out.append(text.replace(Regex("""\s+"""), " "))
                }
            }
            is Element -> {
                when (node.tagName().lowercase(Locale.ROOT)) {
                    "h1", "h2", "h3", "h4", "h5", "h6" -> {
                        val level = node.tagName().substring(1).toIntOrNull()?.coerceIn(1, 6) ?: 2
                        val headingText = node.text().trim()
                        if (headingText.isNotEmpty()) {
                            ensureDoubleNewline(out)
                            out.append("#".repeat(level)).append(" ").append(headingText).append("\n\n")
                        }
                    }
                    "p" -> {
                        val inner = StringBuilder()
                        renderChildren(node, inner, imageUrls, listDepth)
                        val txt = inner.toString().trim()
                        if (txt.isNotEmpty()) {
                            ensureDoubleNewline(out)
                            out.append(txt).append("\n\n")
                        }
                    }
                    "section", "div", "article" -> {
                        val hasBlockChild = node.children().any {
                            it.tagName().lowercase(Locale.ROOT) in setOf(
                                "p", "div", "section", "h1", "h2", "h3", "h4", "h5", "h6",
                                "ul", "ol", "pre", "blockquote", "table", "img", "figure"
                            )
                        }
                        if (hasBlockChild) {
                            renderChildren(node, out, imageUrls, listDepth)
                            ensureNewline(out)
                        } else {
                            val inner = StringBuilder()
                            renderChildren(node, inner, imageUrls, listDepth)
                            val txt = inner.toString().trim()
                            if (txt.isNotEmpty()) {
                                ensureDoubleNewline(out)
                                out.append(txt).append("\n\n")
                            }
                        }
                    }
                    "br" -> out.append("\n")
                    "hr" -> {
                        ensureDoubleNewline(out)
                        out.append("---\n\n")
                    }
                    "strong", "b" -> {
                        if (node.selectFirst("img, br, p, div, section") != null) {
                            renderChildren(node, out, imageUrls, listDepth)
                        } else {
                            val txt = node.text().trim()
                            if (txt.isNotEmpty()) out.append("**").append(txt).append("**")
                        }
                    }
                    "em", "i" -> {
                        if (node.selectFirst("img, br, p, div, section") != null) {
                            renderChildren(node, out, imageUrls, listDepth)
                        } else {
                            val txt = node.text().trim()
                            if (txt.isNotEmpty()) out.append("*").append(txt).append("*")
                        }
                    }
                    "del", "s", "strike" -> {
                        val txt = node.text().trim()
                        if (txt.isNotEmpty()) out.append("~~").append(txt).append("~~")
                    }
                    "code" -> {
                        if (node.parent()?.tagName()?.equals("pre", ignoreCase = true) == true) {
                            out.append(node.wholeText())
                        } else {
                            val txt = node.text().trim()
                            if (txt.isNotEmpty()) out.append("`").append(txt).append("`")
                        }
                    }
                    "pre" -> {
                        val codeEl = node.selectFirst("code")
                        val langClass = codeEl?.className().orEmpty()
                        val lang = Regex("""language-([a-zA-Z0-9_+-]+)""").find(langClass)?.groupValues?.getOrNull(1).orEmpty()
                        val code = (codeEl?.wholeText() ?: node.wholeText()).trimEnd()
                        if (code.isNotBlank()) {
                            ensureDoubleNewline(out)
                            out.append("```").append(lang).append("\n")
                            out.append(code).append("\n```\n\n")
                        }
                    }
                    "blockquote" -> {
                        val inner = StringBuilder()
                        renderChildren(node, inner, imageUrls, listDepth)
                        val lines = inner.toString().trim().lines().filter { it.isNotBlank() }
                        if (lines.isNotEmpty()) {
                            ensureDoubleNewline(out)
                            lines.forEach { out.append("> ").append(it.trim()).append("\n") }
                            out.append("\n")
                        }
                    }
                    "ul" -> {
                        ensureNewline(out)
                        for (li in node.children().filter { it.tagName().equals("li", ignoreCase = true) }) {
                            val inner = StringBuilder()
                            renderChildren(li, inner, imageUrls, listDepth + 1)
                            val txt = inner.toString().trim()
                            if (txt.isNotEmpty()) {
                                out.append("  ".repeat(listDepth)).append("- ").append(txt).append("\n")
                            }
                        }
                        if (listDepth == 0) out.append("\n")
                    }
                    "ol" -> {
                        ensureNewline(out)
                        node.children().filter { it.tagName().equals("li", ignoreCase = true) }.forEachIndexed { idx, li ->
                            val inner = StringBuilder()
                            renderChildren(li, inner, imageUrls, listDepth + 1)
                            val txt = inner.toString().trim()
                            if (txt.isNotEmpty()) {
                                out.append("  ".repeat(listDepth)).append("${idx + 1}. ").append(txt).append("\n")
                            }
                        }
                        if (listDepth == 0) out.append("\n")
                    }
                    "img" -> {
                        val rawSrc = listOf(
                            node.attr("data-src"),
                            node.attr("data-original"),
                            node.attr("data-lazy-src"),
                            node.attr("src")
                        ).firstOrNull { it.isNotBlank() && !it.startsWith("data:image/svg", ignoreCase = true) }
                        if (!rawSrc.isNullOrBlank()) {
                            val resolved = when {
                                rawSrc.startsWith("//") -> "https:$rawSrc"
                                rawSrc.startsWith("http://", true) || rawSrc.startsWith("https://", true) -> rawSrc
                                else -> node.absUrl("src").ifBlank { rawSrc }
                            }
                            if (resolved.startsWith("http://", true) || resolved.startsWith("https://", true)) {
                                imageUrls.add(resolved)
                                val alt = node.attr("alt").trim().replace("[", "").replace("]", "")
                                ensureDoubleNewline(out)
                                out.append("![").append(alt).append("](").append(resolved).append(")\n\n")
                            }
                        }
                    }
                    "a" -> {
                        val href = node.absUrl("href").ifBlank { node.attr("href") }.trim()
                        val text = node.text().trim()
                        if (text.isNotEmpty() && (href.startsWith("http://", true) || href.startsWith("https://", true))) {
                            out.append("[").append(text).append("](").append(href).append(")")
                        } else if (text.isNotEmpty()) {
                            out.append(text)
                        }
                    }
                    "table" -> {
                        val rows = node.select("tr")
                        if (rows.isNotEmpty()) {
                            ensureDoubleNewline(out)
                            rows.forEachIndexed { rIdx, tr ->
                                val cells = tr.select("th, td").map { it.text().trim().replace("|", "\\|") }
                                if (cells.isNotEmpty()) {
                                    out.append("| ").append(cells.joinToString(" | ")).append(" |\n")
                                    if (rIdx == 0) {
                                        out.append("| ").append(cells.joinToString(" | ") { "---" }).append(" |\n")
                                    }
                                }
                            }
                            out.append("\n")
                        }
                    }
                    else -> renderChildren(node, out, imageUrls, listDepth)
                }
            }
        }
    }

    private fun ensureNewline(out: StringBuilder) {
        if (out.isNotEmpty() && !out.endsWith("\n")) {
            out.append("\n")
        }
    }

    private fun ensureDoubleNewline(out: StringBuilder) {
        if (out.isEmpty()) return
        if (!out.endsWith("\n")) out.append("\n\n")
        else if (!out.endsWith("\n\n")) out.append("\n")
    }
}
