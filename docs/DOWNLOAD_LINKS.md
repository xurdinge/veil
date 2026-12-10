# 新建下载、分享解析与 BT

下载管理右上角的加号打开新建下载面板。支持粘贴普通 HTTP(S) 地址或整段分享文字，文件名可选；“解析”先列出资源，选择后才建立下载任务。文件夹按钮使用系统文件选择器读取 `.torrent`，不申请存储权限。沿用普通、玻璃、墨水屏样式及六语言资源。

## 开源依据

- 平台协议与字段核对：[yt-dlp](https://github.com/yt-dlp/yt-dlp) 的 Douyin、Bilibili、Xiaohongshu 提取器；抖音签名与会话限制另参考 [F2](https://github.com/Johnserf-Seed/f2) 和 [Douyin_TikTok_Download_API](https://github.com/Evil0ctal/Douyin_TikTok_Download_API)。没有执行这些项目的远程代码或向其托管服务发送用户链接。
- 小红书原图地址机制另核对 [XHS-Downloader](https://github.com/JoeanAmier/XHS-Downloader) 与 [xhs](https://github.com/ReaJason/xhs)。独立实现受限 `fileId` 到原图 CDN 的映射，保留 `notes_pre_post/`，不退回有平台水印的 H5 展示图。抖音使用官方分享页的 reflow 参数和同会话请求，无需移植服务端签名程序。
- 豆包图片字段来自实际分享响应的独立解析，并与 [doubao-no-watermark](https://github.com/Qalxry/doubao-no-watermark) 等项目说明交叉核对。没有复制 GPL/AGPL 用户脚本；只读取明确的 `image_ori_raw` 等原图字段。
- BT 直接依赖 [Bt 1.10](https://github.com/atomashpolskiy/bt)，使用其分片校验、节点连接、Tracker、BEP-9 元数据与 DHT 实现。自定义 `StorageUnit` 将随机写入转换为带独立随机 nonce 的 AES-GCM 块；校验完成后导入既有加密下载对象，复用预览与导出流程。
- Bt 的 `MldhtService` 和 HTTP 响应解析器按 Apache-2.0 保留版权头后适配：DHT 身份和路由表禁止落盘；HTTP Tracker 使用 Android 传输层，避开系统内置 Apache 类冲突。内嵌 mldht 为 MPL-2.0、EdDSA-Java 为 CC0；许可原文、NOTICE 和源码地址随 APK 存入 `assets/licenses/bt`。

端点、来源与实际响应证据见 [研究记录](SHARE_DOWNLOAD_RESEARCH.md)。

## 平台行为与边界

| 平台 | 实现 | 当前验证 |
| --- | --- | --- |
| B 站 | 短链、BV/AV、番剧 `ep`、分 P、WBI 后备；视频与音频成对下载 | 用户番剧样例取得两档 H.264 视频与对应音频，应用完整下载 67,540,973 字节，保留两个轨道 |
| 豆包 | 同时解析初始状态和流式 `mergeLoaderData`，保留 JSON 文本中的 HTML 字符；空的延迟快照重读一次 | 应用完整下载 4,843,924 字节的 PNG 原图；原图目视未见平台水印 |
| 小红书 | 支持两种 SSR 状态、视频流及图文笔记；保留 `xsec_token`；图片仅选原图 | 用户样例实际是图文笔记，应用完整下载 2,463,325 字节的 1844×4096 原图；目视确认没有 H5 展示图中央的小红书水印。本轮没有用户视频样例的实站验收 |
| 抖音 | 临时私密 Gecko 会话读取分享页 webId/token，用 AES-CBC 构造 reflow 参数，再同源请求；仅转换核验过的官方播放端点，并检查 MP4 魔数 | 应用完整下载 760,773 字节，与独立核验的无平台水印原视频 SHA-256 一致；整段可解码，抽查第 1／4／7 秒没有原下载版本的抖音水印 |

“原始资源”表示平台明确提供的播放源或原图。不使用裁切、模糊或修补来删除作者已经嵌入文件的水印；平台不提供原始源时返回错误，不将带水印预览地址标为成功。登录、地区、会员、试看及 DRM 限制仍由平台决定；明确的试看和 DRM 数据不作为完整视频提供。

抖音本次解析所需 Cookie 只进入独立、临时的私密会话，关闭时清理该 session context，不进入普通标签或用户的私密空间。没有向第三方解析站提交分享链接。已有标签重试只由用户主动打开页面后触发。

## BT 生命周期与隐私

支持 BEP-3 `.torrent`、带 `btih` 的 v1／混合磁力、Tracker、DHT、文件选择、暂停续传。纯 BEP-52 `btmh` 暂不支持。磁力解析阶段只取元数据，不创建内容存储。私有种子遵守其私有标记，不通过 DHT 发现内容节点。

每个选中文件建立独立加密任务，服从现有同时任务数、连接数、限速和 Wi-Fi 等待规则；暂停、锁定私密空间和退出会停止相应运行时。BT 正常下载时允许协议所需的节点上传，完成后停止，不持续做种。DHT 仅在用户主动执行 BT 操作期间运行，节点身份与路由表不保留。内容不会以明文临时文件保存；导出后的文件沿用现有明文导出语义。

本机块缓存以随机任务编号命名、密钥来自任务密钥，删除任务或销毁密钥后随下载清理。恢复时由 Bt 重新校验分片，不信任未验证的块。文件路径只作为显示和导出名称，存储地址始终由应用产生，种子路径不能写出下载目录。

## 验证

- `ShareLinksTest`：分享文字、域名校验、拒绝可执行链接、B 站音轨配对、多段视频不截断、豆包原图与头像隔离、小红书两种状态。
- `TorrentDownloadTest`：本地真实节点传输、公开磁力元数据、私有种子下载、暂停续传、逐字节内容核验、密文随机读写、篡改检测、输入深度限制和 DHT 不落盘。
- `NewDownloadUiTest`：三种样式、六语言、会话保留、直链新建与面板关闭；横屏与大字体在模拟器验证。
- `TorrentReleaseRuntimeTest`：在 R8 APK 验证 Guice 服务、DHT、元数据阶段终止，以及本地真实节点传输后的逐字节解密一致性。为 x86_64 模拟器构建临时正式变体，额外保留测试运行器引用的 Kotlin／AndroidX Trace；BT 和 YAML 使用正式构建的保留规则。
- `SharePlatformLiveTest`：仅显式传入 `share_live=true` 才访问用户给定的四个样例；`share_download=true` 执行完整加密下载并清理测试任务。只记录媒体类型、状态、条数和字节数，不把签名下载地址写入研究文档。明文对比素材仅由测试代码生成，留在模拟器和被忽略的 `build` 目录。

随 1.3.0 发布；测试中的单次平台成功不代表平台接口永久可用。

功能验证：六语言 790 个资源通过；`testDebugUnitTest`、`lintDebug`、`lintRelease`、正式 arm64 APK 构建通过；模拟器离线回归 12 项通过，横屏与 1.5 倍字体检查通过。APK 内的许可证、NOTICE 和 `.tgz` 对应源码均按索引核对 SHA-256。版本说明见 [1.3.0](releases/1.3.0.md)。
