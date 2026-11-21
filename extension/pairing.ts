import QRCode from 'qrcode';

export function pairingPayload(address: string, port: number, token: string): string {
  if (!/^[a-f0-9]{64}$/.test(token)) throw new Error('Save a valid PC pairing token first');
  const url = new URL(address.trim());
  if (!['ws:', 'wss:'].includes(url.protocol) || !url.hostname || url.username || url.password || url.search || url.hash
      || !['', '/', '/v1/ws'].includes(url.pathname) || address.length > 512) {
    throw new Error('Use ws://PC-address:9863 or wss://PC-address');
  }
  const explicitPort = address.trim().match(/^ws:\/\/(?:\[[^\]]+\]|[^/:]+):(\d+)(?:\/|$)/i)?.[1];
  if (url.protocol === 'ws:' && explicitPort && Number(explicitPort) !== port) throw new Error('Pairing address must use the listening port');
  if (url.protocol === 'ws:' && !url.port) url.port = String(port);
  url.pathname = '/v1/ws';
  return JSON.stringify({ type: 'music-remote-pair', version: 1, url: url.href, token });
}

/** Only integer QR modules enter the SVG; never interpolate credential text into markup. */
export function pairingQr(payload: string) {
  const { modules } = QRCode.create(payload, { errorCorrectionLevel: 'M' });
  const side = modules.size + 8;
  let path = '';
  for (let y = 0; y < modules.size; y++) for (let x = 0; x < modules.size; x++) {
    if (modules.data[y * modules.size + x]) path += `M${x + 4} ${y + 4}h1v1h-1z`;
  }
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${side} ${side}" shape-rendering="crispEdges"><path fill="white" d="M0 0h${side}v${side}H0z"/><path fill="black" d="${path}"/></svg>`;
  return `data:image/svg+xml,${encodeURIComponent(svg)}`;
}
