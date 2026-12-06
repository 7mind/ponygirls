// What is indexed: each of the three values gives exactly its documents, each change between two of them ends as a
// fresh build under the new one, and what the catalogue says of the change on the way is true.
import assert from 'node:assert/strict';
import { join } from 'node:path';
import test from 'node:test';
import { keyOf, groupOf } from '../src/keys.ts';
import { LIMITS, type Limits } from '../src/indexer.ts';
import { DEFAULT_SETTING, SETTINGS, activityWanted, type Origin, type Setting } from '../src/setting.ts';
import type { SessionIndex } from '../src/session-index.ts';
import { Corpus, MARKER, NO_REDACTION, Random, WHOLE_FILE, countedParts, entries, expectedDocuments, header, holdingBench, isConversation, stateOf, withScratch, write } from './support.ts';

const SMALL: Limits = { batchDocuments: 5, batchTextBytes: 4096, batchFileBytes: LIMITS.batchFileBytes };

function corpusOf(scratch: string): { corpus: Corpus; files: Array<{ path: string; origin: Origin }> } {
  const corpus = new Corpus(scratch);
  const random = new Random(31);
  const files: Array<{ path: string; origin: Origin }> = [];
  for (const session of ['one', 'two']) {
    files.push({ path: corpus.mainPath('--project--', session), origin: 'main' });
    write(files.at(-1)!.path, [header(session, scratch), ...entries(random, 1, 40)]);
    for (const agent of ['a', 'b']) {
      files.push({ path: corpus.subagentPath(session, agent, `${session}-${agent}`), origin: 'subagent' });
      write(files.at(-1)!.path, [header(`${session}-${agent}`, scratch), ...entries(random, 1, 40)]);
    }
  }
  return { corpus, files };
}

test('the three values, and the default', () => {
  assert.deepEqual(SETTINGS, ['conversation-and-main-activity', 'everything', 'conversation-only']);
  assert.equal(DEFAULT_SETTING, 'conversation-and-main-activity');
  assert.deepEqual(SETTINGS.map((setting) => [activityWanted(setting, 'main'), activityWanted(setting, 'subagent')]), [[true, false], [true, true], [false, false]]);
});

for (const setting of SETTINGS) {
  test(`${setting}: a build holds exactly the documents of the value`, async () => {
    await withScratch(async (scratch) => {
      const { corpus, files } = corpusOf(scratch);
      const made = holdingBench({ root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory, limits: SMALL });
      try {
        await made.pass(setting);
        const expected = expectedDocuments(corpus, files, setting, NO_REDACTION);
        const state = stateOf(made.index, corpus) as { conversation: string[]; activity: string[] };
        assert.deepEqual(state.conversation, expected.conversation);
        assert.deepEqual(state.activity, expected.activity);
        assert.ok(expected.conversation.length > 50);
        assert.equal(expected.activity.length > 0, setting !== 'conversation-only');
        assert.equal(made.index.catalogue.setting(), setting);
        assert.deepEqual(made.index.catalogue.progress(setting), { setting, unread: { files: 0, bytes: 0 }, activityMissing: { files: 0, bytes: 0 }, activityToRemove: 0, retired: 0 });
      } finally {
        made.close();
      }
    });
  });
}

/** What the catalogue claims of the activity under `setting`, checked against the index: every activity part
 *  before a file's activity offset is a document; a file that the catalogue says holds none has none; and the
 *  counts of the progress are those of the rows. */
function assertProgressTrue(index: SessionIndex, setting: Setting): { missing: number; toRemove: number } {
  const progress = index.catalogue.progress(setting);
  let missingBytes = 0, missingFiles = 0, toRemove = 0;
  for (const file of index.catalogue.files()) {
    const held = index.activity.literalCandidates(MARKER, { kind: 'groups', groups: new Set([groupOf(file.id)]) });
    assert.ok(held.kind === 'narrowed');
    if (file.activityOffset === null) assert.equal(held.keys.size, 0, 'a file that the catalogue says has no activity document has none');
    const claimed = file.activityOffset ?? 0;
    for (const part of countedParts(file.path, NO_REDACTION, WHOLE_FILE)) {
      if (isConversation(part.kind) || part.offset >= claimed) continue;
      assert.ok(held.keys.has(keyOf({ file: file.id, offset: part.offset, place: part.place })), 'an activity part before the activity offset is a document');
    }
    if (activityWanted(setting, file.origin)) {
      missingBytes += file.offset - claimed;
      if (claimed < file.offset) missingFiles += 1;
    } else if (file.activityOffset !== null) toRemove += 1;
  }
  assert.deepEqual(progress.activityMissing, { files: missingFiles, bytes: missingBytes });
  assert.equal(progress.activityToRemove, toRemove);
  return { missing: missingBytes, toRemove };
}

for (const from of SETTINGS) {
  for (const to of SETTINGS) {
    if (from === to) continue;
    test(`from ${from} to ${to}: ends as a fresh build under the new value, and the progress is true on the way`, async () => {
      await withScratch(async (scratch) => {
        const { corpus } = corpusOf(scratch);
        let watching = false;
        const seen: Array<{ missing: number; toRemove: number }> = [];
        const made = holdingBench({
          root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory, limits: SMALL,
          observe: () => { if (watching) seen.push(assertProgressTrue(made.index, to)); },
        });
        const fresh = holdingBench({ root: join(scratch, 'fresh'), agentDirectory: corpus.agentDirectory, limits: SMALL });
        try {
          await made.pass(from);
          const before = assertProgressTrue(made.index, to);
          assert.ok(before.missing > 0 || before.toRemove > 0, 'the change asks for something');
          watching = true;
          await made.pass(to);
          watching = false;
          assert.ok(seen.length > 4);
          assert.deepEqual(seen.at(-1), { missing: 0, toRemove: 0 });
          let earlier = before;
          for (const now of seen) {
            assert.ok(now.missing <= earlier.missing && now.toRemove <= earlier.toRemove, 'what is left only shrinks');
            earlier = now;
          }
          await fresh.pass(to);
          assert.deepEqual(stateOf(made.index, corpus), stateOf(fresh.index, corpus));
        } finally {
          made.close();
          fresh.close();
        }
      });
    });
  }
}
