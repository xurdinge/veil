"use strict";

// Veil asks for cookie work over this port. Exports are encrypted before leaving the app.
const port = browser.runtime.connectNative("veil");
const networkSchedulingReady=browser.veilNetworkScheduling.install().catch(()=>false);
browser.veilSiteData.onSaveRequested?.addListener(site => port.postMessage({event:'saveCookie',site}));

const DEFAULT_STORE = "firefox-default";
const PRIVATE_STORE = "firefox-private";

/** domain -> cookie names holding a site's own settings (e.g. Yandex search preferences). */
let keepMap = {};
let keepSites = [];
let consentMode = false;

function unpartitioned(c) { return !(c.partitionKey && c.partitionKey.topLevelSite) && !c.firstPartyDomain; }
function inSites(c, sites) {
  const host = c.domain.replace(/^\./, "");
  return unpartitioned(c) && sites.some(d => host === d || host.endsWith("." + d));
}
function retainedBySite(c,sites) {
  let host = c.domain.replace(/^\./, "");
  if (c.partitionKey?.topLevelSite) {
    try { host = new URL(c.partitionKey.topLevelSite).hostname; } catch (_) { return false; }
  } else if (c.firstPartyDomain) host = c.firstPartyDomain;
  return sites.some(d => host === d || host.endsWith("." + d));
}

function keptBy(c) {
  if (c.partitionKey && c.partitionKey.topLevelSite) return false; // copies inside other sites
  const host = c.domain.replace(/^\./, "");
  for (const [domain, names] of Object.entries(keepMap)) {
    if ((host === domain || host.endsWith("." + domain)) && names.includes(c.name)) return true;
  }
  return false;
}

async function getAll(details) {
  try {
    // partitionKey: {} also returns third-party (partitioned) copies.
    return await browser.cookies.getAll({ ...details, partitionKey: {} });
  } catch (e) {
    return browser.cookies.getAll(details);
  }
}

function urlOf(c) {
  return `${c.secure ? "https" : "http"}://${c.domain.replace(/^\./, "")}${c.path}`;
}

async function removeAll(cookies, retainLogin = true) {
  let removed = 0;
  let kept = 0;
  for (const c of cookies) {
    if (keptBy(c) || (retainLogin && retainedBySite(c,keepSites))) {
      kept++;
      continue;
    }
    const details = { url: urlOf(c), name: c.name, storeId: c.storeId };
    if (c.partitionKey) details.partitionKey = c.partitionKey;
    if (c.firstPartyDomain) details.firstPartyDomain = c.firstPartyDomain;
    try {
      await browser.cookies.remove(details);
      removed++;
    } catch (e) {
      // Already gone is fine.
    }
  }
  return { removed, kept };
}

/** Writes a copy of cookie c into another store. */
async function copyTo(c, storeId) {
  const details = {
    url: urlOf(c),
    name: c.name,
    value: c.value,
    path: c.path,
    secure: c.secure,
    httpOnly: c.httpOnly,
    sameSite: c.sameSite,
    storeId,
  };
  if (!c.hostOnly) details.domain = c.domain;
  if (!c.session && c.expirationDate) details.expirationDate = c.expirationDate;
  await browser.cookies.set(details);
}

const handlers = {
  async retention() {},
  async siteData() { return browser.veilSiteData.list(); },
  async clearSiteCookies({ sites }) { await browser.veilSiteData.clearCookies(sites); },
  async prepareSiteClear({ site }) { return browser.veilSiteData.prepareClear(site); },
  async backupCookies({ includeLogin, credentialSites = keepSites }) {
    const cookies = (await getAll({ storeId: DEFAULT_STORE })).filter(c =>
      unpartitioned(c) && (keptBy(c) || (includeLogin && inSites(c,credentialSites))) &&
      (!c.expirationDate || c.expirationDate > Date.now()/1000));
    if (cookies.length > 5000) throw new Error("Too many cookies");
    return { cookies: cookies.map(c => ({ domain:c.domain,name:c.name,value:c.value,path:c.path,
      secure:c.secure,httpOnly:c.httpOnly,hostOnly:c.hostOnly,sameSite:c.sameSite,
      session:c.session,...(!c.session && c.expirationDate ? { expirationDate:c.expirationDate } : {}) })) };
  },
  async restoreCookies({ cookies, credentialSites, replace }) {
    if (!Array.isArray(cookies) || cookies.length > 5000 || !Array.isArray(credentialSites)) throw new Error("Invalid cookies");
    // Validation precedes every mutation. The native schema validator also checks these fields.
    for (const c of cookies) {
      if (!c || typeof c.domain !== "string" || !/^[.]?[a-z0-9.-]+$/.test(c.domain) ||
          typeof c.name !== "string" || typeof c.value !== "string" || c.value.length > 65536 ||
          typeof c.path !== "string" || !c.path.startsWith("/") || /[\r\n]/.test(c.path) ||
          !unpartitioned(c) || !(keptBy(c) || inSites(c,credentialSites))) throw new Error("Invalid cookie scope");
    }
    if (replace) {
      for (const c of await getAll({ storeId: DEFAULT_STORE })) {
        if (!unpartitioned(c) || !(keptBy(c) || inSites(c,credentialSites))) continue;
        await browser.cookies.remove({ url:urlOf(c), name:c.name, storeId:DEFAULT_STORE });
      }
    }
    for (const c of cookies) {
      if (c.expirationDate && c.expirationDate <= Date.now()/1000) continue;
      await copyTo(c,DEFAULT_STORE);
    }
    return { restored:cookies.length };
  },
  /** Every cookie of the given sites, except their settings cookies. */
  async clearSearch({ domains }) {
    let removed = 0;
    let kept = 0;
    for (const domain of domains) {
      const r = await removeAll(await getAll({ domain, storeId: DEFAULT_STORE }));
      removed += r.removed;
      kept += r.kept;
    }
    await browser.veilSiteData.clearExcept(keepSites,domains);
    return { removed, kept };
  },

  /** Every saved cookie of every site, except settings cookies. */
  async clearAll({ preserveLogin = true, clearPrivate = false }) {
    // Enumerate before removing cookies so cookie-only principals remain available to clearing.
    const storage = await browser.veilSiteData.clearExcept(preserveLogin ? keepSites : [],[]);
    if (clearPrivate) await removeAll(await getAll({storeId:PRIVATE_STORE}),false);
    return { ...await removeAll(await getAll({ storeId: DEFAULT_STORE }),preserveLogin), ...storage };
  },

  /** Private tabs start with an empty in-memory jar: give them the saved settings cookies. */
  async seedPrivate() {
    await browser.veilSiteData.seedConsent?.();
    if (consentMode) return { seeded:0 };
    let seeded = 0;
    for (const c of await getAll({ storeId: DEFAULT_STORE })) {
      if (!keptBy(c)) continue;
      try {
        await copyTo(c, PRIVATE_STORE);
        seeded++;
      } catch (e) {
        // No private session right now: the next private tab asks again.
      }
    }
    return { seeded };
  },
};

// ---- extra ad rules -----------------------------------------------------------------------
//
// Ad networks that rotate their domain every day, so list-based blockers (uBO) miss them.
// They are matched by the shape of their URLs instead. Seen on avsea / du567 mirrors
// ("千度联盟", "MG联盟"): a loader picks <9-10 chars>.com from a hash of the date, then pulls
// /<number>.<key>.<id>.<random ext>?rid=<number>, which draws banners and hijacks clicks.
const AD_RULES = [
  /^https:\/\/[a-z0-9]{9,10}\.com\/\d{13,}\.[A-Za-z0-9]{16,32}\.\d{2,6}\.[a-z]{2,5}\?rid=\d+$/,
  /^https:\/\/[a-z0-9]{9,10}\.com\/back_flow\?wkey=/,
  /^https:\/\/[a-z0-9]{9,10}\.com\/a\?akey=[^&]+&wkey=/,
  // A second network on the same sites: random sub.domain.com on a high port, numeric site id,
  // e.g. 217922c.4gl3gqz.com:8004/d/7922?c=1 (loader), /sc/7922 (banners), /cc/7922 (click jump).
  /^https:\/\/[0-9a-z]{4,20}\.[0-9a-z]{5,10}\.com:\d{4,5}\/(d|sc|cc|c)\/\d{3,6}(\?|$)/,
  // Its landing pages: <digits><letters>.domain.com:<port>/tg.htm?channel=
  /^https:\/\/[0-9a-z]{4,20}\.[0-9a-z]{5,10}\.com:\d{4,5}\/tg\.htm\?channel=/,
];

let adblock = true;
let blocked = 0;

browser.webRequest.onBeforeRequest.addListener(
  (d) => {
    if (!adblock || !AD_RULES.some((r) => r.test(d.url))) return {};
    blocked++;
    return { cancel: true };
  },
  { urls: ["https://*/*"] },
  ["blocking"],
);

handlers.adblock = async ({ on }) => {
  adblock = !!on;
  return { blocked };
};

handlers.sniffDepth = async ({ depth, enabled }) => {
  globalThis.veilSniffPolicy.setSettings(depth, enabled);
};

// Private-space tabs share the private cookie store with ordinary private tabs and cannot be told
// apart here, so Veil turns the copy below off while any private-space tab is open.
let privateSync = true;
handlers.privateSync = async ({ on }) => { privateSync = !!on; };

// Settings changed while browsing privately are saved, so they survive the session.
browser.cookies.onChanged.addListener(({ removed, cookie }) => {
  if (removed || !privateSync || consentMode || cookie.storeId !== PRIVATE_STORE || !keptBy(cookie)) return;
  copyTo(cookie, DEFAULT_STORE).catch(() => {});
});

// One request at a time, in the order Veil sent them.
let queue = Promise.resolve();
port.onMessage.addListener((msg) => {
  queue = queue.then(async () => {
    await networkSchedulingReady;
    if (msg.keep) keepMap = msg.keep;
    if (msg.keepSites) keepSites = msg.keepSites;
    consentMode = !!msg.consentMode;
    try {
      await browser.veilSiteData.configureConsent?.(!!msg.consentMode,keepSites);
      const fn = handlers[msg.cmd];
      const r = fn ? await fn(msg) : {};
      port.postMessage({ id: msg.id, cmd: msg.cmd, ok: true, ...r });
    } catch (e) {
      port.postMessage({ id: msg.id, cmd: msg.cmd, ok: false, error: String(e) });
    }
  });
});
