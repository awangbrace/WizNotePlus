#!/usr/bin/env node
// T8 — live WizNotePlus desktop app smoke test for the GFM compatibility mode.
//
// This test runs against the real Qt WebEngine desktop application over CDP
// (http://127.0.0.1:9223 by default). It never uses the mock harness:
//   A. Default/off: note page has __wizGfmMode === false, WizGfmRender exists
//      but is disabled, and WizEditor.renderMarkdown(gfm-table.md) renders via
//      the legacy path (legacy markdown-js output, not the GFM path).
//   B. Enabled: flip the real WizUserSettings row (GFMCOMPATMODE=1 in the
//      profile's WIZ_META/QT_WIZNOTE settings store), restart, and open real
//      markdown notes in split view to verify table, task-list, strike/autolink,
//      tagfilter/XSS, MathJax and Mermaid preview rendering.
//   C. Restore disabled (GFMCOMPATMODE=0), restart, assert false again and
//      leave the application running in its default-off state.
//
// The test profile under WIZ_HOME is an offline dummy-login profile; see
// restart-test-app.sh. Existing unrelated app page errors (for example the
// WizEditor-is-not-defined boot race) are collected and reported, while an
// Uncaught error mentioning WizGfm/micromark in a page or the app log fails.

import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { execFileSync } from 'node:child_process';
import { DatabaseSync } from 'node:sqlite';
import { chromium } from 'playwright-core';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = path.resolve(HERE, '../../..');
const FIXTURES = path.join(HERE, 'fixtures');
const RESTART_SCRIPT = path.join(HERE, 'restart-test-app.sh');

const WIZ_HOME = process.env.WIZ_HOME || '/tmp/wizsplit_home';
const WIZ_LOG = process.env.WIZ_LOG || '/tmp/wizsplit_app.log';
const WIZ_PROFILE = process.env.WIZ_PROFILE || '/tmp/wizsplit_tmp/WizNote';
const WIZ_PORT = process.env.WIZ_PORT || '9223';
const CDP_URL = process.env.WIZ_CDP_URL || `http://127.0.0.1:${WIZ_PORT}`;

let noteCounter = 0;
let settingMutated = false;

class SplitViewUnavailableError extends Error {}

function log(msg) {
  console.log(`[live-smoke] ${msg}`);
}

function assert(condition, message) {
  if (!condition) throw new Error(message);
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function scriptEnv() {
  const env = { ...process.env };
  env.WIZ_HOME = env.WIZ_HOME || WIZ_HOME;
  env.WIZ_LOG = env.WIZ_LOG || WIZ_LOG;
  env.WIZ_PROFILE = env.WIZ_PROFILE || WIZ_PROFILE;
  env.WIZ_PORT = env.WIZ_PORT || WIZ_PORT;
  return env;
}

function runRestart(args = []) {
  try {
    execFileSync('bash', [RESTART_SCRIPT, ...args], {
      cwd: REPO_ROOT,
      env: scriptEnv(),
      stdio: 'inherit',
    });
  } catch (err) {
    const suffix = args.length ? ` ${args.join(' ')}` : '';
    throw new Error(`restart-test-app.sh${suffix} failed: ${err.message}`);
  }
}

// Locate the real WizUserSettings database by its QT_WIZNOTE section and
// familiar settings keys (SpellCheck/AppVersion/AutoLogin/ServerType).
function findWizSettingsDb() {
  const root = path.join(WIZ_HOME, '.wiznote');
  assert(fs.existsSync(root), `WizNote profile dir not found: ${root}`);
  const users = fs.readdirSync(root, { withFileTypes: true }).filter((e) => e.isDirectory());
  const candidates = [];
  for (const user of users) {
    const dbPath = path.join(root, user.name, 'data', 'index.db');
    if (!fs.existsSync(dbPath)) continue;
    let db;
    try {
      db = new DatabaseSync(dbPath, { readOnly: true });
      const hasMeta = db
        .prepare("SELECT name FROM sqlite_master WHERE type='table' AND name='WIZ_META'")
        .get();
      if (!hasMeta) continue;
      const rows = db
        .prepare(
          "SELECT META_NAME, META_KEY, META_VALUE FROM WIZ_META WHERE META_NAME='QT_WIZNOTE'",
        )
        .all();
      const keys = rows.map((r) => String(r.META_KEY).toUpperCase());
      const score =
        (keys.includes('SPELLCHECK') ? 4 : 0) +
        (keys.includes('APPVERSION') ? 2 : 0) +
        (keys.includes('AUTOLOGIN') ? 1 : 0) +
        (keys.includes('SERVERTYPE') ? 1 : 0) +
        (keys.includes('GFMCOMPATMODE') ? 1 : 0);
      if (score >= 3) {
        candidates.push({ user: user.name, dbPath, keys, score });
      }
    } catch {
      // Not a usable Wiz settings database; try the next profile dir.
    } finally {
      db?.close();
    }
  }
  assert(
    candidates.length > 0,
    `no WizUserSettings DB (WIZ_META/QT_WIZNOTE) found under ${root}`,
  );
  candidates.sort((a, b) => b.score - a.score);
  return candidates[0];
}

function writeGfmCompat(value) {
  const info = findWizSettingsDb();
  const db = new DatabaseSync(info.dbPath);
  try {
    db.exec('BEGIN IMMEDIATE');
    const existing = db
      .prepare(
        "SELECT META_VALUE FROM WIZ_META WHERE META_NAME='QT_WIZNOTE' AND META_KEY='GFMCOMPATMODE'",
      )
      .get();
    if (existing) {
      db.prepare(
        "UPDATE WIZ_META SET META_VALUE=?, DT_MODIFIED=datetime('now','localtime') WHERE META_NAME='QT_WIZNOTE' AND META_KEY='GFMCOMPATMODE'",
      ).run(value);
    } else {
      db.prepare(
        "INSERT INTO WIZ_META (META_NAME, META_KEY, META_VALUE, DT_MODIFIED) VALUES ('QT_WIZNOTE','GFMCOMPATMODE',?,datetime('now','localtime'))",
      ).run(value);
    }
    db.exec('COMMIT');
  } catch (err) {
    try {
      db.exec('ROLLBACK');
    } catch {}
    throw err;
  } finally {
    db.close();
  }
  const verify = new DatabaseSync(info.dbPath, { readOnly: true });
  let stored;
  try {
    stored = verify
      .prepare(
        "SELECT META_VALUE FROM WIZ_META WHERE META_NAME='QT_WIZNOTE' AND META_KEY='GFMCOMPATMODE'",
      )
      .get()?.META_VALUE;
  } finally {
    verify.close();
  }
  assert(stored === value, `WizUserSettings write failed: expected ${value}, got ${stored}`);
  log(
    `WizUserSettings: profile=${info.user} db=${info.dbPath} section=QT_WIZNOTE key=GFMCOMPATMODE value=${value} (stored keys: ${info.keys.join(', ')})`,
  );
}

function mdToWizHtml(md) {
  // The real WizNote markdown note editor stores one text line per <div>.
  return md
    .split('\n')
    .map((line) =>
      line === ''
        ? '<div><br></div>'
        : `<div>${line.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')}</div>`,
    )
    .join('');
}

function attachPageDiagnostics(page, sink) {
  page.on('pageerror', (err) => {
    sink.pageErrors.push(`${page.url()}: ${err.message}`);
  });
  page.on('console', (msg) => {
    if (msg.type() === 'error') {
      sink.consoleErrors.push(`${page.url()}: ${msg.text()}`);
    }
  });
}

async function connectPhase() {
  const browser = await chromium.connectOverCDP(CDP_URL, { noDefaults: true });
  const contexts = browser.contexts();
  assert(contexts.length > 0, 'CDP browser has no default context');
  const ctx = contexts[0];
  const sink = { pageErrors: [], consoleErrors: [] };
  for (const page of ctx.pages()) attachPageDiagnostics(page, sink);
  ctx.on('page', (page) => attachPageDiagnostics(page, sink));
  return { browser, ctx, sink };
}

function pageErrorsMentionFeature(sink) {
  const re = /wizgfm|micromark|WizGfmRender/i;
  const bad = [
    ...sink.pageErrors.filter((e) => re.test(e)),
    ...sink.consoleErrors.filter((e) => re.test(e)),
  ];
  return bad;
}

function reportPageDiagnostics(label, sink) {
  const bad = pageErrorsMentionFeature(sink);
  if (bad.length) {
    throw new Error(
      `${label}: page/console errors mention WizGfm/micromark: ${bad.slice(0, 5).join(' | ')}`,
    );
  }
  if (sink.pageErrors.length) {
    throw new Error(
      `${label}: collected pageerror(s), failing per T8 contract: ${sink.pageErrors.slice(0, 5).join(' | ')}`,
    );
  }
  log(
    `${label}: collected pageerrors=${sink.pageErrors.length} consoleErrors=${sink.consoleErrors.length} (no WizGfm/micromark errors)`,
  );
}

function checkAppLog(label) {
  const text = fs.existsSync(WIZ_LOG) ? fs.readFileSync(WIZ_LOG, 'utf8') : '';
  const lines = text.split(/\r?\n/);
  const bad = lines.filter(
    (line) => /uncaught/i.test(line) && /(wizgfm|micromark|WizGfmRender)/i.test(line),
  );
  assert(
    bad.length === 0,
    `${label}: app log has WizGfm/micromark Uncaught error(s): ${bad.slice(0, 5).join(' | ')}`,
  );
  const featureLines = lines.filter((line) => /(wizgfm|micromark)/i.test(line));
  log(`${label}: app log ${WIZ_LOG}: ${lines.length} lines, no WizGfm/micromark Uncaught`);
  if (featureLines.length) {
    log(`${label}: app log feature mentions (non-Uncaught)=${featureLines.length}`);
  }
}

async function waitForPage(ctx, predicate, timeoutMs, label) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const found = ctx.pages().find((p) => {
      try {
        return predicate(p);
      } catch {
        return false;
      }
    });
    if (found) return found;
    await sleep(150);
  }
  throw new Error(
    `${label}: page not found within ${timeoutMs}ms; current pages=${JSON.stringify(
      ctx.pages().map((p) => p.url()),
    )}`,
  );
}

async function openFixtureNote(ctx, fixture, tag, { requireSplit = true } = {}) {
  const md = fs.readFileSync(path.join(FIXTURES, fixture), 'utf8');
  const welcome = await waitForPage(
    ctx,
    (p) => p.url().includes('welcomepage'),
    15000,
    `welcome page for ${fixture}`,
  );
  await welcome.waitForFunction(
    () => !!(window.WizExplorerApp && window.WizExplorerApp.Database && window.WizExplorerApp.Window),
    null,
    { timeout: 15000 },
  );

  const title = `T8 live ${tag}-${fixture.replace(/\.md$/, '')}-${Date.now()}-${++noteCounter}.md`;
  const created = await welcome.evaluate(
    async ({ title, html }) => {
      const db = window.WizExplorerApp.Database;
      const folder = await db.GetFolderByLocation('/My Notes/', true);
      if (!folder) throw new Error('GetFolderByLocation(/My Notes/, true) returned null');
      const doc = await folder.CreateDocument2(title, '');
      if (!doc || !doc.GUID) throw new Error('CreateDocument2 returned no document');
      const ok = await doc.UpdateDocument3(html, 0);
      if (ok === false) throw new Error('UpdateDocument3 returned false');
      const full = await db.DocumentFromGUID(doc.GUID);
      if (!full) throw new Error('DocumentFromGUID returned null');
      window.WizExplorerApp.Window.ViewDocument(full, true);
      return { guid: doc.GUID, ok: true };
    },
    { title, html: mdToWizHtml(md) },
  );

  let page;
  try {
    page = await waitForPage(
      ctx,
      (p) => p.url().includes(`/WizNote/${created.guid}/`),
      15000,
      `note page for ${fixture}`,
    );
    await page.waitForFunction(
      () =>
        typeof window.__wizGfmMode === 'boolean' &&
        !!window.WizEditor &&
        typeof window.WizGfmRender === 'object' &&
        window.WizGfmRender !== null,
      null,
      { timeout: 15000 },
    );

    const hasSplitApi = await page.evaluate(
      () => !!(window.WizSplitView && typeof window.WizSplitView.isActive === 'function'),
    );
    if (requireSplit) {
      if (!hasSplitApi) {
        throw new SplitViewUnavailableError('WizSplitView is not available on the note page');
      }
      let active = await page.evaluate(
        () => !!(window.WizSplitView?.isActive && window.WizSplitView.isActive()),
      );
      if (!active) {
        await page.evaluate(() => {
          if (window.WizSplitView?.start) window.WizSplitView.start();
        });
        await page
          .waitForFunction(
            () => !!(window.WizSplitView?.isActive && window.WizSplitView.isActive()),
            null,
            { timeout: 8000 },
          )
          .catch(() => {});
        active = await page.evaluate(
          () => !!(window.WizSplitView?.isActive && window.WizSplitView.isActive()),
        );
      }
      if (!active) {
        throw new Error(`split view did not become active for ${fixture}`);
      }
      // Use an in-page wait rather than locator.waitForSelector: the real
      // WizNote WebEngine page can break Playwright's injected visibility
      // helper (computeElementStyleVisibilityVisible), while direct DOM
      // queries remain reliable.
      await page.waitForFunction(
        () => !!document.querySelector('#wiz-split-preview'),
        null,
        { timeout: 12000 },
      );
    } else if (hasSplitApi) {
      await page
        .waitForFunction(
          () => !!(window.WizSplitView?.isActive && window.WizSplitView.isActive()),
          null,
          { timeout: 5000 },
        )
        .catch(() => {});
    }
    return { page, md, title, guid: created.guid };
  } catch (err) {
    if (page) await page.close().catch(() => {});
    throw err;
  }
}

async function pageDebug(page) {
  try {
    return await page.evaluate(() => {
      const preview = document.querySelector('#wiz-split-preview');
      return {
        gfm: window.__wizGfmMode,
        enabled:
          typeof window.WizGfmRender?.isEnabled === 'function'
            ? window.WizGfmRender.isEnabled()
            : null,
        splitActive: !!(window.WizSplitView?.isActive && window.WizSplitView.isActive()),
        previewLen: preview ? preview.innerHTML.length : null,
        previewHtml: preview ? preview.innerHTML.slice(0, 1200) : null,
        previewText: preview ? preview.textContent.slice(0, 500) : null,
      };
    });
  } catch (err) {
    return { debugError: String(err) };
  }
}

async function withNote(ctx, fixture, tag, fn, options = {}) {
  const note = await openFixtureNote(ctx, fixture, tag, options);
  try {
    await fn(note);
  } catch (err) {
    const dbg = await pageDebug(note.page);
    throw new Error(
      `${fixture} failed: ${err.message}\n  url=${note.page.url()}\n  debug=${JSON.stringify(dbg)}`,
    );
  } finally {
    await note.page.close().catch(() => {});
  }
}

async function waitForPreviewCondition(page, fn, arg, timeout, label) {
  try {
    await page.waitForFunction(fn, arg, { timeout });
  } catch (err) {
    throw new Error(`${label} (timeout ${timeout}ms): ${err.message}`);
  }
}

// Phase A: the default-off path. The old markdown-js renderer also supports
// tables, so "old path" is identified by its exact legacy output formatting
// (indented th/td lines and <tbody><tr> layout) rather than by absence of table.
async function assertPhaseAState(page) {
  const state = await page.evaluate(() => ({
    mode: window.__wizGfmMode,
    gfmType: typeof window.WizGfmRender,
    gfmEnabled:
      typeof window.WizGfmRender?.isEnabled === 'function'
        ? window.WizGfmRender.isEnabled()
        : null,
  }));
  assert(state.mode === false, `phase A: __wizGfmMode expected false, got ${state.mode}`);
  assert(state.gfmType === 'object', `phase A: typeof WizGfmRender expected object, got ${state.gfmType}`);
  assert(state.gfmEnabled === false, `phase A: WizGfmRender.isEnabled expected false, got ${state.gfmEnabled}`);
  return state;
}

async function renderTableThroughEditor(page, fixture = 'gfm-table.md') {
  const md = fs.readFileSync(path.join(FIXTURES, fixture), 'utf8');
  const result = await page.evaluate(async (source) => {
    const container = document.createElement('div');
    container.id = 'wiz-gfm-live-probe-render';
    container.style.cssText =
      'position:absolute;left:-9999px;top:-9999px;width:1px;height:1px;overflow:hidden;';
    document.body.appendChild(container);
    let callbackCalls = 0;
    let callbackError = null;
    try {
      window.WizEditor.renderMarkdown(container, source, () => {
        callbackCalls += 1;
      });
    } catch (err) {
      callbackError = String(err);
    }
    // WizEditor.renderMarkdown invokes its callback on an early timeout;
    // the actual markdownConvert runs after the async CSS load. Wait for the
    // DOM to become non-empty, then let post-processing settle.
    const deadline = Date.now() + 5000;
    while (Date.now() < deadline && !container.innerHTML.trim()) {
      await new Promise((resolve) => setTimeout(resolve, 100));
    }
    await new Promise((resolve) => setTimeout(resolve, 600));
    const html = container.innerHTML;
    const text = container.textContent;
    container.remove();
    return { callbackCalls, callbackError, html, text };
  }, md);
  assert(!result.callbackError, `phase A: renderMarkdown threw ${result.callbackError}`);
  assert(result.html.trim().length > 0, 'phase A: renderMarkdown produced empty output');
  return result;
}

async function phaseA(ctx, sink) {
  log('phase A: default-off real-app check');
  await withNote(
    ctx,
    'gfm-table.md',
    'A',
    async ({ page }) => {
      const state = await assertPhaseAState(page);
      log(
        `phase A: note page state mode=${state.mode} typeof(WizGfmRender)=${state.gfmType} isEnabled=${state.gfmEnabled}`,
      );

      const rendered = await renderTableThroughEditor(page);
      assert(
        /<table[\s>]/i.test(rendered.html),
        'phase A: legacy renderMarkdown unexpectedly had no table element',
      );
      assert(
        /<th align="left">Left<\/th>/.test(rendered.html) &&
          /<td align="center">beta<\/td>/.test(rendered.html),
        'phase A: legacy table content/alignment missing',
      );
      assert(
        /\n  <th align="left">Left<\/th>/.test(rendered.html),
        'phase A: table was not rendered by the legacy (indented) markdown-js path',
      );
      assert(
        rendered.text.includes('Paragraph after table.'),
        'phase A: paragraph after table missing from legacy render',
      );
      log(
        `phase A: WizEditor.renderMarkdown(gfm-table.md) legacy output ${rendered.html.length} chars, indented legacy <th> confirmed`,
      );
    },
    { requireSplit: false },
  );
  reportPageDiagnostics('phase A', sink);
  checkAppLog('phase A');
}

async function assertGfmEnabled(page) {
  const state = await page.evaluate(() => ({
    mode: window.__wizGfmMode,
    gfmType: typeof window.WizGfmRender,
    gfmEnabled:
      typeof window.WizGfmRender?.isEnabled === 'function'
        ? window.WizGfmRender.isEnabled()
        : null,
  }));
  assert(state.mode === true, `phase B: __wizGfmMode expected true, got ${state.mode}`);
  assert(state.gfmType === 'object', `phase B: typeof WizGfmRender expected object, got ${state.gfmType}`);
  assert(state.gfmEnabled === true, `phase B: WizGfmRender.isEnabled expected true, got ${state.gfmEnabled}`);
  return state;
}

async function phaseB(ctx, sink) {
  log('phase B: GFM mode enabled via WizUserSettings');
  let splitSeen = false;

  // Table fixture doubles as the enabled-state sanity check.
  await withNote(ctx, 'gfm-table.md', 'B', async ({ page }) => {
    const state = await assertGfmEnabled(page);
    splitSeen = true;
    log(`phase B: note page state mode=${state.mode} isEnabled=${state.gfmEnabled} splitActive=true`);
    await waitForPreviewCondition(
      page,
      () => !!document.querySelector('#wiz-split-preview table'),
      null,
      10000,
      'gfm-table.md: split preview table',
    );
    const table = await page.evaluate(() => {
      const preview = document.querySelector('#wiz-split-preview');
      return {
        tableCount: preview.querySelectorAll('table').length,
        headers: [...preview.querySelectorAll('thead th')].map((th) => ({
          text: th.textContent.trim(),
          align: th.getAttribute('align'),
        })),
        rows: [...preview.querySelectorAll('tbody tr')].map((tr) =>
          [...tr.children].map((cell) => cell.textContent.trim()),
        ),
        text: preview.textContent,
      };
    });
    assert(table.tableCount >= 1, 'phase B: table missing');
    const byText = Object.fromEntries(table.headers.map((h) => [h.text, h.align]));
    assert(byText.Left === 'left', `phase B: Left header align expected left, got ${byText.Left}`);
    assert(byText.Center === 'center', `phase B: Center header align expected center, got ${byText.Center}`);
    assert(byText.Right === 'right', `phase B: Right header align expected right, got ${byText.Right}`);
    assert(
      table.rows.some((r) => r.join('|') === 'alpha|beta|gamma'),
      `phase B: table row alpha/beta/gamma missing: ${JSON.stringify(table.rows)}`,
    );
    assert(
      table.text.includes('Paragraph after table.'),
      'phase B: paragraph after table missing from preview',
    );
    // Also call the patched WizEditor.renderMarkdown directly on a temporary
    // div in the real WebEngine page and confirm it takes the GFM renderer
    // path (compact table markup, as opposed to the legacy indented output
    // asserted in phase A).
    const direct = await renderTableThroughEditor(page);
    assert(
      /<th align="left">Left<\/th>/.test(direct.html) &&
        /<td align="left">alpha<\/td>/.test(direct.html),
      'phase B: direct WizEditor.renderMarkdown did not render table cells',
    );
    assert(
      !/\n  <th align="left">/.test(direct.html),
      'phase B: direct WizEditor.renderMarkdown still used the legacy indented path',
    );
    log(`phase B: gfm-table PASS tables=${table.tableCount} headers=${JSON.stringify(table.headers)} rows=${table.rows.length} directRenderMarkdown=${direct.html.length}chars`);
  });

  await withNote(ctx, 'gfm-tasklist.md', 'B', async ({ page }) => {
    await waitForPreviewCondition(
      page,
      () => document.querySelectorAll('#wiz-split-preview input[type=checkbox]').length >= 4,
      null,
      10000,
      'gfm-tasklist.md: checkbox',
    );
    const data = await page.evaluate(() => {
      const preview = document.querySelector('#wiz-split-preview');
      const boxes = [...preview.querySelectorAll('input[type=checkbox]')];
      return {
        total: boxes.length,
        checked: boxes.filter((b) => b.checked).length,
        unchecked: boxes.filter((b) => !b.checked).length,
        text: preview.textContent,
      };
    });
    assert(data.total >= 4, `phase B: expected 4 task-list checkboxes, got ${data.total}`);
    assert(data.checked >= 1 && data.unchecked >= 1, `phase B: expected checked and unchecked boxes, got ${JSON.stringify(data)}`);
    for (const phrase of ['done item', 'open item', 'upper checked', 'nested done', 'Paragraph after task list.']) {
      assert(data.text.includes(phrase), `phase B: task-list text missing: ${phrase}`);
    }
    log(`phase B: gfm-tasklist PASS checkboxes=${data.total} checked=${data.checked} unchecked=${data.unchecked}`);
  });

  await withNote(ctx, 'gfm-strike-autolink.md', 'B', async ({ page }) => {
    await waitForPreviewCondition(
      page,
      () => document.querySelectorAll('#wiz-split-preview del, #wiz-split-preview s').length >= 3,
      null,
      10000,
      'gfm-strike-autolink.md: strike elements',
    );
    const data = await page.evaluate(() => {
      const preview = document.querySelector('#wiz-split-preview');
      return {
        strikes: [...preview.querySelectorAll('del, s')].map((e) => e.textContent.trim()),
        links: [...preview.querySelectorAll('a')].map((a) => ({
          href: a.getAttribute('href'),
          text: a.textContent.trim(),
        })),
        text: preview.textContent,
      };
    });
    assert(data.strikes.length >= 3, `phase B: expected >=3 strike elements, got ${JSON.stringify(data.strikes)}`);
    assert(data.strikes.some((s) => s.includes('struck out')), 'phase B: struck out missing');
    assert(data.strikes.some((s) => s.includes('bold strike')), 'phase B: bold strike missing');
    const hrefs = data.links.map((l) => l.href);
    assert(hrefs.includes('https://example.com/path'), `phase B: bare URL autolink missing: ${JSON.stringify(hrefs)}`);
    assert(
      hrefs.includes('http://www.example.com/docs') || hrefs.includes('https://www.example.com/docs'),
      `phase B: www autolink missing: ${JSON.stringify(hrefs)}`,
    );
    assert(hrefs.some((h) => typeof h === 'string' && h.startsWith('mailto:user@example.com')), `phase B: email autolink missing: ${JSON.stringify(hrefs)}`);
    assert(hrefs.includes('https://example.org/page'), 'phase B: normal markdown link missing');
    log(`phase B: gfm-strike-autolink PASS strikes=${data.strikes.length} links=${JSON.stringify(data.links)}`);
  });

  await withNote(ctx, 'tagfilter-xss.md', 'B', async ({ page }) => {
    await waitForPreviewCondition(
      page,
      () => !!document.querySelector('#wiz-split-preview strong'),
      null,
      10000,
      'tagfilter-xss.md: allowed strong',
    );
    const data = await page.evaluate(() => {
      const preview = document.querySelector('#wiz-split-preview');
      return {
        xss: window.__xss,
        dangerousElements: preview.querySelectorAll('script, iframe, object, embed, title, textarea, plaintext').length,
        eventHandlers: preview.querySelectorAll('[onerror], [onload], [onclick]').length,
        jsLinks: preview.querySelectorAll('a[href^="javascript" i]').length,
        imgCount: preview.querySelectorAll('img').length,
        strongText: [...preview.querySelectorAll('strong')].map((e) => e.textContent.trim()),
        text: preview.textContent,
        html: preview.innerHTML,
      };
    });
    assert(!data.xss, `phase B: script injected window.__xss=${data.xss}`);
    assert(data.dangerousElements === 0, `phase B: dangerous tag/script elements survived: ${data.dangerousElements}`);
    assert(data.eventHandlers === 0, `phase B: event handler attributes survived: ${data.eventHandlers}`);
    assert(data.jsLinks === 0, `phase B: javascript: link survived: ${data.jsLinks}`);
    assert(data.text.includes('<script>window.__xss = 1;</script>'), 'phase B: escaped script text not visible');
    assert(data.text.includes('<title>blocked title</title>'), 'phase B: tagfilter did not escape <title>');
    assert(data.text.includes('<textarea>blocked textarea</textarea>'), 'phase B: tagfilter did not escape <textarea>');
    assert(data.text.includes('<plaintext>blocked plaintext</plaintext>'), 'phase B: tagfilter did not escape <plaintext>');
    assert(data.strongText.includes('allowed strong'), 'phase B: allowed <strong> missing');
    log(`phase B: tagfilter-xss PASS dangerousElements=${data.dangerousElements} imgs=${data.imgCount} jsLinks=${data.jsLinks}`);
  });

  await withNote(ctx, 'math.md', 'B', async ({ page }) => {
    await waitForPreviewCondition(
      page,
      () => document.querySelectorAll('#wiz-split-preview .MathJax_SVG svg').length >= 2,
      null,
      15000,
      'math.md: MathJax SVG',
    );
    const data = await page.evaluate(() => {
      const preview = document.querySelector('#wiz-split-preview');
      return {
        mathJaxSvg: preview.querySelectorAll('.MathJax_SVG').length,
        mathJaxInnerSvg: preview.querySelectorAll('.MathJax_SVG svg').length,
        mathJaxPreview: preview.querySelectorAll('.MathJax_Preview').length,
        displayBlocks: preview.querySelectorAll('.MathJax_SVG_Display').length,
        residue: preview.textContent.includes('@@WIZMATH'),
        text: preview.textContent.slice(0, 400),
      };
    });
    assert(data.mathJaxSvg >= 2 && data.mathJaxInnerSvg >= 2, `phase B: MathJax SVG not rendered: ${JSON.stringify(data)}`);
    assert(data.mathJaxPreview >= 2, 'phase B: MathJax_Preview missing');
    assert(!data.residue, 'phase B: @@WIZMATH placeholder residue remains');
    log(`phase B: math PASS MathJax_SVG=${data.mathJaxSvg} svg=${data.mathJaxInnerSvg} previews=${data.mathJaxPreview} displayBlocks=${data.displayBlocks}`);
  });

  await withNote(ctx, 'mermaid.md', 'B', async ({ page }) => {
    await waitForPreviewCondition(
      page,
      () => document.querySelectorAll('#wiz-split-preview .wiz-mermaid svg').length >= 1,
      null,
      15000,
      'mermaid.md: mermaid SVG',
    );
    const data = await page.evaluate(() => {
      const preview = document.querySelector('#wiz-split-preview');
      return {
        mermaidContainers: preview.querySelectorAll('.wiz-mermaid').length,
        renderedContainers: preview.querySelectorAll('.wiz-mermaid.wiz-mermaid-rendered').length,
        svgCount: preview.querySelectorAll('.wiz-mermaid svg').length,
        role: preview.querySelector('.wiz-mermaid svg')?.getAttribute('aria-roledescription') || null,
        rawFenceText: preview.textContent.includes('```mermaid'),
        text: preview.textContent.slice(0, 200),
      };
    });
    assert(data.mermaidContainers >= 1 && data.renderedContainers >= 1, `phase B: mermaid rendered container missing: ${JSON.stringify(data)}`);
    assert(data.svgCount >= 1, 'phase B: mermaid SVG missing');
    assert(!data.rawFenceText, 'phase B: raw mermaid fence text still present');
    log(`phase B: mermaid PASS containers=${data.mermaidContainers} rendered=${data.renderedContainers} svg=${data.svgCount} role=${data.role}`);
  });

  if (!splitSeen) {
    throw new SplitViewUnavailableError('no split-view note page was available');
  }
  reportPageDiagnostics('phase B', sink);
  checkAppLog('phase B');
}

async function phaseC(ctx, sink) {
  log('phase C: restored default-off real-app check');
  await withNote(ctx, 'gfm-table.md', 'C', async ({ page }) => {
    const state = await assertPhaseAState(page);
    log(`phase C: note page state mode=${state.mode} typeof(WizGfmRender)=${state.gfmType} isEnabled=${state.gfmEnabled}`);
    const rendered = await renderTableThroughEditor(page);
    assert(/\n  <th align="left">Left<\/th>/.test(rendered.html), 'phase C: legacy indented table path not restored');
    log('phase C: legacy render path restored after disabling GFM');
  }, { requireSplit: false });
  reportPageDiagnostics('phase C', sink);
  checkAppLog('phase C');
}

async function restoreDefaultOff(reason) {
  log(`cleanup (${reason}): restoring WizUserSettings GFMCOMPATMODE=0 and restarting app`);
  try {
    runRestart(['stop']);
    writeGfmCompat('0');
    runRestart();
  } catch (err) {
    console.error(`[live-smoke] cleanup failed: ${err.stack || err}`);
  }
}

async function main() {
  log(`repo=${REPO_ROOT} cdp=${CDP_URL} home=${WIZ_HOME} log=${WIZ_LOG}`);
  log(`WizUserSettings profile before phase A: ${JSON.stringify(findWizSettingsDb().keys)}`);

  // Ensure a fresh app instance running against the current profile/build.
  // Existing setting state is intentionally not altered here.
  runRestart();

  // Phase A
  {
    const { browser, ctx, sink } = await connectPhase();
    try {
      await phaseA(ctx, sink);
    } finally {
      await browser.close().catch(() => {});
    }
  }
  log('phase A: PASS');

  // Phase B — stop, write setting, start, verify live features.
  runRestart(['stop']);
  writeGfmCompat('1');
  settingMutated = true;
  runRestart();
  let skipReason = null;
  {
    const { browser, ctx, sink } = await connectPhase();
    try {
      await phaseB(ctx, sink);
    } catch (err) {
      if (err instanceof SplitViewUnavailableError) skipReason = err.message;
      else throw err;
    } finally {
      await browser.close().catch(() => {});
    }
  }
  if (skipReason) {
    throw new SplitViewUnavailableError(skipReason);
  }
  log('phase B: PASS');

  // Phase C — stop, restore setting false, start, verify false, leave running.
  runRestart(['stop']);
  writeGfmCompat('0');
  runRestart();
  {
    const { browser, ctx, sink } = await connectPhase();
    try {
      await phaseC(ctx, sink);
    } finally {
      await browser.close().catch(() => {});
    }
  }
  settingMutated = false;
  log(`phase C: PASS; app left running with WizUserSettings GFMCOMPATMODE=0`);
  log('ALL PHASES PASSED');
}

main().then(
  () => process.exit(0),
  async (err) => {
    if (err instanceof SplitViewUnavailableError) {
      console.log(`[live-smoke] SKIP (non-zero exit): ${err.message}`);
      if (settingMutated) await restoreDefaultOff('skip');
      process.exit(2);
    }
    console.error(`[live-smoke] FAIL: ${err.stack || err}`);
    if (settingMutated) await restoreDefaultOff('failure');
    process.exit(1);
  },
);
