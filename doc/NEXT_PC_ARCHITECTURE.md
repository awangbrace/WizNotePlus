# 下一代多平台知识库客户端架构设计（兼容 wizserver & 面向自研 Server）

> 目标：抛开现有 WizNotePlus 的 Qt \+ `contenteditable` 历史包袱，构建一套**多平台统一、Local-First、标准 Markdown 为核心**的客户端；前期无缝兼容现有 Docker `wizserver`，后期可零改造切换到自研 Server。

## 1\. 设计原则

1. **核心层与平台解耦**：同步协议、TLS 证书策略、本地数据库、全文检索、Markdown 编解码、冲突处理全部沉淀到共享核心层（Rust `note-core`），UI 只负责展示与交互。  
     
2. **Local-First（本地优先）**：打开即秒开本地缓存，编辑先落盘并进入异步上传队列，断网可用；远端同步在后台增量执行。  
     
3. **标准 Markdown 唯一真源（严防有损覆盖）**：本地与自研 Server 统一存标准 `.md` \+ `assets/`；`wizserver` 历史 HTML 笔记在边界层仅做安全读取预览，编辑时显式引导「另存为 Markdown 副本」，不做静默有损双向回写。  
     
4. **多库（KB）与多账号一等公民**：从第一天起，所有表结构、路由、权限和上传队列都必须显式携带 `kb_id`（对应 `wizserver` 的 `kbGuid`）与 `account_id`，彻底隔离个人库、共享/群组库与多账号。  
     
5. **功能对齐、体验不复刻**：对齐 WizNote 的核心能力，去掉冗余入口和割裂的弹窗，重点解决分屏换行、列表缩进、长 URL 溢出、自签证书报错、全量重复同步这几个高频痛点。

## 2\. 技术栈与多平台架构

### 2.1 推荐方案：桌面 Tauri 2 \+ 共享 Rust Core \+ Android 原生 Compose

| 层级 | 技术选型 | 职责与选型理由 |
| :---- | :---- | :---- |
| 桌面端壳 | **Tauri 2** | 覆盖 **Windows / macOS / Linux**；比 Electron 轻量，比 Qt 6 维护成本低得多 |
| Android 端 | **保留现有 Kotlin / Jetpack Compose** | 原生滚动、软键盘、微信分享剪藏（`Intent.ACTION_SEND`）与 `WorkManager` 体验更优；后期通过 UniFFI 复用 `note-core` |
| iOS 端（按需评估） | Tauri 2 移动端 或 SwiftUI \+ UniFFI | 不在前期阻塞桌面与 Android 交付 |
| 共享核心 | **Rust Workspace (`note-core`)** | HTTP 客户端、自签 TLS / CA Pinning、SQLite \+ FTS5、同步引擎、上传队列、格式转换器、凭据抽象 |
| 桌面前端 UI | **React \+ TypeScript \+ Tailwind** | 桌面端三栏布局（KB/目录树 \+ 列表 \+ 编辑器） |
| 编辑器 | **CodeMirror 6**（主推） | 原生支持缩进续行、软换行、快捷键、大文件性能；配合 Live Preview 插件或双栏分屏 |
| 预览渲染 | **`markdown-it` 或 `unified/remark`** | **全平台共用同一份配置与测试用例**，统一决定 `breaks`（单换行行为）、GFM 表格/任务列表、Mermaid、TOC |

### 2.2 分层架构图

```
flowchart TB
    DesktopUI["桌面 UI 层 (Tauri 2 + React/TS)<br/>三栏布局 · CodeMirror 6 · 共享预览配置"]
    AndroidUI["Android 原生 UI 层 (Kotlin / Compose)<br/>保留现有界面 · 微信分享剪藏 · WorkManager"]
    Facade["NoteCoreFacade (粗粒度跨端接口 / UniFFI)"]
    Core["Rust Core (note-core)<br/>本地仓库 · SQLite/FTS5 · 同步调度 · 冲突管理 · 离线队列"]
    Codec["Markdown 转换边界<br/>StandardMdCodec (统一规范) · WizHtmlBridge (仅读/显式转换)"]
    Adapter["SyncAdapter Trait (统一抽象接口)"]
    Wiz["WizServerAdapter<br/>(前期：兼容现有 Docker wizserver)"]
    Custom["CustomServerAdapter<br/>(后期：自研 Server / REST 或 gRPC)"]
    Local["Local / WebDAV / S3 Adapter<br/>(可选：纯本地目录或对象存储备份)"]

    DesktopUI --> Facade
    AndroidUI --> Facade
    Facade --> Core
    Core --> Codec
    Core --> Adapter
    Adapter --> Wiz
    Adapter --> Custom
    Adapter --> Local

```

## 3\. 核心功能对齐范围（对齐 WizNote，精简去重）

| 模块 | 对齐能力 | 相比旧 WizNote 的关键改进 |
| :---- | :---- | :---- |
| 账号与凭据 | 登录/登出、多账号隔离、自签 HTTPS 证书 | 密码/Token **统一存系统凭据库**（macOS Keychain / Windows Credential Manager / Linux Secret Service / Android Keystore），禁止明文写 SQLite；TLS 自定义 CA / 指纹 Pinning 统一在 Rust HTTP 层处理 |
| 知识库与共享目录 | 个人库 \+ 群组库（`GET /as/user/groups?kbType=group`） | 显式区分 `kb_id`；`READER`（`userGroup >= 1000` 且非 Owner）自动禁用新建/编辑/上传 |
| 目录与标签 | 多级文件夹树、创建/重命名/移动、标签筛选 | 复合主键 `(kb_id, path)`、`(kb_id, tag_id)` 与 `note_tags` 关联表，不再混库 |
| 笔记编辑与预览 | Markdown 源码/分屏/预览、图片粘贴/拖拽上传 | 单一 Markdown AST 配置；长 URL 自动换行、列表自动缩进续写、明确的换行策略开关；`html_legacy` 默认只读，编辑前引导另存 Markdown 副本 |
| 附件与资源 | 图片内嵌预览、附件列表、下载/打开 | 统一资源 URI（如 `asset://<resource_id>` 或相对路径 `assets/...`），渲染时本地优先、缺失按需拉取 |
| 历史版本 | 历史列表、内容预览、差异对比、回滚恢复 | 走统一 API 客户端 \+ 缓存，不再弹内嵌网页窗口 |
| 搜索与导航 | 全局搜索、按 KB/目录/标签筛选、文档大纲 TOC | 本地 **SQLite FTS5** 毫秒级全文检索，中文明确使用 **`trigram` 分词器**（SQLite ≥ 3.34）或集成 `jieba-rs` |
| 同步与离线 | 启动静默增量同步、离线编辑、上传队列 | 按多流游标（`sync_cursors`）增量拉取；仅在内容/版本变化时写库；`pending_ops` 带幂等键与退避重试；遇远端冲突自动生成冲突副本 |
| 外部采集（二期） | 网页/微信链接剪藏、移动端系统分享导入 | 复用现有转换规范直接生成标准 `.md` 与本地图片 |

## 4\. 本地数据模型（SQLite \+ 文件系统）

* **单真源约束**：Phase 1–2 中，**SQLite \+ `note-core` 托管目录为唯一写入真源**；导出的常规 `.md` \+ `assets/` 文件仅作单向镜像供备份或外部工具（如 `pkm-agent`）只读访问。若后续需要支持外部编辑器直接修改磁盘 `.md`，再单独引入文件 `watcher + mtime/sha256` 双向回扫机制。

### 4.1 关键表设计

* **`knowledge_bases`**：`kb_id` (PK), `account_id`, `kind` (`personal` \| `group`), `name`, `server_url`, `role_level`, `is_read_only`, `last_synced_at`  
    
* **`sync_cursors`**：`(kb_id, stream_name)` (PK), `cursor_value` (`TEXT`), `updated_at`  
    
  * 说明：`wizserver` 的 `folder`、`tag`、`note`、`deleted` 各自使用独立 `version` 游标；自研 Server 则仅使用单一 `stream_name = 'global'` 存放单调递增 `seq`。


* **`folders`**：`(kb_id, path)` (PK), `account_id`, `name`, `parent_path`, `updated_at`, `is_deleted`  
    
* **`tags`**：`(kb_id, tag_id)` (PK), `account_id`, `name`, `parent_tag_id`, `version`, `is_deleted`  
    
* **`note_tags`**：`(kb_id, note_id, tag_id)` (PK)  
    
* **`notes`**：  
    
  * 复合主键：`(kb_id, note_id)`（`note_id` 优先使用客户端生成的 UUIDv7，兼容 `wizserver` 的 `docGuid`）  
      
  * 归属：`account_id`, `folder_path`, `title`, `format` (`md` \| `html_legacy`)  
      
  * 同步：`remote_version`, `local_rev`, `content_hash`, `dirty` (`0/1`), `conflict_of` (nullable)  
      
  * 状态：`is_pinned`, `is_deleted`, `created_at`, `updated_at`, `body_cached_path`


* **`resources`**：`(kb_id, note_id, name)` (PK), `local_path`, `mime_type`, `sha256`, `size`, `sync_state`  
    
* **`pending_ops`**：`op_id` (PK), `idempotency_key` (`UNIQUE`), `account_id`, `kb_id`, `entity_type` (`note`\|`folder`\|`tag`\|`resource`), `entity_id`, `op_type` (`create`\|`update`\|`delete`\|`restore`\|`move`), `payload_json`, `retry_count`, `next_retry_at`, `last_error`, `created_at`  
    
* **`notes_fts`**（FTS5 虚拟表，`tokenize = 'trigram'` 或自定义中文分词器）：索引 `kb_id`、`note_id`、`title`、`body_text`、`folder_path`、`tag_names`

## 5\. `SyncAdapter` 协议抽象（兼顾现在与未来）

核心引擎只依赖这组接口，不关心后端是 `wizserver` 还是自研 Server：

```
pub trait SyncAdapter: Send + Sync {
    // 1. 鉴权与能力探测
    async fn login(&self, req: LoginRequest) -> Result<Session>;
    async fn capabilities(&self) -> ServerCapabilities; // 游标类型、delta patch、SSE/WS 推送等

    // 2. 知识库与增量变更流
    async fn list_kbs(&self, session: &Session) -> Result<Vec<RemoteKb>>;
    async fn pull_changes(
        &self,
        kb: &RemoteKb,
        cursors: &BTreeMap<String, String>,
    ) -> Result<ChangeBatch>;

    // 3. 目录与标签变更
    async fn create_folder(&self, kb: &RemoteKb, path: &str) -> Result<()>;
    async fn rename_folder(&self, kb: &RemoteKb, old_path: &str, new_path: &str) -> Result<()>;
    async fn delete_folder(&self, kb: &RemoteKb, path: &str) -> Result<()>;
    async fn upsert_tag(&self, kb: &RemoteKb, tag: &TagUpsert) -> Result<RemoteTag>;
    async fn delete_tag(&self, kb: &RemoteKb, tag_id: &str) -> Result<()>;

    // 4. 笔记读写、回收站与冲突检测
    async fn fetch_note(&self, kb: &RemoteKb, note_id: &str) -> Result<RemoteNoteBody>;
    async fn upsert_note(
        &self,
        kb: &RemoteKb,
        note: &LocalNoteUpload,
        base_version: Option<u64>,
        idempotency_key: &str,
    ) -> Result<UpsertResult>;
    async fn delete_note(&self, kb: &RemoteKb, note_id: &str, base_version: Option<u64>) -> Result<()>;
    async fn restore_note(&self, kb: &RemoteKb, note_id: &str) -> Result<()>;

    // 5. 资源与附件
    async fn upload_resource(&self, kb: &RemoteKb, note_id: &str, res: ResourceUpload) -> Result<RemoteResource>;
    async fn download_resource(&self, kb: &RemoteKb, note_id: &str, name: &str) -> Result<Vec<u8>>;

    // 6. 历史版本
    async fn list_revisions(&self, kb: &RemoteKb, note_id: &str) -> Result<Vec<RevisionMeta>>;
    async fn fetch_revision(&self, kb: &RemoteKb, note_id: &str, rev_id: &str) -> Result<RemoteNoteBody>;
}

```

### 5.1 前期 `WizServerAdapter` 兼容要点

* **个人库 \+ 群组库路由**：个人库使用登录返回的 `kbServer`/`kbGuid`；群组库通过 `GET /as/user/groups?kbType=group` 获取列表，每条请求动态切换目标 `kbServer` 与 `kbGuid`。  
    
* **多流增量同步**：利用 `sync_cursors` 分别维护 `folder`、`tag`、`note`、`deleted` 的 `version` 游标，避免每次启动全量遍历目录和无条件覆盖本地缓存。  
    
* **旧 HTML 安全隔离**：`wizserver` 返回的 `html_legacy` 笔记只在只读预览时转换为展示视图，**禁止静默做 `HTML → Markdown → HTML` 回写**；若用户需要编辑，提供显式「另存为标准 Markdown 副本」操作并保留原稿。  
    
* **权限兜底**：同时在 UI 层与 `pending_ops` 执行前校验 `is_read_only`，杜绝只读群组误发起写入请求。

### 5.2 后期自研 Server 的演进接口建议

设计自研 Server 时直接对齐 `SyncAdapter`，只需补齐 `wizserver` 最缺失的四点：

1. **单调递增全局变更流（Change Log / Cursor）**：每个 `kb_id` 维护单调 `seq`，客户端只需 `GET /v1/kbs/{kb_id}/changes?since={seq}` 一次拉取所有目录、标签、笔记、资源增删改。  
     
2. **原生 Markdown \+ 内容寻址资源（CAS）**：正文直接存 UTF-8 `.md`，图片/附件按 `sha256` 去重存储，跨笔记引用与备份成本骤降。  
     
3. **乐观锁并发控制（`If-Match` / `base_version`）**：写入时校验版本，冲突返回 `409 Conflict` 及远端快照，客户端无缝创建冲突副本。  
     
4. **幂等键支持（`Idempotency-Key`）**：写接口原生接受客户端传入的 `idempotency_key` 与 UUIDv7 `note_id`，网络超时重试绝不重复创建笔记。

## 6\. Android 端架构兼容与代码复用策略

结论：**复用核心层（协议、同步、数据库语义、Markdown 转换），保留现有原生 Kotlin/Compose UI**，不强行用 Tauri 2 WebView 替换已跑通的原生 Android 客户端。

### 6.1 复用边界划分

| 层级 | 策略 | 原因说明 |
| :---- | :---- | :---- |
| **协议与同步层**（`SyncAdapter`、`pending_ops`、多流游标、冲突副本、`kb_id` 权限） | **必须复用 `note-core`** | 两端各自维护一套同步与冲突逻辑最容易出现行为分叉；切换自研 Server 时只需在 `note-core` 实现一次 `CustomServerAdapter` |
| **Markdown 编解码与测试集**（HTML 只读转换、标准 Markdown、GFM 规则、换行策略、图片路径） | **必须统一规范与用例** | 避免 PC 上编辑正常、Android 上打开错位或误触发重复回写 |
| **TLS 自签证书 / HTTP 客户端** | **复用 `note-core`** | 统一处理自定义 CA / 指纹 Pinning，两端行为一致 |
| **Android UI 与系统集成**（Compose 界面、软键盘、滚动、微信分享剪藏 `Intent.ACTION_SEND`、`WorkManager` 后台同步） | **保留原生 Kotlin/Compose** | 已有成熟实现且原生体验明显优于 WebView，避免重复造轮子 |

### 6.2 渐进接入步骤与 FFI 边界

1. **边界约束（现在起生效）**：开发 PC 新端时，确保 `note-core` 完全不依赖 Tauri API、浏览器 DOM 或桌面专属库。  
     
2. **零成本契约先行**：在暂不引入 Rust 交叉编译前，Android 与 PC 先共享同一份 **Markdown 转换测试集（golden fixtures）**、**SQLite 字段语义** 和 **自研 Server API 契约**。  
     
3. **封装粗粒度 `NoteCoreFacade` 再接 UniFFI**：后期用 `cargo-ndk` \+ **UniFFI** 编译出 Android `.so` 与 Kotlin 绑定时，**不要直接把底层异步 `SyncAdapter` trait 暴露给 Kotlin**，而是封装一层粗粒度的 `NoteCoreFacade`（如 `syncKb()`、`searchNotes()`、`saveNote()`、`listRevisions()`），减少跨 FFI 调用往返与类型映射复杂度，渐进替换 Android 现有的 `WizRepository` / 同步与转换层。

## 7\. 分阶段落地路线图

| 阶段 | 目标 | 交付物与验收标准 |
| :---- | :---- | :---- |
| **Phase 0：规范冻结（1 周）** | 定下契约，避免返工 | 确定 `SyncAdapter`、`NoteCoreFacade`、SQLite Schema（含 `note_tags` / `sync_cursors` / FTS5 `trigram`）、统一 Markdown 渲染测试集 |
| **Phase 1：桌面只读 MVP（2–3 周）** | 先能稳定“看和搜” | Tauri 2 桌面端 \+ `WizServerAdapter`；支持系统凭据库、自签证书、个人/群组双库浏览、多流游标同步、中文 FTS5 秒搜、标准 Markdown 预览 |
| **Phase 2：桌面编辑闭环（3–4 周）** | 日常主力替代旧 PC 端 | 接入 CodeMirror 6、分屏联动、图片粘贴/拖拽上传、离线编辑队列（幂等键 \+ 退避）、冲突副本机制、只读与 `html_legacy` 安全保护 |
| **Phase 3：完整体验与 Android 接入（4 周+）** | 多端核心统一 | 历史版本对比/回滚、标签与附件管理、回收站恢复；Android 原生 Compose 通过 UniFFI 接入 `NoteCoreFacade`（iOS 按需另行评估） |
| **Phase 4：平滑切换自研 Server** | 替换后端零痛点 | 实现 `CustomServerAdapter`，内置“从 `wizserver` 一键全量迁移到新 Server”的工具（按 `kb_id` 导出/导入 `.md` \+ `assets` \+ 元数据） |

## 8\. 避坑清单

* **不要**再在渲染器里做“半吊子补丁式换行兼容”，把换行策略明确做成全局配置（左侧 CodeMirror 6 的行高与段间距保持克制，不伪造“假空行”）。  
    
* **不要**静默把旧 `wizserver` 的复杂富文本 HTML 做 `HTML → Markdown → HTML` 双向回写，避免悄悄破坏原有表格和样式。  
    
* **不要**让前端直接拼接 `wizserver` URL 或直接持有 Token 请求图片，全部走 Rust Core 的本地资源代理/自定义协议（避免 CORS 和自签证书问题）。  
    
* **不要**把登录密码或 Token 明文存进 SQLite，统一交给系统凭据库管理。  
    
* **不要**在 `pending_ops` 里依赖“当前打开的库”，每条待上传任务必须自带 `account_id`、`kb_id` 与 `idempotency_key`。  
    
* **提前**预留加密字段与只读导出位（如后续接入本地 AI 检索 / `pkm-agent` MCP 接口时，直接读托管镜像的 `.md` 目录与 SQLite 即可，无需反爬 Server）。