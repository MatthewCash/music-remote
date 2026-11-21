import { pageAdapter } from './adapter.js';
import { installInactivityGuard } from './inactivity.js';
import { NativeBridge } from './native-bridge.js';
import type { Command, Snapshot } from './types.js';

const api = globalThis.browser ?? globalThis.chrome;
let bridge: NativeBridge, config: any = {}, configKey = '', lastStatus = '', latest: Snapshot;
let sampling = false, sampleAgain = false, commandLane = Promise.resolve();
let queued = 0;

async function status(error?: string) {
  const text = error ? `Desktop error: ${error}` : `PC bridge ${bridge?.ready ? `listening on port ${config.port}` : 'starting'}; ${bridge?.phones || 0} phones connected.${latest?.queuePending ? ' Desktop queue loading; current track remains synced.' : ''}${latest?.queueWarning ? ` ${latest.queueWarning}` : ''}`;
  if (text === lastStatus) return;
  lastStatus = text;
  await api.storage.local.set({ status: text });
  await api.action.setBadgeText({ text: error || !bridge?.ready ? '!' : String(bridge.phones) });
}

async function configure() {
  const value = await api.storage.local.get(['tabId', 'desktop', 'port', 'bridgeToken']);
  const key = JSON.stringify(value);
  if (key === configKey) return;
  bridge?.dispose(); bridge = undefined; latest = undefined; config = value; configKey = key;
  if (!Number.isInteger(config.tabId) || !Number.isInteger(config.port) || config.port < 1024 || config.port > 65535 || !config.desktop || !/^[a-f0-9]{64}$/.test(config.bridgeToken || '')) return;
  const current = bridge = new NativeBridge(api, { port: config.port, token: config.bridgeToken, desktop: config.desktop }, {
    ready() { sample().catch(error => status(error.message)); },
    status(error) { if (bridge === current) status(error); },
    command(command) {
      if (queued >= 64 || command.op === 'VOLUME') {
        current.state(undefined, { id: command.id, ok: false, error: 'Bridge routing error or command queue full; not executed' });
        return;
      }
      queued++;
      commandLane = commandLane.catch(() => {}).then(async () => {
        try {
        if (bridge !== current || !current.ready) return;
        let result, snapshot;
        try {
          if (Date.now() >= command.expiresAt) throw new Error('Command expired');
          const value = await callPage([command]);
          snapshot = value.snapshot; result = value.results.find((value: { id: string }) => value.id === command.id);
          if (!result) throw new Error('Desktop adapter did not acknowledge command');
        } catch (error) { result = { id: command.id, ok: false, error: `${error.message}; outcome unknown. Do not replay.` }; }
        if (snapshot) latest = snapshot;
        if (bridge === current) current.state(snapshot, result);
        } finally { queued--; }
      });
    },
  });
  current.start().catch(error => status(error.message));
}

async function callPage(commands: Command[]) {
  let timer: ReturnType<typeof setTimeout>;
  let values: any;
  try {
    values = await Promise.race([
      api.scripting.executeScript({ target: { tabId: config.tabId }, world: 'MAIN', func: pageAdapter, args: [commands] }),
      new Promise((_, reject) => { timer = setTimeout(() => reject(new Error('Desktop adapter timed out')), 7000); }),
    ]);
  } finally { clearTimeout(timer); }
  const [value] = values;
  if (!value?.result || value.result.error) throw new Error(value?.result?.error || 'YouTube Music adapter unavailable');
  return value.result;
}
async function sample() {
  if (sampling) { sampleAgain = true; return; }
  sampling = true;
  try {
    do {
      sampleAgain = false;
      if (!bridge?.ready) return;
      const current = bridge, value = await callPage([]);
      if (bridge !== current) return;
      latest = value.snapshot; current.state(latest);
    } while (sampleAgain);
    await status();
  } finally { sampling = false; }
}

api.runtime.onMessage.addListener((message: any, sender: any) => {
  if (message.type === 'connect') return (async () => {
    try {
      await configure();
      if (message.tabId !== config.tabId || !bridge) throw new Error('Save a PC port/token and select a YouTube Music tab first');
      await api.scripting.executeScript({ target: { tabId: config.tabId }, world: 'MAIN', func: installInactivityGuard });
      await api.scripting.executeScript({ target: { tabId: config.tabId }, files: ['heartbeat.js'] });
      await bridge.start(); await sample(); return { ok: true };
    } catch (error) { await status(error.message); return { ok: false, error: error.message }; }
  })();
  if ((message.type === 'tick' || message.type === 'state-changed') && sender.tab) {
    (async () => { await configure(); if (sender.tab.id === config.tabId) await sample(); })().catch(error => status(error.message));
  }
});
api.storage.onChanged?.addListener((changes: any, area: string) => {
  if (area === 'local' && ['tabId', 'desktop', 'port', 'bridgeToken'].some(key => key in changes)) configure().catch(error => status(error.message));
});
api.tabs.onRemoved?.addListener((tabId: number) => {
  if (tabId === config.tabId) { bridge?.dispose(); bridge = undefined; status('YouTube Music tab was closed'); }
});
