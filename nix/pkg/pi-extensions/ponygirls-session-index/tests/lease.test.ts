// The lease: one worker of a root indexes; another takes over when the holder is silent for the expiry and not
// before; a holder that is alive keeps it.
import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { join } from 'node:path';
import test from 'node:test';
import { partDocuments } from '../src/engine.ts';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';
import { LeaseLost } from '../src/catalogue.ts';
import { LEASE_EXPIRY_MILLISECONDS, LEASE_RENEWAL_MILLISECONDS, LIMITS, PASS_INTERVAL_MILLISECONDS, TIMES, type Control, type Limits, type Step } from '../src/indexer.ts';
import { openSessionIndex } from '../src/session-index.ts';
import { Corpus, ManualClock, NO_REDACTION, Random, append, bench, entries, header, stateOf, withScratch, write } from './support.ts';

const SMALL: Limits = { batchDocuments: 5, batchTextBytes: 4096, batchFileBytes: LIMITS.batchFileBytes };
const START = 1_000_000;

function corpusOf(scratch: string): { corpus: Corpus; paths: string[] } {
  const corpus = new Corpus(scratch);
  const random = new Random(21);
  const paths = [corpus.mainPath('--project--', 'one'), corpus.mainPath('--project--', 'two'), corpus.subagentPath('one', 'agent', 'three')];
  for (const [at, path] of paths.entries()) write(path, [header(['one', 'two', 'three'][at]!, scratch), ...entries(random, 1, 40)]);
  return { corpus, paths };
}

test('the defaults: a lease expires after 30 s without a renewal, is renewed every 5 s, and the files are looked at every 5 s', () => {
  assert.equal(LEASE_EXPIRY_MILLISECONDS, 30_000);
  assert.equal(LEASE_RENEWAL_MILLISECONDS, 5_000);
  assert.equal(PASS_INTERVAL_MILLISECONDS, 5_000);
  assert.deepEqual(TIMES, { leaseExpiry: 30_000, leaseRenewal: 5_000, passInterval: 5_000 });
});

test('a second worker gets the lease when the holder was silent for the expiry, and not a millisecond before', async () => {
  await withScratch(async (scratch) => {
    const { corpus } = corpusOf(scratch);
    const clock = new ManualClock(START);
    const root = join(scratch, 'index');
    const first = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'first' });
    const second = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'second' });
    try {
      assert.equal(first.indexer.acquire(), true);
      assert.equal(second.indexer.acquire(), false);
      await first.pass('everything');
      assert.deepEqual(first.index.catalogue.lease(), { holder: 'first', pid: process.pid, acquired: START, renewed: START, doing: 'starting' });

      // A worker without the lease writes nothing.
      const documents = partDocuments(first.index.conversation);
      append(corpusOf(scratch).paths[0]!, entries(new Random(22), 50, 5));
      await assert.rejects(second.pass('everything'), LeaseLost);
      assert.deepEqual(second.steps, []);
      assert.equal(partDocuments(first.index.conversation), documents);

      // The holder is killed: it renews no more.
      clock.advance(LEASE_EXPIRY_MILLISECONDS - 1);
      assert.equal(second.indexer.acquire(), false, 'not before the expiry');
      clock.advance(1);
      assert.equal(second.indexer.acquire(), true, 'at the expiry');
      assert.equal(second.index.catalogue.lease()!.holder, 'second');

      // The first worker, were it still there, could write nothing more.
      await assert.rejects(first.pass('everything'), LeaseLost);
      assert.equal(first.indexer.holding, false);
      assert.equal(first.indexer.acquire(), false);
      await second.pass('everything');
      assert.ok(second.index.catalogue.files().every((file) => file.seen !== null && file.seen.size === file.size), 'the second worker read what was appended');
    } finally {
      first.close();
      second.close();
    }
  });
});

test('a holder that is alive keeps the lease, however long', async () => {
  await withScratch(async (scratch) => {
    const { corpus } = corpusOf(scratch);
    const clock = new ManualClock(START);
    const root = join(scratch, 'index');
    const holder = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'holder' });
    const other = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'other' });
    try {
      assert.equal(holder.indexer.acquire(), true);
      for (let elapsed = 0; elapsed < 10 * LEASE_EXPIRY_MILLISECONDS; elapsed += LEASE_RENEWAL_MILLISECONDS) {
        await holder.pass('everything');
        assert.equal(other.indexer.acquire(), false);
        clock.advance(LEASE_RENEWAL_MILLISECONDS);
      }
      const lease = holder.index.catalogue.lease();
      assert.ok(lease !== null && lease.holder === 'holder' && lease.acquired === START && lease.renewed > START + 9 * LEASE_EXPIRY_MILLISECONDS);
      assert.equal(lease.doing, 'listing');
    } finally {
      holder.close();
      other.close();
    }
  });
});

test('two workers that run on one root: one indexes; when it falls silent the other takes over after the expiry and ends as one worker alone', async () => {
  await withScratch(async (scratch) => {
    const { corpus, paths } = corpusOf(scratch);
    const clock = new ManualClock(START);
    const root = join(scratch, 'index');
    const steps: Array<{ worker: string; step: Step; at: number }> = [];
    let lastRenewal = -1;
    let takenAt = -1;
    let appended = false;
    let stopSecond = false;
    let secondSleeps = 0;
    const first = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'first', limits: SMALL, observe: (step) => steps.push({ worker: 'first', step, at: clock.now() }) });
    const second = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'second', limits: SMALL, observe: (step) => steps.push({ worker: 'second', step, at: clock.now() }) });
    try {
      // The first worker's process stops for ever in the wait after its second look: its sleep never ends.
      let firstSleeps = 0;
      const firstControl: Control = {
        setting: () => 'everything', stopped: () => false,
        sleep: () => {
          firstSleeps += 1;
          if (firstSleeps < 3) return Promise.resolve();
          lastRenewal = first.index.catalogue.lease()!.renewed;
          return new Promise(() => {});
        },
      };
      // The second worker's sleeps are what moves the clock. It finds something to index once it holds the lease,
      // and is told to stop when it has indexed that.
      const secondControl: Control = {
        setting: () => 'everything', stopped: () => stopSecond,
        sleep: async (milliseconds) => {
          secondSleeps += 1;
          assert.ok(secondSleeps < 100, 'the second worker took over');
          if (second.indexer.holding && !appended) {
            takenAt = second.index.catalogue.lease()!.acquired;
            append(paths[1]!, entries(new Random(23), 50, 20));
            appended = true;
          } else if (appended) stopSecond = true;
          clock.advance(milliseconds);
          await Promise.resolve();
        },
      };
      void first.indexer.run(firstControl);
      await second.indexer.run(secondControl);

      const firstSteps = steps.filter((made) => made.worker === 'first');
      const secondSteps = steps.filter((made) => made.worker === 'second');
      assert.ok(firstSteps.length > 0 && secondSteps.filter((made) => made.step === 'advanced').length > 0);
      assert.ok(lastRenewal >= START);
      assert.ok(takenAt >= lastRenewal + LEASE_EXPIRY_MILLISECONDS, 'the second worker took the lease when the first one\'s had expired, not before');
      assert.ok(takenAt < lastRenewal + LEASE_EXPIRY_MILLISECONDS + PASS_INTERVAL_MILLISECONDS, 'and at its first try after that');
      assert.ok(Math.min(...secondSteps.map((made) => made.at)) >= takenAt);
      assert.ok(steps.indexOf(secondSteps[0]!) > steps.indexOf(firstSteps.at(-1)!), 'the two never indexed in turns');
      assert.equal(second.index.catalogue.lease(), null, 'a worker that is told to stop gives the lease back');

      const alone = bench({ root: join(scratch, 'alone'), agentDirectory: corpus.agentDirectory, holder: 'alone', limits: SMALL });
      try {
        assert.equal(alone.indexer.acquire(), true);
        await alone.pass('everything');
        alone.indexer.release();
        assert.deepEqual(stateOf(second.index, corpus), stateOf(alone.index, corpus));
      } finally {
        alone.close();
      }
    } finally {
      first.close();
      second.close();
    }
  });
});

test('a worker that loses the lease in the middle of a file stops, and the one that took it ends as one worker alone', async () => {
  await withScratch(async (scratch) => {
    const { corpus } = corpusOf(scratch);
    const clock = new ManualClock(START);
    const root = join(scratch, 'index');
    const second = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'second', limits: SMALL });
    let made = 0;
    let taken = -1;
    const first = bench({
      root, agentDirectory: corpus.agentDirectory, clock, holder: 'first', limits: SMALL,
      observe: (step) => {
        made += 1;
        // After the first worker's tenth record of a batch its process stands still beyond the expiry.
        if (step === 'advanced' && first.steps.filter((earlier) => earlier === 'advanced').length === 10 && taken < 0) {
          clock.advance(LEASE_EXPIRY_MILLISECONDS);
          assert.equal(second.indexer.acquire(), true);
          taken = made;
        }
      },
    });
    try {
      assert.equal(first.indexer.acquire(), true);
      await assert.rejects(first.pass('everything'), LeaseLost);
      assert.equal(made, taken, 'the first worker made no step after the other took the lease');
      await second.pass('everything');
      const alone = bench({ root: join(scratch, 'alone'), agentDirectory: corpus.agentDirectory, holder: 'alone', limits: SMALL });
      try {
        assert.equal(alone.indexer.acquire(), true);
        await alone.pass('everything');
        assert.deepEqual(stateOf(second.index, corpus), stateOf(alone.index, corpus));
      } finally {
        alone.close();
      }
    } finally {
      first.close();
      second.close();
    }
  });
});

test('a worker that lost the lease between the two puts of one batch writes into neither index again', async () => {
  await withScratch(async (scratch) => {
    const { corpus } = corpusOf(scratch);
    const clock = new ManualClock(START);
    const root = join(scratch, 'index');
    const second = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'second', limits: SMALL });
    let made = 0;
    let taken = -1;
    let activityThen = -1;
    const first = bench({
      root, agentDirectory: corpus.agentDirectory, clock, holder: 'first', limits: SMALL,
      observe: (step) => {
        made += 1;
        // The first worker's process stands still beyond the expiry right after it put a batch's conversation
        // parts: the next thing it does is to put that batch's activity parts, without a look at the catalogue between.
        if (step === 'conversation-put' && first.steps.filter((earlier) => earlier === 'conversation-put').length === 3 && taken < 0) {
          clock.advance(LEASE_EXPIRY_MILLISECONDS);
          assert.equal(second.indexer.acquire(), true);
          taken = made;
          activityThen = partDocuments(second.index.activity);
        }
      },
    });
    try {
      assert.equal(first.indexer.acquire(), true);
      await assert.rejects(first.pass('everything'), LeaseLost);
      assert.equal(made, taken, 'the first worker made no step after the other took the lease');
      assert.equal(partDocuments(second.index.activity), activityThen, 'and put nothing');
      assert.equal(first.indexer.holding, false);
      await second.pass('everything');
      const alone = bench({ root: join(scratch, 'alone'), agentDirectory: corpus.agentDirectory, holder: 'alone', limits: SMALL });
      try {
        assert.equal(alone.indexer.acquire(), true);
        await alone.pass('everything');
        assert.deepEqual(stateOf(second.index, corpus), stateOf(alone.index, corpus));
      } finally {
        alone.close();
      }
    } finally {
      first.close();
      second.close();
    }
  });
});

const run = promisify(execFile);
const WORKER = fileURLToPath(new URL('./killed-worker.ts', import.meta.url));
const SHORT_EXPIRY_MILLISECONDS = 1_500;
const CHILD_TIMEOUT_MILLISECONDS = 60_000;

test('two processes: the one that is killed leaves its lease, and the other takes it when it has expired and not before', async () => {
  await withScratch(async (scratch) => {
    const { corpus } = corpusOf(scratch);
    const root = join(scratch, 'index');
    const options = (holder: string): string => JSON.stringify({ times: { ...TIMES, leaseExpiry: SHORT_EXPIRY_MILLISECONDS }, limits: SMALL, holder });
    await assert.rejects(run(process.execPath, [WORKER, root, corpus.agentDirectory, 'everything', options('killed'), '7'], { timeout: CHILD_TIMEOUT_MILLISECONDS }), { signal: 'SIGKILL' });
    const index = openSessionIndex(root, NO_REDACTION);
    try {
      const left = index.catalogue.lease();
      assert.ok(left !== null && left.holder === 'killed', 'a killed worker leaves its lease behind');
      const next: { acquired: number } = JSON.parse((await run(process.execPath, [WORKER, root, corpus.agentDirectory, 'everything', options('next'), 'never'], { timeout: CHILD_TIMEOUT_MILLISECONDS })).stdout);
      assert.ok(next.acquired >= left.renewed + SHORT_EXPIRY_MILLISECONDS, 'the next worker took the lease no earlier than the expiry after the last renewal');
      assert.equal(index.catalogue.lease(), null);
      assert.equal(index.catalogue.files().length, 3);
    } finally {
      index.close();
    }
  });
});
