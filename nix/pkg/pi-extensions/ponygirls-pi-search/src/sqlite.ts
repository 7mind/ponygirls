import { performance } from 'node:perf_hooks';
import type { DatabaseSync } from 'node:sqlite';

const SQLITE_BUSY = 5;
const PRIMARY_CODE_MASK = 0xff;
const WAL_RETRY_MS = 10;

/** A simultaneous first open can lose the read-to-write upgrade in journal_mode without
 * invoking SQLite's busy handler. Spend the connection's wait budget here instead, only
 * for this idempotent pragma and never inside a transaction. */
export function enableWal(database: DatabaseSync): void {
  const timeout = Number(database.prepare('PRAGMA busy_timeout').get()!.timeout);
  const deadline = performance.now() + timeout;
  database.exec('PRAGMA busy_timeout = 0');
  try {
    for (;;) {
      try {
        const mode = database.prepare('PRAGMA journal_mode = WAL').get()!.journal_mode;
        if (mode !== 'wal') throw new Error(`SQLite could not enable WAL (journal mode: ${mode})`);
        return;
      } catch (error) {
        if (!(error instanceof Error) || !('errcode' in error) || typeof error.errcode !== 'number' ||
            (error.errcode & PRIMARY_CODE_MASK) !== SQLITE_BUSY) throw error;
        const remaining = deadline - performance.now();
        if (remaining <= 0) throw error;
        const wait = new Int32Array(new SharedArrayBuffer(Int32Array.BYTES_PER_ELEMENT));
        Atomics.wait(wait, 0, 0, Math.min(remaining, WAL_RETRY_MS));
      }
    }
  } finally { database.exec(`PRAGMA busy_timeout = ${timeout}`); }
}
