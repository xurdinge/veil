# 更新与镜像

[← 返回首页](../README.md) · [隐私与数据](PRIVACY.md)

在「设置 → 关于 → 检查更新」获取新版；更新页的「下载镜像」默认使用「自动选择最快」。

「自动检查更新」默认开启，可在更新页关闭：

- 冷启动进入前台 2 秒后检查一次；保持前台或回到前台时，距上次成功检查满 1 小时再复查。
- 联网失败不会写入成功检查时间，连续失败分别等待 5、15、60 分钟后重试；重启应用也保留重试间隔，成功后清零。自动失败保持静默。
- 切到后台取消未完成的自动检查，不占用检查次数，也不新增重试等待；后台不轮询。前台按分钟核对是否到期，到期才发起网络请求。
- 手动检查和重新开启开关立即检查；重新开启也解除之前的稍后提醒。
- 发现新版显示弹窗。「稍后」只让同一版本在 24 小时内不再打扰，更高版本不受影响。选择「查看更新」进入更新页，下载和安装仍需主动操作。

扫码、播放器、私密空间和其他操作面板打开时暂缓显示更新弹窗。

- 自动模式并发读取各来源的安装包开头，按实际传输速度选择；下载失败或哈希不符时从其他来源重新开始，避免混用部分文件。
- 应用内提供 GitHub 直连、下方列出的 5 个社区镜像和 `ghfast.top`。各来源的速度和可用性随网络变化，可在「下载镜像」中重新测速。测速结果只保存在内存。
- 手动选择直连或某个镜像后，下载只使用该路线。
- 自定义项填写 HTTPS 前缀，例如 `https://mirror.example/`。应用会在前缀后拼接原始 GitHub 下载地址；留空并完成可移除自定义项。
- 版本信息优先通过 GitHub API 获取；API 不可达时，按照所选模式从发布附件 `update.json` 获取。不会把网页或私密空间的会话信息发送给镜像。

测速会验证响应范围与 ZIP 文件头，拒绝把错误页面当作可用来源。完整下载还会校验长度和 SHA-256，安装前再次检查包名、版本、最低系统版本和与当前应用相同的签名。镜像不能绕过这些检查。

开启自动检查后，前台检查版本也会发起更新请求；关闭后仅保留主动检查、测速和下载。自动检查只获取版本清单，不自动测速或下载安装包。

## 首次安装

以下链接指向最新正式版的 ARM64 安装包。使用社区镜像下载时，建议先与 [GitHub Releases](https://github.com/xurdinge/veil/releases/latest) 上的 `SHA256SUMS` 核对文件哈希。

- [GitHub 直连](https://github.com/xurdinge/veil/releases/latest/download/veil-arm64-v8a.apk)
- [gh-proxy.com](https://gh-proxy.com/https://github.com/xurdinge/veil/releases/latest/download/veil-arm64-v8a.apk)
- [gh-proxy.org](https://gh-proxy.org/https://github.com/xurdinge/veil/releases/latest/download/veil-arm64-v8a.apk)
- [gh.noki.icu](https://gh.noki.icu/https://github.com/xurdinge/veil/releases/latest/download/veil-arm64-v8a.apk)
- [ghproxy.net](https://ghproxy.net/https://github.com/xurdinge/veil/releases/latest/download/veil-arm64-v8a.apk)
- [gh.dpik.top](https://gh.dpik.top/https://github.com/xurdinge/veil/releases/latest/download/veil-arm64-v8a.apk)
