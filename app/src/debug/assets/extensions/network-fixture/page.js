"use strict";
// Emulator-only, read-only timing samples. Never mutate page titles, navigation,
// fetch, or response streams: doing so would change the workload being measured.
(() => {
  let timer;
  const port=browser.runtime.connectNative("veilNetworkPage");
  function sample(){
    const all=[...document.images],visible=all.filter(i=>{const r=i.getBoundingClientRect();return r.width>0&&r.height>0&&r.bottom>0&&r.top<innerHeight});
    const clean=value=>{try{const u=new URL(value,location.href);return u.origin+u.pathname}catch(_){return "unknown"}};
    port.postMessage(JSON.parse(JSON.stringify({url:clean(location.href),ready:document.readyState,bodyChars:document.body?.innerText.length,
      nav:performance.getEntriesByType("navigation")[0]?.toJSON(),paint:performance.getEntriesByType("paint").map(p=>p.toJSON()),
      imageCounts:{all:all.length,loaded:all.filter(i=>i.complete&&i.naturalWidth>0).length,visible:visible.length,
        visibleLoaded:visible.filter(i=>i.complete&&i.naturalWidth>0).length,visibleComplete:visible.filter(i=>i.complete).length,
        pending:visible.filter(i=>!i.complete).map(i=>clean(i.currentSrc||i.src))},
      resources:performance.getEntriesByType("resource").map(p=>({url:clean(p.name),start:p.startTime,ms:p.duration,
        responseStart:p.responseStart,responseEnd:p.responseEnd,type:p.initiatorType}))})));
  }
  port.onMessage.addListener(message=>{if(message.capture&&!timer){sample();timer=setInterval(sample,500)}});
  port.onDisconnect.addListener(()=>clearInterval(timer));
  port.postMessage({ready:true});
})();
