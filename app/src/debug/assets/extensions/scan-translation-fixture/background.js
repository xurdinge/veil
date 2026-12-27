const port=browser.runtime.connectNative("veilScanFixture");
port.onMessage.addListener(async request=>{
  try{port.postMessage({id:request.id,...await browser.scanFixture.run(request)});}
  catch(error){port.postMessage({id:request.id,ok:false,error:String(error)});}
});
