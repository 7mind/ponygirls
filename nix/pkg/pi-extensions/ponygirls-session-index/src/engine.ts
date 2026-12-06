import type { SearchIndex } from '@ponygirls/pi-search';
import { LeaseLost } from './catalogue.ts';
import { groupOf, keyOf, type PartAddress } from './keys.ts';
import { digestOf } from './parts.ts';

// The two places that need the engine's groups of documents: a part is put into its file's group, and a file's
// documents are removed as its group.

/** Puts one part as one document: its key is its address, its group its file, its digest the hash of its text. */
export function putPart(index: SearchIndex, address: PartAddress, text: string): void {
  index.put({ key: keyOf(address), digest: digestOf(text), text, group: groupOf(address.file) });
}

/** Removes documents of a file, as many as the engine removes in one write transaction; whether more are left. */
export function removeSomeOf(index: SearchIndex, file: number): boolean {
  return index.removeGroup(groupOf(file)).more;
}

// The lease is a row of the catalogue, and an index is another database: a worker that lost the lease while it
// stood still could still commit to an index. So each index also names its writer, in a document of its own
// that has no text: its key is no part's key, and its digest is the holder's name. Whoever takes the lease names
// itself in both indices before it does anything else, and every write of a worker is one transaction that first
// reads that name. A worker that is no longer named cannot write, and what it wrote before was written before the
// new holder began.
const HOLDER_KEY = 'holder';
const NO_TEXT = '';

export function nameHolder(index: SearchIndex, holder: string): void {
  index.put({ key: HOLDER_KEY, digest: holder, text: NO_TEXT });
}

/** Whether a worker ever named itself in the index: false for an index that is new or was emptied. */
export function namesHolder(index: SearchIndex): boolean {
  return index.digestOf(HOLDER_KEY) !== null;
}

/** Runs `body` in one write transaction of the index as its named writer, or throws `LeaseLost` and writes nothing. */
export function asHolderOf<T>(index: SearchIndex, holder: string, body: () => T): T {
  return index.transaction(() => {
    if (index.digestOf(HOLDER_KEY) !== holder) throw new LeaseLost();
    return body();
  });
}

/** The documents of an index that are parts: all but the one that names its writer. */
export function partDocuments(index: SearchIndex): number {
  return index.counts().documents - (index.digestOf(HOLDER_KEY) === null ? 0 : 1);
}
