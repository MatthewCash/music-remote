import test from 'node:test';
import assert from 'node:assert/strict';
import { pairingPayload, pairingQr } from '../build/extension/chromium/pairing.js';

test('versioned pairing payload includes only the PC URL and token', () => {
  const value = JSON.parse(pairingPayload('ws://192.168.0.10:9863', 9863, 'a'.repeat(64)));
  assert.deepEqual(value, { type: 'music-remote-pair', version: 1, url: 'ws://192.168.0.10:9863/v1/ws', token: 'a'.repeat(64) });
  assert.equal(JSON.parse(pairingPayload('wss://pc.example', 9863, 'a'.repeat(64))).url, 'wss://pc.example/v1/ws');
  assert.equal(JSON.parse(pairingPayload('ws://pc.example', 12345, 'a'.repeat(64))).url, 'ws://pc.example:12345/v1/ws');
});
test('pairing rejects credentials in URLs, extra paths, wrong ports, and malformed tokens', () => {
  for (const url of ['http://pc:9863', 'javascript:alert(1)', 'ws://user:password@pc:9863', 'ws://pc:9863/v2/ws', 'ws://pc:9863/?token=secret', 'ws://pc:9864', 'ws://pc:80', 'ws://pc:9863/#fragment']) {
    assert.throws(() => pairingPayload(url, 9863, 'a'.repeat(64)));
  }
  assert.throws(() => pairingPayload('ws://pc:9863', 9863, 'wrong'));
});
test('QR image has a four-module quiet zone and contains no raw token or external references', () => {
  const uri = pairingQr(pairingPayload('ws://pc:9863', 9863, 'a'.repeat(64)));
  const svg = decodeURIComponent(uri.split(',')[1]);
  assert.match(svg, /shape-rendering="crispEdges"/);
  assert.match(svg, /M4 4h1v1h-1z/);
  assert.ok(!svg.includes('a'.repeat(64))); assert.doesNotMatch(svg, /href=|script|foreignObject/);
});
