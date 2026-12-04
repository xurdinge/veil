const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const root = 'app/src/main/assets/extensions/ublock/';
const manifest = JSON.parse(fs.readFileSync(root+'manifest.json','utf8'));
const source = fs.readFileSync(root+'js/vapi-common.js','utf8');
function flavor(version) {
  const vAPI = {};
  vm.runInNewContext(source,{
    vAPI,self:{setTimeout:()=>0},navigator:{userAgent:'Mozilla/5.0 Android Mobile Firefox/160.0'},
    CSS:{supports:()=>true},window:{dispatchEvent(){}},CustomEvent:class {},
    // Gecko strips unsupported manifest keys, including Chrome's version_name.
    browser:{runtime:{getManifest:()=>({version}),getURL:path=>'moz-extension://fixture/'+path}},
  });
  return vAPI.webextFlavor.soup;
}
assert.ok(flavor(manifest.version).has('firefox'));
assert.equal(flavor(manifest.version).has('devbuild'),false,'The packaged stable revision must use bundled stable assets without version_name');
assert.equal(flavor('1.76.4').has('devbuild'),false);
assert.equal(flavor('1.76.4b1').has('devbuild'),true,'An actual upstream beta must retain its development flavor');
console.log('Firefox manifest sanitization and stable uBO asset selection passed.');
