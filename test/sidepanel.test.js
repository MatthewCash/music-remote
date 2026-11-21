import test from 'node:test';
import assert from 'node:assert/strict';
import { isLyricsTabData, lyricsTabIndex } from '../build/extension/chromium/sidepanel.js';

test('lyrics tab matching uses endpoint page type and falls back to title', () => {
  assert.equal(isLyricsTabData({
    title: 'Paroles',
    endpoint: { browseEndpoint: { browseEndpointContextSupportedConfigs: {
      browseEndpointContextMusicConfig: { pageType: 'MUSIC_PAGE_TYPE_TRACK_LYRICS' },
    } } },
  }), true);
  assert.equal(isLyricsTabData({ title: 'Lyrics' }), true);
  assert.equal(isLyricsTabData({ title: 'Related' }), false);
  assert.equal(lyricsTabIndex([
    { tabRenderer: { title: 'Up next' } },
    { tabRenderer: { title: 'Paroles', endpoint: { browseEndpoint: {
      browseEndpointContextSupportedConfigs: { browseEndpointContextMusicConfig: {
        pageType: 'MUSIC_PAGE_TYPE_TRACK_LYRICS',
      } },
    } } } },
  ]), 1);
  assert.equal(lyricsTabIndex([{ tabRenderer: { title: 'Up next' } }]), -1);
});
