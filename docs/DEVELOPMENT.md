# 开发与复刻指南

[← 返回首页](../README.md) · [隐私与数据](PRIVACY.md)

## 1. 准备环境

| 工具 | 要求 |
| --- | --- |
| Git | 用于克隆与提交 |
| JDK | 21；Gradle 运行时使用它，应用 Java 源码目标为 17 |
| Android SDK | Platform **37.2**、Build Tools **37.0.0**、Platform Tools |
| Gradle | 使用仓库的 Wrapper，无需全局安装 |
| Python | 3.11+；多语言检查、测试素材和发布脚本需要 |
| Node.js | 运行内置扩展的检查脚本时需要 |
| GitHub CLI | 发布到自己的 GitHub Releases 时需要，先执行 `gh auth login` |

建议通过 Android Studio SDK Manager 安装 SDK；使用命令行时，对应包为：

```bash
sdkmanager "platform-tools" "platforms;android-37.2" "build-tools;37.0.0"
```

在 Android Studio 中将 Gradle JDK 指向 JDK 21。命令行需要设置 `JAVA_HOME`、`ANDROID_HOME`；SDK 位置也可由 Android Studio 写入本机 `local.properties`。不要提交 `local.properties`。

`env.sh` 是原开发环境的路径快捷脚本，包含本机路径。新环境请自行配置环境变量。

## 2. 克隆与第一次运行

直接开发上游：

```bash
git clone https://github.com/xurdinge/veil.git
cd veil
```

如果准备维护自己的版本，先在 GitHub [创建 Fork](https://github.com/xurdinge/veil/fork)，然后克隆自己的仓库：

```bash
git clone https://github.com/<你的用户名>/veil.git
cd veil
git remote add upstream https://github.com/xurdinge/veil.git
```

Windows PowerShell：

```powershell
$env:JAVA_HOME = '你的 JDK 21 目录'
$env:ANDROID_HOME = '你的 Android SDK 目录'
.\gradlew.bat :app:assembleDebug
```

macOS / Linux：

```bash
export JAVA_HOME="你的 JDK 21 目录"
export ANDROID_HOME="你的 Android SDK 目录"
chmod +x gradlew
./gradlew :app:assembleDebug
```

构建结果为 `app/build/outputs/apk/debug/app-debug.apk`。在 Android Studio 的 Device Manager 创建并启动专用 x86_64 模拟器，然后运行 app，或指定模拟器序列号安装：

```bash
adb devices
adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5554 shell am start -n app.veil/.BrowserActivity
```

将 `emulator-5554` 替换为实际模拟器序列号。界面自动化只在模拟器执行；真机仅覆盖安装与只读核验。相机不是必需硬件，没有相机仍可通过相册扫码。

## 3. Fork 后需要修改什么

在 [`app/build.gradle.kts`](../app/build.gradle.kts) 修改更新仓库：

```kotlin
buildConfigField("String", "UPDATE_REPOSITORY", "\"你的用户名/veil\"")
```

该仓库需公开，并提供发布脚本生成的更新附件。应用更新只认签名与当前安装一致的 APK。

当前包名是 `app.veil`。只修改更新仓库与签名即可维护同包名 Fork，但无法与上游包并存，也通常无法互相覆盖安装。若要更改包名，需同时核对更新清单校验、发布脚本、测试与组件引用；本指南的命令均按原包名编写。

当前仓库尚未为自有代码指定开源许可证。Fork 与本地构建步骤不代表额外的再分发授权；公开分发或复用代码前需确认授权，内置第三方组件另按上游许可处理。

## 4. 配置自己的发布签名

当前 release 构建沿用本机 debug 签名。维护自己的发布渠道时，请创建并长期保留专用签名，勿将密钥、密码或 GitHub 凭据提交到仓库。

例如在仓库之外创建签名文件，密码由 `keytool` 交互询问：

```bash
keytool -genkeypair -v -keystore /你的私有目录/veil-release.jks -alias veil -keyalg RSA -keysize 3072 -validity 10000
```

在 `android { ... }` 内添加发布签名配置，并在现有 `buildTypes.release` 中替换签名引用：

```kotlin
signingConfigs {
    create("release") {
        storeFile = file(providers.environmentVariable("VEIL_KEYSTORE").get())
        storePassword = providers.environmentVariable("VEIL_STORE_PASSWORD").get()
        keyAlias = providers.environmentVariable("VEIL_KEY_ALIAS").get()
        keyPassword = providers.environmentVariable("VEIL_KEY_PASSWORD").get()
    }
}

// 在已有的 buildTypes.release 中替换原 signingConfig：
// signingConfig = signingConfigs.getByName("release")
```

这些环境变量需在运行 Gradle 前设置；`VEIL_KEYSTORE` 使用密钥文件绝对路径。可通过本机环境或 CI 密钥提供，避免将密码写进命令历史。后续版本必须沿用同一密钥，丢失密钥将无法覆盖更新已有安装。

## 5. 检查与构建

多语言与扩展检查：

```bash
python tools/check_locales.py
node tools/test_sniffer.cjs
node tools/test_identity.cjs
```

Gradle 检查与 release 构建（以下是 PowerShell 写法，macOS / Linux 改用 `./gradlew`）：

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
```

| 变体 | ABI | 产物 |
| --- | --- | --- |
| debug | arm64-v8a、x86_64 | `app/build/outputs/apk/debug/app-debug.apk` |
| release | arm64-v8a | `app/build/outputs/apk/release/app-release.apk` |

扫码、会话隔离、下载、导出、多语言切换等原生验证位于 `app/src/androidTest`。先构建测试 APK：

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest
```

然后仅在专用模拟器运行所需测试，例如验证六语言切换、持久化与标签会话保留：

```bash
adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5554 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5554 shell am instrument -w -e class app.veil.browser.LanguageSupportTest app.veil.test/app.veil.VeilTestRunner
```

部分测试会清空测试安装的下载和私密空间，勿指向真机。涉及界面变动时，另核验深浅色、大字体与横屏。新增应用文案必须按 [AGENTS.md](../AGENTS.md) 同步六份资源，使用语义资源编号与 `tr(R.string.…, args)`。

`VeilTestRunner` 在界面测试期间临时关闭真实自动检查，结束后恢复原偏好，避免常规回归访问外网。自动检查测试使用隔离设置与本地传输替身；真实更新检查仍需显式传入相应用例参数。

测试素材重建按需执行：

```bash
python -m pip install Pillow qrcode imageio-ffmpeg
python tools/generate_scan_fixtures.py
python tools/generate_download_fixtures.py
```

更新校验的 APK 测试素材由 Gradle 自动生成，不含私有发布密钥。

## 6. 发布自己的应用更新

1. 确认 `UPDATE_REPOSITORY` 指向自己的公开仓库，并已登录 GitHub CLI。
2. 修改 `versionName` 与递增 `versionCode`；保持发布签名一致。
3. 写好发布说明 `release-notes.md`，完成上面的检查和 release 构建。
4. 提交并推送源码，确保工作区干净。

```bash
git add <本次修改的文件>
git commit -m "Release the next version"
git push origin main
python tools/publish_release.py --notes-file release-notes.md --draft
```

脚本从构建配置读取版本和仓库，检查 APK 的包名、版本、ARM64 架构与签名有效性，然后创建 `v<versionName>` 草稿，上传：

| 附件 | 用途 |
| --- | --- |
| `veil-arm64-v8a.apk` | 可安装的 release APK |
| `update.json` | 版本、最低系统要求、下载地址、大小与 SHA-256 |
| `SHA256SUMS` | 供手动核验 APK 的 SHA-256 |

在 GitHub Releases 中检查草稿并发布为最新正式版本。也可省略 `--draft` 直接发布。每个版本使用新标签；APK、更新清单与源码必须对应同一版本。

脚本默认读取 `ANDROID_HOME` 或 `local.properties`；也可用 `--sdk <SDK目录>`、`--gh <gh可执行文件>` 显式指定。脚本验证签名有效性，**与上一版签名保持一致仍由发布者负责**；客户端会再次检查签名是否匹配。

## 7. 源码导览

| 位置 | 内容 |
| --- | --- |
| `app/src/main/java/app/veil/browser/` | Gecko 会话、标签、资源发现与浏览器标识 |
| `app/src/main/java/app/veil/core/` | 内核设置、搜索、菜单模型与多语言 |
| `app/src/main/java/app/veil/entry/` | 系统快捷方式、文字选择与分享的一次性入口 |
| `app/src/main/java/app/veil/ui/` | Compose 界面与播放器控件 |
| `app/src/main/java/app/veil/scan/` | 相机与图片识别 |
| `app/src/main/java/app/veil/download/` | 加密存储、媒体规划、下载与导出 |
| `app/src/main/java/app/veil/vault/` | 私密空间与密钥保护 |
| `app/src/main/java/app/veil/update/` | Releases 更新与安装校验 |
| `app/src/main/assets/extensions/` | 内置 uBlock Origin 与 Veil 辅助扩展 |
| `app/src/main/res/values*/` | 六种界面语言资源 |
| `app/src/test/`、`app/src/androidTest/` | JVM 与模拟器验证 |
| `tools/` | 本地检查、素材生成与发布工具 |

系统快捷方式的图标别名关联、文字交付边界及未来应用锁的接入约定见[系统级入口](SYSTEM-ENTRIES.md)。

## 8. 维护依赖与常见问题

**首次构建很慢或下载失败**：首次需要获取 Gradle、AndroidX 和 GeckoView 等依赖。检查 Google Maven、Maven Central、Mozilla Maven 与 Wrapper 下载地址的连通性；配置见 `settings.gradle.kts` 与 `gradle/wrapper/gradle-wrapper.properties`。不要通过关闭 TLS 校验解决证书问题。

**找不到 SDK 或 Java 版本不符**：核对 `JAVA_HOME` 指向 JDK 21，`ANDROID_HOME` 指向 SDK 根目录，并确认安装的是 `platforms;android-37.2`。可用 `gradlew --version` 核对运行 Gradle 的 Java。

**覆盖安装失败**：优先检查包名、签名、版本号与 ABI。release 仅支持 ARM64；x86_64 模拟器使用 debug。不同密钥的同包名 APK 不能直接覆盖，不要为验证 Fork 而卸载真机上的原应用。

**更新内核**：GeckoView 安全修复需更新 `app/build.gradle.kts` 中的 `geckoVersion`、重新验证和发版。仓库当前依赖版本不代表自动跟随上游。构建检查该版本和网站存储适配的模拟器验证摘要；更新后按[存储结构自检](SITE-DATA-AND-DOWNLOADS.md#gecko-升级门槛)生成新的通过证明。失败时不能构建正式包或通过应用内更新校验。

按网站清理依赖内置辅助扩展的父进程接口 `site-data/api.js`，使用 Gecko 的 `PrincipalsCollector` 和精确主体清理 API；不能改为全局清除 DOM 存储，否则可能同时删除扩展规则。升级内核时运行 `CookiePolicyTest`、`node tools/test_backup_cookies.cjs` 和 `node tools/test_site_data.cjs`，核验普通、分区、私密与扩展数据的边界。`app/src/debug/assets/extensions/ublock/veil-cookie-fixture.*` 仅用于验证扩展存储保留，不进入 release 包。

`CookieStartupTest` 的准备和核验需在两次独立的 instrumentation 进程中执行：分别指定 `cookie_startup_phase=prepare` 与 `cookie_startup_phase=verify`，对应 `prepareStartupData` 和 `verifyColdStartupCleanup`，两次之间停止应用进程。普通测试运行会跳过这两个分阶段用例，核验阶段负责恢复原设置。

**更新 uBlock Origin**：源代码已包含组装好的资源，首次构建不必重拉。设置中的原生广告拦截页通过内置 uBO 后台桥接操作上游 dashboard 接口。`preBuild` 会检查接口及已审阅模块摘要；升级后若约定变化会立即失败，需审阅构建脚本并运行桥接及模拟器回归。生成方式、许可和数据边界见[原生广告拦截设置](ADBLOCK.md)。需要升级时运行：

```bash
python -I tools/build_ublock.py --version 1.76.4
```

将版本替换为目标版本。脚本经 jsDelivr 获取源码，按上游 Firefox 构建流程组装，并保留本项目的本地修改及默认中文、移动广告、应用横幅规则。生成后检查差异并重新验证。
