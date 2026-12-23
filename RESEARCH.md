# 自建服务器与多平台打包说明

本仓库 `main` 分支基于 WizNotePlus 2.12.0
（`3cae06f`），包含自建（私有）服务器 TLS 修复与 Linux / Windows / macOS
三平台 CI 打包。上游项目见 <https://github.com/altairwei/WizNotePlus>。

## 1. 自建服务器 TLS 修复

**问题**：原版只在 macOS 上对 `QSslSocket` 放宽校验（`src/main.cpp:180`，
位于 `#ifdef Q_OS_MAC` 内）。Linux/Windows 连接使用自签证书的私有服务器时
TLS 握手失败，客户端随后静默回退到官方 `https://as.wiz.cn`，出现
`new server "https://kshttps0.wiz.cn"` / `Cannot sync`。另外
`WizKMSyncThread::isOnline()` 原来用裸 `QTcpSocket` 探测服务器，不遵循系统
代理设置。

**修复**：

- 新增 `src/WizPrivateCa.h`：把自建服务器 TLS 证书以 PEM 字符串形式编入二进制。
- `src/main.cpp` 启动时无条件
  `QSslConfiguration::defaultConfiguration().addCaCertificates(...)`，
  登录/同步直接信任该 CA，不再需要全局 `VerifyNone` 或 HTTP 代理。
- 同时支持运行时覆盖：把新的 PEM 放到 `~/.wiznote/private-ca.pem` 即可，
  不必重新编译；适用于证书轮换或换服务器。
- `src/sync/WizKMSync.cpp:227` 的 `isOnline()` 改为通过
  `QNetworkAccessManager` 发请求，遵循系统代理与 TLS 配置。

**换用自己的自建服务器**：

1. 用 `openssl s_client -showcerts` 或服务端 CA 文件取到服务器证书 PEM。
2. 替换 `src/WizPrivateCa.h` 中的 `WIZ_PRIVATE_SERVER_CA_PEM`（或在目标机器上
   写入 `~/.wiznote/private-ca.pem`）。
3. 重新编译；登录框选择「登录到私有服务器/WizBox」，服务器地址填
   `https://<host>:<port>`（必须带 `https://` 前缀，见上游 issue #264）。

## 2. 全平台 CI 打包

工作流：`.github/workflows/build-multi-platform.yml`（push 到 `main`、标签 `v*` 或手动
`workflow_dispatch`），job 为 `linux`（ubuntu-22.04）、`windows`
（windows-2022）、`macos`（macos-15-intel）、`android`（ubuntu-latest），产物通过
`actions/upload-artifact` 上传：

- Linux：`WizNotePlus-<version>-linux-x86_64`（AppImage）
- Windows：`WizNotePlus-<version>-windows-x64`（zip，`bin/` + `share/`）
- macOS：`WizNotePlus-<version>-macos-x86_64`（dmg + zip）
- Android：`WizNotePlus-<version>-android-release`（Release APK，源码位于 `android/`；未配置 `ANDROID_KEYSTORE_*` Secrets 时自动回退为 debug keystore 签名以保证可直接安装）

### Linux AppImage

linuxdeployqt 在本项目的 ubuntu-22.04 runner 上会静默失败（缺 Qt 库和
plugins）。因此由 `.ci/bundle-linux-appdir.sh` 手工打包：

- 用 `qmake -query` 取 `QT_INSTALL_LIBS` / `QT_INSTALL_PLUGINS`，复制
  `platforms`、`xcbglintegrations`、`platforminputcontexts`、`imageformats`、
  `iconengines`、`printsupport`、`sqldrivers`、`bearer`、`egldeviceintegrations`
  等 plugins。
- 对 `WizNotePlus`、`QtWebEngineProcess` 和 `*.so*` 迭代 `ldd`，把非 glibc、
  非 GPU 驱动的依赖复制到 `usr/lib`，并校验所有 ELF 无 `not found`。
- 在 `usr/bin/qt.conf` 和 `usr/libexec/qt.conf` 各放一份：

  ```ini
  [Paths]
  Prefix=..
  Data=.
  Libraries=lib
  LibraryExecutables=libexec
  Plugins=plugins
  Translations=translations
  ```

  Qt 5.15 的 QtWebEngine 通过 `DataPath + "/resources"` 找
  `qtwebengine_resources.pak`，通过 `TranslationsPath + "/qtwebengine_locales"`
  找语言 pak，通过 `LibraryExecutablesPath` 找 `QtWebEngineProcess`。
  `Prefix=..` 相对 `usr/bin` 得到 `usr`，因此 `Data=.` 落到 `usr/resources`。
  Qt 5.15 不读 `QTWEBENGINE_RESOURCES_PATH` / `QTWEBENGINE_LOCALES_PATH`，
  `AppRun` 只设置 `LD_LIBRARY_PATH` 与 `QTWEBENGINEPROCESS_PATH`。

### Windows zip

- vcpkg 优先使用 `C:\vcpkg`（否则 `VCPKG_ROOT`），使用 Ninja generator。
- `cmake --install` 后 `windeployqt --release`，补 OpenSSL 1.1.1w 运行时 DLL 与
  VC143 CRT，压缩 `stage/bin` 与 `stage/share`。

### macOS

- 编译静态 Crypto++；`macdeployqt` 生成 `.app`（含 20 个 frameworks、
  QtWebEngineProcess helper 及 WebEngine 资源）；`ditto` 出 zip、`hdiutil` 出 dmg
  （卷内带 `/Applications` 链接）。

## 3. 本机验证情况

- **Linux**：`unzip -t` 通过；解压后 `--appimage-extract` 成功；
  `usr/lib` 202 项、plugins 10 类、53 个 `qtwebengine_locales/*.pak`；
  带 `LD_LIBRARY_PATH=usr/lib` 时主程序、`QtWebEngineProcess` 及全部插件
  `ldd` 无 `not found`；Xvfb 下运行 `AppRun` 进程存活，可见主窗口。
  Xvfb 无 GLX 时会打印 `QXcbIntegration: Cannot create platform OpenGL context`，
  桌面环境不受此限制。
- **Windows**：内层 zip 通过 `unzip -t`（1528 个文件）；扫描 66 个 PE 的导入表，
  非系统 DLL 均在包内（Qt5Core/Gui/Widgets/Network/Svg/WebEngine 系列、
  QtWebEngineProcess、icudtl.dat、qtwebengine_resources.pak、WebEngine locales、
  OpenSSL、VC CRT）。未在真实 Windows 上启动运行。
- **macOS**：zip/dmg 通过 `unzip -t` 与 `7z l` 校验；`.app` 含
  `Contents/MacOS/WizNotePlus`（Mach-O x86_64）、`Resources/qt.conf`、
  QtWebEngineCore/QtWebEngine/QtWebEngineWidgets/QtWebChannel 等 frameworks、
  `Helpers/QtWebEngineProcess.app`、WebEngine 资源与 PlugIns。未在真实 macOS
  上启动运行。

## 4. 关键文件

| 路径 | 说明 |
|---|---|
| `src/WizPrivateCa.h` | 内嵌私有服务器 CA 证书 PEM |
| `src/main.cpp` | 启动时安装私有 CA（含 `~/.wiznote/private-ca.pem` 覆盖） |
| `src/sync/WizKMSync.cpp` | `isOnline()` 改用 `QNetworkAccessManager` |
| `.ci/bundle-linux-appdir.sh` | Linux AppDir 依赖收集、Qt plugins、qt.conf、校验 |
| `.github/workflows/build-multi-platform.yml` | 三平台 CI 构建与产物上传 |
| `.ci/conanbuildinfo.cmake` | CI 用的 Conan 空配置 |
| `cmake/Findcryptopp.cmake` | Crypto++ 查找模块 |

## 5. 已知注意事项

- 同一账号在本地以「官方服务」登录过之后，客户端会拒绝切换到企业服，
  需清理本地该账号数据（或换账号/配置目录）。
- 异常退出后可能残留单实例 socket（`/tmp/Special-Message-for-WizNote-SingleApplication`
  等），会导致新进程只打印连接失败后退出；测试前先清理。
- 自建服务器登录响应中的 `kbServer` 会按请求参数 `srcHost` 生成，服务器地址要用
  客户端实际能访问的地址填写。
