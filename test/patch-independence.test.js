import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const read = path => readFileSync(path, 'utf8');

test('layout and remote are independently selectable and install only their own hooks', () => {
  const layout = read('android/overlay/TabletSplitLayoutPatch.kt');
  const remote = read('android/overlay/DesktopRemotePatch.kt');
  const installer = read('android/install.py');
  assert.match(layout, /name = "Tablet split layout"/);
  assert.match(layout, /default = false/);
  assert.match(layout, /dependsOn\(sharedExtensionPatch, settingsPatch, autoLyricsResources\)/);
  assert.match(layout, /installRemoteLayout\(\)/);
  assert.match(layout, /installAutoLyrics\(\)/);
  assert.doesNotMatch(layout, /dependsOn\([^)]*(desktopRemote|jamQueue)/);
  assert.match(remote, /default = false/);
  assert.match(remote, /installRemoteNativeUi\(desktopRemoteQueueAbi\)/);
  assert.match(remote, /installRemoteLyrics\(\)/);
  assert.match(remote, /installAutoLyrics\(\)/);
  assert.doesNotMatch(remote, /installRemoteLayout\(|dependsOn\([^)]*tabletSplit/);
  assert.match(installer, /desktopRemoteQueueAbi = queue/);
  assert.doesNotMatch(installer, /installRemoteLayout\(\)|installRemoteNativeUi\(queue\)|installRemoteLyrics\(\)/);
  // The layout runtime compiles in layout.test.js without any desktop/Jam stubs.
  assert.doesNotMatch(read('android/overlay/RemoteLayout.java'), /DesktopRemote|PhoneBridge|JamUI|JamClock/);
});

test('APK validation checks the selection matrix against actual native hooks', () => {
  const validator = read('android/validation/DesktopRemoteDeviceBuild.kt');
  assert.match(validator, /"neither", "layout", "remote", "both", "jam"/);
  assert.match(validator, /patch_remoteOriginalLayout/);
  assert.match(validator, /installsRemote == remote/);
  assert.match(validator, /patch_remoteLocalPersistence_/);
  assert.match(validator, /AutoLyrics;" &&/);
  assert.match(validator, /autoLyricsHooks == 1/);
});

test('car Home and player do not read the ADB test throttle setting', () => {
  assert.doesNotMatch(read('android/overlay/CarNativeHome.java'), /ingress_rate_limit_bytes_per_second/);
  assert.match(read('scripts/car-wifi-throttle.sh'), /ingress_rate_limit_bytes_per_second/);
});
