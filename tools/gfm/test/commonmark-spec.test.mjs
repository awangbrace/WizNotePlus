#!/usr/bin/env node
// CommonMark 0.31.2 spec conformance test for the bundled micromark core.
// Runs fully offline against the committed build artifact; no node_modules needed.
import fs from 'node:fs'
import path from 'node:path'
import vm from 'node:vm'
import {fileURLToPath} from 'node:url'

const here = path.dirname(fileURLToPath(import.meta.url))
const repoRoot = path.resolve(here, '../../..')
const bundlePath = path.join(repoRoot, 'share/files/wizeditor/dependency/gfm/micromark-gfm.min.js')
const fixturePath = path.join(here, 'fixtures/commonmark-0.31.2-spec.json')

const EXPECTED_EXPORTS = [
  'micromark',
  'gfmTable',
  'gfmTableHtml',
  'gfmTaskListItem',
  'gfmTaskListItemHtml',
  'gfmStrikethrough',
  'gfmStrikethroughHtml',
  'gfmAutolinkLiteral',
  'gfmAutolinkLiteralHtml',
  'gfmTagfilterHtml'
]

// Official CommonMark spec test comparison normalizes line endings only; we keep
// any void-element/whitespace normalization trivial because micromark emits the
// canonical HTML expected by the spec. Raw byte equality is also reported.
function normalizeHtml(html) {
  return html
    .replace(/\r\n?/g, '\n')
    .replace(/<br\s*\/>/g, '<br>')
    .replace(/<hr\s*\/>/g, '<hr>')
    .replace(/<img([^>]*?)\s*\/>/g, '<img$1>')
}

if (!fs.existsSync(bundlePath)) {
  console.error(`FAIL: bundle not found: ${bundlePath} (run: node tools/gfm/build.mjs)`)
  process.exit(1)
}

const bundleSource = fs.readFileSync(bundlePath, 'utf8')
// Sandbox with only standard JS globals: no require, no process, no DOM.
const context = vm.createContext({}, {name: 'wiz-gfm-sandbox'})
const hostGlobals = vm.runInContext(
  '({require: typeof require, process: typeof process, document: typeof document, window: typeof window, self: typeof self})',
  context
)
for (const [name, type] of Object.entries(hostGlobals)) {
  if (type !== 'undefined') {
    console.error(`FAIL: sandbox unexpectedly exposes host global ${name} (${type})`)
    process.exit(1)
  }
}
vm.runInContext(bundleSource, context, {filename: 'micromark-gfm.min.js', timeout: 10000})

const api = vm.runInContext('globalThis.WizMicromarkGfm', context)
if (!api || typeof api !== 'object') {
  console.error('FAIL: globalThis.WizMicromarkGfm was not defined by the bundle')
  process.exit(1)
}
const missing = EXPECTED_EXPORTS.filter((name) => typeof api[name] !== 'function')
if (missing.length > 0) {
  console.error(`FAIL: missing exports in globalThis.WizMicromarkGfm: ${missing.join(', ')}`)
  process.exit(1)
}
const extra = Object.keys(api).filter((name) => !EXPECTED_EXPORTS.includes(name))
if (extra.length > 0) {
  console.error(`FAIL: unexpected exports in globalThis.WizMicromarkGfm: ${extra.join(', ')}`)
  process.exit(1)
}
console.log(`PASS sandbox: bundle executed with only globalThis (no require/process/DOM); ${EXPECTED_EXPORTS.length} exports present`)

const spec = JSON.parse(fs.readFileSync(fixturePath, 'utf8'))
if (!Array.isArray(spec) || spec.length !== 652) {
  console.error(`FAIL: expected 652 CommonMark 0.31.2 spec examples, got ${Array.isArray(spec) ? spec.length : typeof spec}`)
  process.exit(1)
}

const options = {allowDangerousHtml: true, allowDangerousProtocol: true}
let passed = 0
let rawExact = 0
const failures = []
for (const example of spec) {
  let actual
  try {
    actual = api.micromark(example.markdown, options)
  } catch (error) {
    failures.push({example: example.example, section: example.section, error})
    continue
  }
  if (actual === example.html) rawExact++
  if (normalizeHtml(actual) === normalizeHtml(example.html)) {
    passed++
  } else {
    failures.push({example: example.example, section: example.section, actual, expected: example.html})
  }
}

if (failures.length > 0) {
  for (const failure of failures.slice(0, 20)) {
    console.error(`FAIL example ${failure.example} (${failure.section})`)
    if (failure.error) {
      console.error(`  error: ${failure.error && failure.error.message}`)
    } else {
      console.error(`  expected: ${JSON.stringify(failure.expected)}`)
      console.error(`  actual:   ${JSON.stringify(failure.actual)}`)
    }
  }
  if (failures.length > 20) console.error(`... and ${failures.length - 20} more failures`)
  console.error(`FAIL: ${passed}/${spec.length} CommonMark 0.31.2 examples passed`)
  process.exit(1)
}

console.log(`PASS CommonMark 0.31.2: ${passed}/${spec.length} examples passed (${rawExact}/${spec.length} byte-exact)`)
