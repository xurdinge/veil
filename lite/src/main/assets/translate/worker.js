// Only the dedicated local WebView creates this worker. No network access.
let engine, service, models;
const config = [
  'beam-size: 1', 'normalize: 1.0', 'word-penalty: 0', 'max-length-break: 128',
  'mini-batch-words: 1024', 'workspace: 64', 'max-length-factor: 2.0',
  'skip-cost: true', 'cpu-threads: 0', 'quiet: true', 'quiet-translation: true',
  'gemm-precision: int8shiftAlphaAll', 'alignment: soft'
].join('\n') + '\n';

function model({from, to, files}) {
  function load(name) {
    const file = files[name];
    const memory = new engine.AlignedMemory(file.raw, name === 'model' ? 256 : 64);
    fzstd.decompress(new Uint8Array(file.data), memory.getByteArrayView());
    file.data = null;
    return memory;
  }
  const vocab = new engine.AlignedMemoryList();
  for (const key of files.vocab ? ['vocab'] : ['srcvocab','trgvocab']) vocab.push_back(load(key));
  return new engine.TranslationModel(from,to,config,load('model'),load('lex'),vocab,null);
}

async function prepare({wasm, routes}) {
  const wasmBinary = fzstd.decompress(new Uint8Array(wasm),new Uint8Array(4960506));
  await new Promise((resolve,reject) => {
    engine = loadBergamot({ INITIAL_MEMORY:41943040, wasmBinary, print:()=>{}, printErr:()=>{},
      onRuntimeInitialized:resolve, onAbort:reject });
  });
  models = routes.map(model);
  service = new engine.BlockingService({cacheSize:0});
}

function translate(texts) {
  const messages = new engine.VectorString(), options = new engine.VectorResponseOptions();
  let responses;
  try {
    for (const text of texts) {
      messages.push_back(text);
      options.push_back({qualityScores:false,alignment:true,html:false});
    }
    responses = models.length === 1 ? service.translate(models[0],messages,options)
      : service.translateViaPivoting(models[0],models[1],messages,options);
    return texts.map((_,i) => {
      const result = responses.get(i);
      try { return result.getTranslatedText(); } finally { result.delete(); }
    });
  } finally {
    responses?.delete();
    options.delete();
    messages.delete();
  }
}

self.onmessage = async ({data}) => {
  try {
    if (data.routes) { await prepare(data); postMessage({ok:true}); }
    else postMessage({ok:true,texts:translate(data.texts)});
  } catch (_) { postMessage({ok:false}); }
};
