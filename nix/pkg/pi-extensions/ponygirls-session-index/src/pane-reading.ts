import { lstatSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { readCatalogue, type Failure, type Lease, type Progress, type TextCounts } from './catalogue.ts';
import { LEASE_EXPIRY_MILLISECONDS, type Clock } from './indexer.ts';
import type { Origin, Setting } from './setting.ts';

// What the two panes read of an index, when they open: its catalogue and the size of its files. It runs in a
// process of its own (`pane-thread.ts`), never in a session's: the catalogue's reads grow with its rows and
// wait for another connection's lock. Nothing here writes, and nothing is made where no catalogue is.

/** What a pane asks: the index's directory, and the setting whose progress is wanted. */
export interface ReadingAsked { readonly root: string; readonly setting: Setting }

/** The catalogue of one moment, and the directory just after. */
export interface IndexReading {
  /** The clock when the catalogue was read: the ages of the lease and of the failure are counted from it. */
  readonly at: number;
  /** The session files that have a row. */
  readonly files: number;
  /** Those of them that the worker never read as far as their last whole line. */
  readonly neverRead: number;
  /** Those of them that have text in `text`: also files of which more waits to be read. */
  readonly withText: number;
  /** How far the index is from what the asked setting wants; its `setting` is the one the worker last began a pass under. */
  readonly progress: Progress;
  readonly lease: Lease | null;
  /** Whether the lease was not renewed for as long as lets another worker take it. */
  readonly leaseExpired: boolean;
  /** The last failure a worker recorded; the catalogue never clears it. */
  readonly failure: Failure | null;
  /** The text seen in the files read so far, of every kind, by the origin of the file. */
  readonly text: Readonly<Record<Origin, TextCounts>>;
  /** The sizes of the files under the root, added up. */
  readonly diskBytes: number;
}

/** `none`: no catalogue is there (yet). */
export type IndexRead = { readonly kind: 'none' } | { readonly kind: 'read'; readonly reading: IndexReading };

/** The sizes of the regular files under `directory`. A file that goes meanwhile (the engine removes its
 *  write-ahead log) counts nothing; links are not followed. */
function bytesUnder(directory: string): number {
  let bytes = 0;
  for (const entry of readdirSync(directory, { withFileTypes: true })) {
    const path = join(directory, entry.name);
    if (entry.isDirectory()) { bytes += bytesUnder(path); continue; }
    if (!entry.isFile()) continue;
    const status = lstatSync(path, { throwIfNoEntry: false });
    if (status !== undefined) bytes += status.size;
  }
  return bytes;
}

/** Reads the index under the asked root. `clock` is the one the workers of the index write their times by. */
export function readIndex(asked: ReadingAsked, clock: Clock): IndexRead {
  const catalogue = readCatalogue(asked.root);
  if (catalogue === null) return { kind: 'none' };
  try {
    const read = catalogue.reading(() => {
      const files = catalogue.files();
      return {
        files: files.length, neverRead: files.filter((file) => file.seen === null).length, withText: catalogue.filesWithText(),
        progress: catalogue.progress(asked.setting), lease: catalogue.lease(), failure: catalogue.failure(),
        text: { main: catalogue.textSeen('main'), subagent: catalogue.textSeen('subagent') },
      };
    });
    const at = clock.now();
    return { kind: 'read', reading: { at, ...read, leaseExpired: read.lease !== null && at - read.lease.renewed >= LEASE_EXPIRY_MILLISECONDS, diskBytes: bytesUnder(asked.root) } };
  } finally {
    catalogue.close();
  }
}
