import { pairingPayload, pairingQr } from './pairing.js';
const api = globalThis.browser ?? globalThis.chrome;
const form = document.querySelector<HTMLFormElement>('#config'), status = document.querySelector<HTMLElement>('#status');
const port = document.querySelector<HTMLInputElement>('#port'), token = document.querySelector<HTMLInputElement>('#token');
const config = await api.storage.local.get(['port', 'bridgeToken', 'bridgeDraft', 'status', 'tabId', 'bridgeAddresses']);
const address = document.querySelector<HTMLInputElement>('#pair-address'), qr = document.querySelector<HTMLImageElement>('#pair-qr');
const pairStatus = document.querySelector<HTMLElement>('#pair-status');
const params = new URLSearchParams(globalThis.location.search);
const inTab = params.get('settings') === '1';
if (inTab) document.body.classList.add('settings-page');
const openTab = document.querySelector<HTMLButtonElement>('#open-tab');
openTab.hidden = inTab;
const requestedTab = params.get('targetTab');
const [activeTab] = await api.tabs.query({ active: true, currentWindow: true });
let targetTabId = requestedTab !== null && /^\d+$/.test(requestedTab) ? Number(requestedTab)
  : activeTab?.url?.startsWith('https://music.youtube.com/') ? activeTab.id : config.tabId;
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
  const tab = Number.isInteger(targetTabId) ? await api.tabs.get(targetTabId) : null;
  if (!tab?.url?.startsWith('https://music.youtube.com/')) throw new Error('Open the extension from the YouTube Music tab you want to control');
  return tab;
};
status.textContent = config.status || 'Not listening';
api.storage.onChanged.addListener((changes: any, area: string) => {
  if (area === 'local' && changes.status) status.textContent = changes.status.newValue || 'Not listening';
  if (area === 'local' && changes.bridgeAddresses && !address.value) address.value = changes.bridgeAddresses.newValue?.[0] || '';
  if (area === 'local' && ['port', 'bridgeToken', 'tabId'].some(key => key in changes)) hideQr();
});
document.querySelector<HTMLButtonElement>('#show-qr').onclick = async () => {
  hideQr();
  try {
    const active = await api.storage.local.get(['tabId', 'port', 'bridgeToken']);
    if (!Number.isInteger(active.tabId)) throw new Error('Start listening before pairing a phone');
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
    const tab = await targetTab(), url = new URL(api.runtime.getURL('popup.html'));
    url.searchParams.set('settings', '1'); url.searchParams.set('targetTab', String(tab.id));
    await api.tabs.create({ url: url.href });
  } catch (error) { status.textContent = error.message; }
};
form.addEventListener('submit', async event => {
  event.preventDefault();
  try {
    const value = Number(port.value), savedToken = token.value.trim();
    if (!Number.isInteger(value) || value < 1024 || value > 65535) throw new Error('Port must be 1024–65535');
    if (!/^[a-f0-9]{64}$/.test(savedToken)) throw new Error('Token must be 64 lowercase hex characters');
    const tab = await targetTab(), old = await api.storage.local.get('desktop');
    await api.storage.local.set({ port: value, bridgeToken: savedToken, tabId: tab.id, desktop: old.desktop || crypto.randomUUID() });
    await saveDraft(); targetTabId = tab.id;
    const response = await api.runtime.sendMessage({ type: 'connect', tabId: tab.id });
    if (!response?.ok) throw new Error(response?.error || 'Background connection did not respond');
    status.textContent = (await api.storage.local.get('status')).status || 'Listening';
  } catch (error) { status.textContent = error.message; }
});
document.querySelector<HTMLButtonElement>('#disconnect').onclick = async () => {
  hideQr();
  await api.storage.local.remove('tabId');
  await api.storage.local.set({ status: 'Not listening. Desktop audio is unchanged.' });
  status.textContent = 'Not listening. Desktop audio is unchanged.';
};
