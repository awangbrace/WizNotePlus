(function (root) {
    'use strict';

    function escapeHtml(text) {
        return String(text)
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;');
    }

    function unescapeHtml(text) {
        return String(text)
            .replace(/&nbsp;/g, ' ')
            .replace(/&#39;/g, "'")
            .replace(/&quot;/g, '"')
            .replace(/&gt;/g, '>')
            .replace(/&lt;/g, '<')
            .replace(/&amp;/g, '&');
    }

    /**
     * Wraps raw UTF-8/LF Markdown into the minimal wizserver HTML transport shell
     * defined in doc/STANDARD_MARKDOWN_SPEC.md §5.1.
     */
    function wrapMarkdownAsWizHtml(title, markdown) {
        var normalized = String(markdown || '').replace(/\r\n/g, '\n').replace(/\r/g, '\n');
        var lines = normalized.split('\n');
        var bodyLines = lines.map(function (line) {
            return line.length === 0
                ? '<div><br/></div>'
                : '<div>' + escapeHtml(line) + '</div>';
        });
        return [
            '<!DOCTYPE html>',
            '<html>',
            '<head>',
            '<meta charset="utf-8"/>',
            '<title>' + escapeHtml(title || '') + '</title>',
            '</head>',
            '<body>',
            bodyLines.join('\n'),
            '</body>',
            '</html>'
        ].join('\n');
    }

    /**
     * Extracts lossless raw Markdown from the wizserver HTML transport shell
     * defined in doc/STANDARD_MARKDOWN_SPEC.md §5.2.
     */
    function extractMarkdownFromWizHtml(html) {
        var input = String(html || '');
        var bodyMatch = input.match(/<body[^>]*>([\s\S]*?)<\/body>/i);
        var content = bodyMatch ? bodyMatch[1] : input;
        content = content.replace(/<(script|style)[^>]*>[\s\S]*?<\/\1>/gi, '');

        var trimmed = content.trim();
        var preMatch = trimmed.match(/^<pre[^>]*>([\s\S]*?)<\/pre>$/i);
        if (preMatch) {
            return unescapeHtml(preMatch[1]).replace(/\r\n/g, '\n').replace(/\r/g, '\n');
        }

        if (/<(div|p)\b/i.test(content)) {
            content = content.replace(/^\s+|\s+$/g, '');
            content = content.replace(/>\s*\r?\n\s*</g, '><');
            content = content.replace(/<div[^>]*>\s*<br\s*\/?>\s*<\/div>/gi, '\n');
            content = content.replace(/<p[^>]*>\s*<br\s*\/?>\s*<\/p>/gi, '\n');
            content = content.replace(/<br\s*\/?>/gi, '\n');
            content = content.replace(/<\/(div|p|li|h[1-6]|tr|blockquote)>/gi, '\n');
            content = content.replace(/<(div|p|blockquote)[^>]*>/gi, '');
        } else {
            content = content.replace(/<br\s*\/?>/gi, '\n');
        }

        content = content.replace(/<[^>]+>/g, '');
        content = unescapeHtml(content).replace(/\r\n/g, '\n').replace(/\r/g, '\n');
        // Remove only the single trailing newline produced by the final closing </div>.
        if (content.endsWith('\n')) {
            content = content.slice(0, -1);
        }
        return content;
    }

    /**
     * Toggles a GFM task checkbox (`- [ ]` <-> `- [x]`) on the exact 0-based line index
     * without mutating any other byte in the document (doc/STANDARD_MARKDOWN_SPEC.md §7 #6).
     */
    function toggleTaskCheckbox(markdown, targetLineIndex) {
        var normalized = String(markdown || '').replace(/\r\n/g, '\n').replace(/\r/g, '\n');
        var lines = normalized.split('\n');
        if (targetLineIndex < 0 || targetLineIndex >= lines.length) {
            return normalized;
        }
        lines[targetLineIndex] = lines[targetLineIndex].replace(
            /^(\s*[-*+]\s+)\[([ xX])](\s+.*)$/,
            function (_m, prefix, state, suffix) {
                return prefix + (state === ' ' ? '[x]' : '[ ]') + suffix;
            }
        );
        return lines.join('\n');
    }

    /**
     * Generates a cross-platform ASCII-safe image filename per §4:
     * `img_<yyyyMMdd_HHmmss>_<6-hex-chars>.<ext>`
     */
    function generateStandardImageFileName(mimeOrExt, date, shortHash) {
        var rawExt = String(mimeOrExt || 'png')
            .split('/').pop()
            .split('.').pop()
            .toLowerCase()
            .replace(/[^a-z0-9]/g, '');
        var ext = !rawExt ? 'png' : (rawExt === 'jpeg' ? 'jpg' : rawExt);
        var d = (date && typeof date.getFullYear === 'function') ? date : new Date();
        function pad(n) { return n < 10 ? '0' + n : String(n); }
        var ts = d.getFullYear() + pad(d.getMonth() + 1) + pad(d.getDate()) + '_' +
                 pad(d.getHours()) + pad(d.getMinutes()) + pad(d.getSeconds());
        var hash = String(shortHash || Math.floor(Math.random() * 0xffffff).toString(16))
            .toLowerCase()
            .replace(/[^a-f0-9]/g, '')
            .padStart(6, '0')
            .slice(0, 6);
        return 'img_' + ts + '_' + hash + '.' + ext;
    }

    /**
     * Parses optional YAML Frontmatter at line 1 per doc/STANDARD_MARKDOWN_SPEC.md §3.
     * Preserves unknown custom keys untouched and never mutates the body.
     */
    function parseFrontmatter(markdown) {
        var normalized = String(markdown || '').replace(/\r\n/g, '\n').replace(/\r/g, '\n');
        var lines = normalized.split('\n');
        if (lines.length === 0 || lines[0].trim() !== '---') {
            return { hasFrontmatter: false, raw: '', fields: {}, customFields: {}, body: normalized };
        }
        var endIdx = -1;
        for (var i = 1; i < lines.length; i++) {
            var t = lines[i].trim();
            if (t === '---' || t === '...') {
                endIdx = i;
                break;
            }
        }
        if (endIdx < 0) {
            return { hasFrontmatter: false, raw: '', fields: {}, customFields: {}, body: normalized };
        }

        var knownKeys = { title: true, tags: true, starred: true, created: true, updated: true };
        var fields = {};
        var customFields = {};
        for (var j = 1; j < endIdx; j++) {
            var line = lines[j];
            if (!line.trim() || /^\s*#/.test(line)) {
                continue;
            }
            var m = line.match(/^([A-Za-z0-9_-]+)\s*:\s*(.*)$/);
            if (!m) {
                continue;
            }
            var key = m[1];
            var rawVal = m[2].trim();
            var val = rawVal;
            if (key === 'tags' && /^\[.*\]$/.test(rawVal)) {
                val = rawVal.slice(1, -1).split(',').map(function (s) {
                    return s.trim().replace(/^['"]|['"]$/g, '');
                }).filter(Boolean);
            } else if (key === 'starred') {
                val = rawVal.toLowerCase() === 'true';
            } else {
                val = rawVal.replace(/^['"]|['"]$/g, '');
            }
            fields[key] = val;
            if (!knownKeys[key]) {
                customFields[key] = rawVal;
            }
        }

        var raw = lines.slice(0, endIdx + 1).join('\n');
        var body = lines.slice(endIdx + 1).join('\n');
        return {
            hasFrontmatter: true,
            raw: raw,
            fields: fields,
            customFields: customFields,
            body: body
        };
    }

    root.WizStandardMdCodec = {
        escapeHtml: escapeHtml,
        unescapeHtml: unescapeHtml,
        wrapMarkdownAsWizHtml: wrapMarkdownAsWizHtml,
        extractMarkdownFromWizHtml: extractMarkdownFromWizHtml,
        toggleTaskCheckbox: toggleTaskCheckbox,
        generateStandardImageFileName: generateStandardImageFileName,
        parseFrontmatter: parseFrontmatter
    };
})(typeof window !== 'undefined' ? window : globalThis);
