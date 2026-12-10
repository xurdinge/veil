# GeckoView 页面传输延迟：第二轮源码调查

调查日期：2026-12-06。产品代码只读；本记录接续 `NETWORK_RESEARCH.md`，不替代已有故障矩阵。

## 1. 证据边界

这轮已知真机数据由主任务提供：小米 14 Pro，Veil / GeckoView 161.0.1，图片出现约 9–11 秒；Via 普通和无痕均约 3 秒。关闭嗅探、关闭 DoH 没有改善；一次关闭 uBO 后约 5–7 秒，仍需交错重复，不能把一次差值全归为 uBO。

主 HTML 的 DNS 约 31 ms、H3 握手约 3288 ms、TTFB 约 813 ms、压缩正文约 28 KB 传输 1273 ms。其后的首方关键 CSS / JS 在请求发出后还需约 4–5 秒；第一张图片 XHR 到导航后约 10.8 秒才发出。图片 CDN 的约 67 MB / 120 请求约 2.2 秒完成，TTFB 中位数约 58 ms。临时禁 H3 后 H2 握手约 2.4 秒、HTML 正文约 11 秒，更差。这里的慢点不是图片 CDN 的整体吞吐。

旧的简单地址回退假说已有受控反证：HTTPS RR 提供 h3+h2，六 IPv4 UDP 黑洞、最后一个 TCP 正常，现有策略约 71 ms 回退，POST 和证书负向检查通过。继续缩短 DNS / TLS 超时、全局关闭协议或 IPv6，没有新证据支持。Via 无痕的缓存实现未公开，不能把它等同于已经证明的“无 HTTP 缓存”。

以下“首方源码”固定为 AAR 对应 Git revision `33d569888c777e03a147c8318550602589eca55d`。API、bug 评论和上游变更原文缓存于忽略目录 `build/network-research/transfer/`。

## 2. 当前最有依据的新方向：RFC 9218 的 incremental

Mozilla 已确认一个与 Cloudflare 同连接多请求延迟有关的问题：Firefox 的 fetch/XHR 使用 `Priority: u=4`，默认没有 `i`，同 urgency 的非增量响应容易按完成顺序串行；Cloudflare 测试中一个 0 字节小请求被同连接 25 MB 下载挡住约 3 秒。[B1][B2]

这不是仅有用户反馈的猜测。Bug 2059766 已由 Necko reviewer 审查并合入，target 为 **163 Branch**，提交为 `d7052d22c49d18ce4f648bb9204e8cd12ba7c8a6`。它在 `HttpBaseChannel::Init` 按外部 content policy type 设定默认 incremental，使 fetch/XHR 等可与同 urgency 的其他响应交错。[P1]

上游精确的默认非增量集合为：

```cpp
TYPE_STYLESHEET
TYPE_SCRIPT
TYPE_JSON
TYPE_TEXT
TYPE_FONT
TYPE_UA_FONT
TYPE_XSLT
TYPE_DTD
TYPE_WEB_MANIFEST
TYPE_WEB_IDENTITY
```

其余类型默认 true。补丁同时去掉旧的 document/image 单独设置，并将 `HttpChannelParent::DoAsyncOpen` 改为无条件应用 child 的 CoS，避免 `{flags=0, incremental=false}` 被当作“没有设置”而丢失。[P1]

**范围限制很重要**：该修复保留 CSS 和 JS 的非增量语义。当前慢关键 CSS / JS 均为 `Leader, u=2`，则不能声称这个补丁直接修复它们之间的串行，也不能解释独立的 3.3 秒握手。应先确认慢连接上确实同时存在大 fetch/XHR 与被挡的小请求，而不是仅凭“Cloudflare”套用问题。

### 161 可用接口、时机和传播路径

161 的 `nsIClassOfService` 是 scriptable，暴露独立 boolean 属性 `incremental`。它**不是 `classFlags` 的某个 bit**。只设置它会保留 `Leader` / `UrgentStart` 等 flags 和 `fetchPriority`；不要重新构造整份 CoS。[S1][S2]

```js
const cos = channel.QueryInterface(Ci.nsIClassOfService);
// 仅在确认适用的内容类型上设为 true。
// 已有 true 应保留；不要为了模拟 blocklist 将现有 true 改回 false。
cos.incremental = true;
```

父进程 `http-on-opening-request` 足够早：`nsHttpChannel::AsyncOpen` 在通知后才设 `IsPending`、进入 `AsyncOpenFinal`；请求派发前的 `SetupChannelForTransaction` 才调用 `SetPriorityHeader`。所以此时修改原生 CoS 可同时影响下面的 header 和 H3 初始化数据，不需要只改请求头。[S3][S4]

重定向时 opening 通知不重复发出，但 `HttpBaseChannel` 的 redirect configuration 复制完整 `classOfService`；还要用真实 redirect 用例确认中间调用者不会再次改写。child 的 opening 在 IPC open 参数发送之前，CoS 也随 IPC 传递；parent 原有 `if (Flags() || Incremental())` 条件不会丢掉新设为 true 的请求。[S5][S6][S7]

与真正上游补丁的差别：初始化发生在所有 consumer 设置之前，允许调用者随后显式 override。opening observer 已晚于部分调用者设置，**无法区分默认 false 和明确设置的 false**。因此在 161 上增加 observer 只能称为受限兼容策略，不能称为完整等价 backport。最忠实的长期路径是使用包含该补丁的稳定内核，或在自建内核中 backport 两个 C++ 变更。

原生信号链如下：

| 路径 | 161 的实际实现 |
| --- | --- |
| 请求头 | `nsHttpChannel::SetPriorityHeader` 从 CoS flags / incremental 和 request priority 生成 `Priority`。已由调用者设置的非空 header 不覆盖 |
| H3 初始化 | `Http3Stream` 构造保存 CoS 的 incremental；`Http3Session::TryActivating` 将 urgency / incremental 传给 `Fetch`；Rust glue 构造 `neqo_http3::Priority::new` 后调用连接 fetch |
| H3 后续更新 | `SendPriorityUpdateFrame` 使用同一 urgency / incremental；后台 tab 更新另受 `active_tab_priority` 和 `send_background_tabs_deprioritization` 限制 |
| H2 | 请求 `Priority` header 同样由 CoS 生成。RFC 9218 `PRIORITY_UPDATE` 使用 transaction CoS，但 161 默认 `network.http.http2.priority_updates=false`，不能声称改 CoS 后 H2 默认也会发该帧 |

对应固定代码见 [S3][S8][S9][S10][S11]。161 的 H3 当前并非每次都先发初始 PRIORITY_UPDATE：Neqo 0.36 的该功能属于之后的升级，Firefox 再在 Bug 2096939 补可关闭它的 pref，不能给 161 设置一个尚不存在的 pref。[B3][B4]

### 最有辨别力的一次受控测试

在真实 GeckoSession / 本地 HTTPS H2 多 stream 连接上，先启动同源、同 urgency 的大 fetch，保持尚未完成，再启动小 fetch；服务端按 RFC 9218 解释实际收到的请求优先级。断言小请求首字节和完成发生于大响应完成之前，并记录该 socket / stream ID，排除偷偷另开连接。旧策略须实际变红，候选兼容策略变绿。相同 fixture 的 CSS / JS 仍应保持原 CoS；已有 explicit true、flags、fetchpriority、POST、重定向、取消、普通 / 私密容器也应得到保留。若只能证明 header 改变，尚未验证整条原生调用链。

这项测试证明通用 fetch/XHR 多路并发缺陷可以被修复，**不能替代用户首屏复测**。即使变绿，仍需在同条件下证明公网慢阶段缩短，尤其要区分图片 XHR 发出前的关键脚本等待与它发出后的响应等待。

## 3. CSS / JS 相同 urgency：没有找到可直接采用的已合入修复

检索 Mozilla `Networking: HTTP` 的 priority / prioritization / Leader 问题及关联补丁后，有两个更近的线索，但都还未合入：

- Bug 2101624：render blocking `Leader` 映射为 u=2，而高 fetchpriority 的 script preload 可达到 u=1，抢在样式表前。提案将 Leader 改为 u=1，并限制其他非 `UrgentStart` 请求最低到 u=2。报告的稳定放大条件是作者本地 OMT channel open patchset；这不是当前稳定版已验证修复，也不匹配“全部慢请求都是同 Leader/u=2”的直接条件。[B5]
- Bug 2095214：Early Hints 的 preload 未按资源类型应用 fetchpriority，可能与内容发起的相同请求优先级不一致；当前有 WIP。需要看到 103 / preload 及优先级倒置才相关。[B6]

没有证据支持把所有 CSS / JS 改成 incremental、全局最高 urgency，或打开旧 H2 dependency tree。关键阻塞脚本 / CSS 在完整收到前不可用，交错它们可能反而推迟原本应先完成的资源。保持现有标准协议，先从真实并发 stream、请求头及响应时间确定是否存在优先级倒置。

## 4. uBO 响应缓冲：真实机制，但需要证明命中

仓库的 uBO 1.76.4 `traffic.js` 有两类 response body jobs：`replace=` 和 HTML selectors。只有 `jobs.length !== 0` 才调用 `filterResponseData`。单纯通过 uBO 的网络请求拦截不代表响应被缓冲；CSS / JS 也只有命中 `replace=` 才进入该路径。[U1]

进入后，`ondata` 将正文追加到内存，不写回；到 `onstop` 执行 jobs，再统一 `write` / `close`；达到 10 MiB 则写回并 disconnect。因此它可以使 parser / script 执行晚于网络首字节，也可能让依赖这些脚本创建的图片 XHR 晚发出。[U1]

最小观测应记录 **被测 requestId 是否挂上 filter、首 ondata、最后 ondata、onstop、首次 write、close**。不应为所有响应挂新的 filter 来诊断 filter，以免引入同类时序变化。若未命中 jobs，这个机制就不是该请求的缓冲原因。关闭 uBO 的 A/B 有价值，但还混合了网络阻止、scriptlet、cosmetic 和响应改写等路径，不能直接作为“整段缓冲”的证据。

### `responseEnd` 与“数据都到了”的含义

161 `nsHttpTransaction::HandleContent` 当 `mContentRead == mContentLength` 或 chunked EOF 时，在 socket thread 直接记录 `SetResponseEnd` 并发送 `RESPONSE_COMPLETE` 活动；异常 EOF / error 的兜底在 transaction close 时记录。`nsHttpChannel` / child 的 profiler marker 再带出这些 transaction timings。[S12][S13]

因此，uBO 单纯在 JS 内存里缓存一个已经完整收到的正文、之后晚 write/close，不会把早已记录的原生 transaction responseEnd 改晚。若原生 responseEnd 确实晚了 11 秒，必须继续区分：最后一段网络内容迟到、解码 / 消费链回压导致读取暂停、缺少终止信号；不能只由最终 `count` 等于正文大小推出“这些数据在 11 秒前已全部到达”。

一次最有价值的只读区分是对齐 `RESPONSE_COMPLETE` 与上述 filter 时间点；若现有 profiler 没有这个活动，再限定主 HTML / 最慢一个 JS 捕获 `HandleContent` 的 `mContentRead / mContentLength`。正文到齐很早但滤镜 stop 很晚、正文最后字节也晚、关键请求根本尚未创建，是三个不同修复方向。

发现的 StreamFilter `Broken` / disconnect 缺陷要求 actor 通信失败或进程销毁，且常为永久不结束；当前 uBO 小正文正常走 close，不适合套作当前稳定 9–11 秒症状的原因。现有网页并非已经出现 `load` 永久挂起，故不展开无复现的老 bug。

## 5. 嵌入活动状态与隐私缓存

当前 `Browser.select` 对选中 session 调用 `setActive(true)`，其他标签 false。Gecko API 将 active 定义为可见状态；`setPriorityHint(PRIORITY_HIGH)` 的文档是延长 session 存活，不能当作 HTTP 请求最高优先级按钮。161 Android 的 `network.http.active_tab_priority=false`；H3 `send_background_tabs_deprioritization=false`。没有证据支持用 priority hint 或上述偏好盲目解决同一前台页面慢传输。[S14][S15]

当前 hardening 只关闭 HTTP disk cache，未关闭 memory cache；161 `browser.cache.memory.enable=true`、容量默认动态计算，单条最大默认 5 MiB。ASK / NONE 标签在私密容器中仍可使用内存 HTTP cache。启动的 `clearLeftovers` 清缓存属于明确隐私行为，不能未经因果测试改为保留磁盘缓存。[S15]

缓存主要改变复用、再次打开的资源来源和编译工作；它本身不能解释一个明确已发往网络的 28 KB 新响应为什么以 11 秒才完整接收。若有同 URL 并发 cache entry 等待，需有 `cacheReadStart/End`、队列或实际 cache 锁的证据。当前没有找到与已知时间线相符、可直接 backport 的 Gecko 161 隐私内存缓存补丁。

## 6. 结论

目前有上游审查与明确根因支持、能建立本地 red/green 循环的通用改进是 **fetch/XHR RFC 9218 incremental 默认策略**。它需要独立验证，当前不能承诺解决尚未解释的同 u=2 CSS / JS 等待和 TLS 握手时间。真实首屏的下一段证据应直接把“socket 正文到齐”和“扩展 / parser 消费完成”对齐，避免再用全页耗时替代故障定位。

## 7. 小响应尾部迟到：第三轮定位与日志边界

新的 `build/network-regression/passive-corrected.json` 记录了 `tracker.js` 9578 字节和 `placeholder.png` 15134 字节的响应期约 6 秒，其他同源资源更早结束。随后几次 A/B 存在 45 秒未完成及一次约 20.56 秒完整加载，尚无稳定的 incremental 因果；用户最新观察是完整加载 Veil 至少约 30 秒、Via 约 10 秒，不能用旧首屏数据代替完整加载目标。

### 7.1 首先修正 activity 时钟：回调时间不等于网络事件时间

该轮 debug `network-fixture/api.js` 的 `observeActivity` 最初使用 `Date.now() - traceStarted`，而忽略参数 `timestamp`。固定 161 的 `nsHttpActivityDistributor::ObserveActivityWithArgs` 会捕获原始 `aTimestamp`，从 socket 等非 main 线程调用时，经 `NS_DispatchToMainThread` 排队后才触发 JavaScript observer。接口文档明确 timestamp 是 **Unix epoch 微秒**。[S16][S17]

因此最初的 `networkCompleteAt` / `networkLastDataAt` 包含 main thread 投递延迟，尚不能单凭它们认定最后字节在 socket 上真晚了 6 秒。正确的只读记录应同时保存：

```js
const eventAt = timestamp / 1000 - traceStarted;
const deliveredAt = Date.now() - traceStarted;
const deliveryDelayMs = deliveredAt - eventAt;
```

`nsHttpTransaction` 在 `OnTransportStatus` 和正文 complete 处分别使用 `PR_Now()` 生成该原始时间。补齐上述双时钟后，应以 eventAt 判定事件阶段，deliveryDelayMs 单独衡量 parent main thread 阻塞；两种时钟不要混用计算“网络传输时间”。主任务已修正 debug 采集，待新一轮结果；这里未修改产品或测试代码。[S12][S16]

### 7.2 可用源码直接降级的假说

- **后台 response throttle**：161 `ShouldThrottle` 在 `mContentRead < 16000` 时始终 false；两个小响应总大小都低于该阈值，`network.http.throttle.enable` 默认也为 false。不能看到约 6 秒就套用 `tailing.delay-max=6000`：tailing 在发送前排队，本例响应头已到达的等待发生在后半段。[S18][S19]
- **所有小流都缺 incremental**：placeholder 本身已经带 `u=5, i`，却仍有晚完成；缺 i 不是充分解释。tracker 的 `u=2` 保留于上游 CSS/JS blocklist，也不能随意提升优先级掩盖。[S3][P1]
- **直接增大接收窗口**：161 H3 connection / stream flow control 初值分别为 24 MiB / 12 MiB，明显高于这两个单响应。连接聚合窗口仍有耗尽可能，但必须看到 `MAX_DATA` / `MAX_STREAM_DATA` 限制和 peer blocked 证据；没有证据不调值。[S15]
- **仅凭脚本名屏蔽**：仓库 EasyPrivacy 包含 `/analytics/tracker.js`、`/common/tracker.js`、`/libs/tracker.js` 等受路径约束规则，但未发现 `/static/js/tracker.js` 的通用匹配。这个局部文本检索不是完整 uBO 引擎判定；只能用当前启用列表、上下文和引擎真实匹配结果判断，不新增 `tracker.js` 文件名封锁。[U2]

### 7.3 Gecko 161 自带 qlog：无需网络抓包的下一层判别

Gecko 161 已提供 `network.http.http3.enable_qlog`，但需要在 HTTP handler 首次初始化前启用。`nsHttpHandler::Init` 只有初始 pref 为 true 才计算 `mHttp3QlogDir = TmpD/qlog_<pid>`；稍后只切 pref 的 `PrefsChanged` 要求该路径已非空，不会从空值重新初始化。每条新 H3 connection 将该路径传入 Neqo；启用不会让现有连接补出过去事件。[S20][S21]

模拟器的 debug runtime 可以经已有启动配置传入该 pref，不能因此修改正式版 hardening 或在真机增加抓取行为。`TmpD` 应由 `Services.dirsvc.get("TmpD", Ci.nsIFile).path` 获取；Unix 实现会按 `TMPDIR` / `TMP` / `TEMP` 读取，不硬编码 Android 路径。[S22]

本轮核对的是 Firefox 固定 revision 下 **vendored Neqo**，不是推测的最新 tag。`neqo_glue/Cargo.toml` 对应 **v0.34.0**，下面的字段结论直接来自包内源码。[S23]

| qlog 项目 | 161 vendored 实现 |
| --- | --- |
| 文件 | glue 给前缀 `origin_UUID.qlog`，Neqo 再追加 `.sqlog`；采用 JSON-SEQ 流，每条记录以 RS 分隔。时间单位读取文件头，不在解析器里猜测 |
| packet sent/received | 有 packet header、frame 元数据与包长度；packet 的 `RawInfo.data=None` |
| STREAM | 有 stream_id、offset、fin、payload_length；`data=None`，不写 stream 内容 |
| CRYPTO / DATAGRAM | 记录类型和长度，raw data 仍为 None |
| HTTP3 层 | `h3_data_moved_up/down` 仅量、stream ID、from/to；其 raw data 为 None。该 qlog 模块未记录 HTTP header 或正文 |
| ACK / recovery | 有 acked ranges、ack delay、RTT / PTO count / congestion window / bytes in flight / pacing rate，以及 loss timer set/expired/cancelled |
| 其他字段 | 原始文件仍可能含 IP、connection IDs、stateless reset token、path challenge/response 和 close reason，不能直接整份输出 |

来源分别为 glue、vendored common / transport / http3 模块；不要用“未记正文”宣称原始日志没有敏感元数据。[S21][S24][S25][S26]

只输出以下白名单：时间、事件名、packet number/type；STREAM 的 stream_id/offset/fin/payload_length；ACK 的 ranges/delay；MAX_DATA/MAX_STREAM_DATA 和 BLOCKED 的数字；recovery metrics/timer 数字。删除域名文件名、IP、CID、reset token、challenge data、reason 和任何未列字段。主任务已收到这个边界；若工具审批拒绝日志访问，停止该操作，不换接口绕过。这里没有操作任何设备或尝试网络抓包。

### 7.4 如何把下一次结果转成可实施修复

先将原生 eventAt、qlog STREAM / data moved 时间和 socket thread profiler 对齐：

1. STREAM 所有连续 offset/FIN 早已到齐，而 `transport → application` 或 transaction complete 很晚：查本地消费、stream readable / async pipe 恢复、main thread / 扩展阻塞；此时不要归因公网带宽。
2. 高 offset 早到、中间缺口直到 6 秒后填上：考虑丢包 / 重排，核对 ACK ranges、持续其它包输入；不能仅由 elapsed time 推断 PTO。客户端 qlog 的 `packet_lost` 主要表示本端发出的包丢失，不直接证明对端哪个包没有送达，服务端 PTO 也无法仅由本端 timer 确知。
3. 该 stream 长时间没有新 offset，其他 stream 一直推进，且没有 credit 限制：优先检查服务端 response 调度 / origin 流式输出及同连接请求优先级；只有实际的优先级倒置才采用对应已验证策略。
4. 大量 packet 输入同时停止，再一起恢复：检查连接路径、socket thread stalled / timer delayed。若只在一地址族重现，诊断也必须先确认实际 peer；连接建立的 HE 不保证选到握手之后吞吐最好的路径。

这些结果尚未出现之前，没有发现一项同时解释 H2/H3 小响应尾部、又已被当前用例证明有效的生产偏好修改。Neqo 0.36 的官方 release 是初始 PRIORITY_UPDATE、拥塞避免增长、CONNECT-UDP、peer UDP payload limit 等改动，不是一个已确认解决普通下载尾部丢包的通用开关；也不能拿 H3 专属改动解释先前 H2 的同类现象。[N1]

### 7.5 为什么 `network.dns.disableIPv6=true` 仍不能称为成功 IPv4 对照

161 HE 创建状态机时，只有 `mConnInfo->GetIPv6Disabled()` 进入 `Ipv4Only`；它没有在此直接读取 DNS global pref。普通 A/AAAA lookup 受 DNS address family 限制，但 HTTPS RR 分支仍读取 `ipv6hint` 并交给 ServiceInfo。因此“pref 已 true”不足以证明所有候选和既有连接都变成 IPv4；本次仍观察到 IPv6 peer，就必须把这一轮标为未完成地址族控制。[S27]

对照的判定标准是新连接实际 peer 的 family。若使用 debug fixture 控制候选，应继续保留主机名、SNI、证书验证和协议协商。不能把诊断误变成产品全局关 IPv6。

## 8. 原生事件与 QUIC 缺洞已经确认；尚未证明可用偏好修复

修正 activity 时钟后，主任务提供的 `native-event-times.json` 完整加载约 **39.125 秒**；activity 投递延迟中位约 42 ms、最大约 211 ms。此前的长等待不能再用 observer 排队解释。以下直接读取本地 `qlog-native/connection-0.sqlog`，只输出 packet / stream / ACK 数字，不读取 HTTP 内容或输出连接标识。

### 8.1 缺洞是接收状态，FIN 不代表正文已齐

stream 152 在约 4912 ms 已收到 offset 0、328、2620、4996、6167、6970；最后一帧 `fin=true`，但中间数据缺洞。直到 33815 ms 后才开始收到缺失的较低 offset，36555 ms 左右才补齐。stream 148 也有近 30 秒的缺口。QUIC 的 FIN 标注最终大小，不要求所有更低 offset 此前已经到达；有洞时本地 HTTP 层不能将正文标为完成。这与纯 JavaScript 缓存完整正文后延迟 close 是不同模式。[Q1]

### 8.2 已通过本地 ACK 元数据排除的具体猜测

对每个发送 ACK 的范围，与当时已经收到的同 packet-number space 的包做集合对照，未发现 ACK 了未收到的 packet，也未发现 outgoing ACK 的最大 packet number 回退。

| 事件 | qlog 相对时间 |
| --- | --- |
| server packet 536、537、538、541、544、545、546 到达，包含早期 stream 152 数据 / FIN | 4912.361–4912.500 ms |
| client packet 166 的同一 ACK 覆盖以上全部 server packet | 4912.722 ms |
| server ACK 明确覆盖 client packet 166 | 5275.135 ms |

客户端早期 ACK 的生成间隔仅约 **0.22–0.36 ms**，这些 server packet 其后又在 ACK 中重复覆盖 34 次。由此可排除“这一批高 offset / FIN 根本没被客户端 ACK”以及“所有相关 ACK 都丢在回程所以 server 不知道收到过后续数据”。不能据此确定缺失数据为什么仍到 33–36 秒才出现：可能是其后的传输反复丢失，也可能是发送端的安排；客户端 qlog 没有服务端发送历史，不能证明每个洞对应哪个服务端原包或每次重传时机。

本次日志有 110 个本端 `packet_lost`、484 个发送 packet、891 个接收 packet、server 最大 packet number 为 1917。这些数字**不是服务端丢包率**：`packet_lost` 指本端发送包，packet-number 跳跃也不能直接当作未记录包的精确丢失比例。

### 8.3 ACK 修复的成熟度与当前包的实际状态

Neqo 历史上已合入 PR 3674，去掉 ACK frame 固定 32 ranges 的限制，按实际包空间编码。当前 161 vendored `tracking.rs` 已有该逻辑，`MAX_TRACKED_RANGES=128`；本次实际 ACK frame 最多含 64 ranges。因而不能再以“旧 32-range cap”作为当前原因，也不应重复打这个补丁。[N2][Q2]

与 ACK reordering / timer 相关的 PR 4213、4246、4174 仍未合入；其中前者修最大 ACK 与 ack_delay 的关联，后者处理 tracker 淘汰之后空 ACK timer 的循环。这些都不是已验证的生产补丁，且本次最大 ACK 未回退、相关 ACK及时发出并已获对端确认，缺少匹配触发条件。[N3][N4][N5]

Neqo 0.35 官方已合入的相关项包括 PR 4297（仅在 RFC 9002 指定场景扣 ack delay）、4247（立即 ACK CE-marked 包）、4301（ECN validation 与被确认的 marked packet 关联）。它们具有独立正确性价值，但不是针对本次已确认缺洞的通用修复：4297 主要影响本端发送的恢复/RTT，不能直接控制服务端对下载数据的重传；本次客户端接收的 ACK / 发送的 ACK 均无 ECN counts，尚无 CE-triggered 条件证据。[N6]

### 8.4 UDP fast path、ECN 与 GSO

161 非 NSPR UDP 路径按 `min(pref.max_gso_segments, socket.max_gso_segments)` 限制发送批次；`ecn_mark=false` 只在发送前清 TOS，`ecn_report=false` 在接收输入前清 TOS。两者都不是切换 HTTP 协议，也不是统一“兼容模式”。GSO 是客户端发送批量，不会直接补出本地尚未收到的服务端 STREAM offset；只有它影响 ACK / request 送达的因果证据成立后才相关。[S28]

Neqo 自身也不是无条件一直标 ECT：`Testing` / `Capable` 才标 ECT0，`Unknown` / `Failed` 走 NotECT；缺少 ECN counts 的反馈会使完成测试后的验证失败。当前 QUIC ACK 只有 ack_delay / ranges，没有 ECN counters，不能从 pref=true 推断整次连接一直采用有效 ECN。[Q3]

Chromium / QUICHE 同样具有 ECN 配置与验证，并有本端验证失败后的降级；不能笼统写“Chrome 默认不使用 ECN”来解释 Via。其是否发送 ECT 依赖所选 congestion controller / connection options，且本机 Via 的 WebView 版本和配置并没有得到核验。[C5][C6]

主任务的 `ecn_mark=false` 诊断仍约 40.1 秒，开启样本约 45 秒，协议分配也不完全相同。这一对照不支持将关 ECN 当作修复；不将它写入产品策略。也没有从 ACK / stream 元数据证明必须切回 NSPR 或降低 GSO 才能修复。

### 8.5 当前能得出的工程结论

已有证据说明：一次完整请求中，低 offset 缺口和后续补齐是真实的 QUIC 接收现象；早期 ACK 符合记录、及时发送并获对端确认。没有查到与该实际序列相吻合、且已经成熟合入但当前包缺少的 Neqo ACK 修复。此前 H2 也有慢尾部，H3 专属修复更不能单独解释全体现象。

不能仅凭某个响应 `u=5` 就定为服务端低优先级重传饥饿：需要服务端 stream / 发送历史，或至少同一可控故障在保留正常业务 urgency 下稳定复现并由修复消除。现有 qlog 对“缺洞何时补齐”有直接证明，对“服务端为何此时才补齐”还没有。

因此本轮**未证明存在可直接提交的传输偏好修复**。保持正常协议、证书验证和双栈支持；不以全局关 ECN / GSO / H3、提高全部资源 urgency、固定站点 IP 来掩盖延迟。可保留的交付是可复核时序与范围明确的诊断工具，后续改动须有对应真实故障循环；这不是已完成用户速度目标的声明。

## 来源

[B1]: https://bugzilla.mozilla.org/show_bug.cgi?id=2005518
[B2]: https://bugzilla.mozilla.org/show_bug.cgi?id=2059766
[B3]: https://bugzilla.mozilla.org/show_bug.cgi?id=2094110
[B4]: https://bugzilla.mozilla.org/show_bug.cgi?id=2096939
[B5]: https://bugzilla.mozilla.org/show_bug.cgi?id=2101624
[B6]: https://bugzilla.mozilla.org/show_bug.cgi?id=2095214
[P1]: https://github.com/mozilla-firefox/firefox/commit/d7052d22c49d18ce4f648bb9204e8cd12ba7c8a6
[S1]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/base/nsIClassOfService.idl#L34
[S2]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/protocol/http/ClassOfService.h#L22
[S3]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/protocol/http/nsHttpChannel.cpp#L856
[S4]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/protocol/http/nsHttpChannel.cpp#L7951
[S5]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/protocol/http/HttpBaseChannel.cpp#L4964
[S6]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/protocol/http/HttpChannelChild.cpp#L2537
[S7]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/protocol/http/HttpChannelParent.cpp#L637
[S8]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/protocol/http/Http3Stream.cpp#L32
[S9]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/protocol/http/Http3Session.cpp#L1699
[S10]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/socket/neqo_glue/src/lib.rs#L1614
[S11]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/protocol/http/Http2StreamBase.cpp#L1077
[S12]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/protocol/http/nsHttpTransaction.cpp#L2793
[S13]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/protocol/http/HttpChannelChild.cpp#L1008
[S14]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/mobile/android/geckoview/src/main/java/org/mozilla/geckoview/GeckoSession.java#L2894
[S15]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/modules/libpref/init/StaticPrefList.yaml
[U1]: https://github.com/gorhill/uBlock/blob/1.76.4/src/js/traffic.js#L539
[U2]: https://github.com/easylist/easylist/blob/master/easyprivacy/easyprivacy_general.txt
[S16]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/protocol/http/nsHttpActivityDistributor.cpp#L77
[S17]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/protocol/http/nsIHttpActivityObserver.idl#L43
[S18]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/protocol/http/nsHttpTransaction.cpp#L996
[S19]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/modules/libpref/init/all.js#L1394
[S20]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/protocol/http/nsHttpHandler.cpp#L399
[S21]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/socket/neqo_glue/src/lib.rs#L613
[S22]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/xpcom/io/SpecialSystemDirectory.cpp#L462
[S23]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/socket/neqo_glue/Cargo.toml#L14
[S24]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/third_party/rust/neqo-common/src/qlog.rs#L46
[S25]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/third_party/rust/neqo-transport/src/qlog.rs#L220
[S26]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/third_party/rust/neqo-http3/src/qlog.rs#L15
[S27]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/protocol/http/HappyEyeballsConnectionAttempt.cpp#L196
[N1]: https://github.com/mozilla/neqo/releases/tag/v0.36.0
[N2]: https://github.com/mozilla/neqo/pull/3674
[N3]: https://github.com/mozilla/neqo/pull/4213
[N4]: https://github.com/mozilla/neqo/pull/4246
[N5]: https://github.com/mozilla/neqo/pull/4174
[N6]: https://github.com/mozilla/neqo/releases/tag/v0.35.0
[Q1]: https://www.rfc-editor.org/rfc/rfc9000.html#section-4.5
[Q2]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/third_party/rust/neqo-transport/src/tracking.rs#L170
[Q3]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/third_party/rust/neqo-transport/src/ecn.rs#L279
[S28]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/socket/neqo_glue/src/lib.rs#L1388
[C5]: https://github.com/google/quiche/blob/main/quiche/quic/core/quic_connection.cc#L502
[C6]: https://github.com/google/quiche/blob/main/quiche/quic/core/quic_sent_packet_manager.h#L435
