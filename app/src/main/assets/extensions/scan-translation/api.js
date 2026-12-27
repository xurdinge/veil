"use strict";
Cu.importGlobalProperties(["crypto"]);
const {ExtensionCommon}=ChromeUtils.importESModule("resource://gre/modules/ExtensionCommon.sys.mjs");
const {RemoteSettings}=ChromeUtils.importESModule("resource://services-settings/remote-settings.sys.mjs");
const {TranslationsParent:Translation}=ChromeUtils.importESModule("resource://gre/actors/TranslationsParent.sys.mjs");
const {Blob:ScanBlob,Response:ScanResponse,DecompressionStream:ScanDecompressionStream,ChromeWorker:ScanWorker}=Cu.getGlobalForObject(Translation);
const {TranslationsUtils:Utils}=ChromeUtils.importESModule("chrome://global/content/translations/TranslationsUtils.mjs");
const {setTimeout,clearTimeout}=ChromeUtils.importESModule("resource://gre/modules/Timer.sys.mjs");

// Read the same model cache as page translation. No downloads, metadata sync,
// certificate-chain fetches or stale attachment fallback during live translation.
async function localRecords(client,minVersion,maxVersion){
  const records=await client.get({syncIfEmpty:false,forceSync:false,loadDumpIfNewer:false,dumpFallback:false,emptyListFallback:false,verifySignature:false});
  const latest=new Map();
  for(const record of records){
    const key=JSON.stringify([record.name,record.sourceLanguage,record.targetLanguage,record.variant]);
    if(record.version&&Translation.isBetterRecordVersion(minVersion,maxVersion,record.version,latest.get(key)?.version))latest.set(key,record);
  }
  return [...latest.values()];
}
async function localBlob(client,record,allowDownload){
  const payload=await client.attachments.download(record,{avoidDownload:!allowDownload,fallbackToCache:false,fallbackToDump:false,checkHash:true});
  const buffer=payload.buffer??await payload.blob.arrayBuffer();
  const digest=[...new Uint8Array(await crypto.subtle.digest("SHA-256",buffer))].map(x=>x.toString(16).padStart(2,"0")).join("");
  if(buffer.byteLength!==record.attachment.size||digest!==record.attachment.hash)throw new Error("missing");
  return payload.blob??new ScanBlob([buffer]);
}
async function offlinePayload(pair,allowDownload){
  const modelClient=RemoteSettings(Utils.translationsModelsCollectionName);
  const wasmClient=RemoteSettings(Utils.translationsWasmCollectionName);
  if(allowDownload){
    // Explicit user action only. Remote Settings verifies the synced metadata.
    await Promise.all([modelClient.sync({loadDump:false,sendEvents:true}),wasmClient.sync({loadDump:false,sendEvents:true})]);
  }
  const records=await localRecords(modelClient,Translation.LANGUAGE_MODEL_MAJOR_VERSION_MIN,Translation.LANGUAGE_MODEL_MAJOR_VERSION_MAX);
  const wasm=await localRecords(wasmClient,Translation.BERGAMOT_MAJOR_VERSION,Translation.BERGAMOT_MAJOR_VERSION);
  const wasmRecord=wasm.find(record=>record.name==="bergamot-translator");
  if(!wasmRecord)throw new Error("missing");
  const directions=pair.sourceLanguage==="en"||pair.targetLanguage==="en"
    ?[[pair.sourceLanguage,pair.targetLanguage]]:[[pair.sourceLanguage,"en"],["en",pair.targetLanguage]];
  const models=[];
  const lex=Services.prefs.getBoolPref("browser.translations.useLexicalShortlist",true);
  for(const [sourceLanguage,targetLanguage] of directions){
    const candidates=records.filter(record=>record.variant===undefined&&Utils.langTagsMatch(record.sourceLanguage,sourceLanguage)&&Utils.langTagsMatch(record.targetLanguage,targetLanguage));
    const model=candidates.find(record=>record.fileType==="model");
    if(!model)throw new Error("missing");
    const files=candidates.filter(record=>record.version===model.version&&(lex||record.fileType!=="lex"));
    const languageModelFiles={};
    for(const record of files)languageModelFiles[record.fileType]={record,blob:await localBlob(modelClient,record,allowDownload)};
    if(!languageModelFiles.model||lex&&!languageModelFiles.lex||
      (!languageModelFiles.vocab&&(!languageModelFiles.srcvocab||!languageModelFiles.trgvocab)))throw new Error("missing");
    models.push({sourceLanguage,targetLanguage,languageModelFiles});
  }
  return {bergamotWasmBlob:await localBlob(wasmClient,wasmRecord,allowDownload),translationModelPayloads:models,isMocked:false};
}
async function unpack(payload){
  async function decompress(blob){return new ScanResponse(blob.stream().pipeThrough(new ScanDecompressionStream("zstd"))).arrayBuffer();}
  payload.bergamotWasmArrayBuffer=await decompress(payload.bergamotWasmBlob);payload.bergamotWasmBlob=null;
  for(const model of payload.translationModelPayloads)for(const entry of Object.values(model.languageModelFiles)){
    entry.buffer=await decompress(entry.blob);entry.blob=null;
  }
  return payload;
}

this.veilScanTranslation=class extends ExtensionCommon.ExtensionAPI{
  getAPI(context){
    let worker=null,pair=null,nextId=0,epoch=0,initializationId=null,activeToken=null;
    const pending=new Map();
    function close(){
      epoch++;worker?.terminate();worker=null;pair=null;initializationId=null;
      for(const entry of pending.values()){clearTimeout(entry.timer);entry.reject(new Error("closed"));}pending.clear();
    }
    context.callOnClose({close});
    function send(message,transfers=[]){
      const id=++nextId;
      return new Promise((resolve,reject)=>{
        const timer=setTimeout(()=>{if(pending.has(id))close();},90000);
        pending.set(id,{resolve,reject,timer});
        worker.postMessage({...message,messageId:id},transfers);
      });
    }
    async function prepare(request){
      close();activeToken=request.token;const generation=epoch;
      const allowed=["en","zh-Hans","zh-Hant","ja","ko","ru","fr","de","es","pt","ar"];
      if(!allowed.includes(request.from)||!allowed.includes(request.to))return {ok:false,reason:"unsupported"};
      if(request.from===request.to){pair={sourceLanguage:request.from,targetLanguage:request.to};return {ok:true};}
      const selected={sourceLanguage:request.from,targetLanguage:request.to};
      let payload;
      try{
        payload=await offlinePayload(selected,request.allowDownload===true);
      }catch(error){return {ok:false,reason:request.allowDownload?"engine":"missing",stage:"payload",errorClass:error.name};}
      try{payload=await unpack(payload);}catch(error){return {ok:false,reason:"engine",stage:"unpack",errorClass:error.name};}
      if(generation!==epoch)return {ok:false,reason:"closed"};
      try{worker=new ScanWorker("chrome://global/content/translations/translations-engine.worker.js");}
      catch(error){return {ok:false,reason:"engine",stage:"worker",errorClass:error.name};}
      worker.onmessage=event=>{
        const value=event.data;
        const id=value.type==="initialization-success"||value.type==="initialization-error"?initializationId:value.messageId;
        const entry=pending.get(id);
        if(!entry)return;
        pending.delete(id);clearTimeout(entry.timer);
        if(value.type==="initialization-success"||value.type==="translation-response")entry.resolve(value);
        else entry.reject(new Error("engine"));
      };
      worker.onerror=event=>{event.preventDefault();close();};
      const transfers=[payload.bergamotWasmArrayBuffer];
      for(const model of payload.translationModelPayloads)for(const entry of Object.values(model.languageModelFiles))transfers.push(entry.buffer);
      initializationId=nextId+1;
      try{await send({type:"initialize",...selected,enginePayload:payload,logLevel:"Error"},transfers);}
      catch(error){if(generation===epoch)close();throw error;}
      initializationId=null;
      if(generation!==epoch)return {ok:false,reason:"closed"};
      pair=selected;return {ok:true};
    }
    return {veilScanTranslation:{async command(request){
      switch(request.cmd){
        case "close":if(request.token===activeToken)close();return {ok:true};
        case "prepare":return prepare(request);
        case "translate":{
          if(request.token!==activeToken||!pair||!Array.isArray(request.texts)||request.texts.length>16||request.texts.some(text=>typeof text!=="string"||text.length>1500)||request.texts.reduce((sum,text)=>sum+text.length,0)>6000)return {ok:false,reason:"invalid"};
          if(pair.sourceLanguage===pair.targetLanguage)return {ok:true,texts:request.texts};
          if(!worker)return {ok:false,reason:"closed"};
          const texts=[],generation=epoch;
          for(const text of request.texts){
            if(generation!==epoch||request.token!==activeToken)return {ok:false,reason:"closed"};
            const reply=await send({type:"translation-request",sourceText:text,isHTML:false,innerWindowId:0,translationId:nextId+1});
            texts.push(reply.targetText);
          }
          return {ok:true,texts};
        }
        default:return {ok:false,reason:"invalid"};
      }
    }}};
  }
};
