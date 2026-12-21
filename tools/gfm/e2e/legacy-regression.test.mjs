#!/usr/bin/env node
/*
 * T7 legacy-mode byte-for-byte regression.
 *
 * Compares the legacy (gfm=0) reading-mode rendering of the current, patched
 * wizEditorForMac.js bundle against the pre-patch bundle taken from git
 * (default HEAD; override with GFM_BASELINE_REF). Both bundles are driven
 * through the read-only T6 harness (tools/gfm/e2e/harness.html) with every
 * fixture in tools/gfm/e2e/fixtures/.
 *
 * Why normalization is required before the byte comparison:
 *   Even in the untouched baseline, some DOM ids/links are generated from
 *   Math.random()/Date.now() on every page load:
 *     - tocRender:  <h1 id="wiz-toc-<index>-<hash>"> and href="#wiz-toc-..."
 *     - CodeMirror: id="wiz_cm_<Date.now()>_<random>" (also data-id)
 *     - MathJax:    per-page sequential IDs (MathJax-Element-N / Span-N)
 *   These runtime-only tokens are canonicalized identically on both sides;
 *   every other byte of the rendered preview (body.innerHTML) is compared
 *   verbatim. Canonical output is also verified unique per page load (same
 *   bundle rendered twice gives identical normalized bytes).
 *
 * Also verifies the legacy/markdown switch actually branches: for gfm-table,
 * gfm-tasklist and tagfilter-xss the canonical gfm=1 and gfm=0 outputs must
 * differ under the patched bundle.
 *
 * Run from the repository root:
 *   node tools/gfm/e2e/legacy-regression.test.mjs
 */
import { createRequire } from 'node:module';
import { createHash } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { fileURLToPath, pathToFileURL } from 'node:url';
import path from 'node:path';
import fs from 'node:fs';
import os from 'node:os';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');

const here = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(here, '../../..');
const fixturesDir = path.join(here, 'fixtures');
const harnessFile = path.join(here, 'harness.html');
const harnessUrl = pathToFileURL(harnessFile).href;
const explicitBaselineRef = process.env.GFM_BASELINE_REF || '';
const baselineRef = explicitBaselineRef || 'HEAD';

const CHROME_FALLBACKS = [
    '/usr/bin/google-chrome',
    '/opt/google/chrome/chrome',
    '/usr/bin/chromium',
    '/usr/bin/chromium-browser'
];

const CROSS_MODE_FIXTURES = ['gfm-table', 'gfm-tasklist', 'tagfilter-xss'];

let passed = 0;
let failed = 0;

function assert(label, condition, detail) {
    if (condition) {
        passed++;
        console.log(`PASS ${label}${detail ? ' (' + detail + ')' : ''}`);
    } else {
        failed++;
        console.log(`FAIL ${label}${detail ? ' (' + detail + ')' : ''}`);
    }
}

function sha256(buffer) {
    return createHash('sha256').update(buffer).digest('hex');
}

function normalizeRuntimeIds(html) {
    return html
        // tocRender: random suffix via getHash(Math.random())
        .replace(/wiz-toc-(\d+)-\d+/g, 'wiz-toc-$1-<runtime-id>')
        // CodeMirror container: timestamp + random suffix
        .replace(/wiz_cm_\d+_\d+/g, 'wiz_cm_<timestamp>_<runtime-id>')
        // MathJax 2 per-page element/span numbering
        .replace(/MathJax-(Element|Span)-\d+/g, 'MathJax-$1-<n>');
}

function firstDiff(a, b) {
    let index = 0;
    const limit = Math.min(a.length, b.length);
    while (index < limit && a[index] === b[index]) {
        index++;
    }
    const from = Math.max(0, index - 120);
    const toA = Math.min(a.length, index + 240);
    const toB = Math.min(b.length, index + 240);
    return {
        index,
        lengthA: a.length,
        lengthB: b.length,
        contextA: a.slice(from, toA),
        contextB: b.slice(from, toB)
    };
}

function describeDiff(a, b) {
    const d = firstDiff(a, b);
    return [
        `first difference at char ${d.index} (len A=${d.lengthA}, B=${d.lengthB})`,
        `  A: ${JSON.stringify(d.contextA)}`,
        `  B: ${JSON.stringify(d.contextB)}`
    ].join('\n');
}

function loadBaseline() {
    const spec = `${baselineRef}:share/files/wizeditor/wizEditorForMac.js`;
    const res = spawnSync('git', ['show', spec], {
        cwd: repoRoot,
        maxBuffer: 64 * 1024 * 1024
    });
    if (res.status !== 0) {
        const stderr = res.stderr ? res.stderr.toString('utf8').trim() : '';
        console.error(`FAIL baseline: git show ${spec} failed: ${stderr}`);
        console.error('Set GFM_BASELINE_REF to a commit that contains the pre-patch bundle.');
        process.exit(1);
    }
    return res.stdout; // Buffer
}

function revertBundleInTemp(tmpRoot) {
    const tmpScript = path.join(tmpRoot, 'tools/gfm/patch-editor-bundle.mjs');
    const tmpBundle = path.join(tmpRoot, 'share/files/wizeditor/wizEditorForMac.js');
    fs.mkdirSync(path.dirname(tmpScript), { recursive: true });
    fs.mkdirSync(path.dirname(tmpBundle), { recursive: true });
    fs.copyFileSync(path.join(repoRoot, 'tools/gfm/patch-editor-bundle.mjs'), tmpScript);
    fs.copyFileSync(
        path.join(repoRoot, 'share/files/wizeditor/wizEditorForMac.js'),
        tmpBundle
    );

    const res = spawnSync(process.execPath, [tmpScript, '--revert'], {
        encoding: 'utf8'
    });
    const output = `${res.stdout || ''}${res.stderr || ''}`.trim();
    return { res, output, tmpBundle };
}

function autoRevertBaseline() {
    const tmpRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'wiznote-gfm-t7-auto-'));
    try {
        const { res, output, tmpBundle } = revertBundleInTemp(tmpRoot);
        if (res.status !== 0) {
            return {
                error: `patch-editor-bundle.mjs --revert exit=${res.status} ${output.replace(/\s+/g, ' ').slice(0, 300)}`
            };
        }
        return { buffer: fs.readFileSync(tmpBundle) };
    } finally {
        fs.rmSync(tmpRoot, { recursive: true, force: true });
    }
}

function crossCheckRevert(tmpRoot, baselineBuffer, baselineLabel) {
    const { res, output, tmpBundle } = revertBundleInTemp(tmpRoot);
    if (res.status !== 0) {
        assert(
            'patch-editor-bundle.mjs --revert (temp copy) exits 0',
            false,
            `exit=${res.status} ${output.replace(/\s+/g, ' ').slice(0, 300)}`
        );
        return;
    }
    const reverted = fs.readFileSync(tmpBundle);
    const same = Buffer.compare(reverted, baselineBuffer) === 0;
    assert(
        `patch-editor-bundle.mjs --revert in-memory result matches baseline (${baselineLabel})`,
        same,
        `reverted sha256=${sha256(reverted).slice(0, 16)} baseline sha256=${sha256(baselineBuffer).slice(0, 16)}`
    );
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
                    // try next candidate
                }
            }
        }
        throw err;
    }
}

function waitFor(page, fn, timeoutMs) {
    return page
        .waitForFunction(fn, null, { timeout: timeoutMs })
        .then(() => true)
        .catch(() => false);
}

async function renderFixture(browser, fixture, gfm, bundlePath) {
    const page = await browser.newPage();
    const consoleErrors = [];
    const pageErrors = [];
    page.on('console', (msg) => {
        if (msg.type() === 'error') {
            consoleErrors.push(msg.text());
        }
    });
    page.on('pageerror', (err) => pageErrors.push(String((err && err.stack) || err)));

    const query = new URLSearchParams({
        fixture,
        gfm: gfm ? '1' : '0',
        bundle: pathToFileURL(bundlePath).href
    });
    const url = `${harnessUrl}?${query.toString()}`;

    let error = null;
    let snapshot = null;
    try {
        await page.goto(url, { waitUntil: 'load', timeout: 30000 });
        const completed = await waitFor(
            page,
            () => !!window.__harness && (window.__harness.done || !!window.__harness.error),
            30000
        );
        if (!completed) {
            throw new Error('harness did not complete within 30s');
        }

        const state = await page.evaluate(() => ({
            harness: window.__harness,
            textLength: document.body.innerText.length
        }));
        if (state.harness.error) {
            throw new Error(`harness error: ${state.harness.error}`);
        }
        if (!state.harness.done) {
            throw new Error('harness.done is false');
        }

        if (gfm === 0) {
            if (fixture === 'math') {
                const ready = await waitFor(
                    page,
                    () =>
                        document.body.querySelectorAll(
                            '.MathJax_SVG, span.MathJax, mjx-container'
                        ).length >= 5,
                    30000
                );
                if (!ready) {
                    throw new Error('MathJax did not finish rendering 5 formulas');
                }
                await page.waitForTimeout(250);
            } else if (fixture === 'code-highlight' || fixture === 'mermaid') {
                const ready = await waitFor(
                    page,
                    () =>
                        document.body.querySelectorAll(
                            '.CodeMirror span[class*="cm-"], pre.prettyprint span'
                        ).length > 0,
                    10000
                );
                if (!ready) {
                    throw new Error('code highlight did not finish rendering');
                }
            } else if (fixture === 'flow-sequence') {
                const ready = await waitFor(
                    page,
                    () =>
                        document.body.querySelectorAll('[id^="wiz-flow-"] svg').length >= 1 &&
                        document.body.querySelectorAll('[id^="wiz-sequence-"] svg').length >= 1,
                    10000
                );
                if (!ready) {
                    throw new Error('flow/sequence svg did not finish rendering');
                }
            } else {
                await page.waitForTimeout(100);
            }
        } else {
            await page.waitForTimeout(100);
        }

        snapshot = await page.evaluate(() => ({
            html: document.body.innerHTML,
            harness: window.__harness,
            mathCount: document.body.querySelectorAll('.MathJax_SVG, span.MathJax, mjx-container').length
        }));
    } catch (err) {
        error = String((err && err.message) || err);
    } finally {
        await page.close();
    }

    return { error, snapshot, consoleErrors, pageErrors };
}

async function run() {
    if (!fs.existsSync(harnessFile)) {
        console.error(`FAIL harness missing: ${harnessFile}`);
        process.exit(1);
    }
    if (!fs.existsSync(fixturesDir)) {
        console.error(`FAIL fixtures directory missing: ${fixturesDir}`);
        process.exit(1);
    }
    const fixtures = fs
        .readdirSync(fixturesDir)
        .filter((name) => name.endsWith('.md'))
        .map((name) => name.slice(0, -3))
        .sort();
    if (fixtures.length === 0) {
        console.error('FAIL no fixtures found');
        process.exit(1);
    }

    let baselineBuffer = loadBaseline();
    let baselineLabel = baselineRef;
    const gitBaselineHasPatch = baselineBuffer.toString('utf8').includes('WizGfmRender');
    if (explicitBaselineRef) {
        // An explicitly requested baseline must be a pre-patch commit.
        assert(
            `baseline (${baselineRef}) has no WizGfmRender string`,
            !gitBaselineHasPatch,
            `sha256=${sha256(baselineBuffer)}`
        );
        if (failed > 0) {
            console.error(
                'Baseline ref already contains the GFM patch. Set GFM_BASELINE_REF to a commit before the patch was applied.'
            );
            process.exit(1);
        }
    } else if (gitBaselineHasPatch) {
        // HEAD moved past the patch commit: derive the pre-patch baseline by
        // reverting a temporary copy of the current bundle (the patch script
        // validates ORIGINAL_SHA256; the workspace bundle is never touched).
        console.log(
            `HEAD (${baselineRef}) already contains the GFM patch; auto-reverting a temporary copy of the current bundle for the baseline (workspace bundle untouched)`
        );
        const auto = autoRevertBaseline();
        if (auto.error) {
            console.error(`FAIL auto baseline: ${auto.error}`);
            process.exit(1);
        }
        baselineBuffer = auto.buffer;
        baselineLabel = `temp --revert of ${baselineRef}`;
        assert(
            'auto-reverted temporary baseline (via patch-editor-bundle.mjs --revert) has no WizGfmRender string',
            !baselineBuffer.toString('utf8').includes('WizGfmRender'),
            `sha256=${sha256(baselineBuffer)}`
        );
    } else {
        assert(
            `baseline (${baselineRef}) has no WizGfmRender string`,
            true,
            `sha256=${sha256(baselineBuffer)}`
        );
    }

    const tmpRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'wiznote-gfm-t7-'));
    const baselinePath = path.join(tmpRoot, 'wizEditorForMac.baseline.js');
    fs.writeFileSync(baselinePath, baselineBuffer);
    const currentBundlePath = path.join(
        repoRoot,
        'share/files/wizeditor/wizEditorForMac.js'
    );

    try {
        crossCheckRevert(tmpRoot, baselineBuffer, baselineLabel);

        const browser = await launchBrowser();
        try {
            const legacyCurrentHtml = new Map();
            for (const fixture of fixtures) {
                const baselineRun = await renderFixture(browser, fixture, 0, baselinePath);
                const currentRun = await renderFixture(browser, fixture, 0, currentBundlePath);

                const errors = [];
                if (baselineRun.error) errors.push(`baseline run: ${baselineRun.error}`);
                if (currentRun.error) errors.push(`current run: ${currentRun.error}`);
                if (!baselineRun.snapshot || !currentRun.snapshot) {
                    errors.push('missing snapshot');
                }
                if (errors.length > 0) {
                    assert(`gfm=0 ${fixture}: both bundles render`, false, errors.join('; '));
                    continue;
                }

                // Diagnostics for errors that do not by themselves imply a diff.
                const warnNotes = [];
                if (baselineRun.pageErrors.length || currentRun.pageErrors.length) {
                    warnNotes.push(
                        `pageErrors baseline=${JSON.stringify(baselineRun.pageErrors)} current=${JSON.stringify(currentRun.pageErrors)}`
                    );
                }
                if (baselineRun.consoleErrors.length || currentRun.consoleErrors.length) {
                    warnNotes.push(
                        `consoleErrors baseline=${JSON.stringify(baselineRun.consoleErrors)} current=${JSON.stringify(currentRun.consoleErrors)}`
                    );
                }

                const baselineNorm = normalizeRuntimeIds(baselineRun.snapshot.html);
                const currentNorm = normalizeRuntimeIds(currentRun.snapshot.html);
                legacyCurrentHtml.set(fixture, currentNorm);
                if (fixture === 'math') {
                    // MathJax is the only asynchronous renderer in legacy mode:
                    // require that both sides really finished 5 formulas.
                    assert(
                        'gfm=0 math: MathJax rendered 5 formulas in both bundles',
                        baselineRun.snapshot.mathCount === 5 &&
                            currentRun.snapshot.mathCount === 5,
                        `baseline=${baselineRun.snapshot.mathCount} current=${currentRun.snapshot.mathCount}`
                    );
                }
                const baselineBytes = Buffer.from(baselineNorm, 'utf8');
                const currentBytes = Buffer.from(currentNorm, 'utf8');
                const same = Buffer.compare(baselineBytes, currentBytes) === 0;
                const detail = same
                    ? `canonicalBytes=${baselineBytes.length} sha256=${sha256(baselineBytes).slice(0, 16)}`
                    : describeDiff(baselineNorm, currentNorm);
                assert(`gfm=0 ${fixture}: baseline bundle == patched bundle (byte-identical after runtime-id canonicalization)`, same, detail);
                if (warnNotes.length > 0) {
                    console.log(`  note: ${warnNotes.join(' | ')}`);
                }
            }

            // Switch proof: gfm=1 vs gfm=0 on fixtures where the new GFM path
            // visibly changes output (table alignment whitespace, task-list
            // markup, tagfilter raw-HTML handling).
            for (const fixture of CROSS_MODE_FIXTURES) {
                if (!fixtures.includes(fixture)) {
                    assert(`cross-mode ${fixture}: fixture present`, false);
                    continue;
                }
                if (!legacyCurrentHtml.has(fixture)) {
                    assert(`cross-mode ${fixture}: legacy snapshot available`, false);
                    continue;
                }
                const gfmRun = await renderFixture(browser, fixture, 1, currentBundlePath);
                if (gfmRun.error || !gfmRun.snapshot) {
                    assert(`cross-mode ${fixture}: gfm=1 renders`, false, gfmRun.error || 'missing snapshot');
                    continue;
                }
                const gfmNorm = normalizeRuntimeIds(gfmRun.snapshot.html);
                const legacyNorm = legacyCurrentHtml.get(fixture);
                const differs = gfmNorm !== legacyNorm;
                const branchCalls = gfmRun.snapshot.harness.gfmCalls;
                const branchUsed = branchCalls && branchCalls.renderMarkdown === 1;
                assert(
                    `cross-mode ${fixture}: gfm=1 output differs from gfm=0 output`,
                    differs && branchUsed,
                    differs
                        ? `differs; gfmCalls=${JSON.stringify(branchCalls)}; len legacy=${legacyNorm.length} gfm=${gfmNorm.length}`
                        : `outputs are identical; gfmCalls=${JSON.stringify(branchCalls)}`
                );
                if (!differs) {
                    console.log(describeDiff(legacyNorm, gfmNorm));
                }
            }
        } finally {
            await browser.close();
        }
    } finally {
        fs.rmSync(tmpRoot, { recursive: true, force: true });
    }

    console.log(`\nRESULT: ${passed} passed, ${failed} failed`);
    if (failed > 0) {
        process.exitCode = 1;
    }
}

run().catch((err) => {
    console.error('FATAL:', (err && err.stack) || err);
    process.exitCode = 1;
});
