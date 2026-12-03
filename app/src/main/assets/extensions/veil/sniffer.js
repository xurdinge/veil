"use strict";
// Observes existing traffic only. Response probes pass bytes through without extra requests.
(() => {
  const pages = new Map();
  const pending = new Map();
  const clients = new Map();
  const timers = new Map();
  const dirty = new Map();
  const responseFilters = new Map();
  let defaultDepth = 1;
  // Native settings are authoritative; collect nothing while the helper connects.
  let defaultEnabled = false;
  const normalizeDepth = value => Number.isInteger(value) && value >= 0 && value <= 2 ? value : 1;
  function stopProbes(id) {
    for (const [stream,tab] of responseFilters) if (id === undefined || tab === id) {
      responseFilters.delete(stream); try { stream.disconnect(); } catch (_) {}
    }
  }
  function setEnabled(id,p,enabled) {
    const wasEnabled = p.enabled;
    p.enabled = enabled;
    if (enabled) return;
    if (wasEnabled) p.generation = generation++;
    stopProbes(id); p.items.clear(); p.images.clear(); dirty.delete(id);
    for (const [key,r] of pending) if (r.tab === id) pending.delete(key);
    send(id,{type:"resources",full:true,items:[],origins:{}});
    p.origins = {};
  }
  globalThis.veilSniffPolicy = {setSettings(value,enabled = defaultEnabled) {
    defaultDepth = normalizeDepth(value);
    defaultEnabled = enabled !== false;
    for (const [id,p] of pages) {
      p.depth = defaultDepth; p.manualPage = null;
      setEnabled(id,p,defaultEnabled);
    }
    if (defaultDepth === 0) stopProbes();
  }};
  let generation = 0;
  const pageKey = value => {
    try { const url = new URL(value); if (!/^#!?\//.test(url.hash)) url.hash = ""; return url.href; }
    catch (_) { return value || ""; }
  };
  const freshPage = url => ({items:new Map(),origins:{},images:new Map(),url,title:"",drm:false,depth:defaultDepth,enabled:defaultEnabled,manualPage:null,generation:generation++});
  const page = (id) => {
    if (!pages.has(id)) pages.set(id, freshPage(""));
    return pages.get(id);
  };
  const send = (id, message) => {
    for (const client of clients.get(id) || []) {
      try { client.postMessage(message); } catch (_) { /* navigated away */ }
    }
  };
  function navigate(id,url,force = false) {
    if (!force && pageKey(pages.get(id)?.url) === pageKey(url)) return;
    const previous = pages.get(id);
    const next = freshPage(url);
    if (previous?.manualPage && previous.manualPage === pageKey(url)) {
      next.enabled = true; next.manualPage = previous.manualPage;
    }
    pages.set(id,next); dirty.delete(id);
    clearTimeout(timers.get(id)); timers.delete(id);
    for (const [key,r] of pending) if (r.tab === id) pending.delete(key);
    for (const [stream,tab] of responseFilters) if (tab === id) { responseFilters.delete(stream); try { stream.disconnect(); } catch (_) {} }
    send(id,{type:"reset",url});
  }
  const navigation = details => {
    if (details.frameId === 0) navigate(details.tabId,details.url);
  };
  browser.webNavigation.onCommitted.addListener(navigation);
  browser.webNavigation.onHistoryStateUpdated.addListener(navigation);
  browser.webNavigation.onReferenceFragmentUpdated.addListener(navigation);
  const update = (id) => {
    if (timers.has(id)) return;
    timers.set(id, setTimeout(() => {
      timers.delete(id);
      const p = pages.get(id);
      const changed = dirty.get(id);
      if (p && changed?.size) send(id, { type: "resources", items: [...changed.values()], origins:p.origins });
      dirty.delete(id);
    }, 150));
  };
  function classify(url, mime, size) {
    const path = new URL(url).pathname.toLowerCase();
    if (/^(text\/vtt|application\/x-subrip|text\/x-(?:ssa|ass)|application\/x-(?:ssa|ass))/.test(mime) || /\.(vtt|srt|ass|ssa)$/.test(path)) return "SUBTITLE";
    if (/^(text\/(html|css)|application\/(xhtml\+xml|json|javascript|x-javascript)|font\/)/.test(mime)) return null;
    if (/\.(ts|m4s|cmfv|cmfa|key)$/.test(path) || mime.includes("mp2t")) return null;
    if (/mpegurl|dash\+xml/.test(mime) || /\.(m3u8|mpd)$/.test(path)) return "VIDEO";
    if (mime.startsWith("video/") || /\.(mp4|webm|mkv|flv|mov)$/.test(path)) return "VIDEO";
    if (mime.startsWith("audio/") || /\.(mp3|m4a|aac|flac|ogg)$/.test(path)) return "AUDIO";
    if (mime.startsWith("image/")) return "IMAGE";
    if (/application\/(pdf|zip|x-rar-compressed|vnd\.rar|x-7z-compressed|vnd\.android\.package-archive)/.test(mime) || /\.(pdf|zip|rar|7z|apk)$/.test(path)) return "OTHER";
    return null;
  }
  function publish(r) {
    const p = pages.get(r.tab);
    if (!p || !p.enabled || !r.success || r.blocked || !r.kind || r.generation !== p.generation || (p.drm && ["VIDEO", "AUDIO"].includes(r.kind)) || (p.items.size >= 500 && !p.items.has(r.url))) return;
    const previous = p.items.get(r.url);
    const score = r.kind === "IMAGE" ? (r.score ?? previous?.score ?? (r.size >= 10240 ? 1 : 0)) : 1;
    const item = { url:r.url, headers:r.headers, mime:r.mime, size:r.size, kind:r.kind, page:p.url, title:p.title, score, ...(r.manifest ? {manifest:r.manifest} : {}),
      subtitles:r.subtitles || previous?.subtitles || [],language:r.language || previous?.language || "",label:r.label || previous?.label || "" };
    p.items.set(r.url, item);
    if (!dirty.has(r.tab)) dirty.set(r.tab, new Map());
    dirty.get(r.tab).set(r.url, item); update(r.tab);
  }
  function probe(d, r) {
    if (page(d.tabId).depth === 0) return;
    if (!["xmlhttprequest", "media", "other"].includes(d.type) || /\.(cmfv|cmfa|vtt|key)$/.test(new URL(d.url).pathname) ||
        /^(text\/(html|css)|application\/(xhtml\+xml|javascript|x-javascript)|font\/)/.test(r.mime)) return;
    if (typeof browser.webRequest.filterResponseData !== "function" || responseFilters.size >= 256) return;
    try {
      const stream = browser.webRequest.filterResponseData(d.requestId);
      responseFilters.set(stream,r.tab);
      const disconnect = () => { responseFilters.delete(stream); try { stream.disconnect(); } catch (_) {} };
      const prefix = new Uint8Array(4096);
      let used = 0;
      stream.ondata = event => {
        // Forward each chunk immediately; only a bounded prefix is inspected in memory.
        stream.write(event.data);
        const bytes = new Uint8Array(event.data);
        const count = Math.min(bytes.length, prefix.length - used);
        prefix.set(bytes.subarray(0,count),used); used += count;
        const text = new TextDecoder().decode(prefix.subarray(0,used)).trimStart();
        if (text.startsWith("#EXTM3U")) r.mime = "application/vnd.apple.mpegurl";
        else if (/^(?:<\?xml[^>]*>\s*)?<MPD[\s>]/.test(text)) r.mime = "application/dash+xml";
        else if (used >= 12 && ["ftyp","moov"].includes(String.fromCharCode(...prefix.subarray(4,8)))) r.mime = r.mime.startsWith("audio/") || text.includes("soun") && !text.includes("vide") ? "audio/mp4" : "video/mp4";
        else if (used >= 4 && prefix[0] === 0x1a && prefix[1] === 0x45 && prefix[2] === 0xdf && prefix[3] === 0xa3) r.mime = "video/webm";
        else if (used >= 3 && prefix[0] === 0x46 && prefix[1] === 0x4c && prefix[2] === 0x56) r.mime = "video/x-flv";
        else if (used >= 3 && (text.startsWith("ID3") || prefix[0] === 255 && (prefix[1] & 0xe0) === 0xe0)) r.mime = "audio/mpeg";
        else if (used >= 377 && prefix[0] === 0x47 && prefix[188] === 0x47 && prefix[376] === 0x47 && !/\.ts$/.test(new URL(d.url).pathname)) r.mime = "video/mp2t";
        else if (used < prefix.length) return;
        else { disconnect(); return; }
        r.probedMime = r.mime;
        r.kind = r.mime.startsWith("audio/") ? "AUDIO" : "VIDEO"; publish(r); disconnect();
      };
      stream.onstop = () => { responseFilters.delete(stream); stream.close(); };
      stream.onerror = disconnect;
    } catch (_) { /* unsupported channel: leave the original response intact */ }
  }
  browser.webRequest.onBeforeRequest.addListener((d) => {
    if (d.tabId < 0 || d.method !== "GET") return;
    if (d.type === "main_frame") {
      navigate(d.tabId,d.url,true);
    }
    if (!page(d.tabId).enabled) return;
    if (pending.size >= 2000) pending.delete(pending.keys().next().value);
    const request = { tab: d.tabId, url: d.url, requestType:d.type, headers: {}, mime:"", size:-1, generation: page(d.tabId).generation };
    pending.set(d.requestId, request);
    probe(d,request);
  }, { urls: ["http://*/*", "https://*/*"] }, ["blocking"]);
  browser.webRequest.onSendHeaders.addListener((d) => {
    const r = pending.get(d.requestId);
    if (!r) return;
    let bytes = 0;
    for (const h of d.requestHeaders || []) {
      if (h.value !== undefined && (bytes += h.name.length + h.value.length) <= 65536) r.headers[h.name] = h.value;
    }
    const p = pages.get(r.tab);
    if (p && r.generation === p.generation && Object.keys(p.origins).length < 64) p.origins[new URL(d.url).origin] = r.headers;
  }, { urls: ["http://*/*", "https://*/*"] }, ["requestHeaders"]);
  browser.webRequest.onHeadersReceived.addListener((d) => {
    const r = pending.get(d.requestId);
    if (!r || d.statusCode < 200 || d.statusCode >= 300) return;
    r.success = true;
    const h = Object.fromEntries((d.responseHeaders || []).map((v) => [v.name.toLowerCase(), v.value || ""]));
    const declaredMime = (h["content-type"] || "").split(";")[0].toLowerCase();
    r.mime = r.probedMime === "video/mp4" && declaredMime.startsWith("audio/") ? declaredMime : r.probedMime || declaredMime;
    r.size = Number(h["content-length"]) || -1;
    const range = (h["content-range"] || "").match(/\/(\d+)$/);
    if (range) r.size = Number(range[1]);
    r.kind = r.probedMime ? (r.mime.startsWith("audio/") ? "AUDIO" : "VIDEO") : classify(d.url, r.mime, r.size);
    if (r.kind === "IMAGE" && !["image","imageset"].includes(r.requestType)) r.kind = null;
    r.url = d.url;
    if (r.kind) publish(r);
  }, { urls: ["http://*/*", "https://*/*"] }, ["responseHeaders"]);
  browser.webRequest.onCompleted.addListener((d) => {
    pending.delete(d.requestId);
  }, { urls: ["http://*/*", "https://*/*"] });
  browser.webRequest.onErrorOccurred.addListener((d) => {
    const r = pending.get(d.requestId); pending.delete(d.requestId);
    if (r && /BLOCKED/.test(d.error || "")) r.blocked = true;
    if (r && r.generation === pages.get(r.tab)?.generation && /BLOCKED/.test(d.error || "")) {
      pages.get(r.tab)?.items.delete(r.url); dirty.get(r.tab)?.delete(r.url);
      send(r.tab, { type: "remove", urls: [r.url] });
    }
  }, { urls: ["<all_urls>"] });
  browser.runtime.onConnect.addListener((port) => {
    if (port.name !== "veilSniffPage" || !port.sender.tab) return;
    const id = port.sender.tab.id;
    if (!clients.has(id)) clients.set(id, new Set());
    clients.get(id).add(port);
    port.postMessage({ type: "resources", full: true, items: [...page(id).items.values()], origins:page(id).origins });
    port.onMessage.addListener((msg) => {
      const p = page(id);
      if (port.sender.frameId === 0 && msg.page && p.url && pageKey(msg.page) !== pageKey(p.url)) return;
      if (msg.type === "config" && port.sender.frameId === 0) {
        p.depth = normalizeDepth(msg.depth);
        p.manualPage = msg.manual && msg.enabled ? pageKey(p.url || msg.page) : null;
        setEnabled(id,p,msg.enabled !== false);
        if (p.depth === 0) stopProbes(id);
        port.postMessage({type:"configured",enabled:p.enabled,page:p.url || msg.page,depth:p.depth});
      }
      if (!p.enabled) return;
      if (msg.type === "subtitles" && Array.isArray(msg.items)) {
        for (const entry of msg.items.slice(0,100)) try {
          const url = new URL(entry.url);
          if (!["http:","https:"].includes(url.protocol)) continue;
          const language = String(entry.language || "").slice(0,64), label = String(entry.label || "").slice(0,256);
          const old = p.items.get(url.href);
          publish({tab:id,generation:p.generation,success:true,kind:"SUBTITLE",url:url.href,mime:old?.mime || "text/vtt",size:old?.size ?? -1,
            headers:old?.headers || p.origins[url.origin] || {},language,label});
          const video = p.items.get(entry.video);
          if (video?.kind === "VIDEO") {
            const subtitles = [...(video.subtitles || []).filter(item => item.url !== url.href),{url:url.href,language,label,mime:old?.mime || "text/vtt"}];
            publish({...video,tab:id,generation:p.generation,success:true,subtitles});
          }
        } catch (_) {}
      }
      if (msg.type === "title" && port.sender.frameId === 0) p.title = String(msg.title || "").slice(0, 1024);
      if (msg.type === "manifest" && p.depth === 2 && typeof msg.text === "string" && msg.text.length <= 1048576 && !p.drm) {
        const text = msg.text.trimStart();
        if (!text.startsWith("#EXTM3U") && !/^(?:<\?xml[^>]*>\s*)?<MPD[\s>]/.test(text)) return;
        if (/METHOD=(?:SAMPLE-AES|SAMPLE-AES-CTR)|<ContentProtection[\s>]/i.test(text)) return;
        let hash = 2166136261; for (let i = 0; i < text.length; i++) hash = Math.imul(hash ^ text.charCodeAt(i),16777619);
        const base = String(msg.base || p.url); let url;
        try { url = new URL(base); if (!["http:","https:"].includes(url.protocol)) return; } catch (_) { return; }
        url.hash = "veil-manifest-"+(hash>>>0).toString(16);
        publish({tab:id,generation:p.generation,success:true,kind:"VIDEO",url:url.href,headers:p.origins[url.origin] || {},
          mime:text.startsWith("#EXTM3U") ? "application/vnd.apple.mpegurl" : "application/dash+xml",size:text.length,manifest:text});
      }
      if (msg.type === "images" && Array.isArray(msg.items)) {
        const frame = port.sender.frameId || 0;
        const known = p.images.get(frame) || new Set();
        for (const value of (msg.removed || []).slice(0,500)) {
          known.delete(value);
          if (![...p.images.entries()].some(([other,urls]) => other !== frame && urls.has(value))) {
            const item = p.items.get(value);
            if (item?.kind === "IMAGE") { p.items.delete(value); dirty.get(id)?.delete(value); send(id,{type:"remove",urls:[value]}); }
          }
        }
        for (const image of msg.items.slice(0,500)) {
          try {
            const url = new URL(image.url);
            if (!["http:","https:"].includes(url.protocol)) continue;
            known.add(url.href);
            const old = p.items.get(url.href);
            publish({tab:id,generation:p.generation,success:true,kind:"IMAGE",url:url.href,mime:old?.mime || "image/*",size:old?.size ?? -1,
              headers:old?.headers || p.origins[url.origin] || {},score:Number(image.score) || 0});
          } catch (_) {}
        }
        p.images.set(frame,known);
      }
      if (msg.type === "drm") {
        p.drm = true;
        for (const [url, item] of p.items) if (["VIDEO", "AUDIO"].includes(item.kind)) {
          p.items.delete(url); dirty.get(id)?.delete(url);
        }
        send(id, { type: "drm" });
      }
    });
    port.onDisconnect.addListener(() => clients.get(id)?.delete(port));
  });
  browser.tabs.onRemoved.addListener((id) => {
    for (const [stream,tab] of responseFilters) if (tab === id) { responseFilters.delete(stream); try { stream.disconnect(); } catch (_) {} }
    pages.delete(id); clients.delete(id); dirty.delete(id);
    clearTimeout(timers.get(id)); timers.delete(id);
    for (const [key, r] of pending) if (r.tab === id) pending.delete(key);
  });
})();
