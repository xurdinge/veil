const reply = value => result.postMessage(JSON.stringify(value));
const scripts = document.getElementById('engine').textContent;
const url = URL.createObjectURL(new Blob([scripts],{type:'text/javascript'}));
const worker = new Worker(url);
URL.revokeObjectURL(url);
worker.onmessage = ({data}) => reply(data);
worker.onerror = () => reply({ok:false});
const buffers = [];
let offset = 0;
function append(data) {
  const target = buffers[buffers.length-1];
  target.set(data,offset);
  offset += data.length;
  reply({ok:true});
}
window.onmessage = e => append(new Uint8Array(e.data));
function allocate(bytes) {
  offset = 0;
  buffers.push(new Uint8Array(bytes));
  reply({ok:true});
}
function initialize(routes) {
  const transfer = buffers.map(b=>b.buffer);
  for (const route of routes) for (const part of Object.values(route.files)) part.data = transfer[part.index];
  worker.postMessage({routes,wasm:transfer[0]},transfer);
  buffers.length = 0;
}
reply({ok:true});
