import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import vm from 'node:vm';
import { NativeBridge } from '../build/extension/chromium/native-bridge.js';

const flush = () => new Promise(resolve => setImmediate(resolve));
const event = () => ({ listeners: [], addListener(fn) { this.listeners.push(fn); }, fire(value) { for (const fn of this.listeners) fn(value); } });
class Port {
  onMessage = event(); onDisconnect = event(); sent = [];
  postMessage(value) {
    this.sent.push(value);
    if (value.type === 'configure') queueMicrotask(() => { this.onMessage.fire({ type: 'ready' }); this.onMessage.fire({ type: 'status', phones: 2 }); });
  }
  disconnect() { this.onDisconnect.fire(); }
}
async function background(t, { adapterError, legacy = false, adapter } = {}) {
  let listener;
  const ports = [], scripts = [];
  const data = { desktop: 'test-desktop', port: 9863, bridgeToken: 'a'.repeat(64), ...(legacy ? { tabId: 7 } : {}) };
  const session = {}, markers = new Map(), created = event(), removed = event(), updated = event();
  const tab = id => ({ id, url: 'https://music.youtube.com/', cookieStoreId: 'firefox-default' });
  const tabs = new Map([[7, tab(7)]]);
  let sequence = 0;
  const storage = values => ({
    async get() { return structuredClone(values); },
    async set(value) { Object.assign(values, value); },
    async remove(keys) { for (const key of [keys].flat()) delete values[key]; },
  });
  globalThis.browser = {
    runtime: { onMessage: { addListener(fn) { listener = fn; } }, connectNative(host) {
      assert.equal(host, 'music_remote_bridge'); const port = new Port(); ports.push(port); return port;
    } },
    storage: { onChanged: event(), local: storage(data), session: storage(session) },
    tabs: { onRemoved: removed, onCreated: created, onUpdated: updated,
      async get(id) { if (!tabs.has(id)) throw Error('Tab not found'); return tabs.get(id); },
      async query() { return [...tabs.values()]; } },
    sessions: { async setTabValue(id, _, value) { markers.set(id, value); }, async getTabValue(id) { return markers.get(id); } },
    action: { async setBadgeText() {} },
    scripting: { async executeScript(options) {
      scripts.push(options);
      if (options.files || options.func?.name === 'installInactivityGuard') return [{}];
      if (adapter) await adapter(options);
      return [{ result: adapterError ? { error: adapterError } : { snapshot: { clock: { sampledAt: Date.now(), generation: `page-${options.target.tabId}`, sequence: ++sequence } }, results: options.args[0].map(command => ({ id: command.id, ok: true })) } }];
    } },
  };
  await import(`../build/extension/chromium/background.js?test=${crypto.randomUUID()}`);
  const stop = () => listener({ type: 'stop-listening' }, {});
  const connect = (id = 7, autoFallback = false) => listener({ type: 'connect', tabId: id, port: 9863, bridgeToken: data.bridgeToken, autoFallback }, {});
  t.after(stop);
  await flush();
  return { data, scripts, ports, tabs, tab, markers, session, connect, stop, created, removed, updated,
    tick: id => listener({ type: 'tick' }, { frameId: 0, tab: tabs.get(id) }) };
}
test('Connect initializes the YTM tab and sends snapshots to the Firefox-owned native bridge', async t => {
  const app = await background(t); assert.equal((await app.connect()).ok, true); await flush();
  assert.ok(app.scripts.some(value => value.files?.includes('heartbeat.js')));
  assert.ok(app.scripts.some(value => value.func?.name === 'installInactivityGuard'));
  assert.equal(app.ports[0].sent[0].type, 'configure');
  assert.ok(app.ports[0].sent.some(value => value.type === 'state'));
  assert.match(app.data.status, /2 phones connected/);
});
test('forwarded phone commands return their wire ID and never expose pairing data to the page', async t => {
  const app = await background(t); await app.connect(); await flush();
  app.ports[0].onMessage.fire({ type: 'command', command: { id: 'wire-id', op: 'SEEK', ttlMs: 8000 } }); await flush();
  const ack = app.ports[0].sent.find(value => value.type === 'ack');
  assert.equal(ack.result.id, 'wire-id'); assert.equal(ack.result.ok, true);
  assert.ok(!JSON.stringify(app.scripts).includes(app.data.bridgeToken));
});
test('adapter errors remain visible', async t => {
  const app = await background(t, { adapterError: 'Open a song first' });
  assert.equal((await app.connect()).ok, true); await flush();
  app.ports[0].onMessage.fire({ type: 'status', phones: 3 }); await flush();
  assert.match(app.data.status, /3 phones connected.*Open a song/);
});
test('upgrade ignores a legacy ID and adopts the sole current YouTube Music tab', async t => {
  t.mock.timers.enable({ apis: ['Date', 'setTimeout'] });
  const app = await background(t, { legacy: true });
  app.tabs.set(7, { id: 7, url: 'about:home' });
  app.tabs.set(12, app.tab(12));
  app.created.fire(app.tab(12));
  await flush();
  assert.equal(app.scripts.length, 0);
  t.mock.timers.tick(3000);
  await flush();
  assert.equal(app.data.target.key, app.markers.get(12));
  assert.equal(app.data.bridgeToken, 'a'.repeat(64));
  assert.equal(app.ports[0].sent.filter(v => v.snapshot).at(-1).snapshot.clock.generation, 'page-12');
});
test('upgrade never guesses when multiple eligible tabs exist', async t => {
  const app = await background(t, { legacy: true });
  app.tabs.set(12, app.tab(12));
  app.created.fire(app.tab(12));
  await flush();
  assert.equal(app.data.listening, true);
  assert.equal(app.data.tabId, undefined);
  assert.equal(app.ports.length, 1);
  assert.equal(app.scripts.length, 0);
  assert.match(app.data.status, /Choose a YouTube Music tab/);
});
test('restored marker rebinds a new tab ID without restarting the bridge', async t => {
  const app = await background(t); await app.connect(); await flush();
  app.tabs.delete(7); app.removed.fire(7);
  app.tabs.set(7, { id: 7, url: 'about:home' });
  app.tabs.set(12, app.tab(12)); app.markers.set(12, app.markers.get(7));
  app.created.fire(app.tab(12)); app.tick(12);
  await flush();
  assert.equal(app.ports.length, 1);
  assert.equal(app.ports[0].sent.filter(v => v.snapshot).at(-1).snapshot.clock.generation, 'page-12');
  assert.ok(app.ports[0].sent.some(v => v.playerUnavailable === 'missing'));
});
test('duplicate restored markers require a choice, and stop never resumes from a heartbeat', async t => {
  const app = await background(t); await app.connect(); await flush();
  for (const id of [12, 13]) { app.tabs.set(id, app.tab(id)); app.markers.set(id, app.markers.get(7)); }
  app.tabs.delete(7); app.removed.fire(7); await flush();
  assert.match(app.data.status, /Choose a YouTube Music tab/);
  const count = app.scripts.length;
  await app.stop(); app.tick(12); await flush();
  assert.equal(app.data.listening, false);
  assert.equal(app.scripts.length, count);
  assert.equal(app.data.bridgeToken, 'a'.repeat(64));
});
test('a discarded marked tab waits for activation without switching to another player', async t => {
  const app = await background(t); await app.connect(7, true); await flush();
  const discarded = { ...app.tab(12), discarded: true };
  app.tabs.set(12, discarded);
  app.markers.set(12, app.markers.get(7));
  app.tabs.set(13, app.tab(13));
  app.tabs.delete(7);
  app.removed.fire(7);
  await flush();
  assert.match(app.data.status, /Waiting for YouTube Music to load/);
  assert.equal(app.ports[0].sent.filter(v => v.snapshot).at(-1).snapshot.clock.generation, 'page-7');
  app.tabs.set(12, app.tab(12)); app.tick(12); await flush();
  assert.equal(app.ports[0].sent.filter(v => v.snapshot).at(-1).snapshot.clock.generation, 'page-12');
});
test('sole-tab fallback is opt-in and cannot cross containers', async () => {
  const { resolveTarget } = await import('../build/extension/firefox/target-tab.js');
  const tab = { id: 7, url: 'https://music.youtube.com/', cookieStoreId: 'firefox-container-1' };
  const api = { tabs: { query: async () => [tab] }, sessions: { async getTabValue() {}, async setTabValue() {} } };
  const saved = { key: 'old', container: 'firefox-default', autoFallback: true };
  assert.equal((await resolveTarget(api, saved, undefined, true)).reason, 'choose');
  saved.container = tab.cookieStoreId;
  assert.equal((await resolveTarget(api, saved, undefined, false)).reason, 'choose');
  assert.equal((await resolveTarget(api, { ...saved, autoFallback: false }, undefined, true)).reason, 'choose');
  assert.equal((await resolveTarget(api, saved, undefined, true)).tab.id, 7);
});
test('late command cannot publish stale state after the target closes', async t => {
  let release;
  const deferred = new Promise(resolve => { release = resolve; });
  const app = await background(t, { adapter: async options => { if (options.args[0].length) await deferred; } });
  await app.connect(); await flush();
  const port = app.ports[0];
  port.onMessage.fire({ type: 'command', command: { id: 'late', op: 'SEEK', ttlMs: 8000 } });
  await flush();
  app.tabs.delete(7); app.removed.fire(7); await flush();
  release(); await flush();
  const ack = port.sent.find(value => value.type === 'ack');
  assert.match(ack.result.error, /outcome unknown/);
  assert.equal(ack.snapshot, undefined);
});
test('native startup exceptions reject instead of leaving Connect pending', async () => {
  const bridge = new NativeBridge({ runtime: { connectNative() { throw new Error('Host missing'); } } }, {}, { status() {}, ready() {}, command() {} });
  await assert.rejects(bridge.start(), /Host missing/); bridge.dispose();
});
test('stopping the native bridge disconnects its port and ignores late messages', async () => {
  const port = new Port(); let commands = 0;
  const bridge = new NativeBridge({ runtime: { connectNative: () => port } }, {}, { status() {}, ready() {}, command() { commands++; } });
  await bridge.start(); bridge.dispose(); port.onMessage.fire({ type: 'command', command: {} });
  assert.equal(commands, 0); assert.equal(bridge.ready, false);
});
test('reinjecting the content bridge does not duplicate timers', async () => {
  let timers = 0;
  const context = vm.createContext({ browser: { runtime: { sendMessage: () => Promise.resolve() } }, window: { addEventListener() {} }, setInterval() { timers++; }, setTimeout() {} });
  const code = await readFile(new URL('../build/extension/chromium/heartbeat.js', import.meta.url), 'utf8');
  vm.runInContext(code, context); vm.runInContext(code, context); assert.equal(timers, 1);
});
