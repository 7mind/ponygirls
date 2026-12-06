import { Worker } from 'node:worker_threads';
import { CHECKING_SHARE, type Answer, type Question } from './question.ts';
import type { Asked } from './answering.ts';

/** What became of a question: its answer, or that it was ended at the bound, or that its thread failed. */
export type Outcome =
  | { readonly kind: 'answered'; readonly answer: Answer }
  | { readonly kind: 'timed-out'; readonly bound: number }
  | { readonly kind: 'failed'; readonly reason: string };

export interface Asking {
  readonly root: string;
  readonly question: Question;
  /** After this many milliseconds the question's thread is ended, whatever it is doing. */
  readonly bound: number;
  /** The module that answers in the thread: `QUESTION_THREAD`, or in a test one that is slow before it does the same. */
  readonly thread: URL;
  /** Ends the question when the call that asked is cancelled. */
  readonly signal: AbortSignal;
}

export const QUESTION_THREAD = new URL('./question-thread.ts', import.meta.url);
/** The heap of a question's thread. */
export const QUESTION_HEAP_MEGABYTES = 512;

/** Puts a question to the index in a thread of its own and ends that thread at the bound. The thread that asks
 *  only waits: it runs nothing of the search. */
export function ask(asking: Asking): Promise<Outcome> {
  const asked: Asked = { root: asking.root, question: asking.question, checkUntil: Date.now() + asking.bound * CHECKING_SHARE };
  return new Promise((resolve) => {
    // The thread's heap is its own and bounded: a question that names every part of the index cannot fill the session's.
    const thread = new Worker(asking.thread, { workerData: asked, resourceLimits: { maxOldGenerationSizeMb: QUESTION_HEAP_MEGABYTES } });
    let settled = false;
    const settle = (outcome: Outcome): void => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      asking.signal.removeEventListener('abort', cancelled);
      // An answer came, or none will: either way the thread has nothing left to do.
      void thread.terminate();
      resolve(outcome);
    };
    const cancelled = (): void => settle({ kind: 'failed', reason: 'the call was cancelled' });
    const timer = setTimeout(() => settle({ kind: 'timed-out', bound: asking.bound }), asking.bound);
    asking.signal.addEventListener('abort', cancelled);
    if (asking.signal.aborted) cancelled();
    thread.once('message', (answer: Answer) => settle({ kind: 'answered', answer }));
    thread.once('error', (error) => settle({ kind: 'failed', reason: error instanceof Error ? error.message : String(error) }));
    thread.once('exit', () => settle({ kind: 'failed', reason: 'the question\'s thread ended without an answer' }));
  });
}
