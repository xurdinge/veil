/* Fall back to Bing's own next-page URL when mobile infinite scrolling stops making progress. */
(() => {
  if (window !== window.top || !/(^|\.)bing\.com$/i.test(location.hostname) || location.pathname !== "/search") return;
  let timer,host,lastResults = "";
  const signature = () => {
    const results = document.querySelectorAll("#b_results > .b_algo");
    return results.length+":"+(results[results.length-1]?.querySelector("h2 a")?.href || "");
  };
  function nextPage() {
    const current = new URL(location.href),first = Number(current.searchParams.get("first") || 1);
    const choices = [];
    for (const link of document.querySelectorAll("a[href*='first=']")) {
      try {
        const url = new URL(link.href,location.href),index = Number(url.searchParams.get("first"));
        if (url.origin !== current.origin || url.pathname !== "/search" || url.searchParams.get("q") !== current.searchParams.get("q") ||
            !Number.isSafeInteger(index) || index <= first || url.searchParams.has("format")) continue;
        const label = link.getAttribute("aria-label") || link.title || link.textContent.trim();
        if (label) choices.push({link,url,index,label});
      } catch (_) { }
    }
    return choices.sort((a,b) => a.index-b.index)[0];
  }
  function offer() {
    const current = signature();
    if (host && current !== lastResults) { host.remove(); host = null; }
    if (host || !document.body || !document.querySelector("#b_results")) return;
    const bottom = Math.max(document.documentElement.scrollHeight,document.body.scrollHeight);
    if (scrollY+innerHeight < bottom-120) return;
    const next = nextPage(); if (!next) return;
    const rect = next.link.getBoundingClientRect();
    if (rect.width >= 48 && rect.height >= 24 && rect.top >= 0 && rect.bottom <= innerHeight) return;
    host = document.createElement("div"); lastResults = current;
    host.style.cssText = "display:block;max-width:680px;margin:24px auto 64px;padding:0 16px;text-align:center";
    const root = host.attachShadow({mode:"closed"});
    const link = document.createElement("a"); link.href = next.url.href; link.textContent = next.label;
    const unit = Math.max(.25,Math.min(8,1/(visualViewport?.scale || 1)));
    link.style.cssText = `display:flex;align-items:center;justify-content:center;min-height:${48*unit}px;padding:${8*unit}px ${24*unit}px;border:1px solid currentColor;border-radius:${12*unit}px;color:inherit;background:transparent;font:inherit;font-size:${16*unit}px;text-decoration:none;box-sizing:border-box`;
    link.addEventListener("click",event => {
      if (event.button !== 0 || event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) return;
      event.preventDefault(); event.stopPropagation(); location.assign(next.url.href);
    });
    root.appendChild(link); document.body.appendChild(host);
  }
  function schedule() { clearTimeout(timer); timer = setTimeout(offer,1800); }
  window.addEventListener("scroll",schedule,{passive:true});
  const observer = new MutationObserver(records => {
    if (records.every(record => [...record.addedNodes,...record.removedNodes].every(node => node === host))) return;
    schedule();
  });
  observer.observe(document.documentElement,{childList:true,subtree:true});
  window.addEventListener("pagehide",() => { clearTimeout(timer); observer.disconnect(); host?.remove(); },{once:true});
  schedule();
})();
