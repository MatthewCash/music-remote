/** Metadata-only test against the isolated phone app. Run under nix shell nixpkgs#android-tools. */
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { readFile, writeFile } from 'node:fs/promises';
import { once } from 'node:events';
import assert from 'node:assert/strict';

const exec = promisify(execFile), serial = process.argv[2] || 'R5CT32F0TSZ';
const adb = (...args) => exec('adb', ['-s', serial, ...args], { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 });
const delay = ms => new Promise(resolve => setTimeout(resolve, ms));
const token = (await readFile('build/device-test-token', 'utf8')).trim();
const ws = new WebSocket('ws://192.168.0.45:9863/v1/ws');
const generation = `smoke-${crypto.randomUUID()}`, events = [], errors = [];
let sequence = 0, revision = 1, current = 0, playing = false, position = 45000, at = performance.now(), pendingQueue = false;
const tracks = [
  { id: '1', videoId: 'dQw4w9WgXcQ', title: 'WebSocket sync test', artist: 'Metadata fixture', thumbnail: '' },
  { id: '2', videoId: 'abcdefghijk', title: 'Second WebSocket test track', artist: 'Metadata fixture', thumbnail: '' },
  { id: '3', videoId: 'newtrack123', title: 'Fresh queue after song change', artist: 'Metadata fixture', thumbnail: '' },
];
function clockPosition() { return position + (playing ? performance.now() - at : 0); }
function snapshot() {
  const items = pendingQueue ? [{ ...tracks[1], current: true }] : (current === 0 ? tracks.slice(0, 2) : tracks.slice(1)).map(row => ({ ...row, current: row.id === tracks[current].id }));
  return { revision: `${generation}:${revision}`, queuePending: pendingQueue, items, autoplay: [], clock: {
    generation, sequence: ++sequence, videoId: tracks[current].videoId, position: Math.round(clockPosition()),
    duration: 180000, playing, speed: 1, playbackControl: true, sampledAt: Date.now(),
  } };
}
function send(type, extra = {}) { if (ws.readyState === 1) ws.send(JSON.stringify({ type, ...extra })); }
function ack(command) { send('ack', { result: { id: command.id, ok: true }, snapshot: snapshot(), sampleAgeMs: 0 }); }
const ready = new Promise((resolve, reject) => {
  ws.addEventListener('message', event => {
    const message = JSON.parse(event.data);
    if (message.type === 'error') { errors.push(message.error); console.error('Phone rejected fixture:', message.error); }
    if (message.type === 'ready') { resolve(); return; }
    if (message.type === 'command') {
      const command = message.command; events.push(command);
      if (command.op === 'SEEK') {
        // Keep pushing the old desktop clock for 3 seconds. The phone must not snap back during this delay.
        setTimeout(() => { position = command.position; at = performance.now(); ack(command); }, 3000);
        return;
      }
      if (command.op === 'PLAY' && command.playing !== undefined) {
        position = clockPosition(); at = performance.now(); playing = command.playing;
      } else if (command.op === 'PLAY' && command.videoId === tracks[1].videoId) {
        current = 1; position = 0; at = performance.now(); pendingQueue = true; revision++;
        setTimeout(() => { pendingQueue = false; revision++; send('state', { snapshot: snapshot() }); }, 900);
      }
      ack(command);
    }
  });
  ws.addEventListener('close', event => reject(new Error(`Phone closed ${event.code}: ${event.reason}`)));
});
await once(ws, 'open'); send('hello', { token, desktop: 'device-ws-smoke' }); await ready;
const timer = setInterval(() => send('state', { snapshot: snapshot(), sampleAgeMs: 0 }), 100);
send('state', { snapshot: snapshot() });

async function ui() {
  await adb('shell', 'uiautomator', 'dump', '/data/local/tmp/music-remote-ws-ui.xml');
  const { stdout } = await adb('exec-out', 'cat', '/data/local/tmp/music-remote-ws-ui.xml');
  await writeFile('build/device-ws-ui.xml', stdout);
  return [...stdout.matchAll(/<node\b([^>]+)>/g)].map(match => Object.fromEntries([...match[1].matchAll(/([\w-]+)="([^"]*)"/g)].map(pair => [pair[1], pair[2].replaceAll('&amp;', '&').replaceAll('&quot;', '"')])));
}
const bounds = node => node.bounds.match(/\d+/g).map(Number);
async function tap(node) { const [l,t,r,b] = bounds(node); await adb('shell', 'input', 'tap', String((l+r)>>1), String((t+b)>>1)); }
async function waitFor(predicate, description) {
  for (let i = 0; i < 50; i++) { if (predicate()) return; await delay(100); }
  throw new Error(description);
}
try {
  await delay(500);
  let nodes = await ui();
  const collapse = nodes.find(n => n['resource-id']?.endsWith('/player_collapse_button'));
  if (collapse) { await tap(collapse); nodes = await ui(); }
  assert.ok(nodes.some(n => n.text === tracks[0].title), 'initial native title must mirror WebSocket state');
  await tap(nodes.find(n => n['resource-id']?.endsWith('/mini_player_play_pause_replay_button')));
  await waitFor(() => events.some(c => c.op === 'PLAY' && c.playing === true), 'play command was not pushed');
  await tap(nodes.find(n => n.text === tracks[0].title));
  nodes = await ui();
  const bar = nodes.find(n => n['resource-id']?.endsWith('/time_bar'));
  const [l,t,r,b] = bounds(bar), y = (t+b)>>1;
  await adb('shell', 'input', 'swipe', String(l + (r-l)/4), String(y), String(l + (r-l)/2), String(y), '400');
  await waitFor(() => events.some(c => c.op === 'SEEK'), 'seek command was not pushed');
  nodes = await ui();
  const seeking = nodes.find(n => n['resource-id']?.endsWith('/time_bar'));
  assert.match(seeking['content-desc'], /1 minute/, 'seek display must remain near requested 1:30, never old 0:45');
  console.log('PASS: WebSocket play/seek push and stable optimistic seek during delayed acknowledgement');
  await delay(1000);
  const queue = nodes.find(n => n['content-desc'] === 'Your Queue');
  const [ql,qt,qr,qb] = bounds(queue), x = (ql+qr)>>1;
  await adb('shell', 'input', 'swipe', String(x), String((qt+qb)>>1), String(x), '600', '500');
  nodes = await ui();
  for (let attempt = 0; attempt < 3 && !nodes.some(n => n.text === tracks[1].title); attempt++) {
    const handle = nodes.find(n => n['content-desc'] === 'Your Queue') || nodes.find(n => n['resource-id']?.endsWith('/bottom_sheet_drag_handle'));
    if (!handle) break;
    const [hl,ht,hr,hb] = bounds(handle), hx = (hl+hr)>>1;
    await adb('shell', 'input', 'swipe', String(hx), String((ht+hb)>>1), String(hx), '450', '600');
    await delay(500); nodes = await ui();
  }
  const row = nodes.find(n => n.text === tracks[1].title);
  assert.ok(row, 'initial queue must open and show the remote second track');
  await tap(row);
  await waitFor(() => events.some(c => c.op === 'PLAY' && c.videoId === tracks[1].videoId), 'queue selection did not push');
  await delay(1500);
  nodes = await ui();
  assert.ok(nodes.some(n => n.text === tracks[1].title), 'native title should follow the newly selected remote song');
  assert.ok(nodes.some(n => n.text === tracks[2].title), 'replacement queue should render without spinning');
  console.log('PASS: native queue recovers through a pending/replacement queue after selecting a new song');
} finally {
  clearInterval(timer); ws.close();
  await writeFile('build/device-ws-results.json', JSON.stringify({ events, errors }, null, 2));
}
