# WizNote Next (PC Client Skeleton — Phase 0 + Phase 1)

基于架构设计文档落地的 PC 端客户端工程骨架：

- `crates/note-core/`：平台无关的 Rust 核心层（后期可通过 UniFFI 复用至现有原生 Android Compose 客户端）
  - `sql/schema.sql`：本地 SQLite Schema（`knowledge_bases`、`sync_cursors`、`folders`、`tags`、`note_tags`、`notes` 复合主键 `(kb_id, note_id)`、`resources`、`pending_ops` 含 `idempotency_key` 与退避重试、`notes_fts` 中文 `trigram` 全文检索）
  - `src/sync.rs`：完整的 `SyncAdapter` trait（含目录、标签、回收站恢复、乐观锁与幂等键）
  - `src/adapters/wizserver.rs`：前期兼容 Docker `wizserver`（个人库 + `GET /as/user/groups?kbType=group` + `READER` 只读校验 + `html_legacy` 保护）
  - `src/adapters/custom.rs`：后期自研 Server 适配器骨架
  - `src/facade.rs`：粗粒度 `NoteCoreFacade`（供 Tauri 2 IPC 与未来 UniFFI 共享）
- `apps/desktop/`：Tauri 2 + React + TypeScript + CodeMirror 6 + `markdown-it` 桌面端
  - 默认开启「单换行换行（breaks）」开关，可随时在严格 CommonMark 与单换行 `<br>` 间切换
  - 长 URL 自动 `overflow-wrap: anywhere`，不再横向裁切
  - 历史 HTML 笔记默认只读，支持一键「另存为 Markdown 副本」
- `shared/fixtures/markdown/cases.json`：PC / Android 共享的 Markdown 渲染 golden 测试集

## 本地运行

### 仅预览桌面端 UI（无需 Rust）
```bash
cd apps/desktop
npm install
npm run dev
```

### 完整 Tauri 2 桌面端（需安装 Rust 工具链与系统 WebView 依赖）
```bash
cd apps/desktop
npm install
npm run tauri dev
```
