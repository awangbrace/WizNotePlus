# Changelog

本项目遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/) 规范，版本号遵循 [语义化版本 2.0.0（SemVer）](https://semver.org/lang/zh-CN/)。
仓库唯一版本真源为根目录 [`VERSION`](VERSION)，发布标签格式为 `v<MAJOR>.<MINOR>.<PATCH>`（预发布为 `v<MAJOR>.<MINOR>.<PATCH>-<label>.<N>`）。

## [2.14.2] - 2027-01-02

### Fixed
- **修复 WizServer 共享外链生成 404 错误**（同步发布 `WizNote Next PC next-v0.1.2`）：
  - `WizServerAdapter::create_share_link` 与 `revoke_share_link` 改为通过 `GET /?p=wiz&c=endpoints` 自动探测 `share_server`（默认 `{server_base}/share`，保留 HTTPS 反向代理源站），调用 WizNote 官方接口 `POST {share_server}/api/shares`（兼容 `return_code = 3373` 复用已有外链）、`PUT {share_server}/api/shares/{shareId}`（写入访问密码与有效天数）和 `DELETE {share_server}/api/shares/{shareId}`，仅在服务端返回 404/405 时回退 `/ks/share/*`。

## [2.14.1] - 2027-01-02

### Fixed
- **全端解包经典 WizNote `<div>`/`<p>` Markdown HTML 壳**（同步发布 `WizNote Next PC next-v0.1.1`）：
  - Rust `note-core`（`WizServerAdapter::looks_like_wiz_html` / `unwrap_md_html`）、Desktop Next PC（`extractWizMarkdownIfHtml` / `coreBridge.ts`）与 Android 端（`WizHtmlMarkdownConverter` / `NoteEditorScreen` / `NativeCoreRepositoryAdapter`）统一识别并解包无外层 `<html>`/`<body>` 或嵌套在 `<pre>` 内的逐行 `<div>`/`<p>` HTML 壳片段。
  - 保留普通 Markdown 中途出现的 HTML 标签（如 `# Plain Markdown\n<div>later</div>`）不被误判，并补充 Rust 与 Android 单元测试。

## [2.14.0] - 2027-01-02

### Added
- **WizNote Next PC 客户端（Tauri 2 + React + CodeMirror 6 + Rust `note-core`，`next-v0.1.0`）**：
  - 引入新一代跨平台桌面端 `wiznote-next/` 与架构文档 `doc/NEXT_PC_ARCHITECTURE.md`，支持 Windows（`.msi` / `-setup.exe` / `-portable.zip`）与 Linux（`.deb` / `.AppImage`）双平台自动打包与 Release。
  - 实现 SQLite + FTS5 全文搜索、离线队列 `pending_ops`（支持指数退避、重试/丢弃管理）、冲突副本保留与三选一冲突解决（保留本地 / 采用远端 / 两者都保留）、历史版本查看、笔记置顶、分享链接创建/撤销、资源磁盘缓存统计与清理、ZIP 批量导出及多账号免密切换（Token 存入操作系统 Keyring，磁盘 `session.json` 不落盘明文凭证）。
  - 实现 `tls_allow_fingerprint` 叶子证书 SHA-256 指纹固定校验（基于 `rustls` 自定义 `ServerCertVerifier`）与持久化恢复。
- **Android 端共享 Rust `note-core-jni` 引擎与群组知识库对齐**：
  - 集成 `note-core-jni`（`arm64-v8a` / `x86_64`）与 `NativeCoreRepositoryAdapter`，实现群组知识库（只读保护与离线缓存）、冲突解决、笔记置顶、离线队列管理、双链反链检索、历史版本查看、分享链接与全库 Markdown ZIP 导出。

### Fixed
- **多账号离线队列严格隔离**：`SqliteStore::list_pending_ops`、`list_ready_pending_ops` 与 `NoteCoreFacade::flush_pending_ops` 按当前 `account_id` 过滤，防止切换账号后跨账号提交或展示离线队列。
- **冲突处理与远端同步完善**：加固 `WizServerAdapter::fetch_note` 对 404/3001 不存在错误与 `dataVersion` 的解析、支持 409 冲突回退；已同步冲突副本丢弃时自动入队远端删除；PC 端解决冲突后自动关闭废弃标签页并触发 flush。
- **PC 端账号切换与退出清理**：切换账号/退出时重置标签页、资源 blob URL、搜索态与待同步计数，置顶列表按 `accountId` 隔离；显式退出登录同步清理当前账号的 Keyring Token；Keyring 写入失败时通过状态栏提示用户。
- **Android 端会话与附件修复**：统一 `NativeCoreRepositoryAdapter.ensureSession` 的 `accountId` 格式（`server::user` 小写）并校验 Token 变化；附件下载直连 `/ks/object/download/...` 避免误请求内联资源路径。
- **ZIP 导出重名去重修复**：双端 ZIP 导出在同目录同名且 ID 前 6 位冲突时自动循环递增后缀，避免 `ZipException: duplicate entry`。

## [2.13.3] - 2026-12-24

### Fixed
- **PC 分屏预览超时与降级提示**：`share/files/wizeditor/wizSplitView.js` 将 `RENDER_TIMEOUT_MS` 从 `6000` 调整为 `10000`，新增 `.wiz-split-fallback-notice` / `pre.wiz-split-fallback` 样式与 `renderFallbackText` 回退逻辑，渲染失败时降级显示源码文本。
- **PC 编辑器就绪保护**：`WizDocumentWebView` 在 `enableEditor` 与 `onEditorLoadFinished` 中增加 `window.__wizEditorReadyForSplit` 守卫，确保分屏预览等待 `WizEditor.on(...)` 就绪后再绑定。
- **WebEngine 放行已配置服务器自签 CA**：`WizWebEnginePage::certificateError` 仅对 `WizCommonApiEntry::asServerUrl()` 配置的相同 host/port 放行 `CertificateAuthorityInvalid`。

## [2.13.2] - 2026-12-23

### Added / Changed
- Android CI 统一切换为打包 **Release APK**（`WizNotePlus-<version>-android-release.apk`，未配置签名 Secrets 时自动回退 debug keystore 以保证可直接安装）。
- Android 首页长按目录新增「复制 / 移动到其他账号...」跨账号目录传输 UI。
- PC 端跨账号多选笔记支持批量一次打开目标库传输（`WizAccountTransfer::transferDocuments`）。

### Fixed
- 修复 PC 端阅读态、分屏预览及 Ctrl+点击 / 新标签页点击 `https://.../wapp/folder/<kbGuid>?...&docGuid=...` 笔记链接无法在客户端内打开的问题（补齐 `isOpened(kbGuid)` 校验与 `stopCurrentNavigation()` 防止死锁和页面覆盖）。
- 修复 Android 端阅读 WebView 点击 `/wapp/folder/` 与 `wiz://open_document` 笔记链接无法在 App 内跳转的问题（含 `java.net.URI` 对下划线 host 的 `rawAuthority` 解析修复），普通外链改由系统浏览器打开。
- 规范化 Android 端 `createNote`/`saveNote`/`moveNote`/`flushPendingUploads` 的目录路径并改进 PC 端 `doLocationSanityCheck`，避免缺少首尾 `/` 的剪藏目录在 PC 左侧树丢失。
- 修复 `GetParamFromWizKMURL` 子串误匹配 `kbguid=` 与 `guid=` 的隐患。

## [2.13.1] - 2026-12-23

### Fixed
- 修复 Android 端剪藏及跨账号传输的笔记在 PC 端看不到图片的问题：在 `saveNote`、`flushPendingUploads` 与 `WizAccountTransferManager` 调用 `PUT /ks/note/save` 时正确提取并上报 `index_files/` 裸文件名列表（`SaveNoteRequest.resources`），确保 `wizserver` 将图片打包进 PC 端下载的 `.ziw` 文件中。
- 新增 `AccountTransferTest.extractsBareIndexFilesResourceNames` 单元测试覆盖资源名提取逻辑。

## [2.13.0] - 2026-12-22

### Added
- **全平台客户端统一仓库**：合入原生 Android 客户端至 `android/`，统一 Linux / Windows / macOS / Android 四平台 CI 打包与 Release。
- **跨账号复制/移动（PC + Android）**：
  - PC 端新增 `WizAccountTransfer` 与 `WizAccountTransferDialog`，支持在笔记列表与文件夹右键菜单中将笔记（含图片与附件）及整个目录树复制/移动到本地其他账号。
  - Android 端新增 `SessionStore.SavedAccount` 与 `WizAccountTransferManager`，支持多账号加密保存、设置页快捷切换/移除，以及编辑器菜单内跨账号复制/移动笔记（含 `index_files/` 图片搬运）。
- **PC 端保存前远端异步冲突探测**：保存 `.md` 笔记时在网络线程异步调用 `WizKMDatabaseServer::document_getInfo`，离网时自动回退本地 DB 时间戳检查；自动保存期间不弹模态框打断输入。
- **标准 Markdown 规范落地（v1.0）**：
  - 双端实现 `NoteSyncAdapter` 与 `WizServerSyncAdapter`（`src/sync/` 与 `android/.../data/sync/`）。
  - 新增 `share/files/wizeditor/wizStandardMdCodec.js`，并在 `tools/gfm/test/standard-md-interop.test.mjs` 中覆盖 6 组 Golden Vectors Round-Trip、任务复选框单行切换、图片命名与 YAML Frontmatter 解析。
  - 统一双端图片命名（`img_<yyyyMMdd_HHmmss>_<6位短哈希>.<ext>`）与冲突副本时间戳标题格式（`(冲突副本 YYYY-MM-DD HH:mm)`）。
  - Android 上传图片支持长边超过 `2048px` 等比缩放并压缩为质量 `85%` 的 WebP。
- **正式化版本管理**：新增根目录 `VERSION`、`CHANGELOG.md` 和 `script/bump-version.sh`，`CMakeLists.txt`、`android/app/build.gradle.kts` 与 CI 工作流统一从 `VERSION` 派生版本信息与 Android `versionCode`。

### Fixed
- 修复 Android CI 构建时 `WizViewModel.kt` 缺失 `WizHtmlMarkdownConverter` import 的问题。
- 为 macOS CI 打包的 `hdiutil create` 增加重试机制，避免偶发 `Resource busy` 失败。
- 移除重复的 `android/docs/STANDARD_MARKDOWN_SPEC.md`，统一以 `doc/STANDARD_MARKDOWN_SPEC.md` 为唯一真源。

## [2.12.0-private.7] - 2026-12-22

### Added
- 首次将 `WizNoteAndroid-v1.3.3` 合并进 `WizNotePlus` 并发布包含 `.apk` 的四平台 GitHub Release。

## [2.12.0-private.1 ~ 6]

### Fixed / Added
- 私有服务器 TLS CA 信任修复与 Linux / Windows / macOS 三平台 CI 自动打包及 Release。
- GFM 标准 Markdown 默认模式、分屏目录大纲抽屉、Mermaid 与公式渲染支持。
