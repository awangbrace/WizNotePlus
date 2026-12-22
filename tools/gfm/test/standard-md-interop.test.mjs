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

console.log('standard-md-interop.test.mjs: ALL PASSED');
