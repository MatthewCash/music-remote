import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';

test('tiny Python host validates stdio framing and only controls the default PipeWire sink', () => {
  const result = spawnSync('python3', ['-B', 'test/volume-helper.test.py'], { encoding: 'utf8', timeout: 15000 });
  assert.equal(result.status, 0, result.stderr);
});
