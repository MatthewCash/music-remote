import test from 'node:test';
import assert from 'node:assert/strict';
import { spawn, execFileSync } from 'node:child_process';
import { mkdir, writeFile, access } from 'node:fs/promises';
import { createInterface } from 'node:readline';
import { once } from 'node:events';
import net from 'node:net';
import { pairingPayload, pairingQr } from '../build/extension/chromium/pairing.js';

const cache = new URL('../build/test/', import.meta.url);
await mkdir(cache, { recursive: true });
const dependencies = [
  ['json.jar', 'org/json/json/20250517/json-20250517.jar'],
  ['websocket.jar', 'org/java-websocket/Java-WebSocket/1.6.0/Java-WebSocket-1.6.0.jar'],
  ['slf4j.jar', 'org/slf4j/slf4j-api/2.0.13/slf4j-api-2.0.13.jar'],
  ['slf4j-nop.jar', 'org/slf4j/slf4j-nop/2.0.13/slf4j-nop-2.0.13.jar'],
  ['zxing.jar', 'com/google/zxing/core/3.5.3/core-3.5.3.jar'],
];
for (const [name, path] of dependencies) {
  const file = new URL(name, cache);
  try { await access(file); } catch {
    const response = await fetch(`https://repo.maven.apache.org/maven2/${path}`);
    assert.equal(response.ok, true); await writeFile(file, Buffer.from(await response.arrayBuffer()));
  }
}
const classpath = [cache.pathname, ...dependencies.map(([name]) => new URL(name, cache).pathname)].join(':');
execFileSync('javac', ['-cp', classpath, '-d', cache.pathname, 'android/overlay/PhoneBridge.java', 'android/overlay/RemoteSeek.java', 'android/overlay/RemoteSelection.java', 'android/overlay/RemoteTitles.java', 'android/overlay/RemotePairing.java', 'test/BridgeHarness.java', 'test/SeekHarness.java', 'test/SelectionHarness.java', 'test/TitlesHarness.java', 'test/PairingHarness.java']);
const token = 'a'.repeat(64), delay = ms => new Promise(resolve => setTimeout(resolve, ms));
function mailbox() {
  const values = [], readers = [];
  return {
    push(value) {
      const index = readers.findIndex(reader => reader.predicate(value));
      if (index < 0) values.push(value);
      else { const [reader] = readers.splice(index, 1); clearTimeout(reader.timer); reader.resolve(value); }
    },
    next(predicate = () => true) {
      const index = values.findIndex(predicate);
      if (index >= 0) return Promise.resolve(values.splice(index, 1)[0]);
      return new Promise((resolve, reject) => {
        const reader = { predicate, resolve, timer: setTimeout(() => { readers.splice(readers.indexOf(reader), 1); reject(new Error('Message timed out')); }, 6000) };
        readers.push(reader);
      });
    },
  };
}
const snapshot = (sequence = 1, playing = false, position = 45000) => ({
  items: [{ id: '1', videoId: 'abcdefghijk', title: 'Test' }], revision: 'queue-1',
  clock: { generation: 'song-1', sequence, position, duration: 180000, playing, buffering: false, speed: 1, videoId: 'abcdefghijk' },
});
async function hub(t) {
  const probe = net.createServer().listen(0, '127.0.0.1'); await once(probe, 'listening');
  const port = probe.address().port; await new Promise(resolve => probe.close(resolve));
  // Mock only wpctl's subprocess boundary: tests must never change the user's real output.
  const proc = spawn('python3', ['-B', '-c', `import sys; sys.path.insert(0, 'native'); import bridge; bridge.volume=lambda request: {'level': .65, 'muted': False}; bridge.asyncio.run(bridge.Bridge().run())`]);
  let bytes = Buffer.alloc(0), stderr = '';
  const native = mailbox(), sockets = [], commands = [];
  proc.stderr.on('data', data => { stderr += data; });
  proc.stdout.on('data', data => {
    bytes = Buffer.concat([bytes, data]);
    while (bytes.length >= 4 && bytes.length >= 4 + bytes.readUInt32LE(0)) {
      const size = bytes.readUInt32LE(0), value = JSON.parse(bytes.subarray(4, size + 4));
      if (value.type === 'command') commands.push(value.command);
      native.push(value); bytes = bytes.subarray(size + 4);
    }
  });
  const send = value => { const data = Buffer.from(JSON.stringify(value)), header = Buffer.alloc(4); header.writeUInt32LE(data.length); proc.stdin.write(Buffer.concat([header, data])); };
  send({ type: 'configure', port, token, desktop: 'desktop-1' });
  await native.next(value => value.type === 'ready');
  t.after(async () => {
    for (const ws of sockets) ws.close();
    const exited = once(proc, 'exit'); proc.stdin.end(); await exited;
    assert.equal(proc.exitCode, 0, stderr);
  });
  return {
    port, send, native, commands,
    async connect(device = 'phone-1', secret = token) {
      const ws = new WebSocket(`ws://127.0.0.1:${port}/v1/ws`), messages = mailbox(); sockets.push(ws);
      ws.addEventListener('message', event => messages.push(JSON.parse(event.data)));
      await once(ws, 'open'); ws.send(JSON.stringify({ type: 'hello', device, token: secret }));
      return { ws, next: messages.next, send: value => ws.send(JSON.stringify(value)) };
    },
    async phone(device = 'android-1') {
      const java = spawn('java', ['-cp', classpath, 'app.morphe.extension.music.patches.jam.BridgeHarness', `ws://127.0.0.1:${port}`, token, device]);
      const lines = mailbox(); createInterface({ input: java.stdout }).on('line', value => lines.push(value));
      assert.equal(await lines.next(), 'READY');
      t.after(async () => { const exited = once(java, 'exit'); java.stdin.end('{"stop":true}\n'); await exited; });
      const request = async value => { java.stdin.write(JSON.stringify(value) + '\n'); return JSON.parse(await lines.next()); };
      return { request, async online() {
        for (let i = 0; i < 100; i++) { const state = await request({ view: true }); if (state.session.online) return state; await delay(30); }
        throw new Error('Android did not connect');
      } };
    },
  };
}
test('reverse bridge authenticates phones and rejects incorrect tokens without forwarding', async t => {
  const h = await hub(t), bad = await h.connect('bad', 'b'.repeat(64));
  assert.equal((await once(bad.ws, 'close'))[0].code, 1008);
  const good = await h.connect(); assert.equal((await good.next()).protocol, 2);
});
test('two phones receive one clock and namespace identical command IDs with deduplication', async t => {
  const h = await hub(t), a = await h.connect('a'), b = await h.connect('b'); await a.next(); await b.next();
  h.send({ type: 'state', snapshot: snapshot() });
  assert.deepEqual((await a.next(v => v.type === 'state')).snapshot.clock, (await b.next(v => v.type === 'state')).snapshot.clock);
  for (const p of [a, b]) p.send({ type: 'command', command: { id: 'same', op: 'SKIP_NEXT', ttlMs: 8000 } });
  const ca = await h.native.next(v => v.type === 'command'), cb = await h.native.next(v => v.type === 'command');
  assert.notEqual(ca.command.id, cb.command.id);
  for (const c of [ca, cb]) h.send({ type: 'ack', result: { id: c.command.id, ok: true } });
  assert.equal((await a.next(v => v.type === 'ack')).result.id, 'same'); assert.equal((await b.next(v => v.type === 'ack')).result.id, 'same');
  a.send({ type: 'command', command: { id: 'same', op: 'SKIP_NEXT', ttlMs: 8000 } });
  assert.equal((await a.next(v => v.type === 'ack')).result.ok, true);
});
test('actual Android client receives snapshots and command acknowledgements from the Python helper', async t => {
  const h = await hub(t); h.send({ type: 'state', snapshot: snapshot() });
  const phone = await h.phone(); assert.equal((await phone.online()).clock.position, 45000);
  const result = phone.request({ id: 'seek', op: 'SEEK', position: 70000 });
  const command = (await h.native.next(v => v.type === 'command')).command;
  assert.equal(command.position, 70000); assert.notEqual(command.id, 'seek');
  h.send({ type: 'ack', result: { id: command.id, ok: true }, snapshot: snapshot(2, false, 70000) });
  assert.equal((await result).clock.position, 70000);
  const volume = await phone.request({ id: 'volume', op: 'VOLUME', delta: 5 });
  assert.equal(volume.volume.level, .65); assert.equal(volume.clock.sequence, 2);
});
test('TTL expiration reports unknown outcome and late acknowledgement cannot overwrite replay cache', async t => {
  const h = await hub(t), p = await h.connect(); await p.next();
  h.send({ type: 'state', snapshot: snapshot() });
  await p.next(v => v.type === 'state');
  p.send({ type: 'command', command: { id: 'expired', op: 'PLAY', ttlMs: 1 } });
  const command = (await h.native.next(v => v.type === 'command')).command;
  const ack = await p.next(v => v.type === 'ack'); assert.match(ack.result.error, /outcome unknown/);
  h.send({ type: 'ack', result: { id: command.id, ok: true } });
  p.send({ type: 'command', command: { id: 'expired', op: 'PLAY', ttlMs: 8000 } });
  assert.equal((await p.next(v => v.type === 'ack')).result.ok, false);
});
test('player invalidation keeps the phone authenticated, clears stale state, and recovers in place', async t => {
  const h = await hub(t); h.send({ type: 'state', snapshot: snapshot() });
  const phone = await h.phone(), legacy = await h.connect('legacy');
  await phone.online(); await legacy.next(); await legacy.next(v => v.type === 'state');
  h.send({ type: 'state', playerUnavailable: 'choose' });
  for (let i = 0; i < 100; i++) {
    const view = await phone.request({ view: true });
    if (view.session.playerStatus === 'choose') {
      assert.equal(view.session.online, false);
      assert.equal(view.session.bridgeConnected, true);
      assert.equal(view.clock, undefined);
      break;
    }
    assert.ok(i < 99, 'Android did not receive player status');
    await delay(30);
  }
  legacy.send({ type: 'command', command: { id: 'stale', op: 'PLAY', ttlMs: 8000 } });
  assert.match((await legacy.next()).result.error, /not ready/);
  assert.equal(h.commands.length, 0);
  h.send({ type: 'state', snapshot: snapshot(2) });
  assert.equal((await phone.online()).clock.sequence, 2);
  assert.equal((await legacy.next()).type, 'state');
});
test('Android reconnects after replacement but never replays an uncertain command', async t => {
  const h = await hub(t); h.send({ type: 'state', snapshot: snapshot() });
  const phone = await h.phone(); await phone.online();
  const result = phone.request({ id: 'uncertain', op: 'SKIP_NEXT' });
  await h.native.next(v => v.type === 'command');
  const replacement = await h.connect('android-1'); await replacement.next(v => v.type === 'ready');
  assert.match((await result).error, /outcome unknown/);
  await once(replacement.ws, 'close');
  assert.equal((await phone.online()).session.online, true);
  assert.equal(h.commands.length, 1);
});
test('a newly connected Android client freezes an already stale PC sample', async t => {
  const h = await hub(t); h.send({ type: 'state', snapshot: snapshot(1, true), sampleAgeMs: 20000 });
  const phone = await h.phone(); let state;
  for (let i = 0; i < 100; i++) {
    state = await phone.request({ view: true }); if (state.clock) break; await delay(30);
  }
  assert.equal(state.session.online, false); assert.equal(state.clock.playing, false);
});
test('only eight authenticated devices are admitted', async t => {
  const h = await hub(t);
  for (let i = 0; i < 8; i++) { const p = await h.connect(`phone-${i}`); await p.next(v => v.type === 'ready'); }
  const ninth = await h.connect('ninth'); assert.equal((await once(ninth.ws, 'close'))[0].code, 1008);
});
test('binary frames and malformed command IDs are rejected', async t => {
  const h = await hub(t), binary = await h.connect(); await binary.next();
  binary.ws.send(new Uint8Array([1, 2])); assert.equal((await once(binary.ws, 'close'))[0].code, 1003);
  const p = await h.connect(); await p.next();
  p.send({ type: 'command', command: { id: [], op: 'PLAY', ttlMs: 8000 } });
  assert.equal((await once(p.ws, 'close'))[0].code, 1008);
});
test('binary authentication is rejected before parsing credentials', async t => {
  const h = await hub(t), ws = new WebSocket(`ws://127.0.0.1:${h.port}/v1/ws`);
  await once(ws, 'open');
  ws.send(new TextEncoder().encode(JSON.stringify({ type: 'hello', device: 'binary', token })));
  assert.equal((await once(ws, 'close'))[0].code, 1003);
});
test('website Origin cannot open the PC listener', async t => {
  const h = await hub(t);
  const response = await new Promise((resolve, reject) => {
    const socket = net.connect(h.port, '127.0.0.1'); let text = '';
    socket.setTimeout(3000, () => { socket.destroy(); reject(new Error('Origin rejection timed out')); });
    socket.on('error', reject);
    socket.on('connect', () => socket.write('GET /v1/ws HTTP/1.1\r\nHost: localhost\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nOrigin: https://music.youtube.com\r\n\r\n'));
    socket.on('data', data => { text += data; if (text.includes('\r\n\r\n')) { socket.destroy(); resolve(text); } });
  });
  assert.match(response, /403 Forbidden/);
});
test('optimistic seek projection preserves the existing Android clock behavior', () => {
  assert.match(execFileSync('java', ['-cp', classpath, 'app.morphe.extension.music.patches.jam.SeekHarness'], { encoding: 'utf8' }), /PASS/);
});
test('pending song selection immediately projects the selected row and waits for its own acknowledgement', () => {
  assert.match(execFileSync('java', ['-cp', classpath, 'SelectionHarness'], { encoding: 'utf8' }), /PASS/);
});
test('known display titles replace opaque content IDs during remote loading', () => {
  assert.match(execFileSync('java', ['-cp', classpath, 'TitlesHarness'], { encoding: 'utf8' }), /PASS/);
});
test('the real Android decoder reads the extension-generated QR and validates its payload', () => {
  const payload = pairingPayload('ws://192.168.0.10:9863', 9863, token);
  const svg = decodeURIComponent(pairingQr(payload).split(',')[1]);
  const modules = Number(svg.match(/viewBox="0 0 (\d+)/)[1]), scale = 5, side = modules * scale;
  const pixels = Buffer.alloc(side * side, 255), header = Buffer.alloc(4); header.writeInt32BE(side);
  for (const match of svg.matchAll(/M(\d+) (\d+)h1v1h-1z/g)) {
    const x = Number(match[1]) * scale, y = Number(match[2]) * scale;
    for (let row = 0; row < scale; row++) pixels.fill(0, (y + row) * side + x, (y + row) * side + x + scale);
  }
  assert.match(execFileSync('java', ['-cp', classpath, 'app.morphe.extension.music.patches.jam.PairingHarness'], { input: Buffer.concat([header, pixels]), encoding: 'utf8' }), /PASS/);
});
