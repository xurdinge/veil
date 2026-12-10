# 通用网页连接延迟：成熟项目源码调查

调查日期：2026-12-06。本文是源码调查与实施边界，不把公网某次测量当作因果结论，也不宣称所有网站或网络具有相同瓶颈。

## 版本与依据

Veil 当前依赖 `org.mozilla.geckoview:geckoview:160.0.20261116130455`。直接读取本地 AAR 的 `assets/omni.ja`：`AppConstants.sys.mjs` 显示版本 160.0.1、构建 20261116130455；`buildconfig.html` 指向 Git 提交 `58fed86b1b6864ad71b83c910a879d6f1a6b678b`，Hg 提交 `b1145b0710192f716be5f59f5b2dfeed650d5294`。下文 Gecko 链接固定到此提交，避免用主分支的新默认值误判现有版本。[G0]

访问 GitHub 原始文件不稳定时，使用 jsDelivr 对同一官方仓库和固定提交的文件分发地址取得副本；引用指向官方原仓库。源码缓存放在忽略跟踪的 `build/network-research/160/`。Chromium 比较材料读取的是调查时主分支，相关值不是所有已发布 Android WebView 的保证值。[G0][C1]

## 核心结论

Firefox/Necko 与 Chromium 的主要机制是在 DNS 和建连阶段选择可用候选、并行备份、处理协议失败，再把同一个真实请求交给胜出的连接。它们已有连接复用、错误分类和请求可重放性判断。Veil 的“4.5 秒没响应头就重载整个 GET 页面”会把 DNS、TLS、服务器慢响应混为一种情况；不能据此准确判断 HTTP/2 有问题，也不能加速页面里的其他来源。应停止把这个文档层计时器当作通用解决方案，优先修复内核建连或解析策略。[G2][G4][C2][C4]

Via 的具体实现没有在本次取得公开主源，不能声称已对照其内部网络代码。Android WebView 的对照可帮助区分内核与应用开销，但直接切换渲染内核并不能保留现有 Gecko 扩展与会话行为。本文选择 Mozilla 与 Chromium 的公开实现作为可审计依据。[G9][C2]

## 1. 已有稳定路径与新 Happy Eyeballs 的区别

Gecko 160 的旧 `DnsAndConnectSocket` 已有 IPv4 备份：开启 `network.http.fast-fallback-to-IPv4` 时，备份禁用 IPv6；注释直接说明为坏 IPv6 链路避免长超时。`SetupBackupTimer` 通过 `GetIdleSynTimeout()` 启动第二个 TCP socket，目标是应对丢失的 SYN。AAR 的 `greprefs.js` 中 `network.http.connection-retry-timeout=250`、`fast-fallback-to-IPv4=true`。这不是等待响应头后重新打开网页。[G2]

旧路径在主 TCP 连接成功的状态事件中取消备份。TCP 已成功、TLS 随后黑洞，不能仅靠把 250 ms 的 SYN 定时器调小来保证切换到另一个可用 TLS 候选；缩短 TLS 总超时主要是更快失败，不等于 TLS 连接竞速。[G2][G5]

新 `HappyEyeballsConnectionAttempt` / `ConnectionEstablisher` 的候选连接不是在 TCP 刚可写时就宣告成功：先创建 `nsHttpConnection`、激活 `HappyEyeballsTransaction`，其 connected callback 绑定在 `mCloseCallback`。正常非 0-RTT 路径要经 `EnsureNPNComplete()`，再进入 bootstrap transaction 的 `ReadSegments` 与 `Close`，才报告成功。内核注释明确 TLS 完成前不能调用请求 `ReadSegments`，因为需要知道 ALPN 结果。[G3][G4][G5][G6]

这支持用“一个地址接受 TCP 但不回复 TLS，另一个地址正常”的受控测试验证 TLS 层竞速。必须同时验证证书失败仍正确报错、POST 没有重复发送、普通和私密容器隔离、HTTP/2/3 正常复用、WebSocket 和代理继续各自路径。[G3][G5]

**版本限制**：160 的 `network.http.happy_eyeballs_enabled` 和 `happy_eyeballs_upgrade_enabled` 都是 `@IS_NIGHTLY_BUILD@` 门控，发行 AAR 默认关闭。最新主分支已经改变部分桌面默认值，但不能将其当作 160 Android 的稳定默认。若采用现有内核里的新 HE，只开启经过故障矩阵验证的普通直连路径，保持 upgrade/WebSocket 门控不变，并明确它是对上游已有实现的主动启用，而不是 Firefox 160 release 默认策略。[G1]

## 2. HTTPS DNS 记录的 20 秒，不等同于 HTTPS 连接超时

`network.dns.native_https_query=true` 的含义是使用系统 API 查询 DNS TYPE 65（HTTPS/SVCB 记录），不是打开/关闭 HTTPS。Android 实现通过 `android_res_nquery(...RESOLVE_TYPE_HTTPSSVC...)` 建立查询，再 `poll` 等待 `network.dns.native_https_timeout_android`；160 的默认值是 20000 ms。它确实能阻塞该 DNS 工作任务，但不能仅因这个值存在就认定一次网页延迟来自它。[G1][G7]

`nsHttpChannel::canUseHTTPSRRonNetwork` 将 `aTRREnabled` 初始置为 false；只有已确认的 TRR_FIRST、TRR_ONLY 或强制 RR 测试配置等路径才置 true。在普通 TRR_OFF 情况，`nsHttpChannel` 不会仅因为允许原生 HTTPS 查询就设置 `NS_HTTP_FORCE_WAIT_HTTP_RR`。旧连接管理器真正阻塞事务派发的条件是 `trans->WaitingForHTTPSRR()`；收到 RR 回调之后清除此标记并处理待执行队列。[G8][G10]

因此，单个来源 A/AAAA 已返回、TYPE65 被丢包，不一定使旧路径等待完整 20 秒。需要同时排查多个来源的慢 TYPE65 是否占满 DNS 工作线程、TRR 确认状态，以及原生记录返回了不可达的替代地址或 ALPN。主分支和 160 的注释都说明：新 HE 的 resolution-delay 允许在原生 HTTPS 记录慢或被屏蔽时，使用先到的 A/AAAA 结果继续连接。[G8][G11]

Veil 关闭的 `network.connectivity-service.enabled` 会使其 `RecheckDNS()` 直接返回；`mDNS_HTTPS` 初始是 UNKNOWN。`canUseHTTPSRRonNetwork` 只有遇到明确 NOT_AVAILABLE 才拒绝传统原生 RR 路径，UNKNOWN 仍可能继续尝试。这是关闭后台探测与连接策略之间需要检查的交互，不能简单重新开启 Mozilla 探测域名联网来规避。[G8][G12][G13]

不要凭猜测添加 `network.dns.force_waiting_https_rr=false`：160 连接管理器注释提到这个名称，但实际可核对的等待标志由通道/TRR 逻辑设置，不能把旧注释当作一个已确认存在、可控制当前实现的 pref。[G8][G10]

关闭 `native_https_query` 只影响原生 TYPE65 查询，不能保证解决 TLS 黑洞；也会减少系统 DNS 路径获取 ECH/服务绑定信息的机会。全局关闭 ECH 或 HTTPS RR 更不是无隐私代价的“加速”。首先做故障注入对照，再决定是否需要针对已证实的解析器故障使用有边界的兼容策略。[G1][G7][G8]

## 3. Firefox Android 已有的 DoH 冷启动方案

Veil 当前把所选 DoH 提供方按手动 `TRR_MODE_FIRST=2` 设置。Android Components 的默认、加强、最高、关闭分别映射到 Gecko 的 TRR mode 0、2、3、5。模式 2 原生允许加密解析失败后系统 DNS 回退；模式 3 不允许。因此既不能替用户关闭加密 DNS，也不能将仅加密模式悄悄改为可回退模式。[G9][G14]

160 的默认 `network.trr.request_timeout_ms=1500`、TRR_ONLY 超时 30000 ms。更关键的是 Mozilla 已有 Android 专用 rollout 策略：[G1][G14]

- `network.trr.start-confirmation-in-failed-state`：TRR 确认初始状态设为失败，真实查询先用 native，后台确认成功后才使用所选加密提供方。注释明确为避免 Android DoH 冷启动等待设计。
- `DoHController.setState("enabled")` 在 Android rollout 路径将该 pref 设为 true，再设置有效 rollout mode 2。
- `network.android_doh.rollout_request_timeout_ms=250`；主源注释说明这是高于 Nightly DoH 解析第 99 百分位的 Android 低延迟回退值。
- `TRRService::GetRequestTimeout()` **只有用户 mode=0、有效 mode=2 的 Android rollout 才取 250 ms**。手动选择的 mode 2/3 仍使用原有 1500/30000 ms。只修改 Android rollout timeout 对 Veil 当前手动 mode 2 无效。[G1][G14][G15]

确认失败时，内核切入 CONFIRM_FAILED，并按 125 ms 到 64000 ms 的指数退避重试，而不是为每一个新 CDN 名字一直等待失效提供方。`Enabled()` 决定确认中/失败状态是否用 TRR。`network.trr.wait-for-confirmation`、`attempt-when-retrying-confirmation` 都默认 false；默认初始状态乐观地视作可用，因此第一次后台确认未完成时也可能先尝试 TRR。[G1][G14]

`max-fails=15` 只是已确认状态下连续失败的触发阈值，不是“失败一次就按网络熔断”。降低它、缩短 confirmation timeout、开启 recoverable-error 重试不是同一个功能，不应堆叠未经验证的参数。若 confirmationNS 为 `skip`，确认机制被显式关闭，前述状态机也不会提供预期保护；默认 NS 名字是 example.com。[G14]

TRR confirmation 由 TRRService 自己初始化、在 URI/pref 改变和网络事件中触发，与关闭 NetworkConnectivityService 是两条不同路径。它会向所选 DoH 服务发送 NS 确认请求，有独立 6000 ms 超时。若借用其冷启动策略，须承认存在该内核确认请求；不要额外引入一套公开测速域名与遥测服务。[G14]

可在保留用户提供方和 mode 2 的前提下，验证采用上游的 `start-confirmation-in-failed-state` 状态机。pref 变更会触发 TRRService 的 PrefChange/resetConfirmation，因此创建 runtime 后也可设置，但首条用户导航必须等待配置提交，避免异步设置竞态。不能声称这种适配与 Firefox“手动加强保护”的默认行为完全相同：它借用的是 Firefox Android 自动 rollout 的冷启动策略。模式 3 必须始终保留严格加密语义。[G14][G15]

不宜直接打开完整 `dohAutoselectEnabled`：公开 GeckoRuntimeSettings 文档说明它会读取区域提供方配置并运行家长控制、canary/split-horizon 等启发式检查。这会改变提供方选择与联网行为，超出仅消除重复等待所需的最小改动。[G16]

## 4. Chromium 的参照

Chromium 的 TransportConnectJob 为 IPv6 与 IPv4 创建独立连接子作业，IPv6 未完成时启动备选，明确失败则立即尝试另一个；胜出后取消其余。新版 TcpConnectJob 还按来源 RTT 或网络 RTT 调整 IPv4 备份延迟。调查时主分支的参数是回退值 100 ms、RTT 系数 1.1、最小 50 ms、最大 1500 ms，Cronet 分支并非全部默认启用。这些是连接候选预算，不是页面重载定时器。[C1][C3][C4]

Chromium JobController 在 QUIC 与 TCP 主作业之间竞速；QUIC 不可用时释放 TCP 作业，按 RTT/策略计算的等待有 3 秒上限。DNS HTTPS/SVCB 的额外等待也有独立预算：调查时主分支 secure/insecure extra-time 默认均为地址解析耗时的 20%，夹在 5–50 ms 范围。不能照抄为 Gecko 的“任意 50 ms DNS 总超时”，但它证明成熟实现把可选记录的增量等待与完整解析/连接超时分开。[C1][C2]

Chromium 的 ECH/SVCB 处理还明确规定：已成功获得服务绑定且所有可用路由支持 ECH 时，某些场景禁用传统 A/AAAA fallback，不能为提速绕过这类安全约束。[C4]

## 5. 可复现的本地解析故障测试

Gecko 的 `network.dns.native-is-localhost` 是明确标注为测试用途的 pref。160 的实现只在原生 `GetAddrInfo` 局部变量里将目标名替换为 IPv4 localhost，再调用系统地址查询；它不重写 TRRQuery 的目标域名，也不在 DNS 服务预处理阶段改名。因此可以用多个 `*.fixture.test` 名字访问本地 HTTP fixture，所选 DoH 指向本地高端口“接受 TCP、但不回复 TLS”的端点，验证“加密确认尚未成功时是否为每个新来源串行等待”的差异。测试只应在模拟器启用该 pref，并在结束时恢复；它不能进入正式配置。[G1][G17]

### 真实 TLS 与双栈故障 fixture

精确 160 提供仅供内部/测试使用的 `nsINativeDNSResolverOverride`：

```js
const override = Cc["@mozilla.org/network/native-dns-override;1"]
  .getService(Ci.nsINativeDNSResolverOverride);
const host = "tls-race.fixture.test";
override.addIPOverride(host, "::1");
override.addIPOverride(host, "127.0.0.1");
Services.dns.clearCache(false);
// 用相同 host 和端口分别绑定 IPv6 TLS 黑洞、IPv4 正常 TLS。
// ... 运行正常的 GeckoSession 加载与证书验证 ...
override.clearHostOverride(host);
Services.dns.clearCache(false);
```

`addIPOverride` 对同一域名追加地址；官方 `test_dns_override.js::test_multiple_IPs` 用四次调用添加两条 IPv4 和两条 IPv6，并断言完整结果。原生 `FindAddrOverride` 仍按查询 family 过滤地址，不修改 URL、SNI 或证书主机名；无需修改系统 DNS 或 root。此服务在 socket process 场景有父进程代理。测试域名只使用自有 `.test` 命名，开启/清理时都刷新缓存。[G19][G20]

TLS 通过专用 fixture CA 验证，不绕过认证。160 的确切 API 是：

```js
const db = Cc["@mozilla.org/security/x509certdb;1"]
  .getService(Ci.nsIX509CertDB);
const fixtureCA = db.addCertFromBase64(base64DER, "C,,");
// ... 运行只由该测试 CA 签发且 SAN 匹配 fixture host 的 TLS ...
db.deleteCertificate(fixtureCA);
```

`addCertFromBase64` 返回 `nsIX509Cert`，其第二个参数是 NSS trust string；`"C,,"` 仅声明 SSL CA trust，避免授予测试不需要的邮件用途。官方 HTTP/2 测试使用 `addCertFromFile(...,"CTu,u,u")` 导入自有 CA；`head_psm.js` 对 PEM 去头尾后调用同一个 base64 API。`constructX509FromBase64` 仅创建内存临时证书，文档明确不能为其设置永久信任，不能替代上述导入。[G21][G22][G23]

测试证书导入会写模拟器的 NSS 数据库；`deleteCertificate` 对可写库中的普通证书先清空信任再删除。测试应使用 `src/debug` 或 androidTest 的专用内置扩展，release 不含其 schema、代码或 CA 私钥；在 `finally` 和扩展关闭回调中移除 fixture CA、DNS override 与测试偏好。不要采用证书错误忽略回调或通用 trust-all。必须有证书负向用例：未导入/移除 CA 后新连接失败；SAN 错误即使 CA 受信也失败。删除后应关闭旧连接并清 TLS session 缓存，避免已验证的持久连接掩盖负向断言。[G21][G24]

另一个不应误改的参数是 `network.http.speculative-parallel-limit=0`。160 的 `CreateBackupConnection` 为 HTTP/3 FallbackTransaction 显式设置独立的 `http3.parallel_fallback_conn_limit`（默认32）；资源限制不允许建立 speculative socket 时，连接管理器仍会完成 fallback callback，使真实请求离开可能永不成功的 HTTP/3 连接。不能仅凭 speculative 限额为0就宣称原生备份已被关闭，也不必为了网络性能放开浏览器预连接隐私限制。[G1][G10][G18]

## 6. HTTP/2 优先级线索的边界

精确 160 默认值是 `network.http.http2.enabled.deps=false`、`priority_updates=false`、`send_NO_RFC7540_PRI=false`、`default-concurrent=100`，而 `network.http.priority_header.enabled=true`。因此默认配置没有启用旧依赖树，也不主动开启新 PRIORITY_UPDATE 帧；请求中的 `Priority` 标头是另一层机制，不能与它们混为一谈。`Http2Session::SendHello` 在 `send_NO_RFC7540_PRI` 为 false 时不会发送该新 SETTINGS，旧依赖树也只有符合条件时才创建。[G1][G25]

官方曾修复与优先级 SETTINGS 有关的站点兼容：Bug 1909666 是 Firefox 128 在 frankfurt-marathon.com 初始请求不结束，130 Branch 已修复；Bug 1928600 是 spacedock.info 连接失败，已修复；Bug 1919750 是 doc.smeg.it 在禁用 push 时失败，132 Branch 已修复。当前 160 pref/源码直接带有这些兼容注释。它们不能证明当前某 Cloudflare 站点延迟就是同类问题，更不支持再全局关闭 HTTP/2。[B1][B2][B3][G1][G25]

若主文档 DNS/TLS 很快，而 CSS、JS、小图的同源请求在发送后等待 13–16 秒，需要比较有无 uBO/嗅探的多次样本、HTTP/2 stream 激活和 socket 接收时间、响应的 `Server-Timing`（例如 CDN edge/origin 时间）。请求已发往对端后等待与本地脚本长任务、请求排队是不同证据。一次关闭嗅探提速不能单独证明因果；应保留普通 HTTP/2 协议并先定位具体等待阶段。[G25]

## 7. GeckoView 161 稳定版核对

下载官方 Maven AAR `161.0.20261130185826` 后，从 `assets/omni.ja` 内的 `AppConstants.sys.mjs` 和 `buildconfig.html` 读取到实际版本 **161.0.1**、构建 **20261130185826**、Git revision **33d569888c777e03a147c8318550602589eca55d**（Hg `7a5e357cc05ed44e67d9b67ab2b68a53af1df835`）。以下比较的是两份 AAR 对应的固定源码，不以主干提交日期推断发布包是否含某修复。[G26][G27]

| 项目 | 160 → 161 的确切变化 | 对本次问题的含义 |
| --- | --- | --- |
| Happy Eyeballs | `happy_eyeballs_enabled`、`happy_eyeballs_upgrade_enabled` 仍为 `@IS_NIGHTLY_BUILD@`；新增 proxy 独立门控也仅 Nightly | 升级到 161 release 不会自动得到 TLS 完成前的多候选竞速，不能称其在 Android 稳定版已启用 |
| Android 原生 TYPE65 | `PlatformDNSAndroid.cpp` 两版本逐字相同；查询开关仍 true，Android 超时仍 20000ms | 161 没有原生 HTTPS RR 超时改良；需要靠故障用例证明是否阻塞实际页面，而不能将升级当作修复 |
| Android DoH 冷启动 | Bug 2087406 增加 `geckoview-initial-foreground`，未建立 connInfo 时先初始化并记 pending；TRR 预连接的匿名、TRR 标记与禁用递归 TRR 信息和真实连接一致，可复用 | 是与首次解析直接有关的 release 代码修复；但仍受 Veil 的预连接隐私限制影响，不据此打开所有网页预连接 |
| 后台恢复连接 | Bug 2087409 默认不再因 `application-background` 丢弃 H2/H3 多路连接；新增 `close_connections_on_background=false` | 可减少切回应用后的重复握手；不能解释新启动时所有站点延迟 |
| 请求取消/排队 | `OnMsgCancelTransaction` 在连接信息已改键时，也按原入队 hash 移除；请求 pacing 事件的生命周期引用修复 | 是正常 release 路径的健壮性改善，尚无证据证明是当前公网慢资源的直接原因 |
| H3 握手前备份计时器 | Bug 2072290 的 `Http3Session::AddStream` 在未连接时调用 `MaybeStartHttp3BackupTimer`，**160 包对应源码已经包含**；100ms backup 默认也未变 | 不把这个修复当作 161 新增，更不能据此声称升级解决 UDP 黑洞 |
| H3 拥塞 | 新增 ABE，默认 true；仅在 Cubic 且开启 ECN 时有作用。`spurious_recovery=true` 在 160 已有 | 不等于连接候选/TLS 回退修复，不支持全局禁用 H3 的结论 |
| Java API | `GeckoRuntimeSettings.java` 唯一差异是 Builder 显式空构造 | 没有新的稳定 Happy Eyeballs Java 配置 API |

上述默认值和执行路径分别来自固定 161 的 `StaticPrefList.yaml`、TRR、连接管理器和 Java settings；冷启动预连接的上游提交附带复用同一 TLS 端口的测试，并覆盖初次 foreground/OHTTP 分支。[G28][G29][G30][G31][G32][G33]

161 新增的 SOCKS/CONNECT/MASQUE 候选处理、IPv6 scope 保留、失败竞速不清除 Alt-Svc 等属于 Happy Eyeballs 路径改进；受前述 Nightly 门控约束。不能把它们列成普通 release 默认开启的直连性能优化。[G28][G34]

因此，161 可以作为包含上游修复的受控对照，但升级和用户症状之间仍需实测因果：至少区分 DNS、TCP、TLS、发送前排队、发送后首字节等待，并保持协议、扩展、缓存状态一致。一次公网首屏更快不足以证明内核升级已解决问题；同样，裸 Gecko 和 WebView 都慢也不能证明 Veil 的所有启动等待已被排除。

## 建议的通用验收边界

1. 移除文档级固定等待重载与按来源强制 HTTP/1.1 作为主要方案；保留正常协议协商。
2. 采用内核已有 DNS 确认/退避与连接候选机制，所有来源走同一策略，不写网站名单。先对照系统 DNS、可用/不可用的所选 DoH 提供方，分别测首屏与 DNS/TCP/TLS/首字节时间。
3. 用本地故障矩阵证明：TYPE65 丢包而 A/AAAA 正常、多来源解析饥饿、IPv6 TCP 黑洞、TCP 成功但 TLS 黑洞、UDP/HTTP3 黑洞、慢但正常的 TLS、慢服务器响应、重定向、证书错误。对每种情况断言握手/候选行为，而不只检查“最终出现了文字”。
4. 检查同一 POST 只发送一次、不重载已收响应页面、导航/停止及时取消；维持 HTTPS-Only、uBO、普通/私密 Cookie 与存储隔离。
5. 公网样本用于回归，不能替代故障矩阵。开启 160 中 Nightly 门控 HE 的决定需要额外集成验证；本调查不把开关存在视为生产成熟度证明。

## 来源

[G0]: https://github.com/mozilla-firefox/firefox/commit/58fed86b1b6864ad71b83c910a879d6f1a6b678b

[G1]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/modules/libpref/init/StaticPrefList.yaml

[G2]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/netwerk/protocol/http/DnsAndConnectSocket.cpp#L179

[G3]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/netwerk/protocol/http/ConnectionEstablisher.cpp#L243

[G4]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/netwerk/protocol/http/HappyEyeballsTransaction.h#L69

[G5]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/netwerk/protocol/http/nsHttpConnection.cpp#L1769

[G6]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/netwerk/protocol/http/SpeculativeTransaction.cpp#L76

[G7]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/netwerk/dns/PlatformDNSAndroid.cpp#L83

[G8]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/netwerk/protocol/http/nsHttpChannel.cpp#L1022

[G9]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/mobile/android/android-components/components/browser/engine-gecko/src/main/java/mozilla/components/browser/engine/gecko/GeckoEngine.kt#L1725

[G10]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/netwerk/protocol/http/nsHttpConnectionMgr.cpp#L1763

[G11]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/netwerk/protocol/http/HTTPSRecordResolver.cpp#L53

[G12]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/netwerk/base/NetworkConnectivityService.cpp#L354

[G13]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/netwerk/base/NetworkConnectivityService.h#L47

[G14]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/netwerk/dns/TRRService.cpp#L251

[G15]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/toolkit/components/doh/DoHController.sys.mjs#L476

[G16]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/mobile/android/geckoview/src/main/java/org/mozilla/geckoview/GeckoRuntimeSettings.java#L1791

[C1]: https://chromium.googlesource.com/chromium/src/+/main/net/base/features.cc

[C2]: https://chromium.googlesource.com/chromium/src/+/main/net/http/http_stream_factory_job_controller.cc

[C3]: https://chromium.googlesource.com/chromium/src/+/main/net/socket/tcp_connect_job.cc

[C4]: https://chromium.googlesource.com/chromium/src/+/main/net/socket/transport_connect_job.cc

[G17]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/netwerk/dns/GetAddrInfo.cpp#L394

[G18]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/netwerk/protocol/http/nsHttpTransaction.cpp#L3990

[G19]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/netwerk/dns/nsINativeDNSResolverOverride.idl#L10

[G20]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/netwerk/test/unit/test_dns_override.js#L195

[G21]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/security/manager/ssl/nsIX509CertDB.idl#L250

[G22]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/netwerk/test/unit/test_http2.js#L18

[G23]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/security/manager/ssl/tests/unit/head_psm.js#L236

[G24]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/security/manager/ssl/nsNSSCertificateDB.cpp#L679

[G25]: https://github.com/mozilla-firefox/firefox/blob/58fed86b1b6864ad71b83c910a879d6f1a6b678b/netwerk/protocol/http/Http2Session.cpp#L1139

[B1]: https://bugzilla.mozilla.org/show_bug.cgi?id=1909666

[B2]: https://bugzilla.mozilla.org/show_bug.cgi?id=1928600

[B3]: https://bugzilla.mozilla.org/show_bug.cgi?id=1919750

[G26]: https://maven.mozilla.org/maven2/org/mozilla/geckoview/geckoview/161.0.20261130185826/geckoview-161.0.20261130185826.aar

[G27]: https://github.com/mozilla-firefox/firefox/commit/33d569888c777e03a147c8318550602589eca55d

[G28]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/modules/libpref/init/StaticPrefList.yaml#L17641

[G29]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/dns/TRRService.cpp#L752

[G30]: https://github.com/mozilla-firefox/firefox/commit/c74459568aba8685a2c8852935877c4a51a23a88

[G31]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/protocol/http/nsHttpConnectionMgr.cpp#L2537

[G32]: https://github.com/mozilla-firefox/firefox/commit/796c048ba533

[G33]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/mobile/android/geckoview/src/main/java/org/mozilla/geckoview/GeckoRuntimeSettings.java#L37

[G34]: https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/netwerk/protocol/http/HappyEyeballsConnectionAttempt.cpp
