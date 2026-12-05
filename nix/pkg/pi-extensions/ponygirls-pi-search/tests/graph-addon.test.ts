// The addon is loaded when a graph is opened, not when the package is imported.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { cpSync, mkdtempSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';

const SOURCES = new URL('../src', import.meta.url).pathname;

/** What a process does with a copy of the package from which the addon cannot be resolved: it uses the text half
 *  and the stored vectors, then opens a graph. It prints what it saw. */
const WITHOUT_THE_ADDON = `
import { createRequire } from 'node:module';
import { VectorGraphUnavailable, nodeGraphFiles, openSearchIndex, openVectorGraph, openVectors } from './src/index.ts';
let resolvable = true;
try { createRequire(import.meta.url).resolve('usearch'); } catch { resolvable = false; }
const index = openSearchIndex({ directory: null });
index.put({ key: 'k', digest: 'd', text: 'HTTPServer restart' });
const words = index.words('server', { kind: 'all' }, { limit: 1, offset: 0 }).total;
const literal = index.literalCandidates('restart', { kind: 'all' });
const vectors = openVectors(index, { id: 'space', dimensions: 2 });
vectors.put([{ chunk: vectors.missing(1)[0], vector: Float32Array.of(1, 2) }]);
const exact = vectors.exact(Float32Array.of(1, 2), 1, { kind: 'all' }).length;
let opened = 'a graph';
try { openVectorGraph(index, vectors, { clock: { now: () => 0 }, files: nodeGraphFiles }); } catch (error) {
  opened = error instanceof VectorGraphUnavailable ? error.name + ' caused by ' + error.cause.code : 'another error: ' + String(error);
}
console.log(JSON.stringify({ resolvable, words, literal: [...literal.keys], exact, opened }));
`;

test('where the addon cannot be resolved, the text half and the stored vectors work and opening a graph is a typed error', () => {
  const directory = realpathSync(mkdtempSync(join(tmpdir(), 'pi-search-no-addon-')));
  try {
    cpSync(SOURCES, join(directory, 'src'), { recursive: true });
    writeFileSync(join(directory, 'main.ts'), WITHOUT_THE_ADDON);
    const printed = execFileSync(process.execPath, ['main.ts'], { cwd: directory, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] });
    assert.deepEqual(JSON.parse(printed), { resolvable: false, words: 1, literal: ['k'], exact: 1, opened: 'VectorGraphUnavailable caused by MODULE_NOT_FOUND' });
  } finally {
    rmSync(directory, { recursive: true, force: true });
  }
});
