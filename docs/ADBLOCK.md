# 原生广告拦截设置

入口为「设置 → 隐私与安全 → 广告拦截」。菜单里的 uBlock Origin 弹出面板和上游控制面板保留原样。

原生页包含总开关、uBO 累计拦截数、最近规则更新时间、带进度的立即更新、按上游分组的列表、列表网址导入、自定义规则编辑、元素隐藏规则单条删除、信任网站和自动更新。高级区域提供原控制面板入口，继续处理动态规则、日志及原生页没有覆盖的高级配置。

## 数据与行为

- 直接调用 uBO 的 dashboard 特权消息处理函数，并沿用默认处理函数的回退方式：`getLists`、`applyFilterListSelection`、`reloadAllFilters`、`readUserFilters`、`writeUserFilters`、`getWhitelist`、`setWhitelist`、`userSettings`、`readHiddenSettings`、`writeHiddenSettings`、`listsUpdateNow`。
- 统计来自 uBO 自身的 `requestStats`，定时刷新计数不读取列表、解析用户规则或调用更新。列表展示沿用 dashboard 的元数据获取流程；是否需要补齐缺失资源由 uBO 决定。每条规则列表的时间来自 uBO 资源缓存元数据。
- 全局开关沿用原有扩展启停逻辑。关闭时不执行规则修改或更新，已读到的数据继续显示。重新开启后读取 uBO 当前状态，不创建另一份规则配置。
- 「默认推荐规则」批量切换 uBO 首次安装时推荐的规则（含匹配语言的区域规则），不改变额外自选订阅。列表开关即时响应，350ms 内的连续操作合并为一次引擎重载；页面退出后已接受的选择仍会保存。列表按标题保持位置，切换时不重新按启用状态排序。重载优先使用已有缓存或安装包规则，更新仍走原有更新流程。
- 普通加密备份始终包含全部 uBO 用户配置，包括订阅、启用状态、自定义规则、信任名单、永久动态规则及更新与高级设置；不备份规则缓存、统计和请求日志。旧备份缺少此部分时保留当前配置，恢复失败时尝试回滚。备份暂时启用已关闭的扩展读取配置，完成后恢复关闭状态；伪装空间的备份不读取普通配置。
- 自定义列表只接受 http/https 网址，拒绝内嵌账号密码、fragment 和本地文件协议。是否可获取、解析及使用列表交给 uBO 处理。
- 自定义规则使用与 uBO 相同的 `AstFilterParser`、受信任 token、能力标志和最长 token 设置做语法检查。语法有误时不写入；错误显示行号。保存及删除均调用 uBO 写入和重载流程。
- 编辑器载入时记录规则内容的 SHA-256。若元素拾取器或控制面板同时修改了规则，过期编辑不能覆盖新内容，需主动重新载入。
- uBO 没有记录规则的作者来源。元素区列出用户规则中的元素隐藏规则，包含元素拾取器生成的规则；不宣称能区分手动输入和拾取器来源。
- 信任网站添加和删除先读取最新 whitelist，保留注释、已有高级指令和默认的扩展协议例外；不把默认内部协议当成网站列出来。
- 自动更新间隔映射到 uBO 的 `autoUpdatePeriod`，表示资源检查周期，实际更新仍尊重各列表的过期规则；其余高级设置保持原值。管理员锁定时不允许修改间隔。

## 桥接与构建

`tools/build_ublock.py` 保存全部桥接源码和权限、background 页面注入改动。构建后的 `js/veil-native.js` 为生成文件；不要只手改生成文件。uBO 保留 GPL-3.0-or-later 许可及原始许可证，桥接也使用同一许可。

桥接只运行在 uBO 后台，申请 `geckoViewAddons` 和 `nativeMessaging`，通过 `veil_ubo` 端口连接 Veil。没有添加 `nativeMessagingFromContent`、网页消息监听或任意脚本执行入口。原生端只发送明确列出的操作；端口断开时挂起请求失败，不自动重放修改。

```powershell
python tools/build_ublock.py --bridge-only
python tools/build_ublock.py --check
python tools/test_ubo_build.py
node --experimental-vm-modules tools/test_ubo_bridge.cjs
node tools/test_ubo_selection.cjs
```

正常重新组装仍使用 `python tools/build_ublock.py --version 1.76.4`。脚本会应用已有启动补丁，然后生成桥接。Gradle 的 `preBuild` 自动运行 `--check`，检查后台接口、参数约定、桥接生成内容、权限和注入入口，并校验已经审阅的上游模块摘要。升级 uBO 或接口源码变化时直接失败，必须审阅并更新构建脚本中的约定和摘要后才能继续。

`AdblockNativeTest` 在模拟器验证真实端口、语法拒绝、持久化、普通与私密标签拦截、元素规则删除、信任网站、更新间隔、本地列表导入和更新进度，另覆盖六种语言、三种样式、深浅色、横屏和大字体；切换设置时保留标签会话。
