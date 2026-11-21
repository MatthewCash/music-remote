import test from 'node:test';
import assert from 'node:assert/strict';
import { pageAdapter } from '../build/extension/chromium/adapter.js';

function mock() {
  let state = 2, position = 10;
  const items = [1, 2, 3].map(id => ({ queueItemId: `native-${id}`, playlistPanelVideoRenderer: { videoId: `abcdefghij${id}`, title: { runs: [{ text: `Song ${id}` }] }, selected: id === 1 } }));
  const data = { items, selectedItemIndex: 0 };
  const queue = {
    queue: { store: { store: { getState: () => ({ queue: data }) } } },
    dispatch(action) {
      if (action.type === 'SET_INDEX') data.selectedItemIndex = action.payload;
      if (action.type === 'REMOVE_ITEM') data.items.splice(action.payload, 1);
      if (action.type === 'MOVE_ITEM') data.items.splice(action.payload.toIndex, 0, data.items.splice(action.payload.fromIndex, 1)[0]);
    },
  };
  const player = {
    getPlayerState: () => state, getCurrentTime: () => position, getDuration: () => 100,
    getPlaybackRate: () => 1.5, getVideoData: () => ({ video_id: data.items[data.selectedItemIndex]?.playlistPanelVideoRenderer.videoId }),
    playVideo: () => { state = 1; }, pauseVideo: () => { state = 2; }, seekTo: value => { position = value; },
    nextVideo: () => { data.selectedItemIndex++; }, previousVideo: () => { data.selectedItemIndex--; }, addEventListener() {},
  };
  globalThis.window = { dispatchEvent() {} };
  globalThis.document = { querySelector: selector => selector === '#movie_player' ? player : queue };
  return { data, player };
}
test('adapter reports millisecond position, playback rate, pause/play, and buffering', async () => {
  const { player } = mock();
  let result = await pageAdapter([]);
  assert.equal(result.snapshot.clock.position, 10000);
  assert.equal(result.snapshot.clock.speed, 1.5);
  assert.equal(result.snapshot.clock.playing, false);
  player.playVideo();
  result = await pageAdapter([]);
  assert.equal(result.snapshot.clock.playing, true);
  assert.ok(result.snapshot.clock.sequence > 1);
  player.getPlayerState = () => 3;
  result = await pageAdapter([]);
  assert.equal(result.snapshot.clock.buffering, true);
  assert.equal(result.snapshot.clock.playing, false);
});

test('remote pause marks user intent before changing native playback', async () => {
  const { player } = mock();
  window.__musicRemoteInactivity = { pauseRequested: false };
  const first = (await pageAdapter([])).snapshot;
  const row = first.items.find(row => row.current);
  const command = { id: 'intent-pause', op: 'PLAY', ttlMs: 8000,
    item: row.id, videoId: row.videoId, playing: false };
  player.pauseVideo = () => {
    assert.equal(window.__musicRemoteInactivity.pauseRequested, true);
  };
  assert.equal((await pageAdapter([command])).results[0].ok, true);
  await pageAdapter([{ ...command, id: 'intent-play', playing: true }]);
  assert.equal(window.__musicRemoteInactivity.pauseRequested, false);
});
test('artist and album browse runs survive transport and square covers outrank padded video thumbnails', async () => {
  const { data } = mock();
  const row = data.items[0].playlistPanelVideoRenderer;
  row.longBylineText = { runs: [
    { text: 'Artist', navigationEndpoint: { browseEndpoint: { browseId: 'UCartist' } } },
    { text: ' • ' },
    { text: 'Album', navigationEndpoint: { browseEndpoint: { browseId: 'MPREb_album', params: 'ggM%3D' } } },
    { text: ' • 2026' },
  ] };
  row.thumbnail = { thumbnails: [
    { url: 'https://lh3.googleusercontent.com/cover', width: 544, height: 544 },
    { url: 'https://i.ytimg.com/vi/abcdefghij1/maxresdefault.jpg', width: 1280, height: 720 },
  ] };
  const result = (await pageAdapter([])).snapshot.items[0];
  assert.equal(result.artist, 'Artist • Album • 2026');
  assert.equal(result.byline[0].browseId, 'UCartist');
  assert.equal(result.byline[2].browseId, 'MPREb_album');
  assert.equal(result.byline[2].params, 'ggM%3D');
  assert.equal(result.thumbnail, 'https://lh3.googleusercontent.com/cover');
});
test('two-phone stale edits are rejected, duplicate video IDs have distinct stable row identities', async () => {
  const { data } = mock();
  data.items[1].playlistPanelVideoRenderer.videoId = data.items[0].playlistPanelVideoRenderer.videoId;
  const first = (await pageAdapter([])).snapshot;
  assert.notEqual(first.items[0].id, first.items[1].id);
  const moved = await pageAdapter([{ id: 'phone-a', op: 'MOVE', item: first.items[0].id, target: first.items[2].id, revision: first.revision, ttlMs: 8000 }]);
  assert.equal(moved.results[0].ok, true);
  assert.equal(moved.snapshot.items[2].id, first.items[0].id);
  const stale = await pageAdapter([{ id: 'phone-b', op: 'REMOVE', item: first.items[1].id, revision: first.revision, ttlMs: 8000 }]);
  assert.equal(stale.results[0].ok, false);
  assert.match(stale.results[0].error, /revision changed/);
  assert.equal(data.items.length, 3);
});
test('seek confirms the requested desktop position and replayed command IDs do not execute twice', async () => {
  const { player } = mock();
  const command = { id: 'seek-command', op: 'SEEK', videoId: 'abcdefghij1', position: 55000, ttlMs: 8000 };
  const result = await pageAdapter([command]);
  assert.equal(result.results[0].ok, true);
  assert.equal(result.snapshot.clock.position, 55000);
  player.seekTo(60);
  assert.equal((await pageAdapter([command])).snapshot.clock.position, 60000);
});

test('a stale selected index cannot freeze the phone on the old song after desktop navigation', async () => {
  const { data, player } = mock();
  data.selectedItemIndex = 0;
  player.getVideoData = () => ({ video_id: 'abcdefghij2' });
  const result = await pageAdapter([]);
  assert.equal(result.snapshot.clock.videoId, 'abcdefghij2');
  assert.equal(result.snapshot.items.find(row => row.current).videoId, 'abcdefghij2');
  assert.equal(result.snapshot.queuePending, false);
});

test('a newly playing song remains synchronized while its replacement queue loads', async () => {
  const { data, player } = mock();
  await pageAdapter([]);
  player.getVideoData = () => ({ video_id: 'newtrack123', title: 'New remote song', author: 'New artist' });
  let result = await pageAdapter([]);
  assert.equal(result.snapshot.queuePending, true);
  assert.equal(result.snapshot.items[0].current, true);
  assert.equal(result.snapshot.items[0].title, 'New remote song');
  assert.equal(result.snapshot.items[0].videoId, result.snapshot.clock.videoId);
  data.items = [{ queueItemId: 'new-native-id', playlistPanelVideoRenderer: { videoId: 'newtrack123', title: { simpleText: 'New remote song' } } }];
  result = await pageAdapter([]);
  assert.equal(result.snapshot.queuePending, false);
  assert.equal(result.snapshot.items[0].current, true);
});

test('loading snapshots retain known song metadata instead of showing a video ID or stale player-response title', async () => {
  const { data, player } = mock();
  data.items[1].playlistPanelVideoRenderer.longBylineText = { runs: [{ text: 'Known artist' }] };
  await pageAdapter([]);
  data.items = [];
  player.getVideoData = () => ({ video_id: 'abcdefghij2', title: 'abcdefghij2' });
  player.getPlayerResponse = () => ({ videoDetails: { videoId: 'abcdefghij1', title: 'Old song', author: 'Old artist' } });
  let snapshot = (await pageAdapter([])).snapshot;
  assert.equal(snapshot.items[0].title, 'Song 2');
  assert.equal(snapshot.items[0].artist, 'Known artist');
  assert.equal(snapshot.items[0].videoId, snapshot.clock.videoId);
  assert.equal(snapshot.queuePending, true);
  player.getVideoData = () => ({ video_id: 'unknown1234', title: 'unknown1234' });
  snapshot = (await pageAdapter([])).snapshot;
  assert.equal(snapshot.items[0].title, 'Loading…');
  assert.equal(snapshot.items[0].artist, '');
  player.getVideoData = () => ({ video_id: 'unknown1234', title: 'New title' });
  assert.equal((await pageAdapter([])).snapshot.items[0].title, 'New title');
  player.getVideoData = () => ({ video_id: 'unknown1234' });
  assert.equal((await pageAdapter([])).snapshot.items[0].title, 'New title');
});

test('queue continuation decorations do not block now-playing or queue updates', async () => {
  const { data } = mock();
  data.items.push({ continuationItemRenderer: {} });
  const result = await pageAdapter([]);
  assert.equal(result.snapshot.items.length, 3);
  assert.equal(result.snapshot.queuePending, false);
});

test('playlist Play navigates the desktop playlist with its native parameters and index', async () => {
  const { player } = mock();
  let endpoint, dispatched = 0, playlistId = '';
  const query = document.querySelector;
  document.querySelector = selector => selector === 'ytmusic-app' ? { dispatchEvent(event) {
    dispatched++; endpoint = event.detail.endpoint;
    setTimeout(() => { playlistId = endpoint.watchPlaylistEndpoint.playlistId; player.playVideo(); }, 15);
  } } : query(selector);
  player.getPlaylistId = () => playlistId;
  const command = { id: 'playlist-play', op: 'PLAY', playlistId: 'PLplaylist_123', index: 3, params: 'wAEB', ttlMs: 8000 };
  const result = await pageAdapter([command]);
  assert.equal(result.results[0].ok, true);
  assert.deepEqual(endpoint, { watchPlaylistEndpoint: { playlistId: 'PLplaylist_123', index: 3, params: 'wAEB' } });
  await pageAdapter([command]); assert.equal(dispatched, 1, 'duplicate request must not restart the playlist');
});

test('playing a song inside a playlist retains playlist context instead of creating a song-only queue', async () => {
  const { player } = mock();
  let endpoint;
  const query = document.querySelector;
  document.querySelector = selector => selector === 'ytmusic-app' ? { dispatchEvent(event) {
    endpoint = event.detail.endpoint; player.playVideo();
  } } : query(selector);
  player.getPlaylistId = () => 'PLplaylist_123';
  const result = await pageAdapter([{ id: 'playlist-song', op: 'PLAY', videoId: 'abcdefghij1', playlistId: 'PLplaylist_123', index: 0, ttlMs: 8000 }]);
  assert.equal(result.results[0].ok, true);
  assert.deepEqual(endpoint, { watchEndpoint: { videoId: 'abcdefghij1', playlistId: 'PLplaylist_123', index: 0 } });
});

test('playlist acknowledgement waits for the requested native playlist, not just any playing song', async () => {
  const { player } = mock(); player.playVideo();
  player.getPlaylistId = () => 'PLold';
  const query = document.querySelector;
  document.querySelector = selector => selector === 'ytmusic-app' ? { dispatchEvent() {} } : query(selector);
  const result = await pageAdapter([{ id: 'wrong-playlist', op: 'PLAY', playlistId: 'PLnew', ttlMs: 60 }]);
  assert.equal(result.results[0].ok, false);
  assert.match(result.results[0].error, /did not confirm/);
});

test('invalid playlist targets are rejected before navigation', async () => {
  mock(); let dispatched = false;
  const query = document.querySelector;
  document.querySelector = selector => selector === 'ytmusic-app' ? { dispatchEvent() { dispatched = true; } } : query(selector);
  for (const [index, extra] of [{ playlistId: 'https://evil.example/' }, { playlistId: 'PLvalid', index: -1 },
    { playlistId: 'PLvalid', params: 'invalid<script>' }].entries()) {
    const result = await pageAdapter([{ id: `bad-playlist-${index}`, op: 'PLAY', ttlMs: 8000, ...extra }]);
    assert.equal(result.results[0].ok, false);
  }
  assert.equal(dispatched, false);
});
