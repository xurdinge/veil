"use strict";

// Packaged parent-only API: never exposed to website/content-script contexts.
const { ExtensionCommon } = ChromeUtils.importESModule("resource://gre/modules/ExtensionCommon.sys.mjs");
const { PrincipalsCollector } = ChromeUtils.importESModule("resource://gre/modules/PrincipalsCollector.sys.mjs");

function ordinary(p) {
  const a = p.originAttributes;
  return ["http", "https", "file"].some(s => p.schemeIs(s)) && !a.privateBrowsingId &&
    !a.geckoViewSessionContextId && !a.userContextId;
}
function siteOf(host) {
  if (host.includes(":")) return host.replace(/^\[|\]$/g, "");
  try { return Services.eTLD.getSchemelessSiteFromHost(host); } catch (_) { return host; }
}
function cookiePrincipal(c) {
  const host = c.rawHost.includes(":") && !c.rawHost.startsWith("[") ? `[${c.rawHost}]` : c.rawHost;
  return Services.scriptSecurityManager.createContentPrincipalFromOrigin(
    "https://" + host + ChromeUtils.originAttributesToSuffix(c.originAttributes));
}
function owner(p) {
  const a = p.originAttributes;
  if (a.partitionKey) {
    const match = /^\(https?,([^,)]+)(?:,[^)]*)?\)$/.exec(a.partitionKey);
    // Unknown partition formats fail closed: their data is never retained by a host-only rule.
    return match ? siteOf(match[1]) : "";
  }
  return siteOf(a.firstPartyDomain || (p.schemeIs("file") ? "" : p.host));
}
function checkedSites(input) {
  if (input.length > 5000 || input.some(d => !d || d.length > 253 || /[\s/\\^]/.test(d) || siteOf(d) !== d))
    throw new Error("Invalid site list");
  return new Set(input);
}

// ASK uses Gecko's default private jar. Context-bearing vault cookies are never copied.
function temporary(c) {
  const a = c.originAttributes;
  return a.privateBrowsingId === 1 && !a.geckoViewSessionContextId && !a.userContextId && !a.partitionKey && !a.firstPartyDomain;
}
function copyCookie(c,attrs) {
  if (c.expiry && c.expiry <= Date.now() && !c.isSession) return;
  // Gecko marks every private cookie as session-only. An explicit keep decision gives the
  // copied login a bounded lifetime; never extend a usable server expiry beyond 30 days.
  const persist = !attrs.privateBrowsingId, now = Date.now(), cap = now+30*86400000;
  const expiry = persist ? (c.expiry > now ? Math.min(c.expiry,cap) : cap) : c.expiry;
  const validation = Services.cookies.add(c.host,c.path,c.name,c.value,c.isSecure,c.isHttpOnly,persist ? false : c.isSession,
    expiry,attrs,c.sameSite,c.schemeMap,c.isPartitioned);
  if (validation && validation.result !== Ci.nsICookieValidation.eOK) throw new Error('Cookie copy validation failed: '+validation.result);
}

this.veilSiteData = class extends ExtensionCommon.ExtensionAPI {
  getAPI(context) {
    let consent = false, retained = new Set(), asked = new Set();
    const callbacks = new Set();
    const privateCookies = () => Services.cookies.getCookiesWithOriginAttributes('{"privateBrowsingId":1}').filter(temporary);
    const observer = subject => {
      const n = subject.QueryInterface(Ci.nsICookieNotification);
      if (!consent || !n.cookie || !temporary(n.cookie) || n.isThirdParty) return;
      const site = siteOf(n.cookie.rawHost);
      if (n.action === Ci.nsICookieNotification.COOKIE_DELETED) {
        // Gecko's last-private-context flush has an empty baseDomain, while a website
        // deleting a cookie supplies its domain. Some Gecko versions omit the context id.
        if (retained.has(site) && n.baseDomain && siteOf(n.baseDomain) === site) Services.cookies.remove(n.cookie.host,n.cookie.name,n.cookie.path,{});
        return;
      }
      if (![Ci.nsICookieNotification.COOKIE_ADDED,Ci.nsICookieNotification.COOKIE_CHANGED].includes(n.action)) return;
      if (retained.has(site)) { copyCookie(n.cookie,{}); return; }
      if (!asked.has(site)) { asked.add(site); for (const fire of callbacks) fire.async(site); }
    };
    Services.obs.addObserver(observer,'private-cookie-changed');
    context.callOnClose({ close() { Services.obs.removeObserver(observer,'private-cookie-changed'); callbacks.clear(); } });
    return { veilSiteData: {
      onSaveRequested: new ExtensionCommon.EventManager({ context,name:'veilSiteData.onSaveRequested',
        register(fire) { callbacks.add(fire); return () => callbacks.delete(fire); } }).api(),
      async configureConsent(enabled,sites) {
        const next = checkedSites(sites), changed = [...next].filter(s => !retained.has(s));
        const removed = enabled && consent ? [...retained].filter(s => !next.has(s)) : [];
        if (removed.length) for (const c of [...Services.cookies.cookies]) {
          const a = c.originAttributes;
          if (!a.privateBrowsingId && !a.geckoViewSessionContextId && !a.userContextId &&
              !a.partitionKey && !a.firstPartyDomain && removed.includes(siteOf(c.rawHost))) {
            Services.cookies.remove(c.host,c.name,c.path,a);
          }
        }
        if (!enabled) asked.clear();
        consent = enabled; retained = next;
        if (consent && changed.length) for (const c of privateCookies()) {
          if (changed.includes(siteOf(c.rawHost))) copyCookie(c,{});
        }
      },
      async seedConsent() {
        if (!consent) return;
        for (const c of Services.cookies.cookies) {
          const a = c.originAttributes;
          if (a.privateBrowsingId || a.geckoViewSessionContextId || a.userContextId || a.partitionKey || a.firstPartyDomain) continue;
          if (retained.has(siteOf(c.rawHost))) copyCookie(c,{privateBrowsingId:1});
        }
      },
      async list() {
        const principals = await new PrincipalsCollector().getAllPrincipals();
        const sites = new Set(principals.filter(ordinary).map(owner).filter(Boolean));
        // Values, cookie names and private/container origins never leave this parent API.
        const cookieSites = new Set();
        const diskCookies = Object.create(null);
        for (const c of Services.cookies.cookies) {
          const a = c.originAttributes;
          if (a.privateBrowsingId || a.geckoViewSessionContextId || a.userContextId) continue;
          const p = cookiePrincipal(c);
          const site = owner(p);
          if (site) {
            cookieSites.add(site);
            // nsICookie metadata only: never access .value, including for HttpOnly cookies.
            if (!c.isSession) diskCookies[site] = (diskCookies[site] || 0) + 1;
          }
        }
        return { sites: [...sites].sort(), cookieSites: [...cookieSites].sort(), diskCookies };
      },
      async clearCookies(sites) {
        const selected = checkedSites(sites);
        // Copy the enumerator before mutating the jar. Values are never read.
        const cookies = [...Services.cookies.cookies];
        for (const c of cookies) {
          const a = c.originAttributes;
          if (a.privateBrowsingId || a.geckoViewSessionContextId || a.userContextId) continue;
          const p = cookiePrincipal(c);
          if (selected.has(owner(p))) Services.cookies.remove(c.host,c.name,c.path,a);
        }
      },
      async prepareClear(site) {
        checkedSites([site]);
        const principals = await new PrincipalsCollector().getAllPrincipals();
        // GeckoView's base-domain API has no container filter. Use it only when all affected
        // principals belong to this ordinary site; otherwise clear exact ordinary principals.
        const unsafe = principals.some(p => {
          if (!["http","https"].some(s => p.schemeIs(s))) return false;
          return (siteOf(p.host) === site || owner(p) === site) && (!ordinary(p) || owner(p) !== site);
        });
        if (unsafe) {
          const flags = Ci.nsIClearDataService.CLEAR_DOM_QUOTA |
            Ci.nsIClearDataService.CLEAR_DOM_PUSH_NOTIFICATIONS | Ci.nsIClearDataService.CLEAR_REPORTS;
          for (const p of principals) {
            if (!ordinary(p) || owner(p) !== site) continue;
            await new Promise((resolve,reject) => Services.clearData.deleteDataFromPrincipal(p,false,flags,
              failed => failed ? reject(new Error("Site storage clearing failed")) : resolve()));
          }
        }
        return { native: !unsafe };
      },
      async clearExcept(keepSites, onlySites) {
        const keep = checkedSites(keepSites), only = checkedSites(onlySites);
        const principals = await new PrincipalsCollector().getAllPrincipals();
        const flags = Ci.nsIClearDataService.CLEAR_DOM_QUOTA |
          Ci.nsIClearDataService.CLEAR_DOM_PUSH_NOTIFICATIONS | Ci.nsIClearDataService.CLEAR_REPORTS;
        let cleared = 0;
        for (const p of principals) {
          if (!ordinary(p)) continue;
          const site = owner(p);
          if (keep.has(site) || (only.size && !only.has(site))) continue;
          // Exact principal + false prohibits a global fallback that could erase extension data.
          await new Promise((resolve,reject) => Services.clearData.deleteDataFromPrincipal(p,false,flags,
            failed => failed ? reject(new Error("Site storage clearing failed")) : resolve()));
          cleared++;
        }
        return { cleared };
      }
    } };
  }
};
