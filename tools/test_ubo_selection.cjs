// Exercises the shipped bridge port and command queue with a slow filter engine.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const {webcrypto} = require('node:crypto');
let listener, reloads = 0, selections = 0, serial = 0;
const pending = new Map(), events = [];
const available = {a:{content:'filters',title:'A',off:true},b:{content:'filters',title:'B',off:true}};
const port = {onMessage:{addListener(fn){listener=fn;}},onDisconnect:{addListener(){}},
  postMessage(reply){if(reply.event) events.push(reply); else {pending.get(reply.id)?.(reply); pending.delete(reply.id);}}};
const sleep = ms => new Promise(resolve=>setTimeout(resolve,ms));
const ub = {isReadyPromise:Promise.resolve(),userSettings:{importedLists:[]},requestStats:{blockedCount:0},autoSelectRegionalFilterLists:()=>['a']};
const handler = async request => {
  switch(request.what){
    case 'getLists': return {available,current:available,cache:{},autoUpdate:true};
    case 'readUserFilters': return {content:'',enabled:true,trusted:false};
    case 'getWhitelist': return {whitelist:[],whitelistDefault:[]};
    case 'readHiddenSettings': return {current:{autoUpdatePeriod:6},admin:{}};
    case 'applyFilterListSelection':
      selections++; for(const key of Object.keys(available)) available[key].off=!request.toSelect.includes(key); return;
    case 'reloadAllFilters': reloads++; await sleep(120); return;
    default: throw Error(request.what);
  }
};
const source = fs.readFileSync('app/src/main/assets/extensions/ublock/js/veil-native.js','utf8')
  .replace(/^import .*;\r?$/gm,'');
vm.runInNewContext(source,{µb:ub,io:{addObserver(){},metadata:async()=>({})},sfp:{AstFilterParser:class{parse(){}hasError(){return false;}isCosmeticFilter(){return false;}finish(){}}},
  getTrustedTokens:()=>[],TrustedSiteParser:{},staticNetFilteringEngine:{},crypto:webcrypto,TextEncoder,URL,
  setTimeout,clearTimeout,structuredClone,browser:{runtime:{connectNative:()=>port}},
  vAPI:{storage:{set:async()=>{}},getURL:x=>x,webextFlavor:{env:[]},messaging:{UNHANDLED:'unhandled',
    listeners:new Map([['dashboard',{fn(req,sender,callback){handler(req).then(callback);}}]])}}});
const send = (command,args={}) => new Promise(resolve=>{const id=++serial;pending.set(id,resolve);listener({id,command,...args});});
(async()=>{
  const first=send('select',{key:'a',enabled:true});
  await sleep(10);
  const second=send('select',{key:'b',enabled:true});
  await sleep(40);
  assert.equal(selections,2,'A second toggle must persist without waiting for a slow filter reload');
  assert.equal((await first).ok,true);assert.equal((await second).ok,true);
  // The last intent wins, including reversing a switch during the same burst.
  assert.equal((await send('select',{key:'a',enabled:false})).ok,true);
  await sleep(800);
  assert.equal(reloads,1,'Rapid toggles should share one filter-engine reload');
  assert.equal(available.a.off,true);assert.equal(available.b.off,false);
  assert.ok(events.some(e=>e.event==='changed'));
  console.log('Continuous list selection, last intent and coalesced reload passed.');
})().catch(error=>{console.error(error);process.exitCode=1;});
