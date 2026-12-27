"use strict";
const native=browser.runtime.connectNative("veilScanTranslation");
native.onMessage.addListener(async request=>{
  if(!request||!Number.isInteger(request.id)&&request.cmd!=="close")return;
  try{
    const response=await browser.veilScanTranslation.command(request);
    try{native.postMessage({...response,id:request.id});}catch(_){}
  }catch(_){try{native.postMessage({id:request.id,ok:false,reason:"engine"});}catch(_){} }
});
