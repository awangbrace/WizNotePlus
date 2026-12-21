#!/usr/bin/env node
/*
 * Reading-mode E2E test for the GFM compatibility switch.
 *
 * Uses the workspace playwright-core (tools/gfm/node_modules) and headless
 * system Chrome (channel:'chrome', falling back to a probed Chrome path).
 * Each fixture is rendered through tools/gfm/e2e/harness.html in both modes:
 *   gfm=1  GFM mode: CommonMark + GFM rendering then legacy post-processing.
 *   gfm=0  Legacy mode: old markdown-js pipeline, GFM glue must not be called.
 *
 * Run from the repository root:
 *   node tools/gfm/e2e/reading-harness.test.mjs
 */
import { createRequire } from 'node:module';
import { fileURLToPath, pathToFileURL } from 'node:url';
import path from 'node:path';
import fs from 'node:fs';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');

const here = path.dirname(fileURLToPath(import.meta.url));
const harnessUrl = pathToFileURL(path.join(here, 'harness.html')).href;

const FIXTURES = [
    'gfm-table',
    'gfm-tasklist',
    'gfm-strike-autolink',
    'tagfilter-xss',
    'math',
    'mermaid',
    'flow-sequence',
    'code-highlight',
    'toc',
    'frontmatter',
    'images-links',
    'legacy-mixed'
];

const CHROME_FALLBACKS = [
    '/usr/bin/google-chrome',
    '/opt/google/chrome/chrome',
    '/usr/bin/chromium',
    '/usr/bin/chromium-browser'
];

let passed = 0;
let failed = 0;
let scope = '';

function assert(label, condition, detail) {
    if (condition) {
        passed++;
        console.log(`PASS [${scope}] ${label}${detail ? ' (' + detail + ')' : ''}`);
    } else {
        failed++;
        console.log(`FAIL [${scope}] ${label}${detail ? ' (' + detail + ')' : ''}`);
    }
}

async function launchBrowser() {
    const args = ['--allow-file-access-from-files'];
    try {
        return await chromium.launch({ channel: 'chrome', headless: true, args });
    } catch (err) {
        for (const executablePath of CHROME_FALLBACKS) {
            if (fs.existsSync(executablePath)) {
                try {
                    return await chromium.launch({ executablePath, headless: true, args });
                } catch (fallbackErr) {
                    // try the next candidate
                }
            }
        }
        throw err;
    }
}

function harnessUrlFor(fixture, gfm) {
    return `${harnessUrl}?fixture=${encodeURIComponent(fixture)}&gfm=${gfm ? '1' : '0'}`;
}

async function waitFor(page, fn, timeout = 20000) {
    try {
        await page.waitForFunction(fn, null, { timeout });
        return true;
    } catch (err) {
        return false;
    }
}

const SNAPSHOT = () => {
    const b = document.body;
    const qsa = (s) => Array.from(b.querySelectorAll(s));
    const count = (s) => b.querySelectorAll(s).length;
    const text = b.innerText;
    const html = b.innerHTML;
    return {
        text,
        html,
        xss: window.__xss,
        harness: window.__harness,
        counts: {
            table: count('table'),
            th: count('th'),
            td: count('td'),
            thAlignLeft: count('th[align="left"]'),
            thAlignCenter: count('th[align="center"]'),
            thAlignRight: count('th[align="right"]'),
            checkboxes: count('input[type="checkbox"]'),
            checkboxesDisabled: count('input[type="checkbox"][disabled]'),
            checkboxesChecked: count('input[type="checkbox"][checked]'),
            del: count('del'),
            delStrong: count('del strong'),
            strong: count('strong'),
            em: count('em'),
            code: count('code'),
            blockquote: count('blockquote'),
            ul: count('ul'),
            li: count('li'),
            scripts: count('script'),
            iframes: count('iframe'),
            titles: count('title'),
            textareas: count('textarea'),
            plaintexts: count('plaintext'),
            imgs: count('img'),
            imgsWithOnerror: qsa('img').filter((i) => i.hasAttribute('onerror')).length,
            jsHrefLinks: qsa('a').filter((a) =>
                /^\s*javascript:/i.test(a.getAttribute('href') || '')).length,
            httpAutolinks: qsa('a').filter((a) =>
                /^https?:/i.test(a.getAttribute('href') || '')).length,
            mathRendered: count('.MathJax_SVG, span.MathJax, mjx-container'),
            mathPreview: count('.MathJax_Preview'),
            mathResidue: text.includes('@@WIZMATH') || html.includes('@@WIZMATH'),
            mermaidBlocks: count('pre.wiz-gfm-mermaid'),
            mermaidSvg: count('pre.wiz-gfm-mermaid svg'),
            mermaidRenderedClass: count('pre.wiz-gfm-mermaid.wiz-gfm-mermaid-rendered'),
            mermaidErrors: count('.wiz-gfm-mermaid-error'),
            flowSvgs: count('[id^="wiz-flow-"] svg'),
            sequenceSvgs: count('[id^="wiz-sequence-"] svg'),
            prettySpans: count('pre.prettyprint span'),
            cmTokens: count('.CodeMirror span[class*="cm-"]'),
            cmKeyword: count('span.cm-keyword'),
            cmString: count('span.cm-string'),
            cmNumber: count('span.cm-number'),
            cmOperator: count('span.cm-operator'),
            wizCodeContainers: count('.wiz-code-container'),
            tocLinks: count('.wiz_toc_layer a.wiz_toc'),
            tocLinkTexts: qsa('.wiz_toc_layer a.wiz_toc').map((a) => a.textContent.trim()),
            tocHrefs: qsa('.wiz_toc_layer a.wiz_toc').map((a) => a.getAttribute('href')),
            tocHeadingIds: qsa('h1,h2,h3').map((h) => h.id),
            tocPlaceholderDisplays: qsa('a[href="#wizToc"]').map((a) => getComputedStyle(a).display),
            h1Count: count('h1'),
            h1Texts: qsa('h1').map((h) => h.textContent.trim()),
            linkHrefs: qsa('a').map((a) => a.getAttribute('href')),
            imgSrcs: qsa('img').map((i) => i.getAttribute('src') || ''),
            legacyBox: count('.legacy-box'),
            gfmMermaidAny: count('.wiz-gfm-mermaid, pre.wiz-gfm-mermaid, .wiz-gfm-mermaid-error')
        }
    };
};

async function renderFixture(browser, fixture, gfm) {
    const page = await browser.newPage();
    const consoleErrors = [];
    const pageErrors = [];
    const dialogs = [];
    page.on('console', (msg) => {
        if (msg.type() === 'error') {
            consoleErrors.push(msg.text());
        }
    });
    page.on('pageerror', (err) => pageErrors.push(String(err && err.stack || err)));
    page.on('dialog', async (dialog) => {
        dialogs.push(`${dialog.type()}: ${dialog.message()}`);
        await dialog.dismiss().catch(() => {});
    });

    let navError = null;
    try {
        await page.goto(harnessUrlFor(fixture, gfm), { waitUntil: 'load', timeout: 30000 });
    } catch (err) {
        navError = String(err && err.message || err);
    }

    let harnessReady = false;
    if (!navError) {
        harnessReady = await waitFor(page,
            () => !!window.__harness && (window.__harness.done || !!window.__harness.error),
            30000);
    }

    // Async post-processing that is not covered by the render callback.
    // MathJax runs in both modes; mermaid/code-highlight decorations are
    // GFM-only. Keep the mode condition inside each fixture branch so math
    // gfm=0 never snapshots before its 5 formulas settle.
    if (harnessReady) {
        if (fixture === 'math') {
            await waitFor(page, () => document.body.querySelectorAll('.MathJax_SVG, span.MathJax, mjx-container').length >= 5, 30000);
        } else if (gfm && fixture === 'mermaid') {
            await waitFor(page, () => document.body.querySelectorAll('pre.wiz-gfm-mermaid svg').length >= 1, 30000);
        } else if (gfm && fixture === 'code-highlight') {
            await waitFor(page, () =>
                document.body.querySelectorAll('pre.prettyprint span').length > 0 ||
                document.body.querySelectorAll('.CodeMirror span[class*="cm-"]').length > 0, 10000);
        }
    }

    let snapshot = null;
    if (!navError) {
        try {
            snapshot = await page.evaluate(SNAPSHOT);
        } catch (err) {
            pageErrors.push('snapshot failed: ' + String(err && err.message || err));
        }
    }
    await page.close();

    return { navError, harnessReady, snapshot, consoleErrors, pageErrors, dialogs };
}

function checkGfm1(fixture, snap) {
    const c = snap.counts;
    switch (fixture) {
        case 'gfm-table':
            assert('table/th/td exist', c.table >= 1 && c.th >= 3 && c.td >= 6,
                `table=${c.table} th=${c.th} td=${c.td}`);
            assert('column alignment present',
                c.thAlignLeft >= 1 && c.thAlignCenter >= 1 && c.thAlignRight >= 1,
                `left=${c.thAlignLeft} center=${c.thAlignCenter} right=${c.thAlignRight}`);
            assert('post-table paragraph rendered', snap.text.includes('Paragraph after table.'));
            break;
        case 'gfm-tasklist':
            assert('task list checkboxes are disabled',
                c.checkboxes === 4 && c.checkboxesDisabled === 4,
                `checkboxes=${c.checkboxes} disabled=${c.checkboxesDisabled}`);
            assert('checked and unchecked states present',
                c.checkboxesChecked === 3,
                `checked=${c.checkboxesChecked}`);
            assert('task item text rendered',
                snap.text.includes('done item') && snap.text.includes('open item') &&
                snap.text.includes('nested done'));
            break;
        case 'gfm-strike-autolink':
            assert('strikethrough renders <del> (double and single tilde)', c.del >= 3,
                `del=${c.del} delStrong=${c.delStrong}`);
            assert('no literal tilde markers left in text',
                !snap.text.includes('~~') && !snap.text.includes('~single'));
            assert('bare URL/ www / email autolinks',
                snap.counts.httpAutolinks === 3 &&
                snap.counts.linkHrefs.includes('https://example.com/path') &&
                snap.counts.linkHrefs.includes('http://www.example.com/docs') &&
                snap.counts.linkHrefs.includes('mailto:user@example.com'),
                `http=${snap.counts.httpAutolinks} hrefs=${JSON.stringify(snap.counts.linkHrefs)}`);
            assert('normal markdown link preserved',
                snap.counts.linkHrefs.includes('https://example.org/page'));
            break;
        case 'tagfilter-xss':
            assert('script/iframe are not DOM elements',
                c.scripts === 0 && c.iframes === 0,
                `scripts=${c.scripts} iframes=${c.iframes}`);
            assert('window.__xss is not set', snap.xss === undefined || snap.xss === null,
                `window.__xss=${JSON.stringify(snap.xss)}`);
            assert('img has no onerror attribute',
                c.imgs >= 1 && c.imgsWithOnerror === 0,
                `imgs=${c.imgs} withOnerror=${c.imgsWithOnerror}`);
            assert('no javascript: links', c.jsHrefLinks === 0,
                `jsHrefLinks=${c.jsHrefLinks}`);
            assert('tagfilter blocks title/textarea/plaintext',
                c.titles === 0 && c.textareas === 0 && c.plaintexts === 0,
                `title=${c.titles} textarea=${c.textareas} plaintext=${c.plaintexts}`);
            assert('allowed raw <strong> survives',
                c.strong >= 1 && snap.text.includes('allowed strong'));
            break;
        case 'math':
            assert('MathJax rendered one block per formula (5)',
                c.mathRendered === 5,
                `rendered=${c.mathRendered} preview=${c.mathPreview}`);
            assert('no @@WIZMATH marker residue', !c.mathResidue);
            assert('inline and aligned formulas present',
                snap.text.includes('Inline math') && snap.text.includes('Aligned environment'));
            break;
        case 'mermaid':
            assert('mermaid block rendered to svg',
                c.mermaidBlocks === 1 && c.mermaidSvg >= 1,
                `blocks=${c.mermaidBlocks} svg=${c.mermaidSvg}`);
            assert('no wiz-gfm-mermaid-error', c.mermaidErrors === 0,
                `errors=${c.mermaidErrors}`);
            assert('rendered marker class set', c.mermaidRenderedClass === 1);
            break;
        case 'flow-sequence':
            assert('flow diagram svg generated', c.flowSvgs >= 1,
                `flowSvgs=${c.flowSvgs}`);
            assert('sequence diagram svg generated', c.sequenceSvgs >= 1,
                `sequenceSvgs=${c.sequenceSvgs}`);
            break;
        case 'code-highlight':
            // WizNote reading mode post-processes GFM prettyprint pre blocks
            // through its CodeMirror plugin, so syntax tokens show up either as
            // prettify spans (pre.prettyprint span) or CodeMirror cm-* spans.
            assert('code block produces highlight spans',
                c.prettySpans > 0 || c.cmTokens > 0,
                `prettySpans=${c.prettySpans} cmTokens=${c.cmTokens}`);
            assert('syntax token categories highlighted',
                c.cmKeyword >= 1 && c.cmString >= 1 && c.cmNumber >= 1 && c.cmOperator >= 1,
                `kw=${c.cmKeyword} str=${c.cmString} num=${c.cmNumber} op=${c.cmOperator}`);
            assert('inline code preserved',
                c.code >= 1 && snap.text.includes('const x = 1;'),
                `code=${c.code}`);
            break;
        case 'toc':
            assert('[toc] produces three TOC links',
                c.tocLinks === 3,
                `tocLinks=${c.tocLinks}`);
            assert('TOC link labels match headings',
                JSON.stringify(c.tocLinkTexts) ===
                JSON.stringify(['Heading One', 'Heading Two', 'Heading Three']),
                JSON.stringify(c.tocLinkTexts));
            assert('heading ids and TOC hrefs are wired',
                c.tocHeadingIds.length === 3 &&
                c.tocHeadingIds.every((id) => /^wiz-toc-/.test(id)) &&
                c.tocHrefs.every((href, i) => href === '#' + c.tocHeadingIds[i]),
                `ids=${JSON.stringify(c.tocHeadingIds)} hrefs=${JSON.stringify(c.tocHrefs)}`);
            assert('[toc] placeholder link hidden',
                c.tocPlaceholderDisplays.length >= 1 &&
                c.tocPlaceholderDisplays.every((d) => d === 'none'),
                JSON.stringify(c.tocPlaceholderDisplays));
            break;
        case 'frontmatter':
            // The desktop reader does not strip YAML frontmatter in either
            // mode; frontmatter may render as <hr>/setext heading. Per team
            // decision, only require a clean completed render of the body.
            assert('frontmatter fixture rendered completed without error',
                snap.harness && snap.harness.done && !snap.harness.error);
            assert('body heading and paragraph rendered',
                c.h1Texts.some((t) => t.includes('Body Heading')) &&
                snap.text.includes('Paragraph after frontmatter.'));
            break;
        case 'images-links':
            assert('image preserved',
                c.imgs === 1 && c.imgSrcs[0].startsWith('data:image/gif;base64,'),
                `imgs=${c.imgs}`);
            assert('inline/reference/angle links preserved',
                c.linkHrefs.includes('https://example.com/page') &&
                c.linkHrefs.includes('https://example.org/ref') &&
                c.linkHrefs.includes('https://example.net/angle'),
                JSON.stringify(c.linkHrefs));
            break;
        case 'legacy-mixed':
            assert('table/task list/strikethrough/blockquote/code all render',
                c.table >= 1 && c.checkboxes === 2 && c.del >= 1 &&
                c.blockquote >= 1 && c.code >= 1 && c.strong >= 1 && c.em >= 1,
                `table=${c.table} checkboxes=${c.checkboxes} del=${c.del} code=${c.code}`);
            assert('raw HTML block preserved', c.legacyBox === 1);
            assert('bare URL autolinked in legacy-mixed',
                c.linkHrefs.includes('https://example.com/auto') &&
                c.linkHrefs.includes('http://www.example.com/site'),
                JSON.stringify(c.linkHrefs));
            break;
        default:
            assert('fixture handled', false, 'no assertions defined');
    }
}

function checkGfm0(fixture, snap) {
    const c = snap.counts;
    assert('legacy render completed with content',
        !!snap.harness && snap.harness.done && snap.harness.callbackCount === 1 &&
        snap.harness.rendered === true,
        `done=${snap.harness && snap.harness.done} cb=${snap.harness && snap.harness.callbackCount}`);
    assert('no WizGfmRender calls in legacy mode',
        snap.harness && snap.harness.gfmCalls &&
        snap.harness.gfmCalls.renderMarkdown === 0 &&
        snap.harness.gfmCalls.renderMermaid === 0,
        JSON.stringify(snap.harness && snap.harness.gfmCalls));
    assert('no wiz-gfm-mermaid elements in legacy mode',
        c.gfmMermaidAny === 0,
        `count=${c.gfmMermaidAny}`);
    assert('legacy output has heading and text',
        c.h1Count >= 1 && snap.text.trim().length > 0);
    if (fixture === 'flow-sequence') {
        assert('legacy flow and sequence diagrams still render svg',
            c.flowSvgs >= 1 && c.sequenceSvgs >= 1,
            `flow=${c.flowSvgs} seq=${c.sequenceSvgs}`);
    }
    if (fixture === 'toc') {
        assert('legacy [toc] still produces 3 links', c.tocLinks === 3);
    }
    if (fixture === 'gfm-table') {
        assert('legacy table still renders', c.table >= 1 && c.td >= 6);
    }
    if (fixture === 'math') {
        assert('legacy MathJax still renders 5 formulas',
            c.mathRendered === 5 && !c.mathResidue,
            `rendered=${c.mathRendered} residue=${c.mathResidue}`);
    }
}

async function run() {
    const browser = await launchBrowser();
    try {
        for (const gfm of [1, 0]) {
            for (const fixture of FIXTURES) {
                scope = `gfm=${gfm} ${fixture}`;
                assert('fixture file exists',
                    fs.existsSync(path.join(here, 'fixtures', `${fixture}.md`)));

                const result = await renderFixture(browser, fixture, gfm);
                assert('harness page loaded and completed',
                    !result.navError && result.harnessReady && !!result.snapshot,
                    result.navError || (result.snapshot && result.snapshot.harness &&
                        result.snapshot.harness.error) || '');
                assert('no console errors',
                    result.consoleErrors.length === 0,
                    result.consoleErrors.join(' | '));
                assert('no page errors',
                    result.pageErrors.length === 0,
                    result.pageErrors.join(' | '));
                assert('no alert/confirm dialogs',
                    result.dialogs.length === 0,
                    result.dialogs.join(' | '));
                if (!result.snapshot || !result.snapshot.harness) {
                    assert('snapshot includes harness state', false,
                        result.snapshot ? 'window.__harness snapshot missing'
                            : 'snapshot missing');
                    continue;
                }
                const snap = result.snapshot;
                assert('harness reported no error',
                    !snap.harness.error,
                    snap.harness.error || '');
                if (gfm) {
                    const gfmCalls = snap.harness.gfmCalls;
                    assert('GFM branch invoked WizGfmRender',
                        !!(gfmCalls && gfmCalls.renderMarkdown === 1 &&
                            gfmCalls.renderMermaid >= 1),
                        JSON.stringify(gfmCalls || null));
                    checkGfm1(fixture, snap);
                } else {
                    checkGfm0(fixture, snap);
                }
            }
        }
    } finally {
        await browser.close();
    }
    console.log(`\nRESULT: ${passed} passed, ${failed} failed`);
    if (failed > 0) {
        process.exitCode = 1;
    }
}

run().catch((err) => {
    console.error('FATAL:', err && err.stack || err);
    process.exitCode = 1;
});
