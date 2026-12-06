import type { ChunkRef } from './vectors.ts';

/** Why a call on the vectors was refused. `at` is the place of the vector in the call. */
export type VectorRefusalReason =
  | { readonly kind: 'wrong-dimensions'; readonly at: number; readonly dimensions: number; readonly expected: number }
  | { readonly kind: 'not-finite'; readonly at: number; readonly component: number }
  | { readonly kind: 'zero-vector'; readonly at: number }
  | { readonly kind: 'not-a-chunk'; readonly at: number; readonly chunk: ChunkRef }
  | { readonly kind: 'too-many-vectors'; readonly vectors: number; readonly limit: number }
  /** The vectors are not narrowed to groups: a scope of groups is refused, not ignored. */
  | { readonly kind: 'scope-of-groups' }
  | { readonly kind: 'k-out-of-range'; readonly k: number; readonly minimum: number; readonly maximum: number }
  | { readonly kind: 'limit-out-of-range'; readonly limit: number; readonly minimum: number; readonly maximum: number }
  | { readonly kind: 'id-out-of-range'; readonly id: number }
  | { readonly kind: 'space-not-storable'; readonly cause: 'unpaired-surrogate' | 'null-character' | 'too-long' | 'dimensions' }
  | { readonly kind: 'space-of-other-dimensions'; readonly id: string; readonly dimensions: number; readonly held: number };

export class VectorRefusal extends Error {
  readonly reason: VectorRefusalReason;
  constructor(reason: VectorRefusalReason) {
    super(`vectors refused: ${describe(reason)}`);
    this.name = 'VectorRefusal';
    this.reason = reason;
  }
}

function describe(reason: VectorRefusalReason): string {
  switch (reason.kind) {
    case 'wrong-dimensions': return `vector ${reason.at} has ${reason.dimensions} components, the space has ${reason.expected}`;
    case 'not-finite': return `component ${reason.component} of vector ${reason.at} is not a finite number`;
    case 'zero-vector': return `vector ${reason.at} has no direction: every component is zero`;
    case 'not-a-chunk': return `vector ${reason.at} is for a chunk of a text the index does not hold now`;
    case 'too-many-vectors': return `${reason.vectors} vectors in one call, above the limit of ${reason.limit}`;
    case 'scope-of-groups': return 'the vectors are not narrowed to groups';
    case 'k-out-of-range': return `k ${reason.k} is not a whole number from ${reason.minimum} to ${reason.maximum}`;
    case 'limit-out-of-range': return `the limit ${reason.limit} is not a whole number from ${reason.minimum} to ${reason.maximum}`;
    case 'id-out-of-range': return `the id ${reason.id} is not a whole number`;
    case 'space-not-storable': return `the space cannot be stored: ${reason.cause}`;
    case 'space-of-other-dimensions': return `the space ${reason.id} is held with ${reason.held} dimensions, not ${reason.dimensions}`;
  }
}
