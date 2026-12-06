import { fork } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import type { ProjectReply } from './project-process.ts';
import { WORKER_ENVIRONMENT } from './worker-host.ts';

/** What became of asking for a directory's project. */
export type ProjectOutcome =
  | { readonly kind: 'project'; readonly project: string | null }
  | { readonly kind: 'timed-out' }
  | { readonly kind: 'failed'; readonly reason: string };

const PROJECT_PROCESS = fileURLToPath(new URL('./project-process.ts', import.meta.url));
const KILL = 'SIGKILL';

/** Asks a process of its own for the project of a working directory and ends that process, and Git under it, when
 *  it has answered and at the bound: the process leads a group of its own, and the group is killed. */
export function askProject(cwd: string, bound: number, signal: AbortSignal): Promise<ProjectOutcome> {
  return new Promise((resolve) => {
    const child = fork(PROJECT_PROCESS, [], {
      detached: true, stdio: ['ignore', 'ignore', 'ignore', 'ipc'],
      env: Object.fromEntries(WORKER_ENVIRONMENT.flatMap((name) => { const value = process.env[name]; return value === undefined ? [] : [[name, value]]; })),
    });
    let settled = false;
    const settle = (outcome: ProjectOutcome): void => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      signal.removeEventListener('abort', cancelled);
      // The whole group: the process may be inside Git, which would outlive it.
      if (child.pid !== undefined) { try { process.kill(-child.pid, KILL); } catch { /* ended already */ } }
      resolve(outcome);
    };
    const cancelled = (): void => settle({ kind: 'failed', reason: 'the call was cancelled' });
    const timer = setTimeout(() => settle({ kind: 'timed-out' }), bound);
    signal.addEventListener('abort', cancelled);
    if (signal.aborted) cancelled();
    child.once('message', (reply: ProjectReply) => settle('failure' in reply ? { kind: 'failed', reason: `the project of this session's working directory could not be told: ${reply.failure}` } : { kind: 'project', project: reply.project }));
    child.once('error', (error) => settle({ kind: 'failed', reason: error.message }));
    child.once('exit', () => settle({ kind: 'failed', reason: 'the process that asks Git for the project ended without an answer' }));
    if (!settled) child.send(cwd, () => {});
  });
}
