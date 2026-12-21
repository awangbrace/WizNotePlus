(function () {
    'use strict';

    if (window.WizSplitView) {
        return;
    }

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
        handlers: []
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
            '#' + PREVIEW_ID + ' pre code { background: transparent; padding: 0; }'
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
            root.className = 'wiz-editor-body';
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

    function applyRatio(ratio) {
        ratio = Math.max(MIN_RATIO, Math.min(MAX_RATIO, ratio));
        state.ratio = ratio;
        document.documentElement.style.setProperty('--wiz-split-left', (ratio * 100).toFixed(2) + '%');
        try {
            localStorage.setItem('wizSplitRatio', String(ratio));
        } catch (e) {}
    }

    function updateCompact() {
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
        document.documentElement.classList.toggle('wiz-split-compact-preview', state.compactPreview);
        if (state.compactButton) {
            state.compactButton.textContent = state.compactPreview ? '返回编辑' : '预览';
        }
    }

    function sourceScroller() {
        return document.scrollingElement || document.documentElement;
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

    function renderNow() {
        if (!state.active || !state.preview) {
            return;
        }
        var src = '';
        try {
            if (window.WizEditor && typeof window.WizEditor.getMarkdownSrc === 'function') {
                src = window.WizEditor.getMarkdownSrc({ escapeHtml: false }) || '';
            }
        } catch (e) {
            src = '';
        }
        if (state.rendered && src === state.lastSrc) {
            return;
        }
        state.lastSrc = src;
        state.rendered = true;
        state.rendering = true;
        var done = function () {
            state.rendering = false;
        };
        try {
            if (window.WizEditor && typeof window.WizEditor.renderMarkdown === 'function') {
                window.WizEditor.renderMarkdown(state.preview, src, done);
            } else {
                state.preview.textContent = src;
                done();
            }
        } catch (e) {
            if (window.console && console.error) {
                if (window.console && console.error) {
                    console.error('WizSplitView render failed', e && (e.name ? e.name + ': ' + e.message : String(e)));
                }
            }
            state.preview.textContent = src;
            done();
        }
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
        state.lastSourceSync = now;
        state.preview.scrollTop = (se.scrollTop / srcMax) * dstMax;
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
        state.lastPreviewSync = now;
        window.scrollTo(0, (state.preview.scrollTop / dstMax) * srcMax);
    }

    function beginDrag(event) {
        if (!state.active || state.compact) {
            return;
        }
        if (event.button !== undefined && event.button !== 0) {
            return;
        }
        event.preventDefault();
        var dragging = true;
        document.documentElement.classList.add('wiz-split-dragging');
        var onMove = function (e) {
            if (!dragging) {
                return;
            }
            var left = e.clientX;
            var maxLeft = window.innerWidth * MAX_RATIO;
            var minLeft = window.innerWidth * MIN_RATIO;
            left = Math.max(minLeft, Math.min(maxLeft, left));
            applyRatio(left / window.innerWidth);
            e.preventDefault();
        };
        var onUp = function () {
            dragging = false;
            document.documentElement.classList.remove('wiz-split-dragging');
            document.removeEventListener('mousemove', onMove, true);
            document.removeEventListener('mouseup', onUp, true);
        };
        document.addEventListener('mousemove', onMove, true);
        document.addEventListener('mouseup', onUp, true);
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
        var se = sourceScroller();
        var srcMax = Math.max(0, se.scrollHeight - se.clientHeight);
        var dstMax = Math.max(1, state.preview.scrollHeight - state.preview.clientHeight);
        var rect = state.preview.getBoundingClientRect();
        var y = event.clientY - rect.top + state.preview.scrollTop;
        var ratio = Math.max(0, Math.min(1, y / dstMax));
        window.scrollTo(0, ratio * srcMax);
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
                    try {
                        target = state.preview.querySelector(href);
                    } catch (e) {}
                    if (target && target.scrollIntoView) {
                        target.scrollIntoView({ block: 'start' });
                    }
                } else {
                    // Do not navigate the note page away from the split editor.
                    event.preventDefault();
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
        var bodyStyle = window.getComputedStyle ? window.getComputedStyle(document.body) : null;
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
                if (state.active && !state.rendering) {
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
        state.ratio = Math.max(MIN_RATIO, Math.min(MAX_RATIO, saved));
        state.lastSrc = null;
        state.rendered = false;
        state.rendering = false;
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
        state.rendered = false;
        state.lastSrc = null;
        state.rendering = false;
        state.compact = false;
        state.compactPreview = false;
        document.documentElement.classList.remove('wiz-split-active');
        document.documentElement.classList.remove('wiz-split-compact');
        document.documentElement.classList.remove('wiz-split-compact-preview');
        document.documentElement.classList.remove('wiz-split-dragging');
        removeElementsAndListeners();
    }

    function refresh() {
        if (state.active) {
            scheduleRender();
        }
    }

    var SPLIT_STYLE_PROPS = ['--wiz-split-left', '--wiz-split-bg', '--wiz-split-color', '--wiz-split-border'];

    function beginSave() {
        if (!state.active) {
            return null;
        }
        if (state.saveToken) {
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
        // MathJax injects styles and hidden helper nodes into the shared document.
        var headStyles = document.head ? document.head.querySelectorAll('style') : [];
        for (var hi = 0; hi < headStyles.length; hi++) {
            var hs = headStyles[hi];
            if (!hs.id && /MathJax|MJX_/.test(hs.textContent || '')) {
                detachForSave(hs);
            }
        }
        // Snapshot live collection before removing nodes.
        var bodyChildren = document.body ? Array.prototype.slice.call(document.body.children) : [];
        for (var bi = 0; bi < bodyChildren.length; bi++) {
            var be = bodyChildren[bi];
            if (/^MathJax/.test(be.id || '') || (be.querySelector && be.querySelector('#MathJax_SVG_glyphs'))) {
                detachForSave(be);
            }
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
        state.saveToken = token;
        root.parentNode.removeChild(root);
        if (style && style.parentNode) {
            style.parentNode.removeChild(style);
        }
        document.documentElement.classList.remove('wiz-split-active', 'wiz-split-compact', 'wiz-split-compact-preview', 'wiz-split-dragging');
        if (!document.documentElement.getAttribute('class')) {
            document.documentElement.removeAttribute('class');
        }
        for (var i = 0; i < SPLIT_STYLE_PROPS.length; i++) {
            document.documentElement.style.removeProperty(SPLIT_STYLE_PROPS[i]);
        }
        if (!document.documentElement.getAttribute('style')) {
            document.documentElement.removeAttribute('style');
        }
        return token;
    }

    function endSave(token) {
        if (!token) {
            return;
        }
        if (token.htmlClass) {
            document.documentElement.setAttribute('class', token.htmlClass);
        } else {
            document.documentElement.removeAttribute('class');
        }
        if (token.htmlStyle !== null) {
            document.documentElement.setAttribute('style', token.htmlStyle);
        } else {
            document.documentElement.removeAttribute('style');
        }
        if (token.parent && token.root) {
            token.parent.insertBefore(token.root, token.next);
        }
        if (token.style && token.styleParent) {
            token.styleParent.insertBefore(token.style, token.styleNext);
        }
        // Restore in reverse order: a detached node's saved `next` may itself
        // be another detached sibling (e.g. several MathJax styles in a row).
        for (var ei = token.extras.length - 1; ei >= 0; ei--) {
            var extra = token.extras[ei];
            if (extra.parent) {
                // The serializer may replace children while producing HTML, so the
                // saved next sibling can be stale. Fall back safely in that case.
                var anchor = extra.next && extra.next.parentNode === extra.parent ? extra.next : null;
                try {
                    extra.parent.insertBefore(extra.node, anchor);
                } catch (e) {
                    extra.parent.appendChild(extra.node);
                }
            }
        }
        if (state.saveToken === token) {
            state.saveToken = null;
        }
        if (state.preview && token.previewScrollTop !== undefined) {
            state.preview.scrollTop = token.previewScrollTop;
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
            var nodes = [];
            Array.prototype.forEach.call(doc.head.querySelectorAll('style'), function (s) {
                if (!s.id && /MathJax|MJX_/.test(s.textContent || '')) {
                    nodes.push(s);
                }
            });
            Array.prototype.forEach.call(doc.body.querySelectorAll('[id^="MathJax"], #MathJax_SVG_glyphs'), function (n) {
                var victim = n;
                var p = n.parentElement;
                while (p && p !== doc.body && p.tagName === 'DIV' && !(p.textContent || '').trim()) {
                    victim = p;
                    p = p.parentElement;
                }
                nodes.push(victim);
            });
            for (var i = 0; i < nodes.length; i++) {
                var n = nodes[i];
                if (n.parentNode) {
                    n.parentNode.removeChild(n);
                }
            }
            var prefix = (html.match(/^\s*<!doctype[^>]*>/i) || ['<!DOCTYPE HTML>'])[0];
            return prefix + doc.documentElement.outerHTML;
        } catch (e) {
            return html;
        }
    }

    // Esc from the editing area returns Markdown notes to reading mode.
    function onEscapeKey(event) {
        if (event.key !== 'Escape' || event.defaultPrevented || event.altKey ||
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
    function ensureEscapeHandler() {
        if (window && window.addEventListener)
            window.addEventListener('keydown', onEscapeKey, true);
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
        isActive: function () { return state.active; }
    };
})();
