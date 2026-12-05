// The texts of the documents whose chunks are embedded. The index stores no text: the consumer gives it, and it is
// used only where its digest is the one the index holds for the document and where, cut by the chunk rule, it
// gives exactly the chunks the index holds for it.
import type { StatementSync } from 'node:sqlite';
import { chunksOf } from '../chunks.ts';
import { integer, type Store } from '../search-index.ts';
import type { ChunkRef } from '../vectors/vectors.ts';

export interface TextSource {
  /** The text of the document that the index holds under `key` with `digest`; null when the consumer cannot give it. */
  text(key: string, digest: string): string | null;
  /** The digest of a text, made as the consumer makes the digest it gives to `SearchIndex.put` with a text. The
   *  index holds digests and makes none: this is how a text that the source gives is known to be the text that
   *  was indexed. */
  digestOf(text: string): string;
}

/** Why the chunks of a document are not embedded by this object. `no-text`: the source gave null. `other-text`:
 *  the text given has another digest than the document. `other-chunks`: the text given does not cut into the
 *  chunks the index holds. `refused`: the embedding client refuses a chunk of it before anything is sent (it is
 *  beyond a bound of the configuration, or cannot be encoded). */
export type UnavailableReason = 'no-text' | 'other-text' | 'other-chunks' | 'refused';

/** A document that was found unavailable: its key and digest, and why. */
export interface UnavailableDocument { readonly key: string; readonly digest: string; readonly reason: UnavailableReason }

/** What a chunk's document gave: the chunk's text, or why there is none. */
export type ChunkText = { readonly kind: 'text'; readonly text: string } | { readonly kind: 'unavailable'; readonly reason: UnavailableReason };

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
  private readonly unavailable = new Map<string, UnavailableDocument>();
  /** The text checked last. A document of many chunks is embedded over several steps, and is read and cut once.
   *  It is a text that passed its checks and nothing else: keeping it changes nothing that a caller can see. */
  private checked: Checked | null = null;

  constructor(store: Store, source: TextSource) {
    this.store = store;
    this.source = source;
    this.selectChunks = store.database.prepare('SELECT c.start AS start, c.length AS length FROM document d JOIN chunk c ON c.document = d.id WHERE d.key = ? AND d.digest = ? ORDER BY c.start');
  }

  /** Whether the document of `chunk` is recorded as unavailable. */
  knownUnavailable(chunk: ChunkRef): boolean {
    return this.unavailable.get(chunk.key)?.digest === chunk.digest;
  }

  /** Whether the text of the document of `chunk` is at hand, so that `read` asks the source for nothing. */
  atHand(chunk: ChunkRef): boolean {
    return this.checked !== null && this.checked.key === chunk.key && this.checked.digest === chunk.digest;
  }

  /** The text of `chunk`, a chunk of the index, or why its document gives none. Nothing is recorded here: a
   *  document is unavailable for later calls once `record` is given it. */
  read(chunk: ChunkRef): ChunkText {
    const checked = this.atHand(chunk) ? this.checked : this.check(chunk.key, chunk.digest);
    if (checked === null) throw new Error('a text is at hand that was not kept');
    if ('reason' in checked) return { kind: 'unavailable', reason: checked.reason };
    // The index held other chunks for this text when the text was checked than it names now.
    if (!checked.places.has(placeOf(chunk.start, chunk.length))) return { kind: 'unavailable', reason: 'other-chunks' };
    return { kind: 'text', text: checked.text.slice(chunk.start, chunk.start + chunk.length) };
  }

  /** Records documents as unavailable: their chunks are passed over from now on, and counted. */
  record(documents: readonly UnavailableDocument[]): void {
    for (const document of documents) {
      this.unavailable.set(document.key, document);
      if (this.checked !== null && this.checked.key === document.key && this.checked.digest === document.digest) this.checked = null;
    }
  }

  /** The keys of the documents that are unavailable and that the index still holds with the digest they had then.
   *  `digestOf` reads the digest the index holds under a key now. */
  unavailableKeys(digestOf: (key: string) => string | null): ReadonlySet<string> {
    for (const [key, document] of this.unavailable) {
      if (digestOf(key) !== document.digest) this.unavailable.delete(key);
    }
    return new Set(this.unavailable.keys());
  }

  private check(key: string, digest: string): Checked | { readonly reason: UnavailableReason } {
    const text = this.source.text(key, digest);
    if (text === null) return { reason: 'no-text' };
    // The digest is the one value of the text that the index was given with it.
    if (this.source.digestOf(text) !== digest) return { reason: 'other-text' };
    const held = this.store.reading(() => this.selectChunks.all(key, digest).map((row) => placeOf(integer(row, 'start'), integer(row, 'length'))));
    const cut = chunksOf(text).map((chunk) => placeOf(chunk.start, chunk.length));
    if (cut.length !== held.length || cut.some((place, at) => place !== held[at])) return { reason: 'other-chunks' };
    this.checked = { key, digest, text, places: new Set(held) };
    return this.checked;
  }
}
