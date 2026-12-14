import { lstatSync, mkdirSync, writeFileSync } from "node:fs";
import { basename, dirname, join } from "node:path";
import { DatabaseSync } from "node:sqlite";

const WAIT_MS = 5_000;

/** Serialize one synchronous read/modify/replace across processes. The empty
 * sibling has a stable inode across renames. Never unlink it or open and close
 * another descriptor for it: that can drop SQLite's process-wide POSIX locks. */
export function withFileLock<T>(path: string, work: () => T): T {
  const directory = dirname(path);
  mkdirSync(directory, { recursive: true, mode: 0o700 });
  const lock = join(directory, `.${basename(path)}.lock.sqlite`);
  let file = lstatSync(lock, { throwIfNoEntry: false });
  if (file === undefined) {
    try { writeFileSync(lock, "", { flag: "wx", mode: 0o600 }); }
    catch (error) {
      if (!(error instanceof Error && "code" in error && error.code === "EEXIST")) throw error;
    }
    file = lstatSync(lock);
  }
  if (!file.isFile() || file.nlink !== 1 || file.size !== 0) throw new Error(`Invalid lock file: ${lock}`);
  const db = new DatabaseSync(lock, { timeout: WAIT_MS });
  try {
    try { db.exec("BEGIN EXCLUSIVE"); }
    catch (cause) {
      throw new Error(`Could not lock ${path} for writing (wait limit ${WAIT_MS} ms): ${String(cause)}`, { cause });
    }
    return work();
  } finally {
    // The transaction holds only the lock. Closing rolls it back, also on process death.
    db.close();
  }
}
