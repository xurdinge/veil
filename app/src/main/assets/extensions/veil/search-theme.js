"use strict";
(() => {
  let dark = globalThis.matchMedia?.("(prefers-color-scheme: dark)").matches || false;
  handlers.searchTheme = async message => { dark = !!message.dark; };

  function preference(value) {
    const fields = (value || "").split("&").filter(Boolean).filter(field => !field.startsWith("PREFCOL="));
    return [...fields,"PREFCOL="+(dark ? "1" : "0")].join("&");
  }
  function requestHeaders(details) {
    const headers = details.requestHeaders || [];
    const previous = headers.filter(header => header.name.toLowerCase() === "cookie").map(header => header.value || "").join("; ");
    const cookies = previous.split(/;\s*/).filter(Boolean);
    const index = cookies.findIndex(cookie => cookie.startsWith("SRCHHPGUSR="));
    const replacement = "SRCHHPGUSR="+preference(index < 0 ? "" : cookies[index].slice("SRCHHPGUSR=".length));
    if (index < 0) cookies.push(replacement); else cookies[index] = replacement;
    return {requestHeaders:[...headers.filter(header => header.name.toLowerCase() !== "cookie"),{name:"Cookie",value:cookies.join("; ")}]};
  }

  // Bing renders the first response using PREFCOL, then learns matchMedia in a later script.
  // Seed only that preference in this tab's cookie store before the top-level request proceeds.
  async function prepare(details) {
    try {
      const url = new URL(details.url);
      if (details.tabId < 0 || url.protocol !== "https:" ||
          !(url.hostname === "bing.com" || url.hostname.endsWith(".bing.com")) ||
          !/^\/(?:search)?\/?$/i.test(url.pathname)) return {};
      const tab = await browser.tabs.get(details.tabId);
      if (!tab.cookieStoreId) return {};
      const key = {url:details.url, name:"SRCHHPGUSR", storeId:tab.cookieStoreId};
      const previous = await browser.cookies.get(key);
      const fields = (previous?.value || "").split("&").filter(Boolean);
      const value = dark ? "1" : "0";
      if (fields.filter(field => field.startsWith("PREFCOL=")).join("&") === "PREFCOL=" + value) return requestHeaders(details);
      const cookie = {...key, value:preference(previous?.value),
        path:previous?.path || "/",
        secure:previous?.secure ?? true, httpOnly:previous?.httpOnly ?? false,
        sameSite:previous?.sameSite || "lax"};
      if (previous && !previous.session && previous.expirationDate) cookie.expirationDate = previous.expirationDate;
      if (!previous?.hostOnly) cookie.domain = previous?.domain || ".bing.com";
      if (previous?.firstPartyDomain) cookie.firstPartyDomain = previous.firstPartyDomain;
      if (previous?.partitionKey) cookie.partitionKey = previous.partitionKey;
      await browser.cookies.set(cookie);
      return requestHeaders(details); // Gecko may have assembled this request's cookies before the write.
    } catch (_) { /* Cookie restrictions must not prevent navigation. */ }
    return {};
  }
  browser.webRequest.onBeforeSendHeaders.addListener(prepare,
    {urls:["https://bing.com/*","https://*.bing.com/*"], types:["main_frame"]},["blocking","requestHeaders"]);
})();
