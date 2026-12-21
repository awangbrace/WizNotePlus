/*
 * Reading-mode harness driver.
 *
 * Loads a Markdown fixture, stores it in the DOM exactly like the desktop
 * importer stores a Markdown note body (WizFileImporter::loadMarkdownFileToHtml:
 * one <div> per non-empty source line, <br/> per blank line, spaces encoded as
 * &nbsp; as in markdownLineToHtml), then runs the same reading-mode JavaScript
 * sequence as WizDocumentWebView::onEditorLoadFinished:
 *
 *   window.__wizMarkdownEditing = false;
 *   window.__wizGfmMode = <gfm 0|1>;
 *   await WizEditorInit(editorPath, 'zh-cn', userGUID, userAlias, false, 'markdown', false);
 *   WizEditor.off();
 *
 * Exposes window.__harness for the Playwright test:
 *   { fixture, gfm, basePath, initialized, rendered, done, callbackCount,
 *     gfmCalls: { renderMarkdown, renderMermaid }, error }
 */
(function () {
    'use strict';

    var params = new URLSearchParams(window.location.search);
    var fixtureName = (params.get('fixture') || 'gfm-table').replace(/\.md$/i, '');
    var gfm = params.get('gfm') === '1';

    var harness = window.__harness = {
        fixture: fixtureName,
        gfm: gfm,
        basePath: null,
        qtStub: !!window.__harnessQtStub,
        initialized: false,
        rendered: false,
        done: false,
        callbackCount: 0,
        gfmCalls: { renderMarkdown: 0, renderMermaid: 0 },
        error: null
    };

    function fail(err) {
        harness.error = String((err && err.stack) || err);
        try {
            console.error('HARNESS_ERROR ' + harness.error);
        } catch (e) {}
    }

    // Spy on window.WizGfmRender so gfm=0 can prove the GFM branch is never
    // called. The patched bundle looks window.WizGfmRender up dynamically at
    // render time, so wrapping the methods here is sufficient.
    function installGfmSpy() {
        var api = window.WizGfmRender;
        if (!api) {
            return;
        }
        ['renderMarkdown', 'renderMermaid'].forEach(function (name) {
            var original = api[name];
            if (typeof original === 'function') {
                api[name] = function () {
                    harness.gfmCalls[name]++;
                    return original.apply(this, arguments);
                };
            }
        });
    }

    function escapeHtml(text) {
        return text
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;');
    }

    // WizFileImporter.cpp markdownLineToHtml()
    function markdownLineToHtml(line) {
        var text = line.replace(/\t/g, '    ');
        text = escapeHtml(text);
        text = text.replace(/  /g, '&nbsp; ').replace(/  /g, '&nbsp; ');
        if (text.charAt(0) === ' ') {
            text = '&nbsp;' + text.slice(1);
        }
        return text;
    }

    // WizFileImporter.cpp loadMarkdownFileToHtml() body loop (without the
    // image-copy rewrite, which only changes asset paths in index_files/).
    function markdownToNoteBody(markdown) {
        var md = markdown.replace(/^\uFEFF/, '').replace(/\r\n/g, '\n').replace(/\r/g, '\n');
        var lines = md.split('\n');
        var body = '';
        for (var i = 0; i < lines.length; ) {
            if (lines[i] !== '') {
                body += '<div>' + markdownLineToHtml(lines[i]) + '</div>';
                i++;
            } else {
                var blankStart = i;
                while (i < lines.length && lines[i] === '') {
                    i++;
                }
                var blankCount = i - blankStart;
                for (var j = 0; j < blankCount; j++) {
                    body += '<br/>';
                }
            }
        }
        return body;
    }

    function loadFixture(name) {
        var xhr = new XMLHttpRequest();
        xhr.open('GET', 'fixtures/' + encodeURIComponent(name) + '.md', false);
        xhr.send(null);
        if (!xhr.responseText) {
            throw new Error('harness: failed to load fixture ' + name +
                ' (status ' + xhr.status + ')');
        }
        return xhr.responseText;
    }

    try {
        installGfmSpy();

        var markdown = loadFixture(fixtureName);
        document.body.innerHTML = markdownToNoteBody(markdown);

        window.__wizMarkdownEditing = false;
        window.__wizGfmMode = gfm;

        harness.basePath = new URL('../../../share/files/wizeditor/', window.location.href).href;

        (async function () {
            await WizEditorInit(
                harness.basePath,
                'zh-cn',
                '00000000-0000-0000-0000-000000000000',
                'harness',
                false,
                'markdown',
                false
            );
            harness.initialized = true;
            WizEditor.off(null, function () {
                harness.callbackCount++;
                harness.rendered = true;
                harness.done = true;
            });
        })().catch(fail);
    } catch (err) {
        fail(err);
    }
})();
