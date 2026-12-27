// Offline contract test for the privileged cookie helper. No browser profile or network is used.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
let listener, cookies = [], serial = 0;
const pending = new Map();
const port = { onMessage: { addListener: fn => { listener = fn; } },
  postMessage: reply => { pending.get(reply.id)(reply); pending.delete(reply.id); } };
const browser = {
  veilNetworkScheduling: { install: async () => true },
  veilSiteData: { clearExcept: async () => ({cleared:0}) },
  runtime: { connectNative: () => port }, webRequest: { onBeforeRequest: { addListener() {} } },
  cookies: {
    onChanged: { addListener() {} },
    getAll: async ({storeId,domain}) => cookies.filter(c => c.storeId === storeId && (!domain || c.domain.replace(/^\./,'').endsWith(domain))),
    remove: async d => { cookies = cookies.filter(c => !(c.storeId === d.storeId && c.name === d.name &&
      (c.partitionKey?.topLevelSite || '') === (d.partitionKey?.topLevelSite || '') && new URL(d.url).hostname === c.domain.replace(/^\./,''))); },
    set: async d => { cookies.push({...d,domain:d.domain || new URL(d.url).hostname,session:!d.expirationDate,hostOnly:!d.domain}); },
  },
};
vm.runInNewContext(fs.readFileSync('app/src/main/assets/extensions/veil/background.js','utf8'),{browser,URL,console});
const cookie = (domain,name,value,extra={}) => ({domain,name,value,storeId:'firefox-default',path:'/',secure:true,
  httpOnly:true,sameSite:'lax',session:false,hostOnly:true,expirationDate:Date.now()/1000+3600,...extra});
const send = (cmd,more={}) => new Promise(resolve => {
  const id = ++serial; pending.set(id,resolve);
  listener({id,cmd,keep:{'yandex.ru':['my']},keepSites:['example.com'],...more});
});
(async () => {
  cookies = [cookie('yandex.ru','my','settings'),cookie('yandex.ru','session','excluded'),
    cookie('example.com','login','ordinary'),cookie('other.example','login','unlisted'),
    cookie('example.com','login','private',{storeId:'firefox-private'}),
    cookie('example.com','login','partitioned',{partitionKey:{topLevelSite:'https://other.example'}}),
    cookie('tracker.example','login','thirdparty-kept',{partitionKey:{topLevelSite:'https://example.com'}})];
  assert.deepEqual(Array.from((await send('backupCookies',{includeLogin:false})).cookies,c=>c.value),['settings']);
  assert.deepEqual(Array.from((await send('backupCookies',{includeLogin:true})).cookies,c=>c.value),['settings','ordinary']);
  await send('seedPrivate');
  assert.equal(cookies.filter(c=>c.storeId==='firefox-private' && c.value==='ordinary').length,0);
  const before = cookies.length;
  assert.equal((await send('restoreCookies',{cookies:[cookie('other.example','login','bad')],credentialSites:['example.com'],replace:true})).ok,false);
  assert.equal(cookies.length,before);
  await send('clearAll',{preserveLogin:true});
  assert.ok(cookies.some(c=>c.value==='ordinary')); assert.ok(!cookies.some(c=>c.value==='unlisted'));
  assert.ok(cookies.some(c=>c.value==='thirdparty-kept')); assert.ok(!cookies.some(c=>c.value==='partitioned'));
  await send('clearAll',{preserveLogin:false});
  assert.ok(!cookies.some(c=>c.storeId==='firefox-default' && c.value==='ordinary'));
  assert.ok(cookies.some(c=>c.storeId==='firefox-private' && c.value==='private'));
  console.log('Cookie backup, retention, private isolation and rejected-import checks passed.');
})().catch(error => { console.error(error); process.exitCode = 1; });
