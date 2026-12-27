const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const p = (host,attrs={},scheme='https') => ({host,originAttributes:attrs,schemeIs:s=>s===scheme});
const keep=p('keep.example'), remove=p('remove.example');
const partitionKeep=p('cdn.example',{partitionKey:'(https,keep.example)'});
const partitionRemove=p('keep.example',{partitionKey:'(https,remove.example)'});
const priv=p('remove.example',{privateBrowsingId:1});
const vault=p('remove.example',{geckoViewSessionContextId:'vault'});
const extension=p('extension',{},'moz-extension');
const file=p('',{},'file');
let principals=[keep,remove,partitionKeep,partitionRemove,priv,vault,extension,file], cleared=[];
let attrs = {}, removedCookies = [], onClose;
const observers = new Map();
const scope={
  ChromeUtils:{
    importESModule: name => name.includes('ExtensionCommon') ? {ExtensionCommon:{ExtensionAPI:class{},EventManager:class{api(){return {};}}}}
      : {PrincipalsCollector:class { async getAllPrincipals(){return principals;} }},
    originAttributesToSuffix:a=>{attrs=a;return '';},
  },
  Services:{
    eTLD:{getSchemelessSiteFromHost:host=>host},
    obs:{
      addObserver(fn,topic){observers.set(topic,fn);},
      removeObserver(fn,topic){assert.equal(observers.get(topic),fn);observers.delete(topic);},
    },
    cookies:{cookies:[]},
    scriptSecurityManager:{createContentPrincipalFromOrigin:origin=>p(new URL(origin).hostname,attrs)},
    clearData:{deleteDataFromPrincipal:(principal,user,flags,done)=>{assert.equal(user,false);cleared.push(principal);done(0);}},
  },
  Ci:{nsIClearDataService:{CLEAR_DOM_QUOTA:1,CLEAR_DOM_PUSH_NOTIFICATIONS:2,CLEAR_REPORTS:4}},
};
vm.runInNewContext(fs.readFileSync('app/src/main/assets/extensions/veil/site-data/api.js','utf8'),scope);
const api=new scope.veilSiteData().getAPI({callOnClose(handler){onClose=handler;}}).veilSiteData;
(async()=>{
  assert.ok(observers.has('private-cookie-changed'));
  assert.deepEqual(Array.from((await api.list()).sites),['keep.example','remove.example']);
  await api.clearExcept(['keep.example'],[]);
  assert.deepEqual(cleared,[remove,partitionRemove,file]);
  cleared=[];
  await api.clearExcept([],['remove.example']);
  assert.deepEqual(cleared,[remove,partitionRemove]);
  cleared=[];
  await api.clearExcept([],[]);
  assert.deepEqual(cleared,[keep,remove,partitionKeep,partitionRemove,file]);
  assert.ok(!cleared.includes(priv) && !cleared.includes(vault) && !cleared.includes(extension));
  const cookie=(host,isSession=false,originAttributes={})=>({rawHost:host,host,name:'login',path:'/',isSession,originAttributes,
    get value(){throw new Error('Cookie values must not be read by website data management');}});
  scope.Services.cookies.cookies=[cookie('keep.example'),cookie('keep.example',true),cookie('keep.example',false,{privateBrowsingId:1}),
    cookie('cdn.example',false,{partitionKey:'(https,remove.example)'})];
  scope.Services.cookies.remove=(...metadata)=>removedCookies.push(metadata);
  const counts=(await api.list()).diskCookies;
  assert.equal(counts['keep.example'],1);assert.equal(counts['remove.example'],1);assert.equal(Object.keys(counts).length,2);
  await api.clearCookies(['keep.example']);assert.equal(removedCookies.length,2);
  assert.ok(removedCookies.every(c=>!c[3].privateBrowsingId));
  cleared=[];
  assert.equal((await api.prepareClear('remove.example')).native,false);
  assert.deepEqual(cleared,[remove,partitionRemove]);
  assert.equal((await api.prepareClear('lonely.example')).native,true);
  await assert.rejects(api.clearExcept(['https://keep.example'],[]));
  onClose.close();
  assert.equal(observers.size,0);
  console.log('Principal storage, partition ownership, private isolation and extension preservation checks passed.');
})().catch(e=>{console.error(e);process.exitCode=1;});
