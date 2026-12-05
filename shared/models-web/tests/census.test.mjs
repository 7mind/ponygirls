// The view's style sheet uses the design system's tokens only (shared/ui-web/README.md, "Rules"; its census).
// Run: node --test shared/models-web/tests/census.test.mjs
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

test('models.css passes the shared design-system census', () => {
  const census = fileURLToPath(new URL('../../ui-web/tests/census.mjs', import.meta.url));
  const css = fileURLToPath(new URL('../models.css', import.meta.url));
  const run = spawnSync(process.execPath, [census, css], { encoding: 'utf8' });
  assert.equal(run.status, 0, run.stdout + run.stderr);
  assert.match(run.stdout, /1 file\(s\) checked against tokens\.css — 0 violation\(s\)/);
});
