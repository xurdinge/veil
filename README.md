<div align="center">

<img src="docs/assets/veil-mark.svg" width="96" height="96" alt="Veil 标志">

# Veil

**少一点打扰，多一点掌控。**

注重隐私的 Android 浏览器，以 GeckoView 为内核，内置 uBlock Origin。<br>把离线扫码、网页翻译、资源嗅探和加密下载，放进简洁的浏览体验里。

[![GitHub Release](https://img.shields.io/github/v/release/xurdinge/veil?style=flat-square&color=8c95ff)](https://github.com/xurdinge/veil/releases/latest) ![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-8c95ff?style=flat-square) ![ARM64](https://img.shields.io/badge/APK-arm64--v8a-8c95ff?style=flat-square) ![UI Languages](https://img.shields.io/badge/界面语言-6-8c95ff?style=flat-square)

**[下载安装](https://github.com/xurdinge/veil/releases/latest/download/veil-arm64-v8a.apk)** · [界面演示](#界面演示) · [快速开始](#快速开始) · [复刻与构建](#复刻与构建) · [隐私说明](docs/PRIVACY.md)

</div>

## 为什么选择 Veil

- **过滤打扰**：内置完整 uBlock Origin，预置中文、移动广告与应用横幅规则，无需另装扩展。
- **让数据留在设备上**：不保存浏览历史、不恢复旧标签；扫码与翻译在本机处理，下载文件加密保存。
- **从发现到保存**：按当前标签嗅探图片与媒体，直接看缩略图、预览、选清晰度，再下载与导出。
- **按自己的习惯使用**：可拖动菜单、快捷搜索缩写、切换浏览器标识，以及六种界面语言；不依赖 Google 服务。

## 界面演示

<table>
  <tr>
    <td align="center"><a href="docs/assets/home.png"><img src="docs/assets/home.png" width="240" alt="深色首页：搜索框与示例收藏"></a><br><b>专注浏览</b><br>搜索与收藏，简单直达</td>
    <td align="center"><a href="docs/assets/sniffer.png"><img src="docs/assets/sniffer.png" width="240" alt="嗅探面板：媒体缩略图、分类与深度滑杆"></a><br><b>发现资源</b><br>缩略图、预览与三档深度</td>
    <td align="center"><a href="docs/assets/downloads.png"><img src="docs/assets/downloads.png" width="240" alt="下载管理：分类标签与已完成的示例文件"></a><br><b>加密下载</b><br>分类管理，按需导出</td>
  </tr>
  <tr>
    <td align="center"><a href="docs/assets/menu.png"><img src="docs/assets/menu.png" width="240" alt="分页菜单与底部固定操作"></a><br><b>常用功能随手可及</b><br>分页菜单与固定操作</td>
    <td align="center"><a href="docs/assets/customize.png"><img src="docs/assets/customize.png" width="240" alt="自定义菜单：分页格子、固定行与可添加区域"></a><br><b>菜单由你安排</b><br>拖动交换，空位保留</td>
    <td align="center"><a href="docs/assets/personalization.png"><img src="docs/assets/personalization.png" width="240" alt="个性化设置：语言、主题、菜单与软件图标"></a><br><b>统一的个性化设置</b><br>语言、主题、菜单与图标</td>
  </tr>
</table>

<details open>
<summary><b>操作演示 · 调整菜单位置并撤销</b></summary>

<p align="center">
  <img src="docs/assets/menu-demo.gif" width="300" alt="实录：打开菜单第二页、进入自定义菜单、拖动交换位置、撤销并返回">
</p>

</details>

以上为 Android 模拟器实拍与操作录屏，使用本地生成的示例资源；点击截图可看大图。[素材说明](docs/assets/README.md)

## 功能一览

| 功能 | 可以做什么 |
| --- | --- |
| 浏览与拦截 | GeckoView 160、uBlock Origin 1.76.4；原生设置管理规则列表、自定义规则、信任网站与更新，保留原有 uBO 面板。[桥接与许可说明](docs/ADBLOCK.md)。HTTPS 优先，可选严格 HTTPS、安全浏览与加密 DNS。 |
| 快捷搜索 | 内置多种搜索引擎，也可自定义；输入缩写加空格临时切换，例如 `b 关键词` 使用 Bing。 |
| 系统入口 | 长按桌面图标新建标签、扫码或直接搜索；支持选中文字「用 Veil 搜索」和分享文字到 Veil，统一打开普通标签。[入口与数据处理](docs/SYSTEM-ENTRIES.md) |
| 离线扫码 | CameraX + zxing-cpp；相机、相册、网页图片均可识别，支持多码点选；先查看结果，再决定打开或复制。 |
| 网址二维码 | 菜单可添加、网页链接长按和分享面板均可生成；白底黑码、临时提亮屏幕，图片保存到对应的加密下载目录。[使用与数据处理](docs/QR-CODES.md) |
| 网页翻译 | Gecko 本地整页翻译，支持动态内容；源语言、目标语言直接选择，语言包可主动安装并查看进度。 |
| 阅读模式 | 本机提取正文、七档字号、行距与版心、配色与分页、图片缩放；支持离线朗读、暂停与语速，退出恢复原页位置。 |
| 网页工具 | 页内查找、50%–200% 页面缩放；网站信息面板可调整当前标签的 JavaScript、有声自动播放与浏览器标识。 |
| 收藏与标签 | 收藏分组、标签筛选、关闭其他或右侧标签；支持地址栏滑动切换、边缘导航和音量键翻页。 |
| 加密备份 | 收藏与设置使用独立口令加密，可换设备预览、合并或替换恢复；私密收藏、网站标识和保留网站的登录 Cookie 可选包含。[格式说明](docs/backup-format.md) |
| 资源嗅探 | 当前标签与 iframe 的图片、视频、音频及文件；基础／标准／深入三档，可关闭自动嗅探；发现资源后可自动显示应用内悬浮按钮，小图与图标默认折叠。 |
| 下载与导出 | 普通文件、HLS、DASH、独立音视频轨与直播；加密保存、续传、分类、多选管理，支持媒体转封装、导出进度和普通下载完成后自动导出。 |
| 媒体预览 | 图片、音视频及 Android 11+ 的 PDF；倍速、滑动快进快退、长按加速、亮度和音量手势，各手势可独立关闭；横屏等比完整显示，支持应用内小窗、系统画中画和可选后台音频。 |
| 字幕与音频导出 | 嗅探独立字幕、HLS/DASH 文字轨，支持手动绑定、加密保存和 CC 字幕样式；视频旁导出同名 SRT，可无损导出 M4A、MP3 或 WebM 音频。[支持范围与验证](docs/SUBTITLES-AND-AUDIO.md) |
| 私密空间 | 暗号入口、独立 Cookie 容器、加密收藏与下载；可选强生物识别解锁，离开应用自动锁定，不把私密入口放进普通菜单。 |
| 自动清除 | 离开后立即或延迟清除，可选择熄屏清除；一键清除保留菜单和外观偏好。 |
| 自定义菜单 | 1–3 页，每页 2×4 格，另有底部固定行；拖动或点按调整，最多撤销 20 步，支持恢复默认。 |
| 浏览器标识 | 手机、桌面与自定义预设；全局默认、当前标签临时切换或主动记住网站，切换后自动刷新。 |
| 个性化 | 经典与玻璃风格、墨水屏模式、Android 12+ 整页黑白双色、深浅主题、自定义菜单、8 款预设及自定义软件图标；六种界面语言。 |
| 设置搜索 | 设置页右上角搜索功能名称，直接定位到对应设置项；使用协议和隐私政策可在关于页离线查看。 |
| 应用更新 | 默认前台自动检查并提示新版，可关闭；自动测速选择下载镜像、失败切换，支持手动及自定义镜像；校验 APK 后交给系统安装。 |

翻译首次使用需要下载语言包。媒体能否嗅探、预览和导出取决于网站、格式与授权，DRM 内容不支持下载或录制。切换浏览器标识不会改变 Gecko 内核。

[外观、墨水屏与阅读模式的使用方式 →](docs/APPEARANCE.md)

## 快速开始

### 安装使用

1. 从 [最新 Release](https://github.com/xurdinge/veil/releases/latest) 下载 `veil-arm64-v8a.apk`，在 Android 8.0 及以上的 ARM64 设备上安装。
2. 在地址栏输入网址或搜索词；常用工具在右下角菜单，长按功能进入菜单编辑。
3. 在「设置 → 个性化」切换语言与主题；在「设置 → 下载」调整嗅探、导出位置和是否每次询问位置。
4. 后续通过「设置 → 关于 → 检查更新」获取新版；按系统提示授予安装应用权限后，返回 Veil 继续安装。

国内网络可在更新页的「下载镜像」中使用默认的「自动选择最快」，也可选择直连或填写 HTTPS 镜像前缀。[更新与镜像 →](docs/UPDATES.md)

下载先保存在应用的加密存储中，导出时使用预设目录或询问保存位置；设置导出目录并关闭每次询问后，可主动开启普通下载完成自动导出。私密下载保留手动导出，导出的文件不再加密。[数据与清除规则 →](docs/PRIVACY.md)

页内查找和页面缩放可从「自定义菜单」添加；收藏长按编辑分组，标签面板提供筛选与批量关闭。滑动、音量键翻页在「手势与按键」设置，播放器手势、画中画与后台音频在「视频与音频」设置。朗读只使用已安装且匹配文章语言的离线语音。

在「设置 → 网页浏览 → 默认浏览器」通过系统界面选择 Veil。启用私密空间生物识别后，长按首页搜索栏即可认证解锁。

### 从源码运行

准备 **JDK 21**、**Android SDK Platform 37.2** 与 **Build Tools 37.0.0**。Gradle 使用仓库自带 Wrapper，首次构建需要下载依赖。

```bash
git clone https://github.com/xurdinge/veil.git
cd veil
```

Android Studio 中选择 JDK 21、配置 SDK 并同步项目，使用 **debug** 变体运行。也可以使用命令行：

**Windows · PowerShell**

```powershell
$env:JAVA_HOME = '你的 JDK 21 目录'
$env:ANDROID_HOME = '你的 Android SDK 目录'
.\gradlew.bat :app:assembleDebug
```

**macOS / Linux**

```bash
export JAVA_HOME="你的 JDK 21 目录"
export ANDROID_HOME="你的 Android SDK 目录"
chmod +x gradlew
./gradlew :app:assembleDebug
```

产物位于 `app/build/outputs/apk/debug/app-debug.apk`，包含 ARM64 与 x86_64，可在 Android 模拟器运行。[环境、验证与常见问题 →](docs/DEVELOPMENT.md)

## 复刻与构建

1. 点击 [Fork](https://github.com/xurdinge/veil/fork)，再克隆自己的仓库：`git clone https://github.com/<你的用户名>/veil.git`。
2. 按上面的快速开始构建 debug 版，先在模拟器确认能运行。
3. 在 [`app/build.gradle.kts`](app/build.gradle.kts) 中，将 `UPDATE_REPOSITORY` 改为自己的 `用户名/仓库名`，让应用更新指向自己的 Releases。
4. 发布前配置并妥善保存自己的签名密钥；当前 release 配置使用本机 debug 密钥。后续版本必须保持相同签名，自行构建的包通常不能覆盖官方发布包。
5. 递增版本、运行检查、构建 release 后，使用发布脚本生成 APK、更新清单与校验文件。

完整命令、签名配置、发布步骤和源码导览见 **[开发与复刻指南](docs/DEVELOPMENT.md)**。

## 参与开发

[反馈问题](https://github.com/xurdinge/veil/issues) · [提交改进](https://github.com/xurdinge/veil/pulls) · [开发指南](docs/DEVELOPMENT.md) · [界面适配](docs/UI.md) · [界面与多语言规范](AGENTS.md)

新增界面功能需同步适配六种语言，沿用现有控件与视觉风格。提交前运行 `python tools/check_locales.py` 和相关检查；界面自动化仅使用模拟器。

## 致谢

Veil 基于这些开源组件构建，各组件遵循上游许可证：

[GeckoView](https://mozilla.github.io/geckoview/) · [uBlock Origin](https://github.com/gorhill/uBlock) · [zxing-cpp](https://github.com/zxing-cpp/zxing-cpp) · [CameraX](https://developer.android.com/media/camera/camerax) · [AndroidX Media3](https://github.com/androidx/media) · [Jetpack Compose](https://developer.android.com/compose) · [Bouncy Castle](https://www.bouncycastle.org/)
