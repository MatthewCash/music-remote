import { build } from 'esbuild';
import { mkdir, readFile, writeFile, copyFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../', import.meta.url));
const manifest = JSON.parse(await readFile(new URL('../extension/manifest.json', import.meta.url)));
for (const browser of ['firefox', 'chromium']) {
  const outdir = `${root}build/extension/${browser}`;
  await mkdir(outdir, { recursive: true });
  // Preserve the adapter's self-contained function for scripting.executeScript.
  await build({ absWorkingDir: root, entryPoints: ['adapter', 'background', 'target-tab', 'native-bridge', 'heartbeat', 'inactivity', 'sidepanel'].map(name => `extension/${name}.ts`),
    outdir, bundle: false, format: 'esm', target: 'es2022' });
  await build({ absWorkingDir: root, entryPoints: ['extension/popup.ts', 'extension/pairing.ts'], outdir,
    bundle: true, platform: 'browser', format: 'esm', target: 'es2022', legalComments: 'eof' });
  await build({ absWorkingDir: root, entryPoints: ['extension/inactivity-main.ts'], outdir,
    bundle: true, format: 'iife', target: 'es2022' });
  const config = structuredClone(manifest);
  if (browser === 'firefox') {
    delete config.background.service_worker;
    config.permissions.push('sessions');
  }
  else { delete config.background.scripts; delete config.browser_specific_settings; }
  await writeFile(`${outdir}/manifest.json`, `${JSON.stringify(config, null, 2)}\n`, { mode: 0o644 });
  for (const file of ['popup.html', 'popup.css', 'THIRD_PARTY_NOTICES.txt']) await copyFile(`${root}extension/${file}`, `${outdir}/${file}`);
  console.log(`Built build/extension/${browser}/`);
}
