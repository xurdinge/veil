const fs = require("node:fs");
const vm = require("node:vm");
const assert = require("node:assert/strict");
const path = require("node:path");
const listeners = {};
const timers = [];
const event = (name) => ({ addListener: (fn) => { listeners[name] = fn; } });
const browser = {
  webRequest: Object.fromEntries(["onBeforeRequest", "onSendHeaders", "onHeadersReceived", "onCompleted", "onErrorOccurred"].map((name) => [name, event(name)])),
  runtime: { onConnect: event("onConnect") }, tabs: { onRemoved: event("onRemoved") },
  webNavigation: Object.fromEntries(["onCommitted", "onHistoryStateUpdated", "onReferenceFragmentUpdated"].map(name => [name,event(name)])),
};
const filters = new Map();
browser.webRequest.filterResponseData = id => {
  const filter = {written:[], write(bytes) {this.written.push(Buffer.from(bytes));}, disconnect() {this.disconnected=true;}, close() {this.closed=true;}};
  filters.set(id, filter); return filter;
};
const sniffContext = {
  browser, URL, TextDecoder, Uint8Array, setTimeout: (fn) => { timers.push(fn); return timers.length - 1; }, clearTimeout: (id) => { timers[id] = null; },
};
vm.runInNewContext(fs.readFileSync(path.join(__dirname, "../app/src/main/assets/extensions/veil/sniffer.js"), "utf8"), sniffContext);
sniffContext.veilSniffPolicy.setSettings(1,true);
const flush = () => { timers.splice(0).forEach((fn) => fn?.()); };
const connect = (id) => {
  const client = { name: "veilSniffPage", sender: { tab: { id }, frameId: 0 }, messages: [],
    postMessage(message) { this.messages.push(JSON.parse(JSON.stringify(message))); },
    onMessage: { addListener(fn) { client.receive = fn; } }, onDisconnect: { addListener() {} },
  };
  listeners.onConnect(client); return client;
};
const snapshot = (client) => {
  const items = new Map();
  for (const msg of client.messages) {
    if (msg.type === "reset" || msg.full) items.clear();
    if (msg.type === "resources") msg.items.forEach((item) => items.set(item.url, item));
    if (msg.type === "remove") msg.urls.forEach((url) => items.delete(url));
    if (msg.type === "drm") for (const [url, item] of items) if (["VIDEO", "AUDIO"].includes(item.kind)) items.delete(url);
  }
  return [...items.values()];
};
let next = 1;
function request(tabId, name, mime, length, options = {}) {
  const details = { tabId, requestId: String(next++), url: `https://fixture.test/${name}`, method: "GET", type: options.type || (mime.startsWith("image/") ? "image" : "media") };
  listeners.onBeforeRequest(details);
  listeners.onSendHeaders({ ...details, requestHeaders: [{ name: "Cookie", value: "private=session" }, { name: "Referer", value: "https://fixture.test/page" }] });
  const headers = [{ name: "Content-Type", value: mime }];
  if (length !== undefined) headers.push({ name: "Content-Length", value: String(length) });
  listeners.onHeadersReceived({ ...details, statusCode: 200, responseHeaders: headers });
  if (options.blocked) listeners.onErrorOccurred({ ...details, error: "NS_ERROR_BLOCKED_BY_POLICY" });
  else if (!options.streaming) listeners.onCompleted(details);
  flush(); return details;
}
const regular = connect(1), privateTab = connect(2);
request(1, "movie.mp4", "video/mp4", 1024 * 1024 * 1024, { streaming: true });
assert.equal(snapshot(regular).length, 1, "a streaming response must be detected before completion");
assert.equal(snapshot(regular)[0].headers.Cookie, "private=session");
request(1, "small.jpg", "image/jpeg", 51200);
request(1, "unknown.jpg", "image/jpeg");
request(1, "large.jpg", "image/jpeg", 51201);
request(1, "part.ts", "video/mp2t", 102400);
request(1, "part.m4s", "video/mp4", 102400);
request(1, "script.mp4", "application/javascript", 200000);
request(1, "page.pdf", "text/html", 200000);
request(1, "ad.mp4", "video/mp4", 200000, { blocked: true });
assert.equal(snapshot(regular).length, 4, "retain small and unknown images for the optional image list; omit segments, scripts, pages and blocked requests");
request(2, "secret.m3u8", "application/vnd.apple.mpegurl", 1000);
assert.equal(snapshot(privateTab).length, 1);
assert.equal(snapshot(regular).length, 4, "tabs must never share resources");
request(1, "movie.mp4", "video/mp4", 200000);
assert.equal(snapshot(regular).length, 4, "URLs are unique");
for (let i = 0; i < 600; i++) request(2, `file${i}.zip`, "application/zip", 1000);
assert.equal(snapshot(privateTab).length, 500, "the resource cap is enforced");
regular.receive({ type: "drm" });
assert.deepEqual(snapshot(regular).map((r) => r.kind), ["IMAGE","IMAGE","IMAGE"]);
const pendingDrm = connect(3);
const encrypted = { tabId: 3, requestId: "encrypted", method: "GET", type: "media", url: "https://fixture.test/encrypted.mp4" };
listeners.onBeforeRequest(encrypted);
listeners.onHeadersReceived({ ...encrypted, statusCode: 200, responseHeaders: [{ name: "Content-Type", value: "video/mp4" }] });
pendingDrm.receive({ type: "drm" });
flush();
assert.equal(snapshot(pendingDrm).length, 0, "a pending delta must not restore DRM resources");
const stale = { tabId: 1, requestId: "stale", method: "GET", type: "media", url: "https://fixture.test/stale.mp4" };
listeners.onBeforeRequest(stale);
listeners.onBeforeRequest({ ...stale, requestId: "new", type: "main_frame", url: "https://fixture.test/new" });
listeners.onHeadersReceived({ ...stale, statusCode: 200, responseHeaders: [{ name: "Content-Type", value: "video/mp4" }] });
flush();
assert.equal(snapshot(regular).length, 0, "responses from a previous navigation must not reappear");
const reloaded = connect(4);
const oldAborted = { ...stale, tabId: 4, requestId: "old-aborted", url: "https://fixture.test/reloaded.mp4" };
listeners.onBeforeRequest(oldAborted);
listeners.onBeforeRequest({ ...oldAborted, requestId: "reload", type: "main_frame", url: "https://fixture.test/reloaded-page" });
request(4, "reloaded.mp4", "video/mp4", 100000);
listeners.onErrorOccurred({ ...oldAborted, error: "NS_BINDING_ABORTED" });
assert.equal(snapshot(reloaded).length, 1, "an aborted request from the old document must not remove a current resource");
listeners.onRemoved(2);
assert.equal(snapshot(connect(2)).length, 0, "closed tabs discard their resource state");
console.log("Sniffer observation, filtering, DRM, tab isolation and lifetime checks passed.");

const cancelled = connect(8);
const playable = request(8, "signed.m3u8?auth_key=fixture", "binary/octet-stream", 2000, {streaming:true});
listeners.onErrorOccurred({...playable, error:"NS_BINDING_ABORTED"});
flush();
assert.equal(snapshot(cancelled).length, 1, "a player abort after a successful response must retain its playable manifest");

const disguised = connect(9);
const hidden = request(9, "media?id=fixture", "binary/octet-stream", 256, {type:"xmlhttprequest",streaming:true});
const responseFilter = filters.get(hidden.requestId);
assert.ok(responseFilter, "unknown XHR responses need a bounded, pass-through manifest probe");
const manifest = Buffer.from("#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\nsegment.ts\n#EXT-X-ENDLIST\n");
responseFilter.ondata({data:manifest.buffer.slice(manifest.byteOffset,manifest.byteOffset+manifest.length)});
flush();
assert.equal(snapshot(disguised)[0]?.mime,"application/vnd.apple.mpegurl");
assert.deepEqual(Buffer.concat(responseFilter.written),manifest,"probing must not change response bytes");
console.log("Player abort and disguised-manifest compatibility checks passed.");

const split = request(9,"chunked-stream","application/octet-stream",70,{type:"xmlhttprequest",streaming:true});
const splitFilter = filters.get(split.requestId);
for (const text of ["#EXT","M3U\n#EXT-X-ENDLIST\n"]) {
  const data = Buffer.from(text);
  splitFilter.ondata({data:data.buffer.slice(data.byteOffset,data.byteOffset+data.length)});
}
flush();
assert.ok(snapshot(disguised).some(item=>item.url.endsWith("/chunked-stream")),"manifest detection survives split network chunks");
assert.equal(splitFilter.disconnected,true,"a recognized prefix stops further inspection");

const denied = {tabId:9,requestId:"denied",method:"GET",type:"xmlhttprequest",url:"https://fixture.test/denied-stream"};
listeners.onBeforeRequest(denied);
listeners.onHeadersReceived({...denied,statusCode:403,responseHeaders:[]});
filters.get(denied.requestId).ondata({data:manifest.buffer.slice(manifest.byteOffset,manifest.byteOffset+manifest.length)});
flush();
assert.ok(!snapshot(disguised).some(item=>item.url===denied.url),"failed responses cannot become playable manifests");
console.log("Chunk boundaries and failed-response checks passed.");

// StreamFilter data and webRequest headers are delivered on different event paths.
const earlyDataClient = connect(19);
for (const statusCode of [200,403]) {
  const earlyData = {tabId:19,requestId:`early-data-${statusCode}`,method:"GET",type:"xmlhttprequest",url:`https://fixture.test/early-${statusCode}.m4s`};
  listeners.onBeforeRequest(earlyData);
  const bytes = Buffer.concat([Buffer.from([0,0,0,24]),Buffer.from("ftypisom"),Buffer.alloc(40)]);
  filters.get(earlyData.requestId).ondata({data:bytes.buffer.slice(bytes.byteOffset,bytes.byteOffset+bytes.length)});
  listeners.onHeadersReceived({...earlyData,statusCode,responseHeaders:[{name:"Content-Type",value:"audio/mp4"}]});
  flush();
}
assert.equal(snapshot(earlyDataClient).length,1,"an early response probe must wait for successful headers without losing complete m4s files");
assert.equal(snapshot(earlyDataClient)[0]?.kind,"AUDIO","declared audio type still applies when the probe runs first");

const enhanced = connect(20);
function prefix(name,mime,bytes) {
  const d = request(20,name,mime,bytes.length,{type:"xmlhttprequest",streaming:true});
  const stream = filters.get(d.requestId); assert.ok(stream);
  stream.ondata({data:bytes.buffer.slice(bytes.byteOffset,bytes.byteOffset+bytes.length)}); flush();
  assert.deepEqual(Buffer.concat(stream.written),bytes);
}
prefix("full-video.m4s","video/mp4",Buffer.concat([Buffer.from([0,0,0,24]),Buffer.from("ftypisom"),Buffer.alloc(40)]));
prefix("full-audio.m4s","audio/mp4",Buffer.concat([Buffer.from([0,0,0,24]),Buffer.from("ftypisom"),Buffer.alloc(40)]));
prefix("only-fragment.m4s","video/mp4",Buffer.concat([Buffer.from([0,0,0,24]),Buffer.from("moof"),Buffer.alloc(4090)]));
prefix("hidden-mp4","application/octet-stream",Buffer.concat([Buffer.from([0,0,0,24]),Buffer.from("ftypisom"),Buffer.alloc(40)]));
prefix("hidden-webm","application/octet-stream",Buffer.from([0x1a,0x45,0xdf,0xa3,0,0,0,0]));
prefix("hidden-flv","application/octet-stream",Buffer.from("FLV\x01\x05\x00\x00\x00\x09"));
prefix("hidden-mp3","application/octet-stream",Buffer.from("ID3\x04\x00\x00\x00\x00\x00\x00"));
assert.equal(snapshot(enhanced).length,6);
assert.equal(snapshot(enhanced).find(x => x.url.endsWith("full-audio.m4s")).kind,"AUDIO");
request(20,"disguised-segment.jpg","image/jpeg",100000,{type:"xmlhttprequest"});
assert.ok(!snapshot(enhanced).some(x=>x.url.endsWith("disguised-segment.jpg")));
enhanced.receive({type:"images",items:[{url:"https://fixture.test/cached-body.webp",score:4},{url:"https://fixture.test/logo.svg",score:-3}]});flush();
assert.equal(snapshot(enhanced).find(x => x.url.endsWith("cached-body.webp")).score,4);
assert.equal(snapshot(enhanced).find(x => x.url.endsWith("logo.svg")).score,-3);
enhanced.receive({type:"config",depth:2});
enhanced.receive({type:"manifest",base:"https://fixture.test/player/",text:"#EXTM3U\n#EXTINF:2,\nsegment.ts\n#EXT-X-ENDLIST\n"});flush();
const inline = snapshot(enhanced).find(x=>x.manifest);
assert.ok(inline?.url.startsWith("https://fixture.test/player/#veil-manifest-"));
const prior = snapshot(enhanced).length;
enhanced.receive({type:"manifest",base:"https://fixture.test/",text:'#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI="key"\n'});flush();
assert.equal(snapshot(enhanced).length,prior);
console.log("Complete m4s, media magic, cached image ranking, inline manifests and DRM rejection passed.");

const spa = connect(30);
request(30,"parent-thumbnail.jpg","image/jpeg",50000);
const parentLate = {tabId:30,requestId:"parent-late",method:"GET",type:"media",url:"https://fixture.test/parent-video.mp4"};
listeners.onBeforeRequest(parentLate);
listeners.onHistoryStateUpdated?.({tabId:30,frameId:0,url:"https://fixture.test/video/current"});
listeners.onHeadersReceived({...parentLate,statusCode:200,responseHeaders:[{name:"Content-Type",value:"video/mp4"}]});
spa.receive({type:"images",page:"https://fixture.test/",items:[{url:"https://fixture.test/parent-cached.jpg",score:4}]});
flush();
assert.equal(snapshot(spa).length,0,"a video opened with pushState must not retain parent requests or stale page image scans");
request(30,"current.mp4","video/mp4",200000);
spa.receive({type:"images",page:"https://fixture.test/video/current",items:[{url:"https://fixture.test/current-cover.jpg",score:4}]});flush();
assert.equal(snapshot(spa).length,2,"new page requests and current cached images remain available");
spa.receive({type:"images",page:"https://fixture.test/video/current",items:[],removed:["https://fixture.test/current-cover.jpg"]});flush();
assert.equal(snapshot(spa).length,1,"images hidden by a retained parent view disappear from the current page list");
listeners.onCommitted({tabId:30,frameId:0,url:"https://fixture.test/video/current"});flush();
assert.equal(snapshot(spa).length,1,"committing the same navigation must not erase its already observed media");
listeners.onReferenceFragmentUpdated({tabId:30,frameId:0,url:"https://fixture.test/video/current#comments"});flush();
assert.equal(snapshot(spa).length,1,"scrolling to an anchor within a page preserves its media");
listeners.onCommitted({tabId:30,frameId:1,url:"https://embedded.test/player"});flush();
assert.equal(snapshot(spa).length,1,"embedded-frame navigation does not clear the current page's media");
listeners.onHistoryStateUpdated({tabId:30,frameId:0,url:"https://fixture.test/"});flush();
assert.equal(snapshot(spa).length,0,"returning to the parent page starts a new resource scope as well");
console.log("Same-document navigation and late parent-resource exclusion passed.");

sniffContext.veilSniffPolicy.setSettings(0);
const basic = connect(40);
const basicUnknown = request(40,"unknown-basic","application/octet-stream",100,{type:"xmlhttprequest"});
assert.equal(filters.has(basicUnknown.requestId),false,"basic depth must not inspect response bodies");
basic.receive({type:"manifest",base:"https://fixture.test/",text:"#EXTM3U\n#EXT-X-ENDLIST\n"});flush();
assert.equal(snapshot(basic).length,0,"lower depth must reject late manifests from retired page hooks");
request(40,"basic.mp4","video/mp4",10000);
assert.equal(snapshot(basic).length,1,"basic depth still observes typed media");
listeners.onHistoryStateUpdated({tabId:40,frameId:0,url:"https://fixture.test/next-basic"});
const basicNext = request(40,"unknown-next","application/octet-stream",100,{type:"xmlhttprequest"});
assert.equal(filters.has(basicNext.requestId),false,"basic depth survives page navigation");
sniffContext.veilSniffPolicy.setSettings(1);
const standardUnknown = request(40,"unknown-standard","application/octet-stream",100,{type:"xmlhttprequest",streaming:true});
assert.ok(filters.has(standardUnknown.requestId),"standard depth restores bounded response inspection");
basic.receive({type:"config",depth:0});
assert.equal(filters.get(standardUnknown.requestId).disconnected,true,"lowering depth retires active response probes");
sniffContext.veilSniffPolicy.setSettings(-1);
const invalidUnknown = request(40,"invalid-depth","application/octet-stream",100,{type:"xmlhttprequest"});
assert.ok(filters.has(invalidUnknown.requestId),"invalid persisted depth falls back to standard");
console.log("Depth policy, navigation, active probe cleanup and fallback checks passed.");

sniffContext.veilSniffPolicy.setSettings(2,false);
const manual = connect(50);
request(50,"manual-page","text/html",100,{type:"main_frame"});
const offRequest = request(50,"off.mp4","video/mp4",10000);
assert.equal(filters.has(offRequest.requestId),false);
assert.equal(snapshot(manual).length,0,"disabled sniffing must collect no resources");
manual.receive({type:"config",depth:2,enabled:true,manual:true,page:"https://fixture.test/manual-page"});
request(50,"on.mp4","video/mp4",10000);
assert.equal(snapshot(manual).length,1,"explicit activation starts this page");
const otherOff = connect(51);
request(51,"other-off.mp4","video/mp4",10000);
assert.equal(snapshot(otherOff).length,0,"manual activation must not enable another tab");
request(50,"manual-page","text/html",100,{type:"main_frame"});
request(50,"after-reload.mp4","video/mp4",10000);
assert.equal(snapshot(manual).length,1,"manual activation survives the reload that starts observation");
listeners.onHistoryStateUpdated({tabId:50,frameId:0,url:"https://fixture.test/another-page"});
request(50,"after-navigation.mp4","video/mp4",10000);
assert.equal(snapshot(manual).length,0,"a new page requires its own explicit activation");
sniffContext.veilSniffPolicy.setSettings(1,true);
request(51,"automatic.mp4","video/mp4",10000);
assert.equal(snapshot(otherOff).length,1,"enabling the default resumes automatic observation");
console.log("Disabled-by-default, manual activation, reload and tab isolation checks passed.");

sniffContext.veilSniffPolicy.setSettings(1,true);
const captioned = connect(62);
request(62,"captioned.mp4","video/mp4",1000);
for (const [name,mime] of [["captions.vtt","text/vtt"],["captions.srt","application/x-subrip"],["captions.ass","text/x-ass"]]) {
  request(62,name,mime,100);
  assert.equal(snapshot(captioned).find(item => item.url.endsWith(name))?.kind,"SUBTITLE");
}
captioned.receive({type:"subtitles",items:[{url:"https://fixture.test/captions.vtt",video:"https://fixture.test/captioned.mp4",language:"en",label:"English"}]});
flush();
assert.equal(snapshot(captioned).find(item => item.kind === "VIDEO").subtitles[0].language,"en");
assert.equal(snapshot(captioned).find(item => item.url.endsWith("captions.vtt")).language,"en");
listeners.onCommitted({tabId:62,frameId:0,url:"https://fixture.test/next"}); flush();
assert.equal(snapshot(captioned).length,0,"subtitle metadata belongs to the current page");
console.log("Independent captions, document language metadata and navigation isolation passed.");
