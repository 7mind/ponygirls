// A question in a thread of its own: the answer is that of the same question asked in place; a question that takes
// longer than the bound is ended and answered as such, and the thread that asked is not held meanwhile.
import assert from 'node:assert/strict';
import { rmSync } from 'node:fs';
import { join } from 'node:path';
import test from 'node:test';
import { QUESTION_THREAD, ask } from '../src/asking.ts';
import { find, list } from '../src/asked.ts';
import { CHECKING_SHARE, DEFAULT_LIMIT, MAX_LIMIT, QUESTION_BOUND_MILLISECONDS, type Question } from '../src/question.ts';
import { repositoryRedaction } from '../src/redaction.ts';
import { openSessionIndex } from '../src/session-index.ts';
import { fixtures } from './recall-support.ts';
import { Corpus, bench, holdingBench, withScratch } from './support.ts';
import { resolveProject } from '../../ponygirls-inbox/src/project.ts';

const SLOW_THREAD = new URL('./slow-thread.ts', import.meta.url);
const NEVER = new AbortController().signal;
/** The bound of the test's slow question; the slow thread stands still for three seconds. */
const SHORT_BOUND_MILLISECONDS = 300;
const TICK_MILLISECONDS = 10;

test('the defaults: a question is ended after 4 s, and stops what it can leave after three quarters of that', () => {
  assert.equal(QUESTION_BOUND_MILLISECONDS, 4_000);
  assert.equal(CHECKING_SHARE, 0.75);
  assert.equal(DEFAULT_LIMIT, 10);
  assert.equal(MAX_LIMIT, 20);
});

test('a question asked in its thread is answered as the same question asked in place, with the project told by Git', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    const files = fixtures(corpus, scratch, 71);
    const root = join(scratch, 'index');
    const redaction = repositoryRedaction();
    const built = holdingBench({ root, agentDirectory: corpus.agentDirectory, redaction, resolveProject });
    try {
      await built.pass('everything');
      const filter = { project: null, session: null, after: null, before: null };
      const questions: Question[] = [
        { kind: 'find', query: 'alpha bravo', mode: 'words', filter, limit: 5, offset: 0, setting: 'everything' },
        { kind: 'find', query: 'alpha bravo', mode: 'literal', filter, limit: 5, offset: 0, setting: 'everything' },
        { kind: 'list', filter, limit: 5, offset: 0, setting: 'everything' },
      ];
      for (const question of questions) {
        // Narrowed to the project of a working directory, which the thread asks Git for.
        const outcome = await ask({ root, question, projectOf: files[0]!.project, bound: QUESTION_BOUND_MILLISECONDS, thread: QUESTION_THREAD, signal: NEVER });
        const narrowed = { ...question, filter: { ...filter, project: files[0]!.project } };
        const inPlace = narrowed.kind === 'find' ? find(built.index, redaction, narrowed as Extract<Question, { kind: 'find' }>, { over: () => false }) : list(built.index, redaction, narrowed as Extract<Question, { kind: 'list' }>);
        assert.deepEqual(outcome, { kind: 'answered', answer: inPlace });
        assert.ok(inPlace.kind === 'found' ? inPlace.hits.length > 0 : inPlace.kind === 'listed' && inPlace.sessions.length > 0);
      }
      const whole = await ask({ root, question: questions[2]!, projectOf: null, bound: QUESTION_BOUND_MILLISECONDS, thread: QUESTION_THREAD, signal: NEVER });
      assert.ok(whole.kind === 'answered' && whole.answer.kind === 'listed' && whole.answer.total === 16);
    } finally {
      built.close();
    }
  });
});

test('a question that takes longer than the bound is ended at the bound and answered as timed out; the thread that asked goes on meanwhile', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    fixtures(corpus, scratch, 71);
    const root = join(scratch, 'index');
    const built = holdingBench({ root, agentDirectory: corpus.agentDirectory });
    await built.pass('everything');
    built.close();
    const question: Question = { kind: 'list', filter: { project: null, session: null, after: null, before: null }, limit: 5, offset: 0, setting: 'everything' };

    // A timer of this thread, which a search that ran in this thread would hold.
    const ticks: number[] = [];
    const timer = setInterval(() => ticks.push(performance.now()), TICK_MILLISECONDS);
    const started = performance.now();
    const outcome = await ask({ root, question, projectOf: null, bound: SHORT_BOUND_MILLISECONDS, thread: SLOW_THREAD, signal: NEVER });
    const took = performance.now() - started;
    clearInterval(timer);
    assert.deepEqual(outcome, { kind: 'timed-out', bound: SHORT_BOUND_MILLISECONDS });
    assert.ok(took >= SHORT_BOUND_MILLISECONDS, 'not before the bound');
    assert.ok(took < 3_000, 'and not when the thread would have answered by itself');
    const gaps = ticks.slice(1).map((tick, at) => tick - ticks[at]!);
    assert.ok(ticks.length >= SHORT_BOUND_MILLISECONDS / TICK_MILLISECONDS / 2 && Math.max(...gaps) < SHORT_BOUND_MILLISECONDS / 2, 'the timer of the asking thread fired all the while');

    // The same slow thread under a bound that it meets is answered: the bound is what ended the other.
    const patient = await ask({ root, question, projectOf: null, bound: 2 * QUESTION_BOUND_MILLISECONDS, thread: SLOW_THREAD, signal: NEVER });
    assert.ok(patient.kind === 'answered' && patient.answer.kind === 'listed');
  });
});

test('a question whose call is cancelled is ended at once', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    const root = join(scratch, 'index');
    const cancel = new AbortController();
    const started = performance.now();
    const pending = ask({ root, question: { kind: 'list', filter: { project: null, session: null, after: null, before: null }, limit: 5, offset: 0, setting: 'everything' }, projectOf: null, bound: QUESTION_BOUND_MILLISECONDS, thread: SLOW_THREAD, signal: cancel.signal });
    setTimeout(() => cancel.abort(), 50);
    assert.deepEqual(await pending, { kind: 'failed', reason: 'the call was cancelled' });
    assert.ok(performance.now() - started < 2_000);
    assert.equal(corpus.agentDirectory.length > 0, true);
  });
});

test('what the index lacks is said: a root that no worker has built, files that are not read, an index that lost its documents', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    fixtures(corpus, scratch, 71);
    const root = join(scratch, 'index');
    const question: Question = { kind: 'find', query: 'alpha', mode: 'words', filter: { project: null, session: null, after: null, before: null }, limit: 5, offset: 0, setting: 'everything' };
    const state = async () => {
      const outcome = await ask({ root, question, projectOf: null, bound: QUESTION_BOUND_MILLISECONDS, thread: QUESTION_THREAD, signal: NEVER });
      assert.ok(outcome.kind === 'answered' && outcome.answer.kind === 'found');
      return { ...outcome.answer.state, sessions: outcome.answer.sessions };
    };
    // Nothing built: the answer is empty and says that it is not whole.
    assert.deepEqual(await state(), { built: false, unread: { files: 0, bytes: 0 }, activityMissing: { files: 0, bytes: 0 }, activityToRemove: 0, retired: 0, sessions: 0 });

    // A worker that was stopped after its first batches: files are registered and not read.
    let batches = 0;
    const redaction = repositoryRedaction();
    const stopped = holdingBench({ root, agentDirectory: corpus.agentDirectory, redaction, limits: { batchDocuments: 3, batchTextBytes: 1 << 20, batchFileBytes: 1 << 24 }, observe: (step) => { if (step === 'advanced') batches += 1; } });
    assert.equal((await stopped.indexer.pass('everything', { stopped: () => batches >= 4 })).complete, false);
    stopped.indexer.release();
    stopped.close();
    const partly = await state();
    assert.ok(partly.built && partly.unread.files > 10 && partly.unread.bytes > 1000 && partly.sessions > 0 && partly.sessions < 16);

    const whole = bench({ root, agentDirectory: corpus.agentDirectory, redaction, holder: 'second' });
    assert.equal(whole.indexer.acquire(), true);
    await whole.pass('everything');
    whole.indexer.release();
    const built = await state();
    assert.deepEqual({ ...built, sessions: built.sessions > 10 }, { built: true, unread: { files: 0, bytes: 0 }, activityMissing: { files: 0, bytes: 0 }, activityToRemove: 0, retired: 0, sessions: true });
    whole.close();

    // The index loses its documents (its directory is taken away): the catalogue alone would say that all is read.
    rmSync(join(root, 'conversation'), { recursive: true });
    const emptied = await state();
    assert.deepEqual({ built: emptied.built, unread: emptied.unread.files }, { built: false, unread: 0 });

    // An index built by other rules of redaction is not this reader's index either.
    const other = bench({ root: join(scratch, 'other'), agentDirectory: corpus.agentDirectory });
    assert.equal(other.indexer.acquire(), true);
    await other.pass('everything');
    other.close();
    const reader = openSessionIndex(join(scratch, 'other'), redaction);
    assert.equal(reader.built(), false);
    reader.close();
  });
});
