# 分享链接解析与 BT 下载实现调查

核对日期：2026-12-10。本文记录上游源码和本轮只读请求的结果，不把“页面返回 HTTP 200”当作“媒体已可下载”。没有执行第三方脚本，没有向第三方解析服务提交链接。源码、响应和签名链接只留在被忽略的 `build/share-download-research/`；BT 1.10 发布源码另解包于 `build/link-research/bt-source/`。

## 本轮样例结果

| 用户分享链接 | 只读核验结果 | 实现含义 |
| --- | --- | --- |
| `https://v.douyin.com/P9lNl-sc4T0/` | 匿名 web detail 返回 403；后续同会话官方 reflow 请求成功。原始播放版本 760,773 字节，与应用完整下载文件 SHA-256 一致，整段可解码 | 使用下文的 reflow 协议；已经比对无平台水印的第 1／4／7 秒画面，不依赖第三方解析站 |
| `https://bili2233.cn/ep8037459` | 重定向到 `https://m.bilibili.com/bangumi/play/ep8037459`；PGC playurl API 实际返回 `code=0`，`result.video_info.dash.video` 6 项、audio 3 项 | 必须实现番剧 `ep` 分支，不能只支持 BV；视频音频分轨 |
| `https://xhslink.com/o/6SYMIMX0U79` | 重定向到小红书笔记 `6b097cde000000002903eda6`；SSR noteData 的 `type=normal`、`imageList` 1 项，无 video | 这是图文笔记，应返回图片，不可伪造视频结果；重定向后的 `xsec_token` 要保留 |
| `https://www.doubao.com/thread/xXcPSD8OAV69pWA1Y` | HTTP 200，延迟 hydration 中实际有一幅生成图片的 `image.image_ori_raw.url`，格式为签名 PNG 原图 | 先解析延迟数据，读取原图字段；仅解析首个 router 对象会漏掉该图 |

后续应用完整下载验证包括 B 站的视频和音轨、抖音原视频、小红书原图、豆包原图；抖音抽帧及两张原图均检查了可见平台水印。没有对付费权限、所有地区及小红书视频做完整实站验收。正确产品语义是“提取平台提供的原始资源”；源文件自带的作者水印不应被表述为已经去除。最终功能与验证状态见 [DOWNLOAD_LINKS.md](DOWNLOAD_LINKS.md)。

## 抖音

yt-dlp 的 `DouyinIE` 当前使用 `https://www.douyin.com/aweme/v1/web/aweme/detail/?aweme_id=ID`，读取根对象 `aweme_detail` 后调用 app 格式解析器。失败分支明确提示需要新鲜 Cookie，并有未完成的验证挑战代码 TODO。这不是无需会话、长期稳定的公开 API。[DY1]

从详情 JSON 可取 `video.play_addr.url_list`、`video.play_addr_h264.url_list`、`video.play_addr_bytevc1.url_list`，以及 `video.bit_rate[].play_addr.url_list`。解析器区分播放地址、download 地址、编码和比特率；不要只把网页 `playwm` 字符串替换就声称获得了可用原图/原视频。[DY1]

F2 使用相同 web detail 端点，其 crawler 为参数增加 `a_bogus` / `X-Bogus`，并依赖设备、会话及请求头。仅移植一个端点字符串并不能移植签名能力。[DY2][DY3]

建议路径：规范化 `v.douyin.com`、`iesdouyin.com/share/video/ID`、`douyin.com/video/ID`，保留会话 Cookie，通过当前下载所属容器的会话读取；先静态 hydration，再受限详情请求，必要时让用户在所属容器打开网页完成验证。没有有效资源时返回可重试的解析错误，不保存 HTML 为 MP4，不回退到未知第三方解析 API。

### 本次样例的 Cookie / UA 进一步核验

后续为用户相同样例建立三个相互独立的内存 CookieJar，分别使用 Android Chrome、iPhone Safari、桌面 Chrome UA，依次读取 iesdouyin 分享页、douyin 首页、web detail、旧 iteminfo、douyin 视频页。Android 和桌面会话从分享页自然获得新的 ttwid，首页又取得 `__ac_nonce`；详情请求仍为 403、46 字节。iPhone 会话同样无媒体结果。旧 `/web/api/v2/aweme/iteminfo/?item_ids=ID` 虽返回 HTTP 200，但只有空内容或 129 字节、不含 item_list；页面初始 router / SSR 数据未出现 play_addr。Cookie 值和签名未写入报告。这些结果不支持“只换移动 UA”“只补 ttwid”“继续用旧 iteminfo”能完成本样例。

F2 配置的 ttwid 取得方式是官方 `https://ttwid.bytedance.com/ttwid/union/register/`，请求体来自客户端配置；它生成的是访客标识，不等于完成页面脚本的验证挑战。本轮已自然获得 fresh ttwid 仍失败，因此没有为相同问题额外调用 register 端点，也没有伪造或导入他人 Cookie。[DY4]

Evil0ctal 当前仓库已经迁移到 `src/dtk`，不能按过时教程寻找不存在的 `main/crawlers` 路径。其 V4.1.2 `fetch_one_video` 注释明确 2024-06 起该详情流程从 X-Bogus 改用 a_bogus；F2 目前也为 detail 请求生成 a_bogus / X-Bogus，不是只请求 aweme_id。当前 DTK 的 RequestSpec 文档说明 msToken / a_bogus 由带身份的 signing 层追加，并要求签名和传输使用相同 query / body 字节。[DY5][DY6]

当前 DTK 的浏览器 minting 文档明确访客身份由真实浏览器页面脚本生成，Cookie、UA、指纹及出口要属于同一个会话，签名失败还提供浏览器兜底。这套服务不是一个可简单替代成本机短函数的公开 API；其浏览器 RPC 也不能被当成 Veil 可默认连接的第三方解析服务。没有证据证明在 Gecko 的同会话普通 fetch 上附加固定 a_bogus 常量就能成功。本轮不复制大段签名/指纹算法，不为失败样例宣称完成自动无水印解析，保留同容器打开网页验证和失败提示。[DY7]

### 后续突破：官方 reflow 页面协议在本样例上已验证成功

前面的结论限定于 web detail、裸 iteminfo 和缺少访客 Cookie 的请求；进一步只读检查平台当前分享页 JS 后，找到了不同于 web detail / a_bogus 的**官方 reflow 请求路径**，并独立实现其小型参数封装。本轮没有执行下载的 JS 或使用远程解析器。[DY8]

页面自己的异步 video loader 请求 `/web/api/v2/aweme/iteminfo/`，但参数含加密 `reflow_id`。先前裸请求返回的 129 字节 JSON 实际为 `status_code=11110`、`status_msg=encrypt_data_miss`，不能据此说整个 iteminfo 接口已失效。

有效流程如下：

1. 使用**同一个临时内存会话** GET 用户原短链，正常跟随到 `www.iesdouyin.com/share/video/ID/`。ttwid 在跳转期间由平台下发，本轮正常 CookieJar 无需登录、无需执行 JS，就从终页取得有效 webId。不能先在匿名会话读完短链，再换一个完全无 Cookie 的请求器请求 API。
2. 从 DOM `div[id="douyin_reflow_webId"]` 取 `webId` 和 `usercip`；从 `div[id="douyin_reflow_token"]` 取 `xsstoken`。本样例 webId 为 19 位数字、token 长 96 字符。不要保存或记录它们的值。
3. 页面有轮换 token 的兼容逻辑：从 `div[id="douyin_reflow_tcc"]` 的 `tccconfig` JSON 读取 `token_encry_cooperation.fe_key`、`new_fe_key`、`new_fe_key_ratio`，默认两者都是 `douyin_reflow_token`。将 webId 后三位转数字 / 1000，与 ratio / 1000 比较，前者更小时选择 new_fe_key，否则 fe_key，再取那个 DOM 节点的 xsstoken。缺节点或 key 不符合预期必须失败，不执行任意代码。
4. key 为 webId **前 16 个字符的 UTF-8 字节**，IV 同 key；使用 AES-128-CBC + PKCS7 加密 xsstoken 的 UTF-8 字节，密文标准 Base64（无换行）为 reflow_id。JCE 的 `AES/CBC/PKCS5Padding` 对 AES 等价；浏览器 SubtleCrypto AES-CBC 会自行进行 PKCS7 padding，调用者不要二次 padding。
5. 同一临时会话请求终页同源 `https://www.iesdouyin.com/web/api/v2/aweme/iteminfo/`，取 `item_list[0].video.play_addr.url_list`。同请求换成 www.douyin.com 本轮得到 HTTP 200 空体，不能随意更换域名。

参数来源：

| 参数 | 来源 |
| --- | --- |
| reflow_source | 固定 `reflow_page` |
| web_id / device_id | DOM webId |
| aid | 分享 URL 的 from_aid，本样例 1128 |
| from_did | 分享 URL 的 did（仅当前操作内保留） |
| user_cip | DOM usercip |
| item_ids | 分享 path 的视频 ID |
| reflow_id | 上述当前页面 token 密文 |
| use_new_select_scope | 对应页面 AB 参数，缺省 0 |
| aweme_type / share_scene / share_token / scene_from | 分享 query 中原有才传；不要伪造 |

请求保持获取页面时的 UA、Referer 为完整 resolved 分享 URL，并用 `Accept: application/json, text/plain, */*`、`Content-Type: application/json`、`Agw-Js-Conv: str`。官方 bundle 还会合并页面已有 AB 参数；不能将它们写成永不过期的抓包常量。

本样例同源 reflow 请求实际返回 HTTP 200、6470 字节、status_code 0、item_list 1 项、无 filter 原因，不需要 a_bogus 或平台登录。无 Cookie 对照也已完成：完全不保存跳转 Cookie 的终页 webId 为 `undefined`；先正常获取 DOM 再刻意不带 Cookie 请求 API 返回空体；相同 DOM 参数带原内存 CookieJar 则成功。若直接打开 canonical 页面首次只收到 Cookie、webId 仍无效，可仅在 token 存在而 webId 不是至少 16 位数字时，用同一会话重载一次；不可无限重载，也不能把缺少会话判断为平台必须登录。

### 抖音样例的无水印媒体核验

reflow 返回的一个 play_addr 指向受控平台端点 `https://aweme.snssdk.com/aweme/v1/playwm/`。将**已返回的该限定 host/path** 改为 `/aweme/v1/play/`，保留全部 query，进行真实媒体 GET 校验后，本样例得到可解码的原始视频，不只是 200 状态码：

- playwm：1,503,058 字节，720×1280、H.264 + AAC、11 秒，包含可见“抖音 / 抖音号”叠字和额外结尾。
- play：760,773 字节，720×1280、H.264 + AAC、7.98 秒，与详情 duration 7979 ms 对应。
- 本地从两份视频各解码第 1、4、7 秒帧，查看同一画面对比；playwm 的平台标识可见，play 的相应位置没有可见平台标识。没有裁切、模糊或重新编码去水印。

媒体和抽帧证据仅保存在忽略目录 `build/share-download-research/douyin-reflow/`，未将签名 URL、用户 Cookie 或素材加入 Git。不能把此次成功推广为所有内容长期必然可解析；原文件本身的作者水印也不会因地址转换而消失。非限定平台 URL 不允许应用字符串替换，播放地址过期/探测失败应重新解析或失败，不能回退下载带平台水印的视频却仍标“无水印”。

## B 站

### BV / AV 普通视频

1. 解析页面 `window.__INITIAL_STATE__.videoData`，得到 `bvid`、`cid`、`pages`，按链接 `p` 选择分 P。
2. 优先读取页面 `window.__playinfo__.data`。
3. 缺少播放数据时，当前 yt-dlp 走 WBI 签名的 `/x/player/wbi/playurl`；参数至少包含 bvid、cid、fnval，最新实现还发送网页指纹参数。WBI key 来自 `/x/web-interface/nav` 的 `data.wbi_img.img_url`、`sub_url` 文件名，再按源码的 64 位重排表混合、取前 32 字符。参数加入 `wts`、排序、去除 `!'()*`、URL 编码，最后 MD5(query + mixinKey) 为 `w_rid`。这是协议实现，需要测试编码和 key 更新，不能写死旧 key。[BI1]

`dash.video[]` 和 `dash.audio[]` 的地址支持 `baseUrl` / `base_url` / `url`，音频是独立轨；需要现有下载器双轨下载和封装，单独保存 video URL 会得到无声视频。还需保留 Referer / Origin。旧 `durl[]` 可能包含多段，不能只下载第一段就称完整。[BI1]

### 番剧 / `ep` 分享

本轮用户给的是 `ep8037459`，不是普通 BV。yt-dlp 的番剧解析器先查页面 `playurlSSRData`，再请求：

```text
https://api.bilibili.com/pgc/player/web/v2/playurl?fnval=12240&ep_id=8037459
```

上游处理的外层结构可能是 `result.video_info`、`raw.data.video_info`、`data.result.video_info`，还要检查 code、地区面板、会员提示及试看标记。本轮该 API 匿名读取返回 code 0，6 个视频流、3 个音频流；不代表所有番剧都能匿名获取完整视频。[BI2]

保持平台授权范围：试看、需登录、地区限制、DRM 不能被展示为成功的完整下载；对 `is_preview` 和 DRM 字段明确拒绝或说明可用范围。

## 小红书

yt-dlp 从 `window.__INITIAL_STATE__.note.noteDetailMap[noteId].note` 读取笔记；视频格式来自 `video.media.stream.*[]`，每项取 `masterUrl`、`backupUrls`、width/height/size/codec。`video.consumer.originVideoKey` 可拼到 `https://sns-video-bd.xhscdn.com/KEY`，但上游仍通过真实 GET 检查资源可用性，并注明 HEAD 会有假阴性。不能无验证地拼路径并称下载成功。[XH1]

用户样例还包含 `window.__SETUP_SERVER_STATE__.LAUNCHER_SSR_STORE_PAGE_DATA.noteData`，该样例是 normal 图文，`imageList` 1 项。此入口可作为初始状态版本的兼容路径。页面 JS 对象中有 `undefined`，不是严格 JSON；要词法替换字符串外的 undefined 或使用受限 JS 对象解析器，不能 eval 整页脚本。[XH2]

### 原图 CDN 与样例像素验证

用户样例 `imageList[0].url` / infoList.H5_DTL 的 `!h5_1080jpg` 展示图实际带有醒目的小红书平台水印，不能作为本次“无水印”默认结果。JoeanAmier 项目的 Image._generate_auto_link 优先用 fileId 构造 `https://sns-img-bd.xhscdn.com/{fileId}`；ReaJason/xhs 的工具也记录了原图 CDN 地址。这里引用的是独立观察的 CDN 协议事实，没有复制其代码。[XH3][XH4]

本样例 fileId 带 `notes_pre_post/` 前缀，完整保留该路径 GET `sns-img-bd.xhscdn.com` 返回 200、image/jpeg、2,463,325 字节、1844×4096；qc/hw 同路径也返回相同图片。去掉 notes_pre_post 前缀只保留最后 token 返回 404，不能粗暴取 URL 最后一段。打开原图像素检视，飞机中央及画面没有展示图的小红书平台标识。

实现建议限定 CDN host，严格验证 fileId 为无 scheme / 无 `..` / 无 query 的相对路径，拒绝空值，生成后 GET 校验图像 Content-Type 和受限长度；原图不可用时不能悄悄以 H5 水印预览替代并仍标“无水印”。原图是用户分享笔记的源文件，不应宣称删除作者自行添加的标记。

### 小红书视频的实站验证边界

用户本轮提供的样例是照片，不能据此把视频标为已实站验证。额外只读请求了 yt-dlp `XiaoHongShuIE` 自带的两条公开测试地址：

- `https://www.xiaohongshu.com/explore/6411cf99000000001300b6d9`
- `https://www.xiaohongshu.com/discovery/item/674051740000000007027a15`（使用上游测试中自带的 xsec_token，本文不重复写该临时 token）。

两者请求最终均重定向到小红书 `/404/sec_*` 页面，HTTP 200 但没有有效 noteDetailMap / 视频对象。因此本轮没有拿到这两条笔记的 `video.media.stream.h264[].masterUrl`，也没有将错误页面当作 MP4 探测成功。结果缓存 `build/share-download-research/xhs-video/results.json`，不含媒体签名。

视频字段路径由成熟提取器源码支持，应用还需用一个当前可访问的视频分享链接完成实站下载核验；本轮照片原图的实际下载成功不能替代这项验证。没有增加托管解析服务或为失效 fixture 写特殊放行。[XH1]

分享重定向带有 `xsec_token`，去掉后可能失去内容访问能力。不要把隐私处理实现为删掉所有 query；标题、URL、图片列表必须从同一笔记对象中提取，避免收录用户头像和推荐笔记。

## 豆包

### 原始图片字段

Qalxry 的原始地址提取代码优先考虑 `image_thumb_ori`、`image_ori_raw`、`image_raw`、`originalImage`，并排除显式 watermark 地址。Luncot 的项目也明确原图来自 `image_ori_raw.url`；这些比用预览 URL 替换模板后缀更可靠。[DB1][DB2]

catscarlet 的作者说明记录过服务端变更：2025 年预览图已经自带水印，改 URL 不能取回干净原图；2026 年又有官方“去除 AI 生成水印”设置。这说明是否提供无水印源依赖平台和分享内容，预览图不能自动视作无水印。[DB3]

### 用户样例的真实 hydration 结构

首段 `_ROUTER_DATA.loaderData['thread_(token)/page'].shareInfo` 是空对象。真实内容在：

```text
script[data-fn-name="mergeLoaderData"]
  data-fn-args 属性：HTML 实体解码后再 JSON 解析
  ["thread_(token)/page", [
    {"key":"shareInfo", "routerDataFnName":"p", "routerDataFnArgs":["{...JSON...}"]}
  ]]
```

再 JSON 解析 `routerDataFnArgs[0]`，本轮图片位于：

```text
data.message_snapshot.message_list[1]
  .content_block[2].content.creation_block.creations[0]
  .image.image_ori_raw.url
```

数组序号仅用于解释本次样例，实际应遍历每条消息、内容块和 creation。`content` 也可能是一个 JSON 字符串，应有深度、大小和节点数量限制。不要递归收集所有 URL，否则 user.image、bot.image 等头像也会进入下载结果。[DB4]

保留签名查询参数，不把 `image_raw` 任意改成其他模板；以服务端显式原图字段为准。过期签名需要重新解析分享，而不是反复下载旧地址。本文不记录签名值。

## 内置 BT 的可落地选项

### libtorrent4j / Frostwire

libtorrent4j 的 Maven Central 坐标当前最新为 `org.libtorrent4j:libtorrent4j:2.1.0-39`，Android 本机库另加 `libtorrent4j-android-arm64`；项目支持 arm64 / armv7 / x86 / x86_64。项目为 MIT，底层 libtorrent 另有其许可证。[BT1][BT2]

Frostwire 当前 README 推荐 `com.frostwire:jlibtorrent-android:2.1.3.3` AAR，但它使用自己的 `https://dl.frostwire.com/maven`。Maven Central 旧 `jlibtorrent` 元数据仅到 1.2.0.18、`jlibtorrent-android` 仅到 1.1.0.9，不能把两个仓库的同名坐标当相同发行渠道。[BT3][BT4]

libtorrent C++ 的 `disk_interface` 支持自定义存储，但本轮所读 Java SessionManager 没有暴露 Java 层自定义 disk constructor。`read_piece` 是读取已下载数据，不等于禁止底层先落盘；默认 disabled storage 会丢弃数据，也不是持久加密 storage。若选 native 路线，要自己构建 JNI storage，而不是默认先写明文再搬进加密目录。[BT5]

### 纯 Java Bt 1.10

`com.github.atomashpolskiy:bt-core:1.10`、`bt-dht:1.10` 都在 Maven Central，字节码目标 Java 8，Apache-2.0。Maven 元数据最新发布时间为 2021 年 12 月；master 是 1.11-SNAPSHOT，不能称它仍持续发布维护。该选项的优势是发布版明确提供自定义随机读写 Storage，避免自行写 JNI；并没有在本轮证明所有 Android 设备可直接运行，需模拟器真机兼容验证。[BT6][BT7]

发布版 `Storage` 接口：

```java
StorageUnit getUnit(Torrent torrent, TorrentFile torrentFile);
void flush();
```

`StorageUnit extends Closeable`：

```java
int readBlock(ByteBuffer buffer, long offset);
int writeBlock(ByteBuffer buffer, long offset);
int writeBlock(ByteBufferView buffer, long offset);
long capacity();
long size();
```

`ByteBufferView` 支持 remaining/get(byte[])/transferTo(ByteBuffer)，可将当前块在内存复制至加密随机文件。接口自带的 readBlockFully / writeBlockFully 依赖实现持续推进 buffer position；返回 0 且 remaining 不变会使其循环不退出。[BT8]

可对每个 torrent 文件实现固定块大小的认证加密随机存储，按 task key 派生独立 key、每次覆盖换 nonce，块标识加入 AAD。不能在 close 时销毁仍需断点续传的文件；任务删除/锁定时停止 worker、关闭引用，再删密钥/临时文件。对多文件共享 piece 的边界和非选中文件需要做明确测试。

### 发布版实际用法

```java
DHTConfig dht = new DHTConfig();
dht.setShouldUseRouterBootstrap(true); // 默认为 false

BtRuntime runtime = BtRuntime.builder()
    .config(config)
    .module(new DHTModule(dht))
    .disableLocalServiceDiscovery()
    .build();

BtClient client = Bt.client(runtime)
    .storage(encryptedStorage)
    .magnet(magnetUri)                    // 或 torrent(() -> parsedTorrent)
    .afterTorrentFetched(torrent -> {})
    .fileSelector(file -> FilePriority.NORMAL_PRIORITY) // SKIP / HIGH_PRIORITY
    .afterDownloaded(torrent -> {})
    .stopWhenDownloaded()
    .build();

client.startAsync(state -> {
    // state.getDownloaded(), getPiecesComplete(), getLeft(), ...
}, 500L);
// client.stop(); runtime.shutdown();
```

元数据解析：`IMetadataService.fromByteArray` / `fromInputStream` 可读 .torrent。`.torrent(URL)` 使用它自己的 URL 读取路径，可能丢失应用的 headers / TLS /取消逻辑，所以应先由 Veil 的 Fetcher 读入有上限的字节，再用 supplier 交给 BT。[BT9]

不能在 `afterTorrentFetched` 中抛 RuntimeException 来实现 metadata-only：`ChainProcessor` 会 catch listener Exception、记录日志后继续。可以继承 `StandaloneClientBuilder`，override `collectStageListeners`，先调用 super，再追加 `TORRENT_FETCHED` listener 显式返回 null，使 chain 在文件 descriptor 初始化前结束。对测试 storage 的 `getUnit` 设失败断言，可验证 inspect 不接触内容。普通 `client.stop()` 不是这里的阶段终止返回值，仍须防后续工作竞争。[BT10]

本地磁力元数据 fixture 需要使用允许 BEP-9 的种子。Bt 1.10 的 `MetadataProducer.processMetadataRequest` 明确对 `torrent.isPrivate()` 返回 `UtMetadata.reject`，即使握手仍广告扩展支持；consumer 对 reject 的重试间隔为 10 秒。因此“私有种子的普通内容下载通过、同一 seed 的 magnet metadata-only 20 秒超时”不是自定义阶段 listener 失效的证据。应使用非 private 的本地 seed 独立验证元数据交换，私有种子仍保留原权限语义，不为了测试放行其元数据。[BT10]

此外 `DefaultClient` 的无参数 `startAsync()` 没创建 listenerExecutor，结束链仍尝试 shutdownListener；应使用带 listener / period 的重载并做完成回归。[BT10]

### Android / 依赖注意点

bt-core 1.10 POM 默认 Guice 5.0.1、SLF4J 1.7.32；DHT adapter 内部使用 Guava。Guice 5.0.1 的 `no_aop` artifact 返回 404，而 4.2.3 的 no_aop artifact 可下载。若需要 Android 无动态生成路径，必须排除传递 Guice 并显式选择实有的 no_aop 版本，不能写不存在的 5.0.1:no_aop。替换到 4.2.3 是兼容选择，仍需实际构建和 Guice 注入启动测试；Guava 使用 android 发行应避免版本冲突。[BT7][BT11]

DHT 的 `isPersistingID=false`，但 `MldhtService.getStoragePath()` 会调用 `Guava Files.createTempDir()`。不能仅因 ID 不保留就声称 DHT 完全不创建文件；必须核对并限制节点缓存等额外状态，避免留下用户请求以外的数据。路由启动器、监听端口、LSD 和 UPnP 都是额外网络路径，应只在用户确认的 BT 任务运行时启动，任务停止即关闭；下载限速和 Wi-Fi 规则需接现有队列，而非另起不受控后台进程。[BT12]

### DHT 1.10 的实际落盘边界与最小适配

随后进一步核验了 Maven Central 发布的 `bt-dht-1.10.jar`，使用 JDK javap 只读查看其内嵌 mldht 类，结果如下；这比仅观察 adapter 的 isPersistingID 字面值更完整：

- `DHT.start` 总会取得 StoragePath，设置 `<DHTtype.shortName>-table.cache` 并调用 `Node.loadTable`，定时维护和 stop 也会调用 `Node.saveTable`。
- `Node.initKey` 无论是否从旧文件读取 key，最后都调用 `persistKey`。`persistKey` 内部没有 isPersistingID 判断：现存目录下会创建 `baseID*.tmp` 并替换 `baseID.config`。
- `Node.saveTable` 在分配临时 buffer 前，先检查目标文件的 parent 是否为目录；不是目录立即返回。`persistKey` 也先检查 getStoragePath 是否为目录，不是目录就返回。`loadTable` 只在目标是现存普通文件时读取。

因此仅修改 isPersistingID 不够，直接把 cacheDir 作为 StoragePath 也会留明文节点状态。可复制并重命名约 280 行的 `MldhtService` 为应用内 EphemeralDhtService、保留 Apache 版权声明，仅将私有 `toMldhtConfig().getStoragePath()` 从 `Files.createTempDir()` 改成 `Paths.get("/dev/null")`。Android 的 `/dev/null` 为字符设备，非目录，mldht 的这些明确 guard 会跳过节点 ID / table 读写；不会改系统文件或创建目录。DHT.start 对非目录只打 Info 警告，不作为启动异常。这一建议需要应用侧模拟器回归，不是已经实施的产品保证。

自定义 DHT module 复制原 module 的 peer source、handshake、Port handler 绑定，只有 `DHTService -> EphemeralDhtService` 改变；无需更改进程全局 java.io.tmpdir。另一方案是专属、永不创建的应用路径，但必须防止其他代码将其 mkdir 变成可写目录。验证应在真实启动、正常结束、取消和超时之后比较 app cache / files 目录，确认没有 `baseID.config`、`*-table.cache` 和 `saveTable*tmp`。

该发布版反汇编缓存仅在 `build/link-research/dhtclass-javap.txt` / `dhtnode-javap.txt`，输入 jar 为上游正式发行。[BT13]

## 许可证与源码引用边界

本文引用豆包 userscript 项目的目的是核对原始字段与平台历史行为。Qalxry / Luncot 为 GPL-3.0，catscarlet 为 AGPL-3.0；本次没有复制、修改或执行其脚本。Veil 的提取实现应根据用户样例页面独立解析 JSON 字段，不把“看过 GPL/AGPL 项目的说明”误写为“已将该脚本集成”。如后续实际复制其代码，需重新按被复制文件的许可证处理。

Bt adapter 的 Apache-2.0 不能覆盖 jar 内全部第三方类。发布版 `bt-dht-1.10.jar` 包含 `lbms.plugins.mldht`、`the8472.*`，以及被 shade 的 `net.i2p.crypto.eddsa`。其来源在 bt 固定发布 tag 对应的 commit `a89da712c8829f4a7ab8930e33b3f1135dd84975` 可查：

- `bt-dht/the8472/mldht/LICENSE` 为 **MPL-2.0**；Node / DHT / utils 的源头均保留 MPL 声明。该固定源码树 158 个 Java 文件有 MPL 头，未发现 GPL Java 代码头；根目录另带 gpl-2.0.txt，不等于当前包内全部代码改为 GPL。
- `net.i2p.crypto:eddsa:0.2.0` 的发布 POM 和源文件头声明 **CC0-1.0**。原始许可证全文在作者的 v0.2.0 tag 的 LICENSE.txt。
- 需要随分发提供准确的 MPL 许可及其对应源码获取位置，不能只放 bt adapter 的 Apache 文本。MPL 源码树在固定 commit 内，研究缓存还保存了这一 commit 的 tar.gz；没有把只包含 adapter 的 Maven sources.jar 当作完整 mldht source。

已核验的依赖许可如下。表中版本标识本次查阅的文件；最终打包还应以 releaseRuntimeClasspath 实际解析版本为准，不能仅凭 Gradle 缓存里存在某个版本判断它已进入 APK。

| 组件 | 许可证 | 需保留的通知 |
| --- | --- | --- |
| Bt core / DHT adapter 1.10 | Apache-2.0 | Andrei Tomashpolskiy 与贡献者的源码版权头 |
| 内嵌 mldht 1.10 | MPL-2.0 | MPL 文件头、完整许可、固定版本源码位置 |
| 内嵌 EdDSA-Java 0.2.0 | CC0-1.0 | 作者原始 CC0 声明 |
| Guice 4.2.3 no_aop | Apache-2.0 | jar 内 Google Guice NOTICE |
| Guava 33.4.8-android | Apache-2.0 | Guava Authors 源码版权头 |
| HttpClient 4.5.14 / HttpCore 4.4.16 | Apache-2.0 | 两个发行 jar 各自的 ASF NOTICE |
| SnakeYAML 2.2 | Apache-2.0 | SnakeYAML 源码版权头 |
| SLF4J API / NOP 1.7.36 | MIT | QOS.ch 原版 MIT 版权及许可全文 |
| Commons Logging 1.2 / Commons Codec 1.11 | Apache-2.0 | 发行 jar 内各自的 NOTICE；Codec 还含算法来源说明 |

可直接核对的原始材料、来源和 SHA-256 索引保存在 `build/link-research/license-index.json`；许可证原文均为同目录 `license-*` 文件。没有修改产品资产或自动更改项目许可证。[L1][L2][L3][L4][L5][L6][L7]

## 来源

- [DY1] yt-dlp TikTok/Douyin extractor：<https://github.com/yt-dlp/yt-dlp/blob/master/yt_dlp/extractor/tiktok.py>（DouyinIE / _parse_aweme_video_app）
- [DY2] F2 端点：<https://github.com/Johnserf-Seed/f2/blob/main/f2/apps/douyin/api.py>
- [DY3] F2 crawler：<https://github.com/Johnserf-Seed/f2/blob/main/f2/apps/douyin/crawler.py>
- [DY4] F2 客户端配置：<https://github.com/Johnserf-Seed/f2/blob/main/f2/conf/conf.yaml>；TokenManager：<https://github.com/Johnserf-Seed/f2/blob/main/f2/apps/douyin/utils.py>
- [DY5] Evil0ctal V4.1.2：<https://github.com/Evil0ctal/Douyin_TikTok_Download_API/blob/V4.1.2/crawlers/douyin/web/web_crawler.py>
- [DY6] 当前端点/签名边界：<https://github.com/Evil0ctal/Douyin_TikTok_Download_API/blob/main/src/dtk/platforms/base.py>、<https://github.com/Evil0ctal/Douyin_TikTok_Download_API/blob/main/src/dtk/platforms/douyin/endpoints.py>
- [DY7] 当前身份生成说明与浏览器客户端：<https://github.com/Evil0ctal/Douyin_TikTok_Download_API/blob/main/README.zh-CN.md>、<https://github.com/Evil0ctal/Douyin_TikTok_Download_API/blob/main/src/dtk/identity/minting/client.py>
- [DY8] 用户分享页引用的官方请求协议 bundle（只读文本，未执行）：<https://lf-douyin-mobile.bytecdn.com/obj/growth-douyin-share/growth/douyin_ug/static/js/1123.e75be0fd.js>（iteminfo 参数、An token AES、AK/AH 请求封装）及 <https://lf-douyin-mobile.bytecdn.com/obj/growth-douyin-share/growth/douyin_ug/static/js/video.76ad7346.js>（video loader / item_list 消费）。本轮镜像 `douyin-public-js/06.js` / `09.js`。
- [BI1] yt-dlp Bilibili：<https://github.com/yt-dlp/yt-dlp/blob/master/yt_dlp/extractor/bilibili.py>（_sign_wbi / _download_playinfo / extract_formats / BiliBiliIE）
- [BI2] 同源 BiliBiliBangumiIE；本轮只读请求 <https://api.bilibili.com/pgc/player/web/v2/playurl?fnval=12240&ep_id=8037459>。
- [XH1] yt-dlp 小红书：<https://github.com/yt-dlp/yt-dlp/blob/master/yt_dlp/extractor/xiaohongshu.py>
- [XH2] 用户提供笔记分享页：<https://xhslink.com/o/6SYMIMX0U79>，本轮缓存 `xhs_sample.txt`。
- [XH3] 原图地址机制：<https://github.com/JoeanAmier/XHS-Downloader/blob/master/source/application/image.py>
- [XH4] 原图 CDN 工具：<https://github.com/ReaJason/xhs/blob/master/xhs/help.py>
- [DB1] 原作者脚本，GPL-3.0：<https://github.com/Qalxry/doubao-no-watermark/blob/main/doubao_no_watermark.user.js>（extractDirectUrl）
- [DB2] GPL-3.0 项目说明：<https://github.com/Luncot/doubao-downloader-plus>
- [DB3] AGPL-3.0 项目说明：<https://github.com/catscarlet/Download-Origin-Image-from-Doubao-without-Watermark>
- [DB4] 用户分享页面：<https://www.doubao.com/thread/xXcPSD8OAV69pWA1Y>，本轮缓存 `doubao_sample.txt` / `doubao-shareInfo.json`。
- [BT1] libtorrent4j 项目：<https://github.com/aldenml/libtorrent4j>
- [BT2] 发布元数据：<https://repo.maven.apache.org/maven2/org/libtorrent4j/libtorrent4j/maven-metadata.xml>
- [BT3] Frostwire README：<https://github.com/frostwire/frostwire-jlibtorrent>
- [BT4] Central 元数据：<https://repo.maven.apache.org/maven2/com/frostwire/jlibtorrent/maven-metadata.xml>、<https://repo.maven.apache.org/maven2/com/frostwire/jlibtorrent-android/maven-metadata.xml>
- [BT5] libtorrent 自定义存储：<https://libtorrent.org/reference-Custom_Storage.html>
- [BT6] Bt 项目：<https://github.com/atomashpolskiy/bt>；元数据：<https://repo.maven.apache.org/maven2/com/github/atomashpolskiy/bt-core/maven-metadata.xml>
- [BT7] 发布 POM：<https://repo.maven.apache.org/maven2/com/github/atomashpolskiy/bt-parent/1.10/bt-parent-1.10.pom>、<https://repo.maven.apache.org/maven2/com/github/atomashpolskiy/bt-core/1.10/bt-core-1.10.pom>
- [BT8] 发布源码：<https://repo.maven.apache.org/maven2/com/github/atomashpolskiy/bt-core/1.10/bt-core-1.10-sources.jar>（bt/data/Storage.java、StorageUnit.java、bt/net/buffer/ByteBufferView.java）
- [BT9] 同发布源码：bt/TorrentClientBuilder.java、bt/runtime/BtRuntimeBuilder.java、bt/runtime/BtClient.java、bt/metainfo/IMetadataService.java。
- [BT10] 同发布源码：bt/DefaultClient.java、bt/processor/ChainProcessor.java、bt/processor/magnet/FetchMetadataStage.java。
- [BT11] 实有 no_aop：<https://repo.maven.apache.org/maven2/com/google/inject/guice/4.2.3/guice-4.2.3-no_aop.jar>
- [BT12] DHT 发布源码：<https://repo.maven.apache.org/maven2/com/github/atomashpolskiy/bt-dht/1.10/bt-dht-1.10-sources.jar>（bt/dht/DHTConfig.java、MldhtService.java）
- [BT13] 正式发布二进制：<https://repo.maven.apache.org/maven2/com/github/atomashpolskiy/bt-dht/1.10/bt-dht-1.10.jar>（内嵌 lbms.plugins.mldht.kad.DHT / Node、DHTConfiguration）
- [L1] 固定版本 mldht 许可：<https://github.com/atomashpolskiy/bt/blob/a89da712c8829f4a7ab8930e33b3f1135dd84975/bt-dht/the8472/mldht/LICENSE>
- [L2] 固定版本源码快照：<https://github.com/atomashpolskiy/bt/tree/a89da712c8829f4a7ab8930e33b3f1135dd84975/bt-dht/the8472/mldht>
- [L3] EdDSA-Java 原版 CC0：<https://github.com/str4d/ed25519-java/blob/v0.2.0/LICENSE.txt>；发布 POM：<https://repo.maven.apache.org/maven2/net/i2p/crypto/eddsa/0.2.0/eddsa-0.2.0.pom>
- [L4] Guice 原版许可：<https://github.com/google/guice/blob/4.2.3/COPYING>；Guava 原版许可：<https://github.com/google/guava/blob/v33.4.8/LICENSE>
- [L5] HttpComponents 正式 jar（META-INF/LICENSE / NOTICE）：<https://repo.maven.apache.org/maven2/org/apache/httpcomponents/httpclient/4.5.14/>、<https://repo.maven.apache.org/maven2/org/apache/httpcomponents/httpcore/4.4.16/>
- [L6] SnakeYAML 发布 POM / sources：<https://repo.maven.apache.org/maven2/org/yaml/snakeyaml/2.2/>；SLF4J 发布 POM / sources：<https://repo.maven.apache.org/maven2/org/slf4j/slf4j-api/1.7.36/>
- [L7] Commons 正式 jar：<https://repo.maven.apache.org/maven2/commons-logging/commons-logging/1.2/>、<https://repo.maven.apache.org/maven2/commons-codec/commons-codec/1.11/>
