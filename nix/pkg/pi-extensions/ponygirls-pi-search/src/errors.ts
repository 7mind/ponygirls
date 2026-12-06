/** Why a call was refused. A refusal is never answered with an empty result. */
export type Refusal =
  | { readonly kind: 'query-too-long'; readonly units: number; readonly limit: number }
  | { readonly kind: 'no-word' }
  | { readonly kind: 'word-too-long'; readonly bytes: number; readonly limit: number }
  | { readonly kind: 'limit-out-of-range'; readonly limit: number; readonly minimum: number; readonly maximum: number }
  | { readonly kind: 'offset-out-of-range'; readonly offset: number }
  | { readonly kind: 'offset-beyond-total'; readonly offset: number; readonly total: number }
  | { readonly kind: 'name-not-storable'; readonly field: 'key' | 'digest' | 'group'; readonly cause: 'unpaired-surrogate' | 'null-character' | 'too-long' };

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
    case 'query-too-long': return `the query has ${reason.units} UTF-16 units, above the limit of ${reason.limit}`;
    case 'no-word': return 'the query has no word character';
    case 'word-too-long': return `a word of the query has ${reason.bytes} bytes, above the limit of ${reason.limit}`;
    case 'limit-out-of-range': return `the limit ${reason.limit} is not a whole number from ${reason.minimum} to ${reason.maximum}`;
    case 'offset-out-of-range': return `the offset ${reason.offset} is not a whole number from 0`;
    case 'offset-beyond-total': return `the offset ${reason.offset} is beyond the ${reason.total} matching chunks`;
    case 'name-not-storable': return `the ${reason.field} cannot be stored: ${reason.cause}`;
  }
}

/** The directory of an index is not the user's own, or its group or others can read, write or enter it. */
export class IndexDirectoryNotPrivate extends Error {
  readonly directory: string;
  readonly reason: 'not-owned' | 'accessible-to-others';
  constructor(directory: string, reason: 'not-owned' | 'accessible-to-others') {
    super(`the search index directory is not private (${reason}): ${directory}`);
    this.name = 'IndexDirectoryNotPrivate';
    this.directory = directory;
    this.reason = reason;
  }
}

/** The real path of the directory of an index is not valid UTF-8, so no JavaScript string names it. */
export class IndexDirectoryNotNameable extends Error {
  readonly directory: string;
  constructor(directory: string) {
    super(`the real path of the search index directory is not valid UTF-8: ${directory}`);
    this.name = 'IndexDirectoryNotNameable';
    this.directory = directory;
  }
}

/** The index was emptied and rebuilt by a process of other versions while this connection was open. */
export class IndexVersionChanged extends Error {
  constructor() {
    super('the search index now has other versions than this connection was opened with; open it again');
    this.name = 'IndexVersionChanged';
  }
}
