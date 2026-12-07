import { readFileSync } from 'node:fs';
import { Worker } from 'node:worker_threads';
import type { Asked } from './answering.ts';
import type { Answer } from './question.ts';

// One question, in a process of its own. The question asks Git and the engine by calls that do not return before
// Git and the engine do, and no thread can be ended inside such a call: a process can, and Git under it, by a
// signal to its group. This thread only watches: the question runs in a thread beside it, so that the bound is
// kept here too, and the process does not outlive the one that asked. Loading this module answers the one
// question it is sent: nothing imports it.

/** What the asking process sends. `thread`: the module that answers; `bound`: after so many milliseconds this
 *  process ends itself, whatever the question is doing. */
export interface ProcessAsked<Given = Asked> { readonly asked: Given; readonly thread: string; readonly bound: number; readonly heapMegabytes: number }
/** What this process answers with. */
export type ProcessReply<Reply = Answer> = { readonly answer: Reply } | { readonly failure: string };

const KILL = 'SIGKILL';
/** The field of `/proc/self/stat` after the name's closing bracket that holds the process group: state, parent, group. */
const GROUP_FIELD = 2;

/** Whether this process leads its group: only then is the group this question's alone. */
function leadsItsGroup(): boolean {
  try {
    const stat = readFileSync('/proc/self/stat', 'latin1');
    return Number(stat.slice(stat.lastIndexOf(')') + 2).split(' ')[GROUP_FIELD]) === process.pid;
  } catch { return false; }
}

/** Ends this process and what it started, at once: an exit would wait for the question's thread. */
function end(): never {
  if (leadsItsGroup()) process.kill(0, KILL);
  process.kill(process.pid, KILL);
  throw new Error('unreachable');
}

process.once('disconnect', end);
process.once('message', (given: ProcessAsked) => {
  setTimeout(end, given.bound);
  const reply = (said: ProcessReply): void => {
    if (process.send === undefined) end();
    process.send(said, end);
  };
  // The thread's heap is its own and bounded: a question that names every part of the index cannot fill a host's memory.
  const thread = new Worker(new URL(given.thread), { workerData: given.asked, resourceLimits: { maxOldGenerationSizeMb: given.heapMegabytes } });
  thread.once('message', (answer: Answer) => reply({ answer }));
  thread.once('error', (error) => reply({ failure: error instanceof Error ? error.message : String(error) }));
  thread.once('exit', () => reply({ failure: 'the question\'s thread ended without an answer' }));
});
