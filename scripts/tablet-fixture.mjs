/** Metadata-only desktop fixture; adb forward tcp:19863 tcp:9863 first. No audio. */
import { readFile, writeFile } from 'node:fs/promises';
const token = (await readFile('build/tablet-test-token', 'utf8')).trim();
const socket = new WebSocket('ws://127.0.0.1:19863/v1/ws');
const generation = crypto.randomUUID();
const tracks = [
  { id: '1', videoId: 'dQw4w9WgXcQ', title: 'Never Gonna Give You Up', artist: 'Rick Astley' },
  { id: '2', videoId: '9bZkp7q19f0', title: 'Gangnam Style', artist: 'PSY' },
];
let sequence = 0, current = 0, position = 30000, playing = false, timer;
function snapshot() {
  return { revision: `${generation}:1`, items: tracks.map((track, i) => ({ ...track, current: i === current })), autoplay: [],
    clock: { generation, sequence: ++sequence, videoId: tracks[current].videoId, position, duration: 240000,
      playing, speed: 1, playbackControl: true, sampledAt: Date.now() } };
}
function send(type, data = {}) { socket.send(JSON.stringify({ type, ...data })); }
socket.onopen = () => send('hello', { token, desktop: 'tablet-metadata-test' });
socket.onmessage = async event => {
  const message = JSON.parse(event.data);
  if (message.type === 'ready') {
    console.log('Authenticated tablet metadata fixture');
    timer = setInterval(async () => {
      try { current = Math.max(0, Math.min(tracks.length - 1, Number((await readFile('build/tablet-fixture-current', 'utf8')).trim()) || 0)); } catch {}
      send('state', { snapshot: snapshot(), sampleAgeMs: 0 });
    }, 1000);
    send('state', { snapshot: snapshot(), sampleAgeMs: 0 });
  } else if (message.type === 'command') {
    const command = message.command;
    if (command.op === 'PLAY') {
      if (command.videoId) {
        const index = tracks.findIndex(track => track.videoId === command.videoId);
        if (index >= 0) { current = index; await writeFile('build/tablet-fixture-current', String(current)); }
      }
      if (command.playing !== undefined) playing = command.playing;
    } else if (command.op === 'SEEK') position = command.position;
    console.log('Command:', command.op);
    send('ack', { result: { id: command.id, ok: true }, snapshot: snapshot(), sampleAgeMs: 0 });
  } else if (message.type === 'error') console.error(message.error);
};
socket.onclose = event => { clearInterval(timer); console.log('Closed', event.code, event.reason); };
process.on('SIGTERM', () => { clearInterval(timer); socket.close(); });
