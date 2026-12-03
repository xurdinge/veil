# 系统级入口

[← 返回首页](../README.md)

## 使用

长按桌面 Veil 图标可选择「新标签页」「扫一扫」「搜索」。「搜索」新建普通标签并直接聚焦空地址栏；「扫一扫」也从普通标签发起，不继承之前的私密容器。

在其他应用中选中文字，可在文字操作菜单选择「用 Veil 搜索」；也可将文字分享到 Veil。完整 HTTP/HTTPS 网址或可识别的域名直接在新普通标签打开，其余内容交给当前默认搜索引擎。外部文字不解释快捷搜索缩写或私密空间暗号，也不执行 `javascript:`、`data:`、`file:`、`intent:` 等协议。

这些入口沿用普通标签的 Cookie 设置、广告拦截和 HTTPS 策略，不增加私密空间的系统入口。

Veil 留在后台时，从其他应用打开 HTTP/HTTPS 链接会先收起原来的设置、下载、菜单、浏览器标识、地址编辑和资源预览界面，再直接显示新普通标签。不会把网页留在原界面后面，也无需逐层返回；已有普通标签的会话继续保留。

## 静态快捷方式与应用图标

八个桌面 `activity-alias` 共用 `res/xml/shortcuts.xml`。Android 把三项静态快捷方式归属到当前启用的桌面别名；切换图标仍使用既有的别名切换机制。快捷方式的目标始终是启用的 `BrowserActivity`，避免更换图标后已固定的快捷方式失效。名称引用六种语言的字符串资源，由系统按语言解析。

用户图片仍使用原有的固定快捷方式实现，其 `ShortcutInfo.activity` 指向当前图标别名，并在切换预设时更新；没有用动态快捷方式替代三项静态入口。

## 一次性文字交付

`TextEntryActivity` 是无界面、不进入最近任务、退出后不保留的中转页。它只接受文字 MIME 的 `PROCESS_TEXT` 和 `SEND`，消费后清空原 Intent 的正文、ClipData 和 URI 授权；转给浏览器的 Intent 只含随机令牌。正文仅保存在当前进程内存，令牌领取后立即删除，未领取的交付在 60 秒后删除，最多保留四条。进程结束后失效，不写入文件、设置、日志或恢复状态。

浏览器同样消费并清空入口 Intent；从历史任务返回或 Activity 重建不会再次执行。搜索产生的 URL 随普通标签保留在当前会话中，仍不保存浏览历史或重启后的标签。

全部系统入口统一经 `BrowserActivity.handleIntent` 和 `AppState.enterFromSystem` 分发。目前没有应用锁；后续加入应用锁时，应在浏览器首帧展示以及冷启动／`onNewIntent` 分发前统一验证，包括静态快捷方式、网页链接、文字选择、分享和下载通知，验证通过后才领取并执行一次性交付，不能只保护桌面普通启动。

## 验证

`SystemEntryTest` 覆盖网址分类、不执行特殊协议、默认搜索引擎和令牌的一次性／失效行为。`SystemEntriesTest` 仅在模拟器运行，覆盖八个图标别名的静态入口归属、六种系统语言、设置保存和普通／私密会话保留、真实文字选择与分享、地址栏聚焦以及 Activity 重建。后台外链回归从下载列表与两层下载设置、浏览器标识面板、地址编辑三种状态真实切到后台，再发送 `ACTION_VIEW`，检查前台立即显示新普通标签、原导航栈清空、旧会话保留且不会返回旧面板。系统语言测试要求专用模拟器仅配置一种系统语言，并在结束后恢复原语言。相机权限由宿主在整轮测试后恢复，避免测试中撤销权限导致进程终止。

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintRelease
adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5554 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5554 shell am instrument -w -e class app.veil.browser.SystemEntriesTest app.veil.test/app.veil.VeilTestRunner
```
