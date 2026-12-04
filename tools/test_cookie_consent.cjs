// Privileged consent boundary: no values cross to native, and only opted-in ordinary cookies persist.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
let apiClass, observer, fire, writes = [], source = [], erased = [];
const Services = {
  eTLD: { getSchemelessSiteFromHost: h => h.split('.').slice(-2).join('.') },
  obs: { addObserver: f => { observer = f; }, removeObserver() {} },
  cookies: { getCookiesWithOriginAttributes: () => source, get cookies() { return source.filter(c => !c.originAttributes.privateBrowsingId); },
    add: (...args) => { writes.push(args); return {result:0}; },remove: (...args) => erased.push(args) },
};
const ExtensionCommon = { ExtensionAPI: class {}, EventManager: class { constructor(options) { this.options = options; }
  api() { return { addListener(fn) { fire = fn; this.dispose = this.options; }, options:this.options }; } } };
const context = { ChromeUtils: { importESModule: name => name.includes('ExtensionCommon') ? {ExtensionCommon} : {PrincipalsCollector:class {}} },
  Services,Ci:{ nsICookieNotification: { COOKIE_DELETED:0,COOKIE_ADDED:1,COOKIE_CHANGED:2 },nsICookieValidation:{eOK:0} } };
vm.createContext(context);vm.runInContext(fs.readFileSync('app/src/main/assets/extensions/veil/site-data/api.js','utf8'),context);
apiClass = context.veilSiteData;
const api = new apiClass().getAPI({callOnClose() {}}).veilSiteData;
const requested=[];api.onSaveRequested.options.register({async:site => requested.push(site)});
const cookie = (host,attrs={},secret=true) => ({rawHost:host,host,path:'/',name:'login',get value(){assert.ok(secret,'Unknown cookie value was read');return 'secret';},
  isSecure:true,isHttpOnly:true,isSession:false,expiry:Date.now()+3600000,rawSameSite:0,sameSite:1,schemeMap:2,originAttributes:{privateBrowsingId:1,...attrs}});
const notify = (c,third=false,action=1,baseDomain=c.rawHost) => observer({ QueryInterface:() => ({action,cookie:c,isThirdParty:third,baseDomain}) });
(async()=>{
  await api.configureConsent(true,[]);
  const unknown=cookie('unknown.example',{},false); source=[unknown];notify(unknown);notify(unknown);
  assert.deepEqual(requested,['unknown.example']);assert.equal(writes.length,0);
  const privateCookie=cookie('kept.example',{geckoViewSessionContextId:'vault'},false);
  const partitioned=cookie('kept.example',{partitionKey:'(https,other.example)'},false);
  const permitted=cookie('kept.example');source=[unknown,privateCookie,partitioned,permitted];
  await api.configureConsent(true,['kept.example']);assert.equal(writes.length,1);assert.deepEqual({...writes[0][8]},{});
  assert.equal(writes[0][9],1,'Copy the effective SameSite policy, including default Lax');
  assert.ok(writes[0][7]>Date.now(),'Native expiry must use milliseconds, not seconds');
  notify(privateCookie);notify(partitioned);notify(cookie('tracker.example',{},false),true);
  assert.equal(writes.length,1);notify(permitted);assert.equal(writes.length,2);
  notify(privateCookie,false,0);assert.equal(erased.length,0,'Private logout must not change ordinary cookies');
  notify(permitted,false,0,'');assert.equal(erased.length,0,'Closing a memory session must preserve the saved login');
  notify(permitted,false,0);assert.equal(erased.length,1,'Website logout removes the saved copy');erased=[];
  source.push(cookie('kept.example',{privateBrowsingId:0},false));
  await api.configureConsent(true,[]);assert.equal(erased.length,1,'Revoking consent removes only the ordinary copy');
  await api.configureConsent(false,[]);notify(permitted);assert.equal(writes.length,2);
  console.log('Cookie consent, pre-consent value isolation, partition and vault boundaries passed.');
})().catch(e=>{console.error(e);process.exitCode=1});
