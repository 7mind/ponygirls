// A question in a process of its own: the answer is that of the same question asked in place; a question that
// takes longer than the bound is ended and answered as such, with all that it started, and the thread that asked
// is not held meanwhile.
import assert from 'node:assert/strict';
import { fork, type ChildProcess } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { join } from 'node:path';
import test from 'node:test';
import { OWN_END_GRACE_MILLISECONDS, QUESTION_THREAD, WALL_CLOCK, ask, type BoundClock } from '../src/asking.ts';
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
        const outcome = await ask({ root, question, projectOf: files[0]!.project, bound: QUESTION_BOUND_MILLISECONDS, thread: QUESTION_THREAD, signal: NEVER, clock: WALL_CLOCK });
        const asking = { index: built.index, redaction, own: null };
        const inPlace = narrowed.kind === 'find' ? find(asking, narrowed, { over: () => false }) : narrowed.kind === 'list' ? list(asking, narrowed) : null;
        assert.ok(inPlace !== null);
        assert.deepEqual(outcome, { kind: 'answered', answer: inPlace });
        assert.ok(inPlace.kind === 'found' ? inPlace.hits.length > 0 : inPlace.kind === 'listed' && inPlace.sessions.length > 0);
      }
      const whole = await ask({ root, question: questions[2]!, projectOf: null, bound: QUESTION_BOUND_MILLISECONDS, thread: QUESTION_THREAD, signal: NEVER, clock: WALL_CLOCK });
      assert.ok(whole.kind === 'answered' && whole.answer.kind === 'listed' && whole.answer.total === 16);
      assert.ok(whole.answer.sessions.every((session) => !session.own));
      // The file of the session that asks is told to the question's process, which says which session is this one.
      const second = whole.answer.sessions[1]!.session;
      const own = files.find((file) => file.session === second)!;
      const fromOwn = await ask({ root, question: { ...questions[2]!, ownFile: own.path }, projectOf: null, bound: QUESTION_BOUND_MILLISECONDS, thread: QUESTION_THREAD, signal: NEVER, clock: WALL_CLOCK });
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
    const outcome = await ask({ root, question, projectOf: null, bound: SHORT_BOUND_MILLISECONDS, thread: SLOW_THREAD, signal: NEVER, clock: WALL_CLOCK });
    const took = performance.now() - started;
    clearInterval(timer);
    assert.deepEqual(outcome, { kind: 'timed-out', bound: SHORT_BOUND_MILLISECONDS });
    assert.ok(took >= SHORT_BOUND_MILLISECONDS, 'not before the bound');
    assert.ok(took < 3_000, 'and not when the thread would have answered by itself');
    const gaps = ticks.slice(1).map((tick, at) => tick - ticks[at]!);
    assert.ok(ticks.length >= SHORT_BOUND_MILLISECONDS / TICK_MILLISECONDS / 2 && Math.max(...gaps) < SHORT_BOUND_MILLISECONDS / 2, 'the timer of the asking thread fired all the while');

    // The same slow thread under a bound that it meets is answered: the bound is what ended the other.
    const patient = await ask({ root, question, projectOf: null, bound: 2 * QUESTION_BOUND_MILLISECONDS, thread: SLOW_THREAD, signal: NEVER, clock: WALL_CLOCK });
    assert.ok(patient.kind === 'answered' && patient.answer.kind === 'listed');
  });
});

test('a question whose call is cancelled is ended at once', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    const root = join(scratch, 'index');
    const cancel = new AbortController();
    const started = performance.now();
    const pending = ask({ root, question: { kind: 'list', filter: { project: null, session: null, after: null, before: null }, limit: 5, offset: 0, setting: 'everything', ...FIRST_PAGE }, projectOf: null, bound: QUESTION_BOUND_MILLISECONDS, thread: SLOW_THREAD, signal: cancel.signal, clock: WALL_CLOCK });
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
      const outcome = await ask({ root, question, projectOf: null, bound: QUESTION_BOUND_MILLISECONDS, thread: QUESTION_THREAD, signal: NEVER, clock: WALL_CLOCK });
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
/** How long a test waits for a state before it says that the state never came: no state is expected to take so long. */
const WAIT_MILLISECONDS = 60_000;
/** A bound that the wall clock does not reach in a test. Where a test wants the bound to come while the question
 *  is in a certain state (inside Git, inside a read of the index), it waits for that state and then brings the
 *  bound itself: how long a question's process takes to get there is the host's matter, and under load it is more
 *  than any short bound of the wall clock. */
const HELD_BOUND_MILLISECONDS = 600_000;
function heldBound(): { clock: BoundClock; come(): void; asked(): number | null } {
  let pending: (() => void) | null = null;
  let asked: number | null = null;
  return {
    clock: (milliseconds, come) => { asked = milliseconds; pending = come; return () => { pending = null; }; },
    come: () => { const come = pending; assert.ok(come !== null, 'the bound is awaited'); come(); },
    asked: () => asked,
  };
}
/** What a promise has come to at this moment, or that it is still awaited: no time is given to it. */
const AWAITED = Symbol('awaited');
const atThisMoment = <T>(promise: Promise<T>): Promise<T | typeof AWAITED> => Promise.race([promise, Promise.resolve(AWAITED)]);
/** A promise's outcome, or a failure where it has not come within the test's wait: so that a test fails and does not hang. */
function within<T>(promise: Promise<T>, what: string): Promise<T> {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error(`waited in vain for ${what}`)), WAIT_MILLISECONDS);
    void promise.then((value) => { clearTimeout(timer); resolve(value); }, (error: unknown) => { clearTimeout(timer); reject(error); });
  });
}
/** Ends what a test's processes may have left where the test failed. */
function endAll(pids: readonly number[]): void {
  for (const pid of pids) { try { process.kill(pid, 'SIGKILL'); } catch { /* gone, as it should be */ } }
}
/** After the asker has ended a question, how long its process and what it started may still be seen: the asker
 *  ends them at once, and does not leave it to the question's process, which would only at its own bound. */
const GONE_AFTER_THE_ASKER_MILLISECONDS = OWN_END_GRACE_MILLISECONDS / 2;
const READER_GONE_MILLISECONDS = 2_000;
const STARTED_GONE_MILLISECONDS = 1_000;
/** How often a test looks whether a process is there, and by how much an ordinary timer may be early. */
const LOOK_MILLISECONDS = 10;
const TIMER_TOLERANCE_MILLISECONDS = 5;
/** The numbers in a file that a process of the test wrote, once it has written them all. */
function numbersIn(path: string, count: number): number[] | null {
  if (!existsSync(path)) return null;
  const numbers = readFileSync(path, 'utf8').trim().split(/\s+/).filter((word) => word !== '').map(Number);
  return numbers.length === count && numbers.every((number) => Number.isInteger(number) && number > 1) ? numbers : null;
}
async function until(what: string, holds: () => boolean, milliseconds = WAIT_MILLISECONDS): Promise<void> {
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
    const started: number[] = [];
    try {
      // The bound comes when the question is inside Git, however long its process took to get there.
      const bound = heldBound();
      const pending = ask({ root, question: LIST, projectOf: scratch, bound: HELD_BOUND_MILLISECONDS, thread: QUESTION_THREAD, signal: NEVER, clock: bound.clock });
      await until('the question to have started Git', () => numbersIn(told, 2) !== null);
      const [git, asker] = numbersIn(told, 2) as [number, number];
      started.push(git, asker);
      assert.ok(asker !== process.pid, 'Git was started by a process that is not this one');
      assert.ok(alive(git) && alive(asker), 'and does not return');
      assert.equal(bound.asked(), HELD_BOUND_MILLISECONDS, 'the question waits for its bound and for nothing shorter');
      assert.equal(await atThisMoment(pending), AWAITED, 'nothing is answered before the bound');
      bound.come();
      // The outcome is there with the bound: it is not waited for.
      assert.deepEqual(await atThisMoment(pending), { kind: 'timed-out', bound: HELD_BOUND_MILLISECONDS });
      // At once: the asker ends them, and does not leave it to the question's process, whose own bound is not near.
      await until('Git and the question\'s process to be gone', () => !alive(git) && !alive(asker), GONE_AFTER_THE_ASKER_MILLISECONDS);
    } finally {
      process.env['PATH'] = path;
      endAll(started);
    }
    // With the Git of this host the same question is answered.
    const answered = await ask({ root, question: LIST, projectOf: null, bound: QUESTION_BOUND_MILLISECONDS, thread: QUESTION_THREAD, signal: NEVER, clock: WALL_CLOCK });
    assert.ok(answered.kind === 'answered' && answered.answer.kind === 'listed');
  });
});

test('a question that stands still while it reads the index is ended at the bound with its process, and the index is written and read after it as before', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    const files = fixtures(corpus, scratch, 71);
    const root = join(scratch, 'index');
    const bench = holdingBench({ root, agentDirectory: corpus.agentDirectory, redaction: repositoryRedaction() });
    const started: number[] = [];
    try {
      await bench.pass('everything');
      const told = join(scratch, 'reading');
      // The bound comes when the question is inside its read of the index, however long its process took to get there.
      const bound = heldBound();
      const pending = ask({ root, question: { kind: 'read', session: told, place: null, direction: 'around', setting: 'everything', ownFile: null }, projectOf: null, bound: HELD_BOUND_MILLISECONDS, thread: new URL('./holding-thread.ts', import.meta.url), signal: NEVER, clock: bound.clock });
      await until('the question to have begun to read the index', () => numbersIn(told, 1) !== null);
      const [reader] = numbersIn(told, 1) as [number];
      started.push(reader);
      assert.ok(reader !== process.pid && alive(reader), 'the read has begun, in another process, and stands still');
      assert.equal(bound.asked(), HELD_BOUND_MILLISECONDS, 'the question waits for its bound and for nothing shorter');
      assert.equal(await atThisMoment(pending), AWAITED, 'nothing is answered before the bound');
      bound.come();
      assert.deepEqual(await atThisMoment(pending), { kind: 'timed-out', bound: HELD_BOUND_MILLISECONDS });
      await until('the question\'s process to be gone', () => !alive(reader), READER_GONE_MILLISECONDS);
      // The worker writes on, and the next question reads what it wrote.
      write(corpus.mainPath('--p--', 'later'), [{ type: 'session', version: 3, id: 'later', timestamp: '2026-12-20T08:00:00.000Z', cwd: scratch }, { type: 'message', id: 'u', parentId: null, timestamp: '2026-12-20T08:00:01.000Z', message: { role: 'user', content: 'written after the question was ended', timestamp: 1 } }]);
      await bench.pass('everything');
      const after = await ask({ root, question: LIST, projectOf: null, bound: QUESTION_BOUND_MILLISECONDS, thread: QUESTION_THREAD, signal: NEVER, clock: WALL_CLOCK });
      assert.ok(after.kind === 'answered' && after.answer.kind === 'listed');
      assert.deepEqual({ total: after.answer.total, first: after.answer.sessions[0]!.session, built: after.answer.state.built }, { total: files.length + 1, first: 'later', built: true });
    } finally {
      bench.close();
      endAll(started);
    }
  });
});

test('the question\'s process ends itself, at its own bound and when the process that asked is gone', async () => {
  await withScratch(async (scratch) => {
    const asked = { root: join(scratch, 'index'), question: LIST, projectOf: null, checkUntil: Date.now() + 60_000 };
    const QUESTION_PROCESS = fileURLToPath(new URL('../src/question-process.ts', import.meta.url));
    // Every process of the test is known from the moment it is started: whatever the test then waits for in
    // vain, its end leaves no process, none of a process's group, and no open channel.
    const forked: ChildProcess[] = [];
    const started: number[] = [];
    const forkQuestion = (execArgv: string[], env: NodeJS.ProcessEnv | undefined): ChildProcess => {
      const child = fork(QUESTION_PROCESS, [], { detached: true, execArgv, stdio: ['ignore', 'ignore', 'ignore', 'ipc'], ...(env === undefined ? {} : { env }) });
      forked.push(child);
      return child;
    };
    const start = () => forkQuestion([], undefined);
    /** How a process ended and when this test saw it end. */
    const ended = (child: ChildProcess) => new Promise<{ signal: string | null; at: number }>((resolve) => child.once('exit', (_code, signal) => resolve({ signal, at: performance.now() })));
    try {
      // Nobody ends it: the slow thread would answer after three seconds.
      const bounded = start();
      const began = performance.now();
      bounded.send({ asked, thread: SLOW_THREAD.href, bound: SHORT_BOUND_MILLISECONDS, heapMegabytes: 64 });
      assert.equal((await ended(bounded)).signal, 'SIGKILL');
      assert.ok(performance.now() - began < 2_500);
      // The channel to the process that asked closes, as it does when that process ends.
      const orphan = start();
      orphan.send({ asked, thread: SLOW_THREAD.href, bound: 60_000, heapMegabytes: 64 });
      await new Promise((resolve) => setTimeout(resolve, 300));
      const left = performance.now();
      orphan.disconnect();
      assert.equal((await ended(orphan)).signal, 'SIGKILL');
      assert.ok(performance.now() - left < 2_000);
      // At its own bound, and not before, it ends and takes with it what it started. The process that it started is
      // there before it is given its question, and with the question its bound: so the bound comes with that
      // process running, however long anything took. The thread never answers: nothing but the bound ends this one.
      const tellStarted = join(scratch, 'started-before');
      const withStarted = forkQuestion(['--import', new URL('./started-before.ts', import.meta.url).href], { PATH: process.env['PATH'], SESSION_INDEX_TEST_STARTED: tellStarted });
      const atItsBound = ended(withStarted);
      await until('the question\'s process to have started a process', () => numbersIn(tellStarted, 2) !== null);
      const [itself, before] = numbersIn(tellStarted, 2) as [number, number];
      started.push(itself, before);
      assert.equal(itself, withStarted.pid);
      assert.ok(alive(before));
      // The process's timer begins when it has the question, which is after the question was sent. So, by this
      // test's own clock: whenever the test looks before the bound has passed since it sent, the process is there;
      // and the test sees it end no earlier than the bound after it sent. Neither can fail because the host is
      // slow: a late look says nothing, and a late end is still an end after the bound.
      const sent = performance.now();
      withStarted.send({ asked, thread: new URL('./still-thread.ts', import.meta.url).href, bound: SHORT_BOUND_MILLISECONDS, heapMegabytes: 64 });
      const looks: Array<{ at: number; there: boolean }> = [];
      const looking = setInterval(() => { const there = alive(itself); looks.push({ at: performance.now() - sent, there }); }, LOOK_MILLISECONDS);
      const end = await within(atItsBound, 'the question\'s process to end at its own bound').finally(() => clearInterval(looking));
      assert.equal(end.signal, 'SIGKILL');
      assert.ok(end.at - sent >= SHORT_BOUND_MILLISECONDS - TIMER_TOLERANCE_MILLISECONDS, `not before its bound: it ended ${end.at - sent} ms after its question was sent`);
      // A look is stamped after it was taken: one stamped before the bound was taken before it.
      assert.deepEqual(looks.filter((look) => look.at < SHORT_BOUND_MILLISECONDS - TIMER_TOLERANCE_MILLISECONDS && !look.there), [], 'it was there at every look before its bound');
      await until('the process that it had started to be gone', () => !alive(before), STARTED_GONE_MILLISECONDS);

      // And when its asker is gone it takes with it the Git that it started and that does not return. It is left
      // once it is inside Git, however long it took to get there; its own bound is not near.
      const [bin, told] = [join(scratch, 'bin'), join(scratch, 'git-started')];
      mkdirSync(bin);
      writeFileSync(join(bin, 'git'), `#!/bin/sh\necho "$$" > '${told}'\nexec sleep 600\n`, { mode: 0o755 });
      const withGit = forkQuestion([], { PATH: `${bin}:${process.env['PATH']}` });
      const gone = ended(withGit);
      withGit.send({ asked: { ...asked, projectOf: scratch }, thread: QUESTION_THREAD.href, bound: HELD_BOUND_MILLISECONDS, heapMegabytes: 64 });
      await until('the question to have started Git', () => numbersIn(told, 1) !== null);
      const [git] = numbersIn(told, 1) as [number];
      started.push(git);
      assert.ok(alive(git));
      withGit.disconnect();
      assert.equal((await within(gone, 'the question\'s process to end when it is left')).signal, 'SIGKILL');
      await until('Git to be gone', () => !alive(git), STARTED_GONE_MILLISECONDS);
    } finally {
      for (const child of forked) {
        if (child.connected) child.disconnect();
        // Its group: the process leads one of its own.
        if (child.pid !== undefined) endAll([-child.pid, child.pid]);
      }
      endAll(started);
    }
  });
});
