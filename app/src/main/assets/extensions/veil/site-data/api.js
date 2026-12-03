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
  try { return Services.eTLD.getSchemelessSiteFromHost(host); } catch (_) { return host; }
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

this.veilSiteData = class extends ExtensionCommon.ExtensionAPI {
  getAPI() {
    return { veilSiteData: {
      async list() {
        const principals = await new PrincipalsCollector().getAllPrincipals();
        const sites = new Set(principals.filter(ordinary).map(owner).filter(Boolean));
        // Values, cookie names and private/container origins never leave this parent API.
        const cookieSites = new Set();
        for (const c of Services.cookies.cookies) {
          const a = c.originAttributes;
          if (a.privateBrowsingId || a.geckoViewSessionContextId || a.userContextId) continue;
          const p = Services.scriptSecurityManager.createContentPrincipalFromOrigin(
            "https://" + c.rawHost + ChromeUtils.originAttributesToSuffix(a));
          const site = owner(p); if (site) cookieSites.add(site);
        }
        return { sites: [...sites].sort(), cookieSites: [...cookieSites].sort() };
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
