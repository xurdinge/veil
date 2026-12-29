# Veil Lite

Veil Lite 使用设备上的 Android System WebView。包名为 `app.veil.lite`，与 `app.veil` 使用不同的应用沙盒。两者可以同时安装。已有的设置和收藏可以通过 Veil 的加密备份导入。请在迁移前保留原版和原始备份。

## 构建

沿用主项目的 Android SDK、JDK、Gradle Wrapper 和 Maven 仓库。正常联网构建从 Google Maven 获取 AndroidX WebKit。下载包默认为 arm64-v8a，调试包还支持 x86_64 模拟器。

```powershell
python tools/check_locales.py
.\gradlew.bat :app:testDebugUnitTest :lite:assembleDebug :lite:assembleDebugAndroidTest
.\gradlew.bat :lite:assembleRelease
```

本地压缩包在 `lite/build/outputs/apk/release/lite-release.apk`，默认使用本地调试签名，供开发验证。正式分发前须配置长期持有的签名。更新检查从同一 GitHub Release 读取单独的 `update-lite.json`，只接受 Lite 包名、同签名且版本号更高的 APK。版本名需对应发布标签。原版仍校验 Gecko 的网站存储合同。

## 复用范围

`lite:shareSources` 从主工程同步 Compose 界面、收藏、菜单、私密空间、加密下载、播放器、阅读工具、OCR、二维码、字幕和备份等代码。WebView 专用的会话、浏览器回调、网页消息、过滤器、翻译服务和 HTTP 下载实现位于 `lite/src/main`。修改共享界面和资源时始终编辑 `app/src/main`，构建目录的生成文件会被覆盖。应用名称和 Android 静态快捷方式在 Lite 模块中覆盖。

## 过滤与嗅探边界

- 首次导航会等待本地规则准备就绪。规则来自原版的离线订阅、用户订阅和自定义规则。设置和页面面板使用同一套规则与信任名单。网络拦截在媒体收录前执行。
- 过滤器支持域名和网址锚点、通配符、分隔符、请求类型、来源域名和目标域名、第一方和第三方条件、例外、常见的优先级规则、元素隐藏和隐藏例外。网络规则支持 `match-case`、`to=`、带来源约束的 `denyallow=`、`strict1p`、`strict3p` 和 `site.*`。网页新建窗口的首个 HTTP(S) 请求按来源页匹配 `popup`。订阅按数据处理。WebView 无法运行 uBlock Origin 扩展，无法直接使用其动态防火墙、脚本注入、请求日志或完整语法。遇到不支持的修饰符会跳过对应规则。
- 同一标签的请求、DOM、PerformanceObserver、Fetch 和 XHR 观测按网址去重。支持动态加载的音视频元素和开放的 Shadow DOM。网页将 GET 响应直接转为 Blob 并交给播放器时，Lite 尝试关联原始网址。普通页内锚点保留列表，切换页面路径或 `#/`、`#!/` 路由时清空列表。
- 深度模式可识别播放器的延迟加载属性、内嵌 HLS 或 DASH 清单，以及页面已读取的 Fetch / XHR JSON 中明确的播放地址。只检查限定的播放器字段，跳过推荐列表。深度模式还会从网页已经收到的部分 GET 响应中取前 4 KiB 做格式判断，支持未声明大小的分块传输和没有扩展名的 HLS、DASH、MP4、M4A、WebM、FLV。Fetch 同时最多检查 4 个响应，每个最多等待 2 秒。识别本身不会另发下载请求。已识别的零散媒体分片和返回 HTML、JSON 的假视频链接会被过滤。
- WebView 没有通用的响应体观察接口。网页脚本无法读取的跨域响应、独立工作线程的请求和没有来源网址的内存媒体可能无法识别。页面加密媒体事件会停止录制并移除音视频候选。
- 预览与下载使用匿名 HTTP 连接，不把 WebView 登录凭据复制到下载记录。只允许登录会话访问、一次性 POST、受保护的媒体或完全驻留在网页内存中的资源可能无法预览或下载。普通 HLS、DASH 和字幕由原版媒体管线处理。

## 隐私与系统依赖

- 普通持久标签、全不保留模式、私密空间、伪装空间以及独立分享解析使用分开的 WebView 配置。关闭最后一个临时标签时作废对应的配置名。缺少多配置支持时，私密标签、全不保留模式和独立分享解析会拒绝加载，需更新 Android System WebView。WebView 可能把临时配置写入磁盘，锁定和清理时请求删除，异常退出后在下次启动处理残留。不能保证与 Gecko 内存会话相同的落盘行为。
- 站点列表依赖普通标签访问的站点索引及系统存储接口。WebView 无法枚举所有域和路径的 Cookie，站点占用和数量只能估算。备份保留网站名单和指定的搜索偏好，无法迁移全部登录凭据。选择性清理依赖 WebView 的按站点删除接口。
- 在「设置 → 隐私与安全 → 加密 DNS」查看 Android 当前网络的私人 DNS 状态。Android 9 及以上可点按进入系统设置，部分手机需要在网络设置里继续查找「私人 DNS」。自动模式可能回退到明文解析，指定提供方时若其不可达，域名解析可能失败。系统设置也会影响使用系统解析的其他应用。
- WebView 没有公开的应用内 DoH 服务商设置。Lite 保留备份中的原版偏好供迁回使用，不会因此改变系统设置。状态取自 Android 的默认网络，不能证明每次查询都经过加密。
- 文档启动脚本、网页消息和独立配置的能力取决于设备上安装的 WebView 版本。阅读、扫码识别网页图片、元素隐藏和深度嗅探需要支持文档启动脚本与网页消息。
- 网页和拍照翻译共用按需下载的离线语言包。拍照文字识别另需对应的 OCR 包。

## 本地翻译

在「设置 → 网页浏览 → 网页翻译」下载需要的方向，也可以在翻译时确认下载。简体中文、繁体中文、日语、韩语、俄语、法语、德语、西班牙语、葡萄牙语、阿拉伯语各有与英语互译的两个方向。日译中等组合使用日语到英语、英语到中文两个包。自动翻译不会自动联网下载。已安装模型优先，缺包时也可以使用 Android 12 以上系统已有的对应本地服务。

翻译模型来自 [Mozilla Remote Settings](https://firefox.settings.services.mozilla.com/v1/buckets/main/collections/translations-models-v2/records) 的 `base-memory` 条目。APK 内的 `translate/models.json` 固定每个文件的名称、大小与 SHA-256。用户同意后从 Mozilla 附件服务获取，核验成功才启用，文件存放在应用不参与备份的目录里。推理引擎采用独立的断网 WebView 和 Worker，不向模型服务发送图片、网址或正文。网页翻译处理当前页面的文本节点，后续动态插入的内容、画布或跨域框架可能需要另外处理。

引擎使用 [Mozilla Bergamot](https://github.com/mozilla/bergamot-translator/tree/1de4a085d3a7afb625c51a60aabb5ad298e4059f) 的 [Wasm 4.0](https://firefox-settings-attachments.cdn.mozilla.net/main-workspace/translations-wasm-v2/a76f9efe-b185-4a7f-9c3b-5f5d216d12e6.zst) 与 Firefox 161 的 `bergamot-translator.js`，遵循 MPL-2.0。解压使用 [fzstd 0.1.1](https://github.com/101arrowz/fzstd)，遵循 MIT。许可证随 `lite/src/main/assets/translate/` 分发。

## 独立加密 DNS 的可行方案

当前构建仍跟随 Android 私人 DNS。WebKit 1.15.0 没有向 WebView 注入解析器的公开接口。测试用的本机监听服务仅存在于模拟器测试包中。

| 方案 | 能覆盖的请求 | 限制 |
| --- | --- | --- |
| Android 私人 DNS | 使用系统解析器的网页和下载 | 影响其他应用，自动模式允许回退 |
| 原生 HTTP 客户端单独接入 DoH | 迁移到该客户端的预览和下载 | 不覆盖 WebView 网页、JavaScript 或独立 BT 节点 |
| WebView 应用级代理与原生客户端共用 DoH | 可将经代理的网页请求和原生下载统一配置 | 需维护本地服务、兼容系统代理和网络切换，独立验证 HTTP/3、WebRTC 等路径 |

**建议先验证第三种方案的完整链路。** 模拟器 Android 16、WebView 134 已实测 `ProxyController.setProxyOverride` 能将普通配置与独立临时配置的 HTTPS 域名送达回环测试服务。测试只检查合成域名的 CONNECT 首行并返回 502，结束后立刻撤销代理。测试没有发出 DoH 查询，也没有验证全流量覆盖。

若继续实施，服务应只接受可验证来自应用本身的连接，不开放通用转发。HTTPS 由 WebView 保持端到端证书校验。使用现成 DoH 客户端处理 IPv4、IPv6、缓存期限和网络切换，普通、私密和伪装空间要有独立的缓存生命周期。仅从 CONNECT 无法可靠区分 WebView 配置，未解决前禁用共享查询缓存。设置应区分「跟随系统」「优先加密」「仅加密」。仅加密模式下，代理未准备好、提供方失联或网络切换期间应明确报错，不能静默直连。上线前需验证服务来源限制、系统代理与 VPN 共存、DNS 泄漏、预览播放、下载和后台耗电。

## 模拟器回归

在独立测试模拟器上运行。测试会调整测试安装的首选项、临时改变测试应用的 WebView 代理，并使用回环 HTTP 服务器，不需要外部视频网站。要同时验证真实英译中推理，请先运行下面两条命令。脚本会按需从 Mozilla 下载并核验约 35 MiB 的测试模型，模型只会进入测试 APK。普通构建跳过需要真实模型的测试步骤。

```powershell
python tools/prepare_lite_translation_fixture.py
.\gradlew.bat :lite:assembleDebug :lite:assembleDebugAndroidTest -PliteModelFixture=true
```

在模拟器上安装测试包并运行回归测试。

```powershell
adb -s emulator-5554 install -r lite/build/outputs/apk/debug/lite-debug.apk
adb -s emulator-5554 install -r lite/build/outputs/apk/androidTest/debug/lite-debug-androidTest.apk
adb -s emulator-5554 shell am instrument -w app.veil.lite.test/androidx.test.runner.AndroidJUnitRunner
```

测试覆盖 DNS 状态和设置搜索、规则匹配、服务端实际收包、临时地址和无后缀资源识别、字幕归属、清单解析、HLS 下载、路由切换与标签会话保留。适配新的 WebView 版本时需重复测试并检查不支持多配置设备的行为。
