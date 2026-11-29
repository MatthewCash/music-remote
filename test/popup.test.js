import test from 'node:test';
import assert from 'node:assert/strict';

async function popup(data = {}, { search = '', active = { id: 7, url: 'https://music.youtube.com/' } } = {}) {
  const ids = Object.fromEntries(['config', 'port', 'token', 'status', 'disconnect', 'open-tab', 'pair-address', 'pair-qr', 'pair-status', 'show-qr', 'target', 'auto-fallback'].map(id => [id, {
    value: '', handlers: {}, addEventListener(type, fn) { this.handlers[type] = fn; },
    removeAttribute(name) { delete this[name]; }, hidden: true, add() {}, replaceChildren() {},
  }]));
  const tabs = [], messages = [];
  globalThis.document = { querySelector: id => ids[id.slice(1)], body: { classList: { add() {} } } };
  globalThis.location = { search };
  globalThis.Option = class {};
  globalThis.browser = {
    storage: { onChanged: { addListener() {} }, local: {
      async get() { return structuredClone(data); }, async set(value) { Object.assign(data, value); }, async remove(key) { delete data[key]; },
    } },
    tabs: { async query() { return [active]; }, async get(id) { return { id, url: 'https://music.youtube.com/' }; }, async create(value) { tabs.push(value); } },
    runtime: { getURL: path => `moz-extension://test/${path}`, async sendMessage(value) {
      if (value.type === 'targets') return { tabs: [{ id: 7, label: 'YouTube Music', windowId: 1 }] };
      messages.push(value);
      if (value.type === 'connect') Object.assign(data, { listening: true, port: value.port, bridgeToken: value.bridgeToken });
      if (value.type === 'stop-listening') { data.listening = false; delete data.tabId; }
      return { ok: true };
    } },
  };
  await import(`../build/extension/chromium/popup.js?test=${crypto.randomUUID()}`);
  return { ids, data, tabs, messages, submit: () => ids.config.handlers.submit({ preventDefault() {} }) };
}
test('PC generates one secure shared token without importing old phone credentials', async () => {
  const app = await popup({ peers: [{ token: 'b'.repeat(64) }] });
  assert.match(app.data.bridgeToken, /^[a-f0-9]{64}$/); assert.notEqual(app.data.bridgeToken, 'b'.repeat(64));
  assert.equal(app.ids.port.value, '9863');
});
test('pairing QR is local, uses applied credentials, and disappears on edits or stop', async () => {
  const app = await popup({ listening: true, port: 9863, bridgeToken: 'a'.repeat(64), bridgeAddresses: ['ws://192.168.0.10:9863'] });
  assert.equal(app.ids['pair-address'].value, 'ws://192.168.0.10:9863');
  await app.ids['show-qr'].onclick();
  assert.equal(app.ids['pair-qr'].hidden, false); assert.match(app.ids['pair-qr'].src, /^data:image\/svg\+xml,/);
  app.ids.token.value = 'b'.repeat(64); await app.ids.token.handlers.input();
  assert.equal(app.ids['pair-qr'].hidden, true); assert.equal(app.ids['pair-qr'].src, undefined);
  await app.ids['show-qr'].onclick(); assert.match(app.ids['pair-status'].textContent, /apply the edited/);
  app.ids.token.value = 'a'.repeat(64); await app.ids['show-qr'].onclick();
  await app.ids.disconnect.onclick(); assert.equal(app.ids['pair-qr'].src, undefined);
});
test('pairing QR requires a selected desktop session', async () => {
  const app = await popup(); await app.ids['show-qr'].onclick();
  assert.equal(app.ids['pair-qr'].src, undefined); assert.match(app.ids['pair-status'].textContent, /Start listening/);
});
test('drafts autosave on input and do not restart the listener', async () => {
  const app = await popup(); app.ids.port.value = '12345'; await app.ids.port.handlers.input();
  assert.equal(app.data.bridgeDraft.port, '12345'); assert.equal(app.data.port, undefined);
});
test('settings tab preserves the originating YTM tab and submits PC settings', async () => {
  const app = await popup(); await app.ids['open-tab'].onclick();
  assert.match(app.tabs[0].url, /targetTab=7/);
  await app.submit(); assert.equal(app.data.listening, true); assert.equal(app.data.port, 9863);
  assert.deepEqual(app.messages, [{ type: 'connect', tabId: 7, port: 9863, bridgeToken: app.data.bridgeToken, autoFallback: true }]);
});
test('invalid settings do not start a bridge; stop retains pairing credentials', async () => {
  const app = await popup({ tabId: 7 }); app.ids.port.value = '1'; await app.submit();
  assert.equal(app.messages.length, 0); assert.match(app.ids.status.textContent, /Port must/);
  const token = app.data.bridgeToken; await app.ids.disconnect.onclick();
  assert.equal(app.data.tabId, undefined); assert.equal(app.data.bridgeToken, token);
});
