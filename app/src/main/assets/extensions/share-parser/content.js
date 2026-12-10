"use strict";
// Installed only during an explicit share-parse operation. No data is read until
// that isolated Gecko session sends the command. Never change a page's requests.
(() => {
  let port;
  try { port=browser.runtime.connectNative("veilShareParser"); } catch (_) { return; }
  let timer,active=false,fetching=false,reflowing=false,reflowAttempts=0;
  const page=window.wrappedJSObject;
  const status=stage=>{try{port.postMessage({stage});}catch(_){}};
  async function reflow(){
    if(reflowing||reflowAttempts>=3||location.hostname!=="www.iesdouyin.com")return;
    const id=/\/share\/(?:video|note)\/(\d+)/.exec(location.pathname)?.[1];
    if(!id)return;
    reflowing=true;reflowAttempts++;
    status("reflow_start");
    try{
      let dom=document;
      if(!/^\d{16,}$/.test(dom.getElementById("douyin_reflow_webId")?.getAttribute("webId")||"")){
        // A first visit can set ttwid while rendering an undefined webId. Read
        // the share document again inside this same temporary session.
        const response=await fetch(location.href,{credentials:"include",cache:"no-store"});
        const text=await response.text();
        if(text.length>4*1024*1024)return;
        dom=new DOMParser().parseFromString(text,"text/html");
      }
      const identity=dom.getElementById("douyin_reflow_webId");
      const webId=identity?.getAttribute("webId")||"";
      const token=dom.getElementById("douyin_reflow_token")?.getAttribute("xsstoken")||"";
      if(!/^\d{16,}$/.test(webId)||!token||token.length>4096){status("reflow_identity_unavailable");return;}
      const keyBytes=new TextEncoder().encode(webId.slice(0,16));
      status("reflow_identity_ready");
      const key=await crypto.subtle.importKey("raw",keyBytes,"AES-CBC",false,["encrypt"]);
      const encrypted=await crypto.subtle.encrypt({name:"AES-CBC",iv:keyBytes},key,new TextEncoder().encode(token));
      status("reflow_encrypted");
      const source=new URL(location.href).searchParams;
      const query=new URLSearchParams({reflow_source:"reflow_page",web_id:webId,device_id:webId,
        aid:source.get("from_aid")||"1128",from_did:source.get("did")||"",user_cip:identity.getAttribute("usercip")||"",
        item_ids:id,reflow_id:btoa(String.fromCharCode(...new Uint8Array(encrypted))),use_new_select_scope:"0"});
      for(const name of ["aweme_type","share_scene","share_token","scene_from"]){if(source.has(name))query.set(name,source.get(name));}
      const response=await fetch(new URL(`/web/api/v2/aweme/iteminfo/?${query}`,location.href).href,{credentials:"include",cache:"no-store",
        headers:{"Content-Type":"application/json","Accept":"application/json,text/plain,*/*","Agw-Js-Conv":"str"}});
      const text=await response.text();
      status(`reflow_http_${response.status}`);
      if(active&&text.length<=4*1024*1024){const value=JSON.parse(text);status(Array.isArray(value.item_list)&&value.item_list.length?"reflow_media_received":"reflow_no_items");port.postMessage({url:location.href,roots:[value]});}
    }catch(error){status(`reflow_error_${/^[A-Za-z]+$/.test(error?.name||"")?error.name:"unknown"}`);}finally{reflowing=false;}
  }
  function sample(){
    if(!active)return;
    const roots=[];
    for(const key of ["_ROUTER_DATA","_SSR_DATA","__INITIAL_STATE__","RENDER_DATA"]){
      try{
        const value=page[key];
        if(value&&typeof value==="object"){const text=JSON.stringify(value);if(text.length<=4*1024*1024)roots.push(JSON.parse(text));}
      }catch(_){}
    }
    const html=document.documentElement?.outerHTML||"";
    port.postMessage({url:location.href,roots,html:html.length<=8*1024*1024?html:""});
    reflow();
    const id=/\/(?:video|note)\/(\d+)/.exec(location.pathname)?.[1];
    if(!fetching&&id&&location.hostname.endsWith("douyin.com")){
      fetching=true;
      // Use the site's own fetch implementation, so its current session and
      // platform signing hooks apply. An unavailable API remains a parse error.
      try{page.fetch(`/aweme/v1/web/aweme/detail/?aweme_id=${id}`).then(r=>r.json()).then(value=>{
        const text=JSON.stringify(value);if(active&&text.length<=4*1024*1024)port.postMessage({url:location.href,roots:[JSON.parse(text)]});
      },()=>{});}catch(_){}
    }
  }
  port.onMessage.addListener(message=>{if(message.parse&&!active){active=true;sample();timer=setInterval(sample,1500);}});
  port.onDisconnect.addListener(()=>{active=false;clearInterval(timer);});
  port.postMessage({ready:true});
})();
