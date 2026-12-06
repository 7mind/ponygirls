import type { SearchIndex } from '@ponygirls/pi-search';
import { groupOf, keyOf, type PartAddress } from './keys.ts';
import { digestOf } from './parts.ts';

// The two places that need the engine's groups of documents: a part is put into its file's group, and a file's
// documents are removed as its group.

/** Puts one part as one document: its key is its address, its group its file, its digest the hash of its text. */
export function putPart(index: SearchIndex, address: PartAddress, text: string): void {
  index.put({ key: keyOf(address), digest: digestOf(text), text, group: groupOf(address.file) });
}

/** Removes documents of a file, as many as the engine removes in one write transaction; how many are left. */
export function removeSomeOf(index: SearchIndex, file: number): number {
  return index.removeGroup(groupOf(file)).left;
}
