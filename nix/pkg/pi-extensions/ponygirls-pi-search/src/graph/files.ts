// What a saved graph needs of the file system besides the addon's own `save`, `load` and `view`. It is passed to a
// graph, so that a test can end a save at any of these calls.
import { randomUUID } from 'node:crypto';
import { closeSync, fsyncSync, openSync, readdirSync, statSync, unlinkSync } from 'node:fs';

export interface GraphFiles {
  /** A part of a file's name that no other save gives, of the characters of `TOKEN_FORM`. */
  token(): string;
  /** Returns when the bytes of the file are on the disk. */
  sync(path: string): void;
  /** Returns when the names in the directory are on the disk. */
  syncDirectory(directory: string): void;
  /** The size of the file in bytes; null where there is no such file. */
  size(path: string): number | null;
  /** The names in the directory; none where there is no such directory. */
  list(directory: string): readonly string[];
  /** Removes the file; a file that is gone already is no failure. */
  remove(path: string): void;
}

/** What a token is made of: nothing that a path reads as more than a part of a name. */
export const TOKEN_FORM = /^[0-9a-f-]{1,64}$/u;

const READ_ONLY = 'r';
const NOT_FOUND = 'ENOENT';

function notFound(error: unknown): boolean {
  return error instanceof Error && 'code' in error && error.code === NOT_FOUND;
}

function synced(path: string): void {
  const descriptor = openSync(path, READ_ONLY);
  try { fsyncSync(descriptor); } finally { closeSync(descriptor); }
}

export function nodeGraphFiles(): GraphFiles {
  return {
    token: () => randomUUID(),
    sync: synced,
    syncDirectory: synced,
    size: (path) => {
      try { return statSync(path).size; } catch (error) {
        if (notFound(error)) return null;
        throw error;
      }
    },
    list: (directory) => {
      try { return readdirSync(directory); } catch (error) {
        if (notFound(error)) return [];
        throw error;
      }
    },
    remove: (path) => {
      try { unlinkSync(path); } catch (error) {
        if (!notFound(error)) throw error;
      }
    },
  };
}
