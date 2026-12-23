# WizNoteAndroid

适配自建 `wiznote/wizserver`（以及 `awangbrace/WizNotePlus` Markdown 工作流）的原生 Android 客户端实现（Kotlin + Jetpack Compose + Material 3 + Room + Retrofit/OkHttp）。

## 核心特性

1. **完整对接 WizServer REST API**
   - 登录认证：`POST /as/user/login`（`X-Wiz-Token` 请求头，遇到 `301` 令牌过期自动静默重登重试）
   - 目录管理：`GET /ks/category/all/{kbGuid}`、`POST /ks/category/create/{kbGuid}`
   - 笔记同步与 CRUD：`GET /ks/note/list/category/{kbGuid}`、`GET /ks/note/download/{kbGuid}/{docGuid}`、`POST /ks/note/create/{kbGuid}`、`PUT /ks/note/save/{kbGuid}/{docGuid}`、`DELETE /ks/note/delete/{kbGuid}/{docGuid}/`
   - 搜索与图片上传：`GET /ks/note/search/{kbGuid}`（支持本地 Room 离线兜底）、`POST /ks/resource/upload/{kbGuid}/{docGuid}`
2. **私有服务器 HTTPS / TLS 专项适配**
   - 默认预填服务器地址 `https://120.26.116.164:9005`（可在登录页或设置页随时修改）。
   - 支持导入/粘贴与 PC 端 `WizNotePlus` 一致的私有 CA 证书（`private-ca.pem`），同时提供仅针对当前私有服务器 IP/域名生效的自签名证书信任开关。
   - 内置 **强制使用当前地址访问知识库** 开关，解决 Docker `wizserver` 返回内网 `kbServer` 导致移动网络无法同步的问题。
   - WebView 拦截器自动携带 `X-Wiz-Token` 并复用自定义 TLS 客户端加载 `index_files/` 笔记图片。
3. **Markdown 优先编辑与离线缓存**
   - 自动识别 `.md` 笔记，支持 **阅读预览 / Markdown 源码编辑** 切换与常用语法快捷栏（标题、加粗、代码块、待办、表格、图片上传）。
   - 保存时封装为与 `WizNotePlus` 兼容的 HTML 文档结构，PC 与手机双向无损同步。
   - 使用 `EncryptedSharedPreferences` 本地加密保存登录凭据与 Token，源码中不包含任何明文密码。

## 构建 Debug APK

### 方式一：Android Studio 本地构建
1. 解压 `WizNoteAndroid.zip` 并用 Android Studio（Ladybug / 2024.2+，JDK 17）打开目录。
2. 等待 Gradle 同步完成后运行 `./gradlew assembleDebug`（或点击 Run 安装到手机）。
3. APK 输出路径：`app/build/outputs/apk/debug/app-debug.apk`。

### 方式二：GitHub Actions 自动打包
本目录已合并至 `WizNotePlus` 仓库的 [`android/`](../README.md)，由根目录的 `.github/workflows/build-multi-platform.yml`（`android` job）自动运行单元测试并构建 **Release APK**，产物以 `WizNotePlus-<version>-android-release.apk` 上传至 Artifacts（打 `v*` 标签时同时发布到 GitHub Release）。若需使用专属正式签名，可在仓库 Secrets 中配置 `ANDROID_KEYSTORE_BASE64`、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD`；未配置时自动回退使用 debug keystore 签名以确保 APK 可直接安装。

## 通用规范
- 双端通用标准 Markdown 规范见根目录 [`doc/STANDARD_MARKDOWN_SPEC.md`](../doc/STANDARD_MARKDOWN_SPEC.md)（单一真源）。
