/* Veil's local reading view. Readability is shipped from the matching GeckoView build. */
(() => {
  if (window !== window.top || !/^https?:$/.test(location.protocol)) return;
  let port,config = {},view = null,probeTimer,scrollTimer,retryTimer,disconnected = true,suspended = false,retries = 0;
  let originalZoom = null;
  let canvasText = null;
  let articleCache = null,articleRevision = -1,revision = 0;
  const watchedRoots = new Map();
  const pendingHosts = new Map();
  let shadowTimer;
  let imageSources = new WeakMap();
  let followingLink = null,resumingLink = false;
  const send = value => { if (!disconnected) try { port.postMessage(value); } catch (_) {} };
  const safeURL = (value,base = document.baseURI) => {
    try { const url = new URL(value,base); return /^https?:$/.test(url.protocol) && !url.username && !url.password ? url.href : null; } catch (_) { return null; }
  };
  const blocked = new Set(["SCRIPT","STYLE","IFRAME","OBJECT","EMBED","SVG","MATH","FORM","INPUT","BUTTON","TEXTAREA","SELECT","VIDEO","AUDIO","SOURCE","NOSCRIPT","TEMPLATE"]);
  const allowed = new Set(["P","H1","H2","H3","H4","H5","H6","UL","OL","LI","BLOCKQUOTE","PRE","CODE","TABLE","THEAD","TBODY","TFOOT","TR","TH","TD","FIGURE","FIGCAPTION","A","STRONG","B","EM","I","U","S","DEL","BR","HR","DIV","SPAN","SUB","SUP","DL","DT","DD","ABBR","MARK","RUBY","RT","RP"]);
  const bounded = (value,max,fallback = 0) => Number.isInteger(value) ? Math.max(0,Math.min(max,value)) : fallback;
  const cjkText = text => (text.match(/[\u3400-\u9fff\uf900-\ufaff\u3040-\u30ff\uac00-\ud7af]/g) || []).length >= 80;
  function visible(node) {
    for (let item = node; item?.nodeType === 1; item = item.parentElement) {
      const style = getComputedStyle(item);
      if (item.hidden || item.getAttribute("aria-hidden") === "true" || style.display === "none" ||
          style.visibility === "hidden" || style.visibility === "collapse" || Number(style.opacity) === 0) return false;
    }
    return node.getClientRects().length > 0;
  }
  // Prune before Readability: detached clones no longer know the site's computed visibility.
  function readableClone(source,canvasSource = false,context = null) {
    // Clones belong to an inert document so probing cannot reload images or run their handlers.
    const inert = document.implementation.createHTMLDocument("");
    const copy = inert.importNode(source,false),stack = [[source,copy]];
    let count = 0;
    while (stack.length) {
      const [original,clone] = stack.pop();
      if (++count > 25000) throw new Error("oversize");
      if (original.nodeType !== 1) continue;
      if (original.tagName === "IFRAME") context?.frame(original);
      const style = original.ownerDocument.defaultView.getComputedStyle(original);
      if (blocked.has(original.tagName.toUpperCase()) || /^(NAV|ASIDE|FOOTER|DIALOG)$/.test(original.tagName) ||
          original.tagName === "HEADER" && !original.closest("article,main,[role='main']") ||
          /^(navigation|banner|complementary|contentinfo|dialog|menu|search)$/.test(original.getAttribute("role") || "") ||
          original.isContentEditable || original.hidden || original.getAttribute("aria-hidden") === "true" ||
          style.display === "none" || style.visibility === "hidden" || style.visibility === "collapse" ||
          Number(style.opacity) === 0 && !(canvasSource && original === source)) {
        if (clone === copy) clone.replaceChildren(); else clone.remove();
        continue;
      }
      for (const name of original.tagName === "A" ? ["href"] : original.tagName === "IMG" ? ["src"] : []) {
        const url = safeURL(original.getAttribute(name),original.baseURI);
        if (url) clone.setAttribute(name,url); else clone.removeAttribute(name);
      }
      let children = original.childNodes;
      if (original.shadowRoot) { context?.shadow(original.shadowRoot); children = original.shadowRoot.childNodes; }
      else if (context && original.localName.includes("-")) watchForShadow(original);
      if (original.tagName === "SLOT") { const assigned = original.assignedNodes({flatten:true}); if (assigned.length) children = assigned; }
      const pairs = [...children].map(child => [child,inert.importNode(child,false)]);
      for (const [,child] of pairs) clone.appendChild(child);
      for (let i = pairs.length-1; i >= 0; i--) stack.push(pairs[i]);
    }
    return copy;
  }
  function prose(node) {
    const text = node.textContent.trim().replace(/\s+/g," ");
    const links = [...node.querySelectorAll("a")].reduce((sum,a) => sum+a.textContent.trim().length,0);
    const minimum = cjkText(text) ? 400 : 600;
    return text.length >= minimum && text.length <= 200000 && links/Math.max(1,text.length) < .2 &&
      (node.querySelectorAll("p,br,.reader-line").length >= 4 || (text.match(/[。！？.!?]/g) || []).length >= 6);
  }
  function captureCanvasText(records) {
    // WeRead briefly lays out the loaded chapter here, then removes the text after painting.
    // Retain just that chapter in this document's memory, without requesting any other content.
    const chapter = document.querySelector(".readerChapterContent");
    const source = chapter?.querySelector(".preRenderContainer");
    if (canvasText && (canvasText.chapter !== chapter || canvasText.url !== location.href)) canvasText = null;
    if (!source || records && !records.some(record =>
        (record.target === source || source.contains(record.target) || [...record.addedNodes].some(node => node.contains(source))))) return;
    try {
      const copy = readableClone(source.querySelector(".preRenderContent") || source,true);
      if (prose(copy)) canvasText = {chapter,url:location.href,copy,
        title:document.querySelector(".readerTopBar_title_chapter")?.textContent.trim()};
      else if (copy.textContent.trim()) canvasText = null;
    } catch (_) { canvasText = null; }
  }
  function canvasChapter() {
    const chapter = document.querySelector(".readerChapterContent");
    const title = document.querySelector(".readerTopBar_title_chapter")?.textContent.trim();
    if (!canvasText || canvasText.chapter !== chapter || canvasText.url !== location.href ||
        canvasText.title && title && canvasText.title !== title) { canvasText = null; return null; }
    // The hidden layout is eligible only while its rendered chapter is actually displayed.
    return [...chapter.querySelectorAll(".renderTargetContainer canvas")].some(visible)
      ? canvasText.copy : null;
  }
  // Score text islands bottom-up, independent of a site's domain, ids or stylesheet.
  function contentCandidate(root) {
    const metrics = new WeakMap(),candidates = [],stack = [[root,false,0]];
    const containers = new Set(["BODY","ARTICLE","MAIN","SECTION","DIV","TD","BLOCKQUOTE","PRE","FONT"]);
    while (stack.length) {
      const [node,done,depth] = stack.pop();
      if (node.nodeType === 3) {
        const text = node.textContent.trim().replace(/\s+/g," ");
        metrics.set(node,{chars:text.length,links:0,cjk:(text.match(/[\u3400-\u9fff\uf900-\ufaff\u3040-\u30ff\uac00-\ud7af]/g) || []).length,
          stops:(text.match(/[。！？.!?]/g) || []).length,blocks:0,elements:0,cards:0}); continue;
      }
      if (node.nodeType !== 1) continue;
      if (!done) {
        stack.push([node,true,depth]);
        for (let i = node.childNodes.length-1; i >= 0; i--) stack.push([node.childNodes[i],false,depth+1]);
        continue;
      }
      const m = {chars:0,links:0,cjk:0,stops:0,blocks:0,elements:1,cards:0};
      for (const child of node.childNodes) {
        const part = metrics.get(child); if (part) for (const key of Object.keys(m)) m[key] += part[key];
      }
      if (node.tagName === "A") m.links = m.chars;
      if (/^H[23]$/.test(node.tagName) && m.links >= 5 && m.links/m.chars > .8) m.cards++;
      if (node.tagName === "BR" || node.tagName === "P" && m.chars-m.links >= 6 || containers.has(node.tagName) && !m.blocks && m.chars-m.links >= 20) m.blocks = 1;
      metrics.set(node,m);
      if (!containers.has(node.tagName) && node.tagName !== "P") continue;
      const semantic = node.tagName === "ARTICLE" || node.tagName === "MAIN" || node.getAttribute("role") === "main" || node.getAttribute("itemprop") === "articleBody";
      const density = m.links/Math.max(1,m.chars),minimum = semantic || m.cjk >= 80 ? 200 : 250;
      if (m.chars-m.links < minimum || m.chars > 200000 || density >= .4 ||
          m.blocks < 4 && m.stops < 4 && !(semantic && m.stops >= 2) || m.cards >= 4 && m.chars/m.cards < 500) continue;
      const score = (m.chars-m.links)*(1-density)**2/(1+8*m.elements/m.chars)*(semantic ? 1.15 : 1);
      candidates.push({node,score,chars:m.chars,depth});
    }
    candidates.sort((a,b) => b.score-a.score);
    const best = candidates[0];
    if (!best) return null;
    // Prefer the deepest island containing most prose, excluding nearby controls and sidebars.
    return candidates.filter(item => best.node.contains(item.node) && item.score >= best.score*.85 && item.chars >= best.chars*.8)
      .sort((a,b) => b.depth-a.depth)[0].node;
  }
  function fallbackArticle(node,source = document) {
    if (!node) return null;
    const title = source.querySelector(".readerTopBar_title_chapter")?.textContent.trim() || node.querySelector("h1,h2")?.textContent.trim() ||
      [...source.querySelectorAll("h1")].find(visible)?.textContent.trim() || source.title || document.title;
    const copy = node.cloneNode(true),heading = copy.querySelector("h1,h2");
    if (heading?.textContent.trim() === title) heading.remove();
    return {content:copy.innerHTML,textContent:copy.textContent,title,lang:source.documentElement.lang,siteName:location.hostname};
  }
  function generalArticle() {
    if (articleRevision === revision) return articleCache;
    articleRevision = revision; articleCache = null;
    for (const [root,item] of watchedRoots) if (!root.isConnected || item.frame && !item.frame.isConnected) {
      item.observer.disconnect(); watchedRoots.delete(root);
    }
    const sources = [{doc:document,frame:null}],seen = new Set([document]);
    for (let i = 0; i < sources.length && i < 4; i++) {
      const {doc,frame} = sources[i]; if (!doc.body) continue;
      const roots = [doc]; watchRoot(doc.body,frame);
      let body;
      try { body = readableClone(doc.body,false,{
        shadow(root) { roots.push(root); watchRoot(root,frame); },
        frame(element) {
          try {
            const embedded = element.contentDocument,rect = element.getBoundingClientRect();
            if (!embedded?.body || seen.has(embedded) || sources.length >= 4 || rect.width < 160 || rect.height < 100 || !visible(element)) return;
            seen.add(embedded); sources.push({doc:embedded,frame:element});
          } catch (_) {}
        },
      }); } catch (_) { continue; }
      const candidate = contentCandidate(body); if (!candidate) continue;
      let article = null;
      try {
        const cloned = doc.cloneNode(true); cloned.body.replaceWith(body.cloneNode(true));
        article = new Readability(cloned,{maxElemsToParse:25000,charThreshold:200}).parse();
      } catch (_) {}
      if (!article?.textContent || article.textContent.trim().length < 200) article = fallbackArticle(candidate,doc);
      if (article?.textContent?.trim().length >= 200) {
        articleCache = {...article,sourceDocument:doc,roots}; return articleCache;
      }
    }
    return null;
  }
  // Readability intentionally removes site navigation. Keep explicit adjacent-document links.
  function adjacentLinks(source = document,roots = [source]) {
    const links = new Map();
    for (const node of roots.flatMap(root => [...root.querySelectorAll("a[href],link[rel~='next'],link[rel~='prev']")])) {
      const href = safeURL(node.getAttribute("href"),node.baseURI);
      if (!href || new URL(href).origin !== location.origin || href.split('#')[0] === source.location.href.split('#')[0]) continue;
      const text = (node.textContent || node.getAttribute("aria-label") || "").trim().replace(/\s+/g," ");
      const normalized = text.replace(/[\s‹›«»<>《》【】\[\]←→]/g,"").toLowerCase();
      const rel = node.relList;
      const direction = rel?.contains("next") || /^(下一[页頁章节節]|下[页頁章]|next(?:page|chapter)?|続き|次[のへ頁章ページ]*|다음(?:페이지|장)?|следующая(?:страница|глава)?)$/i.test(normalized) ? "next"
        : rel?.contains("prev") || /^(上一[页頁章节節]|上[页頁章]|prev(?:ious)?(?:page|chapter)?|前[のへ頁章ページ]*|이전(?:페이지|장)?|предыдущая(?:страница|глава)?)$/i.test(normalized) ? "previous" : null;
      if (direction && (!links.has(direction) || text && !links.get(direction).text)) links.set(direction,{href,text});
    }
    return links;
  }
  function sanitize(root,images,target) {
    let count = 0;
    function walk(source,parent,depth) {
      if (++count > 15000 || depth > 80) return;
      if (source.nodeType === 3) { parent.appendChild(target.createTextNode(source.textContent)); return; }
      if (source.nodeType !== 1 || blocked.has(source.tagName.toUpperCase())) return;
      if (source.tagName === "IMG") {
        const key = safeURL(source.getAttribute("src") || "");
        const original = key && images.get(key);
        if (!original) return;
        const canvas = target.createElement("canvas");
        canvas.width = canvas.height = 1;
        canvas.style.width = `calc(${Math.min(800,original.naturalWidth)}px * var(--unit,1))`;
        canvas.style.aspectRatio = `${original.naturalWidth} / ${original.naturalHeight}`;
        imageSources.set(canvas,original);
        // A tainted canvas can be displayed safely; its pixels are never read or exported.
        canvas.className = "reader-image"; canvas.setAttribute("role","img");
        const alt = source.getAttribute("alt");
        canvas.setAttribute("aria-label",alt || config.labels?.image || "");
        if (!alt) canvas.dataset.readerDefaultLabel = "true";
        parent.appendChild(canvas); return;
      }
      const element = allowed.has(source.tagName) ? target.createElement(source.tagName.toLowerCase()) : target.createElement("div");
      if (source.tagName === "A") {
        const href = safeURL(source.getAttribute("href") || "");
        if (href) { element.setAttribute("href",href); element.setAttribute("rel","noreferrer noopener"); }
      }
      if (["TD","TH"].includes(source.tagName)) for (const name of ["colspan","rowspan"]) {
        const value = Number(source.getAttribute(name)); if (Number.isInteger(value) && value > 0 && value <= 20) element.setAttribute(name,String(value));
      }
      parent.appendChild(element);
      for (const child of source.childNodes) walk(child,element,depth+1);
    }
    const fragment = target.createDocumentFragment();
    for (const child of root.childNodes) walk(child,fragment,0);
    return fragment;
  }
  function probe() {
    if (view || !document.body) return;
    let readable = false;
    try { readable = !!(canvasChapter() || generalArticle()); } catch (_) {}
    send({type:"available",value:readable});
  }
  function scheduleProbe() { if (!probeTimer) probeTimer = setTimeout(() => { probeTimer = null; probe(); },750); }
  function progress() {
    if (!view) return;
    const length = view.pane.scrollHeight-view.pane.clientHeight;
    let value = length <= 0 ? 1 : view.pane.scrollTop/length;
    if (config.eink) value = Math.floor(value*4)/4;
    send({type:"progress",value});
  }
  function turn(direction) {
    const pane = view?.pane;
    const before = pane ? pane.scrollTop : window.scrollY;
    const distance = (pane ? pane.clientHeight : window.innerHeight)*.9*direction;
    if (pane) pane.scrollTo({top:before+distance,behavior:"instant"});
    else window.scrollBy({top:distance,behavior:"instant"});
    requestAnimationFrame(() => {
      const after = pane ? pane.scrollTop : window.scrollY;
      if (Math.abs(after-before) > 1) send({type:"turned"});
      progress();
    });
  }
  function closeImage() {
    if (!view?.viewer) return;
    view.viewer.remove(); view.viewer = null; send({type:"image",open:false});
    view.imageFocus?.focus();
  }
  function paintImage(canvas,original,maxSize = 1536) {
    const ratio = Math.min(1,maxSize/Math.max(original.naturalWidth,original.naturalHeight));
    canvas.width = Math.max(1,Math.round(original.naturalWidth*ratio));
    canvas.height = Math.max(1,Math.round(original.naturalHeight*ratio));
    try { canvas.getContext("2d").drawImage(original,0,0,canvas.width,canvas.height); } catch (_) { canvas.width = canvas.height = 1; }
  }
  function showImage(image) {
    if (!view || view.viewer) return;
    const viewer = document.createElement("div"); viewer.className = "viewer"; viewer.setAttribute("role","dialog"); viewer.setAttribute("aria-modal","true");
    const original = imageSources.get(image); if (!original) return;
    const copy = document.createElement("canvas"); paintImage(copy,original,2048);
    copy.setAttribute("role","img"); copy.setAttribute("aria-label",image.getAttribute("aria-label"));
    const close = document.createElement("button"); close.textContent = "×"; close.className = "image-close";
    close.setAttribute("aria-label",config.labels?.closeImage || ""); close.onclick = closeImage;
    viewer.append(copy,close); view.root.appendChild(viewer); view.viewer = viewer; view.imageFocus = image;
    let scale = 1,x = 0,y = 0,lastDistance = 0,lastCenter = null;
    const pointers = new Map();
    const render = () => { copy.style.transform = `translate(${x}px,${y}px) scale(${scale})`; };
    viewer.onpointerdown = event => { if (event.target === close) return; pointers.set(event.pointerId,{x:event.clientX,y:event.clientY}); viewer.setPointerCapture(event.pointerId); };
    viewer.onpointermove = event => {
      if (!pointers.has(event.pointerId)) return;
      pointers.set(event.pointerId,{x:event.clientX,y:event.clientY});
      const points = [...pointers.values()];
      const center = {x:points.reduce((n,p) => n+p.x,0)/points.length,y:points.reduce((n,p) => n+p.y,0)/points.length};
      if (points.length === 2) {
        const distance = Math.hypot(points[0].x-points[1].x,points[0].y-points[1].y);
        if (lastDistance) scale = Math.min(5,Math.max(1,scale*distance/lastDistance));
        lastDistance = distance;
      }
      if (lastCenter && scale > 1) { x += center.x-lastCenter.x; y += center.y-lastCenter.y; }
      lastCenter = center; render();
    };
    const release = event => { pointers.delete(event.pointerId); lastDistance = 0; lastCenter = null; };
    viewer.onpointerup = release; viewer.onpointercancel = release;
    viewer.ondblclick = () => { scale = scale === 1 ? 2 : 1; x = y = 0; render(); };
    close.focus(); send({type:"image",open:true});
  }
  function apply() {
    if (!view) return;
    const viewport = window.visualViewport;
    const unit = view.unit;
    view.host.style.setProperty("--unit",String(unit));
    view.host.style.setProperty("--vw",(viewport?.width || innerWidth)+"px");
    view.host.style.setProperty("--vh",(viewport?.height || innerHeight)+"px");
    view.host.style.setProperty("--vx",(viewport?.offsetLeft || 0)+"px");
    view.host.style.setProperty("--vy",(viewport?.offsetTop || 0)+"px");
    const palette = bounded(config.palette,4);
    const ink = config.eink || palette === 4;
    view.host.toggleAttribute("eink",ink);
    view.host.toggleAttribute("glass",config.glass === true && !ink);
    const dark = palette === 3 || (palette === 0 || palette === 4) && config.dark;
    const bg = ink ? dark ? "#000" : "#fff" : palette === 2 ? "#f5efdf" : dark ? "#101114" : "#fafafa";
    const fg = ink ? dark ? "#fff" : "#000" : dark ? "#efeff2" : "#1b1b20";
    view.host.style.setProperty("--bg",bg); view.host.style.setProperty("--fg",fg);
    view.host.style.setProperty("--muted",ink ? dark ? "#c0c0c0" : "#404040" : dark ? "#b3b3bb" : "#62626a");
    view.host.style.setProperty("--size",`${(15+2*bounded(config.size,6,3))*unit}px`);
    view.host.style.setProperty("--line",[1.5,1.75,2][bounded(config.line,2,1)]);
    view.host.style.setProperty("--width",([560,680,800][bounded(config.width,2,1)]*unit)+"px");
    view.host.style.setProperty("--font",["system-ui,sans-serif","serif","monospace"][bounded(config.font,2)]);
    view.host.style.setProperty("--weight",ink ? "500" : "400");
    view.article.style.textAlign = config.justify ? "justify" : "start";
    view.article.style.textJustify = "inter-character";
    view.host.toggleAttribute("hide-images",config.images === false);
    view.navigation.hidden = !config.paging;
    for (const link of view.chapters.children) if (!link.textContent) link.textContent = config.labels?.[link.dataset.direction] || "";
    view.previous.setAttribute("aria-label",config.labels?.previous || "");
    view.next.setAttribute("aria-label",config.labels?.next || "");
    view.time.textContent = config.labels?.minutes || "";
    for (const image of view.article.querySelectorAll("[data-reader-default-label]")) image.setAttribute("aria-label",config.labels?.image || "");
    view.viewer?.querySelector(".image-close")?.setAttribute("aria-label",config.labels?.closeImage || "");
    if (config.images === false) closeImage();
    progress();
  }
  const css = `
    :host{all:initial;position:fixed!important;inset:auto!important;left:var(--vx,0px)!important;top:var(--vy,0px)!important;width:var(--vw,100vw)!important;height:var(--vh,100vh)!important;z-index:2147483647!important;display:block!important;background:var(--bg);color:var(--fg);color-scheme:normal;font-family:system-ui,sans-serif}
    *{box-sizing:border-box} .pane{position:absolute;inset:0;overflow:auto;overscroll-behavior:contain;scroll-behavior:auto;background:var(--bg);color:var(--fg)}
    main{max-width:var(--width);margin:0 auto;padding:32px 24px 96px;font-family:var(--font);font-size:var(--size);line-height:var(--line);font-weight:var(--weight);overflow-wrap:anywhere}
    .site,.meta{color:var(--muted);font-size:14px;font-family:system-ui,sans-serif}.site{letter-spacing:.04em}h1{font-size:1.7em;line-height:1.3;margin:.6em 0}h2,h3{line-height:1.4}p{margin:1em 0}a{color:inherit;text-decoration:underline;text-underline-offset:3px}
    blockquote{margin:1em 0;padding-inline-start:1em;border-inline-start:3px solid currentColor}pre{white-space:pre-wrap;border:1px solid currentColor;padding:12px}code{font-family:monospace}table{display:block;max-width:100%;overflow:auto;border-collapse:collapse}td,th{border:1px solid currentColor;padding:8px}
    canvas.reader-image{display:block;max-width:100%;height:auto;margin:24px auto;cursor:zoom-in}:host([hide-images]) .reader-image{display:none}button{font:inherit;color:inherit;cursor:pointer;background:var(--bg);border:1.5px solid currentColor;min-width:48px;min-height:48px;border-radius:24px}button:focus-visible,canvas:focus-visible{outline:2px solid currentColor;outline-offset:3px}
    :host([eink]) canvas{filter:grayscale(1)}
    .paging{position:absolute;bottom:12px;left:0;right:0;display:flex;justify-content:space-between;padding:0 16px;pointer-events:none}.paging[hidden]{display:none}.paging button{pointer-events:auto}
    .chapters{display:flex;justify-content:space-between;gap:16px;margin-top:32px}.chapters:empty{display:none}.chapters a{display:flex;align-items:center;justify-content:center;min-height:48px;min-width:48px;padding:8px 16px;border:1px solid currentColor;border-radius:12px;text-decoration:none}.chapters a:last-child{margin-inline-start:auto}
    :host([glass]) button{background:color-mix(in srgb,var(--bg) 84%,transparent);border-color:color-mix(in srgb,var(--fg) 16%,transparent);box-shadow:0 2px 8px #0002;backdrop-filter:blur(12px)}
    .viewer{position:absolute;inset:0;background:var(--bg);display:flex;align-items:center;justify-content:center;overflow:hidden;touch-action:none}.viewer canvas{max-width:100%;max-height:100%;object-fit:contain}.image-close{position:absolute;top:12px;right:12px;font-size:28px}
  `.replace(/(\d+(?:\.\d+)?)px/g,(_,value) => `calc(${value}px * var(--unit,1))`);
  function enter() {
    if (view) return;
    try {
      const article = fallbackArticle(canvasChapter()) || generalArticle();
      if (!article?.textContent || article.textContent.trim().length < 200) throw new Error("unreadable");
      const images = new Map();
      const roots = article.roots || [document];
      for (const image of roots.flatMap(root => [...root.querySelectorAll("img")])) if (image.complete && image.naturalWidth && image.naturalHeight) {
        for (const value of [image.currentSrc,image.src]) { const key = safeURL(value); if (key) images.set(key,image); }
        if (images.size >= 500) break;
      }
      const adjacent = adjacentLinks(article.sourceDocument || document,roots);
      const inert = document.implementation.createHTMLDocument("");
      inert.body.innerHTML = article.content; // Detached inert document; never inserted as raw HTML.
      const fragment = sanitize(inert.body,images,document);
      const host = document.createElement("div");
      const root = host.attachShadow({mode:"closed"});
      const stylesheet = new CSSStyleSheet(); stylesheet.replaceSync(css); root.adoptedStyleSheets = [stylesheet];
      const pane = document.createElement("div"); pane.className = "pane"; pane.tabIndex = -1;
      const main = document.createElement("main"); main.lang = article.lang || document.documentElement.lang || "";
      const site = document.createElement("div"); site.className = "site"; site.textContent = article.siteName || location.hostname;
      const title = document.createElement("h1"); title.textContent = article.title || document.title;
      const meta = document.createElement("div"); meta.className = "meta";
      const byline = document.createElement("span"); byline.textContent = article.byline || "";
      const time = document.createElement("div"); meta.append(byline,time);
      const content = document.createElement("article"); content.appendChild(fragment);
      const chapters = document.createElement("nav"); chapters.className = "chapters";
      for (const direction of ["previous","next"]) {
        const adjacentLink = adjacent.get(direction); if (!adjacentLink) continue;
        const link = document.createElement("a"); link.href = adjacentLink.href; link.textContent = adjacentLink.text; link.dataset.direction = direction;
        link.addEventListener("click",event => {
          if (resumingLink && followingLink === link) return;
          if (!event.defaultPrevented && event.button === 0 && !event.ctrlKey && !event.metaKey && !event.shiftKey && !event.altKey) {
            event.preventDefault(); followingLink = link; send({type:"follow",url:adjacentLink.href});
          }
        });
        chapters.appendChild(link);
      }
      main.append(site,title,meta,content,chapters); pane.appendChild(main);
      const navigation = document.createElement("nav"); navigation.className = "paging"; const previous = document.createElement("button"),next = document.createElement("button");
      previous.textContent = "‹"; next.textContent = "›"; previous.onclick = () => turn(-1); next.onclick = () => turn(1); navigation.append(previous,next);
      const originals = [document.body,document.documentElement].map(element => ({element,value:element.style.getPropertyValue("overflow"),priority:element.style.getPropertyPriority("overflow")}));
      const saved = {x:window.scrollX,y:window.scrollY,inert:document.body.inert,focus:document.activeElement};
      for (const media of roots.flatMap(root => [...root.querySelectorAll("video,audio")])) media.pause();
      for (const item of originals) item.element.style.setProperty("overflow","hidden","important");
      document.body.inert = true;
      view = {host,root,pane,article:content,navigation,chapters,previous,next,time,originals,saved,viewer:null,
        unit:Math.max(.25,Math.min(8,1/(window.visualViewport?.scale || 1)))};
      root.append(pane,navigation); apply(); document.documentElement.appendChild(host);
      view.imageObserver = new IntersectionObserver(entries => {
        for (const entry of entries) {
          const canvas = entry.target,source = imageSources.get(canvas);
          if (entry.isIntersecting && source && config.images !== false) paintImage(canvas,source);
          else canvas.width = canvas.height = 1;
        }
      },{root:pane,rootMargin:"100% 0px"});
      for (const image of content.querySelectorAll("canvas.reader-image")) {
        view.imageObserver.observe(image);
        image.tabIndex = 0; image.onclick = () => showImage(image);
        image.onkeydown = event => { if (event.key === "Enter" || event.key === " ") { event.preventDefault(); showImage(image); } };
      }
      pane.addEventListener("scroll",() => { clearTimeout(scrollTimer); scrollTimer = setTimeout(() => { scrollTimer = null; progress(); },100); },{passive:true});
      pane.addEventListener("click",event => {
        if (!(config.paging || config.edgePaging) || event.composedPath().some(item => item.tagName && ["A","CANVAS","BUTTON"].includes(item.tagName)) || window.getSelection()?.toString()) return;
        const bounds = pane.getBoundingClientRect(),x = event.clientX-bounds.left,y = event.clientY-bounds.top;
        if (config.edgePaging && y < 48*view.unit) turn(-1);
        else if (config.edgePaging && y > bounds.height-48*view.unit) turn(1);
        else if (config.paging && x < bounds.width*.18) turn(-1);
        else if (config.paging && x > bounds.width*.82) turn(1);
      });
      const text = article.textContent;
      const cjk = (text.match(/[\u3400-\u9fff\uf900-\ufaff\u3040-\u30ff\uac00-\ud7af]/g) || []).length;
      const words = (text.replace(/[\u3400-\u9fff\uf900-\ufaff\u3040-\u30ff\uac00-\ud7af]/g," ").match(/\S+/g) || []).length;
      send({type:"reader",active:true,site:site.textContent,minutes:Math.max(1,Math.ceil(cjk/400+words/230))});
      pane.focus(); requestAnimationFrame(() => requestAnimationFrame(() => {
        if (view?.host === host) { progress(); send({type:"painted"}); }
      }));
    } catch (_) { exit("error"); send({type:"error"}); }
  }
  function exit(reason = "user") {
    followingLink = null;
    if (!view) return;
    const old = view; view = null; old.imageObserver?.disconnect(); old.host.remove(); imageSources = new WeakMap(); clearTimeout(scrollTimer); scrollTimer = null;
    for (const item of old.originals) { if (item.value) item.element.style.setProperty("overflow",item.value,item.priority); else item.element.style.removeProperty("overflow"); }
    document.body.inert = old.saved.inert;
    if (old.saved.focus?.isConnected) old.saved.focus.focus({preventScroll:true});
    window.scrollTo({left:old.saved.x,top:old.saved.y,behavior:"instant"});
    send({type:"reader",active:false,reason});
  }
  function onMessage(message) {
    switch (message.type) {
      case "config":
        config = message; retries = 0;
        if (document.documentElement) {
          const style = document.documentElement.style;
          const zoom = bounded(config.zoom,200,100) < 50 ? 50 : bounded(config.zoom,200,100);
          if (zoom !== 100) {
            if (originalZoom === null) originalZoom = [style.getPropertyValue("zoom"),style.getPropertyPriority("zoom")];
            const base = parseFloat(originalZoom[0]) || 1;
            style.setProperty("zoom",String((originalZoom[0].trim().endsWith("%") ? base/100 : base)*zoom/100));
          } else if (originalZoom !== null) {
            if (originalZoom[0]) style.setProperty("zoom",originalZoom[0],originalZoom[1]); else style.removeProperty("zoom");
            originalZoom = null;
          }
        }
        apply(); break;
      case "enter": enter(); break;
      case "navigate": {
        const url = safeURL(message.url);
        const link = followingLink;
        if (url && link?.isConnected && view?.chapters.contains(link) && link.href === url) {
          // Resume the same document link after native has covered the next page's first paint.
          try { resumingLink = true; link.click(); } catch (_) { send({type:"followRejected"}); }
          finally { resumingLink = false; followingLink = null; }
        } else send({type:"followRejected"});
        break;
      }
      case "exit": exit(); break;
      case "closeImage": closeImage(); break;
      case "page": turn(message.direction < 0 ? -1 : 1); break;
      case "extractText": {
        const text = (view?.article?.innerText || "").slice(0,200000);
        const chunks = text.split(/\n+/).map(line => line.trim()).filter(Boolean);
        send({type:"text",request:message.request,chunks,language:document.documentElement.lang || navigator.language || ""});
        break;
      }
    }
  }
  function connect() {
    if (suspended || !disconnected) return;
    try {
      const next = browser.runtime.connectNative("veilPageTools"); port = next; disconnected = false;
      next.onMessage.addListener(onMessage);
      next.onDisconnect.addListener(() => {
        if (port !== next) return;
        disconnected = true; exit("disconnect");
        if (!suspended && retries++ < 8) retryTimer = setTimeout(connect,500);
      });
      scheduleProbe();
    } catch (_) { if (!suspended && retries++ < 8) retryTimer = setTimeout(connect,500); }
  }
  let bodyObserver;
  function checkShadows() {
    shadowTimer = null;
    let changed = false;
    for (const [host,until] of pendingHosts) {
      if (!host.isConnected || performance.now() > until) pendingHosts.delete(host);
      else if (host.shadowRoot) { pendingHosts.delete(host); changed = true; }
    }
    if (changed) { revision++; articleCache = null; scheduleProbe(); }
    if (pendingHosts.size) shadowTimer = setTimeout(checkShadows,1000);
  }
  function watchForShadow(host) {
    if (pendingHosts.size >= 64 || pendingHosts.has(host)) return;
    pendingHosts.set(host,performance.now()+15000);
    if (!shadowTimer) shadowTimer = setTimeout(checkShadows,1000);
  }
  function watchRoot(root,frame = null) {
    if (watchedRoots.has(root)) return;
    const observer = new MutationObserver(records => {
      revision++; articleCache = null;
      captureCanvasText(records);
      if (!view) scheduleProbe();
    });
    observer.observe(root,{childList:true,characterData:true,subtree:true,attributes:true,attributeFilter:["hidden","class","style","aria-hidden","contenteditable"]});
    watchedRoots.set(root,{observer,frame});
  }
  function watchBody() {
    if (bodyObserver) return true;
    if (!document.body) return false;
    watchRoot(document.body); bodyObserver = true;
    const attributes = new MutationObserver(() => { revision++; articleCache = null; if (!view) scheduleProbe(); });
    attributes.observe(document.documentElement,{attributes:true,attributeFilter:["class","style","hidden","aria-hidden"]});
    captureCanvasText();
    scheduleProbe(); return true;
  }
  if (!watchBody()) {
    const start = new MutationObserver(() => { if (watchBody()) start.disconnect(); });
    start.observe(document,{childList:true,subtree:true});
  }
  document.addEventListener("DOMContentLoaded",() => { watchBody(); probe(); },{once:true});
  document.addEventListener("load",event => {
    if (event.target?.tagName === "IFRAME") { revision++; articleCache = null; scheduleProbe(); }
  },true);
  window.addEventListener("resize",() => { revision++; articleCache = null; if (!view) scheduleProbe(); },{passive:true});
  window.addEventListener("scroll",() => {
    if (view || scrollTimer) return;
    scrollTimer = setTimeout(() => { scrollTimer = null; send({type:"scroll",y:window.scrollY}); },120);
  },{passive:true});
  document.addEventListener("click",event => {
    if (view || !config.edgePaging || event.defaultPrevented || event.target.closest("a,button,input,textarea,select,[contenteditable]")) return;
    if (event.clientY < 48) { event.preventDefault(); turn(-1); } else if (event.clientY > innerHeight-48) { event.preventDefault(); turn(1); }
  },true);
  document.addEventListener("keydown",event => {
    if (!view) return;
    if (event.key === "Escape") { event.preventDefault(); if (view.viewer) closeImage(); else exit(); }
    else if (config.paging && ["ArrowLeft","ArrowRight","PageUp","PageDown"].includes(event.key)) { event.preventDefault(); turn(["ArrowLeft","PageUp"].includes(event.key) ? -1 : 1); }
  },true);
  window.addEventListener("pagehide",() => { exit("navigation"); suspended = true; clearTimeout(retryTimer); clearTimeout(shadowTimer); shadowTimer = null; port?.disconnect(); disconnected = true; });
  window.addEventListener("pageshow",() => { suspended = false; connect(); if (pendingHosts.size && !shadowTimer) checkShadows(); scheduleProbe(); });
  document.addEventListener("visibilitychange",() => { if (document.visibilityState === "visible") connect(); });
  window.visualViewport?.addEventListener("resize",() => { if (view) apply(); });
  window.visualViewport?.addEventListener("scroll",() => { if (view) apply(); });
  window.addEventListener("orientationchange",() => requestAnimationFrame(() => {
    if (view) { view.unit = Math.max(.25,Math.min(8,1/(window.visualViewport?.scale || 1))); apply(); }
  }));
  connect();
})();
