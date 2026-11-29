const fs = require("node:fs");
const vm = require("node:vm");
const assert = require("node:assert/strict");
const handlers = {};
const stores = new Map();
const writes = [];
let listener, filter;
const browser = {
  tabs:{get:async id => ({cookieStoreId:["firefox-default","firefox-private","firefox-container-vault"][id]})},
  cookies:{
    get:async key => stores.get(key.storeId) || null,
    set:async cookie => { writes.push(cookie); stores.set(cookie.storeId,{...cookie,session:!cookie.expirationDate}); },
  },
  webRequest:{onBeforeSendHeaders:{addListener:(fn,rule,options) => {
    listener=fn; filter=rule; assert.deepEqual(Array.from(options),["blocking","requestHeaders"]);
  }}},
};
vm.runInNewContext(fs.readFileSync("app/src/main/assets/extensions/veil/search-theme.js","utf8"),{browser,handlers,URL});
const navigate = (tabId,url="https://cn.bing.com/search?q=fixture",cookie="SID=kept; SRCHHPGUSR=ADLT=DEMOTE&PREFCOL=0; tail=kept") => listener({tabId,url,requestHeaders:[{name:"Cookie",value:cookie},{name:"User-Agent",value:"fixture"}]});
(async () => {
  assert.deepEqual(Array.from(filter.types),["main_frame"],"Only top-level Bing navigation needs this work");
  assert(filter.urls.every(url=>url.startsWith("https://") && url.includes("bing.com/")));
  stores.set("firefox-default",{name:"SRCHHPGUSR",value:"ADLT=DEMOTE&THEME=2&PREFCOL=0&NRSLT=10",domain:".bing.com",path:"/",secure:true,httpOnly:false,sameSite:"lax",session:false,expirationDate:2000000000});
  await handlers.searchTheme({dark:true}); const result=await navigate(0);
  assert.equal(result.requestHeaders.find(header=>header.name === "Cookie").value,"SID=kept; SRCHHPGUSR=ADLT=DEMOTE&PREFCOL=1; tail=kept","The first outgoing request must already carry the preference, retaining every other cookie");
  assert.equal(writes.length,1);
  assert.equal(writes[0].value,"ADLT=DEMOTE&THEME=2&NRSLT=10&PREFCOL=1","Keep unrelated search settings and explicit Bing theme selection");
  assert.equal(writes[0].expirationDate,2000000000);
  await navigate(0); assert.equal(writes.length,1,"Avoid rewriting an already current preference");
  await navigate(1); await navigate(2);
  assert.equal(stores.get("firefox-private").value,"PREFCOL=1");
  assert.equal(stores.get("firefox-container-vault").value,"PREFCOL=1");
  assert.equal(writes[1].expirationDate,undefined,"A fresh theme cookie lasts only for this session");
  assert.equal(stores.get("firefox-default").value,"ADLT=DEMOTE&THEME=2&NRSLT=10&PREFCOL=1","Private stores must not overwrite normal settings");
  const split=await listener({tabId:0,url:"https://www.bing.com/search?q=fixture",requestHeaders:[{name:"Cookie",value:"SID=first"},{name:"Cookie",value:"other=second"}]});
  assert.equal(split.requestHeaders.find(header=>header.name === "Cookie").value,"SID=first; other=second; SRCHHPGUSR=PREFCOL=1","Keep every cookie if HTTP/2 exposes multiple Cookie fields");
  await handlers.searchTheme({dark:false}); await navigate(2);
  assert.equal(stores.get("firefox-container-vault").value,"PREFCOL=0");
  assert.equal(stores.get("firefox-private").value,"PREFCOL=1");
  const count=writes.length;
  for(const url of ["https://bing.com.evil.test/search","https://notbing.com/search","https://cn.bing.com/images","http://cn.bing.com/search"]) await navigate(0,url);
  await navigate(-1);
  assert.equal(writes.length,count,"No writes for other sites, resources or anonymous requests");
  stores.set("firefox-default",{value:"PREFCOL=1&THEME=0",hostOnly:true,domain:"cn.bing.com",path:"/",session:true});
  await navigate(0);
  assert.equal(writes.at(-1).domain,undefined,"A host-only cookie must remain host-only");
  assert.equal(writes.at(-1).value,"THEME=0&PREFCOL=0","Bing's explicit light choice remains intact");
  browser.cookies.get=async()=>{throw new Error("Cookies unavailable");};
  await navigate(0); // Restrictions must not cancel or stall navigation.
  console.log("Bing initial theme, live changes, settings retention, cookie scope and three isolated stores passed.");
})().catch(error=>{console.error(error);process.exitCode=1;});
