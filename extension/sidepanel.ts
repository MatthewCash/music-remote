/**
 * Splits the watch page's left column between the player and lyrics, leaving
 * the native Up next / Comments / Related panel full-height on the right.
 */
const SPLIT_ATTRIBUTE = 'data-music-remote-split';
// Better Lyrics uses this selector for injection, scrolling, and page-type
// observation. Keep the dedicated top renderer as the canonical match.
const LYRICS_ID = 'tab-renderer';
const NATIVE_RENDERER_ID = 'music-remote-native-tab-renderer';
const LEFT_LYRICS_CLASS = 'music-remote-left-lyrics';
const STYLE_ID = 'music-remote-side-panel-style';
const TAB_RENDERER_TAG = 'ytmusic-tab-renderer';
const MEALBAR_PROMO_SELECTOR = 'ytmusic-mealbar-promo-renderer';
const LYRICS_PAGE_TYPE = 'MUSIC_PAGE_TYPE_TRACK_LYRICS';
const LYRICS_TITLE = 'lyrics';

interface TabRendererData {
  title?: string;
  endpoint?: any;
  trackingParams?: string;
  [key: string]: any;
}

interface PlayerPageElement extends HTMLElement {
  tabs?: Array<{ tabRenderer?: TabRendererData }>;
}

interface PolymerElement extends HTMLElement {
  set?: (path: string, value: any) => void;
}

interface PaperTabsElement extends HTMLElement {
  selected?: number | string;
}

let lyricsRenderer: PolymerElement | null = null;
let lyricsSignature = '';

function addStyle(): void {
  if (document.getElementById(STYLE_ID)) return;
  const style = document.createElement('style');
  style.id = STYLE_ID;
  style.textContent = `
#main-panel[${SPLIT_ATTRIBUTE}="true"] {
  display: grid !important; grid-template-columns: minmax(0, 1fr) !important;
  grid-template-rows: minmax(0, 1fr) minmax(0, 1fr) !important;
  height: 100% !important; min-height: 0 !important; align-items: stretch !important;
}
#main-panel[${SPLIT_ATTRIBUTE}="true"] > #player {
  grid-row: 1 !important; grid-column: 1 !important; align-self: center !important;
  justify-self: center !important; width: min(100%, 400px) !important;
  height: min(100%, 400px) !important; max-width: 100% !important; max-height: 100% !important;
}
#main-panel[${SPLIT_ATTRIBUTE}="true"] > .${LEFT_LYRICS_CLASS} {
  grid-row: 2 !important; grid-column: 1 !important; display: flex !important;
  flex-direction: column !important; min-width: 0 !important; min-height: 0 !important;
  width: 100% !important; overflow: hidden !important;
}
#main-panel[${SPLIT_ATTRIBUTE}="true"] > .${LEFT_LYRICS_CLASS} > #${LYRICS_ID} {
  flex: 1 1 auto !important; min-width: 0 !important; min-height: 0 !important;
  width: 100% !important; height: 100% !important; overflow: auto !important;
}
#side-panel[${SPLIT_ATTRIBUTE}="true"] {
  display: flex !important; flex: 0 0 50% !important; flex-direction: column !important;
  min-width: 0 !important; overflow: hidden !important;
}
#side-panel[${SPLIT_ATTRIBUTE}="true"] > .music-remote-top { display: none !important; }
#side-panel[${SPLIT_ATTRIBUTE}="true"] > .music-remote-bottom { display: contents !important; }
#side-panel[${SPLIT_ATTRIBUTE}="true"] > tp-yt-paper-tabs { flex: 0 0 auto !important; }
#side-panel[${SPLIT_ATTRIBUTE}="true"] > .music-remote-bottom > ${TAB_RENDERER_TAG} {
  flex: 1 1 0 !important; min-height: 0 !important; overflow: auto !important;
}
`;
  (document.head || document.documentElement).appendChild(style);
}

function dismissMealbarPromos(): void {
  for (const promo of Array.from(document.querySelectorAll(MEALBAR_PROMO_SELECTOR))) {
    const dialog = promo.closest('tp-yt-paper-dialog') as (HTMLElement & { opened?: boolean }) | null;
    if (dialog && !dialog.hasAttribute('opened') && !dialog.opened) continue;
    const dismiss = promo.querySelector<HTMLElement>(
      '[dialog-dismiss] button, button[aria-label="No thanks"]',
    );
    dismiss?.click();
  }
}

function observeMealbarPromos(): void {
  const root = document.documentElement;
  if (!root) {
    document.addEventListener('DOMContentLoaded', observeMealbarPromos, { once: true });
    return;
  }
  const observer = new MutationObserver(dismissMealbarPromos);
  observer.observe(root, { childList: true, subtree: true, attributes: true, attributeFilter: ['opened'] });
  dismissMealbarPromos();
}

function directChild(parent: Element, tagName: string): HTMLElement | null {
  for (const child of Array.from(parent.children)) {
    if (child.tagName === tagName) return child as HTMLElement;
  }
  return null;
}

function tabTitle(tab: Element): string {
  return (tab.textContent || '').trim().toLowerCase();
}

/** Identify the lyrics tab by endpoint first, so localized titles still work. */
export function isLyricsTabData(tab: TabRendererData | undefined): boolean {
  if (!tab) return false;
  const pageType = tab.endpoint?.browseEndpoint?.browseEndpointContextSupportedConfigs
    ?.browseEndpointContextMusicConfig?.pageType;
  if (pageType === LYRICS_PAGE_TYPE) return true;
  return (tab.title || '').trim().toLowerCase() === LYRICS_TITLE;
}

export function lyricsTabIndex(tabs: Array<{ tabRenderer?: TabRendererData }> | undefined): number {
  return (tabs || []).findIndex(tab => isLyricsTabData(tab?.tabRenderer));
}

function paperTabs(tabs: HTMLElement): HTMLElement[] {
  return Array.from(tabs.querySelectorAll('tp-yt-paper-tab')) as HTMLElement[];
}

function selectedTabIndex(tabs: HTMLElement): number {
  const selected = (tabs as PaperTabsElement).selected;
  if (typeof selected === 'number' && Number.isFinite(selected)) return selected;
  if (typeof selected === 'string' && selected.trim() !== '' && Number.isFinite(Number(selected))) {
    return Number(selected);
  }
  return paperTabs(tabs).findIndex(tab => tab.getAttribute('aria-selected') === 'true');
}

function hideLyricsTab(tabs: HTMLElement, index: number): void {
  const all = paperTabs(tabs);
  const target = index >= 0 && index < all.length
    ? all[index]
    : all.find(tab => tabTitle(tab) === LYRICS_TITLE);
  if (target) {
    target.style.display = 'none';
    // Better Lyrics gates both lyric fetches and its sync loop on this header
    // reporting selected, even though our dedicated top renderer shows lyrics
    // while the real lower tab selection remains Up next / Comments / Related.
    target.setAttribute('aria-selected', 'true');
  }
}

function selectBottomTab(tabs: HTMLElement, index: number): void {
  const all = paperTabs(tabs);
  const lyricsIndex = index >= 0 ? index : all.findIndex(tab => tabTitle(tab) === LYRICS_TITLE);
  if (lyricsIndex < 0) return;
  if (selectedTabIndex(tabs) !== lyricsIndex) return;
  const fallback = all.find((tab, i) => i !== lyricsIndex && tab.style.display !== 'none');
  fallback?.click();
}

function paneByClass(side: HTMLElement, className: string): HTMLElement | null {
  for (const child of Array.from(side.children)) {
    if (child.classList.contains(className)) return child as HTMLElement;
  }
  return null;
}

function install(
  main: HTMLElement,
  side: HTMLElement,
  tabs: HTMLElement,
  native: HTMLElement,
  lyricsIndex: number,
): void {
  addStyle();
  let top = paneByClass(side, 'music-remote-top');
  let bottom = paneByClass(side, 'music-remote-bottom');
  if (!bottom) {
    bottom = document.createElement('div');
    bottom.className = 'music-remote-bottom';
    side.appendChild(bottom);
  }

  // Rename YouTube Music's native renderer before looking up the canonical ID.
  if (native.id === LYRICS_ID) native.id = NATIVE_RENDERER_ID;

  let left = main.querySelector(`:scope > .${LEFT_LYRICS_CLASS}`) as HTMLElement | null;
  if (!left) {
    left = document.createElement('div');
    left.className = LEFT_LYRICS_CLASS;
    main.appendChild(left);
  }

  let renderer = left.querySelector(`#${LYRICS_ID}`) as PolymerElement | null;
  if (!renderer) {
    renderer = document.querySelector(`#${LYRICS_ID}`) as PolymerElement | null;
    if (!renderer || renderer === native) {
      renderer = document.createElement(TAB_RENDERER_TAG) as PolymerElement;
      renderer.className = 'scroller scroller-on-hover style-scope ytmusic-player-page';
      renderer.setAttribute('player-page-open', '');
      renderer.set?.('pageType', LYRICS_PAGE_TYPE);
      lyricsSignature = '';
    }
    renderer.id = LYRICS_ID;
    left.appendChild(renderer);
  }
  // Set the Better Lyrics visibility signal before relocating the tab strip;
  // Polymer can briefly rebuild the strip while it changes parents.
  hideLyricsTab(tabs, lyricsIndex);
  // Better Lyrics uses a direct-child tab-strip selector for its controls.
  if (tabs.parentElement !== side) side.insertBefore(tabs, bottom);
  if (native.parentElement !== bottom) bottom.appendChild(native);
  side.setAttribute(SPLIT_ATTRIBUTE, 'true');
  main.setAttribute(SPLIT_ATTRIBUTE, 'true');
  if (top && !top.querySelector(`#${LYRICS_ID}`)) top.remove();
  lyricsRenderer = renderer;
  hideLyricsTab(tabs, lyricsIndex);
  selectBottomTab(tabs, lyricsIndex);
  native.style.visibility = selectedTabIndex(tabs) === lyricsIndex ? 'hidden' : '';
}

function updateLyrics(page: PlayerPageElement): void {
  const renderer = lyricsRenderer;
  if (!renderer?.isConnected) return;
  const index = lyricsTabIndex(page.tabs);
  if (index < 0) return;
  const lyricsTab = page.tabs[index].tabRenderer;
  const endpoint = lyricsTab.endpoint?.browseEndpoint;
  const signature = [
    endpoint?.browseId || '',
    endpoint?.clickTrackingParams || '',
    lyricsTab.trackingParams || '',
  ].join('|');
  if (signature === lyricsSignature) return;
  lyricsSignature = signature;
  renderer.set?.('pageType', LYRICS_PAGE_TYPE);
  renderer.set?.('data', lyricsTab);
  renderer.style.visibility = 'visible';
}

function tick(): void {
  dismissMealbarPromos();
  const page = document.querySelector('ytmusic-player-page') as PlayerPageElement | null;
  const main = page?.querySelector('#main-panel') as HTMLElement | null;
  const side = page?.querySelector('#side-panel') as HTMLElement | null;
  if (!page || !main || !side) return;
  const bottom = paneByClass(side, 'music-remote-bottom');
  const tabs = directChild(side, 'TP-YT-PAPER-TABS')
    || (bottom ? directChild(bottom, 'TP-YT-PAPER-TABS') : null);
  const native = directChild(side, TAB_RENDERER_TAG.toUpperCase())
    || (bottom ? directChild(bottom, TAB_RENDERER_TAG.toUpperCase()) : null);
  if (!tabs || !native) return;
  install(main, side, tabs, native, lyricsTabIndex(page.tabs));
  updateLyrics(page);
}

export function installSidePanelLayout(): void {
  if (window.__musicRemoteSidePanel) return;
  window.__musicRemoteSidePanel = true;
  if (typeof document.getElementById !== 'function' || typeof document.querySelector !== 'function') return;
  addStyle();
  observeMealbarPromos();
  tick();
  document.addEventListener('yt-navigate-finish', tick, true);
  document.addEventListener('yt-page-data-updated', tick, true);
  setInterval(tick, 1000);
}
