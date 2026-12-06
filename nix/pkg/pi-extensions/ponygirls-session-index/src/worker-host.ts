import { fork } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import type { Setting } from './setting.ts';
import type { WorkerMessage } from './worker-protocol.ts';

/** The worker's heap: a session file's line is parsed whole, and nothing else of size is held. The worker ends
 *  itself above it; the process that started it is not touched. */
export const WORKER_HEAP_MEGABYTES = 512;
/** How long a worker that was told to stop may take to end its batch and give its lease back before it is killed. */
export const STOP_GRACE_MILLISECONDS = 10_000;
/** How much of what the worker wrote before it ended is kept for whoever asks why. */
export const DIAGNOSTIC_BYTES = 8 * 1024;

/** The variables of the starting process that the worker gets: where `git` is, and where Git's configuration is. */
export const WORKER_ENVIRONMENT = ['PATH', 'HOME', 'XDG_CONFIG_HOME'] as const;

export interface WorkerOptions {
  /** The index's directory; the worker makes it where there is none. */
  readonly root: string;
  /** The directory whose `sessions` and `subagents` trees are indexed. */
  readonly agentDirectory: string;
  readonly setting: Setting;
}

export interface WorkerExit { readonly code: number | null; readonly signal: NodeJS.Signals | null; readonly diagnostics: string }

export interface WorkerHandle {
  readonly pid: number | undefined;
  /** Resolves when the process has ended, however it did: it never rejects. */
  readonly exited: Promise<WorkerExit>;
  /** A change of what is indexed, for the worker to carry out. */
  setSetting(setting: Setting): void;
  /** Tells the worker to stop, and kills it where it has not ended within `STOP_GRACE_MILLISECONDS`. */
  stop(): Promise<WorkerExit>;
}

/** Starts the worker as a process of its own, at a lowered priority. It waits for the index's lease, keeps the
 *  index while it holds it, and ends when it is told to or when this process is gone. Nothing of the indexing
 *  runs in the calling process. */
export function startWorker(options: WorkerOptions): WorkerHandle {
  const child = fork(fileURLToPath(new URL('./worker-process.ts', import.meta.url)), [], {
    execArgv: [`--max-old-space-size=${WORKER_HEAP_MEGABYTES}`],
    // The worker asks Git for projects and needs nothing else of the environment of the process that starts it.
    env: Object.fromEntries(WORKER_ENVIRONMENT.flatMap((name) => { const value = process.env[name]; return value === undefined ? [] : [[name, value]]; })),
    stdio: ['ignore', 'ignore', 'pipe', 'ipc'],
  });
  let diagnostics = Buffer.alloc(0);
  child.stderr?.on('data', (piece: Buffer) => { diagnostics = Buffer.concat([diagnostics, piece]).subarray(-DIAGNOSTIC_BYTES); });
  const send = (message: WorkerMessage): void => {
    // A worker that has ended takes no message; its end is what `exited` tells.
    if (child.connected) child.send(message, () => {});
  };
  const exited = new Promise<WorkerExit>((resolve) => {
    child.on('error', (error) => resolve({ code: null, signal: null, diagnostics: error.message }));
    child.on('close', (code, signal) => resolve({ code, signal, diagnostics: diagnostics.toString('utf8') }));
  });
  send({ kind: 'start', root: options.root, agentDirectory: options.agentDirectory, setting: options.setting });
  return {
    pid: child.pid,
    exited,
    setSetting: (setting) => send({ kind: 'setting', setting }),
    stop() {
      send({ kind: 'stop' });
      const timer = setTimeout(() => child.kill('SIGKILL'), STOP_GRACE_MILLISECONDS);
      return exited.finally(() => clearTimeout(timer));
    },
  };
}
