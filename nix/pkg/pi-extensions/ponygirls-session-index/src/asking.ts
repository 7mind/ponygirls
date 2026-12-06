import { fork } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import type { Asked } from './answering.ts';
import { CHECKING_SHARE, type Answer, type Question } from './question.ts';
import type { ProcessAsked, ProcessReply } from './question-process.ts';
import { WORKER_ENVIRONMENT } from './worker-host.ts';

/** What became of what a process of its own was asked: its answer, or that it was ended at the bound, or that it failed. */
export type ProcessOutcome<Reply> =
  | { readonly kind: 'answered'; readonly answer: Reply }
  | { readonly kind: 'timed-out'; readonly bound: number }
  | { readonly kind: 'failed'; readonly reason: string };
/** What became of a question. */
export type Outcome = ProcessOutcome<Answer>;

export interface Asking {
  readonly root: string;
  readonly question: Question;
  /** The working directory whose project the question is narrowed to, or null: Git is asked in the question's process. */
  readonly projectOf: string | null;
  /** After this many milliseconds the question's process is ended, whatever it is doing. */
  readonly bound: number;
  /** The module that answers, in a thread of the question's process: `QUESTION_THREAD`, or in a test one that is
   *  slow before it does the same. */
  readonly thread: URL;
  /** Ends the question when the call that asked is cancelled. */
  readonly signal: AbortSignal;
  /** The clock that brings the bound: `WALL_CLOCK` in a session; a test's is one that the test moves itself. */
  readonly clock: BoundClock;
}

/** A clock for one bound: calls `come` after so many milliseconds, unless what it returns was called before. */
export type BoundClock = (milliseconds: number, come: () => void) => () => void;
/** The host's clock. */
export const WALL_CLOCK: BoundClock = (milliseconds, come) => { const timer = setTimeout(come, milliseconds); return () => clearTimeout(timer); };

export const QUESTION_THREAD = new URL('./question-thread.ts', import.meta.url);
const QUESTION_PROCESS = fileURLToPath(new URL('./question-process.ts', import.meta.url));
/** The heap of a question. */
export const QUESTION_HEAP_MEGABYTES = 512;
/** How much later than the asker the question's process ends itself: the asker's bound is the one that is told. */
export const OWN_END_GRACE_MILLISECONDS = 1_000;
const KILL = 'SIGKILL';

/** Puts a question to the index in a process of its own and ends that process, with what it started, when it has
 *  answered and at the bound. The process that asks only waits: it runs nothing of the search, and nothing of the
 *  question is left running when this returns. */
export function ask(asking: Asking): Promise<Outcome> {
  const asked: Asked = { root: asking.root, question: asking.question, projectOf: asking.projectOf, checkUntil: Date.now() + asking.bound * CHECKING_SHARE };
  return inProcess<Asked, Answer>(asked, asking.thread, asking.bound, asking.clock, asking.signal);
}

/** Has the module `thread` answer `given` in a thread of a process of its own, which is ended, with what it
 *  started, when it has answered, at the bound and when `signal` aborts: the way of a question, for anything
 *  that reads the index and must not hold the process that asks. `clock` brings the bound, as `Asking.clock` does. */
export function inProcess<Given, Reply>(given: Given, thread: URL, bound: number, clock: BoundClock, signal: AbortSignal): Promise<ProcessOutcome<Reply>> {
  return new Promise((resolve) => {
    // A group of its own, so that the process and the Git it may have started are ended together; Git's variables
    // and nothing else of this process's environment.
    const child = fork(QUESTION_PROCESS, [], {
      detached: true, execArgv: [], stdio: ['ignore', 'ignore', 'ignore', 'ipc'],
      env: Object.fromEntries(WORKER_ENVIRONMENT.flatMap((name) => { const value = process.env[name]; return value === undefined ? [] : [[name, value]]; })),
    });
    let settled = false;
    let gone = false;
    const settle = (outcome: ProcessOutcome<Reply>): void => {
      if (settled) return;
      settled = true;
      forget();
      signal.removeEventListener('abort', cancelled);
      // An answer came, or none will: either way nothing of the question has anything left to do. A process that
      // has ended already is not signalled: its number may be another's by now.
      if (!gone && child.pid !== undefined) { try { process.kill(-child.pid, KILL); } catch { /* ended meanwhile */ } }
      resolve(outcome);
    };
    const cancelled = (): void => settle({ kind: 'failed', reason: 'the call was cancelled' });
    const forget = clock(bound, () => settle({ kind: 'timed-out', bound }));
    signal.addEventListener('abort', cancelled);
    child.once('message', (reply: ProcessReply<Reply>) => settle('answer' in reply ? { kind: 'answered', answer: reply.answer } : { kind: 'failed', reason: reply.failure }));
    child.once('error', (error) => settle({ kind: 'failed', reason: error.message }));
    child.once('exit', () => { gone = true; settle({ kind: 'failed', reason: 'the question\'s process ended without an answer' }); });
    if (signal.aborted) { cancelled(); return; }
    const sent: ProcessAsked<Given> = { asked: given, thread: thread.href, bound: bound + OWN_END_GRACE_MILLISECONDS, heapMegabytes: QUESTION_HEAP_MEGABYTES };
    child.send(sent, (error) => { if (error !== null) settle({ kind: 'failed', reason: error.message }); });
  });
}
