// Changes of a session file other than appends: each way Pi changes a file is noticed and the file indexed again; a
// file that is gone leaves no document; and the kind of change that the README says goes unnoticed does.
import assert from 'node:assert/strict';
import { appendFileSync, closeSync, openSync, readFileSync, renameSync, rmSync, statSync, truncateSync, utimesSync, writeFileSync, writeSync } from 'node:fs';
import { join } from 'node:path';
import test from 'node:test';
import { partDocuments } from '../src/engine.ts';
import { keyOf } from '../src/keys.ts';
import { HEAD_WINDOW_BYTES, TAIL_WINDOW_BYTES } from '../src/windows.ts';
import { Corpus, MARKER, NO_REDACTION, Random, WHOLE_FILE, countedParts, entries, header, holdingBench, lineOf, stateOf, toolResult, user, withScratch, write, type Bench, type Entry } from './support.ts';

interface Scene { readonly scratch: string; readonly corpus: Corpus; readonly path: string; readonly made: Bench; readonly entries: readonly Entry[] }

/** One indexed session file of a few dozen entries, longer than the two windows together, beside another session. */
async function withScene(body: (scene: Scene) => Promise<void>): Promise<void> {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    const path = corpus.mainPath('--project--', 'changing');
    const written = [header('changing', scratch), ...entries(new Random(5), 1, 60)];
    write(path, written);
    write(corpus.mainPath('--project--', 'bystander'), [header('bystander', scratch), ...entries(new Random(6), 1, 10)]);
    assert.ok(statSync(path).size > 3 * (HEAD_WINDOW_BYTES + TAIL_WINDOW_BYTES));
    const made = holdingBench({ root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory });
    try {
      await made.pass('everything');
      await body({ scratch, corpus, path, made, entries: written });
    } finally {
      made.close();
    }
  });
}

const keysOf = (scene: Scene): string[] => {
  const file = scene.made.index.catalogue.fileAt(scene.path);
  assert.ok(file !== null);
  return countedParts(scene.path, NO_REDACTION, WHOLE_FILE).map((part) => keyOf({ file: file.id, offset: part.offset, place: part.place }));
};

/** After a change that must be noticed: one pass gives the file a new id, leaves nothing readable under the old
 *  keys, and ends as a build that never saw the file before. */
async function assertIndexedAgain(scene: Scene, oldKeys: readonly string[], oldId: number): Promise<void> {
  const result = await scene.made.pass('everything');
  assert.deepEqual({ retired: result.retired, registered: result.registered }, { retired: 1, registered: 1 });
  const file = scene.made.index.catalogue.fileAt(scene.path);
  assert.ok(file !== null && file.id !== oldId);
  for (const key of oldKeys) {
    assert.equal(scene.made.index.read(key), null);
    assert.equal(scene.made.index.conversation.digestOf(key), null);
    assert.equal(scene.made.index.activity.digestOf(key), null);
  }
  const fresh = holdingBench({ root: join(scene.scratch, 'fresh'), agentDirectory: scene.corpus.agentDirectory });
  try {
    await fresh.pass('everything');
    assert.deepEqual(stateOf(scene.made.index, scene.corpus), stateOf(fresh.index, scene.corpus));
  } finally {
    fresh.close();
  }
}

/** The file system's clock is coarse: a change made within one of its ticks after a look would leave the size and
 *  both times as they were, and the worker would not look at the file at all. These tests are about what a look finds. */
function markChanged(path: string): void {
  const later = new Date(Date.now() + 60_000);
  utimesSync(path, later, later);
}

const idOf = (scene: Scene): number => scene.made.index.catalogue.fileAt(scene.path)!.id;

test('the rewrite of a file of an older format, in place, is noticed', async () => {
  for (const shorter of [false, true]) {
    await withScene(async (scene) => {
      const [oldKeys, oldId] = [keysOf(scene), idOf(scene)];
      // As Pi's session manager rewrites: the same file opened for writing, every entry written again.
      const rewritten = [{ ...scene.entries[0], version: 4 }, ...(shorter ? scene.entries.slice(1, 40) : [...scene.entries.slice(1), user(99, `${MARKER} one more`)])];
      const descriptor = openSync(scene.path, 'w');
      for (const entry of rewritten) writeSync(descriptor, lineOf(entry));
      closeSync(descriptor);
      assert.equal(statSync(scene.path).size < scene.made.index.catalogue.files().find((file) => file.id === oldId)!.offset, shorter);
      await assertIndexedAgain(scene, oldKeys, oldId);
    });
  }
});

test('a truncation after a failed write is noticed: alone, and when another entry was written over the place since', async () => {
  for (const writtenOver of [false, true]) {
    await withScene(async (scene) => {
      const before = statSync(scene.path).size;
      // The write that failed left a whole line, which a pass read.
      appendFileSync(scene.path, lineOf(toolResult(70, `${MARKER} the entry of the failed write`)));
      await scene.made.pass('everything');
      const [oldKeys, oldId] = [keysOf(scene), idOf(scene)];
      truncateSync(scene.path, before);
      if (writtenOver) {
        appendFileSync(scene.path, lineOf(toolResult(71, `${MARKER} another entry, longer than the one of the failed write was`)));
        assert.ok(statSync(scene.path).size > scene.made.index.catalogue.fileAt(scene.path)!.offset, 'the file is not shorter than what was read');
      }
      await assertIndexedAgain(scene, oldKeys, oldId);
    });
  }
});

test('the same bytes written again after a truncation are no change', async () => {
  await withScene(async (scene) => {
    const before = stateOf(scene.made.index, scene.corpus) as { files: Array<{ seen: unknown }> };
    const bytes = readFileSync(scene.path);
    truncateSync(scene.path, bytes.length - 200);
    appendFileSync(scene.path, bytes.subarray(bytes.length - 200));
    markChanged(scene.path);
    scene.made.steps.length = 0;
    const result = await scene.made.pass('everything');
    assert.deepEqual(scene.made.steps, ['settled'], 'the file was looked at, and nothing else was done');
    assert.deepEqual({ retired: result.retired, registered: result.registered, puts: result.puts }, { retired: 0, registered: 0, puts: 0 });
    const after = stateOf(scene.made.index, scene.corpus) as { files: Array<{ seen: unknown }> };
    for (const state of [before, after]) for (const file of state.files) file.seen = null;
    assert.deepEqual(after, before);
  });
});

test('another file at the path is noticed, also with the same bytes', async () => {
  await withScene(async (scene) => {
    const [oldKeys, oldId] = [keysOf(scene), idOf(scene)];
    writeFileSync(`${scene.path}.new`, readFileSync(scene.path));
    renameSync(`${scene.path}.new`, scene.path);
    await assertIndexedAgain(scene, oldKeys, oldId);
  });
});

test('a change of one byte inside either window is noticed', async () => {
  for (const place of ['head', 'tail'] as const) {
    await withScene(async (scene) => {
      const [oldKeys, oldId] = [keysOf(scene), idOf(scene)];
      const offset = scene.made.index.catalogue.fileAt(scene.path)!.offset;
      const size = statSync(scene.path).size;
      const descriptor = openSync(scene.path, 'r+');
      // The second byte of the file, or the last byte before the line feed that ends what was read.
      writeSync(descriptor, ' ', place === 'head' ? 1 : offset - 2);
      closeSync(descriptor);
      markChanged(scene.path);
      assert.equal(statSync(scene.path).size, size);
      const result = await scene.made.pass('everything');
      assert.deepEqual({ retired: result.retired }, { retired: 1 }, `a byte changed in the ${place} window`);
      for (const key of oldKeys) assert.equal(scene.made.index.read(key), null);
      assert.ok(scene.made.index.catalogue.fileAt(scene.path) === null || idOf(scene) !== oldId);
    });
  }
});

test('a file that is gone has no document left, and its row is gone', async () => {
  await withScene(async (scene) => {
    const [oldKeys, oldId] = [keysOf(scene), idOf(scene)];
    assert.ok(oldKeys.length > 50);
    rmSync(scene.path);
    const result = await scene.made.pass('everything');
    assert.deepEqual({ retired: result.retired, registered: result.registered }, { retired: 1, registered: 0 });
    assert.equal(scene.made.index.catalogue.fileAt(scene.path), null);
    assert.equal(scene.made.index.catalogue.file(oldId), null);
    assert.deepEqual(scene.made.index.catalogue.files().map((file) => file.session), ['bystander']);
    for (const key of oldKeys) {
      assert.equal(scene.made.index.conversation.digestOf(key), null);
      assert.equal(scene.made.index.activity.digestOf(key), null);
    }
    const left = countedParts(scene.corpus.mainPath('--project--', 'bystander'), NO_REDACTION, WHOLE_FILE).length;
    assert.equal(partDocuments(scene.made.index.conversation) + partDocuments(scene.made.index.activity), left);
    assert.deepEqual(scene.made.index.catalogue.progress('everything').retired, 0);
  });
});

test('what goes unnoticed: bytes changed in place between the two windows, the file as long as before', async () => {
  await withScene(async (scene) => {
    const file = scene.made.index.catalogue.fileAt(scene.path);
    assert.ok(file !== null);
    const parts = countedParts(scene.path, NO_REDACTION, WHOLE_FILE);
    // A part whose line lies wholly between the windows.
    const victim = parts.find((part) => part.offset > HEAD_WINDOW_BYTES && part.offset + 2 * part.text.length + 400 < file.offset - TAIL_WINDOW_BYTES && part.text.includes(' server '));
    assert.ok(victim !== undefined);
    const key = keyOf({ file: file.id, offset: victim.offset, place: victim.place });
    assert.equal(scene.made.index.read(key)!.text, victim.text);
    const bytes = readFileSync(scene.path);
    const at = bytes.indexOf(' server ', victim.offset);
    const descriptor = openSync(scene.path, 'r+');
    writeSync(descriptor, ' SERVER ', at);
    closeSync(descriptor);
    markChanged(scene.path);
    assert.equal(statSync(scene.path).size, bytes.length);

    const before = [scene.made.index.conversation.counts(), scene.made.index.activity.counts()];
    scene.made.steps.length = 0;
    const result = await scene.made.pass('everything');
    assert.deepEqual(scene.made.steps, ['settled'], 'the file was looked at: its windows were compared and found as they were');
    assert.deepEqual({ retired: result.retired, registered: result.registered, puts: result.puts }, { retired: 0, registered: 0, puts: 0 }, 'the change is not noticed');
    assert.equal(scene.made.index.catalogue.fileAt(scene.path)!.id, file.id);
    assert.deepEqual([scene.made.index.conversation.counts(), scene.made.index.activity.counts()], before, 'the index still holds the text that was there');
    // The text as indexed is no longer in the file: the key reads nothing back, never the changed text.
    assert.equal(scene.made.index.read(key), null);
  });
});
