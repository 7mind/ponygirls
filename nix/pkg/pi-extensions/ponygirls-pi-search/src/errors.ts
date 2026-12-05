/** Why a call was refused. A refusal is never answered with an empty result. */
export type Refusal =
  | { readonly kind: 'no-word' }
  | { readonly kind: 'word-too-long'; readonly bytes: number; readonly limit: number }
  | { readonly kind: 'too-many-words'; readonly words: number; readonly limit: number }
  | { readonly kind: 'limit-out-of-range'; readonly limit: number; readonly minimum: number; readonly maximum: number }
  | { readonly kind: 'offset-out-of-range'; readonly offset: number }
  | { readonly kind: 'offset-beyond-total'; readonly offset: number; readonly total: number }
  | { readonly kind: 'name-not-storable'; readonly field: 'key' | 'digest'; readonly cause: 'unpaired-surrogate' | 'null-character' | 'too-long' };

export class SearchRefusal extends Error {
  readonly reason: Refusal;
  constructor(reason: Refusal) {
    super(`search refused: ${describe(reason)}`);
    this.name = 'SearchRefusal';
    this.reason = reason;
  }
}

function describe(reason: Refusal): string {
  switch (reason.kind) {
    case 'no-word': return 'the query has no word character';
    case 'word-too-long': return `a word of the query has ${reason.bytes} bytes, above the limit of ${reason.limit}`;
    case 'too-many-words': return `the query asks for ${reason.words} words, above the limit of ${reason.limit}`;
    case 'limit-out-of-range': return `the limit ${reason.limit} is not a whole number from ${reason.minimum} to ${reason.maximum}`;
    case 'offset-out-of-range': return `the offset ${reason.offset} is not a whole number from 0`;
    case 'offset-beyond-total': return `the offset ${reason.offset} is beyond the ${reason.total} matching chunks`;
    case 'name-not-storable': return `the ${reason.field} cannot be stored: ${reason.cause}`;
  }
}

/** The file was emptied and rebuilt by a process of other versions while this connection was open. */
export class IndexVersionChanged extends Error {
  constructor() {
    super('the search index now has other versions than this connection was opened with; open it again');
    this.name = 'IndexVersionChanged';
  }
}
