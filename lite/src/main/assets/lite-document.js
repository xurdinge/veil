(() => {
  'use strict';
  const link = window.__VEIL_NAME__;
  if (!link || !/^https?:$/.test(location.protocol)) return;
  const transmit = link.postMessage.bind(link);
  const stringify = JSON.stringify.bind(JSON);
  const parse = JSON.parse.bind(JSON);
  const ports = new Map();
  const send = (channel, value) => transmit('__VEIL_NONCE__' + stringify({channel, value}));
  const observe = value => send('observe', {...value,page:location.href});
  const callbacks = () => {
    const listeners = new Set();
    return {addListener: f => listeners.add(f), removeListener: f => listeners.delete(f),
      emit: x => listeners.forEach(f => f(x))};
  };
  function connectNative(name) {
    const port = {onMessage:callbacks(),onDisconnect:callbacks(),
      postMessage: x => send(name,x), disconnect: () => ports.delete(name)};
    ports.set(name,port);
    send('open',{name});
    return port;
  }
  let enabled = false, depth = 0;
  const browser = {runtime:{connectNative,connect({name}) {
    const onMessage = callbacks();
    return {onMessage, disconnect() {}, postMessage(data) {
      if (name === 'veilIdentityPage') {
        if (data.token) onMessage.emit({ack:data.token});
      } else if (name === 'veilSniffPage') {
        if (data.type === 'config') {
          enabled = data.enabled;
          depth = data.depth;
          media.configure();
        } else if (enabled) media.content(data);
      }
    }};
  }}};
  const exportFunction = f => f, cloneInto = x => x;
  link.onmessage = ({data}) => {
    const {channel,value} = parse(data);
    if (channel === 'css') {
      const hide = () => {
        const style = document.createElement('style');
        style.textContent = value;
        (document.head || document.documentElement).appendChild(style);
      };
      if (document.documentElement) hide();
      else document.addEventListener('DOMContentLoaded',hide,{once:true});
    } else ports.get(channel)?.onMessage.emit(value);
  };
  send('start',{});
  window.addEventListener('pagehide',event => { if (!event.persisted) send('end',{}); });
  document.addEventListener("DOMContentLoaded", () => {
    const seen = new Set();
    let pending = new Set(), job;
    function collect(root) {
      if (seen.size >= 10000 || root.nodeType !== 1) return;
      function token(t) { if (t.length <= 128 && !seen.has(t)) { seen.add(t); pending.add(t); } }
      function scan(el) {
        if (el.id) token("#"+el.id);
        for (const c of el.classList) token("."+c);
      }
      scan(root);
      for (const el of root.querySelectorAll("[class],[id]")) { scan(el); if (seen.size >= 10000) break; }
      if (pending.size && !job) job = setTimeout(() => {
        const tokens = [...pending]; pending.clear(); job = null;
        for (let i=0; i<tokens.length; i+=500) send("selectors",{tokens:tokens.slice(i,i+500)});
      },35);
    }
    collect(document.documentElement);
    new MutationObserver(changes => {
      for (const change of changes) {
        if (change.type === "attributes") collect(change.target);
        else for (const n of change.addedNodes) collect(n);
      }
    }).observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:["class","id"]});
  },{once:true});
  /* MEDIA_TOOLS */
  /* CONTENT_TOOLS */
})();
