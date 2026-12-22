import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(__dirname, '../../..');

function loadBrowserScript(relPath, sandbox) {
    const abs = path.join(repoRoot, relPath);
    const code = fs.readFileSync(abs, 'utf8');
    vm.runInContext(code, sandbox, { filename: abs });
}

const sandbox = vm.createContext({
    console,
    setTimeout,
    clearTimeout,
    document: {
        currentScript: null,
        getElementsByTagName: () => [],
        getElementById: () => null,
        addEventListener: () => {}
    },
    window: {}
});
sandbox.window = sandbox;
sandbox.window.__wizGfmMode = true;

loadBrowserScript('share/files/wizeditor/dependency/gfm/micromark-gfm.min.js', sandbox);
loadBrowserScript('share/files/wizeditor/wizGfmRender.js', sandbox);
loadBrowserScript('share/files/wizeditor/wizSplitView.js', sandbox);
loadBrowserScript('share/files/wizeditor/wizStandardMdCodec.js', sandbox);

// 1. Verify Standard Markdown Golden Vectors via WizGfmRender
const goldenMd = [
    '# 架构设计',
    '',
    '包含行内公式 $E=mc^2$、相对图片 ![架构图](index_files/img_20261222_a1b2c3.webp) 与 [设计稿](index_files/spec.pdf)。',
    '',
    '```kotlin',
    'val map: List<Map<String, Int>> = emptyList()',
    'val html = "<div class=\\"a\\">ok</div>"',
    '```',
    '',
    '```mermaid',
    'graph TD',
    '  A[PC] --> B[Standard MD]',
    '  C[Android] --> B',
    '```',
    '',
    '| 端 | 标准 |',
    '| --- | --- |',
    '| PC | GFM |',
    '| Android | GFM |',
    '',
    '- [ ] 待办一',
    '- [x] 已完成'
].join('\n');

const rendered = sandbox.window.WizGfmRender.renderMarkdown(goldenMd);
assert.ok(rendered.includes('<h1>架构设计</h1>'), 'renders H1');
assert.ok(rendered.includes('src="index_files/img_20261222_a1b2c3.webp"'), 'preserves relative image path');
assert.ok(rendered.includes('href="index_files/spec.pdf"'), 'preserves relative attachment link');
assert.ok(rendered.includes('<pre class="wiz-gfm-mermaid">'), 'maps mermaid block');
assert.ok(rendered.includes('<table>'), 'renders GFM table');
assert.ok(rendered.includes('type="checkbox"'), 'renders GFM task list');
assert.ok(rendered.includes('&lt;Map&lt;String, Int&gt;&gt;'), 'escapes generics safely in code block');

// 2. Verify extractOutlineHeadings matches Android contract (skips Frontmatter & code fences)
const outlineSample = [
    '---',
    'title: 架构设计',
    '# YAML 注释不应进入目录',
    '---',
    '# 一级标题',
    '- [ ] 待办一',
    '## 二级标题',
    '```kotlin',
    '# 代码中的注释不应进入目录',
    '```',
    '### 三级标题'
].join('\n');

const headings = sandbox.window.WizSplitView.extractOutlineHeadings(outlineSample);
assert.equal(headings.length, 3, 'should extract exactly 3 headings');
assert.equal(headings[0].text, '一级标题');
assert.equal(headings[0].lineIndex, 4);
assert.equal(headings[1].text, '二级标题');
assert.equal(headings[1].lineIndex, 6);
assert.equal(headings[2].text, '三级标题');
assert.equal(headings[2].lineIndex, 10);

// 3. Verify STANDARD_MARKDOWN_SPEC.md §5 & §7 lossless Round-Trip (all 6 Golden Vectors)
const codec = sandbox.window.WizStandardMdCodec;
const goldenVectors = [
    {
        name: '1. YAML Frontmatter + comment',
        md: '---\ntitle: 架构设计\n# yaml comment\ntags: [pc, android]\nstarred: true\n---\n\n# 正文标题'
    },
    {
        name: '2. HTML / generics code preservation',
        md: '```kotlin\nval html = "<div class=\\"a\\">hi</div>"\nval map: List<Map<String, Int>> = emptyList()\nval ok = a && b < c\n```'
    },
    {
        name: '3. Blank lines & indentation preservation',
        md: '段落一\n\n\n    4 空格缩进代码\n- 外层列表\n    - 嵌套缩进保留'
    },
    {
        name: '4. Math & Mermaid raw text',
        md: '行内 $E=mc^2$\n\n$$\n\\sum_{i=1}^{n} x_i\n$$\n\n```mermaid\ngraph TD\n  A --> B\n```'
    },
    {
        name: '5. Relative resource paths',
        md: '![架构图](index_files/img_20261222_a1b2c3.webp) 与 [设计稿](index_files/spec.pdf)'
    },
    {
        name: '6. Task list preservation',
        md: '- [ ] 待办一\n- [x] 已完成\n    - [ ] 子待办'
    }
];

for (const vec of goldenVectors) {
    const wrapped = codec.wrapMarkdownAsWizHtml('golden.md', vec.md);
    const unwrapped = codec.extractMarkdownFromWizHtml(wrapped);
    assert.equal(unwrapped, vec.md, `Round-trip failed for ${vec.name}`);
}

// Verify task checkbox toggle only changes target line
const toggled = codec.toggleTaskCheckbox(outlineSample, 5);
assert.ok(toggled.includes('- [x] 待办一'), 'toggles target task line');
assert.equal(
    toggled.replace('- [x] 待办一', '- [ ] 待办一'),
    outlineSample,
    'task toggle must not modify any other byte'
);

// Verify §4 standard image filename format
const imgName = codec.generateStandardImageFileName('image/jpeg', new Date(2026, 11, 22, 8, 30, 5), 'a1b2c3');
assert.equal(imgName, 'img_20261222_083005_a1b2c3.jpg');

// Verify §3 Frontmatter parsing preserves known and unknown custom fields
const fm = codec.parseFrontmatter(
    '---\ntitle: 架构设计\n# yaml comment\ntags: [pc, android]\nstarred: true\naliases: [spec]\n---\n# 正文'
);
assert.equal(fm.hasFrontmatter, true);
assert.equal(fm.fields.title, '架构设计');
assert.deepEqual(Array.from(fm.fields.tags), ['pc', 'android']);
assert.equal(fm.fields.starred, true);
assert.equal(fm.customFields.aliases, '[spec]');
assert.equal(fm.body, '# 正文');

console.log('standard-md-interop.test.mjs: ALL PASSED');
