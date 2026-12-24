(function () {
    'use strict';

    if (window.WizSplitView) {
        return;
    }

    var SCRIPT_URL = (document.currentScript && document.currentScript.src) || '';
    var SCRIPT_BASE = SCRIPT_URL ? SCRIPT_URL.slice(0, SCRIPT_URL.lastIndexOf('/') + 1) : '';
    var STYLE_ID = 'wiz-split-view-style';
    var ROOT_ID = 'wiz-split-root';
    var PREVIEW_ID = 'wiz-split-preview';
    var DIVIDER_ID = 'wiz-split-divider';
    var COMPACT_BUTTON_ID = 'wiz-split-compact-toggle';
    var MIN_RATIO = 0.25;
    var MAX_RATIO = 0.75;
    var COMPACT_WIDTH = 720;
    var RENDER_DELAY = 300;
    var SYNC_GUARD_MS = 90;
    var RENDER_TIMEOUT_MS = 10000;
    var FRONTMATTER_BAR_CLASS = 'wiz-frontmatter';
    var MERMAID_CONTAINER_CLASS = 'wiz-mermaid';
    var MERMAID_SCRIPT_REL = 'dependency/mermaid/mermaid.min.js';
    var SPLIT_CLASSES = ['wiz-split-active', 'wiz-split-compact',
                         'wiz-split-compact-preview', 'wiz-split-dragging'];
    var SPLIT_STYLE_PROPS = ['--wiz-split-left', '--wiz-split-bg',
                             '--wiz-split-color', '--wiz-split-border'];

    var state = {
        active: false,
        ratio: 0.5,
        compact: false,
        compactPreview: false,
        root: null,
        preview: null,
        divider: null,
        compactButton: null,
        observer: null,
        timer: null,
        lastSrc: null,
        rendered: false,
        rendering: false,
        lastSourceSync: 0,
        lastPreviewSync: 0,
        scrollAnchors: null,
        handlers: [],
        saveToken: null,
        saving: false,
        dragTeardown: null,
        renderSeq: 0,
        renderingSrc: null,
        renderFailed: false,
        renderFailures: 0,
        mermaidPromise: null,
        mermaidTheme: null
    };

    function addStyle() {
        if (document.getElementById(STYLE_ID)) {
            return;
        }
        var css = [
            'html.wiz-split-active body.wiz-editor-body {',
            '  box-sizing: border-box !important;',
            '  width: 100% !important;',
            '  max-width: none !important;',
            '  margin-left: 0 !important;',
            '  margin-right: 0 !important;',
            '  padding-left: 32px !important;',
            '  padding-right: calc(100% - var(--wiz-split-left, 50%) + 24px) !important;',
            '}',
            '#' + ROOT_ID + ' {',
            '  position: fixed !important;',
            '  top: 0 !important;',
            '  right: 0 !important;',
            '  bottom: 0 !important;',
            '  left: 0 !important;',
            '  z-index: 40 !important;',
            '  pointer-events: none !important;',
            '  overflow: visible !important;',
            '  background: transparent !important;',
            '  padding: 0 !important;',
            '  margin: 0 !important;',
            '  border: 0 !important;',
            '}',
            '#' + ROOT_ID + ' > * { pointer-events: auto !important; }',
            'html.wiz-split-active #' + PREVIEW_ID + ' {',
            '  position: absolute !important;',
            '  display: block !important;',
            '  top: 0 !important;',
            '  bottom: 0 !important;',
            '  left: var(--wiz-split-left, 50%) !important;',
            '  right: 0 !important;',
            '  width: auto !important;',
            '  max-width: none !important;',
            '  height: auto !important;',
            '  min-height: 0 !important;',
            '  margin: 0 !important;',
            '  padding: 20px 26px 48px 26px !important;',
            '  box-sizing: border-box !important;',
            '  background: var(--wiz-split-bg, #fff) !important;',
            '  color: var(--wiz-split-color, #333) !important;',
            '  border-left: 1px solid var(--wiz-split-border, #dcdfe6) !important;',
            '  overflow: auto !important;',
            '  z-index: 2 !important;',
            '  -webkit-user-select: text !important;',
            '  user-select: text !important;',
            '  outline: none !important;',
            '}',
            '#' + DIVIDER_ID + ' {',
            '  position: absolute !important;',
            '  top: 0 !important;',
            '  bottom: 0 !important;',
            '  left: var(--wiz-split-left, 50%) !important;',
            '  width: 9px !important;',
            '  margin-left: -4px !important;',
            '  cursor: col-resize !important;',
            '  z-index: 3 !important;',
            '  background: transparent;',
            '}',
            '#' + DIVIDER_ID + ':hover, html.wiz-split-dragging #' + DIVIDER_ID + ' {',
            '  background: rgba(43, 123, 185, 0.18);',
            '}',
            'html.wiz-split-dragging, html.wiz-split-dragging * {',
            '  cursor: col-resize !important;',
            '  -webkit-user-select: none !important;',
            '  user-select: none !important;',
            '}',
            'html.wiz-split-active.wiz-split-compact body.wiz-editor-body {',
            '  padding-right: 32px !important;',
            '}',
            'html.wiz-split-active.wiz-split-compact #' + DIVIDER_ID + ' {',
            '  display: none !important;',
            '}',
            'html.wiz-split-active.wiz-split-compact:not(.wiz-split-compact-preview) #' + PREVIEW_ID + ' {',
            '  display: none !important;',
            '}',
            'html.wiz-split-active.wiz-split-compact.wiz-split-compact-preview #' + PREVIEW_ID + ' {',
            '  display: block !important;',
            '  left: 0 !important;',
            '  width: 100% !important;',
            '  border-left: none !important;',
            '  z-index: 4 !important;',
            '}',
            '#' + COMPACT_BUTTON_ID + ' {',
            '  position: absolute !important;',
            '  right: 18px !important;',
            '  bottom: 18px !important;',
            '  z-index: 5 !important;',
            '  display: none;',
            '  border: 1px solid #c6cbd1;',
            '  border-radius: 16px;',
            '  background: #fff;',
            '  color: #333;',
            '  padding: 6px 14px;',
            '  font-size: 13px;',
            '  line-height: 20px;',
            '  cursor: pointer;',
            '  box-shadow: 0 1px 4px rgba(0, 0, 0, .15);',
            '}',
            'html.wiz-split-active.wiz-split-compact #' + COMPACT_BUTTON_ID + ' { display: block !important; }',
            '#' + PREVIEW_ID + ' h1 { font-size: 1.8em; line-height: 1.3; margin: .7em 0 .4em; padding-bottom: .25em; border-bottom: 1px solid #eaecef; }',
            '#' + PREVIEW_ID + ' h2 { font-size: 1.5em; line-height: 1.35; margin: .8em 0 .4em; padding-bottom: .2em; border-bottom: 1px solid #eaecef; }',
            '#' + PREVIEW_ID + ' h3 { font-size: 1.25em; margin: .8em 0 .4em; }',
            '#' + PREVIEW_ID + ' h4 { font-size: 1.1em; margin: .7em 0 .3em; }',
            '#' + PREVIEW_ID + ' h5 { font-size: 1em; margin: .7em 0 .3em; }',
            '#' + PREVIEW_ID + ' h6 { font-size: .9em; margin: .7em 0 .3em; color: #6a737d; }',
            '#' + PREVIEW_ID + ' p { margin: 0 0 1em; line-height: 1.75; }',
            '#' + PREVIEW_ID + ' ul, #' + PREVIEW_ID + ' ol { margin: 0 0 1em; padding-left: 2em; }',
            '#' + PREVIEW_ID + ' a { color: #2b7bb9; text-decoration: none; }',
            '#' + PREVIEW_ID + ' a:hover { text-decoration: underline; }',
            '#' + PREVIEW_ID + ' blockquote { margin: 0 0 1em; padding: 0 1em; color: #6a737d; border-left: 4px solid #dfe2e5; }',
            '#' + PREVIEW_ID + ' table { border-collapse: collapse; border-spacing: 0; margin: 0 0 1em; }',
            '#' + PREVIEW_ID + ' th, #' + PREVIEW_ID + ' td { border: 1px solid #dfe2e5; padding: 6px 12px; }',
            '#' + PREVIEW_ID + ' img { max-width: 100%; height: auto; }',
            '#' + PREVIEW_ID + ' hr { border: none; border-top: 1px solid #eaecef; margin: 1.5em 0; }',
            '#' + PREVIEW_ID + ' code { font-family: Consolas, "Liberation Mono", Menlo, monospace; font-size: 0.92em; background: rgba(27,31,35,.05); padding: 0.15em 0.35em; border-radius: 3px; }',
            '#' + PREVIEW_ID + ' pre { background: #f6f8fa; padding: 12px 14px; border-radius: 4px; overflow-x: auto; }',
            '#' + PREVIEW_ID + ' pre code { background: transparent; padding: 0; }',
            '#' + PREVIEW_ID + ' .' + FRONTMATTER_BAR_CLASS + ' {',
            '  display: flex; flex-wrap: wrap; gap: 6px 16px; align-items: center;',
            '  margin: 0 0 16px; padding: 9px 12px; box-sizing: border-box;',
            '  border: 1px solid rgba(127,127,127,.28); border-radius: 6px;',
            '  background: rgba(127,127,127,.08); color: inherit;',
            '  font-size: 13px; line-height: 1.5; text-align: left;',
            '}',
            '#' + PREVIEW_ID + ' .wiz-frontmatter-row { display: inline-flex; align-items: baseline; gap: 6px; min-width: 0; max-width: 100%; }',
            '#' + PREVIEW_ID + ' .wiz-frontmatter-key { color: rgba(127,127,127,.95); font-weight: 600; white-space: nowrap; }',
            '#' + PREVIEW_ID + ' .wiz-frontmatter-key::after { content: ":"; }',
            '#' + PREVIEW_ID + ' .wiz-frontmatter-value { color: inherit; word-break: break-word; }',
            '#' + PREVIEW_ID + ' .wiz-frontmatter-value code { font-size: 12px; white-space: pre-wrap; }',
            '#' + PREVIEW_ID + ' .wiz-frontmatter-list { display: inline-flex; flex-wrap: wrap; gap: 4px; }',
            '#' + PREVIEW_ID + ' .wiz-frontmatter-chip { display: inline-block; padding: 1px 8px; border-radius: 10px; background: rgba(43,123,185,.14); color: inherit; font-size: 12px; line-height: 1.6; }',
            '#' + PREVIEW_ID + ' .' + MERMAID_CONTAINER_CLASS + ' { margin: 0 0 1em; padding: 6px 0; overflow-x: auto; text-align: center; }',
            '#' + PREVIEW_ID + ' .' + MERMAID_CONTAINER_CLASS + '[aria-busy="true"] { color: rgba(127,127,127,.85); font-size: 13px; }',
            '#' + PREVIEW_ID + ' .' + MERMAID_CONTAINER_CLASS + ' svg { max-width: 100%; height: auto; }',
            '#' + PREVIEW_ID + ' .wiz-mermaid-error { text-align: left; padding: 10px 12px; border: 1px solid rgba(200,80,80,.45); border-radius: 6px; background: rgba(200,80,80,.06); }',
            '#' + PREVIEW_ID + ' .wiz-mermaid-error pre { margin: 8px 0 0; background: rgba(127,127,127,.1); }',
            '#' + PREVIEW_ID + ' .wiz-split-fallback-notice { margin: 0 0 10px; padding: 6px 10px; border-radius: 4px; font-size: 12px; color: inherit; background: rgba(200, 140, 40, .12); border: 1px solid rgba(200, 140, 40, .45); }',
            '#' + PREVIEW_ID + ' pre.wiz-split-fallback { white-space: pre-wrap; word-break: break-word; overflow-wrap: anywhere; margin: 0; font-family: Consolas, "Liberation Mono", Menlo, monospace; font-size: 13px; line-height: 1.6; }'
        ].join('\n');
        var style = document.createElement('style');
        style.id = STYLE_ID;
        style.setAttribute('wiz_style', 'unsave');
        style.textContent = css;
        (document.head || document.documentElement).appendChild(style);
    }

    function createElements() {
        var root = document.getElementById(ROOT_ID);
        if (!root) {
            root = document.createElement('div');
            root.id = ROOT_ID;
            root.setAttribute('wiz_style', 'unsave');
            root.setAttribute('data-wiz-split-ui', '1');
            // HTML 文档只允许在 html 元素下追加一个额外节点，因此所有浮层放在同一个 root 中。
            document.documentElement.appendChild(root);
        }
        var preview = document.getElementById(PREVIEW_ID);
        if (!preview) {
            preview = document.createElement('div');
            preview.id = PREVIEW_ID;
            preview.className = 'wiz-editor-preview-container markdown-body';
            preview.setAttribute('contenteditable', 'false');
            preview.setAttribute('spellcheck', 'false');
            preview.setAttribute('role', 'region');
            preview.setAttribute('aria-label', 'Markdown preview');
            root.appendChild(preview);
        }
        var divider = document.getElementById(DIVIDER_ID);
        if (!divider) {
            divider = document.createElement('div');
            divider.id = DIVIDER_ID;
            divider.setAttribute('role', 'separator');
            divider.setAttribute('aria-orientation', 'vertical');
            divider.setAttribute('aria-label', 'Resize editor and preview');
            divider.setAttribute('tabindex', '0');
            root.appendChild(divider);
        }
        var button = document.getElementById(COMPACT_BUTTON_ID);
        if (!button) {
            button = document.createElement('button');
            button.id = COMPACT_BUTTON_ID;
            button.type = 'button';
            button.textContent = '预览';
            button.setAttribute('aria-label', 'Toggle preview');
            root.appendChild(button);
        }
        state.root = root;
        state.preview = preview;
        state.divider = divider;
        state.compactButton = button;
    }

    function listen(target, event, handler, options) {
        target.addEventListener(event, handler, options);
        state.handlers.push({ target: target, event: event, handler: handler, options: options });
    }

    function isMathJaxStyle(style) {
        return !!style && (/MathJax|MJX_/i.test(style.id || '') ||
            /MathJax|MJX_/i.test(style.textContent || ''));
    }

    // Collect top-level MathJax style/helper nodes that must never be saved
    // into the note HTML. Head styles are matched by text as well as id
    // because some MathJax builds assign ids to their generated styles.
    function collectMathJaxNodes(doc) {
        var nodes = [];
        if (!doc) {
            return nodes;
        }
        var styles = doc.head ? doc.head.querySelectorAll('style') : [];
        for (var i = 0; i < styles.length; i++) {
            if (isMathJaxStyle(styles[i])) {
                nodes.push(styles[i]);
            }
        }
        if (!doc.body) {
            return nodes;
        }
        // Only match nodes whose own id marks them as MathJax output. Matching
        // ancestors that merely contain #MathJax_SVG_glyphs can detach (and
        // later delete) a whole note wrapper that happens to have an id.
        var bodyMatches = [];
        var all = doc.body.querySelectorAll('[id]');
        for (var j = 0; j < all.length; j++) {
            var el = all[j];
            if (/^(MathJax|MJX)/i.test(el.id || '')) {
                bodyMatches.push(el);
            }
        }
        for (var m = 0; m < bodyMatches.length; m++) {
            var candidate = bodyMatches[m];
            var parent = candidate.parentNode;
            var nested = false;
            while (parent && parent !== doc.body) {
                if (bodyMatches.indexOf(parent) >= 0) {
                    nested = true;
                    break;
                }
                parent = parent.parentNode;
            }
            if (!nested) {
                nodes.push(candidate);
            }
        }
        return nodes;
    }

    function removeMathJaxNodes(doc) {
        var nodes = collectMathJaxNodes(doc);
        for (var i = nodes.length - 1; i >= 0; i--) {
            if (nodes[i].parentNode) {
                nodes[i].parentNode.removeChild(nodes[i]);
            }
        }
    }

    function removeSplitClasses(htmlEl) {
        if (!htmlEl || !htmlEl.classList) {
            return;
        }
        for (var i = 0; i < SPLIT_CLASSES.length; i++) {
            htmlEl.classList.remove(SPLIT_CLASSES[i]);
        }
    }

    function removeSplitStyleProps(htmlEl) {
        if (!htmlEl || !htmlEl.style) {
            return;
        }
        for (var i = 0; i < SPLIT_STYLE_PROPS.length; i++) {
            htmlEl.style.removeProperty(SPLIT_STYLE_PROPS[i]);
        }
        if (!htmlEl.getAttribute('style')) {
            htmlEl.removeAttribute('style');
        }
    }

    function applyRatio(ratio) {
        ratio = Math.max(MIN_RATIO, Math.min(MAX_RATIO, ratio));
        state.ratio = ratio;
        invalidateScrollAnchors();
        document.documentElement.style.setProperty('--wiz-split-left', (ratio * 100).toFixed(2) + '%');
        try {
            localStorage.setItem('wizSplitRatio', String(ratio));
        } catch (e) {}
    }

    function updateCompact() {
        invalidateScrollAnchors();
        var compact = window.innerWidth < COMPACT_WIDTH;
        state.compact = compact;
        document.documentElement.classList.toggle('wiz-split-compact', compact);
        if (!compact) {
            state.compactPreview = false;
            document.documentElement.classList.remove('wiz-split-compact-preview');
            if (state.compactButton) {
                state.compactButton.textContent = '预览';
            }
        } else if (state.compactButton) {
            state.compactButton.textContent = state.compactPreview ? '返回编辑' : '预览';
        }
    }

    function toggleCompactPreview() {
        if (!state.active || !state.compact) {
            return;
        }
        state.compactPreview = !state.compactPreview;
        invalidateScrollAnchors();
        document.documentElement.classList.toggle('wiz-split-compact-preview', state.compactPreview);
        if (state.compactButton) {
            state.compactButton.textContent = state.compactPreview ? '返回编辑' : '预览';
        }
        if (state.compactPreview) {
            // The preview was hidden (and may have a pending debounce) when the
            // user opens it in compact mode. Render the latest source first.
            if (state.timer) {
                clearTimeout(state.timer);
                state.timer = null;
                renderNow();
            }
            syncFromSource();
        }
    }

    function sourceScroller() {
        return document.scrollingElement || document.documentElement;
    }

    // ---------------------------------------------------------------------
    // YAML frontmatter (preview property bar) and Mermaid rendering.
    // Both are preview-only decorations: renderNow passes a prepared copy to
    // the existing marked pipeline, and beginSave removes the whole preview
    // root before content is serialized, so generated DOM never reaches the
    // saved note HTML.
    // ---------------------------------------------------------------------

    function displayFrontmatterValue(value) {
        if (value === null || value === undefined) {
            return 'null';
        }
        if (typeof value === 'boolean') {
            return value ? 'true' : 'false';
        }
        if (typeof value === 'object') {
            try {
                return JSON.stringify(value);
            } catch (e) {
                return String(value);
            }
        }
        if (value === '') {
            return '—';
        }
        return String(value);
    }

    function splitSimpleYamlList(text) {
        var out = [];
        var current = '';
        var quote = '';
        for (var i = 0; i < text.length; i++) {
            var ch = text.charAt(i);
            if (quote) {
                if (quote === '"' && ch === '\\' && i + 1 < text.length) {
                    current += ch + text.charAt(++i);
                    continue;
                }
                current += ch;
                if (ch === quote) {
                    if (quote === "'" && text.charAt(i + 1) === "'") {
                        current += text.charAt(++i);
                    } else {
                        quote = '';
                    }
                }
                continue;
            }
            if (ch === '"' || ch === "'") {
                quote = ch;
                current += ch;
            } else if (ch === ',') {
                out.push(current.trim());
                current = '';
            } else {
                current += ch;
            }
        }
        if (current.trim() || out.length) {
            out.push(current.trim());
        }
        return out;
    }

    function parseSimpleYamlValue(raw) {
        var value = String(raw === null || raw === undefined ? '' : raw).trim();
        if (!value) {
            return '';
        }
        if (value.charAt(0) === '"' && value.charAt(value.length - 1) === '"' && value.length >= 2) {
            try {
                return JSON.parse(value);
            } catch (e) {
                return value.slice(1, -1);
            }
        }
        if (value.charAt(0) === "'" && value.charAt(value.length - 1) === "'" && value.length >= 2) {
            return value.slice(1, -1).replace(/''/g, "'");
        }
        if (value.charAt(0) === '[' && value.charAt(value.length - 1) === ']') {
            var inner = value.slice(1, -1).trim();
            if (!inner) {
                return [];
            }
            var parts = splitSimpleYamlList(inner);
            var list = [];
            for (var i = 0; i < parts.length; i++) {
                list.push(parseSimpleYamlValue(parts[i]));
            }
            return list;
        }
        value = value.replace(/\s+#.*$/, '').trim();
        if (!value) {
            return '';
        }
        if (/^(true|false)$/i.test(value)) {
            return /^true$/i.test(value);
        }
        if (/^(null|~)$/i.test(value)) {
            return null;
        }
        if (/^-?(?:0|[1-9]\d*)(?:\.\d+)?$/.test(value)) {
            return Number(value);
        }
        return value;
    }

    function parseSimpleYaml(text) {
        var root = {};
        var currentKey = null;
        var lines = String(text || '').split(/\r?\n/);
        for (var i = 0; i < lines.length; i++) {
            var raw = lines[i];
            if (!raw.trim() || /^\s*#/.test(raw)) {
                continue;
            }
            var indent = raw.length - raw.replace(/^\s+/, '').length;
            var content = raw.slice(indent);
            if (indent === 0) {
                var top = /^([^:#][^:]*?)\s*:\s*(.*?)\s*$/.exec(content);
                if (!top || !top[1].trim()) {
                    return { ok: false };
                }
                currentKey = top[1].trim();
                if (top[2] === '') {
                    root[currentKey] = undefined;
                } else {
                    root[currentKey] = parseSimpleYamlValue(top[2]);
                    currentKey = null;
                }
                continue;
            }
            if (!currentKey) {
                return { ok: false };
            }
            if (/^-\s+/.test(content) || content === '-') {
                if (!Array.isArray(root[currentKey])) {
                    if (root[currentKey] !== undefined && root[currentKey] !== null) {
                        return { ok: false };
                    }
                    root[currentKey] = [];
                }
                root[currentKey].push(parseSimpleYamlValue(content === '-' ? '' : content.replace(/^-\s+/, '')));
            } else {
                var nested = /^([^:#][^:]*?)\s*:\s*(.*?)\s*$/.exec(content);
                if (!nested || !nested[1].trim()) {
                    return { ok: false };
                }
                if (!root[currentKey] || typeof root[currentKey] !== 'object' || Array.isArray(root[currentKey])) {
                    if (root[currentKey] !== undefined && root[currentKey] !== null) {
                        return { ok: false };
                    }
                    root[currentKey] = {};
                }
                root[currentKey][nested[1].trim()] = parseSimpleYamlValue(nested[2]);
            }
        }
        for (var key in root) {
            if (root[key] === undefined) {
                root[key] = null;
            }
        }
        return { ok: true, data: root };
    }

    function parseYamlFrontmatter(text) {
        if (window.jsyaml && typeof window.jsyaml.load === 'function') {
            try {
                var schema = window.jsyaml.JSON_SCHEMA || window.jsyaml.CORE_SCHEMA;
                var data = schema ? window.jsyaml.load(text, { schema: schema }) : window.jsyaml.load(text);
                if (data && typeof data === 'object' && !Array.isArray(data)) {
                    return { ok: true, data: data };
                }
                return { ok: false };
            } catch (e) {
                return { ok: false };
            }
        }
        return parseSimpleYaml(text);
    }

    function splitFrontmatter(source) {
        var src = String(source === null || source === undefined ? '' : source);
        if (src.charCodeAt(0) === 0xFEFF) {
            src = src.slice(1);
        }
        var lines = src.replace(/\r\n/g, '\n').replace(/\r/g, '\n').split('\n');
        // WizEditor's Markdown extraction can prepend empty lines for hidden
        // helper nodes, so skip leading blank lines before the delimiter.
        var start = 0;
        while (start < lines.length && /^[ \t]*$/.test(lines[start])) {
            start++;
        }
        if (lines.length - start < 3 || !/^---[ \t]*$/.test(lines[start])) {
            return { frontmatter: null, markdown: source };
        }
        var end = -1;
        for (var i = start + 1; i < lines.length; i++) {
            if (/^(---|\.\.\.)[ \t]*$/.test(lines[i])) {
                end = i;
                break;
            }
        }
        if (end < 0) {
            return { frontmatter: null, markdown: source };
        }
        var yamlText = lines.slice(start + 1, end).join('\n');
        if (!yamlText.trim()) {
            return { frontmatter: null, markdown: source };
        }
        var parsed = parseYamlFrontmatter(yamlText);
        if (!parsed || !parsed.ok || !parsed.data ||
            typeof parsed.data !== 'object' || Array.isArray(parsed.data)) {
            return { frontmatter: null, markdown: source };
        }
        if (!Object.keys(parsed.data).length) {
            return { frontmatter: null, markdown: source };
        }
        return { frontmatter: parsed.data, markdown: lines.slice(end + 1).join('\n') };
    }

    function renderFrontmatterBar(preview, data) {
        var bar = document.createElement('div');
        bar.className = FRONTMATTER_BAR_CLASS;
        bar.setAttribute('data-wiz-split-ui', '1');
        bar.setAttribute('contenteditable', 'false');
        bar.setAttribute('aria-label', 'YAML frontmatter');
        var keys = Object.keys(data);
        for (var i = 0; i < keys.length; i++) {
            var key = keys[i];
            var value = data[key];
            var row = document.createElement('div');
            row.className = 'wiz-frontmatter-row';
            var keyEl = document.createElement('span');
            keyEl.className = 'wiz-frontmatter-key';
            keyEl.textContent = key;
            var valueEl = document.createElement('span');
            valueEl.className = 'wiz-frontmatter-value';
            if (Array.isArray(value)) {
                valueEl.className += ' wiz-frontmatter-list';
                if (!value.length) {
                    valueEl.textContent = '—';
                }
                for (var j = 0; j < value.length; j++) {
                    var chip = document.createElement('span');
                    chip.className = 'wiz-frontmatter-chip';
                    chip.textContent = displayFrontmatterValue(value[j]);
                    valueEl.appendChild(chip);
                }
            } else if (value && typeof value === 'object') {
                var code = document.createElement('code');
                code.textContent = displayFrontmatterValue(value);
                valueEl.appendChild(code);
            } else {
                valueEl.textContent = displayFrontmatterValue(value);
            }
            row.appendChild(keyEl);
            row.appendChild(valueEl);
            bar.appendChild(row);
        }
        preview.insertBefore(bar, preview.firstChild);
    }

    var mermaidTokenSeq = 0;

    function preparePreviewSource(source) {
        var fm = splitFrontmatter(source);
        var normalized = fm.markdown.replace(/\r\n/g, '\n').replace(/\r/g, '\n');
        var lines = normalized.split('\n');
        var out = [];
        var blocks = [];
        for (var i = 0; i < lines.length; i++) {
            var open = /^( {0,3})(`{3,}|~{3,})(.*)$/.exec(lines[i]);
            if (!open) {
                out.push(lines[i]);
                continue;
            }
            var fence = open[2];
            var info = open[3].trim();
            var close = -1;
            for (var j = i + 1; j < lines.length; j++) {
                var closing = /^ {0,3}(`{3,}|~{3,})[ \t]*$/.exec(lines[j]);
                if (closing && closing[1].charAt(0) === fence.charAt(0) && closing[1].length >= fence.length) {
                    close = j;
                    break;
                }
            }
            if (close < 0) {
                out.push(lines[i]);
                continue;
            }
            var lang = info.split(/\s+/)[0].toLowerCase();
            if (lang === 'mermaid') {
                var indent = open[1].length;
                var codeLines = [];
                for (var k = i + 1; k < close; k++) {
                    var line = lines[k];
                    if (indent > 0 && line.slice(0, indent).trim() === '') {
                        line = line.slice(indent);
                    }
                    codeLines.push(line);
                }
                var token = 'WIZMERMAID' + (++mermaidTokenSeq) + 'X' + blocks.length + 'END';
                blocks.push({ token: token, code: codeLines.join('\n') });
                out.push(token);
            } else {
                for (var m = i; m <= close; m++) {
                    out.push(lines[m]);
                }
            }
            i = close;
        }
        return { frontmatter: fm.frontmatter, blocks: blocks, markdown: out.join('\n') };
    }

    function dependencyUrl(relativePath) {
        if (!SCRIPT_BASE) {
            return '';
        }
        return SCRIPT_BASE + relativePath;
    }

    function loadMermaid() {
        if (window.mermaid && typeof window.mermaid.renderAsync === 'function') {
            return Promise.resolve(window.mermaid);
        }
        if (state.mermaidPromise) {
            return state.mermaidPromise;
        }
        var url = dependencyUrl(MERMAID_SCRIPT_REL);
        if (!url) {
            return Promise.reject(new Error('Mermaid 依赖路径不可用'));
        }
        state.mermaidPromise = new Promise(function (resolve, reject) {
            var script = document.createElement('script');
            script.type = 'text/javascript';
            script.async = true;
            script.src = url;
            script.setAttribute('wiz_style', 'unsave');
            script.setAttribute('data-wiz-split-ui', '1');
            script.onload = function () {
                if (window.mermaid && typeof window.mermaid.renderAsync === 'function') {
                    resolve(window.mermaid);
                } else {
                    state.mermaidPromise = null;
                    reject(new Error('Mermaid 已加载但 renderAsync 不可用'));
                }
            };
            script.onerror = function () {
                state.mermaidPromise = null;
                if (script.parentNode) {
                    script.parentNode.removeChild(script);
                }
                reject(new Error('无法加载 ' + url));
            };
            (document.head || document.documentElement).appendChild(script);
        });
        return state.mermaidPromise;
    }

    function previewIsDark() {
        try {
            var el = state.preview || document.body;
            var style = window.getComputedStyle(el);
            var bg = style && style.backgroundColor;
            var match = /rgba?\(\s*(\d+)[,\s]+(\d+)[,\s]+(\d+)(?:[,\s/]+([\d.]+))?/.exec(bg || '');
            if (match && (match[4] === undefined || parseFloat(match[4]) > 0.1)) {
                var lum = 0.2126 * parseInt(match[1], 10) +
                    0.7152 * parseInt(match[2], 10) +
                    0.0722 * parseInt(match[3], 10);
                return lum < 128;
            }
        } catch (e) {}
        return false;
    }

    function ensureMermaidConfigured(mermaid) {
        var theme = previewIsDark() ? 'dark' : 'default';
        if (state.mermaidTheme === theme) {
            return;
        }
        try {
            mermaid.initialize({
                startOnLoad: false,
                securityLevel: 'strict',
                theme: theme,
                fontFamily: 'inherit',
                flowchart: { useMaxWidth: true, htmlLabels: true },
                sequence: { useMaxWidth: true }
            });
            state.mermaidTheme = theme;
        } catch (e) {}
    }

    function cleanupMermaidTempNodes(id) {
        var ids = ['d' + id, 'i' + id];
        for (var i = 0; i < ids.length; i++) {
            var node = document.getElementById(ids[i]);
            if (node && node.parentNode) {
                node.parentNode.removeChild(node);
            }
        }
    }

    function showMermaidError(container, code, message) {
        container.removeAttribute('aria-busy');
        container.className = MERMAID_CONTAINER_CLASS + ' wiz-mermaid-error';
        while (container.firstChild) {
            container.removeChild(container.firstChild);
        }
        var title = document.createElement('div');
        title.textContent = 'Mermaid 渲染失败' + (message ? '：' + message : '');
        var pre = document.createElement('pre');
        var codeEl = document.createElement('code');
        codeEl.textContent = code;
        pre.appendChild(codeEl);
        container.appendChild(title);
        container.appendChild(pre);
    }

    function renderMermaidBlocks(items, seq) {
        if (!items.length) {
            return;
        }
        loadMermaid().then(function (mermaid) {
            if (seq !== state.renderSeq || !state.active) {
                return;
            }
            ensureMermaidConfigured(mermaid);
            var index = 0;
            function next() {
                if (seq !== state.renderSeq || !state.active) {
                    return;
                }
                while (index < items.length && !items[index].container.isConnected) {
                    index++;
                }
                if (index >= items.length) {
                    return;
                }
                var item = items[index++];
                var id = 'wizMermaid' + seq + 'n' + index;
                var pending;
                try {
                    if (typeof mermaid.renderAsync === 'function') {
                        pending = mermaid.renderAsync(id, item.code);
                    } else {
                        pending = new Promise(function (resolve) {
                            mermaid.render(id, item.code, resolve, item.container);
                        });
                    }
                } catch (e) {
                    pending = Promise.reject(e);
                }
                Promise.resolve(pending).then(function (result) {
                    cleanupMermaidTempNodes(id);
                    if (seq !== state.renderSeq || !state.active) {
                        return;
                    }
                    if (!item.container.isConnected) {
                        next();
                        return;
                    }
                    var svg = typeof result === 'string' ? result : (result && result.svg);
                    if (!svg) {
                        throw new Error('Mermaid 返回了空 SVG');
                    }
                    item.container.innerHTML = svg;
                    item.container.removeAttribute('aria-busy');
                    item.container.className = MERMAID_CONTAINER_CLASS + ' wiz-mermaid-rendered';
                    invalidateScrollAnchors();
                    next();
                }).catch(function (err) {
                    cleanupMermaidTempNodes(id);
                    if (seq !== state.renderSeq || !state.active) {
                        return;
                    }
                    if (item.container.isConnected) {
                        showMermaidError(item.container, item.code, err && err.message ? err.message : String(err));
                    }
                    invalidateScrollAnchors();
                    next();
                });
            }
            next();
        }).catch(function (err) {
            if (seq !== state.renderSeq || !state.active) {
                return;
            }
            for (var i = 0; i < items.length; i++) {
                if (items[i].container.isConnected) {
                    showMermaidError(items[i].container, items[i].code, err && err.message ? err.message : String(err));
                }
            }
        });
    }

    function replaceMermaidPlaceholders(preview, blocks, seq) {
        var lookup = {};
        var i;
        for (i = 0; i < blocks.length; i++) {
            lookup[blocks[i].token] = { block: blocks[i], used: false };
        }
        var walker = document.createTreeWalker(preview, NodeFilter.SHOW_TEXT, null, false);
        var textNodes = [];
        while (walker.nextNode()) {
            var node = walker.currentNode;
            var value = (node.nodeValue || '').trim();
            if (lookup[value] && !lookup[value].used) {
                textNodes.push(node);
            }
        }
        var items = [];
        for (i = 0; i < textNodes.length; i++) {
            var textNode = textNodes[i];
            var token = (textNode.nodeValue || '').trim();
            var entry = lookup[token];
            if (!entry || entry.used) {
                continue;
            }
            entry.used = true;
            var target = textNode.parentNode;
            if (!target) {
                continue;
            }
            while (target !== preview && target.parentNode && target.parentNode !== preview &&
                (target.textContent || '').trim() === token) {
                target = target.parentNode;
            }
            var container = document.createElement('div');
            container.className = MERMAID_CONTAINER_CLASS;
            container.setAttribute('data-wiz-split-ui', '1');
            container.setAttribute('contenteditable', 'false');
            container.setAttribute('aria-busy', 'true');
            container.textContent = '正在渲染 Mermaid…';
            if (target === preview || !target.parentNode) {
                preview.appendChild(container);
            } else if ((target.textContent || '').trim() === token) {
                target.parentNode.replaceChild(container, target);
            } else {
                target.replaceChild(container, textNode);
            }
            items.push({ container: container, code: entry.block.code });
        }
        if (items.length) {
            renderMermaidBlocks(items, seq);
        }
    }

    function applyPreviewDecorations(preview, prepared, seq) {
        if (!preview || !prepared) {
            return;
        }
        if (prepared.frontmatter) {
            try {
                renderFrontmatterBar(preview, prepared.frontmatter);
            } catch (e) {}
        }
        if (prepared.blocks && prepared.blocks.length) {
            try {
                replaceMermaidPlaceholders(preview, prepared.blocks, seq);
            } catch (e) {
                if (window.console && console.error) {
                    console.error('WizSplitView mermaid failed', e);
                }
            }
        }
    }

    function scheduleRender() {
        if (!state.active) {
            return;
        }
        if (state.timer) {
            clearTimeout(state.timer);
        }
        state.timer = setTimeout(function () {
            state.timer = null;
            renderNow();
        }, RENDER_DELAY);
    }

    function renderFallbackText(preview, src, err) {
        if (!preview) {
            return;
        }
        preview.innerHTML = '';
        if (err) {
            var notice = document.createElement('div');
            notice.className = 'wiz-split-fallback-notice';
            var msg = err.name ? err.name + ': ' + err.message : String(err);
            notice.textContent = '预览渲染失败，已保留原始 Markdown（' + msg + '）';
            preview.appendChild(notice);
        }
        var pre = document.createElement('pre');
        pre.className = 'wiz-split-fallback';
        pre.textContent = src;
        preview.appendChild(pre);
    }

    function renderNow() {
        if (!state.active || !state.preview) {
            return;
        }
        var preview = state.preview;
        var src = '';
        try {
            if (window.WizEditor && typeof window.WizEditor.getMarkdownSrc === 'function') {
                src = window.WizEditor.getMarkdownSrc({ escapeHtml: false }) || '';
            }
        } catch (e) {
            src = '';
        }
        if (state.rendering && state.renderingSrc === src) {
            return;
        }
        if (state.rendered && src === state.lastSrc && !state.renderFailed) {
            return;
        }
        var prepared = preparePreviewSource(src);
        var seq = ++state.renderSeq;
        state.rendering = true;
        state.renderingSrc = src;
        state.renderFailed = false;
        var finished = false;
        var timeout = null;
        var finishSuccess = function () {
            if (finished || seq !== state.renderSeq || !state.active) {
                return;
            }
            finished = true;
            if (timeout) {
                clearTimeout(timeout);
            }
            state.rendering = false;
            state.renderingSrc = null;
            state.lastSrc = src;
            state.rendered = true;
            state.renderFailures = 0;
            if (state.active && state.preview) {
                invalidateScrollAnchors();
                try {
                    applyPreviewDecorations(preview, prepared, seq);
                } catch (e) {
                    if (window.console && console.error) {
                        console.error('WizSplitView preview decoration failed', e);
                    }
                }
                syncFromSource();
            }
        };
        var failRender = function (err) {
            if (finished || seq !== state.renderSeq) {
                return;
            }
            finished = true;
            if (timeout) {
                clearTimeout(timeout);
            }
            state.rendering = false;
            state.renderingSrc = null;
            state.rendered = false;
            state.lastSrc = null;
            state.renderFailed = true;
            state.renderFailures += 1;
            if (window.console && console.error) {
                console.error('WizSplitView render failed', err && (err.name ? err.name + ': ' + err.message : String(err)));
            }
            if (state.preview) {
                invalidateScrollAnchors();
                renderFallbackText(state.preview, src, err);
            }
            if (state.active && state.renderFailures < 4) {
                setTimeout(function () {
                    if (state.active) {
                        scheduleRender();
                    }
                }, 300);
            }
        };
        timeout = setTimeout(function () {
            failRender(new Error('renderMarkdown timeout'));
        }, RENDER_TIMEOUT_MS);
        try {
            if (!prepared.markdown.replace(/\s/g, '')) {
                preview.innerHTML = '';
                finishSuccess();
            } else if (window.WizEditor && typeof window.WizEditor.renderMarkdown === 'function') {
                window.WizEditor.renderMarkdown(preview, prepared.markdown, finishSuccess);
            } else {
                renderFallbackText(preview, src, new Error('WizEditor.renderMarkdown unavailable'));
                finishSuccess();
            }
        } catch (e) {
            failRender(e);
        }
    }

    function invalidateScrollAnchors() {
        state.scrollAnchors = null;
    }

    function scrollTextKey(text) {
        return String(text === null || text === undefined ? '' : text)
            .replace(/\u00a0/g, ' ')
            .replace(/[\s\u200b-\u200f\u202a-\u202e\u2060-\u206f\ufeff`~!@#$%^&*()\-_=+\[\]{}\\|;:'",.<>/?]/g, '')
            .toLowerCase();
    }

    function stripMarkdownLinePrefixes(line) {
        var text = String(line === null || line === undefined ? '' : line).replace(/\u00a0/g, ' ');
        var changed = true;
        while (changed) {
            changed = false;
            var next = text.replace(/^\s*(?:>\s*|#{1,6}\s+|\d+[.)]\s+|[-*+]\s+|\[[ xX]\]\s*)/, '');
            if (next !== text) {
                text = next;
                changed = true;
            }
        }
        return text;
    }

    function getSourceLineElements() {
        var out = [];
        if (!document.body || !document.body.children) {
            return out;
        }
        var kids = document.body.children;
        for (var i = 0; i < kids.length; i++) {
            var el = kids[i];
            var tag = el.tagName;
            if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'LINK' || tag === 'NOSCRIPT' ||
                el.hasAttribute('data-wiz-split-ui')) {
                continue;
            }
            out.push(el);
        }
        return out;
    }

    function hasPreviewFrontmatter(preview) {
        if (!preview || !preview.children) {
            return false;
        }
        for (var i = 0; i < preview.children.length; i++) {
            var cls = preview.children[i].className || '';
            if ((' ' + cls + ' ').indexOf(' ' + FRONTMATTER_BAR_CLASS + ' ') >= 0) {
                return true;
            }
        }
        return false;
    }

    function findSourceFrontmatterEnd(lines) {
        var start = 0;
        while (start < lines.length && /^[ \t]*$/.test(lines[start])) {
            start++;
        }
        if (start >= lines.length || !/^---[ \t]*$/.test(lines[start])) {
            return -1;
        }
        for (var i = start + 1; i < lines.length; i++) {
            if (/^(---|\.\.\.)[ \t]*$/.test(lines[i])) {
                return i;
            }
        }
        return -1;
    }

    function appendScrollAnchor(anchors, src, prev, srcMax, dstMax) {
        if (!isFinite(src) || !isFinite(prev) || src < 0 || prev < 0 ||
            src > srcMax || prev > dstMax) {
            return;
        }
        var last = anchors[anchors.length - 1];
        if (src <= last.src + 0.5 || prev <= last.prev + 0.5) {
            return;
        }
        anchors.push({ src: src, prev: prev });
    }

    function buildScrollAnchors() {
        if (!state.active || !state.preview) {
            return [];
        }
        var preview = state.preview;
        var se = sourceScroller();
        var srcMax = Math.max(0, se.scrollHeight - se.clientHeight);
        var dstMax = Math.max(0, preview.scrollHeight - preview.clientHeight);
        if (srcMax <= 0 || dstMax <= 0) {
            return [];
        }
        var srcEls = getSourceLineElements();
        var srcTexts = [];
        var srcTops = [];
        var i;
        for (i = 0; i < srcEls.length; i++) {
            srcTexts.push((srcEls[i].textContent || '').replace(/\u00a0/g, ' '));
            srcTops.push(srcEls[i].getBoundingClientRect().top + se.scrollTop);
        }
        var cursor = 0;
        if (hasPreviewFrontmatter(preview)) {
            var fmEnd = findSourceFrontmatterEnd(srcTexts);
            if (fmEnd >= 0) {
                cursor = fmEnd + 1;
            }
        }
        var anchors = [{ src: 0, prev: 0 }];
        var previewRect = preview.getBoundingClientRect();
        var blocks = preview.children;
        for (var bi = 0; bi < blocks.length; bi++) {
            var block = blocks[bi];
            var cls = ' ' + (block.className || '') + ' ';
            if (cls.indexOf(' ' + FRONTMATTER_BAR_CLASS + ' ') >= 0) {
                continue;
            }
            var prevY = block.getBoundingClientRect().top - previewRect.top + preview.scrollTop;
            var found = -1;
            var isMermaid = cls.indexOf(' ' + MERMAID_CONTAINER_CLASS + ' ') >= 0;
            var isToc = !!((block.matches && block.matches('.wiz_toc_layer')) ||
                (block.querySelector && block.querySelector('.wiz_toc_layer')));
            if (isMermaid) {
                for (i = cursor; i < srcTexts.length; i++) {
                    if (/^\s*(`{3,}|~{3,})\s*mermaid\b/i.test(srcTexts[i])) {
                        found = i;
                        break;
                    }
                }
            } else if (isToc) {
                for (i = cursor; i < srcTexts.length; i++) {
                    if (/^\s*\[toc\]\s*$/i.test(srcTexts[i].replace(/\u00a0/g, ' '))) {
                        found = i;
                        break;
                    }
                }
            } else {
                var pk = scrollTextKey(block.textContent);
                if (pk.length < 2) {
                    continue;
                }
                for (i = cursor; i < srcTexts.length; i++) {
                    var raw = srcTexts[i];
                    if (!raw || /^\s*(`{3,}|~{3,})/.test(raw)) {
                        continue;
                    }
                    var sk = scrollTextKey(stripMarkdownLinePrefixes(raw));
                    if (sk.length < 2) {
                        continue;
                    }
                    var lim = Math.min(pk.length, sk.length, 32);
                    // Short keys (e.g. "ok") must match exactly; otherwise a
                    // 2-character source line matches any block starting with
                    // those characters and skews every later anchor.
                    var matched = lim >= 8
                        ? pk.slice(0, lim) === sk.slice(0, lim)
                        : (pk === sk);
                    if (lim >= 2 && matched) {
                        found = i;
                        break;
                    }
                }
            }
            if (found >= 0) {
                cursor = found + 1;
                appendScrollAnchor(anchors, srcTops[found], prevY, srcMax, dstMax);
            }
        }
        var last = anchors[anchors.length - 1];
        if (last && srcMax > last.src + 0.5 && dstMax > last.prev + 0.5) {
            anchors.push({ src: srcMax, prev: dstMax });
        }
        return anchors;
    }

    function ensureScrollAnchors() {
        if (!state.scrollAnchors) {
            state.scrollAnchors = buildScrollAnchors();
        }
        return state.scrollAnchors;
    }

    function mapScrollPosition(pos, anchors, fromKey, toKey) {
        if (!anchors || anchors.length < 2) {
            return null;
        }
        if (pos <= anchors[0][fromKey]) {
            return anchors[0][toKey];
        }
        for (var i = 1; i < anchors.length; i++) {
            var a = anchors[i - 1];
            var b = anchors[i];
            if (pos <= b[fromKey]) {
                var span = b[fromKey] - a[fromKey];
                var t = span > 0 ? (pos - a[fromKey]) / span : 0;
                return a[toKey] + Math.max(0, Math.min(1, t)) * (b[toKey] - a[toKey]);
            }
        }
        return anchors[anchors.length - 1][toKey];
    }

    function syncFromSource() {
        if (!state.active || !state.preview || state.rendering) {
            return;
        }
        var now = Date.now();
        if (now - state.lastPreviewSync < SYNC_GUARD_MS) {
            return;
        }
        var se = sourceScroller();
        var srcMax = Math.max(0, se.scrollHeight - se.clientHeight);
        var dstMax = Math.max(0, state.preview.scrollHeight - state.preview.clientHeight);
        if (srcMax <= 0 || dstMax <= 0) {
            return;
        }
        var target = mapScrollPosition(se.scrollTop, ensureScrollAnchors(), 'src', 'prev');
        if (target === null) {
            target = (se.scrollTop / srcMax) * dstMax;
        }
        state.lastSourceSync = now;
        state.preview.scrollTop = Math.max(0, Math.min(dstMax, target));
    }

    function syncFromPreview() {
        if (!state.active || !state.preview || state.rendering) {
            return;
        }
        var now = Date.now();
        if (now - state.lastSourceSync < SYNC_GUARD_MS) {
            return;
        }
        var se = sourceScroller();
        var srcMax = Math.max(0, se.scrollHeight - se.clientHeight);
        var dstMax = Math.max(0, state.preview.scrollHeight - state.preview.clientHeight);
        if (srcMax <= 0 || dstMax <= 0) {
            return;
        }
        var target = mapScrollPosition(state.preview.scrollTop, ensureScrollAnchors(), 'prev', 'src');
        if (target === null) {
            target = (state.preview.scrollTop / dstMax) * srcMax;
        }
        state.lastPreviewSync = now;
        window.scrollTo(0, Math.max(0, Math.min(srcMax, target)));
    }

    function beginDrag(event) {
        if (!state.active || state.compact) {
            return;
        }
        if (event.button !== undefined && event.button !== 0) {
            return;
        }
        event.preventDefault();
        if (state.dragTeardown) {
            state.dragTeardown();
        }
        var dragging = true;
        document.documentElement.classList.add('wiz-split-dragging');
        var onMove = function (e) {
            if (!dragging) {
                return;
            }
            var width = window.innerWidth;
            if (!(width > 0)) {
                return;
            }
            var left = e.clientX;
            var maxLeft = width * MAX_RATIO;
            var minLeft = width * MIN_RATIO;
            left = Math.max(minLeft, Math.min(maxLeft, left));
            var ratio = left / width;
            if (!isFinite(ratio)) {
                return;
            }
            applyRatio(ratio);
            e.preventDefault();
        };
        var teardown = function () {
            if (!dragging) {
                return;
            }
            dragging = false;
            document.documentElement.classList.remove('wiz-split-dragging');
            document.removeEventListener('mousemove', onMove, true);
            document.removeEventListener('mouseup', teardown, true);
            window.removeEventListener('blur', teardown, true);
            if (state.dragTeardown === teardown) {
                state.dragTeardown = null;
            }
        };
        document.addEventListener('mousemove', onMove, true);
        document.addEventListener('mouseup', teardown, true);
        window.addEventListener('blur', teardown, true);
        state.dragTeardown = teardown;
    }

    function onDividerKeyDown(event) {
        if (!state.active || state.compact) {
            return;
        }
        if (event.key === 'ArrowLeft' || event.key === 'ArrowRight') {
            var delta = event.key === 'ArrowLeft' ? -0.02 : 0.02;
            applyRatio(state.ratio + delta);
            event.preventDefault();
        }
    }

    function onPreviewDoubleClick(event) {
        if (!state.active || !state.preview) {
            return;
        }
        var preview = state.preview;
        var se = sourceScroller();
        var srcMax = Math.max(0, se.scrollHeight - se.clientHeight);
        var rect = preview.getBoundingClientRect();
        var y = event.clientY - rect.top + preview.scrollTop;
        var dstMax = Math.max(0, preview.scrollHeight - preview.clientHeight);
        var pos = Math.max(0, Math.min(dstMax, y));
        var target = mapScrollPosition(pos, ensureScrollAnchors(), 'prev', 'src');
        if (target === null) {
            target = dstMax > 0 ? (pos / dstMax) * srcMax : 0;
        }
        if (state.compact && state.compactPreview) {
            state.compactPreview = false;
            document.documentElement.classList.remove('wiz-split-compact-preview');
            if (state.compactButton) {
                state.compactButton.textContent = '预览';
            }
        }
        state.lastPreviewSync = Date.now();
        window.scrollTo(0, Math.max(0, Math.min(srcMax, target)));
        try {
            if (window.WizEditor && typeof window.WizEditor.focus === 'function') {
                window.WizEditor.focus();
            }
        } catch (e) {}
        event.preventDefault();
    }

    function onPreviewClick(event) {
        if (!state.active) {
            return;
        }
        var el = event.target;
        while (el && el !== state.preview) {
            if (el.tagName && el.tagName.toLowerCase() === 'a') {
                var href = el.getAttribute('href') || '';
                if (href.charAt(0) === '#') {
                    event.preventDefault();
                    var target = null;
                    var id = href.slice(1);
                    try {
                        id = decodeURIComponent(id);
                    } catch (e) {}
                    if (id) {
                        var candidates = state.preview.querySelectorAll('[id], [name]');
                        for (var i = 0; i < candidates.length; i++) {
                            if (candidates[i].id === id || candidates[i].getAttribute('name') === id) {
                                target = candidates[i];
                                break;
                            }
                        }
                    }
                    if (target && target.scrollIntoView) {
                        target.scrollIntoView({ block: 'start' });
                    }
                } else {
                    // Do not navigate the note page away from the split editor.
                    event.preventDefault();
                    if (window.WizQtEditor && typeof window.WizQtEditor.openLink === 'function') {
                        try {
                            var r = window.WizQtEditor.openLink(el.href || href);
                            if (r && typeof r.catch === 'function') {
                                r.catch(function () {});
                            }
                        } catch (e) {}
                    }
                }
                return;
            }
            el = el.parentNode;
        }
    }

    function setup() {
        addStyle();
        createElements();

        var rootStyle = document.documentElement.style;
        var bodyEl = document.body || document.documentElement;
        var bodyStyle = (window.getComputedStyle && bodyEl) ? window.getComputedStyle(bodyEl) : null;
        if (bodyStyle) {
            var bg = bodyStyle.backgroundColor;
            if (bg && bg !== 'rgba(0, 0, 0, 0)' && bg !== 'transparent') {
                rootStyle.setProperty('--wiz-split-bg', bg);
            } else {
                rootStyle.setProperty('--wiz-split-bg', '#fff');
            }
            if (bodyStyle.color) {
                rootStyle.setProperty('--wiz-split-color', bodyStyle.color);
            }
        }

        listen(window, 'resize', updateCompact);
        listen(window, 'scroll', syncFromSource, { passive: true });
        listen(state.preview, 'scroll', syncFromPreview, { passive: true });
        listen(state.preview, 'click', onPreviewClick);
        listen(state.preview, 'dblclick', onPreviewDoubleClick);
        listen(state.divider, 'mousedown', beginDrag);
        listen(state.divider, 'keydown', onDividerKeyDown);
        listen(state.compactButton, 'click', function (e) {
            e.preventDefault();
            toggleCompactPreview();
        });
        listen(document, 'input', function (e) {
            if (!state.active) {
                return;
            }
            if (e && e.target && state.preview && (e.target === state.preview || state.preview.contains(e.target))) {
                return;
            }
            scheduleRender();
        }, true);
        listen(document, 'keyup', function (e) {
            if (!state.active || !e) {
                return;
            }
            if (e.target === state.preview || (state.preview && state.preview.contains(e.target))) {
                return;
            }
            // Keys that can change the markdown source without a standard input event.
            if (e.key === 'Enter' || e.key === 'Backspace' || e.key === 'Delete' || e.key === 'Tab') {
                scheduleRender();
            }
        }, true);

        if (window.MutationObserver && document.body) {
            state.observer = new MutationObserver(function () {
                if (state.active && !state.saving && !state.saveToken) {
                    scheduleRender();
                }
            });
            state.observer.observe(document.body, {
                childList: true,
                subtree: true,
                characterData: true
            });
        }
    }

    function removeElementsAndListeners() {
        if (state.timer) {
            clearTimeout(state.timer);
            state.timer = null;
        }
        if (state.observer) {
            state.observer.disconnect();
            state.observer = null;
        }
        for (var i = 0; i < state.handlers.length; i++) {
            var h = state.handlers[i];
            try {
                h.target.removeEventListener(h.event, h.handler, h.options);
            } catch (e) {}
        }
        state.handlers = [];
        var root = document.getElementById(ROOT_ID);
        if (root && root.parentNode) {
            root.parentNode.removeChild(root);
        }
        state.root = null;
        state.preview = null;
        state.divider = null;
        state.compactButton = null;
    }

    function start() {
        ensureEscapeHandler();
        if (state.saveToken || state.saving) {
            return;
        }
        if (state.active && state.root && document.getElementById(ROOT_ID) === state.root) {
            scheduleRender();
            return;
        }
        if (state.active) {
            // The document was replaced (for example by WizEditor.on's deferred
            // full-document write while leaving reader mode). Discard stale bindings.
            stop();
        }
        var saved = 0.5;
        try {
            var stored = localStorage.getItem('wizSplitRatio');
            if (stored !== null) {
                var parsed = parseFloat(stored);
                if (!isNaN(parsed)) {
                    saved = parsed;
                }
            }
        } catch (e) {}
        state.active = true;
        state.renderSeq += 1;
        state.ratio = Math.max(MIN_RATIO, Math.min(MAX_RATIO, saved));
        state.lastSrc = null;
        state.rendered = false;
        state.rendering = false;
        state.renderingSrc = null;
        state.renderFailed = false;
        state.renderFailures = 0;
        document.documentElement.classList.add('wiz-split-active');
        document.documentElement.style.setProperty('--wiz-split-left', (state.ratio * 100).toFixed(2) + '%');
        state.compact = false;
        state.compactPreview = false;
        setup();
        updateCompact();
        // Render now; the 300ms debounce is used for subsequent edits.
        renderNow();
        scheduleRender();
    }

    function stop() {
        if (!state.active) {
            return;
        }
        state.active = false;
        state.renderSeq += 1;
        state.rendered = false;
        state.lastSrc = null;
        state.rendering = false;
        state.renderingSrc = null;
        state.renderFailed = false;
        state.compact = false;
        state.compactPreview = false;
        if (state.dragTeardown) {
            var teardown = state.dragTeardown;
            state.dragTeardown = null;
            try {
                teardown();
            } catch (e) {}
        }
        var html = document.documentElement;
        removeSplitClasses(html);
        removeSplitStyleProps(html);
        if (!html.getAttribute('class')) {
            html.removeAttribute('class');
        }
        var wasSaving = !!(state.saveToken || state.saving);
        removeElementsAndListeners();
        if (wasSaving) {
            // A save was in progress; endSave must not re-attach UI that was
            // explicitly stopped.
            state.saveToken = null;
            state.saving = false;
        } else {
            var style = document.getElementById(STYLE_ID);
            if (style && style.parentNode) {
                style.parentNode.removeChild(style);
            }
        }
    }

    function refresh() {
        if (state.active) {
            scheduleRender();
        }
    }

    function beginSave() {
        if (!state.active || state.saveToken || state.saving) {
            return null;
        }
        var root = document.getElementById(ROOT_ID);
        if (!root || !root.parentNode) {
            return null;
        }
        var style = document.getElementById(STYLE_ID);
        var previewScrollTop = state.preview ? state.preview.scrollTop : 0;
        var extras = [];
        function detachForSave(node) {
            if (!node || !node.parentNode) {
                return;
            }
            extras.push({ node: node, parent: node.parentNode, next: node.nextSibling });
            node.parentNode.removeChild(node);
        }
        var token = {
            root: root,
            parent: root.parentNode,
            next: root.nextSibling,
            style: style,
            styleParent: style && style.parentNode ? style.parentNode : null,
            styleNext: style ? style.nextSibling : null,
            htmlClass: document.documentElement.getAttribute('class') || '',
            htmlStyle: document.documentElement.getAttribute('style'),
            previewScrollTop: previewScrollTop,
            extras: extras
        };
        state.saving = true;
        state.saveToken = token;
        try {
            // MathJax injects styles and hidden helper nodes into the shared document.
            var mathNodes = collectMathJaxNodes(document);
            for (var mi = 0; mi < mathNodes.length; mi++) {
                var mn = mathNodes[mi];
                if (root.contains && root.contains(mn)) {
                    continue;
                }
                detachForSave(mn);
            }
            root.parentNode.removeChild(root);
            if (style && style.parentNode) {
                style.parentNode.removeChild(style);
            }
            var html = document.documentElement;
            removeSplitClasses(html);
            if (!html.getAttribute('class')) {
                html.removeAttribute('class');
            }
            removeSplitStyleProps(html);
        } catch (e) {
            endSave(token);
            throw e;
        }
        return token;
    }

    function restoreNode(parent, node, next) {
        if (!parent || !node || node.parentNode === parent) {
            return;
        }
        if (parent !== document.documentElement && parent !== document.body &&
            parent !== document.head && !document.documentElement.contains(parent)) {
            return;
        }
        var anchor = (next && next.parentNode === parent) ? next : null;
        try {
            parent.insertBefore(node, anchor);
        } catch (e) {
            try {
                parent.appendChild(node);
            } catch (e2) {}
        }
    }

    function endSave(token) {
        if (!token) {
            return;
        }
        try {
            var html = document.documentElement;
            // If stop()+start() replaced the UI while this save was in
            // flight, this token is stale: restoring its root/style/html
            // attributes would duplicate the split UI and reintroduce old
            // classes and split ratio.
            if (state.active && state.saveToken === token) {
                if (token.htmlClass) {
                    html.setAttribute('class', token.htmlClass);
                } else {
                    html.removeAttribute('class');
                }
                if (token.htmlStyle !== null) {
                    html.setAttribute('style', token.htmlStyle);
                } else {
                    html.removeAttribute('style');
                }
                restoreNode(token.parent, token.root, token.next);
                restoreNode(token.styleParent, token.style, token.styleNext);
            }
            // Always restore shared document nodes (for example MathJax styles
            // and helper elements), even when stop() switched the note away
            // while a save was in progress. Restore in reverse order: a
            // detached node's saved `next` may itself be another detached
            // sibling.
            for (var ei = token.extras.length - 1; ei >= 0; ei--) {
                var extra = token.extras[ei];
                restoreNode(extra.parent, extra.node, extra.next);
            }
            if (state.active && state.preview && token.previewScrollTop !== undefined) {
                state.preview.scrollTop = token.previewScrollTop;
            }
        } finally {
            if (state.saveToken === token) {
                state.saveToken = null;
                state.saving = false;
            }
        }
    }

    function removeSplitUiFromDoc(doc) {
        var selectors = [
            '#' + ROOT_ID, '#' + STYLE_ID, '#' + PREVIEW_ID,
            '#' + DIVIDER_ID, '#' + COMPACT_BUTTON_ID, '[data-wiz-split-ui]'
        ];
        for (var i = 0; i < selectors.length; i++) {
            var list = doc.querySelectorAll(selectors[i]);
            for (var j = list.length - 1; j >= 0; j--) {
                if (list[j].parentNode) {
                    list[j].parentNode.removeChild(list[j]);
                }
            }
        }
        var html = doc.documentElement;
        if (html) {
            if (html.classList) {
                for (var k = 0; k < SPLIT_CLASSES.length; k++) {
                    html.classList.remove(SPLIT_CLASSES[k]);
                }
            }
            if (html.style) {
                for (var s = 0; s < SPLIT_STYLE_PROPS.length; s++) {
                    html.style.removeProperty(SPLIT_STYLE_PROPS[s]);
                }
            }
            if (!html.getAttribute('class')) {
                html.removeAttribute('class');
            }
            if (!html.getAttribute('style')) {
                html.removeAttribute('style');
            }
        }
    }

    function sanitizeSavedHtml(html) {
        if (!html || typeof DOMParser === 'undefined') {
            return html;
        }
        try {
            var doc = new DOMParser().parseFromString(html, 'text/html');
            if (!doc || !doc.documentElement || !doc.head || !doc.body) {
                return html;
            }
            removeSplitUiFromDoc(doc);
            removeMathJaxNodes(doc);
            var prefix = (html.match(/^\s*<!doctype[^>]*>/i) || ['<!DOCTYPE HTML>'])[0];
            return prefix + doc.documentElement.outerHTML;
        } catch (e) {
            return html;
        }
    }

    // Esc from the editing area returns Markdown notes to reading mode.
    function onEscapeKey(event) {
        if (event.key !== 'Escape' || event.defaultPrevented || event.isComposing ||
            event.keyCode === 229 || event.altKey ||
            event.ctrlKey || event.metaKey || event.shiftKey)
            return;
        if (!document.body || !document.body.classList.contains('wiz-editing'))
            return;
        var qtEditor = window.WizQtEditor;
        if (!qtEditor || typeof qtEditor.onEditorEscape !== 'function')
            return;
        event.preventDefault();
        event.stopPropagation();
        qtEditor.onEditorEscape();
    }

    // document.open() (used by WizEditor.on/off for Markdown) drops window
    // listeners, so install this listener again after every document rewrite.

    // -------------------------------------------------------------------------
    // Dual-client Standard Markdown TOC Outline Drawer (Source & Split modes)
    // All injected nodes carry data-wiz-split-ui="1" so beginSave/sanitizeSavedHtml
    // always strips them before persisting to wizserver.
    // -------------------------------------------------------------------------
    var TOC_STYLE_ID = 'wiz-split-toc-style';
    var TOC_TOGGLE_ID = 'wiz-split-toc-toggle';
    var TOC_PANEL_ID = 'wiz-split-toc-panel';
    var tocState = {
        open: false,
        timer: null,
        boundDoc: null
    };

    function extractOutlineHeadings(source) {
        var text = String(source || '').replace(/\r\n/g, '\n');
        var lines = text.split('\n');
        var bodyStart = 0;
        if (lines.length > 0 && lines[0].trim() === '---') {
            for (var fi = 1; fi < lines.length; fi++) {
                var ft = lines[fi].trim();
                if (ft === '---' || ft === '...') {
                    bodyStart = fi + 1;
                    break;
                }
            }
        }
        var headings = [];
        var inCode = false;
        var idx = 0;
        for (var i = bodyStart; i < lines.length; i++) {
            var trimmed = lines[i].replace(/\u00a0/g, ' ').trim();
            if (/^```/.test(trimmed)) {
                inCode = !inCode;
                continue;
            }
            if (inCode) {
                continue;
            }
            var m = /^(#{1,6})\s+(.*)$/.exec(trimmed);
            if (m) {
                headings.push({
                    id: 'h-' + (idx++),
                    level: m[1].length,
                    text: m[2].trim(),
                    lineIndex: i
                });
            }
        }
        return headings;
    }

    function ensureTocStyle() {
        if (typeof document === 'undefined' || document.getElementById(TOC_STYLE_ID)) {
            return;
        }
        var style = document.createElement('style');
        style.id = TOC_STYLE_ID;
        style.setAttribute('data-wiz-split-ui', '1');
        style.setAttribute('wiz_style', 'unsave');
        style.textContent = [
            '#' + TOC_TOGGLE_ID + ' {',
            '  position: fixed !important; right: 16px !important; bottom: 18px !important;',
            '  z-index: 60 !important; padding: 6px 12px !important; border-radius: 18px !important;',
            '  border: 1px solid rgba(128,128,128,.35) !important;',
            '  background: rgba(30,41,59,.88) !important; color: #fff !important;',
            '  font: 12px/1.4 -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif !important;',
            '  cursor: pointer !important; box-shadow: 0 2px 8px rgba(0,0,0,.22) !important;',
            '  user-select: none !important;',
            '}',
            '#' + TOC_PANEL_ID + ' {',
            '  position: fixed !important; right: 16px !important; bottom: 56px !important;',
            '  width: 260px !important; max-height: 62vh !important; overflow-y: auto !important;',
            '  z-index: 60 !important; padding: 10px 8px !important; border-radius: 10px !important;',
            '  border: 1px solid rgba(128,128,128,.3) !important;',
            '  background: var(--wiz-split-bg, #ffffff) !important; color: var(--wiz-split-color, #1f2328) !important;',
            '  box-shadow: 0 6px 24px rgba(0,0,0,.18) !important;',
            '  font: 13px/1.5 -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif !important;',
            '  display: none;',
            '}',
            '#' + TOC_PANEL_ID + '.open { display: block !important; }',
            '#' + TOC_PANEL_ID + ' .wiz-toc-title {',
            '  font-weight: 700; font-size: 12px; opacity: .75; padding: 2px 8px 6px;',
            '  border-bottom: 1px solid rgba(128,128,128,.2); margin-bottom: 6px;',
            '}',
            '#' + TOC_PANEL_ID + ' .wiz-toc-item {',
            '  display: flex; align-items: center; justify-content: space-between; gap: 6px;',
            '  padding: 4px 8px; border-radius: 6px; cursor: pointer;',
            '}',
            '#' + TOC_PANEL_ID + ' .wiz-toc-item:hover { background: rgba(59,130,246,.14); }',
            '#' + TOC_PANEL_ID + ' .wiz-toc-text { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }',
            '#' + TOC_PANEL_ID + ' .wiz-toc-line { font-size: 11px; opacity: .55; flex-shrink: 0; }'
        ].join('\n');
        (document.head || document.documentElement).appendChild(style);
    }

    function readEditorLinesForToc() {
        var body = document.body;
        if (!body) {
            return { text: '', blocks: [] };
        }
        var blocks = [];
        var lines = [];
        for (var i = 0; i < body.childNodes.length; i++) {
            var n = body.childNodes[i];
            if (n.nodeType === 1 && n.getAttribute && n.getAttribute('data-wiz-split-ui')) {
                continue;
            }
            if (n.id === ROOT_ID || n.id === TOC_PANEL_ID || n.id === TOC_TOGGLE_ID) {
                continue;
            }
            var raw = (n.textContent || '').replace(/\r\n/g, '\n');
            var parts = raw.split('\n');
            for (var p = 0; p < parts.length; p++) {
                lines.push(parts[p]);
                blocks.push(n);
            }
        }
        return { text: lines.join('\n'), blocks: blocks };
    }

    function jumpToOutlineHeading(heading, blocks) {
        var targetNode = blocks && blocks[heading.lineIndex];
        if (targetNode && targetNode.scrollIntoView) {
            try {
                targetNode.scrollIntoView({ behavior: 'smooth', block: 'center' });
            } catch (e) {
                targetNode.scrollIntoView(true);
            }
            try {
                var sel = window.getSelection && window.getSelection();
                if (sel && document.createRange) {
                    var range = document.createRange();
                    range.selectNodeContents(targetNode);
                    range.collapse(true);
                    sel.removeAllRanges();
                    sel.addRange(range);
                }
            } catch (e2) {}
        }
        if (state.active && state.preview && state.preview.querySelectorAll) {
            var previewHeadings = state.preview.querySelectorAll('h1, h2, h3, h4, h5, h6');
            var ordinal = parseInt(String(heading.id || '').replace('h-', ''), 10);
            var ph = previewHeadings && previewHeadings[ordinal];
            if (ph && ph.scrollIntoView) {
                try {
                    ph.scrollIntoView({ behavior: 'smooth', block: 'start' });
                } catch (e3) {
                    ph.scrollIntoView(true);
                }
            }
        }
    }

    function renderTocPanel() {
        if (typeof document === 'undefined') {
            return;
        }
        var panel = document.getElementById(TOC_PANEL_ID);
        if (!panel || !tocState.open) {
            return;
        }
        var snapshot = readEditorLinesForToc();
        var headings = extractOutlineHeadings(snapshot.text);
        panel.innerHTML = '';
        var titleEl = document.createElement('div');
        titleEl.className = 'wiz-toc-title';
        titleEl.textContent = '目录大纲 (' + headings.length + ')';
        panel.appendChild(titleEl);
        if (!headings.length) {
            var empty = document.createElement('div');
            empty.style.cssText = 'padding: 6px 8px; opacity: .65; font-size: 12px;';
            empty.textContent = '未检测到 Markdown 标题 (# / ##)';
            panel.appendChild(empty);
            return;
        }
        for (var i = 0; i < headings.length; i++) {
            (function (h) {
                var row = document.createElement('div');
                row.className = 'wiz-toc-item';
                row.style.paddingLeft = (8 + (h.level - 1) * 12) + 'px';
                var label = document.createElement('span');
                label.className = 'wiz-toc-text';
                label.textContent = h.text;
                var lineNo = document.createElement('span');
                lineNo.className = 'wiz-toc-line';
                lineNo.textContent = 'L' + (h.lineIndex + 1);
                row.appendChild(label);
                row.appendChild(lineNo);
                row.addEventListener('mousedown', function (ev) {
                    ev.preventDefault();
                    ev.stopPropagation();
                    jumpToOutlineHeading(h, snapshot.blocks);
                });
                panel.appendChild(row);
            })(headings[i]);
        }
    }

    function toggleTocPanel(forceOpen) {
        tocState.open = typeof forceOpen === 'boolean' ? forceOpen : !tocState.open;
        var panel = typeof document !== 'undefined' ? document.getElementById(TOC_PANEL_ID) : null;
        if (panel) {
            if (tocState.open) {
                panel.classList.add('open');
                renderTocPanel();
            } else {
                panel.classList.remove('open');
            }
        }
    }

    function scheduleTocRefresh() {
        if (!tocState.open) {
            return;
        }
        if (tocState.timer) {
            clearTimeout(tocState.timer);
        }
        tocState.timer = setTimeout(function () {
            tocState.timer = null;
            renderTocPanel();
        }, 250);
    }

    function ensureTocOutlineUi() {
        if (typeof document === 'undefined' || !document.body) {
            return;
        }
        if (!window.__wizMarkdownEditing && !document.body.classList.contains('wiz-editing')) {
            return;
        }
        ensureTocStyle();
        if (!document.getElementById(TOC_PANEL_ID)) {
            var panel = document.createElement('div');
            panel.id = TOC_PANEL_ID;
            panel.setAttribute('data-wiz-split-ui', '1');
            panel.setAttribute('wiz_style', 'unsave');
            panel.setAttribute('contenteditable', 'false');
            document.documentElement.appendChild(panel);
        }
        if (!document.getElementById(TOC_TOGGLE_ID)) {
            var btn = document.createElement('button');
            btn.id = TOC_TOGGLE_ID;
            btn.type = 'button';
            btn.setAttribute('data-wiz-split-ui', '1');
            btn.setAttribute('wiz_style', 'unsave');
            btn.setAttribute('contenteditable', 'false');
            btn.title = '切换目录大纲 (Ctrl+Shift+O)';
            btn.textContent = '目录';
            btn.addEventListener('mousedown', function (ev) {
                ev.preventDefault();
                ev.stopPropagation();
                toggleTocPanel();
            });
            document.documentElement.appendChild(btn);
        }
        if (tocState.boundDoc !== document) {
            tocState.boundDoc = document;
            document.addEventListener('input', scheduleTocRefresh, true);
            document.addEventListener('keydown', function (ev) {
                if ((ev.ctrlKey || ev.metaKey) && ev.shiftKey && String(ev.key || '').toLowerCase() === 'o') {
                    ev.preventDefault();
                    toggleTocPanel();
                }
            }, true);
        }
    }

    function ensureEscapeHandler() {
        if (window && window.addEventListener)
            window.addEventListener('keydown', onEscapeKey, false);
        ensurePasteHandler();
        ensureTocOutlineUi();
    }

    function isImageClipboard(data) {
        if (!data) {
            return false;
        }
        var i;
        var files = data.files || [];
        for (i = 0; i < files.length; i++) {
            var file = files[i];
            if (file && (/^image\//i.test(file.type || '') ||
                         /\.(png|jpe?g|gif|webp|bmp|svg)$/i.test(file.name || ''))) {
                return true;
            }
        }
        var items = data.items || [];
        for (i = 0; i < items.length; i++) {
            var item = items[i];
            if (item && /^image\//i.test(item.type || '')) {
                return true;
            }
        }
        var types = [];
        try {
            types = Array.prototype.slice.call(data.types || []);
        } catch (e) {
            types = [];
        }
        if (types.indexOf('text/uri-list') >= 0) {
            try {
                var uriList = data.getData('text/uri-list') || '';
                if (/(^|\r?\n)file:\/\/[^\r\n]*\.(png|jpe?g|gif|webp|bmp|svg)([\?#\r\n]|$)/i.test(uriList)) {
                    return true;
                }
            } catch (e2) {}
        }
        return false;
    }

    // In Markdown editing modes, Ctrl+V of an image must not reach the
    // bundled editor's fallback: it asks WizQtEditor to save the image but
    // does not cancel the browser's default paste, which duplicates the
    // image as a data-URI <img>. Cancel the event in capture phase and call
    // the C++ paste bridge ourselves; WizDocumentWebView::onPasteCommand saves
    // the image into index_files/ and inserts a Markdown reference.
    function onPasteImage(event) {
        if (!window.__wizMarkdownEditing) {
            return;
        }
        var body = document.body;
        if (!body || !body.classList.contains('wiz-editing') || !body.isContentEditable) {
            return;
        }
        var target = event.target;
        if (target && target !== body && !body.contains(target)) {
            return;
        }
        var tag = target && target.tagName ? String(target.tagName).toLowerCase() : '';
        if (tag === 'input' || tag === 'textarea' || tag === 'select') {
            return;
        }
        if (!isImageClipboard(event.clipboardData)) {
            return;
        }
        var qtEditor = window.WizQtEditor;
        if (!qtEditor || typeof qtEditor.doPaste !== 'function') {
            return;
        }
        event.preventDefault();
        event.stopImmediatePropagation();
        try {
            var result = qtEditor.doPaste();
            if (result && typeof result.catch === 'function') {
                result.catch(function () {});
            }
        } catch (e) {}
    }

    // document.open() replaces the document and drops its listeners, so call
    // this again whenever the editor document is (re)initialized. Registering
    // the same function/capture pair twice is a no-op.
    function ensurePasteHandler() {
        if (typeof document !== 'undefined' && document.addEventListener)
            document.addEventListener('paste', onPasteImage, true);
    }

    function insertionRangeInEditor(body) {
        if (!window.getSelection) {
            return null;
        }
        var sel = window.getSelection();
        if (!sel || sel.rangeCount <= 0) {
            return null;
        }
        var range = sel.getRangeAt(0);
        var node = range.commonAncestorContainer;
        var preview = state.preview;
        if (preview && (node === preview || preview.contains(node))) {
            return null;
        }
        if (body !== node && !body.contains(node)) {
            return null;
        }
        return range;
    }

    // Insert a pasted image reference into the Markdown editor body. C++ saves
    // the image file under index_files/ and calls this with the relative path.
    function insertMarkdownImage(relativePath) {
        var path = String(relativePath || '').replace(/\\/g, '/');
        if (!path) {
            return false;
        }
        var body = document.body;
        if (!body) {
            return false;
        }
        var sel = window.getSelection ? window.getSelection() : null;
        var range = insertionRangeInEditor(body);
        if (!range) {
            range = document.createRange();
            range.selectNodeContents(body);
            range.collapse(false);
        }
        var target = /[\s()<>]/.test(path) ? '<' + path.replace(/>/g, '%3E') + '>' : path;
        var text = '![](' + target + ')';
        if (sel) {
            try {
                sel.removeAllRanges();
                sel.addRange(range);
            } catch (e) {}
        }
        var inserted = false;
        try {
            inserted = document.execCommand('insertText', false, text);
        } catch (e) {
            inserted = false;
        }
        if (!inserted) {
            try {
                range.deleteContents();
                var node = document.createTextNode(text);
                range.insertNode(node);
                range.setStartAfter(node);
                range.collapse(true);
                if (sel) {
                    sel.removeAllRanges();
                    sel.addRange(range);
                }
                var event = document.createEvent('Event');
                event.initEvent('input', true, true);
                body.dispatchEvent(event);
                inserted = true;
            } catch (e2) {
                inserted = false;
            }
        }
        if (inserted) {
            try {
                var inputEvent = document.createEvent('Event');
                inputEvent.initEvent('input', true, true);
                body.dispatchEvent(inputEvent);
            } catch (e3) {}
            scheduleRender();
        }
        return inserted;
    }

    // WizEditor switches from the Markdown reader back to the editor with
    // document.open()/write(), which replaces the whole DOM. MathJax 2 keeps
    // references to nodes and styles it injected into the previous document;
    // preserve those nodes around the rewrite so the next Typeset still works.
    function preserveMathJaxAround(rewrite) {
        var mj = window.MathJax;
        if (!mj || !mj.Hub || !mj.Hub.outputJax) {
            rewrite();
            return;
        }
        var styles = [];
        var hidden = null;
        var message = null;
        var oldHead = document.head || document.getElementsByTagName('head')[0];
        var allStyles = oldHead ? oldHead.querySelectorAll('style') : [];
        for (var i = 0; i < allStyles.length; i++) {
            var style = allStyles[i];
            if (/MathJax|MJX|mjx-/.test(style.textContent || '')) {
                styles.push(style);
                if (style.parentNode)
                    style.parentNode.removeChild(style);
            }
        }
        try {
            var outputJax = mj.Hub.outputJax['jax/mml'];
            for (var j = 0; outputJax && j < outputJax.length; j++) {
                var hd = outputJax[j] && outputJax[j].hiddenDiv;
                if (hd && hd.parentNode) {
                    hidden = hd.parentNode;
                    break;
                }
            }
        } catch (e) {
            hidden = null;
        }
        if (hidden && hidden.parentNode)
            hidden.parentNode.removeChild(hidden);
        message = document.getElementById('MathJax_Message');
        if (message && message.parentNode)
            message.parentNode.removeChild(message);
        rewrite();
        var newHead = document.head || document.getElementsByTagName('head')[0];
        if (newHead) {
            var existingStyles = {};
            var headStyles = newHead.querySelectorAll('style');
            for (var h = 0; h < headStyles.length; h++) {
                if (headStyles[h].textContent)
                    existingStyles[headStyles[h].textContent] = true;
            }
            for (var k = 0; k < styles.length; k++) {
                var styleText = styles[k].textContent || '';
                if (styleText && existingStyles[styleText])
                    continue;
                if (styleText)
                    existingStyles[styleText] = true;
                newHead.appendChild(styles[k]);
            }
        }
        if (mj.Ajax)
            mj.Ajax.head = newHead;
        if (hidden && document.body)
            document.body.insertBefore(hidden, document.body.firstChild);
        if (message && document.body)
            document.body.appendChild(message);
    }

    ensureEscapeHandler();

    window.WizSplitView = {
        start: start,
        stop: stop,
        refresh: refresh,
        renderNow: renderNow,
        beginSave: beginSave,
        endSave: endSave,
        sanitizeSavedHtml: sanitizeSavedHtml,
        ensureEscapeHandler: ensureEscapeHandler,
        preserveMathJaxAround: preserveMathJaxAround,
        insertMarkdownImage: insertMarkdownImage,
        extractOutlineHeadings: extractOutlineHeadings,
        toggleTocPanel: toggleTocPanel,
        isActive: function () { return state.active; }
    };
})();
