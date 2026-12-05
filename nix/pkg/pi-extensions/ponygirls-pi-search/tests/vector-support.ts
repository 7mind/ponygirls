// What the tests of the vectors share: seeded vectors, and the stored form, the score and the order of an answer
// written out here, apart from the code under test.
import { chunksOf } from '../src/chunks.ts';
import type { ChunkRef, ChunkVector, VectorHit, Vectors } from '../src/index.ts';
import { MAX_VECTOR_BATCH } from '../src/index.ts';
import type { Random } from './support.ts';

const RANDOM_STEPS = 1 << 20;

/** A vector with components between -1 and 1, none of them all zero in practice. */
export function randomVector(random: Random, dimensions: number): Float32Array {
  return Float32Array.from({ length: dimensions }, () => (random.below(RANDOM_STEPS) + 0.5) / RANDOM_STEPS * 2 - 1);
}

/** A vector at unit length as a 4-byte float has it: the norm from the squares added in order in double precision. */
export function unitForm(vector: Float32Array): Float32Array {
  let squares = 0;
  for (const value of vector) squares += value * value;
  const norm = Math.sqrt(squares);
  return Float32Array.from(vector, (value) => Math.fround(value / norm));
}

/** What the store keeps of a vector: its unit form, each component rounded to the nearest 2-byte float. */
export function storedForm(vector: Float32Array): Float32Array {
  return Float32Array.from(unitForm(vector), (value) => Math.f16round(value));
}

/** The order of keys by code point, which is not the order of JavaScript's `<` above U+FFFF. */
export function compareByCodePoint(left: string, right: string): number {
  const one = Array.from(left, (character) => character.codePointAt(0) as number);
  const other = Array.from(right, (character) => character.codePointAt(0) as number);
  for (let at = 0; at < one.length && at < other.length; at++) {
    if (one[at] !== other[at]) return (one[at] as number) - (other[at] as number);
  }
  return one.length - other.length;
}

/** Vectors as the store keeps them, worked out here from the vectors given. */
export function storedForms(vectors: readonly ChunkVector[]): ChunkVector[] {
  return vectors.map(({ chunk, vector }) => ({ chunk, vector: storedForm(vector) }));
}

/** The `k` best of `stored` for `query` by a plain loop over every one: the score is the products of the components
 *  of the query's unit form and of the stored vector, added in order; higher score first, then key, then start. */
export function nearestByLoop(query: Float32Array, stored: readonly ChunkVector[], k: number): VectorHit[] {
  const direction = unitForm(query);
  const hits: VectorHit[] = [];
  for (const { chunk, vector } of stored) {
    let sum = 0;
    for (let component = 0; component < direction.length; component++) sum += (direction[component] as number) * (vector[component] as number);
    hits.push({ chunk, score: sum });
  }
  hits.sort((left, right) => right.score - left.score || compareByCodePoint(left.chunk.key, right.chunk.key) || left.chunk.start - right.chunk.start);
  return hits.slice(0, k);
}

/** The chunks that a document of `text` has under `key` with `digest`. */
export function chunkRefs(key: string, digest: string, text: string): ChunkRef[] {
  return chunksOf(text).map((chunk) => ({ key, digest, start: chunk.start, length: chunk.length }));
}

/** A text of `chunks` chunks: lines that fill a chunk each. */
export function textOfChunks(chunks: number, word: string): string {
  const line = `${`${word} `.repeat(Math.floor(2040 / (word.length + 1)))}\n`;
  return line.repeat(chunks);
}

/** Puts `vectors` in calls of at most the bound. */
export function putAll(target: Vectors, vectors: readonly ChunkVector[]): void {
  for (let from = 0; from < vectors.length; from += MAX_VECTOR_BATCH) target.put(vectors.slice(from, from + MAX_VECTOR_BATCH));
}

export const place = (chunk: ChunkRef): string => `${chunk.key} ${chunk.start} ${chunk.length}`;
