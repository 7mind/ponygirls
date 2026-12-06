import { randomUUID } from 'node:crypto';
import { readdirSync } from 'node:fs';
import { constants, setPriority } from 'node:os';
import { resolveProject } from '../../ponygirls-inbox/src/project.ts';
import { Indexer, LIMITS, SYSTEM_CLOCK, TIMES, type Control } from './indexer.ts';
import { repositoryRedaction } from './redaction.ts';
import { openSessionIndex } from './session-index.ts';
import { isSetting, type Setting } from './setting.ts';

// The worker of the session index as a process of its own: started by `startWorker`, told what to do over the
// channel to its parent, and gone when that channel is.

/** The worker runs below everything a user waits for. */
export const WORKER_PRIORITY = constants.priority.PRIORITY_LOW;

/** What the parent sends. */
export type WorkerMessage =
  | { readonly kind: 'start'; readonly root: string; readonly agentDirectory: string; readonly setting: Setting }
  | { readonly kind: 'setting'; readonly setting: Setting }
  | { readonly kind: 'stop' };

function message(value: unknown): WorkerMessage | null {
  if (typeof value !== 'object' || value === null) return null;
  const fields = value as Readonly<Record<string, unknown>>;
  if (fields.kind === 'stop') return { kind: 'stop' };
  if (fields.kind === 'setting' && isSetting(fields.setting)) return { kind: 'setting', setting: fields.setting };
  if (fields.kind === 'start' && typeof fields.root === 'string' && typeof fields.agentDirectory === 'string' && isSetting(fields.setting)) {
    return { kind: 'start', root: fields.root, agentDirectory: fields.agentDirectory, setting: fields.setting };
  }
  return null;
}

/** Where Linux lists the threads of this process. */
const OWN_THREADS = '/proc/self/task';

/** On Linux a priority is a thread's, and the runtime started its threads (the collector's among them) before
 *  this code ran: each is lowered, and threads started later inherit it. Elsewhere the call lowers the process. */
function lowerPriority(): void {
  let threads: string[];
  try { threads = readdirSync(OWN_THREADS); } catch { setPriority(WORKER_PRIORITY); return; }
  for (const thread of threads) {
    try { setPriority(Number(thread), WORKER_PRIORITY); } catch { /* a thread that ended since the listing */ }
  }
}

async function main(): Promise<void> {
  lowerPriority();
  let stopped = false;
  let setting: Setting | null = null;
  let wake: (() => void) | null = null;
  const stop = (): void => { stopped = true; if (wake !== null) wake(); };
  const started = new Promise<Extract<WorkerMessage, { kind: 'start' }> | null>((resolve) => {
    process.on('message', (raw) => {
      const received = message(raw);
      if (received === null) return;
      if (received.kind === 'stop') { stop(); resolve(null); }
      else if (received.kind === 'setting') setting = received.setting;
      else { setting = received.setting; resolve(received); }
    });
    // The parent is gone: nobody is left to stop this worker, and another session's worker takes over.
    process.on('disconnect', () => { stop(); resolve(null); });
  });
  for (const signal of ['SIGTERM', 'SIGINT', 'SIGHUP'] as const) process.on(signal, stop);
  const start = await started;
  if (start === null) return;

  const redaction = repositoryRedaction();
  const index = openSessionIndex(start.root, redaction);
  try {
    const control: Control = {
      setting: () => setting ?? start.setting,
      stopped: () => stopped,
      sleep: (milliseconds) => new Promise((resolve) => {
        if (stopped) { resolve(); return; }
        const timer = setTimeout(() => { wake = null; resolve(); }, milliseconds);
        wake = () => { clearTimeout(timer); wake = null; resolve(); };
      }),
    };
    const indexer = new Indexer({
      catalogue: index.catalogue, conversation: index.conversation, activity: index.activity,
      redaction, clock: SYSTEM_CLOCK, resolveProject,
      observe: () => {},
      breathe: () => new Promise((resolve) => { setImmediate(resolve); }),
    }, { agentDirectory: start.agentDirectory, holder: randomUUID(), pid: process.pid, times: TIMES, limits: LIMITS });
    await indexer.run(control);
  } finally {
    index.close();
  }
}

// The channel to the parent would keep the process alive after the loop has ended.
main().then(() => process.exit(0), (error: unknown) => {
  process.stderr.write(`${error instanceof Error ? `${error.name}: ${error.message}` : String(error)}\n`);
  process.exit(1);
});
