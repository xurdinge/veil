/*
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
