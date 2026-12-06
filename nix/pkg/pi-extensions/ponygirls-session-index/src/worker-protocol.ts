import { constants } from 'node:os';
import type { Setting } from './setting.ts';

/** The worker runs below everything a user waits for. */
export const WORKER_PRIORITY = constants.priority.PRIORITY_LOW;

/** What the process that started a worker sends it. */
export type WorkerMessage =
  | { readonly kind: 'start'; readonly root: string; readonly agentDirectory: string; readonly setting: Setting }
  | { readonly kind: 'setting'; readonly setting: Setting }
  | { readonly kind: 'stop' };
