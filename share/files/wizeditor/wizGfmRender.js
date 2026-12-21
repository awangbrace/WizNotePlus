/*!
 * WizNotePlus GFM compatibility mode glue.
 *
 * Pure ES2017 IIFE (no module system). Uses the offline micromark+GFM bundle
 * exposed as window.WizMicromarkGfm by dependency/gfm/micromark-gfm.min.js, and
 * adapts its HTML to the legacy wizeditor markup contract documented in
 * tools/gfm/README.md.
 *
 * Security note: allowDangerousHtml and allowDangerousProtocol are enabled on
 * purpose so CommonMark 0.31.2 compliant output (custom URI schemes, raw HTML)
 * is preserved here. This file performs no sanitization or protocol filtering;
 * the existing T.xssFilter(A) in wizEditorForMac.js sanitizes the final DOM.
 */
(function () {
    'use strict';

    var VERSION = '1.0.0';
    var MERMAID_SELECTOR = 'pre.wiz-gfm-mermaid';
    var MERMAID_SCRIPT_REL = 'dependency/mermaid/mermaid.min.js';

    function detectScriptBase() {
        try {
            if (typeof document === 'undefined') {
                return '';
            }
            var current = document.currentScript;
            if (current && current.src) {
                return current.src.slice(0, current.src.lastIndexOf('/') + 1);
            }
            if (document.getElementsByTagName) {
                var scripts = document.getElementsByTagName('script');
                for (var i = scripts.length - 1; i >= 0; i--) {
                    var src = scripts[i] && scripts[i].src;
                    if (src && /(?:^|\/)wizGfmRender\.js(?:[?#]|$)/.test(src)) {
                        return src.slice(0, src.lastIndexOf('/') + 1);
                    }
                }
            }
        } catch (e) {}
        return '';
    }

    // Cached once at script load time, so lazy Mermaid loading does not depend
    // on document.currentScript at render time.
    var SCRIPT_BASE = detectScriptBase();

    var state = {
        mermaidPromise: null,
        mermaidConfiguredFor: null,
        mermaidSeq: 0
    };

    function isEnabled() {
        return !!(typeof window !== 'undefined' && window.__wizGfmMode);
    }

    function getMicromarkApi() {
        var lib = typeof window !== 'undefined' ? window.WizMicromarkGfm : null;
        if (!lib || typeof lib.micromark !== 'function') {
            throw new Error('WizGfmRender: window.WizMicromarkGfm is not loaded; ' +
                'load share/files/wizeditor/dependency/gfm/micromark-gfm.min.js first');
        }
        var required = [
            'gfmTable', 'gfmTableHtml',
            'gfmTaskListItem', 'gfmTaskListItemHtml',
            'gfmStrikethrough', 'gfmStrikethroughHtml',
            'gfmAutolinkLiteral', 'gfmAutolinkLiteralHtml',
            'gfmTagfilterHtml'
        ];
        for (var i = 0; i < required.length; i++) {
            if (typeof lib[required[i]] !== 'function') {
                throw new Error('WizGfmRender: window.WizMicromarkGfm.' + required[i] + ' is missing');
            }
        }
        return lib;
    }

    // Map micromark fenced code HTML onto the legacy wizeditor conventions:
    //  - flow/seq/sequence -> hidden textarea consumed by flowRender/sequenceRender
    //  - mermaid           -> plain pre.wiz-gfm-mermaid (ignored by prettyPrint)
    //  - language-xxx      -> pre.prettyprint.linenums > code.language-xxx
    //  - no language       -> plain pre > code (unchanged)
    function mapCodeFences(html) {
        return html.replace(
            /<pre><code class="language-([^"]+)">([^<]*)<\/code><\/pre>/g,
            function (match, lang, body) {
                var lower = lang.toLowerCase();
                if (lower === 'flow' || lower === 'seq' || lower === 'sequence') {
                    return '<pre><textarea readonly style="display:none;" class="language-' +
                        lower + '">' + body + '</textarea></pre>';
                }
                if (lower === 'mermaid') {
                    return '<pre class="wiz-gfm-mermaid">' + body + '</pre>';
                }
                return '<pre class="prettyprint linenums"><code class="language-' +
                    lang + '">' + body + '</code></pre>';
            }
        );
    }

    function renderMarkdown(src) {
        var lib = getMicromarkApi();
        var source = src === null || src === undefined ? '' : String(src);
        var html = lib.micromark(source, {
            allowDangerousHtml: true,
            allowDangerousProtocol: true,
            extensions: [
                lib.gfmTable(),
                lib.gfmTaskListItem(),
                lib.gfmStrikethrough(),
                lib.gfmAutolinkLiteral()
            ],
            htmlExtensions: [
                lib.gfmTableHtml(),
                lib.gfmTaskListItemHtml(),
                lib.gfmStrikethroughHtml(),
                lib.gfmAutolinkLiteralHtml(),
                lib.gfmTagfilterHtml()
            ]
        });
        return mapCodeFences(html);
    }

    function hasClass(el, name) {
        if (!el) {
            return false;
        }
        if (el.classList && typeof el.classList.contains === 'function') {
            return el.classList.contains(name);
        }
        return (' ' + (el.className || '') + ' ').indexOf(' ' + name + ' ') !== -1;
    }

    function addClass(el, name) {
        if (!el) {
            return;
        }
        if (el.classList && typeof el.classList.add === 'function') {
            el.classList.add(name);
            return;
        }
        if (!hasClass(el, name)) {
            el.className = (el.className ? el.className + ' ' : '') + name;
        }
    }

    function hasMermaidApi(candidate) {
        return !!(candidate && (typeof candidate.renderAsync === 'function' ||
            typeof candidate.render === 'function'));
    }

    function loadMermaid() {
        if (typeof window !== 'undefined' && hasMermaidApi(window.mermaid)) {
            return Promise.resolve(window.mermaid);
        }
        if (state.mermaidPromise) {
            return state.mermaidPromise;
        }
        if (typeof document === 'undefined') {
            return Promise.reject(new Error('WizGfmRender: document is unavailable for Mermaid loading'));
        }
        if (!SCRIPT_BASE) {
            return Promise.reject(new Error('WizGfmRender: cannot resolve script base path for Mermaid'));
        }
        var url = SCRIPT_BASE + MERMAID_SCRIPT_REL;
        state.mermaidPromise = new Promise(function (resolve, reject) {
            var script = document.createElement('script');
            script.type = 'text/javascript';
            script.async = true;
            script.src = url;
            if (script.setAttribute) {
                script.setAttribute('wiz_style', 'unsave');
            }
            script.onload = function () {
                if (typeof window !== 'undefined' && hasMermaidApi(window.mermaid)) {
                    resolve(window.mermaid);
                } else {
                    state.mermaidPromise = null;
                    reject(new Error('WizGfmRender: Mermaid loaded but renderAsync/render is unavailable'));
                }
            };
            script.onerror = function () {
                state.mermaidPromise = null;
                try {
                    if (script.parentNode) {
                        script.parentNode.removeChild(script);
                    }
                } catch (e) {}
                reject(new Error('WizGfmRender: failed to load ' + url));
            };
            var host = document.head ||
                (document.getElementsByTagName && document.getElementsByTagName('head')[0]) ||
                document.documentElement;
            if (!host || typeof host.appendChild !== 'function') {
                state.mermaidPromise = null;
                reject(new Error('WizGfmRender: no document head to load Mermaid script'));
                return;
            }
            host.appendChild(script);
        });
        return state.mermaidPromise;
    }

    function ensureMermaidConfigured(mermaid) {
        if (state.mermaidConfiguredFor === mermaid) {
            return;
        }
        if (typeof mermaid.initialize === 'function') {
            mermaid.initialize({
                startOnLoad: false,
                securityLevel: 'strict'
            });
        }
        state.mermaidConfiguredFor = mermaid;
    }

    function invokeMermaidRender(mermaid, id, code, container) {
        if (typeof mermaid.renderAsync === 'function') {
            return Promise.resolve(mermaid.renderAsync(id, code));
        }
        if (typeof mermaid.render !== 'function') {
            return Promise.reject(new Error('WizGfmRender: Mermaid render API is unavailable'));
        }
        // Mermaid v10+ exposes run() and returns a Promise from render(id, code);
        // the third argument is a container, not a callback, so do not pass one.
        if (typeof mermaid.run === 'function') {
            return Promise.resolve(mermaid.render(id, code));
        }
        // Legacy callback API: render(id, code, callback, container) may invoke
        // the callback, return SVG text, or return a thenable (for example a
        // v10-style build without run()). Settle on whichever happens first.
        return new Promise(function (resolve, reject) {
            var settled = false;
            function ok(value) {
                if (!settled) {
                    settled = true;
                    resolve(value);
                }
            }
            function fail(error) {
                if (!settled) {
                    settled = true;
                    reject(error);
                }
            }
            var result;
            try {
                result = mermaid.render(id, code, ok, container);
            } catch (error) {
                fail(error);
                return;
            }
            if (result && typeof result.then === 'function') {
                result.then(ok, fail);
            } else if (typeof result === 'string') {
                ok(result);
            }
        });
    }

    function removeMermaidTempNodes(id) {
        try {
            if (typeof document === 'undefined' || !document.getElementById) {
                return;
            }
            var ids = ['d' + id, 'i' + id];
            for (var i = 0; i < ids.length; i++) {
                var node = document.getElementById(ids[i]);
                if (node && node.parentNode) {
                    node.parentNode.removeChild(node);
                }
            }
        } catch (e) {}
    }

    function isRenderedMermaid(el) {
        if (!el) {
            return true;
        }
        if (hasClass(el, 'wiz-gfm-mermaid-rendered')) {
            return true;
        }
        try {
            if (el.querySelector && el.querySelector('svg')) {
                return true;
            }
        } catch (e) {}
        return false;
    }

    function collectMermaidBlocks(root) {
        var nodes = [];
        if (!root) {
            return nodes;
        }
        try {
            if (root.querySelectorAll) {
                var list = root.querySelectorAll(MERMAID_SELECTOR);
                for (var i = 0; i < list.length; i++) {
                    if (!isRenderedMermaid(list[i])) {
                        nodes.push(list[i]);
                    }
                }
            } else if (root.nodeType === 1 && hasClass(root, 'wiz-gfm-mermaid') &&
                !isRenderedMermaid(root)) {
                nodes.push(root);
            }
        } catch (e) {}
        return nodes;
    }

    function renderMermaid(root) {
        if (!root && typeof document !== 'undefined') {
            root = document.body || document.documentElement || document;
        }
        var elements = collectMermaidBlocks(root);
        if (!elements.length) {
            return Promise.resolve(0);
        }
        var seq = ++state.mermaidSeq;
        var items = [];
        for (var i = 0; i < elements.length; i++) {
            items.push({el: elements[i], code: elements[i].textContent || ''});
        }
        return loadMermaid().then(function (mermaid) {
            ensureMermaidConfigured(mermaid);
            var index = 0;
            function next() {
                if (index >= items.length) {
                    return items.length;
                }
                var item = items[index];
                var id = 'wizGfmMermaid' + seq + 'n' + index;
                index++;
                var pending;
                try {
                    pending = invokeMermaidRender(mermaid, id, item.code, item.el);
                } catch (err) {
                    pending = Promise.reject(err);
                }
                function handleFailure() {
                    removeMermaidTempNodes(id);
                    // Keep the original source visible and mark the block.
                    item.el.textContent = item.code;
                    addClass(item.el, 'wiz-gfm-mermaid-error');
                    return next();
                }
                return Promise.resolve(pending).then(function (result) {
                    try {
                        removeMermaidTempNodes(id);
                        var svg = typeof result === 'string' ? result : (result && result.svg);
                        if (!svg) {
                            throw new Error('WizGfmRender: Mermaid returned empty SVG');
                        }
                        item.el.innerHTML = svg;
                        addClass(item.el, 'wiz-gfm-mermaid-rendered');
                    } catch (err) {
                        return handleFailure();
                    }
                    return next();
                }, handleFailure);
            }
            return next();
        }).catch(function () {
            // Loading or initialization failed: keep every source block visible.
            for (var j = 0; j < items.length; j++) {
                items[j].el.textContent = items[j].code;
                addClass(items[j].el, 'wiz-gfm-mermaid-error');
            }
            return 0;
        });
    }

    window.WizGfmRender = {
        version: VERSION,
        isEnabled: isEnabled,
        renderMarkdown: renderMarkdown,
        renderMermaid: renderMermaid
    };
})();
