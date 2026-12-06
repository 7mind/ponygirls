// Arriving at the same index: in one pass, in many passes while files grow, and with the worker killed after each
// of its steps and started again.
import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { appendFileSync, cpSync, rmSync, truncateSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';
import { LIMITS, TIMES, type Limits, type Step } from '../src/indexer.ts';
import { openSessionIndex } from '../src/session-index.ts';
import type { Origin, Setting } from '../src/setting.ts';
import { Corpus, MARKER, NO_REDACTION, Random, append, entries, expectedDocuments, header, holdingBench, lineOf, stateOf, user, withScratch, write, type Entry } from './support.ts';

/** Small batches, so that a file is read in many. */
const SMALL: Limits = { batchDocuments: 5, batchTextBytes: 4096, batchFileBytes: LIMITS.batchFileBytes };
const SEEDS = [1, 2, 3];

interface Planned { readonly path: string; readonly origin: Origin; readonly entries: readonly Entry[] }

function plan(corpus: Corpus, scratch: string, seed: number): Planned[] {
  const random = new Random(seed);
  const files: Planned[] = [];
  for (let main = 0; main < 3; main++) {
    const session = `main-${seed}-${main}`;
    files.push({ path: corpus.mainPath(`--project-${main % 2}--`, session), origin: 'main', entries: [header(session, scratch), ...entries(random, 1, 10 + random.below(40))] });
    for (let agent = 0; agent < main; agent++) {
      const child = `sub-${seed}-${main}-${agent}`;
      files.push({ path: corpus.subagentPath(session, `agent-${agent}`, child), origin: 'subagent', entries: [header(child, scratch), ...entries(random, 1, 5 + random.below(30))] });
    }
  }
  return files;
}

for (const seed of SEEDS) {
  test(`seed ${seed}: one pass holds exactly the parts that a count without the reader finds, and a second pass puts nothing`, async () => {
    await withScratch(async (scratch) => {
      const corpus = new Corpus(scratch);
      const files = plan(corpus, scratch, seed);
      for (const file of files) write(file.path, file.entries);
      const made = holdingBench({ root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory, limits: SMALL });
      try {
        const first = await made.pass('everything');
        const expected = expectedDocuments(corpus, files, 'everything', NO_REDACTION);
        const state = stateOf(made.index, corpus) as { conversation: string[]; activity: string[] };
        assert.deepEqual(state.conversation, expected.conversation);
        assert.deepEqual(state.activity, expected.activity);
        assert.equal(first.puts, expected.conversation.length + expected.activity.length);
        assert.ok(made.steps.filter((step) => step === 'advanced').length > files.length, 'files were read in several batches');

        made.steps.length = 0;
        const second = await made.pass('everything');
        assert.deepEqual({ puts: second.puts, registered: second.registered, retired: second.retired }, { puts: 0, registered: 0, retired: 0 });
        assert.deepEqual(made.steps, [], 'a pass over an unchanged corpus changes nothing');
        assert.deepEqual(stateOf(made.index, corpus), state);
      } finally {
        made.close();
      }
    });
  });

  test(`seed ${seed}: many passes while files appear and grow end as one pass over the final files`, async () => {
    await withScratch(async (scratch) => {
      const corpus = new Corpus(scratch);
      const files = plan(corpus, scratch, seed);
      const random = new Random(seed + 100);
      const growing = holdingBench({ root: join(scratch, 'growing'), agentDirectory: corpus.agentDirectory, limits: SMALL });
      try {
        const written = files.map(() => 0);
        let puts = 0;
        for (let round = 0; written.some((count, at) => count < files[at]!.entries.length); round++) {
          for (const [at, file] of files.entries()) {
            // A file appears in a round of its own choosing, and then grows by a few entries a round.
            if (written[at] === 0 && random.below(3) !== 0) continue;
            const next = Math.min(file.entries.length, written[at]! + 1 + random.below(8));
            const lines = file.entries.slice(written[at]!, next).map(lineOf).join('');
            written[at] = next;
            // Sometimes the last entry is written in two halves, with a pass between them.
            const cut = random.below(3) === 0 ? lines.length - 1 - random.below(Math.min(40, lines.length - 1)) : lines.length;
            appendFileSync(file.path, lines.slice(0, cut));
            if (cut < lines.length) {
              puts += (await growing.pass('everything')).puts;
              appendFileSync(file.path, lines.slice(cut));
            }
          }
          puts += (await growing.pass('everything')).puts;
          assert.ok(round < 1000);
        }
        const once = holdingBench({ root: join(scratch, 'once'), agentDirectory: corpus.agentDirectory, limits: SMALL });
        try {
          const result = await once.pass('everything');
          assert.deepEqual(stateOf(growing.index, corpus), stateOf(once.index, corpus));
          assert.equal(puts, result.puts, 'no part was put twice on the way');
        } finally {
          once.close();
        }
      } finally {
        growing.close();
      }
    });
  });
}

const run = promisify(execFile);
const WORKER = fileURLToPath(new URL('./killed-worker.ts', import.meta.url));
const CHILD_TIMEOUT_MILLISECONDS = 60_000;
const AT_ONCE = 8;
/** The killed worker's lease is taken over when it has expired: the test waits a short expiry, not the default. */
const OPTIONS = JSON.stringify({ times: { ...TIMES, leaseExpiry: 20 }, limits: SMALL, holder: 'worker' });
const worker = (root: string, agentDirectory: string, setting: Setting, dieAt: string, holder: string) =>
  run(process.execPath, [WORKER, root, agentDirectory, setting, OPTIONS.replace('"worker"', JSON.stringify(holder)), dieAt], { timeout: CHILD_TIMEOUT_MILLISECONDS });

test('the worker killed after each of its steps and started again ends as the worker that was not killed', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    const files = plan(corpus, scratch, 11);
    for (const file of files) write(file.path, file.entries.slice(0, Math.ceil(file.entries.length / 2)));
    const base = join(scratch, 'base');
    await worker(base, corpus.agentDirectory, 'everything', 'never', 'first');

    // What the second worker finds: files grown, one gone, one changed at its start, one new, and another setting,
    // so that its steps are of every kind.
    for (const file of files.slice(3)) append(file.path, file.entries.slice(Math.ceil(file.entries.length / 2)));
    rmSync(files[1]!.path);
    truncateSync(files[2]!.path, 0);
    write(files[2]!.path, [header('rewritten', scratch), user(1, `${MARKER} written again`), ...files[2]!.entries.slice(1)]);
    writeFileSync(corpus.mainPath('--project-9--', 'new'), [header('new', scratch), ...entries(new Random(12), 1, 12)].map(lineOf).join(''));

    const reference = join(scratch, 'reference');
    cpSync(base, reference, { recursive: true });
    const { steps }: { steps: Step[] } = JSON.parse((await worker(reference, corpus.agentDirectory, 'conversation-and-main-activity', 'never', 'second')).stdout);
    const kinds: Step[] = ['state', 'registered', 'retired', 'removed', 'forgotten', 'activity-claimed', 'activity-released', 'conversation-put', 'activity-put', 'advanced', 'settled'];
    assert.deepEqual([...new Set(steps)].sort(), [...kinds].sort(), 'the worker that is killed makes steps of every kind');
    const referenceIndex = openSessionIndex(reference, NO_REDACTION);
    const expected = stateOf(referenceIndex, corpus);
    referenceIndex.close();

    const killedAfter = async (step: number): Promise<void> => {
      const root = join(scratch, `killed-${step}`);
      cpSync(base, root, { recursive: true });
      await assert.rejects(worker(root, corpus.agentDirectory, 'conversation-and-main-activity', String(step), 'second'), { signal: 'SIGKILL' });
      await worker(root, corpus.agentDirectory, 'conversation-and-main-activity', 'never', 'third');
      const index = openSessionIndex(root, NO_REDACTION);
      try {
        assert.deepEqual(stateOf(index, corpus), expected, `killed after step ${step} (${steps[step - 1]})`);
      } finally {
        index.close();
      }
      rmSync(root, { recursive: true });
    };
    for (let from = 1; from <= steps.length; from += AT_ONCE) {
      await Promise.all(Array.from({ length: Math.min(AT_ONCE, steps.length - from + 1) }, (_, at) => killedAfter(from + at)));
    }
  });
});
