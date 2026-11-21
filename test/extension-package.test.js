import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { readFile, stat, utimes } from 'node:fs/promises';

test('Firefox and Chromium packages have their supported backgrounds and readable manifests', async () => {
  execFileSync('python3', ['scripts/package-extension.py']);
  const source = JSON.parse(await readFile(new URL('../extension/manifest.json', import.meta.url)));
  for (const browser of ['firefox', 'chromium']) {
    const directory = new URL(`../build/extension/${browser}/`, import.meta.url);
    const manifest = JSON.parse(await readFile(new URL('manifest.json', directory)));
    assert.equal(manifest.version, source.version);
    assert.equal(manifest.background.type, 'module');
    const main = manifest.content_scripts.find(value => value.world === 'MAIN');
    assert.deepEqual(main.js, ['inactivity-main.js']);
    assert.equal(main.run_at, 'document_start');
    const policy = manifest.content_security_policy.extension_pages;
    assert.match(policy, /script-src 'self'/);
    assert.match(policy, /object-src 'none'/);
    assert.match(policy, /connect-src 'none'/);
    assert.equal(manifest.optional_host_permissions, undefined);
    if (browser === 'firefox') {
      assert.deepEqual(manifest.background.scripts, ['background.js']);
      assert.equal(manifest.background.service_worker, undefined);
      assert.ok(manifest.browser_specific_settings.gecko.id);
    } else {
      assert.equal(manifest.background.service_worker, 'background.js');
      assert.equal(manifest.background.scripts, undefined);
    }
    for (const file of ['manifest.json', 'adapter.js', 'background.js', 'native-bridge.js', 'heartbeat.js', 'popup.js', 'popup.html', 'popup.css', 'pairing.js', 'THIRD_PARTY_NOTICES.txt', 'inactivity.js', 'inactivity-main.js', 'sidepanel.js']) {
      assert.ok((await stat(new URL(file, directory))).mode & 0o004, `${file} is readable`);
    }
  }
});

test('extension archives are reproducible regardless of build file timestamps', async () => {
  execFileSync('python3', ['scripts/package-extension.py']);
  const archive = new URL('../build/extension/firefox.xpi', import.meta.url);
  const original = await readFile(archive);
  await utimes(new URL('../build/extension/firefox/manifest.json', import.meta.url),
    new Date('2020-01-02T03:04:05Z'), new Date('2020-01-02T03:04:05Z'));
  execFileSync('python3', ['scripts/package-extension.py']);
  assert.deepEqual(await readFile(archive), original);
});
