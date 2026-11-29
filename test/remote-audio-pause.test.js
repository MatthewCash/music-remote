import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

test('remote service watches media starts and sends a guarded explicit pause', () => {
  const source = readFileSync('android/overlay/DesktopRemoteService.java', 'utf8');
  assert.match(source, /players > phoneMediaPlayers/);
  assert.match(source, /getUsage\(\) == AudioAttributes\.USAGE_MEDIA/);
  assert.match(source, /phoneMediaPlayers = mediaPlayers\(audio\.getActivePlaybackConfigurations\(\)\)/);
  assert.match(source, /registerAudioPlaybackCallback\(playback/);
  assert.match(source, /unregisterAudioPlaybackCallback\(playback/);
  assert.match(source, /!DesktopRemote\.active\(\)/);
  assert.match(source, /!session\.optBoolean\("online"\)/);
  assert.match(source, /!clock\.optBoolean\("playing"\)/);
  assert.match(source, /item\.optBoolean\("current"\)/);
  assert.match(source, /put\("playing", false\)/);
});
