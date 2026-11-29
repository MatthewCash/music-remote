export const YTM = 'https://music.youtube.com';
const marker = 'music-remote-target';

export interface MusicTab {
  id: number;
  url: string;
  cookieStoreId?: string;
  incognito?: boolean;
  discarded?: boolean;
  status?: string;
  title?: string;
  windowId?: number;
}
interface Target { key: string; container: string; autoFallback: boolean }

export function eligible(tab: any): tab is MusicTab {
  return Number.isInteger(tab?.id) && !tab.incognito && tab.url?.startsWith(`${YTM}/`);
}

export async function musicTabs(api: any): Promise<MusicTab[]> {
  return (await api.tabs.query({ url: `${YTM}/*` })).filter(eligible);
}

export async function markTarget(api: any, tab: MusicTab, autoFallback: boolean): Promise<Target> {
  const key = crypto.randomUUID();
  await api.sessions?.setTabValue(tab.id, marker, key);
  return { key, container: tab.cookieStoreId ?? '', autoFallback };
}

export async function resolveTarget(api: any, target?: Target, liveId?: number, allowFallback = false) {
  const matchesMarker = async (tab: MusicTab) => !api.sessions ||
    await api.sessions.getTabValue(tab.id, marker).catch((): undefined => undefined) === target?.key;
  if (target?.key && liveId !== undefined) {
    const live = await api.tabs.get(liveId).catch((): undefined => undefined);
    if (eligible(live) && (live.cookieStoreId ?? '') === target.container && await matchesMarker(live)) return { tab: live };
  }
  const candidates = await musicTabs(api);
  if (!target?.key) {
    if (candidates.length === 1) {
      const only = candidates[0];
      if (allowFallback && !only.discarded && only.status !== 'loading') return { adopt: only };
      return { reason: 'loading' };
    }
    return { reason: candidates.length ? 'choose' : 'missing' };
  }
  const scoped = candidates.filter(tab => (tab.cookieStoreId ?? '') === target.container);
  const matches = api.sessions ? (await Promise.all(scoped.map(async tab => await matchesMarker(tab) ? tab : null)))
    .filter((tab): tab is MusicTab => tab !== null) : [];
  if (matches.length === 1) return { tab: matches[0] };
  if (matches.length > 1) return { reason: 'choose' };
  // An established binding may only fall back within its own container.
  if (allowFallback && target.autoFallback && (!api.sessions || target.container) &&
      candidates.length === 1 && scoped.length === 1 && !scoped[0].discarded && scoped[0].status !== 'loading') {
    await api.sessions?.setTabValue(scoped[0].id, marker, target.key);
    return { tab: scoped[0] };
  }
  return { reason: candidates.length ? 'choose' : 'missing' };
}
