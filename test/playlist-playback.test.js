import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';

test('native playlist Play endpoints preserve playlist, index, and parameters without requiring a song', () => {
  const root = 'build/test/playlist-playback';
  mkdirSync(root, { recursive: true });
  const codec = readFileSync('vendor/morphe-lyrics/extensions/music/src/main/java/app/morphe/extension/music/patches/jam/QueueCommand.java', 'utf8')
    .replace('private static Object find(', 'static Object find(')
    .replace('private static byte[] field(', 'static byte[] field(');
  writeFileSync(`${root}/QueueCommand.java`, codec);
  execFileSync('javac', ['-d', root, `${root}/QueueCommand.java`, 'android/overlay/RemotePlayback.java', 'test/RemotePlaybackHarness.java']);
  assert.match(execFileSync('java', ['-cp', root, 'app.morphe.extension.music.patches.jam.RemotePlaybackHarness'], { encoding: 'utf8' }), /PASS/);
});

test('playlist interception is remote-only and precedes the legacy single-song path', () => {
  const installer = readFileSync('android/install.py', 'utf8');
  assert.match(installer, /if \(DesktopRemote.offerPlayback\(bytes\)\) return true;\\n        String video = QueueCommand.watchVideo/);
  const desktop = readFileSync('android/overlay/DesktopRemote.java', 'utf8');
  assert.match(desktop, /boolean offerPlayback\(byte\[\] bytes\) \{\s*if \(!active\(\)\) return false/);
  assert.match(desktop, /command.put\("playlistId", target.playlistId\)/);
  assert.match(desktop, /command.put\("params", target.params\)/);
});
