# 网站数据与下载规则

## 网站数据

入口：设置 → 数据与清理 → 网站数据。列表与保留登录名单共用；搜索、保留开关、长按或左滑清除单站、清除未保留的网站、全部清除均在该页完成。清除数据不会移除保留规则。

辅助扩展父进程直接枚举 `nsICookie`，仅访问元数据，不读取值。数量只计非会话 Cookie，排除私密、私密空间和其他容器。首次选择保留模式时的现有网站导入仍包含普通会话 Cookie。分区数据归于顶层网站。

`SiteStorage` 从 `profiles.ini` 定位当前普通配置，读取 `storage/default` 来源目录名和文件大小估算磁盘占用，不读取文件内容、不删除目录、不追随符号链接。扩展、本地文件及私密来源不进入列表；不枚举内存来源。目录大小包含 Gecko 元数据，属于估算值。

手动清除删除选定网站的 Cookie（包括其搜索偏好 Cookie）。网站存储优先通过 GeckoView `clearDataFromBaseDomain` 清理；该接口没有容器筛选，因此辅助扩展先核对受影响主体。当同域有私密或其他网站的分区主体时，改为只清除匹配的普通主体，保留私密及扩展数据。自动清理沿用原有搜索偏好 Cookie 例外。

### Gecko 升级门槛

内部目录不属于 Gecko 的稳定 API。未知格式会停止枚举和手动清理，并显示不兼容状态；不会猜测网站或回退到清除所有存储。

`tools/check_site_storage_contract.py` 比较当前 Gecko 版本及存储适配、扩展、接线和模拟器测试的源码摘要。构建默认要求存在匹配的真实测试证明。升级内核或修改这些文件后：

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest -PsiteStorageProbe=true
adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5554 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
python tools/check_site_storage_contract.py --record --adb adb --serial emulator-5554
.\gradlew.bat :app:lintRelease :app:assembleRelease
```

记录命令会删除旧证明，再运行真实 Gecko 普通磁盘数据、会话 Cookie 排除、单站清理、私密隔离、扩展存储保护测试。失败或安装的测试 APK 与源码不符时不生成证明。探针参数只能用于 debug，release 不允许绕过。APK 内携带验证标记；应用内更新拒绝缺失、不兼容的标记，也会检查当前磁盘布局。此检查不能回滚 Android 已完成的系统安装。

## 下载规则

入口：设置 → 嗅探与下载 → 下载规则。仅 Wi-Fi 默认关闭；是否允许下载按 Android `NET_CAPABILITY_NOT_METERED` 判断，因此非计费以太网等也可使用。计费网络中的新任务显示等待 Wi-Fi，网络恢复非计费后自动继续。运行中遵守该规则的任务在读写边界等待，保留已加密的数据；可暂停、删除或退出，不使用轮询等待网络。

同时下载数 1–5（默认 2），每个文件连接数 1–8（1.2.9 起默认 5，升级保留已有选择）。调度槽位在设置变化后重新评估，不撤销已运行任务的槽位；每个任务获准开始时固定其连接数。普通范围下载与点播分段下载共用该连接设置。

总限速为不限、1、2、5、10 MiB/s，界面以 MB/s 标注。所有任务与连接、网页录制共享一个字节令牌桶，在写入加密文件之前等待；不会限速导出、转封装或播放。限速变化即时生效，桶突发额度最多 64 KiB。播放清单和媒体密钥等控制请求不计入保存数据的字节预算。

直播录制与网页录制启动前单独确认，不等待 Wi-Fi，以免错过内容。已录到的部分沿用现有中断保存流程。普通下载任务在新启用仅 Wi-Fi 时不被中断；新任务及排队任务使用新规则。

四个规则字段作为 v1 加密备份的可选设置保存，旧备份仍可恢复。网站使用大小和 Cookie 数量只保存在当前界面内存中，不加入备份或浏览记录。
