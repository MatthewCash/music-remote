import { pageAdapter } from './adapter.js';
import { installInactivityGuard } from './inactivity.js';
import { NativeBridge } from './native-bridge.js';
import { eligible, markTarget, musicTabs, resolveTarget } from './target-tab.js';
import type { Command, Snapshot } from './types.js';

const api = globalThis.browser ?? globalThis.chrome;
const keys = ['listening', 'tabId', 'target', 'desktop', 'port', 'bridgeToken'];
const messages = {
  missing: 'Open or restore your YouTube Music tab.',
  choose: 'Choose a YouTube Music tab in Music Remote.',
  loading: 'Waiting for YouTube Music to load.',
  song: 'Open a song in YouTube Music.',
  player: 'YouTube Music player unavailable; check the desktop tab.',
  ready: 'YouTube Music ready.',
};
type PlayerState = keyof typeof messages;
let bridge: NativeBridge, config: any = {}, transportKey = '', bridgeError = '';
let tabId: number | undefined, generation = 0, latest: Snapshot | undefined;
let player: PlayerState = 'missing', lastStatus = '', lastHealth = '';
let work = Promise.resolve(), lane = Promise.resolve(), queued = 0;
let scheduled = false, retry: ReturnType<typeof setTimeout> | undefined;
let fallbackAt = Date.now() + 3000, retryDelay = 250;
let diagnostics: { at: number; state: string }[] | undefined;

function serialize<T>(callback: () => Promise<T>): Promise<T> {
  const result = work.then(callback);
  work = result.then(() => {}, () => {});
  return result;
}

async function status() {
  const enabled = config.listening === true;
  const health = !enabled ? 'stopped' : bridgeError ? 'bridge-error' : !bridge?.ready ? 'bridge-starting' : player;
  if (health !== lastHealth) {
    lastHealth = health;
    diagnostics ??= (await api.storage.local.get('diagnostics')).diagnostics || [];
    diagnostics = [...diagnostics, { at: Date.now(), state: health }].slice(-24);
    await api.storage.local.set({ diagnostics });
  }
  const warning = latest?.queuePending ? ' Desktop queue loading; current track remains synced.' : latest?.queueWarning ? ` ${latest.queueWarning}` : '';
  const text = !enabled ? 'Not listening. Desktop audio is unchanged.'
    : bridgeError ? `PC bridge unavailable: ${bridgeError} ${messages[player]}`
    : !bridge?.ready ? `PC bridge starting. ${messages[player]}`
    : `PC bridge listening on port ${config.port}; ${bridge.phones} phones connected. ${messages[player]}${warning}`;
  if (text === lastStatus) return;
  lastStatus = text;
  await api.storage.local.set({ status: text });
  await api.action.setBadgeText({ text: !enabled ? '' : health === 'ready' ? String(bridge.phones) : '!' });
}

function invalidate(reason: PlayerState, forget = false) {
  generation++;
  if (forget) tabId = undefined;
  latest = undefined;
  player = reason;
  bridge?.playerState(reason);
}

async function configure() {
  const next = await api.storage.local.get(keys);
  if (next.listening === undefined && Number.isInteger(next.tabId)) {
    next.listening = true;
    await api.storage.local.set({ listening: true });
    await api.storage.local.remove('tabId');
  }
  if (next.target?.key !== config.target?.key) {
    invalidate('loading', true);
    fallbackAt = Date.now() + 3000;
  }
  config = next;
  const key = JSON.stringify([config.listening === true, config.desktop, config.port, config.bridgeToken]);
  if (key === transportKey) return;
  transportKey = key;
  bridge?.dispose();
  bridge = undefined;
  bridgeError = '';
  invalidate('loading', !config.listening);
  if (!config.listening) return;
  if (!Number.isInteger(config.port) || config.port < 1024 || config.port > 65535 ||
      !config.desktop || !/^[a-f0-9]{64}$/.test(config.bridgeToken || '')) {
    bridgeError = 'Check the listening port and pairing settings.';
    return;
  }
  const current = bridge = new NativeBridge(api, { port: config.port, token: config.bridgeToken, desktop: config.desktop }, {
    ready() {
      if (bridge !== current) return;
      bridgeError = '';
      current.playerState(player);
      schedule();
    },
    status(error) {
      if (bridge !== current) return;
      bridgeError = error || '';
      if (error) invalidate('loading');
      schedule();
    },
    command(command) {
      const id = tabId, epoch = generation, page = latest?.clock.generation;
      const reject = (error: string) => current.state(undefined, { id: command.id, ok: false, error });
      if (bridge !== current || id === undefined || !page || player !== 'ready') {
        reject('Desktop player is not ready'); return;
      }
      if (queued >= 64 || command.op === 'VOLUME') {
        reject('Bridge routing error or command queue full; not executed'); return;
      }
      queued++;
      lane = lane.then(async () => {
        try {
          if (bridge !== current || !current.ready) return;
          if (epoch !== generation || player !== 'ready' || latest?.clock.generation !== page) {
            reject('Desktop player changed; not executed'); return;
          }
          if (Date.now() >= command.expiresAt) { reject('Command expired'); return; }
          const value = await callPage(id, [command], page);
          if (epoch !== generation || bridge !== current) {
            reject('Desktop player changed; outcome unknown. Do not replay.'); return;
          }
          const result = value.results.find((entry: { id: string }) => entry.id === command.id);
          if (!result) throw new Error('Desktop adapter did not acknowledge command');
          // Never replace a newer concurrent sample with this command's snapshot.
          const snapshot: Snapshot = value.snapshot;
          const fresh = snapshot?.clock.generation === page && snapshot.clock.sequence >= (latest?.clock.sequence ?? 0);
          if (fresh) latest = snapshot;
          current.state(fresh ? snapshot : undefined, result);
          schedule();
        } catch {
          reject('Desktop command failed; outcome unknown. Do not replay.');
          schedule();
        } finally { queued--; }
      }).catch(() => {});
    },
  });
  current.start().catch(() => {});
}

async function callPage(id: number, commands: Command[], page?: string) {
  let timer: ReturnType<typeof setTimeout>;
  let values: any;
  try {
    values = await Promise.race([
      api.scripting.executeScript({ target: { tabId: id }, world: 'MAIN', func: pageAdapter, args: [commands, page ?? null] }),
      new Promise((_, reject) => { timer = setTimeout(() => reject(new Error('Desktop adapter timed out')), 7000); }),
    ]);
  } finally { clearTimeout(timer); }
  const [value] = values;
  if (!value?.result || value.result.error) throw new Error(value?.result?.error || 'YouTube Music adapter unavailable');
  return value.result;
}

async function reconcile(initialize = false) {
  await configure();
  if (!config.listening) { await status(); return; }
  const epoch = generation;
  const live = tabId ?? (await api.storage.session?.get('liveTarget'))?.liveTarget?.[config.target?.key];
  const target = await resolveTarget(api, config.target, live, Date.now() >= fallbackAt);
  if (epoch !== generation) return;
  let tab = target.tab;
  if (target.adopt) {
    const selected = await api.tabs.get(target.adopt.id).catch((): undefined => undefined);
    if (!eligible(selected) || generation !== epoch) return;
    const marker = await markTarget(api, selected, true);
    if (generation !== epoch) return;
    await api.storage.session?.set({ liveTarget: { [marker.key]: selected.id } });
    if (generation !== epoch) return;
    await api.storage.local.set({ target: marker });
    config.target = marker;
    if (generation !== epoch) return;
    tab = selected;
  }
  if (tabId !== tab?.id) {
    invalidate(tab ? 'loading' : 'missing', true);
    tabId = tab?.id;
    await api.storage.session?.set({ liveTarget: tab ? { [config.target.key]: tab.id } : {} });
    initialize = !!tab;
  }
  if (!tab || tab.discarded || tab.status === 'loading') {
    const reason = tab ? 'loading' : target.reason as PlayerState;
    if (player !== reason) invalidate(reason);
    await status(); return;
  }
  if (!bridge?.ready && !initialize) { await status(); return; }
  const current = bridge, binding = generation;
  if (initialize) {
    await Promise.allSettled([
      api.scripting.executeScript({ target: { tabId: tab.id }, world: 'MAIN', func: installInactivityGuard }),
      api.scripting.executeScript({ target: { tabId: tab.id }, files: ['heartbeat.js'] }),
    ]);
  }
  if (binding !== generation || !current?.ready) { await status(); return; }
  try {
    const value = await callPage(tab.id, []);
    if (binding !== generation || bridge !== current || !current.ready) return;
    const snapshot: Snapshot = value.snapshot;
    if (latest?.clock.generation === snapshot.clock.generation && latest.clock.sequence > snapshot.clock.sequence) return;
    if (latest && latest.clock.generation !== snapshot.clock.generation) generation++;
    latest = snapshot;
    player = 'ready';
    current.state(latest);
    retryDelay = 250;
  } catch (error) {
    if (binding !== generation) return;
    const reason = error.message.startsWith('Open a song') ? 'song' : 'player';
    if (player !== reason) invalidate(reason);
  }
  await status();
}

function schedule() {
  if (scheduled) return;
  scheduled = true;
  void serialize(async () => {
    scheduled = false;
    clearTimeout(retry);
    try { await reconcile(); }
    catch {
      if (config.listening && player !== 'player') invalidate('player');
      await status();
    }
    if (!scheduled && config.listening && player !== 'ready' &&
        (tabId !== undefined || !!config.target?.key || player === 'loading')) {
      clearTimeout(retry);
      retry = setTimeout(schedule, retryDelay);
      retryDelay = Math.min(retryDelay * 2, 5000);
    }
  }).catch(() => {});
}

api.runtime.onMessage.addListener((message: any, sender: any) => {
  if (message.type === 'tick' || message.type === 'state-changed') {
    if (sender.frameId === 0 && eligible(sender.tab) && (tabId === undefined || tabId === sender.tab.id)) schedule();
    return;
  }
  if (message.type === 'targets') return serialize(async () => ({
    tabId, tabs: (await musicTabs(api)).map(tab => ({ id: tab.id, label: tab.title || 'YouTube Music', windowId: tab.windowId, container: tab.cookieStoreId })),
  }));
  if (message.type === 'connect') return serialize(async () => {
    try {
      const tab = await api.tabs.get(message.tabId);
      if (!eligible(tab)) throw new Error('Choose a non-private YouTube Music tab');
      const port = message.port, bridgeToken = message.bridgeToken;
      if (!Number.isInteger(port) || port < 1024 || port > 65535 || !/^[a-f0-9]{64}$/.test(bridgeToken || '')) throw new Error('Invalid pairing settings');
      const old = await api.storage.local.get('desktop');
      const target = await markTarget(api, tab, message.autoFallback === true);
      // Reusing a tab ID while a document changes does not justify accepting late samples.
      await api.storage.session?.set({ liveTarget: { [target.key]: tab.id } });
      invalidate('loading', true);
      await api.storage.local.set({ listening: true, target, port, bridgeToken, desktop: old.desktop || crypto.randomUUID() });
      await api.storage.local.remove('tabId');
      await reconcile(true);
      schedule();
      return { ok: true };
    } catch (error) { return { ok: false, error: error.message }; }
  });
  if (message.type === 'stop-listening') {
    invalidate('missing', true);
    return serialize(async () => {
      await api.storage.local.set({ listening: false });
      await api.storage.local.remove(['target', 'tabId']);
      await api.storage.session?.remove('liveTarget');
      await reconcile();
      return { ok: true };
    });
  }
});
api.storage.onChanged?.addListener((changes: any, area: string) => {
  if (area === 'local' && keys.some(key => key in changes)) schedule();
});
api.tabs.onCreated?.addListener(() => { if (tabId === undefined) schedule(); });
api.tabs.onRemoved?.addListener((id: number) => {
  if (id === tabId) {
    fallbackAt = Date.now() + 3000;
    invalidate('missing', true);
  }
  if (tabId === undefined) schedule();
});
api.tabs.onUpdated?.addListener((id: number, change: any, tab: any) => {
  if (!('url' in change || 'status' in change || 'discarded' in change)) return;
  if (id === tabId && (change.status === 'loading' || change.discarded || ('url' in change && !eligible(tab)))) {
    invalidate('loading', !eligible(tab));
  }
  if (id === tabId || (tabId === undefined && eligible(tab))) schedule();
});
api.tabs.onReplaced?.addListener((_newId: number, oldId: number) => {
  if (oldId === tabId) invalidate('loading', true);
  if (tabId === undefined) schedule();
});
api.tabs.onAttached?.addListener((id: number) => { if (id === tabId || tabId === undefined) schedule(); });
api.runtime.onStartup?.addListener(schedule);
schedule();
