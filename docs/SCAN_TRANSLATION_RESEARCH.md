# 扫描文字识别与离线翻译：接口核对

核对日期：2026-12-11。核对对象为项目实际使用的 GeckoView `161.0.20261130185826`，从 Gradle 缓存 AAR 的 `assets/omni.ja` 读取实际打包脚本，并与 Mozilla 源码版本 `33d569888c777e03a147c8318550602589eca55d` 对照。本文区分源码结论与需要模拟器验证的运行行为，不以源码可调用代替集成验收。

## 结论

扫描翻译可以复用网页翻译已经下载的模型，不需要页面、DOM 或隐藏网页。推荐用独立的内置扩展实验 API，在特权父进程中读取现有 Remote Settings 本地记录和附件，构造内存载荷，再通过 Gecko 已打包的翻译 Worker 处理纯文字。相机帧和识别文字不需要发送到网站或模型服务。[G1][G2][G3]

普通的 `TranslationsParent.requestTranslationsPort()`、`getTranslationsEnginePayload()` 不是严格离线入口：缺失元数据时会同步，缺失附件时会下载。即使预先查看语言包下载状态，也存在检查与读取之间的变化，且 Bergamot WASM 与语言模型属于不同集合。因此自动识别和实时翻译路径不应调用这些入口。[G1]

## 本地元数据与附件

使用已有的 Remote Settings 实例：

```js
const { RemoteSettings } = ChromeUtils.importESModule(
  "resource://services-settings/remote-settings.sys.mjs"
);
const { TranslationsUtils } = ChromeUtils.importESModule(
  "chrome://global/content/translations/TranslationsUtils.mjs"
);
const models = RemoteSettings(TranslationsUtils.translationsModelsCollectionName);
const wasm = RemoteSettings(TranslationsUtils.translationsWasmCollectionName);

const records = await models.get({
  syncIfEmpty: false,
  forceSync: false,
  loadDumpIfNewer: false,
  dumpFallback: false,
  emptyListFallback: false,
  verifySignature: false,
});
```

集合名在 161 为 `translations-models-v2` 和 `translations-wasm-v2`。上述选项缺失时直接报错，不发起同步、不把随包元数据误认为已经下载的模型。[G3][G4]

这里的 `verifySignature: false` 只影响已同步本地记录的再次验证，不应修改 Remote Settings 同步阶段的签名验证设置。`verifySignature: true` 即使与 `syncIfEmpty: false` 一起使用，仍会在 `validateCollectionSignature()` 中请求 `x5u` 证书链，不能用于严格离线的扫描路径。附件读取仍需验证大小与哈希。[G4]

读取指定记录对应的本地附件：

```js
const { buffer, record: returnedRecord } = await models.attachments.download(
  record,
  {
    avoidDownload: true,
    fallbackToCache: false,
    fallbackToDump: false,
    checkHash: true,
  }
);
```

虽然方法叫 `download`，161 的远端分支明确要求 `!avoidDownload`，所以上述调用只读取完全匹配的本地缓存。缓存内容读取时会验证大小与 SHA-256；找不到精确附件时抛出 `NotFoundError`。不要改用 `attachments.get(record)` 后无条件接受返回值：该方法虽然同样避免网络，却默认允许返回旧记录或打包附件。[G5]

`attachments.isDownloaded(record)` 只适合轻量状态检查，不读取整个附件，也不能代替正式读取时的完整性验证。[G5]

## 模型选择与解压

选择逻辑应与本版本 Gecko 保持一致：[G1][G6]

- Bergamot WASM：记录名 `bergamot-translator`，主版本只能为 `4`。
- 语言模型：主版本只能为 `3`；最高兼容版本用 `Services.vc.compare()` 比较，不能按字符串排序。
- 记录唯一键包含 `record.name`、来源语言、目标语言和 `variant`，不能只依赖名称。
- 默认模型必须满足 `record.variant === undefined`。`architecture: "base"` 不等于 `variant: "base"`；后者属于不同模型变体。
- 对每个方向与变体，先确定 `model` 文件版本，再只保留同版本的词表等文件，不能把旧 `vocab` 与新 `srcvocab` / `trgvocab` 混用。
- `model` 必需；`browser.translations.useLexicalShortlist` 为真时 `lex` 必需；词表必须是单个 `vocab`，或成对的 `srcvocab`、`trgvocab`。
- 任一端为英语时使用对应方向；两端都不是英语时，按来源语言 → 英语、英语 → 目标语言的顺序提供两个模型。
- 语言匹配复用 `TranslationsUtils.langTagsMatch()`。不要用前缀匹配把 `zh-Hans` 与 `zh-Hant` 混为一类。

模型附件和 WASM 都先按 zstd 解压。上游实现为：

```js
const buffer = await new Response(
  blob.stream().pipeThrough(new DecompressionStream("zstd"))
).arrayBuffer();
```

`TranslationsEngineChild` 使用相同过程；`DecompressionStream` 的 Gecko WebIDL 声明为 `Exposed=*`。仍需在实验 API 所在环境中实际验证。[G7][G8]

载荷结构：

```js
{
  bergamotWasmBlob: null,
  bergamotWasmArrayBuffer: /* 解压后的 ArrayBuffer */,
  translationModelPayloads: [{
    sourceLanguage, targetLanguage,
    languageModelFiles: {
      model: { record, blob: null, buffer: /* 解压后的 ArrayBuffer */ },
      // lex、vocab 或 srcvocab + trgvocab，同样结构
    },
  }],
  isMocked: false,
}
```

## Worker 协议

161 自带的 Worker 地址为 `chrome://global/content/translations/translations-engine.worker.js`。上游在推理进程使用普通 `Worker`；特权父进程可选 `ChromeWorker` 来复用同一消息协议。Worker 内部引用的 `ChromeUtils.now()`、`ChromeUtils.addProfilerMarker()` 对特权 Worker 暴露。父进程构造器的可用性和完整初始化仍需模拟器验证。[G2][G8][G9]

初始化：

```js
worker.postMessage({
  type: "initialize",
  sourceLanguage, targetLanguage,
  enginePayload,
  messageId: 0,
  innerWindowId: 0,
  logLevel: "Error",
}, transferables);
```

`transferables` 应包括 WASM 和每个模型文件的 `ArrayBuffer`，避免复制大块内存。必须收到 `{type: "initialization-success"}` 后才发送文字。初始化失败消息为 `{type: "initialization-error", error: string}`。[G2]

纯文字请求及响应：

```js
// 请求
{ type: "translation-request", sourceText, isHTML: false,
  messageId, translationId, innerWindowId: 0 }
// 成功
{ type: "translation-response", targetText, inferenceMilliseconds,
  translationId, messageId }
// 失败
{ type: "translation-error", error: {message, stack},
  messageId, innerWindowId }
```

请求 ID 必须唯一，用 `messageId` 匹配异步回复。`innerWindowId` 在 Worker 中作为任务队列分组标识，不需要真实网页。取消消息为 `cancel-single-translation` 或 `discard-translation-queue`；完整关闭使用 `worker.terminate()`。关闭、进入后台、语言切换和超时都应拒绝待处理请求并释放 Worker，不能让已过期回复覆盖当前扫描画面。[G2]

Worker 从本地 `chrome://` 导入 `bergamot-translator.js`，初始化时提供 `wasmBinary`，不需要通过网络加载 WASM。不要为了复用 Worker 修改 `TranslationsParent` 全局函数，也不要启用其测试 mock 作为正式翻译结果。[G2]

## 明确授权的模型安装

实时扫描的缺失模型结果应保持可识别的“缺失”状态。只有用户主动点击安装时，才进入联网安装路径。可显式同步两个集合，再下载需要的精确附件，完成后重新走本地读取与 Worker 初始化；不要在自动识别时重试联网。[G4][G5]

首次安装时 `RemoteSettingsClient.get()` 会尝试 startup changesets bundle。bundle 下载失败只会记录日志并返回空数组，随后仍尝试单集合同步；所以单凭 “bundle could not be extracted” 不能断定真正失败原因。显式安装可以直接 `client.sync({loadDump: false, sendEvents: true})`，避免依赖 startup bundle，同时保留同步的签名验证。同步、证书链和附件各阶段的失败应分开诊断，日志不能包含 OCR 文字、照片或模型内容。[G4][G10]

本次核对的 AAR 未发现翻译集合的 JSON dump。全新配置缺少元数据时需要明确授权的首次同步；已经下载的模型不应被无条件重新下载。工作站可连接官方服务不等于 Android 模拟器内同样可连接，必须分别核验。[G4]

## OCR 包与生命周期

采用 `cz.adaptech.tesseract4android:tesseract4android:4.9.0`，可使用同版本 `tesseract4android-openmp` 变体。官方说明支持 Android API 21+，使用 Tesseract 5.5.1；本次读取 AAR 的 Manifest 也确认 `minSdkVersion=21`。wrapper 为 Apache-2.0，底层依赖另有各自许可证，应保留现有第三方许可说明。[T1][T2]

`tessdata_fast` 仅支持 LSTM 引擎，初始化应显式使用 `OEM_LSTM_ONLY`。训练数据需放在可读目录下的 `tessdata` 子目录；这类静态模型文件可复制到 App 私有模型目录，照片和相机帧仍仅在内存处理。[T1][T3]

本次已核对 `assets/ocr/sources.json` 中六个文件的大小和 SHA-256，全都匹配。来源固定为 `tessdata_fast` 提交 `87416418657359cb625c412a48b6e1d6d41c29bd`，总大小为 **16,959,299 字节**；OCR 语言是 `eng`、`chi_sim`、`chi_tra`、`jpn`、`kor`、`rus`。AAR 的四个 arm64 原生库未压缩总大小为 **7,514,368 字节**，不能把这两个数字直接当成最终 APK 增量；最终增量需要打包后比较。[T2][T3]

`TessBaseAPI` 不保证线程安全，不能同时对同一实例识别和销毁。特别注意：`getUTF8Text()` 的官方注释明确说该阻塞调用不能被 `stop()` 中断。需要取消识别时，应先在工作线程执行可中断的 `getHOCRText(0)`，完成后读取 UTF-8 文本与结果边界；取消时调用 `stop()`，等待识别结束后再 `recycle()`。协程取消本身不等于 JNI 识别已经退出。[T1][T2]

## 来源

以下 Gecko 源码链接均固定到上述 161 版本对应提交。

- [G1] [TranslationsParent：载荷下载、版本、语言对及词表约束](https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/toolkit/components/translations/actors/TranslationsParent.sys.mjs)
- [G2] [翻译 Worker：初始化、文字消息、Bergamot 加载及任务队列](https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/toolkit/components/translations/content/translations-engine.worker.js)
- [G3] [TranslationsUtils：集合名和语言标签匹配](https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/toolkit/components/translations/TranslationsUtils.mjs)
- [G4] [RemoteSettingsClient：get、sync、签名验证](https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/services/settings/RemoteSettingsClient.sys.mjs)
- [G5] [Attachments：avoidDownload、缓存匹配与哈希校验](https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/services/settings/Attachments.sys.mjs)
- [G6] [Translations 类型声明](https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/toolkit/components/translations/translations.d.ts)
- [G7] [TranslationsEngineChild：zstd 解压](https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/toolkit/components/translations/actors/TranslationsEngineChild.sys.mjs)
- [G8] [DecompressionStream WebIDL](https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/dom/webidl/DecompressionStream.webidl)、[ChromeUtils WebIDL](https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/dom/chrome-webidl/ChromeUtils.webidl)
- [G9] [Worker 与 ChromeWorker WebIDL](https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/dom/webidl/Worker.webidl)、[上游 Worker 包装与 transferables](https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/toolkit/components/translations/content/translations-engine.sys.mjs)
- [G10] [Remote Settings startup bundle 导入](https://github.com/mozilla-firefox/firefox/blob/33d569888c777e03a147c8318550602589eca55d/services/settings/remote-settings.sys.mjs)
- [T1] [Tesseract4Android 4.9.0 README](https://github.com/adaptech-cz/Tesseract4Android/blob/4.9.0/README.md)
- [T2] [TessBaseAPI 4.9.0：初始化、识别与取消](https://github.com/adaptech-cz/Tesseract4Android/blob/4.9.0/tesseract4android/src/main/java/com/googlecode/tesseract/android/TessBaseAPI.java)、[Android 构建配置](https://github.com/adaptech-cz/Tesseract4Android/blob/4.9.0/tesseract4android/build.gradle)
- [T3] [固定版本 tessdata_fast README 与许可](https://github.com/tesseract-ocr/tessdata_fast/tree/87416418657359cb625c412a48b6e1d6d41c29bd)
