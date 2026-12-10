# 通用网页连接策略

实现依据见 [成熟项目源码调查](NETWORK_RESEARCH.md)。当前内核为稳定版 GeckoView `161.0.20261130185826`（161.0.1），已重新核验存储升级契约。

## DNS 初始化与切换

`DnsPolicy` 保留用户选择的系统 DNS 或 DoH 提供方。选择 DoH 时沿用 TRR_FIRST 的加密优先、原生回退语义，采用 Firefox Android 已有的 `network.trr.start-confirmation-in-failed-state`：确认完成前，网页可立即使用系统解析；所选提供方的后台确认成功后，恢复加密解析；失效后的重试、网络变化处理和退避由内核负责。

运行时先以 TRR_OFF 创建，按顺序安装确认策略、提供方与原模式。应用发起的导航、网页链接及扩展新标签都等待配置提交完成，不等待远程确认结果。快速连续切换串行执行，后一次选择不会被前一次的异步回调覆盖。关闭 DoH 保持关闭。没有新建测速服务、提供方列表或网站兼容名单。

自定义 TRR_FIRST 提供方没有经过 Firefox 的自动 rollout 分支，因此额外读取当前内核的 `network.android_doh.rollout_request_timeout_ms`，将它用于可回退查询预算（当前为 250 ms）。提供方已确认后若突然失联，新样式表或 CDN 来源不再逐个等待原来 1500 ms 的预算。这个值来自当前打包的 Android 策略，没有复制为固定常量；不修改 TRR_ONLY 的独立超时。

TLS 版本、证书校验、HTTP/2/3、IPv6 和投机连接限制保留。系统 DNS 的 HTTPS/SVCB 查询未因某次公网采样而全局禁用。

## TLS 与协议候选连接

`ConnectionPolicy` 显式启用 Necko 的 `network.http.happy_eyeballs_enabled`，原生解析、IPv4/IPv6、TLS 与 ALPN 由内核的候选连接实现协作。获胜条件是可实际使用的连接，不是某个地址仅完成 TCP 建连。没有发送请求的落后候选可被取消，HTTP 请求只交给胜出的连接，因此不需要整页重载或重发 POST。

这是 Veil 经故障回归后主动启用的内核实现，**不是 Firefox 161 稳定版的默认开关**；协议升级、WebSocket、代理及代理隧道的独立门控保留默认。HTTP/3 不可用时仍允许内核竞争正常 TCP/TLS 路径。DNS 策略与连接策略均在首个导航前提交，配置阶段不等待网络服务回应。

## 导航与隐私

已删除之前“等待 4.5 秒后重载 GET、按来源强制 HTTP/1.1”的扩展与权限桥接。HTTP 请求是否重试、选哪条连接仍由 Gecko 管理；慢服务器不会被应用定时器额外重载。HTTP/2 和 HTTP/3 可正常协商和复用，不新增网站记录。

普通、临时与私密空间仍用原 Gecko 会话和 Cookie 容器。HTTPS-Only、广告拦截与浏览器标识处理保持原路径。连接取消不提前退出正在衔接的阅读模式；实际错误和用户停止仍正常结束等待。

## 可重复验证

`DnsPolicyTest` 在模拟器本地构造“接受 TCP 但不回复 TLS”的 DoH 服务。页面使用独立的 `*.fixture.test` 来源和本地 HTTP fixture；Gecko 官方测试 pref `network.dns.native-is-localhost` 只在原生解析回退时返回 loopback。测试后恢复测试 pref，不修改系统 DNS、系统证书或真实网站解析。

2026-12-06：旧实现的首个页面请求在 1000 ms 预算内未到达；接入确认策略后，同一故障下约 297 ms 到达。测试同时确认所选 DoH 端点仍被后台尝试，提供方没有被替换或永久关闭。该指标是本地请求到达时间，不是公网所有网站的首屏保证。

集成后四个新来源依次约 31、36、40、40 ms 到达，每个来源只请求一次。另验证连续切换提供方、关闭与重新开启后的最终配置及 Android 查询预算，未等待远程确认才能退出设置。

`ConnectionFallbackTest` 在独立模拟器进程运行，命令参数须包含 `-e network_faults true`。本地 IPv6 端点只接通 TCP、不回复 TLS，IPv4 端点正常提供 HTTPS：旧路径超过 2000 ms 仍无请求；连接竞速约 92–94 ms 收到请求。另以不回应的本地 QUIC 端点和真实 Alt-Svc 响应验证 TCP 回退；约 14 ms 收到请求，并确认确实尝试过 QUIC。正常 TLS 延迟 1200 ms 时仍能成功，没有被当作硬超时取消。

同一用例检查 POST 只发送一次、可信 CA 下错误域名仍拒绝、移除 CA 后仍拒绝请求。测试 CA、测试私钥、DNS override 扩展与独立诊断 Activity 只存在于 debug／androidTest，正式 APK 不含这些资源或权限桥接。没有使用忽略证书错误的回调。

`SiteLoadProbeTest` 在显式提供 `probe_url` 时才进行公网对照，记录初始化、DNS、TCP/TLS、响应与首屏时间。公网结果会受线路、DNS 服务与网站响应影响，不能仅凭一次样本判断根因。常规回归不访问外部网址。

早期 160/DNS 单项改造的公网采样中，`cn8.91short.com` 约 2276 ms 首屏，Bing 约 1746 ms；`mrhlw1.com` 仍出现约 7330、18050 ms 和超过 20 秒的等待。同网络 WebView 对照也有超过 20 秒未提交可见页面的情况。这些是早期基线，不是连接竞速修复的验收结果。历史日志保留在 `build/network-general/`；161 和连接层对照在 `build/network-complete/`。公网采样与本地故障矩阵分别报告，不能把某个测试域名打开等同于所有网络都有固定速度。

## 公网验收状态（仍未完成）

161 的当前公网采样仍有明显波动：`mrhlw1.com` 的系统 DNS 对照有约 2.9、3.3 秒首屏，也有超过 20 秒未首屏；默认 DoH 对照有约 12.1 秒首屏和超过 20 秒的失败。一次裸 Gecko 的 5.1 秒结果不能证明 Veil 的剩余开销已排除。关闭嗅探的快速样本与开启嗅探的慢样本未形成稳定因果，不能据此删除嗅探。

手机覆盖安装 161 和连接竞速后，用户报告同轮 `mrhlw1.com` 在 Via 普通模式约 3 秒，Veil 约 9 秒才出现图片；随后 Via 又变为约 5 秒。用户分别关闭 Veil 的嗅探和加密 DNS，图片等待均无变化。这是手机手动对照，不能与模拟器文字首屏直接比较，也不能把前面用户给出的 Veil 普通／无痕对照误记成 Via 数据。当前验收指标应包括首屏图片，而不仅是 `onFirstContentfulPaint`。

已完成的 161 回归：真实磁盘存储契约、74 项 JVM 测试、debug/release lint、六语言资源，以及模拟器中的 DNS 故障、慢有效 TLS、QUIC 回退、搜索、阅读翻页、浏览器标识、Cookie 语义、普通/私密 uBO 拦截、更新签名验证与六语言切换/会话保留。普通会话的慢 TLS 回退测试使用当前产品 `ConnectionPolicy`；Alt-Svc 预热允许复用正在建立的正常连接，因此其耗时不要求再次包含完整的人工 TLS 延迟。证书负向检查和 POST 单次发送断言保持。

## 默认 fetch/XHR 的增量调度

后续原生传输调查见 [NETWORK_TRANSFER_RESEARCH.md](NETWORK_TRANSFER_RESEARCH.md)。Mozilla Bug 2059766 已在后续内核修复默认 fetch/XHR 的 RFC 9218 非增量调度：同连接、同 urgency 的小请求会被大响应阻塞。当前 161 使用受限兼容策略：仅对 HTTP(S) 网页发起、没有显式 Priority 请求头、没有 high/low fetchPriority、没有 Leader/UrgentStart 的 fetch/XHR 设置原生 `nsIClassOfService.incremental=true`。不重写 HTTP header，不改变 urgency、Cookie、证书验证、请求体和请求次数。系统/扩展请求、CSS、脚本、字体保持现有策略；内核达到 163 时停用此兼容策略。

该策略在 parent opening observer 中执行，比真正的 `HttpBaseChannel::Init` 默认值设置更晚，不能与上游完整 C++ backport 等同。网页 Fetch/XHR 没有直接设置内部 incremental=false 的 API；调用者可见的显式 header、fetchPriority 和关键资源标志均保留。长期应交给包含完整修复的稳定内核。

本地真实 HTTPS/H2 fixture 会保留一个慢大响应，再接收同连接小请求。旧策略实际发出 `Priority: u=4`，小请求超过 1600 ms 未完成；原生 incremental 原型实际发出 `u=4, i`，约 212 ms 完成。产品实现使用同一测试入口验证，不依赖测试代码开启策略。不能把这项 fetch/XHR 改进当作已经解决公网首屏 CSS/JS 或 TLS 的证明。

最终产品用例的普通/私密容器分别约 339/229 ms，服务端同时确认大流仍未结束且位于同一连接，CSS/JS 仍为 `u=2`，调用者显式 `Priority: u=1` 未被修改，POST 只有一次。没有把 RequestInit 中当前内核未实现的选项当作有效优先级提示。74 项 JVM、debug/release lint、存储契约、DNS/搜索/标识/Cookie/uBO 回归，以及六语言切换、持久化和标签页会话保留均通过。

复现工具为 `tools/network_h2_fixture.py`（开发环境依赖 `h2` 和 `cryptography`，应用不依赖 Python），通过 `adb -s emulator-5554 reverse tcp:52391 tcp:52391` 连接模拟器的 loopback。运行 `ResourcePriorityTest` 时显式传入 `-e h2_port 52391`；普通回归不启动服务器，也不访问公网。测试 CA 与 DNS override 延用仅模拟器 fixture，测试后移除。

第二轮手机捕获记录：首屏约 10.575 秒，主 HTML 的 DNS 31 ms、H3 握手 3288 ms、TTFB 813 ms、28 KB 压缩正文传输 1273 ms；关键脚本到齐约在导航后 10.3 秒，图片 XHR 此后才发出。图片 CDN TTFB 中位约 58 ms，吞吐很快。只临时禁 H3 的手机对照更差（20 秒无图），已移除该诊断策略；不能发布全局禁 H3 的“修复”。关闭 uBO 后一次首屏约 6021 ms（用户见图 5–7 秒），仍慢于用户的 Via 对照。模拟器对慢 HTML/CSS/JS 的 uBO body jobs 计数均为零，未证明整段响应改写命中。临时手机采集 provider、uBO 插桩和相关临时测试已删除，不包含在最终 APK 中。

本轮最终模拟器公网烟测中，两站分别约 2427/7321 ms 首屏，之后有可见已加载图片；这仍是单次、不同线路的样本，不是“全部延迟已消除”的证明。`cn8` 会自行刷新，报告的最终 navigation 不能替代整次打开时间。手机已覆盖安装无诊断 provider 的非 debug 构建（1.2.9 / code 21 / helper 2.57），未提交、推送或发布。

## 完整加载复测：仍未修复

用户随后报告 Veil 至少 30 秒、Via 约 10 秒，并确认指的是**完整加载**。此前的首屏断言和等待首屏后固定 4 秒的快照不能覆盖这个问题，不能据此验收。

`SiteLoadProbeTest` 现分别记录首屏、首屏图片完成、页面 load 完成；完整加载断言要求页面结束加载且可见图片完成。图片加载失败与仍在传输分别统计。只有显式传入 `probe_url` 才访问公网。debug fixture 的 content script 只读取 DOM / Performance 数据，通过原生端口传回，不修改网页标题、导航、fetch 或响应流。原生端口使用 ready 握手，fixture 在每次独立测试中重新启动，避免把端口初始化失败算作网站加载失败。

同 APK 的增量调度开／关对照没有显示稳定的完整加载收益：开和关均出现超过 45 秒的样本，另有约 12.5／20.6 秒完成的样本。未证明这一兼容策略是用户慢加载的根因，也未证明它解决了根因。连接竞速开／关也均有慢样本；这些数据不支持盲目改动更多协议开关。

后续 `native-event-times.json` 捕获到约 4.392 秒首屏、37.622 秒可见图片完成、39.125 秒完整加载。HTTP activity 的 `aTimestamp` 是原生事件的 Unix 微秒时间，跨线程投递到 JS 时必须保留该时间，另记回调投递延迟；使用 `Date.now()` 的旧 activity 记录不是纯 socket 时间。这次更正后的投递延迟中位约 42 ms、最大约 211 ms，不能解释数十秒的缺口。

同次模拟器 QUIC qlog 中，一条小响应流在约 4.912 秒已收到 FIN 和多个较高 offset，但中间缺口直到约 33.815–36.555 秒才补齐。客户端约 0.36 ms 内确认了早期数据包，服务器在约 5.275 秒确认了含该 ACK 的客户端包；这些包随后又被重复确认。没有观察到 DATA_BLOCKED / STREAM_DATA_BLOCKED。由此不能再把这段延迟归为“没有及时发送 ACK”，也不能把客户端自身的 packet_lost 事件数当作服务器响应的丢包率。远端重传、路径丢失及调度仍需区分，未确认可安全落地的应用层修复。

qlog 只在本轮模拟器 debug 启动配置中临时开启，采集后已移除 `/data/local/tmp/app.veil-geckoview-config.yaml`。日志和公网报告位于忽略的 `build/network-regression/`，不进入 APK 或 Git。分析只输出时间、包序号、STREAM offset / 长度 / FIN、ACK 范围及恢复指标，不输出 CID、reset token 或原始连接标识。源码依据及日志边界见 [传输调查第 7 节](NETWORK_TRANSFER_RESEARCH.md)。

`network.dns.disableIPv6=true` 的诊断仍实际连接了 IPv6 HTTPS RR hint，因此不能称为成功的 IPv4 对照；必须以真实连接地址核验。ECN mark 关闭的对照也出现约 40 秒加载，尚不支持以禁用 ECN 作为修复。所有这些覆盖都仅用于模拟器测试并在 finally 中恢复，没有进入产品默认设置。本轮没有新发布或手机安装。

最后一组不改网页标题的裸内核对照中，系统 WebView 134 两次约 2.739／4.717 秒首屏、5.232／6.633 秒可见图片完成；裸 Gecko 161 一次约 5.981 秒首屏、14.577 秒可见图片完成，另一次约 10.076 秒首屏、45 秒内仍有可见图片未完成。四次页面 readyState 都仍为 interactive，均未满足完整加载断言。裸 Gecko 仍装有仅负责读取性能数据的 debug fixture，没有 Veil helper、uBO、DNS 和连接策略；它不是用户手机 Via 的等价替代。样本支持继续调查内核和传输差异，不能据此断言线路单独造成全部差距或产品附加处理已无影响。

本地 `NetworkPolicyProbeTest` 确认观察器没有改动标题、重复导航，且能读取已完成的可见图片。debug／androidTest 构建、`lintDebug`、770 项六语言资源检查通过；本轮只有测试工具与调查记录变更，没有经验证的产品修复，因此没有制作新的手机修复包。
