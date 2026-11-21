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
async function background(t, { adapterError } = {}) {
  let listener, removed, changed;
  const ports = [], scripts = [];
  const data = { tabId: 7, desktop: 'test-desktop', port: 9863, bridgeToken: 'a'.repeat(64) };
  globalThis.browser = {
    runtime: { onMessage: { addListener(fn) { listener = fn; } }, connectNative(host) {
      assert.equal(host, 'music_remote_bridge'); const port = new Port(); ports.push(port); return port;
    } },
    storage: { onChanged: { addListener(fn) { changed = fn; } }, local: { async get() { return structuredClone(data); }, async set(value) { Object.assign(data, value); } } },
    tabs: { onRemoved: { addListener(fn) { removed = fn; } } }, action: { async setBadgeText() {} },
    scripting: { async executeScript(options) {
      scripts.push(options);
      if (options.files || options.func?.name === 'installInactivityGuard') return [{}];
      return [{ result: adapterError ? { error: adapterError } : { snapshot: { clock: { sampledAt: Date.now() } }, results: options.args[0].map(command => ({ id: command.id, ok: true })) } }];
    } },
  };
  await import(`../build/extension/chromium/background.js?test=${crypto.randomUUID()}`);
  t.after(() => removed(7));
  return { data, scripts, ports, connect: () => listener({ type: 'connect', tabId: 7 }, {}), changed };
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
  assert.equal((await app.connect()).ok, false); await flush(); assert.match(app.data.status, /Open a song first/);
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
