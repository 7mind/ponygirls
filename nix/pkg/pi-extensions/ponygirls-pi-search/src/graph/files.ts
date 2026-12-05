// What a graph does to the files of its index's directory, apart from the reading and writing of a graph file,
// which is the addon's. A graph is given these operations and reaches no file by itself.
import { createHash, randomUUID } from 'node:crypto';
import { closeSync, openSync, readSync, readdirSync, renameSync, rmSync } from 'node:fs';

export interface GraphFiles {
  /** The names of the entries of a directory. */
  list(directory: string): readonly string[];
  /** The SHA-256 of the bytes of a file, in hexadecimal; null where there is no such file. */
  digest(path: string): string | null;
  /** Gives a file another name in its directory, in place of a file that has that name. */
  rename(from: string, to: string): void;
  /** Removes a file; one that is not there is no error. */
  remove(path: string): void;
  /** A part of a file name that no other writer of the directory uses. */
  uniqueName(): string;
}

const DIGEST = 'sha256';
const HEXADECIMAL = 'hex';
const NOT_THERE = 'ENOENT';
const READ_ONLY = 'r';
/** How much of a file is read at a time for its digest. */
const DIGEST_BLOCK_BYTES = 1 << 20;

/** The operations on the file system of the process, by Node's own modules. */
export const nodeGraphFiles: GraphFiles = {
  list: (directory) => readdirSync(directory),
  digest: (path) => {
    let file: number;
    try {
      file = openSync(path, READ_ONLY);
    } catch (error) {
      if (error instanceof Error && 'code' in error && error.code === NOT_THERE) return null;
      throw error;
    }
    try {
      const hash = createHash(DIGEST);
      const block = new Uint8Array(DIGEST_BLOCK_BYTES);
      for (let read = readSync(file, block); read > 0; read = readSync(file, block)) hash.update(block.subarray(0, read));
      return hash.digest(HEXADECIMAL);
    } finally {
      closeSync(file);
    }
  },
  rename: (from, to) => renameSync(from, to),
  remove: (path) => rmSync(path, { force: true }),
  uniqueName: () => randomUUID(),
};
