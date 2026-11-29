import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

test('startup probe is bounded, checks online playback, and yields to manual mode changes', () => {
  const source = readFileSync('android/overlay/DesktopRemote.java', 'utf8');
  assert.match(source, /if \(configured\(\)\) \{[\s\S]*?startupProbe = true;[\s\S]*?PhoneBridge\.start\(/);
  assert.match(source, /session\.optBoolean\("online"\) && clock != null/);
  assert.match(source, /boolean playing = clock\.optBoolean\("playing"\);[\s\S]*?stopStartupProbe\(\);[\s\S]*?if \(playing\) mode\(true\)/);
  assert.match(source, /postDelayed\(\(\) -> stopStartupProbe\(\), 8000\)/);
  assert.match(source, /private static void mode\(boolean value\) \{\s*stopStartupProbe\(\);/);
  assert.match(source, /if \(startupProbe && generation == epoch\)/);
});
