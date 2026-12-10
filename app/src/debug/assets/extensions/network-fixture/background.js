"use strict";
function connect(){
  try{
    const port=browser.runtime.connectNative("veilNetworkFixture");
    port.onMessage.addListener(async message=>{
      try{port.postMessage({id:message.id,...await browser.veilNetworkFixture.configure(message)});}
      catch(error){port.postMessage({id:message.id,ok:false,error:String(error)});}
    });
    port.onDisconnect.addListener(()=>setTimeout(connect,100));
    port.postMessage({ready:true});
  }catch(_){setTimeout(connect,100);}
}
connect();
