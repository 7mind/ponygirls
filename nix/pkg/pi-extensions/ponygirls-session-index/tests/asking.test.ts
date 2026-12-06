// A question in a process of its own: the answer is that of the same question asked in place; a question that
// takes longer than the bound is ended and answered as such, with all that it started, and the thread that asked
// is not held meanwhile.
import assert from 'node:assert/strict';
import { fork } from 'node:child_process';
import { mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { join } from 'node:path';
import test from 'node:test';
import { OWN_END_GRACE_MILLISECONDS, QUESTION_THREAD, ask } from '../src/asking.ts';
import { find, identityOfFile, list } from '../src/asked.ts';
import { CHECKING_SHARE, DEFAULT_LIMIT, MAX_LIMIT, QUESTION_BOUND_MILLISECONDS, type Question } from '../src/question.ts';
import { repositoryRedaction } from '../src/redaction.ts';
import { openSessionIndex } from '../src/session-index.ts';
import { FIRST_PAGE, fixtures } from './recall-support.ts';
import { Corpus, bench, holdingBench, withScratch, write } from './support.ts';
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

test('a question asked in its process is answered as the same question asked in place, with the project told by Git', async () => {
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
        { kind: 'find', query: 'alpha bravo', mode: 'words', filter, limit: 5, offset: 0, setting: 'everything', ...FIRST_PAGE },
        { kind: 'find', query: 'alpha bravo', mode: 'literal', filter, limit: 5, offset: 0, setting: 'everything', ...FIRST_PAGE },
        { kind: 'list', filter, limit: 5, offset: 0, setting: 'everything', ...FIRST_PAGE },
      ];
      for (const question of questions) {
        // Narrowed to the project of a working directory, which the question's process asks Git for.
        const narrowed = { ...question, filter: { ...filter, project: files[0]!.project } } as Question;
        const outcome = await ask({ root, question, projectOf: files[0]!.project, bound: QUESTION_BOUND_MILLISECONDS, thread: QUESTION_THREAD, signal: NEVER });
        const asking = { index: built.index, redaction, own: null };
        const inPlace = narrowed.kind === 'find' ? find(asking, narrowed, { over: () => false }) : narrowed.kind === 'list' ? list(asking, narrowed) : null;
        assert.ok(inPlace !== null);
        assert.deepEqual(outcome, { kind: 'answered', answer: inPlace });
        assert.ok(inPlace.kind === 'found' ? inPlace.hits.length > 0 : inPlace.kind === 'listed' && inPlace.sessions.length > 0);
      }
      const whole = await ask({ root, question: questions[2]!, projectOf: null, bound: QUESTION_BOUND_MILLISECONDS, thread: QUESTION_THREAD, signal: NEVER });
      assert.ok(whole.kind === 'answered' && whole.answer.kind === 'listed' && whole.answer.total === 16);
      assert.ok(whole.answer.sessions.every((session) => !session.own));
      // The file of the session that asks is told to the question's process, which says which session is this one.
      const second = whole.answer.sessions[1]!.session;
      const own = files.find((file) => file.session === second)!;
      const fromOwn = await ask({ root, question: { ...questions[2]!, ownFile: own.path }, projectOf: null, bound: QUESTION_BOUND_MILLISECONDS, thread: QUESTION_THREAD, signal: NEVER });
      assert.ok(fromOwn.kind === 'answered' && fromOwn.answer.kind === 'listed');
      assert.deepEqual(fromOwn.answer.sessions.map((session) => session.own), [false, true, false, false, false]);
      assert.deepEqual(identityOfFile(own.path) === null, false);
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
    const question: Question = { kind: 'list', filter: { project: null, session: null, after: null, before: null }, limit: 5, offset: 0, setting: 'everything', ...FIRST_PAGE };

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
    const pending = ask({ root, question: { kind: 'list', filter: { project: null, session: null, after: null, before: null }, limit: 5, offset: 0, setting: 'everything', ...FIRST_PAGE }, projectOf: null, bound: QUESTION_BOUND_MILLISECONDS, thread: SLOW_THREAD, signal: cancel.signal });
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
    const question: Question = { kind: 'find', query: 'alpha', mode: 'words', filter: { project: null, session: null, after: null, before: null }, limit: 5, offset: 0, setting: 'everything', ...FIRST_PAGE };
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

const alive = (pid: number): boolean => { try { process.kill(pid, 0); return true; } catch { return false; } };
async function until(what: string, holds: () => boolean, milliseconds = 5_000): Promise<void> {
  const end = performance.now() + milliseconds;
  while (!holds()) { if (performance.now() > end) throw new Error(`waited in vain for ${what}`); await new Promise((resolve) => setTimeout(resolve, 20)); }
}
const LIST: Question = { kind: 'list', filter: { project: null, session: null, after: null, before: null }, limit: 5, offset: 0, setting: 'everything', ...FIRST_PAGE };

test('a question whose Git does not return is ended at the bound, and neither its process nor Git is left running', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    fixtures(corpus, scratch, 71);
    const root = join(scratch, 'index');
    const built = holdingBench({ root, agentDirectory: corpus.agentDirectory });
    await built.pass('everything');
    built.close();
    // A Git that says who it is and who started it, and then does not return.
    const [bin, told] = [join(scratch, 'bin'), join(scratch, 'git-started')];
    mkdirSync(bin);
    writeFileSync(join(bin, 'git'), `#!/bin/sh\necho "$$ $PPID" > '${told}'\nexec sleep 600\n`, { mode: 0o755 });
    const path = process.env['PATH'];
    process.env['PATH'] = `${bin}:${path}`;
    try {
      const started = performance.now();
      const outcome = await ask({ root, question: LIST, projectOf: scratch, bound: SHORT_BOUND_MILLISECONDS, thread: QUESTION_THREAD, signal: NEVER });
      const took = performance.now() - started;
      assert.deepEqual(outcome, { kind: 'timed-out', bound: SHORT_BOUND_MILLISECONDS });
      assert.ok(took >= SHORT_BOUND_MILLISECONDS && took < SHORT_BOUND_MILLISECONDS + 1_500, `at the bound, not when Git would have returned: ${took}`);
      const [git, asker] = readFileSync(told, 'utf8').trim().split(' ').map(Number) as [number, number];
      assert.ok(git > 1 && asker > 1 && asker !== process.pid, 'Git was started, by a process that is not this one');
      // At once: the asker ends them, and does not leave it to the question's process, which would a second later.
      await until('Git and the question\'s process to be gone', () => !alive(git) && !alive(asker), OWN_END_GRACE_MILLISECONDS / 2);
    } finally {
      process.env['PATH'] = path;
    }
    // With the Git of this host the same question is answered.
    const answered = await ask({ root, question: LIST, projectOf: null, bound: QUESTION_BOUND_MILLISECONDS, thread: QUESTION_THREAD, signal: NEVER });
    assert.ok(answered.kind === 'answered' && answered.answer.kind === 'listed');
  });
});

test('a question that stands still while it reads the index is ended at the bound with its process, and the index is written and read after it as before', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    const files = fixtures(corpus, scratch, 71);
    const root = join(scratch, 'index');
    const bench = holdingBench({ root, agentDirectory: corpus.agentDirectory, redaction: repositoryRedaction() });
    try {
      await bench.pass('everything');
      const told = join(scratch, 'reading');
      const outcome = await ask({ root, question: { kind: 'read', session: told, place: null, direction: 'around', setting: 'everything', ownFile: null }, projectOf: null, bound: SHORT_BOUND_MILLISECONDS, thread: new URL('./holding-thread.ts', import.meta.url), signal: NEVER });
      assert.deepEqual(outcome, { kind: 'timed-out', bound: SHORT_BOUND_MILLISECONDS });
      const reader = Number(readFileSync(told, 'utf8'));
      assert.ok(reader > 1 && reader !== process.pid, 'the read had begun, in another process');
      await until('the question\'s process to be gone', () => !alive(reader), 2_000);
      // The worker writes on, and the next question reads what it wrote.
      write(corpus.mainPath('--p--', 'later'), [{ type: 'session', version: 3, id: 'later', timestamp: '2026-12-20T08:00:00.000Z', cwd: scratch }, { type: 'message', id: 'u', parentId: null, timestamp: '2026-12-20T08:00:01.000Z', message: { role: 'user', content: 'written after the question was ended', timestamp: 1 } }]);
      await bench.pass('everything');
      const after = await ask({ root, question: LIST, projectOf: null, bound: QUESTION_BOUND_MILLISECONDS, thread: QUESTION_THREAD, signal: NEVER });
      assert.ok(after.kind === 'answered' && after.answer.kind === 'listed');
      assert.deepEqual({ total: after.answer.total, first: after.answer.sessions[0]!.session, built: after.answer.state.built }, { total: files.length + 1, first: 'later', built: true });
    } finally {
      bench.close();
    }
  });
});

test('the question\'s process ends itself, at its own bound and when the process that asked is gone', async () => {
  await withScratch(async (scratch) => {
    const asked = { root: join(scratch, 'index'), question: LIST, projectOf: null, checkUntil: Date.now() + 60_000 };
    const start = () => fork(fileURLToPath(new URL('../src/question-process.ts', import.meta.url)), [], { detached: true, execArgv: [], stdio: ['ignore', 'ignore', 'ignore', 'ipc'] });
    const ended = (child: ReturnType<typeof start>) => new Promise<string | null>((resolve) => child.once('exit', (_code, signal) => resolve(signal)));
    // Nobody ends it: the slow thread would answer after three seconds.
    const bounded = start();
    const began = performance.now();
    bounded.send({ asked, thread: SLOW_THREAD.href, bound: SHORT_BOUND_MILLISECONDS, heapMegabytes: 64 });
    assert.equal(await ended(bounded), 'SIGKILL');
    assert.ok(performance.now() - began < 2_500);
    // The channel to the process that asked closes, as it does when that process ends.
    const orphan = start();
    orphan.send({ asked, thread: SLOW_THREAD.href, bound: 60_000, heapMegabytes: 64 });
    await new Promise((resolve) => setTimeout(resolve, 300));
    const left = performance.now();
    orphan.disconnect();
    assert.equal(await ended(orphan), 'SIGKILL');
    assert.ok(performance.now() - left < 2_000);
    // And it takes with it the Git that it started and that does not return.
    const [bin, told] = [join(scratch, 'bin'), join(scratch, 'git-started')];
    mkdirSync(bin);
    writeFileSync(join(bin, 'git'), `#!/bin/sh\necho "$$" > '${told}'\nexec sleep 600\n`, { mode: 0o755 });
    const withGit = fork(fileURLToPath(new URL('../src/question-process.ts', import.meta.url)), [], { detached: true, execArgv: [], stdio: ['ignore', 'ignore', 'ignore', 'ipc'], env: { PATH: `${bin}:${process.env['PATH']}` } });
    withGit.send({ asked: { ...asked, projectOf: scratch }, thread: QUESTION_THREAD.href, bound: 2 * SHORT_BOUND_MILLISECONDS, heapMegabytes: 64 });
    assert.equal(await ended(withGit), 'SIGKILL');
    const git = Number(readFileSync(told, 'utf8'));
    assert.ok(git > 1);
    await until('Git to be gone', () => !alive(git), 1_000);
  });
});
