# T4 `wizEditorForMac.js` 最小侵入补丁说明

对象文件：`share/files/wizeditor/wizEditorForMac.js`（1.2MB 单行压缩 webpack bundle，
实际 8 行；下文 “char” 为 UTF-8 字符偏移，修改前基线坐标）。

补丁脚本：`tools/gfm/patch-editor-bundle.mjs`

| 状态 | sha256 |
| --- | --- |
| 补丁前（上游原文） | `d0a0650bb60b69411517c449e013377dce4d0901ed678148db7aa9fe03add340` |
| 补丁后（交付状态） | `2bacf71b915342f115bfa0d9fdf8c5ace36167578230576bba339c5251628450` |

```sh
cd /home/awang/notes-plus-upstream/WizNotePlus
node tools/gfm/patch-editor-bundle.mjs            # 应用；已应用则跳过（幂等）
node tools/gfm/patch-editor-bundle.mjs --check    # 已应用且每个标记恰 1 次才 exit 0
node tools/gfm/patch-editor-bundle.mjs --revert   # 还原并与补丁前 sha256 对比
node --check share/files/wizeditor/wizEditorForMac.js
```

脚本对每个锚点断言：应用模式下原文片段出现次数必须恰为 1；`--check` 断言每个
补丁后片段出现次数恰为 1 且对应原文片段为 0；`--revert` 断言补丁后片段恰为 1，
在内存中还原并先校验 sha256：仅当还原结果与补丁前基线 `d0a0650b...` 逐字节一致时
才 `writeFileSync` 写回并 exit 0；不匹配时打印实际/期望 sha256 与 `revert: MISMATCH`
（注明 `file not written`），不写回文件并 exit 1。非“全部原文”或“全部已补丁”的
混合状态直接报错退出。

## 补丁点

共 2 处补丁，无补丁 C，无其他改动。

### 补丁 A（核心）：`markdownConvert` 的 `makeHtml` 新旧分支

原始锚点（char 278651，出现 1 次）：

```js
var A=g.makeHtml(b)
```

替换为：

```js
var A=(window.__wizGfmMode&&window.WizGfmRender&&window.WizMicromarkGfm)?window.WizGfmRender.renderMarkdown(b):g.makeHtml(b)
```

上下文核实（`markdownConvert`，char 274698 起）：

1. `b` 在进入 `makeHtml` 前已经过：
   - `E?b=S:(S=f.innerHTML,b=t.getMarkdownSrc(f))`；
   - `b=T.tocReady(b)`（`[toc]` → `[toc](#wizToc)` 等，已在 `b` 中）；
   - 围栏/行内代码范围 `codeRanges` 与公式抽取：`$...$`、`$$...$$`、`\(...\)`、
     `\[...\]`、`\begin{...}...\end{...}` 编译为 `@@WIZMATH<id>@@` 占位符
     （与原文冲突时追加 `_`），再由 `protectFormulas` 保留；
   - `_ = formulaParts.length>0` 在 `makeHtml` 前已赋值。
   因此 `b` 就是“已含 `tocReady` 结果与 `@@WIZMATH` 占位符”的 Markdown 源文本。
2. `makeHtml` 之后的所有步骤原样保留、顺序不变：
   - 空 `td/th` 插入 `<br>`：`A.replace(/<(td|th)><\/\1>/gi,"<$1><br></$1>")`；
   - 连续 `<br>` 整理为 `<span><br></span>`；
   - `A=T.tocFixForCode(A)`（跳过 textarea 内源码的 `[toc]` 修正）；
   - `_` 为真时把 `@@WIZMATH<n>@@` 还原为公式源码（`formulaParts` 随后置空）；
   - `beforeMarkdownRender` 回调；
   - `A=T.xssFilter(A)`；
   - `p[0].innerHTML=A`。
3. 变量名以 bundle 实际为准：Markdown 源为 `b`，HTML 输出为 `A`，旧转换器为 `g`，
   容器为 `f`（`do()` 中 `e.container&&(f=e.container)`，默认为 `m.body`）。
4. `window.WizMicromarkGfm` 是离线 micromark bundle 暴露的全局（`dependency/gfm/micromark-gfm.min.js`）。
   glue 的 `renderMarkdown` 依赖它；仅当 __wizGfmMode、glue 与 micromark bundle 三者
   都存在时才走 GFM 分支。若 glue 已加载但 micromark bundle 加载失败，条件为假，
   回退原有 `g.makeHtml(b)`，不会因 `renderMarkdown` 抛异常而中断旧渲染。

### 补丁 B：渲染链 `sequenceRender` 之后渲染阅读模式 mermaid

原始锚点（char 274776，出现 1 次）：

```js
T.sequenceRender(),g?g.on({body:f,readOnly:!0},t):t()
```

替换为：

```js
T.sequenceRender(),window.__wizGfmMode&&window.WizGfmRender&&window.WizGfmRender.renderMermaid&&function(){try{window.WizGfmRender.renderMermaid(f)}catch(e){console.error(e)}}(),g?g.on({body:f,readOnly:!0},t):t()
```

上下文：完整链为
`T.markdownConvert(), n.prettyPrint&&n.prettyPrint(), T.tocRender(), T.flowRender(), T.sequenceRender(), <新增>, g?g.on({body:f,readOnly:!0},t):t()`。
`f` 是当前渲染容器元素（阅读模式为 `env.body`，分栏预览为 preview 容器）。
`renderMermaid(f)` 是 glue 层暴露的同步入口（内部返回 Promise，自身 catch 加载/渲染失败
并回退为保留源码、加 `wiz-gfm-mermaid-error`）；补丁的 `try/catch` 另外兜住同步异常，
只 `console.error`，不会阻断后续 `g?g.on` 与完成回调。

## 关闭/开启 guard（验收：`window.__wizGfmMode` 为假时新增路径不执行）

| 补丁点 | guard | `window.__wizGfmMode` 为假时行为 |
| --- | --- | --- |
| A `makeHtml` | `(window.__wizGfmMode && window.WizGfmRender && window.WizMicromarkGfm) ? window.WizGfmRender.renderMarkdown(b) : g.makeHtml(b)` | 条件短路为假，只调用原有 `g.makeHtml(b)`；不读取/调用 `window.WizGfmRender`；后续 `tocFixForCode`、公式还原、`beforeMarkdownRender`、`xssFilter`、`innerHTML` 全部原路径 |
| B `renderMermaid` | `window.__wizGfmMode && window.WizGfmRender && window.WizGfmRender.renderMermaid && function(){try{...}catch(e){console.error(e)}}()` | 第一项即为假，整段短路：不访问 `window.WizGfmRender`，不创建/执行函数，try/catch 与 `renderMermaid` 都不执行；随后仍执行原有 `g?g.on({body:f,readOnly:!0},t):t()` |

补充：`__wizGfmMode` 为真但 glue 脚本未加载（`WizGfmRender` 不存在）时，A 回退到旧
`g.makeHtml(b)`，B 短路跳过，不会抛错；glue 已加载但 `window.WizMicromarkGfm` 未加载
（micromark bundle 缺失）时，A 的第三个 guard 为假，同样回退 `g.makeHtml(b)`；
B 不依赖 micromark bundle，独立按自身 guard 判断。分栏预览在 `wizSplitView.js` 中已由 T3 把
mermaid 围栏替换为 `WIZMERMAID...` 占位符并在外部自行渲染，渲染后的容器中没有
`pre.wiz-gfm-mermaid`，因此 B 在分栏预览下是无害 no-op；阅读模式走 glue 产出的
`pre.wiz-gfm-mermaid`，由 B 调用 `renderMermaid(f)` 渲染。

## 兼容核查

### 1. `xssFilter` 白名单（结论：无需补丁 C）

实现位置：bundle 内 webpack 模块 137（char 178448 起，`xssFilter:function` 在 char
178579），基于 js-xss `FilterXSS`（模块 485）；默认 `whiteList` 中 `th/td/tr/thead/
tbody/tfoot` 的 `align`、`style`、`class` 通过 `onIgnoreTagAttr` 处理。

核实方式：用 `node:vm` + 替换 `n(n.s=567)` 取出模块 137，对 GFM glue 实际输出调用
`xssFilter`，结果如下（均原样保留）：

| GFM 标记 | `xssFilter` 输出（关键部分） |
| --- | --- |
| 表格对齐/样式/类 | `<th align="left">`、`<th align="right">`、`<th align="center" style="text-align:center" class="h">`、`<td align="left" style="text-align:left" class="c">`、`<td align="right">`、`<td align="center">` 全部保留 |
| 任务列表 | `<li class="task-list-item"><input type="checkbox" disabled="disabled" />`；勾选为 `disabled="disabled" checked="checked"`（`ul.contains-task-list` 的 class 也保留） |
| 删除线 | `<del>del</del>` 保留 |
| 普通带语言代码围栏 | `<pre class="prettyprint linenums"><code class="language-js">...</code></pre>` 保留；无语言/缩进代码的 `<pre><code>...</code></pre>` 保留 |
| flow/seq/sequence | `<pre><textarea style="display:none;" class="language-flow">...</textarea></pre>`：`textarea` 的 `style` 与 `class` 保留；`readonly` 属性被既有白名单剥离（旧路径同样如此；`flowRender/sequenceRender` 读取 `.val()`，不依赖 `readonly`；且 `textarea` 仍在白名单中，不会被删元素） |
| mermaid | `<pre class="wiz-gfm-mermaid">...</pre>` 的 class 保留 |
| 安全兜底（既有） | `<script>` 转义为文本、`<img src=x onerror=...>` 的 `onerror` 剥离为 `<img>`、`javascript:` href 剥离为 `<a>`（协议过滤仍在 `xssFilter`，glue 的 `allowDangerousHtml/Protocol` 只用于保证规范输出，最终写入 DOM 前经过 `xssFilter`） |

说明：`input` 不在 js-xss 默认白名单，但模块 137 已存在
`whiteList.input=["type","checked","disabled","class"]`，`element` 属性由
`onTagAttr` 对 `disabled`/`checked` 特判（输出 `disabled="disabled"`、
`checked="checked"`）；`onIgnoreTagAttr` 的 `/^(id|class|name|style|data|width|height)/i`
允许非 object 标签的 `class`/`style`/`data-*` 等，足以保留 `pre`/`code`/`table`
所需的全部属性。因此 GFM 所需标记不会被剥离，**不需要补丁 C**；关闭时过滤结果也
完全未改动。

### 2. `WizEditor.renderMarkdown` 与阅读模式路径（结论：都经过补丁 A；补丁 B 覆盖阅读模式容器）

- 分栏预览：`wizSplitView.js:1062` 调用
  `window.WizEditor.renderMarkdown(preview, prepared.markdown, finishSuccess)`。
  bundle 外层封装（约 char 1194774）的 `renderMarkdown` 转到模块 218 的
  `bt.renderMarkdown(e,t,n)`（约 char 290354），其内部调用
  `ot.do({container:e,markdownSrc:t}, callback)`；模块 217 的 `do` 设置
  `f=e.container`、`S=markdownSrc`、`E=true`，随后执行 `C()` →
  `markdownConvert()`，命中补丁 A。分栏预览的 YAML 与 mermaid 由 T3 的
  `preparePreviewSource`（`wizSplitView.js:658-704`）先行处理：剥离 frontmatter 并
  将 mermaid 围栏替换为 `WIZMERMAID...` 占位符；渲染后 T3 自行替换占位符，
  不依赖补丁 B。
- 阅读模式：`WizEditor.off` → `reader.on`，模块 548（readerCommon）在
  `reader.type===NOTE_READER_TYPE.MARKDOWN` 时调用
  `n.req.markdownRender.do({container:n.env.body, ...}, o)`（`noteSrcIsText` 时带
  `markdownSrc:n._noteTextSrc`，否则由 `getBodyTxt` 取正文），同样进入模块 217
  的 `do` → `markdownConvert`，命中补丁 A；随后链上的补丁 B 以 `f=body` 调用
  `renderMermaid(f)` 处理阅读模式 glue 产出的 `pre.wiz-gfm-mermaid`。
- `getMarkdownSrc`（模块 217）只做 `markdownPreProcess(t)`（旧表格、todo、链接、
  图片等旧标记预处理）再加 `T.getBodyTxt(t)`，不涉及 frontmatter。

### 3. frontmatter 处理结论（无旧剥离逻辑可复用；不新增阅读模式剥离）

核实结果：

1. `wizEditorForMac.js` 中没有任何 frontmatter 处理：全文 `frontmatter` 出现 0 次；
   除高亮语言表里的 `YAML` 外没有 YAML 解析/剥离代码；`getMarkdownSrc` 仅调用
   `markdownPreProcess` + `getBodyTxt`；`markdownConvert` 直接 `tocReady(b)` 后进入
   `makeHtml`。旧渲染链（关闭 GFM 模式）同样不会剥离 YAML frontmatter。
2. `src/WizFileImporter.cpp` 导入 Markdown 时逐行 `markdownLineToHtml` 转成
   `<div>...</div>`，未剥离 frontmatter（仓库内 `grep -i frontmatter` 仅命中
   `share/files/wizeditor/wizSplitView.js` 的 T3 实现）。
3. 唯一剥离逻辑在 `share/files/wizeditor/wizSplitView.js` 的
   `splitFrontmatter`/`renderFrontmatterBar`（仅用于分栏预览的属性条与预览源处理，
   属于 T3，且不在本任务 in-scope 内）。
4. GFM 分支会把 YAML 按 CommonMark 渲染；实测 glue 对
   `---\ntitle: Demo\ntags: [a, b]\n---\n# Heading\n` 输出
   `<hr />\n<h2>title: Demo\ntags: [a, b]</h2>\n<h1>Heading</h1>\n`（开头的 `---`
   是 thematic break，`title`/`tags` 行被收尾的 `---` 变成 setext H2）。旧
   markdown-js 路径同样不剥离，按旧转换器规则显示这些行。

因此：阅读模式没有“旧剥离逻辑”可复用；本补丁在补丁 A 的 GFM 分支前**没有**新增
frontmatter 剥离，保持“关闭=旧行为、开启=CommonMark + GFM 渲染”的约定，避免只在
GFM 分支改变阅读模式对 YAML 的展示语义。分栏预览的 frontmatter 属性条仍由 T3 的
`splitFrontmatter` 在调用 `WizEditor.renderMarkdown` 前剥离预览源。若后续产品要求
阅读模式也隐藏/展示 frontmatter 属性，需修改 `wizGfmRender.js` 或阅读加载链路
（out-of-scope，已向 captain 报告，不在本补丁内处理）。

## 验证记录

全部在 `/home/awang/notes-plus-upstream/WizNotePlus` 执行：

| 命令 | 结果 |
| --- | --- |
| `node --check tools/gfm/patch-editor-bundle.mjs` | exit 0 |
| 补丁前 `node tools/gfm/patch-editor-bundle.mjs --check` | exit 1（期望：尚未应用） |
| `node tools/gfm/patch-editor-bundle.mjs`（首次，应用新补丁） | exit 0，sha256 由 `d0a0650b...` 变为 `2bacf71b...` |
| `node tools/gfm/patch-editor-bundle.mjs`（重复） | exit 0，打印 `already applied, skipping (idempotent)`，sha256 不变 |
| `node tools/gfm/patch-editor-bundle.mjs --check` | exit 0，两个补丁标记各 1 次 |
| `node --check share/files/wizeditor/wizEditorForMac.js` | exit 0 |
| 标记计数（`WizGfmRender.renderMarkdown(` / `WizGfmRender.renderMermaid&&function()` / `WizGfmRender&&window.WizMicromarkGfm`） | 1 / 1 / 1，exit 0 |
| `node tools/gfm/patch-editor-bundle.mjs --revert` | exit 0，打印还原后 sha256 与期望均为 `d0a0650b...`，`revert: MATCH` |
| 还原后 `--check` | exit 1（期望：已还原，不再视为已应用） |
| 再次 `--revert` | exit 0，already original + MATCH（幂等） |
| 重新应用（交付状态） | exit 0，sha256 `2bacf71b...`；`--check` exit 0，`node --check` exit 0 |
| 哈希不匹配 revert 安全测试（临时目录副本，伪造 `ORIGINAL_SHA256` 后对已补丁 bundle 执行 `--revert`） | exit 1；打印 `after revert=d0a0650b...`、`expected=1111...`、`revert: MISMATCH (...; file not written)`；文件 sha256 保持 `2bacf71b...` 未被写回 |

交付状态：`share/files/wizeditor/wizEditorForMac.js` 保持已补丁（sha256
`2bacf71b915342f115bfa0d9fdf8c5ace36167578230576bba339c5251628450`）；
`tools/gfm/patch-editor-bundle.mjs` 与 `tools/gfm/PATCH_NOTES.md` 为新增。
