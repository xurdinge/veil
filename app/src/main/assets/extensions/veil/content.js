(() => {
  const native = browser.runtime.connectNative("veilSniff");
  const background = browser.runtime.connect({ name: "veilSniffPage" });
  const sendPage = message => background.postMessage({...message,page:location.href});
  let sniffEnabled = false;
  let stopDeep = () => {};
  native.onMessage.addListener(message => {
    if (message.type !== "config") return;
    sniffEnabled = message.enabled !== false;
    sendPage({type:"config",depth:message.depth,enabled:sniffEnabled,manual:message.manual});
    if (sniffEnabled) scheduleScan(); else { clearTimeout(scanTimer); imageScores.clear(); }
    stopDeep(); stopDeep = () => {};
    if (!sniffEnabled || !message.deep || location.origin !== message.origin) return;
    const page = window.wrappedJSObject;
    const undo = []; const seen = new Set(); let active = true;
    function text(value) {
      if (!active || typeof value !== "string" || value.length > 1048576) return;
      const trimmed = value.trimStart();
      if (!(trimmed.startsWith("#EXTM3U") || /^(?:<\?xml[^>]*>\s*)?<MPD[\s>]/.test(trimmed)) || seen.has(trimmed) || seen.size >= 8) return;
      seen.add(trimmed); sendPage({type:"manifest",text:trimmed,base:document.baseURI});
    }
    function inspect(value,depth = 0,budget = {left:512}) {
      if (budget.left-- <= 0) return;
      if (typeof value === "string") { text(value); return; }
      if (!value || typeof value !== "object" || depth >= 4) return;
      for (const key of Object.keys(value).slice(0,128)) { const d = Object.getOwnPropertyDescriptor(value,key); if (d && "value" in d) inspect(d.value,depth+1,budget); }
    }
    function hook(owner,key,after) {
      const original = owner[key];
      const replacement = exportFunction(function (...args) { const result = Reflect.apply(original,this,args); try { after(args,result); } catch (_) {} return result; },page);
      owner[key] = replacement;
      undo.push(() => { if (owner[key] === replacement) owner[key] = original; });
    }
    hook(page.JSON,"parse",(_,result) => inspect(result));
    hook(page.TextDecoder.prototype,"decode",(_,result) => text(result));
    hook(page.URL,"createObjectURL",args => { const blob = args[0]; if (blob instanceof page.Blob && blob.size <= 1048576 && /text|json|mpegurl|dash|xml|octet-stream/i.test(blob.type)) blob.text().then(text,() => {}); });
    stopDeep = () => { active = false; undo.reverse().forEach(fn => fn()); seen.clear(); };
  });
  background.onMessage.addListener(message => {
    if (message.type === "reset") { imageScores.clear(); scheduleScan(); }
    if (window === window.top) native.postMessage(message);
  });
  native.onDisconnect.addListener(() => background.disconnect());
  let scanTimer;
  const imageScores = new Map();
  function scanImages() {
    if (!sniffEnabled) return;
    const items = []; const counts = new Map(); const suppressed = new Set();
    for (const img of document.images) {
      if (img.complete && !img.naturalWidth && !img.dataset.src && !img.dataset.original) continue;
      const url = img.currentSrc || img.src || img.dataset.src || img.dataset.original;
      if (!url || !/^https?:/i.test(url)) continue;
      const style = getComputedStyle(img); const rect = img.getBoundingClientRect();
      if (rect.width <= 0 || rect.height <= 0 || style.display === "none" || style.visibility === "hidden" || img.hidden ||
          typeof img.checkVisibility === "function" && !img.checkVisibility({checkOpacity:true,checkVisibilityCSS:true})) { suppressed.add(url); continue; }
      const width = img.naturalWidth || rect.width; const height = img.naturalHeight || rect.height;
      const small = Math.max(rect.width,rect.height) <= 64 || width <= 64 && height <= 64;
      let score = small ? -2 : width >= 200 && height >= 200 ? 2 : 0;
      if (!small && img.closest("article,main,[role=main]")) score += 2;
      if (img.closest("header,footer,nav,[role=navigation]")) score -= 2;
      if (/\.svg(?:[?#]|$)/i.test(url)) score -= 2;
      counts.set(url,(counts.get(url) || 0)+1); items.push({url,score});
      if (items.length >= 500) break;
    }
    for (const item of items) if (counts.get(item.url) > 2) item.score -= 2;
    const changed = items.filter(item => imageScores.get(item.url) !== item.score);
    const active = new Set(items.map(item => item.url));
    const removed = [...new Set([...imageScores.keys(),...suppressed])].filter(url => !active.has(url)).slice(0,500);
    removed.forEach(url => imageScores.delete(url));
    for (const item of changed) imageScores.set(item.url,item.score);
    if (changed.length || removed.length) sendPage({type:"images",items:changed,removed});
    const subtitles = [];
    for (const video of document.querySelectorAll("video,audio")) for (const track of video.querySelectorAll("track[src]")) {
      if (!["subtitles","captions"].includes(track.kind)) continue;
      try {
        const url = new URL(track.src,document.baseURI);
        if (!["http:","https:"].includes(url.protocol)) continue;
        subtitles.push({url:url.href,language:track.srclang || "",label:track.label || "",video:video.currentSrc || video.src || ""});
      } catch (_) {}
      if (subtitles.length >= 100) break;
    }
    if (subtitles.length) sendPage({type:"subtitles",items:subtitles});
  }
  function scheduleScan() { clearTimeout(scanTimer); if (sniffEnabled) scanTimer = setTimeout(scanImages,500); }
  document.addEventListener("load",event => { if (event.target?.tagName === "IMG") scheduleScan(); },true);
  document.addEventListener("DOMContentLoaded",() => {
    scanImages(); new MutationObserver(scheduleScan).observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:["src","srcset","data-src","data-original","class","style","srclang","label","kind"]});
  },{once:true});
  document.addEventListener("encrypted", () => sendPage({ type: "drm" }), true);
  document.addEventListener("DOMContentLoaded", () => sendPage({ type: "title", title: document.title }), { once: true });
  // Installed only while requested. The page's appendBuffer still runs synchronously as usual.
  let recording = null;
  native.onMessage.addListener(message => {
    if (message.type === "captureAck") { recording?.ack(message); return; }
    if (message.type !== "config") return;
    if (!sniffEnabled || !message.record) { recording?.stop(false); return; }
    if (recording) return;
    const page = window.wrappedJSObject;
    if (!page.MediaSource || !page.SourceBuffer) return;
    const oldAdd = page.MediaSource.prototype.addSourceBuffer;
    const oldAppend = page.SourceBuffer.prototype.appendBuffer;
    const owners = new WeakMap(); let selected = null; const queue = [];
    let enabled = true, waiting = false, buffered = 0, sequence = 0, timer, failed = false;
    const started = Math.min(...Array.from(document.querySelectorAll("video,audio"),media => media.currentTime || 0),0);
    const duration = () => Math.max(1,...Array.from(document.querySelectorAll("video,audio"),media => (media.currentTime || 0)-started));
    function restore() {
      if (page.MediaSource.prototype.addSourceBuffer === add) page.MediaSource.prototype.addSourceBuffer = oldAdd;
      if (page.SourceBuffer.prototype.appendBuffer === append) page.SourceBuffer.prototype.appendBuffer = oldAppend;
    }
    function drain() {
      if (waiting || failed) return;
      if (!queue.length) {
        if (!enabled) { native.postMessage({type:"captureEnd",duration:duration()}); recording = null; }
        return;
      }
      const item = queue[0]; const part = item.bytes.subarray(item.offset,item.offset+256*1024);
      let binary = ""; for (let i = 0; i < part.length; i += 8192) binary += String.fromCharCode(...part.subarray(i,i+8192));
      item.sent = part.length; waiting = true;
      native.postMessage({type:"captureChunk",seq:++sequence,mime:item.mime,data:btoa(binary)});
      timer = setTimeout(() => stop(true),10000);
    }
    function stop(abort,reason = "") {
      enabled = false; restore();
      if (abort) {
        failed = true; clearTimeout(timer); queue.forEach(item => item.bytes.fill(0)); queue.length = 0;
        native.postMessage({type:"captureAbort",reason}); recording = null;
      } else drain();
    }
    const add = exportFunction(function (mime) {
      const buffer = Reflect.apply(oldAdd,this,[mime]); owners.set(buffer,{source:this,mime:String(mime)}); return buffer;
    },page);
    const append = exportFunction(function (data) {
      const result = Reflect.apply(oldAppend,this,[data]);
      if (enabled) try {
        if (buffered+data.byteLength > 16*1024*1024) { stop(true); return result; }
        // Do not call slice/subarray on a page-owned typed array: its species
        // constructor belongs to another compartment and may also be overridden.
        const view = new page.Uint8Array(data.buffer || data,data.byteOffset || 0,data.byteLength);
        const bytes = new Uint8Array(view.length);
        for (let i = 0; i < bytes.length; i++) bytes[i] = view[i];
        let owner = owners.get(this);
        if (!owner) {
          const header = new TextDecoder().decode(bytes.subarray(0,4096));
          owner = {source:null,mime:header.includes('soun') && !header.includes('vide') ? 'audio/mp4' : 'video/mp4'};
          owners.set(this,owner);
        }
        if (owner.source && selected && selected !== owner.source) return result;
        if (owner.source) selected = owner.source;
        if (buffered+bytes.length > 16*1024*1024) { stop(true); return result; }
        buffered += bytes.length; queue.push({mime:owner.mime,bytes,offset:0,sent:0}); drain();
      } catch (error) { stop(true,String(error)); }
      return result;
    },page);
    page.MediaSource.prototype.addSourceBuffer = add; page.SourceBuffer.prototype.appendBuffer = append;
    recording = {stop,ack(message) {
      if (!waiting || message.seq !== sequence) return;
      clearTimeout(timer); waiting = false;
      if (message.error) { stop(true); return; }
      const item = queue[0]; if (!item) return;
      item.offset += item.sent; buffered -= item.sent;
      if (item.offset >= item.bytes.length) { item.bytes.fill(0); queue.shift(); }
      drain();
    }};
  });
  document.addEventListener("encrypted",() => recording?.stop(true),true);
  document.addEventListener("ended",() => recording?.stop(false),true);
  window.addEventListener("pagehide",() => recording?.stop(false),{once:true});
})();
