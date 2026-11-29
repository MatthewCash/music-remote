/** Runs entirely in the YTM main world. Never receives relay credentials. */
import type { Command, Snapshot } from './types.js';

export async function pageAdapter(commands: Command[], expectedPage?: string) {
  try {
    const player: any = document.querySelector('#movie_player');
    const video = () => player?.getVideoData?.()?.video_id || player?.getPlayerResponse?.()?.videoDetails?.videoId || '';
    const candidates: any[] = document.querySelectorAll ? [...document.querySelectorAll('ytmusic-player-queue, #queue')] : [];
    const fallback = document.querySelector('ytmusic-player-queue#queue') || document.querySelector('#queue');
    if (fallback && !candidates.includes(fallback)) candidates.push(fallback);
    const queue = candidates.find(value => value.queue?.store?.store?.getState()?.queue?.items?.some((wrapper: any) => {
      const row = wrapper.playlistPanelVideoRenderer ?? wrapper.playlistPanelVideoWrapperRenderer?.primaryRenderer?.playlistPanelVideoRenderer;
      return row?.videoId === video();
    })) || candidates.find(value => value.queue?.store?.store);
    const store = queue?.queue?.store?.store;
    if (!player?.getPlayerState || !store?.getState || !queue?.dispatch) throw new Error('Open a song in YouTube Music first; native queue/player APIs are not ready');
    const memory = window.__musicRemoteAdapter ??= { generation: crypto.randomUUID(), sequence: 0, revision: 0, signature: '', ids: new WeakMap(), keyIds: new Map(), nextId: 1, completed: new Map() };
    if (expectedPage && expectedPage !== memory.generation) throw new Error('Desktop page changed; commands were not executed');
    memory.metadata ??= new Map();
    const titleText = (value: any, videoId: string) => typeof value === 'string' && value.trim() && value.trim() !== videoId ? value : '';
    const remember = (row: any) => {
      if (!titleText(row.title, row.videoId) || row.title === 'Loading…') return;
      const previous = memory.metadata.get(row.videoId);
      memory.metadata.delete(row.videoId);
      memory.metadata.set(row.videoId, { title: row.title, artist: row.artist || previous?.artist || '',
        byline: row.byline?.length ? row.byline : previous?.byline || [], thumbnail: row.thumbnail || previous?.thumbnail || '' });
      if (memory.metadata.size > 256) memory.metadata.delete(memory.metadata.keys().next().value);
    };
    if (memory.store !== store) {
      if (typeof memory.unsubscribe === 'function') memory.unsubscribe();
      memory.store = store;
      memory.unsubscribe = store.subscribe?.(() => window.dispatchEvent(new Event('music-remote-wake')));
    }
    if (memory.player !== player) {
      memory.player = player;
      for (const event of ['onStateChange', 'onPlaybackRateChange']) player.addEventListener(event, () => window.dispatchEvent(new Event('music-remote-wake')));
    }
    // Keep the actual navigation runs instead of flattening artist/album links into a string.
    const byline = (value: any) => (value?.runs || []).slice(0, 32).map((run: any) => {
      const browse = run.navigationEndpoint?.browseEndpoint;
      return { text: String(run.text || '').slice(0, 1024),
        ...(/^[\w-]{1,256}$/.test(browse?.browseId || '') ? { browseId: browse.browseId,
          ...(/^[\w%=-]{0,2048}$/.test(browse.params || '') ? { params: browse.params || '' } : {}) } : {}) };
    });
    const artwork = (thumbnails: any[]) => [...(thumbnails || [])].sort((a, b) => {
      const score = (image: any) => (/googleusercontent\.com|ggpht\.com/.test(image.url || '') ? 1e9 : 0)
        + (image.width && image.width === image.height ? 1e8 : 0) + (image.width || 0);
      return score(b) - score(a);
    })[0]?.url || '';
    const rows = (): any[] => {
      const state = store.getState().queue;
      const projected: any[] = state.items.flatMap((wrapper: any, index: number) => {
      const row = wrapper.playlistPanelVideoRenderer ?? wrapper.playlistPanelVideoWrapperRenderer?.primaryRenderer?.playlistPanelVideoRenderer;
      if (!row?.videoId) {
        if (wrapper.continuationItemRenderer || wrapper.messageRenderer || wrapper.automixPreviewVideoRenderer) return [];
        throw new Error('Unsupported YouTube Music queue renderer');
      }
      // Native IDs survive reorders and distinguish duplicate video IDs.
      const nativeKey = wrapper.queueItemId ?? row.queueItemId ?? row.playlistSetVideoId ?? row.navigationEndpoint?.watchEndpoint?.playlistSetVideoId;
      let id;
      if (nativeKey !== undefined) {
        const key = String(nativeKey);
        id = memory.keyIds.get(key);
        if (!id) { id = String(memory.nextId++); memory.keyIds.set(key, id); }
      } else {
        id = memory.ids.get(wrapper);
        if (!id) { id = String(memory.nextId++); memory.ids.set(wrapper, id); }
      }
      id = String(id);
      if (!/^\d{1,15}$/.test(id)) throw new Error('Unsupported native queue identity');
      const text = (value: any) => value?.runs?.map((run: any) => run.text).join('') ?? value?.simpleText ?? '';
      const subtitle = row.longBylineText ?? row.shortBylineText;
       const known = memory.metadata.get(row.videoId);
       const item = { id, videoId: row.videoId, title: titleText(text(row.title), row.videoId) || known?.title || 'Loading…',
         artist: text(subtitle), byline: byline(subtitle), thumbnail: artwork(row.thumbnail?.thumbnails), selected: row.selected === true, current: false, index };
       remember(item);
       return [item];
      });
      // During SPA navigation selectedItemIndex can still refer to the old queue. Never publish a
      // current row that disagrees with the actual player: Jam rejects that clock and appears frozen.
      const playing = video();
      let current = projected.findIndex(row => row.index === Number(state.selectedItemIndex) && row.videoId === playing);
      if (current < 0) current = projected.findIndex(row => row.selected && row.videoId === playing);
      if (current < 0) current = projected.findIndex(row => row.videoId === playing);
      if (current >= 0) projected[current].current = true;
      return projected;
    };
    const snapshot = (): Snapshot => {
      const videoId = video();
      let items: any[], queuePending = false, queueWarning: string;
      try { items = rows(); } catch (error) { items = []; queuePending = true; queueWarning = error.message; }
      if (videoId && !items.some(row => row.current && row.videoId === videoId)) {
        // A new track may start before its queue has loaded. Publish its metadata/clock immediately,
        // rather than freezing the phone on the previous song or giving it an unselected queue.
        const data = player.getVideoData?.() || {}, details = player.getPlayerResponse?.()?.videoDetails;
        const known = memory.metadata.get(videoId), live = data.video_id === videoId ? data : {}, response = details?.videoId === videoId ? details : {};
        const key = `pending:${videoId}`;
        let id = memory.keyIds.get(key);
        if (!id) { id = String(memory.nextId++); memory.keyIds.set(key, id); }
        items = [{ id, videoId, title: known?.title || titleText(live.title, videoId) || titleText(response.title, videoId) || 'Loading…',
          artist: known?.artist || live.author || response.author || '', byline: known?.byline || [], thumbnail: known?.thumbnail || artwork(response.thumbnail?.thumbnails),
          current: true, index: -1 }];
        remember(items[0]);
        queuePending = true;
      }
      const signature = JSON.stringify(items);
      if (signature !== memory.signature) { memory.signature = signature; memory.revision++; }
      return { items, autoplay: [], queuePending, ...(queueWarning ? { queueWarning } : {}), revision: `${memory.generation}:${memory.revision}`, clock: {
        generation: memory.generation, sequence: ++memory.sequence, videoId, sampledAt: Date.now(),
        position: Math.round((player.getCurrentTime() || 0) * 1000), duration: Math.round((player.getDuration() || 0) * 1000),
        speed: player.getPlaybackRate?.() ?? 1, playing: player.getPlayerState() === 1, buffering: player.getPlayerState() === 3, state: player.getPlayerState(), playbackControl: true,
      } };
    };
    const results = [];
    for (const command of commands) {
      if (memory.completed.has(command.id)) { results.push(memory.completed.get(command.id)); continue; }
      let result;
      try {
        // TTLs avoid depending on synchronized wall clocks between phone and desktop.
        if (!(command.ttlMs > 0)) throw new Error('Command expired');
        command.expiresAt ??= Date.now() + Math.min(8000, command.ttlMs);
        if (Date.now() >= command.expiresAt) throw new Error('Command expired');
        const before = snapshot(), list = before.items;
        const find = (id: string) => {
          const row = list.find(row => row.id === id);
          if (!row || row.index < 0 || before.queuePending) throw new Error('Desktop queue is still loading; retry when ready');
          return row.index;
        };
        if (['MOVE', 'REMOVE'].includes(command.op) && command.revision !== before.revision) throw new Error('Queue revision changed; retry');
        let confirmed = () => true;
        switch (command.op) {
          case 'PLAY':
            if (command.playing !== undefined) {
              const current = list.find(row => row.current);
              if (!current || current.id !== command.item || current.videoId !== command.videoId) throw new Error('Current song changed');
              if (window.__musicRemoteInactivity) window.__musicRemoteInactivity.pauseRequested = !command.playing;
              if (command.playing) player.playVideo(); else player.pauseVideo();
              confirmed = () => command.playing ? player.getPlayerState() === 1 : player.getPlayerState() === 2;
            } else if (command.item) {
              queue.dispatch({ type: 'SET_INDEX', payload: find(command.item) }); player.playVideo();
              confirmed = () => rows().some(row => row.id === command.item && row.current) && player.getPlayerState() === 1;
            } else {
              if (command.videoId !== undefined && !/^[\w-]{11}$/.test(command.videoId)) throw new Error('Invalid video ID');
              if (command.playlistId !== undefined && !/^[\w-]{1,256}$/.test(command.playlistId)) throw new Error('Invalid playlist ID');
              if (!command.videoId && !command.playlistId) throw new Error('Missing playback target');
              if (command.params !== undefined && !/^[\w%+=/-]{0,2048}$/.test(command.params)) throw new Error('Invalid playback parameters');
              if (command.index !== undefined && (!Number.isInteger(command.index) || command.index < 0 || command.index > 2147483647)) throw new Error('Invalid playlist index');
              const target = { ...(command.videoId ? { videoId: command.videoId } : {}),
                ...(command.playlistId ? { playlistId: command.playlistId } : {}),
                ...(command.params !== undefined ? { params: command.params } : {}),
                ...(command.index !== undefined ? { index: command.index } : {}) };
              const app = document.querySelector('ytmusic-app');
              if (!app) throw new Error('YouTube Music navigation unavailable');
              if (window.__musicRemoteInactivity) window.__musicRemoteInactivity.pauseRequested = false;
              app.dispatchEvent(new CustomEvent('yt-navigate', { bubbles: true, composed: true,
                detail: { endpoint: command.videoId ? { watchEndpoint: target } : { watchPlaylistEndpoint: target } } }));
              confirmed = () => (!command.videoId || video() === command.videoId)
                && (!command.playlistId || (player.getPlaylistId?.() || player.getVideoData?.()?.playlist_id
                  || store.getState().queue.playlistId) === command.playlistId)
                && player.getPlayerState() === 1;
            }
            break;
          case 'SKIP_NEXT': player.nextVideo(); confirmed = () => rows().find(row => row.current)?.id !== list.find(row => row.current)?.id; break;
          case 'SKIP_PREVIOUS': player.previousVideo(); confirmed = () => rows().find(row => row.current)?.id !== list.find(row => row.current)?.id || player.getCurrentTime() < 1; break;
          case 'SEEK':
            if (command.videoId !== before.clock.videoId || command.position >= before.clock.duration) throw new Error('Song changed or seek outside duration');
            player.seekTo(command.position / 1000, true);
            confirmed = () => Math.abs(player.getCurrentTime() * 1000 - command.position) < 500; break;
          case 'REMOVE': queue.dispatch({ type: 'REMOVE_ITEM', payload: find(command.item) }); confirmed = () => !rows().some(row => row.id === command.item); break;
          case 'MOVE': {
            const targetIndex = find(command.target);
            queue.dispatch({ type: 'MOVE_ITEM', payload: { fromIndex: find(command.item), toIndex: targetIndex } });
            confirmed = () => rows().find(row => row.index === targetIndex)?.id === command.item; break;
          }
          case 'ADD': case 'PLAY_NEXT': {
            const app: any = document.querySelector('ytmusic-app');
            if (!app?.networkManager?.fetch) throw new Error('YouTube Music network API unavailable');
            const data = await app.networkManager.fetch('/music/get_queue', {
              queueContextParams: store.getState().queue.queueContextParams, videoIds: [command.videoId],
            });
            const items = data.queueDatas?.map((row: any) => row.content);
            if (!items?.length) throw new Error('YouTube Music returned no queue items');
            if (Date.now() >= command.expiresAt) throw new Error('Command expired before queue mutation');
            const state = store.getState().queue;
            queue.dispatch({ type: 'ADD_ITEMS', payload: { items, nextQueueItemId: state.nextQueueItemId, index: command.op === 'PLAY_NEXT' ? rows().findIndex(row => row.current) + 1 : state.items.length, shuffleEnabled: false, shouldAssignIds: true } });
            confirmed = () => rows().length > list.length;
            break;
          }
          default: throw new Error('Unsupported command');
        }
        // An acknowledgement confirms observed native state, not merely method dispatch.
        const deadline = Math.min(command.expiresAt, Date.now() + 3500);
        while (!confirmed()) {
          if (Date.now() >= deadline) throw new Error('Desktop did not confirm the requested state; refresh before retrying');
          await new Promise(resolve => setTimeout(resolve, 40));
        }
        result = { id: command.id, ok: true };
      } catch (error) { result = { id: command.id, ok: false, error: error.message }; }
      memory.completed.set(command.id, result);
      if (memory.completed.size > 512) memory.completed.delete(memory.completed.keys().next().value);
      results.push(result);
    }
    return { snapshot: snapshot(), results };
  } catch (error) { return { error: error.message }; }
}
