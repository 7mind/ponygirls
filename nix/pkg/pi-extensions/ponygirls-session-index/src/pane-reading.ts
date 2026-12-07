import { lstatSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { readCatalogue, type Failure, type Lease, type Progress, type TextCounts } from './catalogue.ts';
import { LEASE_EXPIRY_MILLISECONDS, type Clock } from './indexer.ts';
import type { MeaningAsked, MeaningState } from './meaning-state.ts';
import type { Origin, Setting } from './setting.ts';

// What the two panes read of an index, when they open: its catalogue and the size of its files. It runs in a
// process of its own (`pane-thread.ts`), never in a session's: the catalogue's reads grow with its rows and
// wait for another connection's lock. Nothing here writes, and nothing is made where no catalogue is.

/** What a pane asks: the index's directory, the setting whose progress is wanted, and the agent directory whose
 *  search settings name the embedding service. */
/** `meaning`: whether the state of the search by meaning is read too. The status pane asks for it; the settings
 *  pane shows nothing of it and reads the catalogue alone. */
export interface ReadingAsked { readonly root: string; readonly setting: Setting; readonly agentDirectory: string; readonly meaning: boolean }

/** The state of the search by meaning as a pane has it: none where the index has no conversation index yet; the
 *  reader's own words where its reading failed, which leaves the other facts as they are. */
export type MeaningRead = { readonly kind: 'none' } | { readonly kind: 'state'; readonly state: MeaningState } | { readonly kind: 'failed'; readonly reason: string };

/** The catalogue of one moment, and the directory just after. */
export interface IndexReading {
  /** The clock when the catalogue was read: the ages of the lease and of the failure are counted from it. */
  readonly at: number;
  /** The session files that have a row. */
  readonly files: number;
  /** Those of them that the worker has not settled yet: `seen` is null. */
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
  /** How far the search by meaning is. */
  readonly meaning: MeaningRead;
}

/** `none`: no catalogue is there (yet). */
export type IndexRead = { readonly kind: 'none' } | { readonly kind: 'read'; readonly reading: IndexReading };
/** The catalogue and the directory alone, as `readIndex` reads them. */
export type CatalogueRead = { readonly kind: 'none' } | { readonly kind: 'read'; readonly reading: Omit<IndexReading, 'meaning'> };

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

/** Everything a pane reads of an index: its catalogue and directory, and then, only where that is asked and
 *  there is a catalogue, the state of the search by meaning through `meaning` (`readMeaning` of
 *  `meaning-state.ts`), which opens the conversation index and asks no service. */
export async function readPane(asked: ReadingAsked, clock: Clock, meaning: (asked: MeaningAsked) => Promise<MeaningState | null>): Promise<IndexRead> {
  const read = readIndex(asked, clock);
  if (read.kind === 'none') return read;
  if (!asked.meaning) return { kind: 'read', reading: { ...read.reading, meaning: { kind: 'none' } } };
  let state: MeaningRead;
  try {
    const found = await meaning({ root: asked.root, agentDirectory: asked.agentDirectory });
    state = found === null ? { kind: 'none' } : { kind: 'state', state: found };
  } catch (error) {
    state = { kind: 'failed', reason: error instanceof Error ? error.message : String(error) };
  }
  return { kind: 'read', reading: { ...read.reading, meaning: state } };
}

/** Reads the catalogue and the directory of the index under the asked root. `clock` is the one the workers of
 *  the index write their times by. */
export function readIndex(asked: Pick<ReadingAsked, 'root' | 'setting'>, clock: Clock): CatalogueRead {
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
