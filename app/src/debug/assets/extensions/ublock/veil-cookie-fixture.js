// Debug-build regression fixture. Never included in release APKs.
(async () => {
  const query = new URL(location.href).searchParams;
  const key = 'veil-cookie-policy-fixture';
  if (query.get('op') === 'set') await browser.storage.local.set({[key]:query.get('value')});
  if (query.get('op') === 'remove') await browser.storage.local.remove(key);
  const values = await browser.storage.local.get([key,'selectedFilterLists']);
  document.title = 'COOKIE_EXTENSION:' + JSON.stringify({
    sentinel:values[key] || '', filters:values.selectedFilterLists?.length ?? -1
  });
})().catch(e => { document.title = 'COOKIE_EXTENSION:' + JSON.stringify({error:String(e)}); });
