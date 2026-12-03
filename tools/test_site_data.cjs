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
const scope={
  ChromeUtils:{
    importESModule: name => name.includes('ExtensionCommon') ? {ExtensionCommon:{ExtensionAPI:class{}}}
      : {PrincipalsCollector:class { async getAllPrincipals(){return principals;} }},
    originAttributesToSuffix:()=>'',
  },
  Services:{
    eTLD:{getSchemelessSiteFromHost:host=>host},
    cookies:{cookies:[]},
    clearData:{deleteDataFromPrincipal:(principal,user,flags,done)=>{assert.equal(user,false);cleared.push(principal);done(0);}},
  },
  Ci:{nsIClearDataService:{CLEAR_DOM_QUOTA:1,CLEAR_DOM_PUSH_NOTIFICATIONS:2,CLEAR_REPORTS:4}},
};
vm.runInNewContext(fs.readFileSync('app/src/main/assets/extensions/veil/site-data/api.js','utf8'),scope);
const api=new scope.veilSiteData().getAPI().veilSiteData;
(async()=>{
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
  await assert.rejects(api.clearExcept(['https://keep.example'],[]));
  console.log('Principal storage, partition ownership, private isolation and extension preservation checks passed.');
})().catch(e=>{console.error(e);process.exitCode=1;});
