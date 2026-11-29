import { pairingPayload, pairingQr } from './pairing.js';
import { eligible } from './target-tab.js';
const api = globalThis.browser ?? globalThis.chrome;
const form = document.querySelector<HTMLFormElement>('#config'), status = document.querySelector<HTMLElement>('#status');
const port = document.querySelector<HTMLInputElement>('#port'), token = document.querySelector<HTMLInputElement>('#token');
const config = await api.storage.local.get(['port', 'bridgeToken', 'bridgeDraft', 'status', 'target', 'bridgeAddresses']);
const address = document.querySelector<HTMLInputElement>('#pair-address'), qr = document.querySelector<HTMLImageElement>('#pair-qr');
const pairStatus = document.querySelector<HTMLElement>('#pair-status');
const params = new URLSearchParams(globalThis.location.search);
const inTab = params.get('settings') === '1';
if (inTab) document.body.classList.add('settings-page');
const openTab = document.querySelector<HTMLButtonElement>('#open-tab');
openTab.hidden = inTab;
const requestedTab = params.get('targetTab');
const [activeTab] = await api.tabs.query({ active: true, currentWindow: true });
const target = document.querySelector<HTMLSelectElement>('#target');
const autoFallback = document.querySelector<HTMLInputElement>('#auto-fallback');
autoFallback.checked = config.target?.autoFallback !== false;
const initial = requestedTab !== null && /^\d+$/.test(requestedTab) ? Number(requestedTab)
  : eligible(activeTab) ? activeTab.id : undefined;
async function refreshTargets(preferred?: number) {
  const result = await api.runtime.sendMessage({ type: 'targets' });
  const selected = preferred ?? (target.value ? Number(target.value) : result.tabId);
  target.replaceChildren(new Option('Choose a tab', ''));
  for (const tab of result.tabs) {
    target.add(new Option(`${tab.label} — window ${tab.windowId}, tab ${tab.id}${tab.container && tab.container !== 'firefox-default' ? ` (${tab.container})` : ''}`, String(tab.id)));
  }
  target.value = result.tabs.some((tab: { id: number }) => tab.id === selected) ? String(selected) : '';
}
let secret = config.bridgeToken;
if (!/^[a-f0-9]{64}$/.test(secret || '')) {
  secret = [...crypto.getRandomValues(new Uint8Array(32))].map(value => value.toString(16).padStart(2, '0')).join('');
  await api.storage.local.set({ bridgeToken: secret });
}
port.value = String(config.bridgeDraft?.port ?? config.port ?? 9863);
token.value = config.bridgeDraft?.token ?? secret;
address.value = config.bridgeDraft?.address || config.bridgeAddresses?.[0] || '';
const hideQr = () => { qr.hidden = true; qr.removeAttribute('src'); };
const saveDraft = () => api.storage.local.set({ bridgeDraft: { port: port.value, token: token.value, address: address.value } });
for (const field of [port, token, address]) field.addEventListener('input', () => {
  hideQr();
  saveDraft().catch((error: Error) => { status.textContent = `Could not save fields: ${error.message}`; });
});
const targetTab = async () => {
  const tab = target.value ? await api.tabs.get(Number(target.value)).catch((): null => null) : null;
  if (!eligible(tab)) throw new Error('Choose an open YouTube Music tab');
  return tab;
};
status.textContent = config.status || 'Not listening';
await refreshTargets(initial).catch(error => { status.textContent = error.message; });
api.storage.onChanged.addListener((changes: any, area: string) => {
  if (area === 'local' && changes.status) {
    status.textContent = changes.status.newValue || 'Not listening';
    refreshTargets().catch(() => {});
  }
  if (area === 'local' && changes.bridgeAddresses && !address.value) address.value = changes.bridgeAddresses.newValue?.[0] || '';
  if (area === 'local' && ['port', 'bridgeToken', 'listening'].some(key => key in changes)) hideQr();
});
document.querySelector<HTMLButtonElement>('#show-qr').onclick = async () => {
  hideQr();
  try {
    const active = await api.storage.local.get(['listening', 'port', 'bridgeToken']);
    if (active.listening !== true) throw new Error('Start listening before pairing a phone');
    if (Number(port.value) !== active.port || token.value.trim() !== active.bridgeToken) throw new Error('Click Listen to apply the edited port/token first');
    const payload = pairingPayload(address.value, active.port, active.bridgeToken);
    qr.src = pairingQr(payload); qr.hidden = false;
    pairStatus.textContent = 'On the phone: Connection settings → Scan pairing QR. Treat this code like a password. Use trusted Wi-Fi or a VPN.';
    await saveDraft();
  } catch (error) { pairStatus.textContent = error.message; }
};
openTab.onclick = async () => {
  try {
    await saveDraft();
    const url = new URL(api.runtime.getURL('popup.html'));
    url.searchParams.set('settings', '1');
    if (target.value) url.searchParams.set('targetTab', target.value);
    await api.tabs.create({ url: url.href });
  } catch (error) { status.textContent = error.message; }
};
form.addEventListener('submit', async event => {
  event.preventDefault();
  try {
    const value = Number(port.value), savedToken = token.value.trim();
    if (!Number.isInteger(value) || value < 1024 || value > 65535) throw new Error('Port must be 1024–65535');
    if (!/^[a-f0-9]{64}$/.test(savedToken)) throw new Error('Token must be 64 lowercase hex characters');
    const tab = await targetTab();
    await saveDraft();
    const response = await api.runtime.sendMessage({ type: 'connect', tabId: tab.id, port: value, bridgeToken: savedToken, autoFallback: autoFallback.checked });
    if (!response?.ok) throw new Error(response?.error || 'Background connection did not respond');
    status.textContent = (await api.storage.local.get('status')).status || 'Listening';
  } catch (error) { status.textContent = error.message; }
});
document.querySelector<HTMLButtonElement>('#disconnect').onclick = async () => {
  hideQr();
  try {
    const reply = await api.runtime.sendMessage({ type: 'stop-listening' });
    if (!reply?.ok) throw new Error('Could not stop listening');
    status.textContent = 'Not listening. Desktop audio is unchanged.';
  } catch (error) { status.textContent = error.message; }
};
