// Runs inside lite-document's closure. Only report URLs from the current document.
const media = (() => {
  const page = () => /^#!?\//.test(location.hash) ? location.href : location.href.split('#')[0];
  const blobs = new WeakMap(), objectURLs = new Map(), responses = new WeakMap();
  const requests = new WeakMap(), reported = new Map(), roots = new WeakSet();
  const decode = TextDecoder.prototype.decode;
  const pending = [], earlyRoots = [];
  let configured = false, current = page(), generation = 0, reading = 0, since = 0, active = false, lastDepth = 0;
  const save = (map,key,value,max) => {
    if (map.size >= max && !map.has(key)) map.delete(map.keys().next().value);
    map.set(key,value);
  };
  function reset() {
    current = page(); generation++; since = performance.now();
    reported.clear(); objectURLs.clear(); pending.length = 0;
  }
  function ticket() {
    if (current !== page()) reset();
    return generation;
  }
  function live(id) { return enabled && id === generation && current === page(); }
  function configure() {
    configured = true;
    if (!enabled) { active = false; reset(); earlyRoots.length = 0; return; }
    ticket();
    for (const task of pending.splice(0)) {
      try { task(); } catch (_) {}
    }
    if (!active || depth === 2 && lastDepth !== 2) {
      active = true;
      scan(document);
      for (const root of earlyRoots.splice(0)) scan(root);
    }
    lastDepth = depth;
  }
  function start(task) {
    if (enabled) { try { task(); } catch (_) {} }
    else if (!configured && pending.length < 32) pending.push(task);
  }
  // A detached frame may never get a reply. Release any queued responses promptly.
  setTimeout(() => {
    if (!configured) { configured = true; reset(); earlyRoots.length = 0; }
  },2000);
  function resolve(value) {
    if (!value || value.length > 16384) return '';
    return value.startsWith('blob:') ? objectURLs.get(value)?.url || '' : value;
  }
  function content(data) {
    if (data.type === 'subtitles') {
      for (const entry of data.items) entry.video = resolve(entry.video);
    }
    observe(data);
  }
  function report(url,mime='',size=-1) {
    if (!enabled || typeof url !== 'string' || !/^https?:/i.test(url) || url.length > 16384) return;
    if (/\.(?:ts|cmfv|cmfa|key)(?:[?#]|$)/i.test(url)) return;
    const length = Number(size) || -1;
    const previous = reported.get(url);
    if (previous && previous.mime === mime && (length <= 0 || previous.size === length)) return;
    save(reported,url,{mime,size:length},512);
    observe({type:'resource',url,mime,size:length});
  }
  // Narrowly scoped to known player fields. Never send a site's JSON or its
  // recommendations across the bridge. No additional network probes.
  function candidate(value,format,base) {
    if (typeof value !== 'string' || !value || value.length > 1400000) return;
    try {
      if (/^data:(?:application\/(?:vnd\.apple\.mpegurl|x-mpegurl|dash\+xml)|audio\/mpegurl)[;,]/i.test(value)) {
        const comma = value.indexOf(',');
        if (comma < 0) return;
        const body = value.slice(comma+1);
        value = /;base64$/i.test(value.slice(0,comma)) ?
          decode.call(new TextDecoder(),Uint8Array.from(atob(body),c=>c.charCodeAt(0))) : decodeURIComponent(body);
      }
      if (/^\s*(?:#EXTM3U\s|(?:<\?xml[^>]*>\s*)?<MPD[\s>])/i.test(value)) {
        if (value.length <= 1048576) observe({type:'manifest',text:value.trimStart(),base});
        return;
      }
      if (value.length > 16384 || /[\r\n]/.test(value)) return;
      const url = new URL(value,base);
      if (url.username || url.password || !/^https?:$/.test(url.protocol)) return;
      if (/\.m3u8$/i.test(url.pathname) || /^(hls|m3u8)$|mpegurl/i.test(format))
        report(url.href,'application/vnd.apple.mpegurl');
      else if (/\.mpd$/i.test(url.pathname) || /^(dash|mpd)$|dash\+xml/i.test(format))
        report(url.href,'application/dash+xml');
      else if (/\.(mp4|webm|mkv|flv|mov|m4v)$/i.test(url.pathname) || /^(video\/|mp4$)/i.test(format))
        report(url.href,'video/*');
    } catch (_) {}
  }
  function config(data,source) {
    if (!live(source.id) || depth !== 2) return;
    let budget = 96;
    function walk(obj,level,inPlayer) {
      if (level > 5 || !obj || typeof obj !== 'object' || --budget < 0) return;
      if (Array.isArray(obj)) {
        if (inPlayer) for (const entry of obj.slice(0,16)) walk(entry,level+1,true);
        return;
      }
      const own = k => Object.getOwnPropertyDescriptor(obj,k)?.value;
      const format = own('type') || own('format') || own('mimeType');
      for (const key of Object.keys(obj).slice(0,80)) {
        const value = own(key);
        const field = key.replace(/[_-]/g,'').toLowerCase();
        if (/^(player|video|stream|sources?|playback|streams|media|variants|qualities|renditions)$/.test(field)) {
          if (typeof value === 'string') candidate(value,'',source.url);
          else walk(value,level+1,true);
        } else if (/^(data|result|config|response)$/.test(field)) walk(value,level+1,inPlayer);
        else if (/^(hls|m3u8|mpd|dash|mp4)(url)?$/.test(field)) candidate(value,field.replace(/url$/,''),source.url);
        else if (/^(videourl|playurl|streamurl|manifesturl|playbackurl|manifest)$/.test(field) ||
          (inPlayer && /^(url|src|file)$/.test(field))) candidate(value,typeof format === 'string' ? format : '',source.url);
      }
    }
    walk(data,0,false);
  }
  function element(node) {
    if (!enabled) return;
    const value = node.currentSrc || node.src;
    if (depth === 2) {
      if (value?.startsWith('data:')) candidate(value,'',document.baseURI);
      if (!value) {
        candidate(node.dataset.src || node.dataset.videoSrc,node.type || '',document.baseURI);
        candidate(node.dataset.hls,'hls',document.baseURI);
      }
    }
    if (!value) return;
    const source = objectURLs.get(value);
    const audio = node.matches('audio,audio source');
    report(resolve(value),node.type || (audio ? 'audio/*' : 'video/*'),source?.size);
  }
  const selector = 'video,audio,video source,audio source';
  function scan(root) {
    if (!enabled || !root.querySelectorAll) return;
    if (root.matches?.(selector)) element(root);
    if (root.firstElementChild) root.querySelectorAll(selector).forEach(element);
  }
  function watch(root) {
    if (roots.has(root)) return;
    roots.add(root);
    if (!configured && root !== document && earlyRoots.length < 64) earlyRoots.push(root);
    new MutationObserver(changes => {
      if (!enabled) return;
      for (const change of changes) {
        if (change.type === 'attributes') {
          if (change.target.matches(selector)) element(change.target);
        } else for (const node of change.addedNodes) {
          if (node.nodeType !== 1) continue;
          scan(node);
          if (node.shadowRoot) watch(node.shadowRoot);
        }
      }
    }).observe(root,{childList:true,subtree:true,attributes:true,attributeFilter:['src','type','data-src','data-video-src','data-hls']});
    for (const event of ['play','pause','ended','loadedmetadata','durationchange']) {
      root.addEventListener(event,e => {
        const player = e.target;
        if (!(player instanceof HTMLMediaElement)) return;
        observe({type:'playing',active:!player.paused && !player.ended,width:player.videoWidth,height:player.videoHeight});
        element(player);
      },true);
    }
    if (root !== document) root.addEventListener('encrypted',() => { if (enabled) observe({type:'drm'}); },true);
    scan(root);
  }
  watch(document);
  document.addEventListener('DOMContentLoaded',() => scan(document),{once:true});
  if (Element.prototype.attachShadow) {
    const attach = Element.prototype.attachShadow;
    Element.prototype.attachShadow = function(...args) {
      const root = attach.apply(this,args);
      try { if (root.mode === 'open') watch(root); } catch (_) {}
      return root;
    };
  }
  // Map the original GET to the exact Blob object, without retaining the bytes or
  // mistaking a MediaSource, generated file or unrelated request for the source.
  const create = URL.createObjectURL, revoke = URL.revokeObjectURL;
  URL.createObjectURL = function(value) {
    const url = create.apply(this,arguments);
    const source = blobs.get(value);
    if (source && (live(source.id) || !configured)) save(objectURLs,url,source,96);
    return url;
  };
  URL.revokeObjectURL = function(value) {
    objectURLs.delete(value);
    return revoke.apply(this,arguments);
  };
  const clone = Response.prototype.clone;
  Response.prototype.clone = function() {
    const copy = clone.apply(this,arguments);
    const source = responses.get(this);
    if (source) responses.set(copy,source);
    return copy;
  };
  const json = Response.prototype.json;
  Response.prototype.json = function() {
    const result = json.apply(this,arguments);
    const source = responses.get(this);
    if (source && depth === 2) result.then(data=>config(data,source)).catch(()=>{});
    return result;
  };
  const toBlob = Response.prototype.blob;
  Response.prototype.blob = function() {
    const result = toBlob.apply(this,arguments);
    const source = responses.get(this);
    if (source) result.then(value => {
      if (live(source.id) || !configured) blobs.set(value,{...source,size:value.size});
    },()=>{});
    return result;
  };
  // Keep this separate from the page's deep JSON/TextDecoder hooks. A response
  // signature should keep the original HTTP URL, not create an inline duplicate.
  function signature(bytes) {
    if (!bytes.length) return '';
    const four = n => String.fromCharCode(...bytes.subarray(n,n+4));
    if (four(4) === 'ftyp' && /^(isom|iso[2-9]|mp4[12]|avc1|dash|M4V |qt  )$/.test(four(8))) return 'video/mp4';
    if (four(4) === 'ftyp' && four(8) === 'M4A ') return 'audio/mp4';
    if (four(4) === 'moof' || four(4) === 'styp') return 'fragment';
    if (four(0) === 'FLV\x01') return 'video/x-flv';
    if (four(0) === '\x1aE\xdf\xa3' && decode.call(new TextDecoder(),bytes.subarray(0,128)).includes('webm')) return 'video/webm';
    return playlist(decode.call(new TextDecoder(),bytes));
  }
  function playlist(text) {
    if (/^\s*#EXTM3U(?:\s|$)/.test(text)) return 'application/vnd.apple.mpegurl';
    if (/^\s*(?:<\?xml[^>]*>\s*)?(?:<!--[\s\S]*?-->\s*)*<MPD[\s>]/i.test(text)) return 'application/dash+xml';
    if (/^\s*(?:<!doctype\s+html\b|<html\b|<head\b|<body\b|\{\s*")/i.test(text)) return 'invalid';
    return '';
  }
  const mediaPath = /\.(mp4|m4a|m3u8|mpd|mp3|m4s|webm|flv|mov|mkv|m4v)(?:[?#]|$)/i;
  function hint(source,mime) {
    if (!live(source.id) || depth !== 2 || !mime) return;
    if (mime === 'fragment' || mime === 'invalid') {
      if (!source.unknownRange && (mime === 'fragment' || mediaPath.test(source.url) || /^(video|audio)\//.test(source.mime)))
        observe({type:mime,url:source.url});
      return;
    }
    report(source.url,mime,source.size);
  }
  const limit = 4096;
  function probe(source) {
    if (!live(source.id) || depth !== 2 || source.offset > 0) return false;
    if (/\.(ts|cmfv|cmfa|key|vtt|ass|srt)(?:[?#]|$)/i.test(source.url)) return false;
    return /^(?:application\/(?:octet-stream|xml|binary|x-mpegurl)|text\/(?:plain|xml)|binary\/octet-stream|video\/mp4|audio\/mp4)?$/i.test(source.mime);
  }
  // Bounded read from a cloned stream, including chunked responses without
  // Content-Length. Never wait for the entire file or make a second request.
  async function sample(response,source) {
    if (reading >= 4 || !probe(source) || !response.body || response.bodyUsed) return;
    let reader,timeout;
    reading++;
    try {
      reader = response.clone().body.getReader();
      timeout = setTimeout(() => reader.cancel().catch(()=>{}),2000);
      const prefix = new Uint8Array(limit);
      let n = 0;
      while (n < limit && live(source.id) && depth === 2) {
        const {done,value} = await reader.read();
        if (done) break;
        const part = value.subarray(0,limit-n);
        prefix.set(part,n); n += part.length;
        if (n >= 64) {
          const mime = signature(prefix.subarray(0,n));
          if (mime) { hint(source,mime); return; }
          if (prefix.subarray(0,64).includes(0)) return;
        }
      }
      hint(source,signature(prefix.subarray(0,n)));
    } catch (_) {
      // An aborted or opaque response remains entirely owned by the browser.
    } finally {
      clearTimeout(timeout); reading--;
      if (reader) reader.cancel().catch(()=>{});
    }
  }
  function metadata(url,id,status,header) {
    const range = /^bytes (\d+)-\d+\/(\d+)/i.exec(header('Content-Range') || '');
    // A cross-origin 206 may hide Content-Range. Its fragment isn't evidence
    // against the complete resource already detected at this URL.
    const unknownRange = status === 206 && !range;
    return {url,id,unknownRange,mime:(header('Content-Type') || '').split(';')[0].trim().toLowerCase(),
      size:unknownRange ? -1 : Number(range?.[2] || header('Content-Length')) || -1,offset:Number(range?.[1]) || 0};
  }
  function accepted(source) {
    if (!live(source.id) || !/^https?:/i.test(source.url)) return false;
    if (/^(?:text\/html|application\/(?:xhtml\+xml|json|javascript))$/i.test(source.mime)) {
      if (mediaPath.test(source.url)) observe({type:'invalid',url:source.url});
      return false;
    }
    if (/^(video|audio)\//.test(source.mime) || /mpegurl|dash\+xml|subrip|vtt/.test(source.mime) ||
        mediaPath.test(source.url) || /\.(vtt|srt|ass)(?:[?#]|$)/i.test(source.url))
      report(source.url,source.mime,source.size);
    return true;
  }
  const request = window.fetch;
  window.fetch = function(input,options) {
    const reply = request.apply(this,arguments);
    if (!enabled && configured) return reply;
    const id = ticket();
    const method = options?.method || (input instanceof Request && input.method) || 'GET';
    if (String(method).toUpperCase() !== 'GET') return reply;
    reply.then(r => {
      if (!r.ok || !r.url) return;
      const source = metadata(r.url,id,r.status,name=>r.headers.get(name));
      responses.set(r,source);
      start(() => { if (accepted(source)) sample(r,source); });
    }).catch(()=>{});
    return reply;
  };
  const open = XMLHttpRequest.prototype.open, sendRequest = XMLHttpRequest.prototype.send;
  // Capture DONE before onload creates an object URL. Reopening the same XHR
  // updates the request ticket, without accumulating listeners from older sends.
  function completed() {
    const state = requests.get(this);
    if (this.readyState !== 4 || state?.id == null) return;
    const id = state.id;
    state.id = null;
    if (this.status < 200 || this.status >= 300 || !this.responseURL || (configured && !live(id))) return;
    const source = metadata(this.responseURL,id,this.status,name=>this.getResponseHeader(name));
    const kind = this.responseType;
    const blob = kind === 'blob' && this.response;
    if (blob) blobs.set(blob,{...source,size:blob.size});
    start(() => {
      if (state !== requests.get(this)) return;
      if (kind === 'json' && depth === 2) config(this.response,source);
      if (!accepted(source) || !probe(source)) return;
      if (kind === 'arraybuffer' && this.response) {
        const data = this.response;
        hint(source,signature(new Uint8Array(data,0,Math.min(data.byteLength,limit))));
      } else if (!kind || kind === 'text') hint(source,playlist(this.responseText.slice(0,limit)));
      else if (blob) blob.slice(0,limit).arrayBuffer().then(b=>hint(source,signature(new Uint8Array(b)))).catch(()=>{});
    });
  }
  XMLHttpRequest.prototype.open = function(method) {
    const result = open.apply(this,arguments);
    if (!requests.has(this)) this.addEventListener('readystatechange',completed,true);
    requests.set(this,{get:String(method).toUpperCase() === 'GET'});
    return result;
  };
  XMLHttpRequest.prototype.send = function() {
    const state = requests.get(this);
    if ((enabled || !configured) && state?.get) state.id = ticket();
    return sendRequest.apply(this,arguments);
  };
  if ('PerformanceObserver' in window) {
    new PerformanceObserver(entries => {
      if (!enabled || page() !== current) return;
      for (const r of entries.getEntries()) {
        if (r.startTime < since) continue;
        if (!['video','audio','track','other'].includes(r.initiatorType) || r.responseStatus >= 400) continue;
        report(r.name,r.contentType || '',r.encodedBodySize);
      }
    }).observe({type:'resource',buffered:true});
  }
  window.addEventListener('pagehide',reset);
  window.addEventListener('pageshow',e => { if (e.persisted) scan(document); });
  return {configure,content};
})();
