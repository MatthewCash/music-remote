import test from 'node:test';
import assert from 'node:assert/strict';
import vm from 'node:vm';
import { readFileSync } from 'node:fs';
import { installInactivityGuard } from '../build/extension/chromium/inactivity.js';

function fixture({ early = false } = {}) {
  let state = 1, clicks = 0, observers = 0, timers = 0, prompts = [];
  let data = { playbackPauseDelayMs: 5000, promptDelaySec: '120', lactThresholdMs: 1000 };
  const listeners = new Map();
  const response = () => ({ messages: [{ youThereRenderer: { configData: { youThereData: data } } }] });
  const movie = { getPlayerState: () => state, getPlayerResponse: response };
  const document = {
    documentElement: early ? null : {},
    querySelector: selector => selector === '#movie_player' ? movie : null,
    querySelectorAll: selector => selector === 'ytmusic-you-there-renderer' ? prompts : [],
    addEventListener(name, fn) { const list = listeners.get(name) || []; list.push(fn); listeners.set(name, list); },
  };
  const context = vm.createContext({ window: {}, document, queueMicrotask,
    setInterval() { timers++; },
    MutationObserver: class { observe() { observers++; } },
  });
  // executeScript serializes the function: test with no module closure/helpers.
  const install = () => vm.runInContext(`(${installInactivityGuard.toString()})()`, context);
  const scan = () => context.window.__musicRemoteInactivity.scan();
  return { context, document, install, scan, get data() { return data; },
    replace(value) { data = value; },
    state(value) { state = value; },
    emit(name, event = {}) { for (const listener of listeners.get(name) || []) listener(event); },
    get clicks() { return clicks; }, get observers() { return observers; }, get timers() { return timers; },
    prompt({ visible = true } = {}) {
      const button = { getClientRects: () => visible ? [{}] : [], click() { clicks++; } };
      const prompt = { data: {}, querySelector: () => button, getAttribute: () => null, hasAttribute: () => false };
      prompts.push(prompt); return prompt;
    },
  };
}

test('inactivity config is suppressed without timer overflow, preserves types, and survives updates', () => {
  const app = fixture(); app.install();
  assert.equal(app.data.playbackPauseDelayMs, 2_000_000_000);
  assert.equal(app.data.promptDelaySec, '2000000');
  assert.equal(app.data.lactThresholdMs, 2_000_000_000);
  assert.ok(Number(app.data.promptDelaySec) * 1000 < 2 ** 31 - 1);
  app.data.promptDelaySec = '1';
  assert.equal(app.data.promptDelaySec, '2000000');
  app.replace({ playbackPauseDelayMs: '1000', promptDelaySec: 1 });
  app.emit('yt-navigate-finish');
  assert.equal(app.data.playbackPauseDelayMs, '2000000000');
  assert.equal(app.data.promptDelaySec, 2_000_000);
});

test('only visible inactivity prompts during active playback are confirmed, once per prompt', () => {
  const app = fixture(); app.install(); app.prompt();
  app.emit('yt-popup-opened'); app.scan();
  assert.equal(app.clicks, 1);
  app.prompt({ visible: false }); app.scan();
  assert.equal(app.clicks, 1);
  app.prompt(); app.state(2); app.scan();
  assert.equal(app.clicks, 1, 'desktop/media-key pause must never resume');
  app.state(3); app.scan();
  assert.equal(app.clicks, 2);
});

test('remote pause intent and real user input take priority over overlapping prompts', () => {
  const app = fixture(); app.install(); app.prompt();
  app.context.window.__musicRemoteInactivity.pauseRequested = true;
  app.scan(); assert.equal(app.clicks, 0);
  app.emit('play'); assert.equal(app.clicks, 1);
  app.prompt(); app.emit('keydown', { isTrusted: true }); app.scan();
  assert.equal(app.clicks, 1);
  app.emit('play'); assert.equal(app.clicks, 2);
});

test('frozen/malformed config is left alone; reinjection does not duplicate observers or timers', () => {
  const app = fixture(); app.replace(Object.freeze({ promptDelaySec: 1 }));
  app.install(); app.install();
  assert.equal(app.observers, 1); assert.equal(app.timers, 1);
  app.replace({ promptDelaySec: 'bad', lactThresholdMs: -1 }); app.scan();
  assert.equal(app.data.promptDelaySec, 'bad'); assert.equal(app.data.lactThresholdMs, -1);
});

test('unrelated player messages are untouched and navigation API errors do not break installation', () => {
  const app = fixture();
  const ordinary = { promptDelaySec: 10 };
  const movie = app.document.querySelector('#movie_player');
  movie.getPlayerResponse = () => ({ messages: [{ unrelatedRenderer: { configData: { youThereData: ordinary } } }] });
  app.install(); assert.equal(ordinary.promptDelaySec, 10);
  movie.getPlayerResponse = () => { throw new Error('player rebuilding'); };
  assert.doesNotThrow(app.scan);
  movie.getPlayerResponse = () => ({ messages: {} });
  assert.doesNotThrow(app.scan);
});

test('document-start installation waits for a root and the bundled script is reinjection-safe', () => {
  const app = fixture({ early: true });
  const script = readFileSync('build/extension/chromium/inactivity-main.js', 'utf8');
  vm.runInContext(script, app.context); vm.runInContext(script, app.context);
  assert.equal(app.observers, 0); assert.equal(app.timers, 1);
  app.document.documentElement = {}; app.emit('DOMContentLoaded');
  assert.equal(app.observers, 1);
});
