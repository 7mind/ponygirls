/**
 * The scripted vectors of the suite's embedding endpoint (`embedding/endpoint.ts`), which the in-memory service computes
 * too: one function, so that both worlds rank the same texts alike. They establish the contract's behaviour (what is
 * counted, returned and paged), never semantic quality.
 *
 * A vector has a constant first dimension, so that none is zero, and one dimension per concept: each word of a
 * concept adds `CONCEPT_WEIGHT` to it. Every other word, a prefix included, adds nothing. The two words of a concept
 * share no word for a lexical search, so a message can be the nearest to a query without sharing a word with it.
 */

export const DIMENSIONS = 4;
/** The model and revision the throwaway server's configuration names. */
export const SCRIPTED_MODEL = "contract-suite-scripted";
export const SCRIPTED_REVISION = "concepts-v1";
/** The prefixes the throwaway server puts before a document and a query; the endpoint tells the two apart by them. */
export const DOCUMENT_PREFIX = "document: ";
export const QUERY_PREFIX = "query: ";
const CONCEPT_WEIGHT = 4;

/** Words of one concept: a place where ships stay, a field of grass. */
export const CONCEPT = Object.freeze({
  harbour: ["harbour", "anchorage"],
  meadow: ["meadow", "pasture"],
});
const DIMENSION_OF: ReadonlyMap<string, number> = new Map([
  ...CONCEPT.harbour.map((word): [string, number] => [word, 1]),
  ...CONCEPT.meadow.map((word): [string, number] => [word, 2]),
]);

export function scriptedVector(text: string): number[] {
  const vector = new Array<number>(DIMENSIONS).fill(0);
  vector[0] = 1;
  for (const word of text.toLowerCase().match(/[\p{L}\p{N}]+/gu) ?? []) {
    const dimension = DIMENSION_OF.get(word);
    if (dimension !== undefined) vector[dimension] += CONCEPT_WEIGHT;
  }
  return vector;
}

/** 1 minus the cosine of the two vectors (the library's `<=>`): 0 for the same direction. */
export function cosineDistance(a: readonly number[], b: readonly number[]): number {
  if (a.length !== b.length) throw new Error("vectors of different dimensions");
  let dot = 0;
  let normA = 0;
  let normB = 0;
  for (let i = 0; i < a.length; i++) {
    dot += a[i] * b[i];
    normA += a[i] * a[i];
    normB += b[i] * b[i];
  }
  return 1 - dot / Math.sqrt(normA * normB);
}
