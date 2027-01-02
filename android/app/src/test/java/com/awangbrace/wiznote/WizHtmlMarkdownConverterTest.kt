package com.awangbrace.wiznote

import com.awangbrace.wiznote.domain.WizHtmlMarkdownConverter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WizHtmlMarkdownConverterTest {

    @Test
    fun detectsMarkdownTitleSuffix() {
        assertTrue(WizHtmlMarkdownConverter.isMarkdownTitle("架构设计.md"))
        assertTrue(WizHtmlMarkdownConverter.isMarkdownTitle("NOTES.MD"))
        assertFalse(WizHtmlMarkdownConverter.isMarkdownTitle("普通富文本笔记"))
    }

    @Test
    fun roundTripsStandardMarkdownGoldenVectors() {
        val original = """
            ---
            title: 架构设计
            # yaml comment should not break round-trip
            tags: [android, markdown]
            starred: true
            ---

            # 一级标题

            正文包含行内公式 ${'$'}E=mc^2${'$'} 以及相对图片 ![架构图](index_files/img_20261222_a1b2c3.webp) 和 [设计稿](index_files/spec.pdf)。

            ```kotlin
            // HTML & generics preservation
            val html = "<div class=\"a\">hello</div>"
            val map: List<Map<String, Int>> = emptyList()
            val ok = a && b < c
            ```

            $$
            \sum_{i=1}^{n} x_i
            $$

            ```mermaid
            graph TD
              A[PC] --> B[Standard MD]
              C[Android] --> B
            ```

            - [ ] 待办一
            - [x] 已完成
                - 嵌套缩进保留
        """.trimIndent()

        val html = WizHtmlMarkdownConverter.wrapMarkdownAsWizHtml("golden.md", original)
        val extracted = WizHtmlMarkdownConverter.extractMarkdownFromWizHtml(html)
        assertEquals(original, extracted)
    }

    @Test
    fun extractsHeadingsWithExactLineAndCharOffsetSkippingFrontmatterAndCode() {
        val md = """
            ---
            title: Demo
            # YAML 注释不应进入目录
            ---
            # 一级标题
            - [ ] 待办一
            ## 二级标题
            ```kotlin
            # 代码中的注释不应进入目录
            ```
            ### 三级标题
        """.trimIndent()

        val headings = WizHtmlMarkdownConverter.extractHeadings(md)
        assertEquals(3, headings.size)

        assertEquals("一级标题", headings[0].text)
        assertEquals(4, headings[0].lineIndex)
        assertTrue(md.substring(headings[0].charOffset).startsWith("# 一级标题"))

        assertEquals("二级标题", headings[1].text)
        assertEquals(6, headings[1].lineIndex)
        assertTrue(md.substring(headings[1].charOffset).startsWith("## 二级标题"))

        assertEquals("三级标题", headings[2].text)
        assertEquals(10, headings[2].lineIndex)
        assertTrue(md.substring(headings[2].charOffset).startsWith("### 三级标题"))

        // Verify task checkbox toggle still targets exact line index with frontmatter present
        val toggled = WizHtmlMarkdownConverter.toggleTaskCheckbox(md, 5)
        assertTrue(toggled.contains("- [x] 待办一"))
    }

    @Test
    fun rendersFrontmatterCardTableCodeCardAndMermaid() {
        val md = """
            ---
            title: Spec
            tags: [md, sync]
            ---
            # Demo
            - [x] Done
            ```mermaid
            graph LR
              A --> B
            ```
            | A | B |
            | --- | --- |
            | 1 | 2 |
        """.trimIndent()
        val html = WizHtmlMarkdownConverter.renderMarkdownToPreviewHtml(md, isDark = false, fontSizePx = 18)
        assertTrue(html.contains("frontmatter-card"))
        assertTrue(html.contains("<dt>title</dt><dd>Spec</dd>"))
        assertTrue(html.contains("<h1 id=\"h-0\">Demo</h1>"))
        assertTrue(html.contains("<table>"))
        assertTrue(html.contains("type=\"checkbox\" checked"))
        assertTrue(html.contains("class=\"mermaid\""))
        assertTrue(html.contains("font-size: 18px"))
    }

    @Test
    fun unwrapsWizDivShellWithoutOuterHtmlDocument() {
        val shell = "<div># case fail 跟踪</div><div>台账</div><div><br></div><div>- 还红</div>"
        assertTrue(WizHtmlMarkdownConverter.looksLikeWizMarkdownShell(shell))
        assertEquals(
            "# case fail 跟踪\n台账\n\n- 还红",
            WizHtmlMarkdownConverter.normalizeMarkdownSource(shell)
        )
        val later = "# Plain Markdown\n<div>later</div>"
        assertFalse(WizHtmlMarkdownConverter.looksLikeWizMarkdownShell(later))
        assertEquals(later, WizHtmlMarkdownConverter.normalizeMarkdownSource(later))
        val preview = WizHtmlMarkdownConverter.renderMarkdownToPreviewHtml(shell, isDark = false)
        assertTrue(preview.contains("<h1"))
        assertFalse(preview.contains("<div>"))
        assertEquals(
            "# case fail 跟踪\n台账\n\n- 还红",
            WizHtmlMarkdownConverter.markdownBodyForEditor(true, shell, null)
        )
    }

    @Test
    fun generatesStandardImageFileNameAndConflictCopyTitle() {
        val name = WizHtmlMarkdownConverter.generateStandardImageFileName(
            mimeOrExt = "image/jpeg",
            timestampMs = 1797897600000L,
            seed = "test-seed"
        )
        assertTrue(
            "Expected img_<yyyyMMdd_HHmmss>_<6hex>.jpg but got: $name",
            Regex("""^img_\d{8}_\d{6}_[0-9a-f]{6}\.jpg$""").matches(name)
        )

        val mdCopy = WizHtmlMarkdownConverter.formatConflictCopyTitle(
            title = "架构设计.md",
            isMarkdown = true,
            timestampMs = 1797897600000L
        )
        assertTrue(
            "Expected timestamped conflict copy .md title but got: $mdCopy",
            Regex("""^架构设计 \(冲突副本 \d{4}-\d{2}-\d{2} \d{2}:\d{2}\)\.md$""").matches(mdCopy)
        )

        val htmlCopy = WizHtmlMarkdownConverter.formatConflictCopyTitle(
            title = "普通笔记",
            isMarkdown = false,
            timestampMs = 1797897600000L
        )
        assertTrue(
            "Expected timestamped conflict copy title but got: $htmlCopy",
            Regex("""^普通笔记 \(冲突副本 \d{4}-\d{2}-\d{2} \d{2}:\d{2}\)$""").matches(htmlCopy)
        )
    }

    @Test
    fun extractsInternalDocGuidFromWappAndWizUrls() {
        val wappUrl = "https://120.26.116.164:9005/wapp/folder/491afcc0-6cf8-11f0-97cb-63d18a6b8e13?c=%2F%E5%AD%A6%E4%B9%A0%E8%B5%84%E6%96%99%2Farc%20npx%2F&docGuid=85262f30-e090-11f0-8d50-0d84e4963b5a"
        assertEquals(
            "85262f30-e090-11f0-8d50-0d84e4963b5a",
            WizHtmlMarkdownConverter.extractInternalDocGuidFromUrl(wappUrl)
        )

        val wizUrl = "wiz://open_document?kbguid=491afcc0-6cf8-11f0-97cb-63d18a6b8e13&guid=85262f30-e090-11f0-8d50-0d84e4963b5a"
        assertEquals(
            "85262f30-e090-11f0-8d50-0d84e4963b5a",
            WizHtmlMarkdownConverter.extractInternalDocGuidFromUrl(wizUrl)
        )

        assertNull(WizHtmlMarkdownConverter.extractInternalDocGuidFromUrl("https://example.com/page"))
    }
}
