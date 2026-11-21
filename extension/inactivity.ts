/** Self-contained: also injected by Connect into tabs opened before installation. */
export function installInactivityGuard() {
  if (window.__musicRemoteInactivity) { window.__musicRemoteInactivity.scan(); return; }
  const patched = new WeakSet<object>();
  const confirmed = new WeakSet<object>();
  const controller = (element: any) => element?.polymerController || element?.inst || element;
  const patch = (data: any) => {
    if (!data || typeof data !== 'object' || patched.has(data)) return;
    // Stay below the signed 32-bit timer limit, including seconds -> ms conversion.
    // Accessors survive YTM updating this particular config object on navigation.
    let changed = false;
    for (const [key, delay] of [['playbackPauseDelayMs', 2_000_000_000], ['promptDelaySec', 2_000_000], ['lactThresholdMs', 2_000_000_000]] as const) {
      try {
        const value = data[key];
        if (!['number', 'string'].includes(typeof value) || value === '' || !Number.isFinite(Number(value)) || Number(value) < 0) continue;
        Object.defineProperty(data, key, { configurable: true, enumerable: true,
          get: () => typeof value === 'string' ? String(delay) : delay, set: () => {} });
        changed = true;
      } catch { /* Frozen/changed private config: leave it alone; fallback is scoped. */ }
    }
    if (changed) patched.add(data);
  };
  const guard: { scan: () => void; pauseRequested: boolean } = { scan, pauseRequested: false };
  window.__musicRemoteInactivity = guard;
  function scan() {
    const movieElement: any = document.querySelector('#movie_player');
    const movie: any = movieElement?.getPlayerState ? movieElement : controller(movieElement);
    const playerElement: any = document.querySelector('ytmusic-player#player');
    const player: any = controller(playerElement);
    const responses = [() => movie?.getPlayerResponse?.(),
      () => (player?.playerApi_ || player?.playerApi || playerElement?.playerApi_)?.getPlayerResponse?.(),
      () => player?.__data?.playerResponse_, () => player?.__data?.playerResponse,
      () => playerElement?.__data?.playerResponse_];
    for (const read of responses) {
      try {
        const messages = read()?.messages;
        if (Array.isArray(messages)) for (const message of messages) patch(message?.youThereRenderer?.configData?.youThereData);
      } catch { /* Private APIs may be temporarily unavailable during navigation. */ }
    }
    for (const element of document.querySelectorAll('ytmusic-you-there-renderer')) {
      const renderer: any = controller(element);
      patch(renderer?.data?.configData?.youThereData);
      // Never act on a generic dialog, or resume an intentionally paused player.
      // A new data object represents a new prompt even if Polymer reuses its node.
      const identity = renderer?.data && typeof renderer.data === 'object' ? renderer.data : element;
      const state = movie?.getPlayerState?.();
      const button = element.querySelector<HTMLElement>('yt-button-renderer#confirm-button button, yt-button-renderer#confirm-button, #confirm-button button, button#confirm-button, .style-blue-text .size-default');
      if (!guard.pauseRequested && (state === 1 || state === 3) && button &&
        element.getAttribute('aria-hidden') !== 'true' && !element.hasAttribute('hidden') &&
        button.getClientRects().length && !confirmed.has(identity)) {
        confirmed.add(identity);
        button.click();
      }
    }
  }
  // Real user input wins over an overlapping popup event. No synthetic activity,
  // player method overrides, visibility spoofing, or calls to playVideo().
  const userIntent = (event: Event) => {
    if (event.isTrusted) guard.pauseRequested = true;
  };
  document.addEventListener('pointerdown', userIntent, true);
  document.addEventListener('keydown', userIntent, true);
  document.addEventListener('play', () => { guard.pauseRequested = false; scan(); }, true);
  for (const event of ['yt-navigate-finish', 'yt-player-updated', 'yt-popup-opened', 'loadedmetadata', 'canplay']) {
    document.addEventListener(event, scan, true);
  }
  let scheduled = false;
  const observer = new MutationObserver(() => {
    if (scheduled) return;
    scheduled = true;
    queueMicrotask(() => { scheduled = false; scan(); });
  });
  const observe = () => observer.observe(document.documentElement, { childList: true, subtree: true });
  if (document.documentElement) observe();
  else document.addEventListener('DOMContentLoaded', () => { observe(); scan(); }, { once: true });
  // Repairs replaced config objects even when a private navigation event changes.
  setInterval(scan, 10_000);
  scan();
}
