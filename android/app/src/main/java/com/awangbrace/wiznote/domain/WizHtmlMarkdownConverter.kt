package com.awangbrace.wiznote.domain

import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class MarkdownHeading(
    val id: String,
    val level: Int,
    val text: String,
    val lineIndex: Int = 0,
    val charOffset: Int = 0
)

/**
 * Bidirectional converter between WizNotePlus / wizserver HTML documents and Markdown text,
 * plus an enhanced mobile HTML renderer with TOC anchors, code block language headers,
 * interactive task checkboxes, math styling, and customizable typography.
 */
object WizHtmlMarkdownConverter {

    /**
     * Generates a cross-platform ASCII-safe image filename per STANDARD_MARKDOWN_SPEC.md §4:
     * `img_<yyyyMMdd_HHmmss>_<6-char-hex-hash>.<ext>`
     */
    fun generateStandardImageFileName(
        mimeOrExt: String,
        timestampMs: Long = System.currentTimeMillis(),
        seed: String = UUID.randomUUID().toString()
    ): String {
        val rawExt = mimeOrExt.substringAfter('/', mimeOrExt)
            .substringAfterLast('.')
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]"), "")
        val ext = when {
            rawExt.isEmpty() -> "png"
            rawExt == "jpeg" -> "jpg"
            else -> rawExt
        }
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(timestampMs))
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$timestampMs:$seed".toByteArray(Charsets.UTF_8))
        val shortHash = digest.take(3).joinToString("") { "%02x".format(it) }
        return "img_${ts}_${shortHash}.$ext"
    }

    /**
     * Formats a conflict copy title per STANDARD_MARKDOWN_SPEC.md §6.1:
     * `<base> (冲突副本 YYYY-MM-DD HH:mm).md` (or `<title> (冲突副本 YYYY-MM-DD HH:mm)`).
     */
    fun formatConflictCopyTitle(
        title: String,
        isMarkdown: Boolean,
        timestampMs: Long = System.currentTimeMillis()
    ): String {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(timestampMs))
        return if (isMarkdown) {
            val base = title.removeSuffix(".md").removeSuffix(".MD")
            "$base (冲突副本 $ts).md"
        } else {
            "$title (冲突副本 $ts)"
        }
    }

    /**
     * Extracts the target document GUID from either:
     * - `http(s)://<host>/wapp/folder/<kbGuid>?...docGuid=<docGuid>`
     * - `wiz://open_document?...guid=<docGuid>`
     */
    fun extractInternalDocGuidFromUrl(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        return runCatching {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
            val rawQuery = uri.rawQuery ?: return null
            val params = rawQuery.split('&')
                .mapNotNull { part ->
                    val idx = part.indexOf('=')
                    if (idx <= 0) null
                    else {
                        val key = part.substring(0, idx).lowercase(Locale.US)
                        val value = URLDecoder.decode(part.substring(idx + 1), "UTF-8")
                        key to value
                    }
                }
                .toMap()

            when (scheme) {
                "http", "https" -> {
                    val path = uri.path.orEmpty()
                    if (Regex("""^/wapp/folder/[^/?#]+/?$""", RegexOption.IGNORE_CASE).matches(path)) {
                        params["docguid"]?.takeIf { it.isNotBlank() }
                    } else {
                        null
                    }
                }
                "wiz" -> {
                    val hostOrPath = (uri.rawAuthority.orEmpty() + uri.path.orEmpty()).lowercase(Locale.US)
                    if (hostOrPath.contains("open_document")) {
                        params["guid"]?.takeIf { it.isNotBlank() }
                    } else {
                        null
                    }
                }
                else -> null
            }
        }.getOrNull()
    }

    private val BODY_REGEX = Regex("""<body[^>]*>([\s\S]*?)</body>""", RegexOption.IGNORE_CASE)
    private val SCRIPT_STYLE_REGEX = Regex("""<(script|style)[^>]*>[\s\S]*?</\1>""", RegexOption.IGNORE_CASE)
    private val SINGLE_PRE_REGEX = Regex("""^<pre[^>]*>([\s\S]*?)</pre>$""", RegexOption.IGNORE_CASE)
    private val EMPTY_DIV_REGEX = Regex("""<div[^>]*>\s*<br\s*/?>\s*</div>""", RegexOption.IGNORE_CASE)
    private val EMPTY_P_REGEX = Regex("""<p[^>]*>\s*<br\s*/?>\s*</p>""", RegexOption.IGNORE_CASE)
    private val BR_REGEX = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val BLOCK_CLOSE_REGEX = Regex("""</(div|p|li|h[1-6]|tr|blockquote)>""", RegexOption.IGNORE_CASE)
    private val BLOCK_OPEN_REGEX = Regex("""<(div|p|blockquote)[^>]*>""", RegexOption.IGNORE_CASE)
    private val ANY_TAG_REGEX = Regex("""<[^>]+>""")
    private val BLOCK_TAG_PRESENT_REGEX = Regex("""<(div|p)\b""", RegexOption.IGNORE_CASE)
    private val TABLE_SEP_REGEX = Regex("""^\|[\s:|\-]+\|$""")
    private val HEADING_REGEX = Regex("""^(#{1,6})\s+(.*)$""")
    private val HR_REGEX = Regex("""^(\*\*\*|---|___)$""")
    private val TASK_REGEX = Regex("""^(\s*[-*+]\s+)\[([ xX])](\s+.*)$""")
    private val UL_REGEX = Regex("""^[-*+]\s+(.*)$""")
    private val OL_REGEX = Regex("""^\d+\.\s+(.*)$""")
    private val INLINE_CODE_REGEX = Regex("""`([^`]+)`""")
    private val INLINE_MATH_REGEX = Regex("""(?<!\$)\$([^$\n]+)\$(?!\$)""")
    private val IMAGE_REGEX = Regex("""!\[([^\]]*)]\(([^)]+)\)""")
    private val LINK_REGEX = Regex("""\[([^\]]+)]\(([^)]+)\)""")
    private val BOLD_REGEX = Regex("""\*\*([^*]+)\*\*""")
    private val ITALIC_REGEX = Regex("""(?<!\*)\*([^*]+)\*(?!\*)""")
    private val STRIKE_REGEX = Regex("""~~([^~]+)~~""")
    private val HIGHLIGHT_REGEX = Regex("""==([^=]+)==""")

    fun isMarkdownTitle(title: String): Boolean =
        title.trim().endsWith(".md", ignoreCase = true)

    /**
     * Parses optional leading YAML Frontmatter (`--- ... ---`) and returns
     * (key-value pairs, bodyStartLineIndex). Returns (emptyList, 0) if absent.
     */
    fun parseFrontmatter(markdown: String): Pair<List<Pair<String, String>>, Int> {
        val lines = markdown.replace("\r\n", "\n").split("\n")
        if (lines.isEmpty() || lines[0].trim() != "---") return emptyList<Pair<String, String>>() to 0
        val entries = mutableListOf<Pair<String, String>>()
        for (idx in 1 until lines.size) {
            val t = lines[idx].trim()
            if (t == "---" || t == "...") {
                return entries to (idx + 1)
            }
            if (t.isNotEmpty() && !t.startsWith("#")) {
                val colon = t.indexOf(':')
                if (colon > 0) {
                    val k = t.substring(0, colon).trim()
                    val v = t.substring(colon + 1).trim()
                    if (k.isNotEmpty()) entries.add(k to v)
                }
            }
        }
        return emptyList<Pair<String, String>>() to 0
    }

    /**
     * Extracts heading outline with exact lineIndex and charOffset for TOC jump
     * across Reading, Editing, and Split modes. Skips YAML Frontmatter and code fences.
     */
    fun extractHeadings(markdown: String): List<MarkdownHeading> {
        val normalized = markdown.replace("\r\n", "\n")
        val lines = normalized.split("\n")
        val (_, bodyStartLine) = parseFrontmatter(normalized)
        val result = mutableListOf<MarkdownHeading>()
        var inCodeBlock = false
        var headingIdx = 0
        var offset = 0
        for (lineIdx in lines.indices) {
            val line = lines[lineIdx]
            val lineStartOffset = offset
            offset += line.length + 1
            if (lineIdx < bodyStartLine) continue
            val trimmed = line.trim()
            if (trimmed.startsWith("```")) {
                inCodeBlock = !inCodeBlock
                continue
            }
            if (inCodeBlock) continue
            val match = HEADING_REGEX.find(trimmed)
            if (match != null) {
                val level = match.groupValues[1].length
                val text = match.groupValues[2].trim()
                result.add(
                    MarkdownHeading(
                        id = "h-$headingIdx",
                        level = level,
                        text = text,
                        lineIndex = lineIdx,
                        charOffset = lineStartOffset
                    )
                )
                headingIdx++
            }
        }
        return result
    }

    /**
     * Toggles the N-th task checkbox line (`- [ ]` <-> `- [x]`) in Markdown text.
     */
    fun toggleTaskCheckbox(markdown: String, targetLineIndex: Int): String {
        val lines = markdown.replace("\r\n", "\n").split("\n").toMutableList()
        if (targetLineIndex !in lines.indices) return markdown
        val match = TASK_REGEX.find(lines[targetLineIndex]) ?: return markdown
        val prefix = match.groupValues[1]
        val checked = match.groupValues[2].equals("x", ignoreCase = true)
        val suffix = match.groupValues[3]
        val nextMark = if (checked) " " else "x"
        lines[targetLineIndex] = "$prefix[$nextMark]$suffix"
        return lines.joinToString("\n")
    }

    /**
     * True when [raw] is a WizNote Markdown shell (full HTML document, `<pre>` wrapper,
     * or the classic per-line `<div>`/`<p>` body with no outer document).
     * Markdown that only mentions a tag later, such as `# Title\n<div>later</div>`, is not a shell.
     */
    fun looksLikeWizMarkdownShell(raw: String): Boolean {
        val trimmed = raw.trimStart('\uFEFF').trimStart()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase(Locale.US)
        if (lower.startsWith("<!doctype html") || lower.startsWith("<html") || lower.contains("<body")) {
            return true
        }
        if (lower.startsWith("<pre") && isTagBoundary(lower, 4) && lower.contains("</pre>")) {
            return true
        }
        return looksLikeBlockShell(trimmed)
    }

    fun normalizeMarkdownSource(raw: String): String {
        if (!looksLikeWizMarkdownShell(raw)) return raw
        val extracted = extractMarkdownFromWizHtml(raw)
        return extracted.ifBlank { raw }
    }

    fun markdownBodyForEditor(isMarkdown: Boolean, markdown: String?, html: String?): String {
        if (!isMarkdown) return html.orEmpty()
        val raw = markdown?.takeIf { it.isNotEmpty() } ?: html.orEmpty()
        return normalizeMarkdownSource(raw)
    }

    private fun looksLikeBlockShell(raw: String): Boolean {
        val lower = raw.trimStart().lowercase(Locale.US)
        val nameLen = when {
            lower.startsWith("<div") -> 4
            lower.startsWith("<p") -> 2
            else -> return false
        }
        if (!isTagBoundary(lower, nameLen)) return false
        return lower.contains("</div>") || lower.contains("</p>")
    }

    private fun isTagBoundary(lower: String, index: Int): Boolean {
        val ch = lower.getOrNull(index) ?: return false
        return ch == '>' || ch == '/' || ch.isWhitespace()
    }

    /**
     * Extracts clean Markdown text from a WizNote HTML document.
     */
    fun extractMarkdownFromWizHtml(html: String): String {
        if (html.isBlank()) return ""

        val bodyMatch = BODY_REGEX.find(html)
        var content = bodyMatch?.groupValues?.get(1) ?: html

        content = content.replace(SCRIPT_STYLE_REGEX, "")

        val trimmed = content.trim()
        val preMatch = SINGLE_PRE_REGEX.find(trimmed)
        if (preMatch != null) {
            val inner = unescapeHtml(preMatch.groupValues[1]).replace("\r\n", "\n")
            if (!looksLikeBlockShell(inner)) {
                return inner
            }
            content = inner
        }

        if (BLOCK_TAG_PRESENT_REGEX.containsMatchIn(content)) {
            content = content.replace("\r\n", "").replace("\n", "")
        }

        content = content
            .replace(EMPTY_DIV_REGEX, "\n")
            .replace(EMPTY_P_REGEX, "\n")
            .replace(BR_REGEX, "\n")
            .replace(BLOCK_CLOSE_REGEX, "\n")
            .replace(BLOCK_OPEN_REGEX, "")
            .replace(ANY_TAG_REGEX, "")

        return unescapeHtml(content)
            .replace("\r\n", "\n")
            .removeSuffix("\n")
    }

    /**
     * Wraps Markdown text into a WizNotePlus-compatible HTML document.
     */
    fun wrapMarkdownAsWizHtml(title: String, markdown: String): String {
        val escapedTitle = escapeHtml(title)
        val lines = markdown.replace("\r\n", "\n").split("\n")
        val bodyHtml = lines.joinToString("\n") { line ->
            if (line.isEmpty()) {
                "<div><br/></div>"
            } else {
                "<div>${escapeHtml(line)}</div>"
            }
        }
        return buildString {
            append("<!DOCTYPE html>\n")
            append("<html>\n<head>\n")
            append("<meta charset=\"utf-8\"/>\n")
            append("<title>").append(escapedTitle).append("</title>\n")
            append("</head>\n<body>\n")
            append(bodyHtml)
            append("\n</body>\n</html>")
        }
    }

    /**
     * Renders Markdown into a polished, responsive mobile HTML page for WebView reading/preview.
     */
    fun renderMarkdownToPreviewHtml(
        markdown: String,
        isDark: Boolean,
        fontSizePx: Int = 16
    ): String {
        val source = normalizeMarkdownSource(markdown)
        val lines = source.replace("\r\n", "\n").split("\n")
        val out = StringBuilder()
        var inCodeBlock = false
        var codeLang = ""
        val codeBuffer = StringBuilder()
        var inMathBlock = false
        val mathBuffer = StringBuilder()
        var inUl = false
        var inOl = false
        var inTable = false
        var inBlockquote = false
        var headingIdx = 0

        fun closeLists() {
            if (inUl) { out.append("</ul>\n"); inUl = false }
            if (inOl) { out.append("</ol>\n"); inOl = false }
        }

        fun closeTable() {
            if (inTable) { out.append("</tbody></table></div>\n"); inTable = false }
        }

        fun closeBlockquote() {
            if (inBlockquote) { out.append("</blockquote>\n"); inBlockquote = false }
        }

        fun flushCodeBlock() {
            val langLabel = codeLang.ifBlank { "text" }
            val rawCode = codeBuffer.toString().trimEnd('\n')
            val codeText = escapeHtml(rawCode)
            if (langLabel.equals("mermaid", ignoreCase = true)) {
                out.append("<div class=\"mermaid-card\"><div class=\"mermaid\">")
                    .append(codeText)
                    .append("</div></div>\n")
            } else {
                out.append("<div class=\"code-card\">")
                out.append("<div class=\"code-header\"><span class=\"code-lang\">")
                    .append(escapeHtml(langLabel))
                    .append("</span><button class=\"copy-btn\" onclick=\"copyCode(this)\">复制</button></div>")
                out.append("<pre><code>").append(codeText).append("</code></pre></div>\n")
            }
            codeBuffer.clear()
            codeLang = ""
            inCodeBlock = false
        }

        val (fmEntries, bodyStartLine) = parseFrontmatter(source)
        if (bodyStartLine > 0) {
            out.append("<details class=\"frontmatter-card\"><summary>文档属性 (")
                .append(fmEntries.size)
                .append(")</summary><dl class=\"fm-grid\">")
            fmEntries.forEach { (k, v) ->
                out.append("<dt>").append(escapeHtml(k)).append("</dt><dd>")
                    .append(escapeHtml(v)).append("</dd>")
            }
            out.append("</dl></details>\n")
        }

        var i = bodyStartLine
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()

            // Fenced code blocks
            if (trimmed.startsWith("```")) {
                closeLists()
                closeTable()
                closeBlockquote()
                if (!inCodeBlock) {
                    inCodeBlock = true
                    codeLang = trimmed.removePrefix("```").trim()
                    codeBuffer.clear()
                } else {
                    flushCodeBlock()
                }
                i++
                continue
            }

            if (inCodeBlock) {
                codeBuffer.append(line).append("\n")
                i++
                continue
            }

            // Display math blocks $$...$$
            if (trimmed == "$$") {
                closeLists()
                closeTable()
                closeBlockquote()
                if (!inMathBlock) {
                    inMathBlock = true
                    mathBuffer.clear()
                } else {
                    out.append("<div class=\"math-block\">")
                        .append(escapeHtml(mathBuffer.toString().trim()))
                        .append("</div>\n")
                    inMathBlock = false
                }
                i++
                continue
            }

            if (inMathBlock) {
                mathBuffer.append(line).append("\n")
                i++
                continue
            }

            // Pipe tables
            if (trimmed.startsWith("|") && trimmed.endsWith("|") && trimmed.length > 2) {
                closeLists()
                closeBlockquote()
                val nextLine = lines.getOrNull(i + 1)?.trim() ?: ""
                if (!inTable && TABLE_SEP_REGEX.matches(nextLine)) {
                    inTable = true
                    val headers = splitTableRow(trimmed)
                    out.append("<div class=\"table-wrap\"><table><thead><tr>")
                    headers.forEach { out.append("<th>").append(renderInline(it)).append("</th>") }
                    out.append("</tr></thead><tbody>\n")
                    i += 2
                    continue
                } else if (inTable) {
                    val cells = splitTableRow(trimmed)
                    out.append("<tr>")
                    cells.forEach { out.append("<td>").append(renderInline(it)).append("</td>") }
                    out.append("</tr>\n")
                    i++
                    continue
                }
            } else {
                closeTable()
            }

            if (trimmed.isEmpty()) {
                closeLists()
                closeBlockquote()
                i++
                continue
            }

            // Blockquote
            if (trimmed.startsWith(">")) {
                closeLists()
                if (!inBlockquote) {
                    out.append("<blockquote>\n")
                    inBlockquote = true
                }
                val quoteText = trimmed.removePrefix(">").trim()
                if (quoteText.isNotEmpty()) {
                    out.append("<p>").append(renderInline(quoteText)).append("</p>\n")
                }
                i++
                continue
            } else {
                closeBlockquote()
            }

            // Headings with anchor IDs for TOC jump
            val headingMatch = HEADING_REGEX.find(trimmed)
            if (headingMatch != null) {
                closeLists()
                val level = headingMatch.groupValues[1].length
                val anchor = "h-${headingIdx++}"
                out.append("<h$level id=\"$anchor\">")
                    .append(renderInline(headingMatch.groupValues[2]))
                    .append("</h$level>\n")
                i++
                continue
            }

            // Horizontal rule
            if (HR_REGEX.matches(trimmed)) {
                closeLists()
                out.append("<hr/>\n")
                i++
                continue
            }

            // Interactive task list item
            val taskMatch = TASK_REGEX.find(line)
            if (taskMatch != null) {
                if (inOl) { out.append("</ol>\n"); inOl = false }
                if (!inUl) { out.append("<ul class=\"task-list\">\n"); inUl = true }
                val checked = taskMatch.groupValues[2].equals("x", ignoreCase = true)
                val checkedAttr = if (checked) "checked" else ""
                val doneClass = if (checked) " class=\"task-done\"" else ""
                out.append("<li$doneClass>")
                    .append("<input type=\"checkbox\" $checkedAttr onclick=\"toggleTask($i)\"/> ")
                    .append("<span>").append(renderInline(taskMatch.groupValues[3].trim())).append("</span>")
                    .append("</li>\n")
                i++
                continue
            }

            // Unordered list
            val ulMatch = UL_REGEX.find(trimmed)
            if (ulMatch != null) {
                if (inOl) { out.append("</ol>\n"); inOl = false }
                if (!inUl) { out.append("<ul>\n"); inUl = true }
                out.append("<li>").append(renderInline(ulMatch.groupValues[1])).append("</li>\n")
                i++
                continue
            }

            // Ordered list
            val olMatch = OL_REGEX.find(trimmed)
            if (olMatch != null) {
                if (inUl) { out.append("</ul>\n"); inUl = false }
                if (!inOl) { out.append("<ol>\n"); inOl = true }
                out.append("<li>").append(renderInline(olMatch.groupValues[1])).append("</li>\n")
                i++
                continue
            }

            closeLists()
            out.append("<p>").append(renderInline(trimmed)).append("</p>\n")
            i++
        }

        if (inCodeBlock) flushCodeBlock()
        closeLists()
        closeTable()
        closeBlockquote()

        return wrapWithMobileStyles(out.toString(), isDark, fontSizePx)
    }

    /**
     * Wraps raw WizNote HTML with mobile-friendly viewport & typography CSS.
     */
    fun wrapRawHtmlForMobile(rawHtml: String, isDark: Boolean, fontSizePx: Int = 16): String {
        val styleBlock = buildCss(isDark, fontSizePx)
        return if (rawHtml.contains("</head>", ignoreCase = true)) {
            rawHtml.replaceFirst(
                Regex("</head>", RegexOption.IGNORE_CASE),
                "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\"/>$styleBlock</head>"
            )
        } else {
            wrapWithMobileStyles(rawHtml, isDark, fontSizePx)
        }
    }

    private fun splitTableRow(row: String): List<String> =
        row.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }

    private fun renderInline(text: String): String {
        var s = escapeHtml(text)
        s = s.replace(INLINE_CODE_REGEX) { "<code>${it.groupValues[1]}</code>" }
        s = s.replace(INLINE_MATH_REGEX) { "<span class=\"math-inline\">${it.groupValues[1]}</span>" }
        s = s.replace(IMAGE_REGEX) { "<img src=\"${it.groupValues[2]}\" alt=\"${it.groupValues[1]}\" onclick=\"openImage(this.src)\"/>" }
        s = s.replace(LINK_REGEX) { "<a href=\"${it.groupValues[2]}\">${it.groupValues[1]}</a>" }
        s = s.replace(HIGHLIGHT_REGEX) { "<mark>${it.groupValues[1]}</mark>" }
        s = s.replace(BOLD_REGEX) { "<strong>${it.groupValues[1]}</strong>" }
        s = s.replace(ITALIC_REGEX) { "<em>${it.groupValues[1]}</em>" }
        s = s.replace(STRIKE_REGEX) { "<del>${it.groupValues[1]}</del>" }
        return s
    }

    private fun wrapWithMobileStyles(bodyContent: String, isDark: Boolean, fontSizePx: Int): String = """
        <!DOCTYPE html>
        <html>
        <head>
            <meta charset="utf-8"/>
            <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=3.0"/>
            ${buildCss(isDark, fontSizePx)}
        </head>
        <body>
            <article class="md-body">
                $bodyContent
            </article>
            <script>
                function toggleTask(lineIdx) {
                    if (window.WizBridge && window.WizBridge.onToggleTask) {
                        window.WizBridge.onToggleTask(lineIdx);
                    }
                }
                function copyCode(btn) {
                    var pre = btn.parentElement.nextElementSibling;
                    if (!pre) return;
                    var text = pre.innerText || pre.textContent || "";
                    if (window.WizBridge && window.WizBridge.onCopyText) {
                        window.WizBridge.onCopyText(text);
                        btn.innerText = "已复制";
                        setTimeout(function() { btn.innerText = "复制"; }, 1400);
                    }
                }
                function openImage(src) {
                    if (src && window.WizBridge && window.WizBridge.onImageClick) {
                        window.WizBridge.onImageClick(src);
                    }
                }
                document.addEventListener("DOMContentLoaded", function() {
                    document.querySelectorAll("img").forEach(function(img) {
                        if (!img.onclick) {
                            img.style.cursor = "zoom-in";
                            img.addEventListener("click", function() { openImage(img.src); });
                        }
                    });
                    if (document.querySelector(".math-inline, .math-block")) {
                        var link = document.createElement("link");
                        link.rel = "stylesheet";
                        link.href = "https://cdn.jsdelivr.net/npm/katex@0.16.11/dist/katex.min.css";
                        document.head.appendChild(link);
                        var ks = document.createElement("script");
                        ks.src = "https://cdn.jsdelivr.net/npm/katex@0.16.11/dist/katex.min.js";
                        ks.onload = function() {
                            document.querySelectorAll(".math-inline").forEach(function(el) {
                                try { katex.render(el.textContent, el, { throwOnError: false, displayMode: false }); } catch(e) {}
                            });
                            document.querySelectorAll(".math-block").forEach(function(el) {
                                try { katex.render(el.textContent, el, { throwOnError: false, displayMode: true }); } catch(e) {}
                            });
                        };
                        document.head.appendChild(ks);
                    }
                    if (document.querySelector(".mermaid")) {
                        var ms = document.createElement("script");
                        ms.src = "https://cdn.jsdelivr.net/npm/mermaid@11/dist/mermaid.min.js";
                        ms.onload = function() {
                            try {
                                mermaid.initialize({ startOnLoad: false, theme: document.body.style.background === "#111317" ? "dark" : "default" });
                                mermaid.run({ querySelector: ".mermaid" });
                            } catch(e) {}
                        };
                        document.head.appendChild(ms);
                    }
                });
            </script>
        </body>
        </html>
    """.trimIndent()

    private fun buildCss(isDark: Boolean, fontSizePx: Int): String {
        val bg = if (isDark) "#111317" else "#FFFFFF"
        val fg = if (isDark) "#E6EAF0" else "#1F2328"
        val muted = if (isDark) "#9AA3B2" else "#57606A"
        val codeBg = if (isDark) "#1B2028" else "#F6F8FA"
        val codeHeaderBg = if (isDark) "#232A35" else "#EAEFF5"
        val border = if (isDark) "#2E3642" else "#D8DEE4"
        val link = if (isDark) "#79B8FF" else "#0969DA"
        val quoteBg = if (isDark) "#181D24" else "#F8FAFC"
        val markBg = if (isDark) "#5A4600" else "#FFF3A3"
        val zebra = if (isDark) "#161A20" else "#F9FBFC"
        return """
            <style>
                * { box-sizing: border-box; }
                body {
                    margin: 0; padding: 14px 18px 48px;
                    background: $bg; color: $fg;
                    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "PingFang SC", "Noto Sans SC", sans-serif;
                    font-size: ${fontSizePx}px; line-height: 1.75;
                    word-wrap: break-word; overflow-wrap: break-word;
                    -webkit-font-smoothing: antialiased;
                }
                .md-body > *:first-child { margin-top: 0; }
                h1, h2, h3, h4, h5, h6 {
                    margin: 1.25em 0 0.55em; line-height: 1.35; font-weight: 700;
                    letter-spacing: -0.01em;
                }
                h1 { font-size: 1.55em; border-bottom: 1px solid $border; padding-bottom: 8px; }
                h2 { font-size: 1.32em; border-bottom: 1px solid $border; padding-bottom: 5px; }
                h3 { font-size: 1.16em; }
                h4 { font-size: 1.04em; color: $muted; }
                p { margin: 0.7em 0; }
                a { color: $link; text-decoration: none; border-bottom: 1px solid transparent; }
                a:active { border-bottom-color: $link; }
                mark { background: $markBg; color: inherit; padding: 1px 4px; border-radius: 3px; }
                img {
                    display: block; max-width: 100%; height: auto;
                    border-radius: 10px; margin: 12px auto;
                    border: 1px solid $border;
                }
                .code-card {
                    margin: 14px 0; border-radius: 10px; overflow: hidden;
                    border: 1px solid $border; background: $codeBg;
                }
                .code-header {
                    display: flex; justify-content: space-between; align-items: center;
                    padding: 6px 12px; background: $codeHeaderBg;
                    border-bottom: 1px solid $border; font-size: 12px; color: $muted;
                }
                .code-lang { text-transform: uppercase; font-weight: 600; letter-spacing: 0.04em; }
                .copy-btn {
                    border: 1px solid $border; background: transparent; color: $fg;
                    border-radius: 6px; padding: 2px 8px; font-size: 12px;
                }
                .code-card pre {
                    margin: 0; padding: 12px 14px; overflow-x: auto;
                    font-size: 0.86em; line-height: 1.55; background: transparent; border: none;
                }
                pre {
                    background: $codeBg; padding: 12px; border-radius: 10px;
                    overflow-x: auto; font-size: 0.86em; line-height: 1.55;
                    border: 1px solid $border;
                }
                code {
                    background: $codeBg; padding: 2px 6px; border-radius: 5px;
                    font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
                    font-size: 0.88em;
                }
                pre code { background: transparent; padding: 0; font-size: 1em; }
                .math-inline {
                    font-family: "Times New Roman", Georgia, serif; font-style: italic;
                    background: $codeBg; padding: 1px 5px; border-radius: 4px;
                }
                .mermaid-card { margin: 14px 0; padding: 12px; border-radius: 10px; border: 1px solid $border; background: $codeBg; overflow-x: auto; text-align: center; }
                .math-block {
                    font-family: "Times New Roman", Georgia, serif; font-style: italic;
                    background: $codeBg; padding: 12px 16px; border-radius: 8px;
                    text-align: center; overflow-x: auto; margin: 12px 0;
                    border: 1px solid $border;
                }
                blockquote {
                    margin: 12px 0; padding: 8px 14px;
                    border-left: 4px solid $link; background: $quoteBg;
                    border-radius: 0 8px 8px 0; color: $muted;
                }
                blockquote p { margin: 0.3em 0; }
                ul, ol { padding-left: 22px; margin: 0.6em 0; }
                li { margin: 0.25em 0; }
                ul.task-list { list-style: none; padding-left: 2px; }
                ul.task-list li { display: flex; align-items: flex-start; gap: 8px; margin: 0.4em 0; }
                ul.task-list input[type="checkbox"] {
                    margin-top: 5px; width: 17px; height: 17px; accent-color: $link; flex-shrink: 0;
                }
                li.task-done span { text-decoration: line-through; color: $muted; }
                .table-wrap { overflow-x: auto; margin: 14px 0; border-radius: 8px; border: 1px solid $border; }
                table { border-collapse: collapse; width: 100%; font-size: 0.92em; }
                th, td { border-bottom: 1px solid $border; padding: 8px 12px; text-align: left; }
                th { background: $codeHeaderBg; font-weight: 600; }
                tbody tr:nth-child(even) { background: $zebra; }
                hr { border: none; border-top: 1px solid $border; margin: 20px 0; }
                .frontmatter-card {
                    margin: 0 0 16px 0; padding: 8px 12px; border-radius: 8px;
                    border: 1px solid $border; background: $codeBg; font-size: 0.85em;
                }
                .frontmatter-card summary {
                    cursor: pointer; font-weight: 600; color: $muted; outline: none;
                }
                .fm-grid {
                    display: grid; grid-template-columns: auto 1fr; gap: 4px 12px;
                    margin: 8px 0 2px 0;
                }
                .fm-grid dt { font-weight: 600; color: $muted; }
                .fm-grid dd { margin: 0; color: $fg; word-break: break-all; }
            </style>
        """.trimIndent()
    }

    fun escapeHtml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    fun unescapeHtml(text: String): String = text
        .replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&amp;", "&")
}
