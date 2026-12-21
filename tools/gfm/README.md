# WizNotePlus GFM 兼容模式渲染层（tools/gfm）

默认关闭的全局「GFM 兼容模式」使用离线打包的 micromark + GFM 扩展解析 Markdown，
CommonMark 规范以 0.31.2 为准；`window.__wizGfmMode` 关闭时旧渲染路径保持逐字节不变。
本目录存放构建脚本、规范单测、glue 单测与标记约定说明。

## 文件与依赖

| 路径 | 说明 |
| --- | --- |
| `share/files/wizeditor/dependency/gfm/micromark-gfm.min.js` | 离线 IIFE bundle（browser / es2017 / minify），暴露 `window.WizMicromarkGfm` |
| `share/files/wizeditor/dependency/gfm/THIRD_PARTY_LICENSES.txt` | 26 个打包依赖的完整 MIT 许可文本 |
| `share/files/wizeditor/wizGfmRender.js` | glue 层：纯 ES2017 IIFE，暴露 `window.WizGfmRender` |
| `tools/gfm/src/entry.js` | bundle 入口，导出 10 个 micromark/GFM API |
| `tools/gfm/build.mjs` | esbuild 构建脚本（两遍构建，生成 bundle 与许可清单） |
| `tools/gfm/package.json` / `package-lock.json` | 仅构建期依赖，锁定精确版本 |
| `tools/gfm/test/commonmark-spec.test.mjs` | CommonMark 0.31.2 规范单测（652 例） |
| `tools/gfm/test/gfm-render.test.mjs` | glue 层 + GFM/公式/mermaid 单测 |
| `tools/gfm/test/fixtures/commonmark-0.31.2-spec.json` | 官方规范用例（固定文件） |

锁定的已发布版本（计划里的 `gfm-table@2.1.3`、`task-list-item@2.1.1`、`strikethrough@2.1.2`、
`autolink-literal@2.1.1` 在 npm registry 不存在，改用各包已发布最新版）：

| 包 | 版本 |
| --- | --- |
| `micromark` | `4.0.3` |
| `micromark-extension-gfm-table` | `2.1.2` |
| `micromark-extension-gfm-task-list-item` | `2.1.0` |
| `micromark-extension-gfm-strikethrough` | `2.1.0` |
| `micromark-extension-gfm-autolink-literal` | `2.1.0` |
| `micromark-extension-gfm-tagfilter` | `2.0.0` |
| `esbuild`（dev） | `0.28.2` |
| `playwright-core`（dev） | `1.66.1` |

`build.mjs` 的 esbuild `onResolve` 插件强制 `decode-named-character-reference` 走纯查表入口
`index.js`（其 `browser` 导出在加载时调用 `document.createElement`，会导致无 DOM 沙箱失败）；
bundle 仍为 `platform: browser`、`format: iife`、`target: es2017`、`minify`。

## 构建与测试

在仓库根执行：

```sh
# 重新构建 bundle 与 THIRD_PARTY_LICENSES.txt（需要 node_modules）
cd tools/gfm && npm ci && node build.mjs && cd ../..

# 以下测试全部离线，不需要 node_modules
node --check share/files/wizeditor/wizGfmRender.js
node tools/gfm/test/commonmark-spec.test.mjs
node tools/gfm/test/gfm-render.test.mjs
```

- 规范单测：无 DOM/require/process 的 `node:vm` 沙箱中执行 bundle，验证 10 个导出；
  CommonMark 0.31.2 652/652 例与官方期望逐字节一致。
- glue 单测：`node:vm` 中依次执行 bundle 与 `wizGfmRender.js`（最小 `window`/`document` stub），
  覆盖表格/对齐、任务列表复选框、删除线、扩展自动链接、tagfilter 9 个标签、
  `@@WIZMATH...@@` 公式占位、mermaid fence、flow/seq/sequence/普通代码 fence class、
  `[toc]` 占位与 `tocReady` 产物、未启用 footnote、CommonMark 自定义 scheme、
  `renderMermaid` 懒加载/失败保留源码/`render` 回调兼容等。

## 标记约定（Markup contract）

`share/files/wizeditor/wizEditorForMac.js` 的阅读渲染链路为：

```text
T.markdownConvert() → window.prettyPrint?.() → T.tocRender() → T.flowRender()
  → T.sequenceRender() → codeCore.on({body, readOnly: true}, callback)
```

其中 `markdownConvert` 内部顺序：`tocReady(b)` → 公式抽取 → `makeHtml(b)` →
空 `td/th` 补 `<br>` 与连续 `<br>` 整理 → `tocFixForCode(A)` → 还原公式 →
`beforeMarkdownRender` 回调 → `T.xssFilter(A)` → 写入 `container.innerHTML`。

调查旧 markdown-js `Extra` 转换器（`wizEditorForMac.js` 约 char 839500 处）得到的旧标记约定：

1. **围栏代码（fenced code）**
   - 旧的 highlighter 规则：```` ``` ```` 数量超过 50 时用 `prettify`，否则用 `codeMirror`。
   - `prettify` 分支：有语言时输出
     `<pre class="prettyprint linenums"><code class="language-<lang>">escaped</code></pre>`；
     无语言时输出 `<pre><code>escaped</code></pre>`；缩进代码块为 `<pre><code>...</code></pre>`。
   - `codeMirror` 分支输出
     `<div class="wiz-code-container" contenteditable="false" data-mode="<lang>" data-theme="<theme>">` +
     `<textarea readonly style="display:none;">source</textarea></div>`，随后由 `codeCore.on` 转成 CodeMirror。
   - 旧转换器把 `flow` / `seq` / `sequence` 语言围栏输出为
     `<pre><textarea readonly style="display:none;" class="language-flow|seq|sequence">escaped source</textarea></pre>`；
     `flowRender` 取 `.language-flow` 的父 `pre`，读其中 `textarea` 的 `.val()` 后画 SVG，
     `sequenceRender` 同理识别 `.language-sequence` 与 `.language-seq`。`tocFixForCode` 会去掉
     `<textarea>...</textarea>` 里的 `(#wizToc)`，避免流程图/时序图源码里的 `[toc](#wizToc)` 被误改。
   - 旧转换器没有 mermaid 约定。GFM glue 为 mermaid fence 输出
     `<pre class="wiz-gfm-mermaid">escaped source</pre>`；**不带** `prettyprint`、`language-*` 或 `<code>`，
     因此 Google Code Prettify 与 `codeCore` 都不会处理它，留给 `renderMermaid` 替换为 SVG。

2. **GFM glue 的代码围栏映射**（`wizGfmRender.js` 的 `mapCodeFences`）
   - 普通有语言围栏 → 旧 `prettify` 约定：
     `<pre class="prettyprint linenums"><code class="language-<lang>">escaped</code></pre>`。
     下游 `prettyPrint()` 会高亮，产生 `<span class="...">` 高亮片段；需要 `xssFilter` 保留
     `pre.class` 与 `code.class`（旧转换器本来就会产出这些 class）。
   - 无语言围栏与缩进代码 → `<pre><code>escaped</code></pre>`（不添加任何 class）。
   - `flow` / `seq` / `sequence`（info 大小写不敏感，class 归一为小写）→ 旧 textarea 约定，供旧
     `flowRender` / `sequenceRender` 直接消费；需要 `xssFilter` 保留 `pre > textarea[readonly][style][class]`。
   - `mermaid`（info 大小写不敏感）→ `<pre class="wiz-gfm-mermaid">escaped source</pre>`；需要
     `xssFilter` 保留 `pre.wiz-gfm-mermaid` 的 class，且 `renderMermaid` 用 `textContent` 读取已反转义的源码。
   - micromark 对代码正文已做 HTML 转义（`<` → `&lt;`，`&` → `&amp;` 等），正则只处理
     `<pre><code class="language-...">...</code></pre>` 结构，不会误改正文。

3. **标题 id 与 `[toc]` 占位**
   - `tocReady` 在 `makeHtml` 前把整行 `[toc]`（允许前后空格）改写为 `[toc](#wizToc)`：
     旧实现正则为 `/(^[ ]*)(\[toc])([ ]*(\n|$))/gim`。
   - GFM glue 输出 `<p><a href="#wizToc">toc</a></p>`；原始 `[toc]`（未经过 `tocReady`）则保持
     `<p>[toc]</p>` 文本，不生成 TOC。
   - `tocRender` 自己遍历 `h1..h6` 并为每个标题写入唯一 `id="wiz-toc-<index>-<hash>"`，再生成
     `<a class="wiz_toc hN" href="#<id>">标题文本</a>` 放入 `<div class="wiz_toc_layer">`，插到
     `a[href="#wizToc"]` 之前并隐藏该锚点。因此 **glue 不需要也不应该给标题加 id**；
     micromark 输出 `<h1>Title</h1>`（无 id），`tocRender` 会自行补齐。

4. **公式占位**
   - 旧 `markdownConvert` 在 `makeHtml` 前用 `codeRanges` 跳过围栏/行内代码，把 `$...$`、`$$...$$`、
     `\(...\)`、`\[...\]`、`\begin{...}...\end{...}` 抽取为 `@@WIZMATH<id>@@`（若原文已含
     `@@WIZMATH`，则标记追加 `_` 直到不冲突，例如 `@@WIZMATH_3@@`），`makeHtml` 后再还原为公式源码。
   - GFM glue 保持这些占位为普通文本：在段落、列表、表格单元格中不被强调、不自动链接。
   - 公式在 `tocFixForCode` 之后、`xssFilter` 之前还原，因此 `tocFixForCode` 看到的仍是占位文本。

5. **footnote**
   - bundle 不包含、glue 不启用 `micromark-extension-gfm-footnote`。
   - 无定义的 `[^1]` 保持文本 `<p>...[^1]...</p>`，不产生 `<sup>` / footnote 结构。
   - 若源码另有 `[^1]: note`，CommonMark 核心会按普通 link reference definition 处理（这是
     CommonMark 0.31.2 语义，不是 footnote），仍不会产生任何 footnote 专用 DOM。

## 安全分工

- CommonMark 0.31.2 规范包含任意 URI scheme 与原始 HTML；为保持 652/652 规范输出，glue 调用
  micromark 时固定使用 `allowDangerousHtml: true` 与 `allowDangerousProtocol: true`。
- `GfmTagfilterHtml` 只按 GFM 规范转义 9 个危险标签（`script`、`iframe`、`style`、`textarea`、
  `title`、`xmp`、`noembed`、`noframes`、`plaintext`），把 `<tag` 变成 `&lt;tag`，其余原始 HTML 继续透传。
- **glue 层不做协议过滤或 HTML sanitize**（不改变 `javascript:` 等 href 的输出），最终 DOM 安全由既有
  `markdownConvert` 末尾的 `T.xssFilter(A)` 负责：它在 `beforeMarkdownRender` 之后、写入
  `container.innerHTML` 之前执行，按既有白名单剥离危险协议/属性，同时必须保留 GFM 所需标记：
  `table/thead/tbody/tr/th/td` 的 `align`、`del`、任务列表 `<input type="checkbox" disabled checked>`、
  `pre.prettyprint.linenums`/`code.language-*`、flow/seq/sequence 的 `pre > textarea`、`pre.wiz-gfm-mermaid`。
- mermaid 以 `securityLevel: 'strict'` 初始化，`renderMermaid` 只把 mermaid 返回的 SVG 写入占位
  `<pre>`，单图失败时回退为纯文本源码并加 `wiz-gfm-mermaid-error`，异常不向调用方抛出。

## 许可

- micromark 及全部 GFM 扩展为 MIT 许可；完整许可文本与包清单见
  `share/files/wizeditor/dependency/gfm/THIRD_PARTY_LICENSES.txt`（由构建脚本从打包依赖生成）。
- 浏览器端不依赖 `node_modules`，不访问网络/CDN；运行期只需已提交的 `micromark-gfm.min.js` 与许可文件。
- `wizGfmRender.js` 为本项目 glue 源码，不包含第三方代码。
