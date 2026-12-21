#!/usr/bin/env node
// Glue-layer tests for share/files/wizeditor/wizGfmRender.js.
// Runs offline with the committed bundle; no node_modules needed.
import fs from 'node:fs'
import path from 'node:path'
import vm from 'node:vm'
import {fileURLToPath} from 'node:url'

const here = path.dirname(fileURLToPath(import.meta.url))
const repoRoot = path.resolve(here, '../../..')
const bundlePath = path.join(repoRoot, 'share/files/wizeditor/dependency/gfm/micromark-gfm.min.js')
const gluePath = path.join(repoRoot, 'share/files/wizeditor/wizGfmRender.js')
const GLUE_URL = 'file:///repo/share/files/wizeditor/wizGfmRender.js'
const EXPECTED_MERMAID_URL = 'file:///repo/share/files/wizeditor/dependency/mermaid/mermaid.min.js'

for (const file of [bundlePath, gluePath]) {
  if (!fs.existsSync(file)) {
    console.error(`FAIL: missing ${file}`)
    process.exit(1)
  }
}

function createDocumentStub() {
  const doc = {
    currentScript: {src: GLUE_URL},
    appended: [],
    _byId: {},
    head: null,
    createElement(tag) {
      return {
        tagName: String(tag).toUpperCase(),
        src: '',
        type: '',
        async: false,
        attrs: {},
        parentNode: null,
        onload: null,
        onerror: null,
        setAttribute(k, v) { this.attrs[k] = v }
      }
    },
    getElementById(id) { return doc._byId[id] || null },
    getElementsByTagName(name) { return name === 'head' ? [doc.head] : [] }
  }
  doc.head = {
    appendChild(el) {
      doc.appended.push(el)
      el.parentNode = doc.head
      if (doc.onAppend) doc.onAppend(el)
    },
    removeChild(el) { el.parentNode = null }
  }
  return doc
}

function makePre(text) {
  return {
    nodeType: 1,
    tagName: 'PRE',
    className: 'wiz-gfm-mermaid',
    textContent: text,
    innerHTML: '',
    querySelector() { return null }
  }
}

function makeRoot(pres) {
  return {
    querySelectorAll(selector) {
      return selector === 'pre.wiz-gfm-mermaid' ? pres : []
    }
  }
}

const documentStub = createDocumentStub()
const sandbox = {console, Promise, setTimeout, clearTimeout, document: documentStub}
const context = vm.createContext(sandbox)
vm.runInContext('globalThis.window = globalThis;', context)
const win = vm.runInContext('window', context)
vm.runInContext(fs.readFileSync(bundlePath, 'utf8'), context, {filename: 'micromark-gfm.min.js', timeout: 10000})
vm.runInContext(fs.readFileSync(gluePath, 'utf8'), context, {filename: 'wizGfmRender.js', timeout: 10000})

const api = win.WizGfmRender
let passed = 0
let failed = 0

function assert(condition, message) {
  if (!condition) throw new Error(message || 'assertion failed')
}
function assertIncludes(haystack, needle, label) {
  assert(haystack.includes(needle), `${label || 'output'} must include ${JSON.stringify(needle)}; got:\n${haystack}`)
}
function assertNotIncludes(haystack, needle, label) {
  assert(!haystack.includes(needle), `${label || 'output'} must not include ${JSON.stringify(needle)}; got:\n${haystack}`)
}
function test(name, fn) {
  try {
    fn()
    passed++
    console.log(`PASS ${name}`)
  } catch (error) {
    failed++
    console.error(`FAIL ${name}: ${error && error.stack ? error.stack : error}`)
  }
}
async function testAsync(name, fn) {
  try {
    await fn()
    passed++
    console.log(`PASS ${name}`)
  } catch (error) {
    failed++
    console.error(`FAIL ${name}: ${error && error.stack ? error.stack : error}`)
  }
}
function render(markdown) {
  return api.renderMarkdown(markdown)
}
function withTimeout(promise, ms, label) {
  let timer
  const timeout = new Promise((resolve, reject) => {
    timer = setTimeout(() => reject(new Error(`${label} timed out after ${ms}ms`)), ms)
  })
  return Promise.race([promise, timeout]).then(
    (value) => { clearTimeout(timer); return value },
    (error) => { clearTimeout(timer); throw error }
  )
}

test('exposes version/isEnabled/renderMarkdown/renderMermaid', () => {
  assert(api && typeof api === 'object', 'window.WizGfmRender must be an object')
  assert(typeof api.version === 'string' && api.version.length > 0, 'version must be a non-empty string')
  assert(typeof api.isEnabled === 'function', 'isEnabled must be a function')
  assert(typeof api.renderMarkdown === 'function', 'renderMarkdown must be a function')
  assert(typeof api.renderMermaid === 'function', 'renderMermaid must be a function')
})

test('isEnabled mirrors window.__wizGfmMode', () => {
  delete win.__wizGfmMode
  assert(api.isEnabled() === false, 'undefined flag must be disabled')
  win.__wizGfmMode = false
  assert(api.isEnabled() === false, 'false flag must be disabled')
  win.__wizGfmMode = true
  assert(api.isEnabled() === true, 'true flag must be enabled')
  win.__wizGfmMode = 1
  assert(api.isEnabled() === true, 'truthy flag must be enabled')
  delete win.__wizGfmMode
})

test('table with alignments renders as GFM table', () => {
  const out = render('| a | b | c |\n| :-- | :-: | --: |\n| 1 | 2 | 3 |\n')
  assertIncludes(out, '<table>', 'table')
  assertIncludes(out, '<thead>', 'table')
  assertIncludes(out, '<tbody>', 'table')
  assertIncludes(out, '<th align="left">a</th>', 'table')
  assertIncludes(out, '<th align="center">b</th>', 'table')
  assertIncludes(out, '<th align="right">c</th>', 'table')
  assertIncludes(out, '<td align="left">1</td>', 'table')
  assertIncludes(out, '<td align="center">2</td>', 'table')
  assertIncludes(out, '<td align="right">3</td>', 'table')
})

test('task list renders disabled checkbox inputs with checked state', () => {
  const out = render('- [ ] todo\n- [x] done\n- [X] DONE\n')
  const inputs = out.match(/<input\b[^>]*>/g) || []
  assert(inputs.length === 3, `expected 3 checkbox inputs, got ${inputs.length}: ${out}`)
  for (const input of inputs) {
    assert(input.includes('type="checkbox"'), `input must have type=checkbox: ${input}`)
    assert(/\bdisabled(?:="")?\b/.test(input), `input must be disabled: ${input}`)
  }
  assert(inputs[0].includes('checked') === false, `unchecked item must not have checked: ${inputs[0]}`)
  assert(inputs[1].includes('checked'), `checked x must have checked: ${inputs[1]}`)
  assert(inputs[2].includes('checked'), `checked X must have checked: ${inputs[2]}`)
})

test('strikethrough renders del', () => {
  const out = render('~~x~~\n')
  assertIncludes(out, '<del>x</del>', 'strikethrough')
  assertNotIncludes(out, '~~x~~', 'strikethrough')
})

test('extended autolink literals link www, https and email', () => {
  const out = render('www.example.com https://x.y foo@example.com\n')
  assertIncludes(out, '<a href="http://www.example.com">www.example.com</a>', 'autolink')
  assertIncludes(out, '<a href="https://x.y">https://x.y</a>', 'autolink')
  assertIncludes(out, '<a href="mailto:foo@example.com">foo@example.com</a>', 'autolink')
})

test('tagfilter escapes all nine dangerous tag names', () => {
  const tags = ['script', 'iframe', 'style', 'textarea', 'title', 'xmp', 'noembed', 'noframes', 'plaintext']
  const markdown = [
    '<script>alert(1)</script>',
    '<iframe src="x"></iframe>',
    '<style>x</style>',
    '<textarea>x</textarea>',
    '<title>x</title>',
    '<xmp>x</xmp>',
    '<noembed>x</noembed>',
    '<noframes>x</noframes>',
    '<plaintext>x'
  ].join('\n\n') + '\n'
  const out = render(markdown)
  assertIncludes(out, '&lt;script>alert(1)&lt;/script>', 'tagfilter')
  for (const tag of tags) {
    const escaped = out.includes(`&lt;${tag}>`) || out.includes(`&lt;${tag} `)
    assert(escaped, `tagfilter must escape <${tag}>; got:\n${out}`)
    const rawPattern = new RegExp(`<${tag}(?:\\s|>|$)`, 'i')
    assert(!rawPattern.test(out), `raw <${tag}> must not remain; got:\n${out}`)
  }
})

test('formula placeholders stay literal in paragraphs, lists and table cells', () => {
  const markdown = [
    'Inline @@WIZMATH0@@ and @@WIZMATH12@@ stay plain.',
    '',
    '- item @@WIZMATH0@@',
    '- second @@WIZMATH12@@',
    '',
    '| head |',
    '| --- |',
    '| cell @@WIZMATH0@@ |',
    '| cell @@WIZMATH12@@ |',
    ''
  ].join('\n')
  const out = render(markdown)
  assertIncludes(out, '<p>Inline @@WIZMATH0@@ and @@WIZMATH12@@ stay plain.</p>', 'formula paragraph')
  assertIncludes(out, '<li>item @@WIZMATH0@@</li>', 'formula list')
  assertIncludes(out, '<li>second @@WIZMATH12@@</li>', 'formula list')
  assertIncludes(out, '<td>cell @@WIZMATH0@@</td>', 'formula table cell')
  assertIncludes(out, '<td>cell @@WIZMATH12@@</td>', 'formula table cell')
  assertNotIncludes(out, '<em>', 'formula emphasis')
  assertNotIncludes(out, '<strong>', 'formula emphasis')
  assertNotIncludes(out, '<a ', 'formula autolink')
  assertNotIncludes(out, '<code', 'formula code')
  const count = (out.match(/@@WIZMATH\d+@@/g) || []).length
  assert(count === 6, `expected 6 literal placeholders, got ${count}: ${out}`)
  // Legacy marker collision handling appends underscores; keep that form intact too.
  const collided = render('a @@WIZMATH_3@@ b\n')
  assertIncludes(collided, '<p>a @@WIZMATH_3@@ b</p>', 'underscore formula placeholder')
})

test('mermaid fence becomes pre.wiz-gfm-mermaid with escaped source', () => {
  const out = render('```mermaid\ngraph TD; A-->B("<b>")\n```\n')
  assertIncludes(out, '<pre class="wiz-gfm-mermaid">', 'mermaid')
  assertIncludes(out, 'graph TD; A--&gt;B(&quot;&lt;b&gt;&quot;)', 'mermaid')
  assertNotIncludes(out, '<b>', 'mermaid')
  assertNotIncludes(out, 'language-mermaid', 'mermaid')
  assertNotIncludes(out, 'prettyprint', 'mermaid')
  assert(!/<pre[^>]*>\s*<code/.test(out), `mermaid must not contain code element: ${out}`)
})

test('code fence classes follow the legacy contract', () => {
  const flow = render('```flow\nst=>start: Start\n```\n')
  assertIncludes(flow, '<pre><textarea readonly style="display:none;" class="language-flow">', 'flow fence')
  assertIncludes(flow, 'st=&gt;start: Start', 'flow fence')

  const seq = render('```seq\nA->B: hi\n```\n')
  assertIncludes(seq, '<pre><textarea readonly style="display:none;" class="language-seq">', 'seq fence')
  assertIncludes(seq, 'A-&gt;B: hi', 'seq fence')

  const sequence = render('```sequence\nA->B: hi\n```\n')
  assertIncludes(sequence, '<pre><textarea readonly style="display:none;" class="language-sequence">', 'sequence fence')

  const js = render('```js\nconst a = 1 < 2;\n```\n')
  assertIncludes(js, '<pre class="prettyprint linenums"><code class="language-js">', 'js fence')
  assertIncludes(js, 'const a = 1 &lt; 2;', 'js fence')

  const plain = render('```\nplain code\n```\n')
  assertIncludes(plain, '<pre><code>plain code', 'plain fence')
  assertNotIncludes(plain, 'prettyprint', 'plain fence')

  const indented = render('    indented code\n')
  assertIncludes(indented, '<pre><code>indented code', 'indented code')
})

test('mapCodeFences regression: unclosed raw <pre><code class="language-flow"> does not swallow later fences', () => {
  const markdown = [
    'Inline <pre><code class="language-flow">raw',
    '<span>after raw</span>',
    '',
    '```js',
    'const ok = 1;',
    '```',
    '',
    '```flow',
    'st=>start: Start',
    '```',
    ''
  ].join('\n')
  const out = render(markdown)
  // Raw HTML stays untouched instead of being rewritten with a body that
  // reaches across <span> into the following real fenced code block.
  assertIncludes(out, '<p>Inline <pre><code class="language-flow">raw\n<span>after raw</span></p>', 'raw html')
  assertNotIncludes(out, '<textarea readonly style="display:none;" class="language-flow">raw', 'raw html body')
  assertIncludes(out, '<pre class="prettyprint linenums"><code class="language-js">const ok = 1;\n</code></pre>', 'normal js fence')
  assertIncludes(out, '<pre><textarea readonly style="display:none;" class="language-flow">st=&gt;start: Start\n</textarea></pre>', 'later flow fence')
})

test('toc placeholder stays raw and tocReady output keeps its anchor; headings get no id', () => {
  const raw = render('[toc]\n\n# Title\n')
  assertIncludes(raw, '<p>[toc]</p>', 'toc placeholder')
  assertIncludes(raw, '<h1>Title</h1>', 'heading')
  assertNotIncludes(raw, 'wiz_toc_layer', 'toc placeholder')

  // tocReady turns "[toc]" into "[toc](#wizToc)" before markdown conversion.
  // tocRender consumes a[href="#wizToc"] and assigns heading ids itself.
  const afterTocReady = render('[toc](#wizToc)\n\n# Title\n')
  assertIncludes(afterTocReady, '<p><a href="#wizToc">toc</a></p>', 'tocReady anchor')
  assertIncludes(afterTocReady, '<h1>Title</h1>', 'heading')
  assertNotIncludes(afterTocReady, '<h1 id=', 'heading id')
})

test('footnote extension is not enabled', () => {
  const literal = render('Here is a footnote[^1] marker.\n')
  assertIncludes(literal, '<p>Here is a footnote[^1] marker.</p>', 'footnote literal')
  assertNotIncludes(literal, '<sup', 'footnote')

  // With a definition CommonMark core parses an ordinary reference link, but
  // no footnote-specific DOM (<sup>, footnote classes/sections) may appear.
  const withDef = render('Here[^1]\n\n[^1]: note\n')
  assertNotIncludes(withDef, '<sup', 'footnote')
  assertNotIncludes(withDef, 'footnote', 'footnote')
  assertNotIncludes(withDef, 'data-footnote', 'footnote')
})

test('CommonMark custom scheme links are preserved at the glue layer', () => {
  const out = render('[x](a+b+c:d)\n')
  assertIncludes(out, '<p><a href="a+b+c:d">x</a></p>', 'custom scheme')
  // allowDangerousProtocol:true is intentional: glue must not sanitize protocols.
  // Final DOM safety is T.xssFilter(A)'s job in wizEditorForMac.js.
  const js = render('[x](javascript:alert(1))\n')
  assertIncludes(js, '<a href="javascript:alert(1)">x</a>', 'glue passthrough')
})

test('missing WizMicromarkGfm throws a clear error; empty input renders empty', () => {
  const saved = win.WizMicromarkGfm
  try {
    delete win.WizMicromarkGfm
    let message = ''
    try {
      render('hi\n')
    } catch (error) {
      message = String(error && error.message || error)
    }
    assert(/WizMicromarkGfm/.test(message), `error must name WizMicromarkGfm; got ${JSON.stringify(message)}`)
  } finally {
    win.WizMicromarkGfm = saved
  }
  assert(render('') === '', 'empty input must produce empty output')
})

// ---- renderMermaid tests ----
const initCalls = []
function makeAsyncMermaid() {
  return {
    initialize(options) { initCalls.push(options) },
    renderAsync(id, code) {
      return new Promise((resolve, reject) => {
        if (code.includes('BROKEN')) {
          reject(new Error('synthetic mermaid failure'))
        } else {
          resolve(`<svg data-mermaid-id="${id}"></svg>`)
        }
      })
    }
  }
}

await testAsync('renderMermaid lazy-loads dependency, caches basePath and sets strict initialize', async () => {
  const lazyMermaid = makeAsyncMermaid()
  const renderCalls = []
  const originalRenderAsync = lazyMermaid.renderAsync
  lazyMermaid.renderAsync = (id, code) => {
    renderCalls.push({id, code})
    return originalRenderAsync(id, code)
  }
  documentStub.onAppend = (script) => {
    win.mermaid = lazyMermaid
    script.onload()
  }
  const pre = makePre('graph TD; A-->B')
  const count = await api.renderMermaid(makeRoot([pre]))
  assert(count === 1, `expected 1 rendered block, got ${count}`)
  assert(documentStub.appended.length === 1, `expected 1 script append, got ${documentStub.appended.length}`)
  const script = documentStub.appended[0]
  assert(script.src === EXPECTED_MERMAID_URL, `unexpected mermaid script src: ${script.src}`)
  assert(script.attrs.wiz_style === 'unsave', 'mermaid script must carry wiz_style=unsave')
  assert(initCalls.length >= 1, 'mermaid.initialize must be called')
  assert(JSON.stringify(initCalls[initCalls.length - 1]) === JSON.stringify({startOnLoad: false, securityLevel: 'strict'}),
    `initialize options mismatch: ${JSON.stringify(initCalls[initCalls.length - 1])}`)
  assert(pre.innerHTML.includes('<svg data-mermaid-id="wizGfmMermaid'), `pre must be replaced by SVG: ${pre.innerHTML}`)
  assert(pre.className.includes('wiz-gfm-mermaid-rendered'), `rendered class missing: ${pre.className}`)
  assert(pre.className.includes('wiz-gfm-mermaid-error') === false, `unexpected error class: ${pre.className}`)
  assert(renderCalls.length === 1 && renderCalls[0].code === 'graph TD; A-->B', 'renderAsync must receive source code')
})

await testAsync('renderMermaid failure preserves source and adds wiz-gfm-mermaid-error without rejecting', async () => {
  win.mermaid = makeAsyncMermaid()
  const ok = makePre('graph LR; A-->B')
  const bad = makePre('BROKEN source')
  const ok2 = makePre('graph LR; C-->D')
  const count = await api.renderMermaid(makeRoot([ok, bad, ok2]))
  assert(count === 3, `expected 3 blocks processed, got ${count}`)
  assert(ok.innerHTML.includes('<svg data-mermaid-id='), `successful block must be SVG: ${ok.innerHTML}`)
  assert(ok.className.includes('wiz-gfm-mermaid-rendered'), 'successful block must have rendered class')
  assert(bad.textContent === 'BROKEN source', `failed block must keep original source: ${JSON.stringify(bad.textContent)}`)
  assert(bad.className.includes('wiz-gfm-mermaid-error'), `failed block must have error class: ${bad.className}`)
  assert(ok2.innerHTML.includes('<svg data-mermaid-id='), `second successful block must still render: ${ok2.innerHTML}`)
})

await testAsync('renderMermaid supports mermaid.render(id, code, callback) fallback', async () => {
  let callbackInit = null
  const callbackCalls = []
  win.mermaid = {
    initialize(options) { callbackInit = options },
    render(id, code, callback) {
      callbackCalls.push({id, code})
      callback('<svg data-fallback-render="1"></svg>')
    }
  }
  const pre = makePre('graph LR; X-->Y')
  const count = await api.renderMermaid(makeRoot([pre]))
  assert(count === 1, `expected 1 block, got ${count}`)
  assert(callbackCalls.length === 1, `expected render callback API to be used once, got ${callbackCalls.length}`)
  assert(pre.innerHTML.includes('<svg data-fallback-render="1">'), `fallback SVG missing: ${pre.innerHTML}`)
  assert(callbackInit && callbackInit.startOnLoad === false && callbackInit.securityLevel === 'strict',
    `initialize must set startOnLoad=false and securityLevel=strict: ${JSON.stringify(callbackInit)}`)
})

await testAsync('renderMermaid regression: non-renderAsync Promise render resolves/rejects without hanging', async () => {
  // Modern v10+ API: run() exists and render(id, code) returns a Promise;
  // the third parameter is a container, so no callback/container may be passed.
  const modernCalls = []
  win.mermaid = {
    initialize() {},
    run() {},
    render(id, code) {
      modernCalls.push({id, code, argCount: arguments.length})
      if (code.includes('BROKEN')) return Promise.reject(new Error('modern render rejected'))
      return Promise.resolve({svg: '<svg data-modern-render="1"></svg>'})
    }
  }
  const modernOk = makePre('graph LR; MODERN_OK-->B')
  const modernBad = makePre('BROKEN modern render')
  const modernOk2 = makePre('graph LR; MODERN_OK2-->C')
  const modernCount = await withTimeout(api.renderMermaid(makeRoot([modernOk, modernBad, modernOk2])), 1500,
    'modern renderMermaid')
  assert(modernCount === 3, `expected 3 modern blocks processed, got ${modernCount}`)
  assert(modernCalls.length === 3, `expected 3 render(id, code) calls, got ${modernCalls.length}`)
  for (const call of modernCalls) {
    assert(call.argCount === 2, `modern render must be called with exactly (id, code); got ${call.argCount} args`)
  }
  assert(modernOk.innerHTML.includes('<svg data-modern-render="1">'), `modern resolved block must be SVG: ${modernOk.innerHTML}`)
  assert(modernOk.className.includes('wiz-gfm-mermaid-rendered'), `rendered class missing: ${modernOk.className}`)
  assert(modernBad.textContent === 'BROKEN modern render', `rejected block must preserve source: ${JSON.stringify(modernBad.textContent)}`)
  assert(modernBad.className.includes('wiz-gfm-mermaid-error'), `rejected block must carry error class: ${modernBad.className}`)
  assert(modernBad.className.includes('wiz-gfm-mermaid-rendered') === false,
    `rejected block must not be marked rendered: ${modernBad.className}`)
  assert(modernOk2.innerHTML.includes('<svg data-modern-render="1">'), `later block must still render: ${modernOk2.innerHTML}`)

  // v10-style build without run(): render returns a thenable; the legacy
  // branch must adopt its resolve/reject instead of discarding the Promise.
  win.mermaid = {
    initialize() {},
    render(id, code) {
      if (code.includes('BROKEN')) return Promise.reject(new Error('thenable render rejected'))
      return Promise.resolve({svg: '<svg data-thenable="1"></svg>'})
    }
  }
  const thenableOk = makePre('graph LR; THENABLE_OK-->B')
  const thenableBad = makePre('BROKEN thenable')
  const thenableCount = await withTimeout(api.renderMermaid(makeRoot([thenableOk, thenableBad])), 1500,
    'thenable renderMermaid')
  assert(thenableCount === 2, `expected 2 thenable blocks processed, got ${thenableCount}`)
  assert(thenableOk.innerHTML.includes('<svg data-thenable="1">'), `thenable resolved block must be SVG: ${thenableOk.innerHTML}`)
  assert(thenableBad.textContent === 'BROKEN thenable', `thenable rejected block must preserve source: ${JSON.stringify(thenableBad.textContent)}`)
  assert(thenableBad.className.includes('wiz-gfm-mermaid-error'), `thenable rejected block must carry error class: ${thenableBad.className}`)
  assert(thenableBad.className.includes('wiz-gfm-mermaid-rendered') === false,
    `thenable rejected block must not be marked rendered: ${thenableBad.className}`)

  // Legacy render returning SVG text directly still succeeds.
  win.mermaid = {
    initialize() {},
    render() { return '<svg data-return-string="1"></svg>' }
  }
  const stringPre = makePre('graph LR; STRING-->B')
  const stringCount = await withTimeout(api.renderMermaid(makeRoot([stringPre])), 1500, 'string renderMermaid')
  assert(stringCount === 1 && stringPre.innerHTML.includes('<svg data-return-string="1">'),
    `string-returning render must succeed: count=${stringCount}, html=${stringPre.innerHTML}`)
})

await testAsync('renderMermaid skips already rendered blocks', async () => {
  let called = 0
  win.mermaid = {
    initialize() {},
    renderAsync() {
      called++
      return Promise.resolve('<svg></svg>')
    }
  }
  const pre = makePre('already rendered')
  pre.className = 'wiz-gfm-mermaid wiz-gfm-mermaid-rendered'
  pre.innerHTML = '<svg></svg>'
  const count = await api.renderMermaid(makeRoot([pre]))
  assert(count === 0, `already rendered block must be skipped, got count ${count}`)
  assert(called === 0, 'renderAsync must not be called for already rendered blocks')
})

if (failed > 0) {
  console.error(`FAIL gfm-render: ${failed} failed, ${passed} passed`)
  process.exit(1)
}
console.log(`PASS gfm-render: ${passed} checks passed`)
