# WizNote 双端通用标准 Markdown 规范（v1.0）

> 适用范围：PC 端 `awangbrace/WizNotePlus` 与安卓端 `WizNoteAndroid`（当前兼容官方 `wiznote/wizserver` Docker，同时面向未来纯 Markdown 服务端平滑迁移）。

## 1. 设计原则

1. **标准 Markdown 为唯一真源**：所有 `.md` 笔记以标准 UTF-8（无 BOM）、LF（`\n`）换行的 Markdown 纯文本为唯一真实内容。
2. **HTML 仅作传输外壳**：在仍使用旧版 `wizserver` 期间，HTML 仅用于承载服务端接口协议，不得混入编辑器运行时 DOM、行内 `style` 或公式渲染产物。
3. **双端字节级可逆（Lossless Round-Trip）**：PC 端保存 → 安卓端打开保存 → PC 端重新打开，正文字符与空行保持零漂移，确保 `wiz-md-mirror` 等 Git 镜像不产生无意义 Diff。
4. **低耦合、可脱壳**：元数据与资源引用均采用纯文本可读的行业通用格式，未来替换后端时无需批量迁移转换正文。

---

## 2. 语法基线与扩展约定

| 能力 | 标准写法 | 双端要求 |
| :--- | :--- | :--- |
| 基础与 GFM 语法 | CommonMark + GFM（标题、表格、任务列表 `- [ ]` / `- [x]`、围栏代码块 ```` ```lang ````、删除线 `~~text~~`） | 双端工具栏仅插入标准语法；阅读态支持点击任务复选框直接回写源文件对应行 |
| 数学公式 | 行内 `$a^2 + b^2 = c^2$`；块级独立成行 `$$` ... `$$` | 源码保持原始 LaTeX；阅读态由 KaTeX/MathJax 渲染，**保存前必须清理渲染 DOM** |
| 图表 | 围栏代码块 ```` ```mermaid ```` | 源码保持纯文本；阅读态按需渲染，离线时优雅降级显示源码 |
| 标题与目录 | ATX 风格 `#` ~ `######`（`#` 后必须有空格） | 忽略围栏代码块和 YAML Frontmatter 内的 `#` 注释；阅读与编辑模式均支持目录跳转 |
| 禁止写入项 | 私有 HTML 标签、行内 `style="..."`、`<font>`、WizNote 专有 `wiz_*` 属性 | 新建与编辑 `.md` 笔记时禁止生成 |

---

## 3. YAML Frontmatter 元数据规范

为避免未来替换 `wizserver` 时丢失数据库中的标签、星标、时间戳等元数据，双端统一支持文档顶部的标准 YAML Frontmatter（可选，不强制为旧笔记自动注入）：

```yaml
---
title: 示例技术笔记
tags: [android, markdown, architecture]
starred: true
created: 2026-12-22T08:30:00+08:00
updated: 2026-12-22T09:15:00+08:00
---
```

### 双端处理规则
- **识别条件**：必须位于文件第 1 行，以单独一行的 `---` 开始，至下一个单独一行的 `---`（或 `...`）结束。
- **编辑态**：原样保留在源码顶部，不改动用户手写的未知自定义字段（如 `aliases`、`source`、`status`）。
- **阅读态**：解析为顶部可折叠的轻量属性卡片（不渲染成水平分割线和错乱段落）。
- **目录提取**：跳过 Frontmatter 区间，防止 YAML 注释被误识别为一级标题。

---

## 4. 图片与附件资源规范

1. **相对路径强制规范**：
   - 图片统一写为 `![描述](index_files/<filename>)`
   - 附件链接统一写为 `[文件名](index_files/<filename>)`
   - 禁止写入绝对服务器地址（如 `https://120.26.116.164:9005/...`）或超大 Base64 内联图。
2. **文件命名规范**：
   - 粘贴或上传图片时自动生成安全 ASCII 文件名：`img_<yyyyMMdd_HHmmss>_<6位短哈希>.<ext>`（无空格、无中文特殊符号），避免跨平台路径编码问题。
3. **图片体积建议**：
   - 截图与拍照上传前在客户端做适度压缩（优先 WebP 或质量 85% 的 JPEG/PNG，长边超过 2048px 时等比缩放），兼顾移动端弱网加载和服务端/Git 镜像体积。

---

## 5. `wizserver` HTML 传输外壳无损契约

在兼容官方 `wizserver` 期间，PC 端与安卓端对 `.md` 笔记必须执行统一的封包（Wrap）与解包（Unwrap）规则：

### 5.1 封包规则（Markdown → Wiz HTML）
1. 将换行统一规范为 `\n`（LF）。
2. 按 `\n` 逐行切分：
   - 非空行：`<div>{escapeHtml(line)}</div>`
   - 空行：`<div><br/></div>`
3. HTML 转义仅处理 4 个基础字符：`&` → `&amp;`，`<` → `&lt;`，`>` → `&gt;`，`"` → `&quot;`（保留普通空格与缩进，不转成 `&nbsp;` 以外的冗余实体）。
4. 包裹标准极简文档头：
   ```html
   <!DOCTYPE html>
   <html>
   <head>
   <meta charset="utf-8"/>
   <title>{escapeHtml(title)}</title>
   </head>
   <body>
   ...
   </body>
   </html>
   ```

### 5.2 解包规则（Wiz HTML → Markdown）
1. 提取 `<body>...</body>` 内容（若无 `<body>` 标签则直接使用全文），移除 `<script>` 与 `<style>` 块。
2. 若正文被单个 `<pre>...</pre>` 包裹（兼容部分历史客户端），直接取内部文本反转义后返回。
3. 若存在 `<div>` / `<p>` 块级包装，先去除标签之间的排版换行符，再依次将 `<div><br/></div>`、`<p><br/></p>`、`<br/>`、`</div>`、`</p>` 等闭合块转换为单个 `\n`。
4. 剥离残留 HTML 标签后，最后执行 `unescapeHtml`（将 `&lt;`、`&gt;`、`&quot;`、`&#39;`、`&nbsp;`、`&amp;` 还原，确保代码块中的泛型 `<T>` 或 HTML 示例完整无损）。
5. 统一换行符为 `\n`，仅移除最后由最末 `</div>` 产生的 1 个多余尾换行。

---

## 6. 冲突检测与未来后端解耦边界

### 6.1 双端保存前冲突检测
- 保存前先拉取远端轻量元数据（`/ks/note/info/:kbGuid/:docGuid`），比对 `dataModified` 与本地打开该笔记时记录的基准时间戳。
- 若远端更新更晚，**禁止静默覆盖**，统一弹出三选一处理：
  1. `另存为冲突副本`（标题追加 ` (冲突副本 YYYY-MM-DD HH:mm)`）
  2. `覆盖服务端`
  3. `拉取最新版本`

### 6.2 客户端同步适配层（Sync Adapter）抽象
PC 端与安卓端均建议将同步逻辑收口到独立接口，与编辑器、本地缓存（SQLite/Room）、目录树和搜索完全解耦：

```text
NoteSyncAdapter:
  - listCategories()
  - listNotes(category, sinceVersion)
  - fetchNote(id) -> { meta, markdown, assets }
  - saveNote(id, meta, markdown, baseModified) -> Conflict | Saved
  - uploadAsset(noteId, filename, bytes) -> relativePath
  - deleteNote(id)
```

后续替换 `wizserver`（无论是自研轻量同步服务、WebDAV/S3 还是开源 Markdown 后端），双端只需新增一个 `NoteSyncAdapter` 实现，上层 UI 和本地笔记格式零改动。

---

## 7. 双端互操作验收测试向量（Golden Test Cases）

PC 端与安卓端每次修改转换器后，均应通过以下 6 组 Round-Trip 回归验证（`unwrap(wrap(md)) == md`）：

1. **YAML Frontmatter + 注释**：顶部含 `---` 块且内部含 `# comment`，验证正文无损且目录不误抓 YAML 注释。
2. **HTML / 泛型代码保护**：围栏代码块内包含 `<div class="a">`、`List<Map<String, Int>>` 与 `a && b < c`，验证解包后符号 100% 还原。
3. **空行与缩进保留**：连续双空行、4 空格缩进代码块、嵌套列表缩进，验证双端互存后无空行塌陷或多余空行。
4. **数学公式与 Mermaid**：行内 `$E=mc^2$`、多行 `$$` 公式块与 `mermaid` 流程图，验证保存后不含 MathJax/KaTeX 渲染残留。
5. **相对资源路径**：`![架构图](index_files/img_20261222_a1b2c3.webp)` 与 `[设计稿](index_files/spec.pdf)`，验证双端正常解析且不改写路径。
6. **任务列表互操作**：`- [ ] 待办` 与 `- [x] 已完成` 在阅读态点击切换后，仅改动目标行字符，其余全文字节不变。
