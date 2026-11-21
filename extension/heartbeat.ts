// Connect can inject this into an already-open tab. Repeated Connect must not create extra timers.
(() => {
  if (globalThis.__musicRemoteHeartbeat) return;
  globalThis.__musicRemoteHeartbeat = true;
  const api = globalThis.browser ?? globalThis.chrome;
  const wake = () => { api.runtime.sendMessage({ type: 'tick' }).catch(() => {}); };
   let pending: ReturnType<typeof setTimeout> | null;
  const changed = () => {
    if (pending) return;
    pending = setTimeout(() => { pending = null; api.runtime.sendMessage({ type: 'state-changed' }).catch(() => {}); }, 40);
  };
  // Playback/queue changes push samples. The slow anchor only repairs missed events / wakes a suspended MV3 worker.
  setInterval(wake, 10000);
  window.addEventListener('music-remote-wake', changed);
  for (const event of ['timeupdate', 'play', 'pause', 'playing', 'waiting', 'seeking', 'seeked', 'durationchange', 'ratechange', 'loadedmetadata']) {
    window.addEventListener(event, value => { if (['VIDEO', 'AUDIO'].includes((value.target as Element)?.tagName)) changed(); }, true);
  }
  wake();
})();
