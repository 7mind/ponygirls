// A worker that is told to stop, or that fails: it hears a stop in every loop that can last, also while it removes
// documents, and what it leaves the next worker finishes; a pass that fails is recorded and the lease given up.
import assert from 'node:assert/strict';
import { openSearchIndex } from '@ponygirls/pi-search';
import { rmSync } from 'node:fs';
import { join } from 'node:path';
import test from 'node:test';
import { partDocuments } from '../src/engine.ts';
import { LIMITS, TIMES, type Control, type Limits, type Step } from '../src/indexer.ts';
import type { Redaction } from '../src/redaction.ts';
import { INDEX_DIRECTORIES } from '../src/session-index.ts';
import type { Setting } from '../src/setting.ts';
import { Corpus, ManualClock, NO_REDACTION, Random, bench, entries, header, holdingBench, stateOf, withScratch, write } from './support.ts';

const SMALL: Limits = { batchDocuments: 5, batchTextBytes: 4096, batchFileBytes: LIMITS.batchFileBytes };

function corpusOf(scratch: string): Corpus {
  const corpus = new Corpus(scratch);
  const random = new Random(61);
  for (const session of ['one', 'two', 'three']) write(corpus.mainPath('--project--', session), [header(session, scratch), ...entries(random, 1, 400)]);
  write(corpus.subagentPath('one', 'agent', 'four'), [header('four', scratch), ...entries(random, 1, 150)]);
  return corpus;
}

/** What makes a worker remove many documents, and what it must end as. */
const REMOVALS: ReadonlyArray<{ readonly name: string; readonly setting: Setting; readonly redaction: Redaction; readonly change: (corpus: Corpus) => void }> = [
  { name: 'the setting leaves the activity out', setting: 'conversation-only', redaction: NO_REDACTION, change: () => {} },
  { name: 'the rules of the texts are others', setting: 'everything', redaction: { ...NO_REDACTION, identity: 'others' }, change: () => {} },
  { name: 'a file is gone', setting: 'everything', redaction: NO_REDACTION, change: (corpus) => rmSync(corpus.mainPath('--project--', 'two')) },
];

for (const removal of REMOVALS) {
  test(`${removal.name}: the worker lets its process hear between any two removals, stops there when told to, and the next worker finishes`, async () => {
    await withScratch(async (scratch) => {
      const corpus = corpusOf(scratch);
      const root = join(scratch, 'index');
      const built = holdingBench({ root, agentDirectory: corpus.agentDirectory, limits: SMALL });
      await built.pass('everything');
      built.indexer.release();
      built.close();
      removal.change(corpus);

      // What the worker does, with each time it let its process hear: a stop reaches a process only there.
      const log: Array<Step | 'breath'> = [];
      let stopAfterRemovals = 3;
      let stopped = false;
      const worker = holdingBench({
        root, agentDirectory: corpus.agentDirectory, limits: SMALL, redaction: removal.redaction, holder: 'second',
        observe: (step) => log.push(step),
        breathe: async () => { log.push('breath'); if (log.filter((step) => step === 'removed').length >= stopAfterRemovals) stopped = true; },
      });
      try {
        const control = { stopped: () => stopped };
        const first = await worker.indexer.pass(removal.setting, control);
        assert.equal(first.complete, false);
        assert.equal(log.filter((step) => step === 'removed').length, 3, 'it stopped at the removal after which it was told to');
        assert.equal(log.at(-1), 'breath');

        // Told to go on, it removes the rest: many calls, and its process hears after each.
        stopped = false;
        stopAfterRemovals = Number.MAX_SAFE_INTEGER;
        log.length = 0;
        const second = await worker.indexer.pass(removal.setting, control);
        assert.equal(second.complete, true);
        const removals = log.flatMap((step, at) => step === 'removed' ? [at] : []);
        assert.ok(removals.length > 8, 'the removal took many calls');
        for (const at of removals) assert.equal(log[at + 1], 'breath', 'the process hears after every removal');

        const fresh = holdingBench({ root: join(scratch, 'fresh'), agentDirectory: corpus.agentDirectory, limits: SMALL, redaction: removal.redaction });
        try {
          await fresh.pass(removal.setting);
          assert.deepEqual(stateOf(worker.index, corpus), stateOf(fresh.index, corpus));
        } finally {
          fresh.close();
        }
      } finally {
        worker.close();
      }
    });
  });
}

test('a worker hears between two files that have nothing to read', async () => {
  await withScratch(async (scratch) => {
    const corpus = corpusOf(scratch);
    const log: Array<Step | 'breath'> = [];
    const worker = holdingBench({ root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory, observe: (step) => log.push(step), breathe: async () => { log.push('breath'); } });
    try {
      await worker.pass('conversation-only');
      // Under the new setting three files gain their activity and each is one batch: a step for each, and a breath.
      log.length = 0;
      await worker.pass('conversation-and-main-activity');
      assert.equal(log.filter((step) => step === 'settled').length, 3);
      for (const [at, step] of log.entries()) if (step === 'settled') assert.equal(log[at + 1], 'breath');
    } finally {
      worker.close();
    }
  });
});

test('a pass that fails is recorded, the lease is given up meanwhile, and the worker tries again', async () => {
  await withScratch(async (scratch) => {
    const corpus = corpusOf(scratch);
    const clock = new ManualClock(1_000_000);
    let failing = true;
    let sleeps = 0;
    const leaseWhileItWaited: Array<string | null> = [];
    const worker = bench({ root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory, clock, observe: () => { if (failing) throw new Error('the pass failed'); } });
    try {
      const control: Control = {
        setting: () => 'everything',
        stopped: () => sleeps >= 2,
        sleep: async (milliseconds) => {
          sleeps += 1;
          leaseWhileItWaited.push(worker.index.catalogue.lease()?.holder ?? null);
          failing = false;
          clock.advance(milliseconds);
        },
      };
      await worker.indexer.run(control);
      assert.deepEqual(leaseWhileItWaited, [null, 'worker-one'], 'no lease after the pass that failed; the lease again after the pass that did not');
      const failure = worker.index.catalogue.failure();
      assert.ok(failure !== null && failure.text === 'Error: the pass failed' && failure.at === 1_000_000);
      assert.equal(worker.index.catalogue.files().length, 4);
      assert.ok(partDocuments(worker.index.conversation) > 100);
      assert.equal(worker.index.catalogue.lease(), null);
      assert.equal(TIMES.passInterval, 5_000);
    } finally {
      worker.close();
    }
  });
});

test('an index that was emptied, or is gone, is noticed by the worker that takes the lease, and built again', async () => {
  for (const loss of ['emptied', 'gone'] as const) {
    await withScratch(async (scratch) => {
      const corpus = corpusOf(scratch);
      const root = join(scratch, 'index');
      const built = holdingBench({ root, agentDirectory: corpus.agentDirectory });
      await built.pass('everything');
      const before = stateOf(built.index, corpus);
      built.indexer.release();
      built.close();

      // The engine empties the text half of an index of other versions; here its documents are removed one group
      // at a time and the writer's name with them, or the directory is taken away.
      const directory = join(root, INDEX_DIRECTORIES.activity);
      if (loss === 'gone') rmSync(directory, { recursive: true });
      else {
        const index = openSearchIndex({ directory });
        for (let group = 1; group <= 4; group++) while (index.removeGroup(String(group)).more) { /* until none is left */ }
        assert.equal(index.remove('holder'), true);
        assert.equal(index.counts().documents, 0);
        index.close();
      }

      const next = holdingBench({ root, agentDirectory: corpus.agentDirectory, holder: 'next' });
      try {
        assert.equal(next.index.catalogue.files().length, 0, 'every file is to be read again');
        const result = await next.pass('everything');
        assert.deepEqual({ registered: result.registered, retired: result.retired }, { registered: 4, retired: 0 });
        assert.deepEqual(stateOf(next.index, corpus), before);
      } finally {
        next.close();
      }
    });
  }
});
