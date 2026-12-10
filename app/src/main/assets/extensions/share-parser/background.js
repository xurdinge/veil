"use strict";
// The app sends an exact URL after selecting the existing session. No webpage
// can call this port, and only that session receives the extraction command.
const control=browser.runtime.connectNative("veilShareControl");
control.onMessage.addListener(async message=>{
  if(typeof message.url!=="string")return;
  for(const tab of await browser.tabs.query({active:true})){
    if(tab.url!==message.url)continue;
    try{await browser.tabs.executeScript(tab.id,{file:"content.js",runAt:"document_idle"});}catch(_){}
  }
});
control.postMessage({ready:true});
