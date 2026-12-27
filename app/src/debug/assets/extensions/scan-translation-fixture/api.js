// Emulator-only seed of exact upstream model bytes and an offline test guard.
Cu.importGlobalProperties(["fetch","crypto"]);
const {ExtensionCommon}=ChromeUtils.importESModule("resource://gre/modules/ExtensionCommon.sys.mjs");
const {RemoteSettings}=ChromeUtils.importESModule("resource://services-settings/remote-settings.sys.mjs");
this.scanFixture=class extends ExtensionCommon.ExtensionAPI{
  getAPI(context){
    const wasOffline=Services.io.offline;
    let count=0;
    const observer=()=>count++;
    Services.obs.addObserver(observer,"http-on-opening-request");
    context.callOnClose({close(){Services.obs.removeObserver(observer,"http-on-opening-request");Services.io.offline=wasOffline;}});
    return {scanFixture:{async run(request){
      if(request.cmd==="offline"){Services.io.offline=request.enabled;count=0;return {ok:true};}
      if(request.cmd==="stats")return {ok:true,offline:Services.io.offline,requests:count};
      if(request.cmd!=="seed"||!/^http:\/\/127\.0\.0\.1:\d+\/$/.test(request.base))throw new Error("fixture origin");
      const data=await (await fetch(request.base+"fixture.json")).json();
      for(const [collection,records] of [["translations-models-v2",data.models],["translations-wasm-v2",data.wasm]]){
        const client=RemoteSettings(collection);
        for(const record of records){
          if(!/^[a-zA-Z0-9-]+$/.test(record.id))throw new Error("id");
          const blob=await (await fetch(request.base+record.id+".bin")).blob();
          const bytes=await blob.arrayBuffer();
          const digest=[...new Uint8Array(await crypto.subtle.digest("SHA-256",bytes))].map(x=>x.toString(16).padStart(2,"0")).join("");
          if(digest!==record.attachment.hash||bytes.byteLength!==record.attachment.size)throw new Error("hash");
          await client.attachments.cacheImpl.set(record.id,{record,blob});
        }
        await client.db.importChanges({},Math.max(...records.map(r=>r.last_modified)),records);
      }
      return {ok:true};
    }}};
  }
};
