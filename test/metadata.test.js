import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync } from 'node:fs';

test('artwork padding and restricted native metadata navigation regressions', () => {
  mkdirSync('build/test/metadata', { recursive: true });
  execFileSync('javac', ['-d', 'build/test/metadata', 'android/overlay/CoverCrop.java', 'android/overlay/RemoteBrowse.java',
    'vendor/morphe-ws/extensions/music/src/main/java/app/morphe/extension/music/patches/jam/QueueCommand.java', 'test/MetadataHarness.java']);
  assert.match(execFileSync('java', ['-cp', 'build/test/metadata', 'app.morphe.extension.music.patches.jam.MetadataHarness'], { encoding: 'utf8' }), /PASS/);
});
