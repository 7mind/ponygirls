// The texts of the documents whose chunks are embedded. The index stores no text: the consumer gives it, and its
// text for a key and a digest is trusted to be the text it indexed under them. One cheap check guards against a
// bug of the consumer, and is no proof of identity: cut by the chunk rule, the text must give exactly the chunks
// the index holds for the document. No digest of a text is made or compared here: a digest is the consumer's own
// name for a text.
import type { StatementSync } from 'node:sqlite';
import { chunksOf } from '../chunks.ts';
import { integer, type Store } from '../search-index.ts';
import type { ChunkRef } from '../vectors/vectors.ts';

export interface TextSource {
  /** The text of the document that the index holds under `key` with `digest`; null when the consumer cannot give it. */
  text(key: string, digest: string): string | null;
}

/** Why the chunks of a document are not embedded by this object. `no-text`: the source gave null. `other-chunks`:
 *  the text given does not cut into the chunks the index holds. `refused`: the embedding client refuses a chunk of
 *  it before anything is sent (it is beyond a bound of the configuration, or cannot be encoded). */
export type UnavailableReason = 'no-text' | 'other-chunks' | 'refused';

interface Unavailable { readonly digest: string; readonly reason: UnavailableReason }
/** A text that was checked against the index, with the places of its chunks. */
interface Checked { readonly key: string; readonly digest: string; readonly text: string; readonly places: ReadonlySet<string> }

const PLACE_SEPARATOR = ':';

function placeOf(start: number, length: number): string {
  return `${start}${PLACE_SEPARATOR}${length}`;
}

export class DocumentTexts {
  private readonly store: Store;
  private readonly source: TextSource;
  private readonly selectChunks: StatementSync;
  /** The documents found unavailable, by key; one of another digest than the index holds now is no longer meant. */
  private readonly unavailable = new Map<string, Unavailable>();
  /** The text checked last. A document of many chunks is embedded over several steps, and is read and cut once. */
  private checked: Checked | null = null;

  constructor(store: Store, source: TextSource) {
    this.store = store;
    this.source = source;
    this.selectChunks = store.database.prepare('SELECT c.start AS start, c.length AS length FROM document d JOIN chunk c ON c.document = d.id WHERE d.key = ? AND d.digest = ? ORDER BY c.start');
  }

  /** Whether the document of `chunk` was found unavailable, without asking the source. */
  knownUnavailable(chunk: ChunkRef): boolean {
    return this.unavailable.get(chunk.key)?.digest === chunk.digest;
  }

  /** Whether the text of the document of `chunk` is at hand, so that `textOf` asks the source for nothing. */
  atHand(chunk: ChunkRef): boolean {
    return this.checked !== null && this.checked.key === chunk.key && this.checked.digest === chunk.digest;
  }

  /** The text of `chunk`, a chunk of the index; null where its document is unavailable. */
  textOf(chunk: ChunkRef): string | null {
    if (this.knownUnavailable(chunk)) return null;
    const checked = this.atHand(chunk) ? this.checked : this.check(chunk.key, chunk.digest);
    if (checked === null) return null;
    if (!checked.places.has(placeOf(chunk.start, chunk.length))) {
      // The index held other chunks for this text when the text was checked than it names now.
      this.markUnavailable(chunk, 'other-chunks');
      return null;
    }
    return checked.text.slice(chunk.start, chunk.start + chunk.length);
  }

  markUnavailable(chunk: ChunkRef, reason: UnavailableReason): void {
    this.unavailable.set(chunk.key, { digest: chunk.digest, reason });
    if (this.atHand(chunk)) this.checked = null;
  }

  /** The keys of the documents that are unavailable and that the index still holds with the digest they had then.
   *  `digestOf` reads the digest the index holds under a key now. */
  unavailableKeys(digestOf: (key: string) => string | null): ReadonlySet<string> {
    for (const [key, document] of this.unavailable) {
      if (digestOf(key) !== document.digest) this.unavailable.delete(key);
    }
    return new Set(this.unavailable.keys());
  }

  private check(key: string, digest: string): Checked | null {
    const text = this.source.text(key, digest);
    if (text === null) {
      this.unavailable.set(key, { digest, reason: 'no-text' });
      return null;
    }
    const held = this.store.reading(() => this.selectChunks.all(key, digest).map((row) => placeOf(integer(row, 'start'), integer(row, 'length'))));
    const cut = chunksOf(text).map((chunk) => placeOf(chunk.start, chunk.length));
    if (cut.length !== held.length || cut.some((place, at) => place !== held[at])) {
      this.unavailable.set(key, { digest, reason: 'other-chunks' });
      return null;
    }
    this.checked = { key, digest, text, places: new Set(held) };
    return this.checked;
  }
}
