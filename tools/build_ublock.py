#!/usr/bin/env python3
"""Assemble uBlock Origin (Firefox flavour) as a GeckoView built-in extension.

Mirrors uBO's tools/make-firefox.sh, but pulls files through jsDelivr because
GitHub is not reachable from the build machine.

Usage:  python -I tools/build_ublock.py [--version 1.76.4]
Output: app/src/main/assets/extensions/ublock/
"""
import argparse
import concurrent.futures as cf
import json
import hashlib
import os
import re
import shutil
import sys
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "app", "src", "main", "assets", "extensions", "ublock")
JSD = "https://cdn.jsdelivr.net/gh"
KEEP_LOCALES = {"en", "zh_CN", "zh_TW", "ja", "ru", "ko"}

# Reviewed uBO 1.76.4 interfaces (including Veil's existing startup patches).
# A source change requires reviewing the bridge and rerunning its real-extension tests,
# even when the upstream method names happen to stay the same.
NATIVE_INTERFACE_HASHES = {
    'js/messaging.js': 'b59599553e0e5ff8d397bd9cff71c4e6eea0a4754f897265196e3879e9d8e6d4',
    'js/vapi-background.js': 'c0059ef23ccd76e54b336c817fd5988df122520c8c7125b641bd624eef0bb3d3',
    'js/assets.js': '048ef177c8f6fb67ce8382637efdbb17236edcb970761129e52f0ea4ca89c3ae',
    'js/background.js': '5789898dac0d43635f4c6deeb2c99ccd3a14ebf2d99709d322a01d3637b4962f',
    'js/start.js': 'e3131ad6023c7e6fd2ef34f5938a63c4b48b224c270c68340e33bd67cb1bce34',
    'js/static-filtering-parser.js': '416bc7edaa97d920ca18c862d6082bdbac2566d9f3c9bcfc7f4f7b66549dd296',
    'js/static-net-filtering.js': 'd9bec1596ab3c507755aa4a96be41d380accd2ce836d2d94f2d220d822c8e0d2',
    'js/trusted-sites.js': '2b7c1622c63e4909e79dbf25ac7c327ba87fc8288879838329f2dd25c19f9314',
    'js/trusted-tokens.js': 'b1ee17da79e9829bbdb65711c84f659496c0b9100db03371be512540fa5319c7',
    'js/storage.js': 'a04f998c48c30407bd03f522879e055ac3498dc8dd99f937ebb0a2ca98673559',
}

# Veil additions remain here so the GPLv3 derivative can be reproduced from upstream.
# No content-script permission or arbitrary message forwarding is exposed by this bridge.
NATIVE_BRIDGE = r'''/*
 * Veil native settings bridge for uBlock Origin.
 * Copyright (C) 2026 Veil contributors. GPL-3.0-or-later, like uBlock Origin.
 */
import './messaging.js';
import './storage.js';
import io from './assets.js';
import * as sfp from './static-filtering-parser.js';
import { getTrustedTokens } from './trusted-tokens.js';
import { TrustedSiteParser } from './trusted-sites.js';
import staticNetFilteringEngine from './static-net-filtering.js';
import µb from './background.js';

let port;
let queue = Promise.resolve();
let updating = false;
let updateKeys = new Set();
let completed = new Set();
let failed = new Set();
let selectionTimer;
let selectionDirty = false;
const MAX_TEXT = 2 * 1024 * 1024;
const failure = code => Object.assign(new Error(code), { code });
const send = message => { try { port?.postMessage(message); } catch (_) {} };
const progress = () => ({ updating, done: completed.size, total: Math.max(updateKeys.size,completed.size), failed: failed.size });

// Invoke exactly the dashboard's listener, with its normal privileged default fallback.
function dashboard(request) {
    return new Promise((resolve,reject) => {
        const sender = { privileged:true, frameURL:vAPI.getURL('/dashboard.html') };
        try {
            let result = vAPI.messaging.listeners.get('dashboard').fn(request,sender,resolve);
            if (result === vAPI.messaging.UNHANDLED) result = vAPI.messaging.defaultHandler(request,sender,resolve);
            if (result === vAPI.messaging.UNHANDLED) reject(failure('interface'));
            if (result instanceof Promise) result.catch(reject);
        } catch (error) { reject(error); }
    });
}
async function ready() { await µb.isReadyPromise; }
async function reloadLocalFirst() {
    µb.veilPreferLocalAssets = true;
    try { await dashboard({ what:'reloadAllFilters' }); }
    finally { µb.veilPreferLocalAssets = false; }
}
async function revision(content) {
    const hash = await crypto.subtle.digest('SHA-256',new TextEncoder().encode(content));
    return [...new Uint8Array(hash)].map(v => v.toString(16).padStart(2,'0')).join('');
}
function parserFor(trusted) {
    return new sfp.AstFilterParser({ interactive:true, trustedSource:trusted,
        trustedTokens:getTrustedTokens(), maxTokenLength:staticNetFilteringEngine.MAX_TOKEN_LENGTH,
        nativeCssHas:vAPI.webextFlavor.env.includes('native_css_has'), canFilterResponseBody:µb.canFilterResponseData });
}
function inspectRules(content,trusted) {
    if (typeof content !== 'string' || content.length > MAX_TEXT) throw failure('size');
    const parser = parserFor(trusted), errors = [], elements = [];
    const lines = content.split('\n');
    for (let index = 0; index < lines.length; index++) {
        const first = index;
        let line = lines[index].replace(/\r$/,'');
        while (line.endsWith(' \\') && lines[index+1]?.startsWith('    ')) line = line.slice(0,-2).trim()+lines[++index].trim();
        parser.parse(line);
        if (parser.hasError() && errors.length < 100) errors.push(first+1);
        if (parser.isCosmeticFilter() && !parser.hasError()) elements.push({ line:first,rule:line });
    }
    parser.finish();
    return { errors,elements };
}
async function rules() {
    const value = await dashboard({ what:'readUserFilters' });
    return { ...value, revision:await revision(value.content), ...inspectRules(value.content,value.trusted) };
}
async function checkedRules(expected) {
    const value = await dashboard({ what:'readUserFilters' });
    if (await revision(value.content) !== expected) throw failure('conflict');
    return value;
}
async function snapshot() {
    const [lists,user,whitelist,hidden,catalog] = await Promise.all([
        dashboard({ what:'getLists' }),rules(),dashboard({ what:'getWhitelist' }),dashboard({ what:'readHiddenSettings' }),
        io.metadata(),
    ]);
    const rows = Object.entries(lists.available).filter(([,v]) => v.content === 'filters').map(([key,v]) => ({
        key,title:v.title || key,group:v.group2 || v.group || 'unknown',parent:v.parent || '',
        enabled:!v.off,count:v.entryCount ?? lists.current[key]?.entryCount ?? -1,
        updated:lists.cache[key]?.writeTime || v.writeTime || 0,
        custom:µb.userSettings.importedLists.includes(key),
    }));
    return { lists:rows,user,whitelist:whitelist.whitelist,whitelistDefault:whitelist.whitelistDefault,
        defaults:µb.autoSelectRegionalFilterLists(structuredClone(catalog)),
        blocked:µb.requestStats.blockedCount,autoUpdate:lists.autoUpdate,
        interval: hidden.current.autoUpdatePeriod, intervalLocked:Object.hasOwn(hidden.admin,'autoUpdatePeriod'),
        lastUpdate:Math.max(0,...rows.filter(r => r.enabled).map(r => r.updated)),
        progress:{ ...progress(),updating:updating || lists.isUpdating } };
}
function listURL(raw) {
    if (typeof raw !== 'string' || raw.length > 8192) throw failure('url');
    let url;
    try { url = new URL(raw); } catch (_) { throw failure('url'); }
    if (!['http:','https:'].includes(url.protocol) || url.username || url.password || url.hash) throw failure('url');
    return url.href;
}
// Persist selections immediately, but compile one engine for a burst of taps.
// The timer lives in the extension, so navigating away cannot lose an accepted change.
function scheduleSelectionReload() {
    selectionDirty = true;
    clearTimeout(selectionTimer);
    selectionTimer = setTimeout(() => {
        queue = queue.then(async () => {
            if (!selectionDirty) return;
            selectionDirty = false;
            send({ event:'selection',loading:true });
            try { await reloadLocalFirst(); send({ event:'changed' }); }
            catch (_) { send({ event:'selection',loading:false,failed:true }); }
            finally { send({ event:'selection',loading:false }); }
        });
    },350);
}
function strings(value,max = 10000) {
    if (!Array.isArray(value) || value.length > max || value.some(v => typeof v !== 'string' || v.length > 8192)) throw failure('request');
    return value;
}
function checkedConfig(value) {
    if (!value || value.v !== 1) throw failure('request');
    strings(value.selectedFilterLists,2048); strings(value.importedLists,2048).forEach(listURL);
    strings(value.whitelist); strings(value.permanentRules);
    for (const [field,defaults] of [['userSettings',µb.userSettingsDefault],['hiddenSettings',µb.hiddenSettingsDefault]]) {
        const settings = value[field];
        if (!settings || Array.isArray(settings) || typeof settings !== 'object') throw failure('request');
        for (const [key,v] of Object.entries(settings)) {
            if (!Object.hasOwn(defaults,key) || ['importedLists','externalLists'].includes(key) ||
                typeof v !== typeof defaults[key] || !['string','boolean','number'].includes(typeof v) ||
                typeof v === 'number' && !Number.isFinite(v) || typeof v === 'string' && (v.length > 8192 || /[\r\n]/.test(v))) throw failure('request');
        }
    }
    const validation = inspectRules(value.userFilters,value.userSettings.userFiltersTrusted === true);
    if (validation.errors.length) throw failure('rules');
    return value;
}
async function backupConfig() {
    const [user,trust,dynamic] = await Promise.all([
        dashboard({ what:'readUserFilters' }),dashboard({ what:'getWhitelist' }),dashboard({ what:'getRules' }),
    ]);
    const userSettings = { ...µb.userSettings };
    delete userSettings.importedLists; delete userSettings.externalLists;
    return { v:1,userSettings,hiddenSettings:µb.getModifiedSettings(µb.hiddenSettings,µb.hiddenSettingsDefault),
        importedLists:[...µb.userSettings.importedLists],selectedFilterLists:[...µb.selectedFilterLists],
        whitelist:trust.whitelist,userFilters:user.content,permanentRules:dynamic.permanentRules };
}
async function restoreConfig({ config,merge = false }) {
    const incoming = checkedConfig(config);
    const current = await backupConfig();
    const union = (a,b) => [...new Set([...a,...b])];
    const next = merge ? { ...incoming,
        importedLists:union(current.importedLists,incoming.importedLists),
        selectedFilterLists:union(current.selectedFilterLists,incoming.selectedFilterLists),
        whitelist:union(current.whitelist,incoming.whitelist),permanentRules:union(current.permanentRules,incoming.permanentRules),
        userFilters:union(current.userFilters.split('\n'),incoming.userFilters.split('\n')).join('\n'),
        hiddenSettings:{ ...current.hiddenSettings,...incoming.hiddenSettings },
    } : incoming;
    checkedConfig(next); // Validate merged sizes and syntax before the first write.
    for (const [name,value] of Object.entries({ ...µb.userSettingsDefault,...next.userSettings })) {
        if (name !== 'importedLists' && name !== 'externalLists') await dashboard({ what:'userSettings',name,value });
    }
    const hidden = { ...µb.hiddenSettingsDefault,...next.hiddenSettings };
    await dashboard({ what:'writeHiddenSettings',content:Object.entries(hidden).map(([k,v]) => `${k} ${v}`).join('\n') });
    await dashboard({ what:'applyFilterListSelection',toRemove:current.importedLists.filter(k => !next.importedLists.includes(k)),
        toImport:next.importedLists.join('\n'),merge:true });
    await dashboard({ what:'writeUserFilters',content:next.userFilters,
        enabled:next.selectedFilterLists.includes(µb.userFiltersPath),trusted:next.userSettings.userFiltersTrusted === true });
    await dashboard({ what:'applyFilterListSelection',toSelect:next.selectedFilterLists });
    await dashboard({ what:'setWhitelist',whitelist:next.whitelist.join('\n') });
    const rules = await dashboard({ what:'getRules' });
    await dashboard({ what:'modifyRuleset',permanent:true,toRemove:rules.permanentRules.join('\n'),toAdd:next.permanentRules.join('\n') });
    await dashboard({ what:'modifyRuleset',permanent:false,toRemove:rules.sessionRules.join('\n'),toAdd:next.permanentRules.join('\n') });
    // Await durable writes: the extension may be disabled again after restoring the app switch.
    await vAPI.storage.set({ ...µb.getModifiedSettings(µb.userSettings,µb.userSettingsDefault),
        selectedFilterLists:µb.selectedFilterLists });
    selectionDirty = false; clearTimeout(selectionTimer);
    await reloadLocalFirst();
    await µb.scheduleAssetUpdater();
    return {};
}
const operations = {
    snapshot,
    backupConfig,
    restoreConfig,
    async stats() { return { blocked:µb.requestStats.blockedCount,progress:progress() }; },
    async select({ key,enabled,changes }) {
        const lists = await dashboard({ what:'getLists' });
        const edits = changes || { [key]:enabled };
        const selected = new Set(Object.keys(lists.available).filter(k => !lists.available[k].off));
        for (const [k,v] of Object.entries(edits)) {
            if (!Object.hasOwn(lists.available,k) || typeof v !== 'boolean') throw failure('request');
            if (v) selected.add(k); else selected.delete(k);
        }
        await dashboard({ what:'applyFilterListSelection',toSelect:[...selected] });
        await vAPI.storage.set({ selectedFilterLists:[...selected] });
        scheduleSelectionReload();
        return snapshot();
    },
    async importList({ url }) {
        await dashboard({ what:'applyFilterListSelection',toImport:listURL(url),merge:true });
        await dashboard({ what:'reloadAllFilters' });
        return snapshot();
    },
    async removeList({ key }) {
        if (!µb.userSettings.importedLists.includes(key)) throw failure('request');
        await dashboard({ what:'applyFilterListSelection',toRemove:[key] });
        await dashboard({ what:'reloadAllFilters' });
        return snapshot();
    },
    async saveRules({ content,expected }) {
        const current = await checkedRules(expected);
        const validation = inspectRules(content,current.trusted);
        if (validation.errors.length) return { validation:validation.errors };
        await dashboard({ what:'writeUserFilters',content,enabled:current.enabled,trusted:current.trusted });
        await dashboard({ what:'reloadAllFilters' });
        return snapshot();
    },
    async removeElement({ line,rule,expected }) {
        const current = await checkedRules(expected), lines = current.content.split('\n');
        if (!Number.isInteger(line) || lines[line]?.replace(/\r$/,'') !== rule || !inspectRules(rule,current.trusted).elements.length) throw failure('conflict');
        lines.splice(line,1);
        await dashboard({ what:'writeUserFilters',content:lines.join('\n'),enabled:current.enabled,trusted:current.trusted });
        await dashboard({ what:'reloadAllFilters' });
        return snapshot();
    },
    async trust({ site,remove }) {
        if (typeof site !== 'string' || site.length > 8192) throw failure('site');
        const current = await dashboard({ what:'getWhitelist' });
        let lines = current.whitelist;
        if (remove === true) {
            if (current.whitelistDefault.includes(site)) throw failure('request');
            lines = lines.filter(line => line !== site);
        } else {
            let host;
            try { host = new URL(site.includes('://') ? site : `https://${site}`).hostname; } catch (_) { throw failure('site'); }
            const parsed = TrustedSiteParser.fromLine(host);
            if (!parsed || parsed.key === '#' || !host) throw failure('site');
            if (!lines.includes(host)) lines = [...lines,host];
        }
        await dashboard({ what:'setWhitelist',whitelist:lines.join('\n') });
        return snapshot();
    },
    async automatic({ enabled }) {
        if (typeof enabled !== 'boolean') throw failure('request');
        await dashboard({ what:'userSettings',name:'autoUpdate',value:enabled });
        return snapshot();
    },
    async interval({ hours }) {
        if (![1,6,12,24,72,168].includes(hours)) throw failure('request');
        const settings = await dashboard({ what:'readHiddenSettings' });
        if (Object.hasOwn(settings.admin,'autoUpdatePeriod')) throw failure('managed');
        const content = Object.entries({ ...settings.current,autoUpdatePeriod:hours }).map(([k,v]) => `${k} ${v}`).join('\n');
        await dashboard({ what:'writeHiddenSettings',content });
        await µb.scheduleAssetUpdater();
        return snapshot();
    },
    async update() {
        const lists = await dashboard({ what:'getLists' });
        if (updating || lists.isUpdating) return snapshot();
        updateKeys = new Set(Object.keys(lists.available).filter(key => !lists.available[key].off && key !== lists.userFiltersPath));
        completed.clear(); failed.clear(); updating = true;
        send({ event:'progress',...progress() });
        if (updateKeys.size) await dashboard({ what:'listsUpdateNow',assetKeys:[...updateKeys] });
        else { updating = false; send({ event:'progress',...progress() }); }
        return snapshot();
    },
};
io.addObserver((topic,details) => {
    if (topic === 'before-asset-updated' && !updating) {
        updating = true; completed.clear(); failed.clear();
        updateKeys = new Set(µb.selectedFilterLists.filter(key => key !== µb.userFiltersPath));
        send({ event:'progress',...progress() });
    }
    if (topic === 'after-asset-updated' || topic === 'asset-update-failed') {
        if (updateKeys.has(details.assetKey)) { completed.add(details.assetKey); if (topic === 'asset-update-failed') failed.add(details.assetKey); }
        send({ event:'progress',...progress() });
    }
    if (topic === 'after-assets-updated') { updating = false; send({ event:'progress',...progress() }); send({ event:'changed' }); }
    // Never return a value: before-asset-updated decisions belong to uBO's own observer.
});

function connect() {
    try {
        const connected = browser.runtime.connectNative('veil_ubo'); port = connected;
        connected.onMessage.addListener(message => {
            if (!message || !Number.isSafeInteger(message.id) || !Object.hasOwn(operations,message.command)) return;
            queue = queue.then(async () => {
                try { await ready(); send({ id:message.id,ok:true,data:await operations[message.command](message) }); }
                catch (error) { send({ id:message.id,ok:false,code:error.code || 'operation' }); }
            });
        });
        connected.onDisconnect.addListener(() => { void browser.runtime.lastError; if (port === connected) port = undefined; setTimeout(connect,1000); });
        send({ event:'connected',...progress() });
    } catch (_) { setTimeout(connect,1000); }
}
connect();
'''


def check_native_interfaces(directory):
    def read(name):
        with open(os.path.join(directory, name), encoding='utf-8') as handle:
            return handle.read()
    messaging = read('js/messaging.js')
    dashboard = messaging[messaging.index('//      dashboard'):]
    dashboard = dashboard[:dashboard.index('// <<<<< end of local scope')]
    default = messaging[:messaging.index('//      popupPanel')]
    required = {
        'dashboard': (dashboard, ['getLists','readUserFilters','writeUserFilters','listsUpdateNow','readHiddenSettings','writeHiddenSettings','getRules','modifyRuleset']),
        'default': (default, ['applyFilterListSelection','reloadAllFilters','getWhitelist','setWhitelist','userSettings']),
    }
    for channel, (source, operations) in required.items():
        for operation in operations:
            if len(re.findall(r"case '"+operation+r"':", source)) != 1:
                raise RuntimeError(f'uBO native bridge interface changed: {channel}/{operation}')
    contracts = {
        'js/vapi-background.js': ['listeners: new Map()', 'defaultHandler: null', 'fn: details.listener', "UNHANDLED: 'vAPI.messaging.notHandled'"],
        'js/messaging.js': ['const getLists = async function(callback)', "name: 'dashboard'", 'vAPI.messaging.setup(onMessage)', 'writeUserFilters', 'request.trusted', 'request.enabled'],
        'js/assets.js': ['assets.addObserver = function(observer)', 'assets.isUpdating = function()', "fireNotification('after-assets-updated'", "fireNotification('after-asset-updated'", "fireNotification('asset-update-failed'"],
        'js/background.js': ['autoUpdatePeriod:', 'requestStats:', 'blockedCount:'],
        'js/start.js': ['µb.isReadyPromise ='],
        'js/static-filtering-parser.js': ['export class AstFilterParser', 'hasError()', 'isCosmeticFilter()', 'finish()'],
        'js/static-net-filtering.js': ['MAX_TOKEN_LENGTH'],
        'js/trusted-sites.js': ['export class TrustedSiteParser', 'static fromLine(line)'],
        'js/trusted-tokens.js': ['export function getTrustedTokens'],
        'js/storage.js': ['µb.scheduleAssetUpdater = async function', 'µb.applyFilterListSelection = function(details)', 'entry.entryCount =', 'µb.autoSelectRegionalFilterLists = function(lists)'],
    }
    for name, tokens in contracts.items():
        source = read(name)
        for token in tokens:
            if token not in source:
                raise RuntimeError(f'uBO native bridge interface changed: {name}: {token}')
    for name, expected in NATIVE_INTERFACE_HASHES.items():
        if hashlib.sha256(read(name).encode('utf-8')).hexdigest() != expected:
            raise RuntimeError(f'uBO native bridge source changed; review the interface before upgrading: {name}')


def install_native_bridge(directory, check=False):
    install_bundled_catalog(directory,check)
    repair_asset_bootstrap(directory,check)
    check_native_interfaces(directory)
    manifest_path = os.path.join(directory,'manifest.json')
    html_path = os.path.join(directory,'background.html')
    bridge_path = os.path.join(directory,'js','veil-native.js')
    with open(manifest_path,encoding='utf-8') as handle:
        manifest = json.load(handle)
    with open(html_path,encoding='utf-8') as handle:
        html = handle.read()
    tag = '<script src="js/veil-native.js" type="module"></script>'
    permissions = ['geckoViewAddons','nativeMessaging']
    if check:
        if 'version_name' in manifest or not re.fullmatch(r'\d+\.\d+\.\d+\.\d+',manifest['version']):
            raise RuntimeError('Use the Gecko-supported stable revision format')
        with open(bridge_path,encoding='utf-8') as handle:
            if handle.read() != NATIVE_BRIDGE:
                raise RuntimeError('Regenerate the uBO native bridge with --bridge-only')
        if tag not in html or any(p not in manifest['permissions'] for p in permissions):
            raise RuntimeError('uBO native bridge manifest/background hook missing')
        print('uBO native bridge interfaces verified')
        return
    for permission in permissions:
        if permission not in manifest['permissions']:
            manifest['permissions'].append(permission)
    base = '.'.join(manifest['version'].split('.')[:3])
    manifest['version'] = base+'.9'
    manifest.pop('version_name',None)
    if tag not in html:
        html = html.replace('</body>',tag+'\n</body>')
    for path, content in [(bridge_path,NATIVE_BRIDGE),(html_path,html),(manifest_path,json.dumps(manifest,indent=2,sort_keys=True,ensure_ascii=False)+'\n')]:
        with open(path,'w',encoding='utf-8',newline='\n') as handle:
            handle.write(content)


def repair_asset_bootstrap(directory, check=False):
    # A previous local four-part version selected a missing dev catalogue. Recover only that
    # malformed registry; a valid catalogue with intentionally disabled lists is left alone.
    patches = {
        'js/vapi-common.js': (
            '    const version = manifest.version_name || manifest.version;',
            r"    const version = (manifest.version_name || manifest.version).replace(/^(\d+\.\d+\.\d+)\.\d+$/, '$1');"),
        'js/assets.js': (
            'if ( bin.assetSourceRegistry instanceof Object ) {',
            "if ( bin.assetSourceRegistry instanceof Object &&\n                    bin.assetSourceRegistry['ublock-filters']?.content === 'filters' ) {"),
        'js/storage.js': (
            '        this.selectedFilterLists = bin.selectedFilterLists;\n        return;',
            "        const lists = await io.metadata();\n        this.selectedFilterLists = bin.selectedFilterLists;\n        if ( this.veilRecoveredAssetRegistry === true ) {\n            await this.saveSelectedFilterLists(this.autoSelectRegionalFilterLists(lists), true);\n        }\n        return;"),
    }
    for name,(before,after) in patches.items():
        path = os.path.join(directory,*name.split('/'))
        with open(path,encoding='utf-8') as handle: source = handle.read()
        if after not in source:
            if check or source.count(before) != 1: raise RuntimeError('Review uBO bootstrap patch: '+name)
            source = source.replace(before,after)
        if name == 'js/assets.js':
            before = '            return assets.fetchText(\n                µb.assetsBootstrapLocation || µb.assetsJsonPath'
            after = "            if ( bin?.assetSourceRegistry instanceof Object ) { µb.veilRecoveredAssetRegistry = true; }\n"+before
            if after not in source:
                if check or source.count(before) != 1: raise RuntimeError('Review uBO registry recovery')
                source = source.replace(before,after)
            before = '                    assetSourceRegistry = bin.assetSourceRegistry;'
            mapping = json.dumps(PACKAGED_FALLBACKS,separators=(',',':'))
            after = before+"\n                    // Veil: retain selection while adding packaged fallbacks to older registries.\n"+\
                '                    for ( const [key,path] of Object.entries('+mapping+') ) {\n'+\
                "                        const entry = assetSourceRegistry[key];\n                        if ( entry === undefined ) { continue; }\n"+\
                "                        const urls = Array.isArray(entry.contentURL) ? entry.contentURL : [entry.contentURL].filter(Boolean);\n"+\
                "                        entry.contentURL = [path, ...urls.filter(url => url !== path)];\n                        entry.hasLocalURL = true;\n                    }"
            if after not in source:
                if check or source.count(before) != 1: raise RuntimeError('Review uBO bundled registry migration')
                source = source.replace(before,after)
        if name == 'js/storage.js':
            before = 'favorLocal: this.readyToFilter !== true,'
            after = 'favorLocal: this.readyToFilter !== true || this.veilPreferLocalAssets === true,'
            if after not in source:
                if check or source.count(before) != 1: raise RuntimeError('Review uBO local-first reload')
                source = source.replace(before,after)
        if not check:
            with open(path,'w',encoding='utf-8',newline='\n') as handle: handle.write(source)
# Extra lists bundled offline and enabled by default (asset key -> source URL).
EXTRA_LISTS = {
    "CHN-0": "https://filters.adtidy.org/extension/ublock/filters/224.txt",
    "adguard-mobile": "https://filters.adtidy.org/extension/ublock/filters/11.txt",
    # "Open in app" banners, very common on Chinese mobile sites.
    "adguard-mobile-app-banners": "https://filters.adtidy.org/extension/ublock/filters/20.txt",
}

# Default malware protection and automatically selected regions must work before any update.
# Regional entries keep their upstream off/language flags.
BUNDLED_LISTS = {
    'urlhaus-1': ('https://cdn.jsdelivr.net/gh/curbengh/malware-filter@gh-pages/urlhaus-filter-vivaldi-online.txt',
                  'assets/thirdparties/urlhaus-filter/urlhaus-filter-online.txt'),
    'JPN-1': ('https://filters.adtidy.org/extension/ublock/filters/7.txt','assets/thirdparties/veil/JPN-1.txt'),
    'KOR-1': ('https://cdn.jsdelivr.net/npm/@filteringdev/filterslists-ko@latest/dist/filterslist-uBlockOrigin-classic.txt','assets/thirdparties/veil/KOR-1.txt'),
    'RUS-0': ('https://cdn.jsdelivr.net/gh/dimisa-RUAdList/RUAdListCDN@main/lists/ruadlist.ubo.min.txt','assets/thirdparties/veil/RUS-0.txt'),
}
PACKAGED_FALLBACKS = {key:target for key,(_,target) in BUNDLED_LISTS.items()}
PACKAGED_FALLBACKS['plowe-0'] = 'assets/thirdparties/pgl.yoyo.org/as/serverlist'


def install_bundled_catalog(directory,check=False):
    path = os.path.join(directory,'assets','assets.json')
    with open(path,encoding='utf-8') as handle: assets = json.load(handle)
    for key,local in PACKAGED_FALLBACKS.items():
        entry = assets[key]
        urls = entry.get('contentURL',[])
        urls = [urls] if isinstance(urls,str) else urls
        expected = [local]+[url for url in urls if url != local]
        if check and urls != expected: raise RuntimeError('Missing packaged list fallback: '+key)
        entry['contentURL'] = expected
        if not os.path.isfile(os.path.join(directory,local)):
            raise RuntimeError('Missing bundled rule asset: '+local)
    for key,entry in assets.items():
        if entry.get('content') not in ('filters','internal') or entry.get('off') is True: continue
        urls = entry.get('contentURL',[])
        urls = [urls] if isinstance(urls,str) else urls
        local = [url for url in urls if not re.match(r'https?://',url)]
        if not local or not os.path.isfile(os.path.join(directory,local[0].lstrip('/'))):
            raise RuntimeError('Default list requires the network during startup: '+key)
    if not check:
        with open(path,'w',encoding='utf-8',newline='\n') as handle: json.dump(assets,handle,indent=1,ensure_ascii=False);handle.write('\n')


def fetch(url: str) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": "veil-build"})
    for attempt in range(4):
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                return r.read()
        except Exception:  # noqa: BLE001 - retry on any network error
            if attempt == 3:
                raise
    raise RuntimeError(url)


def flat_list(repo: str, ref: str) -> list[str]:
    data = json.loads(fetch(f"https://data.jsdelivr.com/v1/packages/gh/{repo}@{ref}?structure=flat"))
    return [f["name"] for f in data["files"]]


def wanted_ubo(path: str) -> str | None:
    """Map a uBO repo path to its location in the built extension, or None."""
    p = path.lstrip("/")
    if p == "LICENSE.txt":
        return p
    if p == "assets/assets.json":
        return "assets/assets.json"
    if re.fullmatch(r"src/[^/]+\.html", p):
        return p[len("src/"):]
    for d in ("css", "img", "lib", "web_accessible_resources"):
        if p.startswith(f"src/{d}/"):
            return p[len("src/"):]
    if p.startswith("src/_locales/"):
        loc = p.split("/")[2]
        return p[len("src/"):] if loc in KEEP_LOCALES else None
    if re.fullmatch(r"src/js/[^/]+\.js", p):
        return p[len("src/"):]
    for d in ("resources", "codemirror", "scriptlets", "wasm"):
        if p.startswith(f"src/js/{d}/"):
            return p[len("src/"):]
    if re.fullmatch(r"platform/common/[^/]+\.js", p):
        return "js/" + p.split("/")[-1]
    if re.fullmatch(r"platform/common/[^/]+\.json", p):
        return p.split("/")[-1]
    if re.fullmatch(r"platform/firefox/[^/]+\.json", p):
        return p.split("/")[-1]
    if re.fullmatch(r"platform/firefox/[^/]+\.js", p):
        return "js/" + p.split("/")[-1]
    return None


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--version", default="1.76.4")
    ap.add_argument("--bridge-only",action="store_true",help="Apply the native bridge to the bundled uBO without downloading")
    ap.add_argument("--check",action="store_true",help="Verify the packaged native bridge and upstream interfaces without modifying files")
    args = ap.parse_args()
    if args.bridge_only or args.check:
        install_native_bridge(OUT,check=args.check)
        return 0
    ver = args.version

    jobs: list[tuple[str, str]] = []  # (url, dest relative path)
    for path in flat_list("gorhill/uBlock", ver):
        dest = wanted_ubo(path)
        if dest:
            jobs.append((f"{JSD}/gorhill/uBlock@{ver}{path}", dest))

    main_files = set(flat_list("uBlockOrigin/uAssets", "master"))
    for path in main_files:
        # Larger/default and regional lists are added explicitly below.
        for d in ("pgl.yoyo.org", "publicsuffix.org"):
            if path.startswith(f"/thirdparties/{d}/"):
                jobs.append((f"{JSD}/uBlockOrigin/uAssets@master{path}", "assets" + path))
    prod = {
        "/thirdparties/easylist.txt": "assets/thirdparties/easylist/easylist.txt",
        "/thirdparties/easyprivacy.txt": "assets/thirdparties/easylist/easyprivacy.txt",
    }
    for n in ("badlists.txt", "badware.min.txt", "filters.min.txt", "privacy.min.txt",
              "quick-fixes.min.txt", "unbreak.min.txt"):
        prod[f"/filters/{n}"] = f"assets/ublock/{n}"
    for src, dest in prod.items():
        jobs.append((f"{JSD}/uBlockOrigin/uAssets@gh-pages{src}", dest))
    for key, url in EXTRA_LISTS.items():
        jobs.append((url, f"assets/thirdparties/veil/{key}.txt"))
    for url,target in BUNDLED_LISTS.values():
        jobs.append((url,target))

    if os.path.isdir(OUT):
        shutil.rmtree(OUT)

    def run(job: tuple[str, str]) -> str:
        url, dest = job
        target = os.path.join(OUT, *dest.split("/"))
        os.makedirs(os.path.dirname(target), exist_ok=True)
        with open(target, "wb") as f:
            f.write(fetch(url))
        return dest

    with cf.ThreadPoolExecutor(16) as ex:
        for i, _ in enumerate(ex.map(run, jobs), 1):
            if i % 100 == 0:
                print(f"  {i}/{len(jobs)}")
    print(f"fetched {len(jobs)} files")

    # make-firefox.sh: drop the 128px png, stamp the version, keep sidebar for stable only.
    icon = os.path.join(OUT, "img", "icon_128.png")
    if os.path.exists(icon):
        os.remove(icon)
    mpath = os.path.join(OUT, "manifest.json")
    with open(mpath, encoding="utf-8") as f:
        manifest = json.load(f)
    # Local revision: keep compiled filtering snapshots ready for short sessions.
    manifest["version"] = f"{ver}.1" if re.fullmatch(r"\d+\.\d+\.\d+", ver) else ver
    if re.fullmatch(r"\d+\.\d+\.\d+", ver):
        manifest.pop("sidebar_action", None)
    with open(mpath, "w", encoding="utf-8") as f:
        json.dump(manifest, f, indent=2, sort_keys=True, ensure_ascii=False)

    # Enable the bundled extra lists and point them at the local copies first.
    apath = os.path.join(OUT, "assets", "assets.json")
    with open(apath, encoding="utf-8") as f:
        assets = json.load(f)
    for key in EXTRA_LISTS:
        entry = assets[key]
        entry["off"] = False
        remote = entry.get("contentURL")
        remote = [remote] if isinstance(remote, str) else list(remote or [])
        entry["contentURL"] = [f"assets/thirdparties/veil/{key}.txt"] + remote
    with open(apath, "w", encoding="utf-8") as f:
        json.dump(assets, f, indent=1, ensure_ascii=False)

    patches = {
        "js/background.js": ("selfieDelayInSeconds: 53,", "selfieDelayInSeconds: 3,"),
        "js/start.js": ('    if ( lastVersionInt === 0 ) {\n        vAPI.net.unsuspend({ all: true, discard: true });\n        return;\n    }', "    // Veil: uBO is built in, so its first installation is the browser's first launch. Keep\n    // network requests suspended until the filter lists are loaded, as on any later launch.\n    if ( lastVersionInt === 0 ) { return; }"),
        "js/storage.js": (
            "    const create = async function() {\n        vAPI.alarms.clear('createSelfie');",
            "    const create = async function() {\n"
            "        // Veil uses a short delay for brief browsing sessions. Never snapshot a\n"
            "        // partially loaded engine, even when loading takes longer than the delay.\n"
            "        if ( µb.readyToFilter !== true || staticNetFilteringEngine.notReady ) {\n"
            "            createTimer.offon({ sec: µb.hiddenSettings.selfieDelayInSeconds });\n"
            "            return;\n"
            "        }\n"
            "        vAPI.alarms.clear('createSelfie');",
        ),
    }
    for relative, (before, after) in patches.items():
        path = os.path.join(OUT, *relative.split('/'))
        with open(path, encoding="utf-8") as f:
            content = f.read()
        if content.count(before) != 1:
            raise RuntimeError(f"uBO startup patch needs updating: {relative}")
        with open(path, "w", encoding="utf-8", newline="\n") as f:
            f.write(content.replace(before, after))

    install_native_bridge(OUT)
    print("uBO", ver, "->", OUT)
    return 0


if __name__ == "__main__":
    sys.exit(main())
