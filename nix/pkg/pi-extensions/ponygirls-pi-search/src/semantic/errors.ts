import type { EmbeddingFailure } from '../embedding/errors.ts';
import type { Refusal } from '../errors.ts';

/** Why an object holds: it sends no more texts and answers no search for the rest of its life. */
export type HoldReason =
  /** The service answered under another identity than the adopted one, or without a stamp. */
  | { readonly kind: 'another-identity'; readonly stamp: 'absent' | 'other' }
  /** The index has adopted another manifest since, through another object: `space` is the id of that manifest's
   *  space. null: the index records no adoption any more. */
  | { readonly kind: 'superseded'; readonly space: string | null };

/** Why a call was refused. A search is refused, and never answered in another mode or with one leg. */
export type SemanticRefusalReason =
  /** No embedding service is configured. */
  | { readonly kind: 'not-configured' }
  /** No manifest is adopted yet. `failure`: why the last attempt to learn it failed; null before the first. */
  | { readonly kind: 'not-adopted'; readonly failure: EmbeddingFailure | null }
  | { readonly kind: 'held'; readonly hold: HoldReason }
  /** The query could not be embedded. */
  | { readonly kind: 'embedding-failed'; readonly failure: EmbeddingFailure }
  /** The word leg of a hybrid search refuses the query. */
  | { readonly kind: 'words-refused'; readonly refusal: Refusal }
  | { readonly kind: 'blank-query' }
  | { readonly kind: 'query-too-long'; readonly units: number; readonly limit: number }
  | { readonly kind: 'limit-out-of-range'; readonly limit: number; readonly minimum: number; readonly maximum: number }
  | { readonly kind: 'offset-out-of-range'; readonly offset: number }
  /** The page does not lie within the best of each leg that are ranked. */
  | { readonly kind: 'beyond-window'; readonly offset: number; readonly limit: number; readonly window: number }
  | { readonly kind: 'offset-beyond-ranked'; readonly offset: number; readonly ranked: number }
  | { readonly kind: 'budget-out-of-range'; readonly vectors: number; readonly milliseconds: number }
  | { readonly kind: 'save-policy-out-of-range'; readonly afterVectors: number; readonly intervalMilliseconds: number }
  /** A step was asked for while another one of this object was running. */
  | { readonly kind: 'step-running' }
  | { readonly kind: 'cancelled' }
  | { readonly kind: 'closed' };

export class SemanticRefusal extends Error {
  readonly reason: SemanticRefusalReason;
  constructor(reason: SemanticRefusalReason) {
    super(`semantic search refused: ${describe(reason)}`);
    this.name = 'SemanticRefusal';
    this.reason = reason;
  }
}

function describe(reason: SemanticRefusalReason): string {
  switch (reason.kind) {
    case 'not-configured': return 'no embedding service is configured';
    case 'not-adopted': return reason.failure === null ? 'no manifest is adopted yet' : `no manifest is adopted yet: the service could not be asked (${reason.failure.kind})`;
    case 'held': return reason.hold.kind === 'another-identity' ? 'the embedding service answers under another identity than the adopted one' : 'the index has adopted another manifest since';
    case 'embedding-failed': return `the query could not be embedded (${reason.failure.kind})`;
    case 'words-refused': return `the word search refuses the query (${reason.refusal.kind})`;
    case 'blank-query': return 'the query is blank';
    case 'query-too-long': return `the query has ${reason.units} UTF-16 units, above the limit of ${reason.limit}`;
    case 'limit-out-of-range': return `the limit ${reason.limit} is not a whole number from ${reason.minimum} to ${reason.maximum}`;
    case 'offset-out-of-range': return `the offset ${reason.offset} is not a whole number from 0`;
    case 'beyond-window': return `a page of ${reason.limit} from ${reason.offset} does not lie within the best ${reason.window} of a leg`;
    case 'offset-beyond-ranked': return `the offset ${reason.offset} is beyond the ${reason.ranked} ranked chunks`;
    case 'budget-out-of-range': return `a budget of ${reason.vectors} vectors and ${reason.milliseconds} milliseconds is not a whole number of vectors from 1 and a time above 0`;
    case 'save-policy-out-of-range': return `a graph saved after ${reason.afterVectors} vectors and ${reason.intervalMilliseconds} milliseconds is not a whole number of vectors from 1 and a time from 0`;
    case 'step-running': return 'a step of this object is running';
    case 'cancelled': return 'the call was cancelled';
    case 'closed': return 'the semantic search is closed';
  }
}
