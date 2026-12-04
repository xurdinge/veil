// node --experimental-vm-modules tools/test_ubo_bridge.cjs
// Uses uBO's actual parser; dashboard calls and updater events are controlled, offline fixtures.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { webcrypto } = require('node:crypto');
const root = path.resolve('app/src/main/assets/extensions/ublock');
let listener, observer, serial = 0, content = '! My filters\nexample.com##.ad\n||ads.example^\n', selected = ['user-filters','easylist'];
let whitelist = ['moz-extension-scheme','keep.example'], automatic = true, hours = 1, reloads = 0;
let imported = [], calls = [], replies = [], pending = new Map();
const catalog = JSON.parse(fs.readFileSync(path.join(root,'assets/assets.json'),'utf8'));
const lists = () => Object.fromEntries([...new Set(['user-filters',...Object.keys(catalog),...imported])].map(key => [key,
    {...(catalog[key] || {content:'filters',group:key==='user-filters'?'user':'custom'}),title:key,off:!selected.includes(key),entryCount:5}]));
const µb = { isReadyPromise:Promise.resolve(), requestStats:{blockedCount:42}, userSettings:{importedLists:imported},selectedFilterLists:['user-filters','easylist'],userFiltersPath:'user-filters',
    canFilterResponseData:true, scheduleAssetUpdater:async()=>{},
    autoSelectRegionalFilterLists:entries=>['user-filters',...Object.keys(entries).filter(k=>entries[k].content==='filters'&&entries[k].off!==true)], };
const settings = () => ({ default:{autoUpdatePeriod:1},admin:{},current:{autoUpdatePeriod:hours,otherSetting:7} });
function handler(request,sender,callback) {
    assert.equal(sender.privileged,true);calls.push(request.what);
    switch(request.what) {
    case 'getLists': callback({available:lists(),current:lists(),cache:{easylist:{writeTime:1234}},userFiltersPath:'user-filters',autoUpdate:automatic,isUpdating:false});break;
    case 'readUserFilters': callback({content,enabled:true,trusted:false});break;
    case 'writeUserFilters': content=request.content;callback({content});break;
    case 'getWhitelist':callback({whitelist,whitelistDefault:['moz-extension-scheme']});break;
    case 'setWhitelist':whitelist=request.whitelist.split('\n');callback();break;
    case 'readHiddenSettings':callback(settings());break;
    case 'writeHiddenSettings':assert.ok(request.content.includes('otherSetting 7'));hours=Number(/autoUpdatePeriod (\d+)/.exec(request.content)[1]);callback();break;
    case 'userSettings':automatic=request.value;callback();break;
    case 'applyFilterListSelection':
        if(request.toSelect)selected=request.toSelect;
        if(request.toImport){imported.push(request.toImport);selected.push(request.toImport)}
        if(request.toRemove){imported.splice(imported.indexOf(request.toRemove[0]),1);selected=selected.filter(k=>!request.toRemove.includes(k));}
        callback();break;
    case 'reloadAllFilters':reloads++;callback();break;
    case 'listsUpdateNow':assert.ok(request.assetKeys.includes('easylist'));callback();break;
    default:return 'unhandled';
    }
}
const vAPI = { storage:{set:async()=>{}},getURL:p=>'moz-extension://fixture'+p,webextFlavor:{env:['native_css_has','html_filtering']},
    messaging:{listeners:new Map([['dashboard',{fn:handler}]]),defaultHandler:handler,UNHANDLED:'unhandled'} };
const context = vm.createContext({console,URL,TextEncoder,TextDecoder,crypto:webcrypto,setTimeout:()=>{},clearTimeout:()=>{},structuredClone,vAPI,
    browser:{runtime:{connectNative:name=>{assert.equal(name,'veil_ubo');return {
        onMessage:{addListener:fn=>listener=fn},onDisconnect:{addListener(){}},postMessage:message=>{
            replies.push(message);if(message.id){const callback=pending.get(message.id);pending.delete(message.id);callback(message);}
        },
    };}}},
});
const cache = new Map();
function synthetic(name,exports) {return new vm.SyntheticModule(Object.keys(exports),function(){for(const [k,v] of Object.entries(exports))this.setExport(k,v)},{context,identifier:name});}
async function load(file) {
    if(cache.has(file))return cache.get(file);
    const basename=path.basename(file);
    const stubs = {
        'messaging.js':{},'storage.js':{},'assets.js':{default:{addObserver:fn=>observer=fn,metadata:async()=>catalog}},
        'background.js':{default:µb},'trusted-tokens.js':{getTrustedTokens:()=>new Set()},
        'static-net-filtering.js':{default:{MAX_TOKEN_LENGTH:7}},
        'uri-utils.js':{hostnameFromURI:url=>new URL(url).hostname},
    };
    const module = Object.hasOwn(stubs,basename)?synthetic(file,stubs[basename])
        :new vm.SourceTextModule(fs.readFileSync(file,'utf8'),{context,identifier:file});
    cache.set(file,module);
    await module.link((specifier,parent)=>load(path.resolve(path.dirname(parent.identifier),specifier)));
    return module;
}
const send=(command,args={})=>new Promise(resolve=>{const id=++serial;pending.set(id,resolve);listener({id,command,...args});});
(async()=>{
    const bridge=await load(path.join(root,'js/veil-native.js'));await bridge.evaluate();
    const initial=(await send('snapshot')).data;
    const callCount = calls.length;
    assert.equal((await send('stats')).data.blocked,42);assert.equal(calls.length,callCount);
    for (const group of ['default','ads','privacy','malware','regions']) assert.ok(initial.lists.some(v=>v.group===group),`Missing upstream group ${group}`);
    assert.equal(initial.blocked,42);assert.equal(initial.lastUpdate,1234);assert.equal(initial.user.elements[0].rule,'example.com##.ad');
    const before=content;
    const invalid=await send('saveRules',{content:'example.com##[\n||x.example^$script,unknownoption',expected:initial.user.revision});
    assert.deepEqual(Array.from(invalid.data.validation),[1,2]);assert.equal(content,before);
    const stale=await send('saveRules',{content:'||new.example^',expected:'stale'});assert.equal(stale.code,'conflict');assert.equal(content,before);
    const valid=await send('saveRules',{content:'! comment\nexample.com##.sponsored\n||new.example^',expected:initial.user.revision});
    assert.equal(valid.ok,true);assert.equal(reloads,1);assert.ok(content.includes('new.example'));
    const removed=await send('removeElement',{...valid.data.user.elements[0],expected:valid.data.user.revision});
    assert.equal(removed.ok,true);assert.ok(!content.includes('sponsored'));assert.ok(content.includes('new.example'));
    await send('trust',{site:'https://new.example/page'});assert.ok(whitelist.includes('new.example'));assert.ok(whitelist.includes('moz-extension-scheme'));
    await send('trust',{site:'new.example',remove:true});assert.ok(!whitelist.includes('new.example'));
    assert.equal((await send('trust',{site:'moz-extension-scheme',remove:true})).ok,false);
    assert.equal((await send('importList',{url:'file:///private'})).code,'url');
    assert.equal((await send('importList',{url:'https://user:password@example.com/rules'})).code,'url');
    await send('importList',{url:'https://lists.example/rules.txt'});assert.ok(selected.includes('https://lists.example/rules.txt'));
    await send('select',{key:'easylist',enabled:false});assert.ok(!selected.includes('easylist'));
    await send('select',{key:'easylist',enabled:true});
    await send('removeList',{key:'https://lists.example/rules.txt'});assert.equal(imported.length,0);
    await send('automatic',{enabled:false});assert.equal(automatic,false);
    await send('interval',{hours:24});assert.equal(hours,24);assert.equal((await send('interval',{hours:0})).ok,false);
    await send('update');observer('after-asset-updated',{assetKey:'easylist'});observer('asset-update-failed',{assetKey:'easylist'});observer('after-assets-updated',{assetKeys:['easylist']});
    assert.ok(replies.some(v=>v.event==='progress'&&v.done===1&&v.failed===1));
    assert.ok(replies.some(v=>v.event==='progress'&&v.updating===false));
    assert.equal(observer('before-asset-updated',{assetKey:'easylist'}),undefined);
    observer('after-assets-updated',{assetKeys:[]});
    assert.ok(calls.includes('reloadAllFilters') && calls.includes('applyFilterListSelection') && calls.includes('writeUserFilters') && calls.includes('setWhitelist'));
    await send('select',{key:'easylist',enabled:false});
    assert.equal((await send('update')).data.progress.updating,false);
    console.log('uBO native bridge: real syntax parser, atomic edits, picker rules, whitelist, lists, schedule and update progress passed.');
})().catch(error=>{console.error(error);process.exitCode=1;});
