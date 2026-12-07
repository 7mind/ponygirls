// What the tests of the graph share: seeded vectors in clusters, so that near neighbours are close calls and the
// graph has something to get wrong; a corpus of documents of one chunk each; and clocks.
import assert from 'node:assert/strict';
import { mkdtempSync, realpathSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import {
  VectorGraphRefusal, openVectorGraph,
  type ChunkRef, type ChunkVector, type GraphClock, type GraphRefusalReason, type Nearest, type SearchIndex, type VectorGraph, type VectorHit, type Vectors, type WorkBudget,
} from '../src/index.ts';
import type { Random } from './support.ts';
import { compareByCodePoint, putAll, randomVector } from './vector-support.ts';

/** How far a vector of a cluster lies from the cluster's centre, against the centre's length of about 1. */
const SPREAD = 0.35;
const KEY_DIGITS = 5;

/** `count` vectors around `clusters` seeded centres, in turn. */
export function clusteredVectors(random: Random, count: number, dimensions: number, clusters: number): Float32Array[] {
  const centres = Array.from({ length: clusters }, () => randomVector(random, dimensions));
  return Array.from({ length: count }, (_, at) => {
    const noise = randomVector(random, dimensions);
    return (centres[at % clusters] as Float32Array).map((value, component) => value + SPREAD * (noise[component] as number));
  });
}

export const keyOf = (document: number): string => `doc-${String(document).padStart(KEY_DIGITS, '0')}`;
const textOf = (document: number, edition: number): string => `text ${edition} of document ${document}`;

/** The one chunk of document `document` in its `edition`. */
export function chunkOf(document: number, edition: number): ChunkRef {
  return { key: keyOf(document), digest: `digest ${edition}`, start: 0, length: textOf(document, edition).length };
}

/** Puts document `document` in its `edition`: a text of one chunk, another text and digest for another edition. */
export function putDocument(index: SearchIndex, document: number, edition: number): void {
  index.put({ key: keyOf(document), digest: `digest ${edition}`, text: textOf(document, edition) });
}

/** Puts document `document` in its `edition` into `group`; with the edition held, the group alone changes. */
export function putDocumentInGroup(index: SearchIndex, document: number, edition: number, group: string): void {
  index.put({ key: keyOf(document), digest: `digest ${edition}`, text: textOf(document, edition), group });
}

/** Puts documents `from` up to `from + given.length` in their first edition, each with its vector, and returns them. */
export function putCorpus(index: SearchIndex, vectors: Vectors, from: number, given: readonly Float32Array[]): ChunkVector[] {
  index.transaction(() => given.forEach((_, at) => putDocument(index, from + at, 0)));
  const stored = given.map((vector, at) => ({ chunk: chunkOf(from + at, 0), vector }));
  putAll(vectors, stored);
  return stored;
}

/** A clock that tells a later time at every reading. */
export class SteppingClock implements GraphClock {
  private time = 0;
  private readonly step: number;
  constructor(step: number) { this.step = step; }
  now(): number {
    const time = this.time;
    this.time += this.step;
    return time;
  }
}

/** A clock on which no time passes: a budget ends by its number of vectors only. */
export const STOPPED_CLOCK: GraphClock = { now: () => 0 };
/** As much as `advance` can be given: it stops when the graph lacks nothing. */
export const TO_THE_END: WorkBudget = { vectors: Number.MAX_SAFE_INTEGER, milliseconds: Number.MAX_VALUE };
export const vectorsOnly = (vectors: number): WorkBudget => ({ vectors, milliseconds: Number.MAX_VALUE });

export function openGraph(index: SearchIndex, vectors: Vectors): VectorGraph {
  return openVectorGraph(index, vectors, { clock: STOPPED_CLOCK });
}

export function graphRefusal(call: () => unknown): GraphRefusalReason {
  try { call(); } catch (error) {
    assert.ok(error instanceof VectorGraphRefusal, `refused with a VectorGraphRefusal, not ${String(error)}`);
    return error.reason;
  }
  return assert.fail('the call was answered, not refused');
}

/** Holds an answer to what the contract says of every hit: `scores` are the scores `Vectors.exact` gives the
 *  chunks of the same scope, so a hit that is not there is not a live chunk in scope. */
export function assertHitsRight(answer: Nearest, scores: ReadonlyMap<string, number>, k: number): void {
  assert.ok(answer.hits.length <= k, `at most ${k} hits`);
  const names = answer.hits.map((hit) => nameOf(hit.chunk));
  assert.equal(new Set(names).size, names.length, 'no chunk twice');
  for (const hit of answer.hits) {
    const exact = scores.get(nameOf(hit.chunk));
    assert.notEqual(exact, undefined, `${nameOf(hit.chunk)} is a live chunk in scope`);
    assert.equal(hit.score, exact, `${nameOf(hit.chunk)} has the score of its own stored vector`);
  }
  assert.deepEqual(answer.hits, answer.hits.toSorted(inOrder), 'higher score first, then key, then start');
}

export const nameOf = (chunk: ChunkRef): string => JSON.stringify([chunk.key, chunk.digest, chunk.start, chunk.length]);
export const scoresOf = (hits: readonly VectorHit[]): Map<string, number> => new Map(hits.map((hit) => [nameOf(hit.chunk), hit.score]));

function inOrder(left: VectorHit, right: VectorHit): number {
  return right.score - left.score || compareByCodePoint(left.chunk.key, right.chunk.key) || left.chunk.start - right.chunk.start;
}

/** Runs `body` with the directory of an index that does not exist yet, removed afterwards. */
export function withDirectory(body: (directory: string) => void): void {
  const base = realpathSync(mkdtempSync(join(tmpdir(), 'pi-search-graph-')));
  try { body(join(base, 'index')); } finally { rmSync(base, { recursive: true, force: true }); }
}

export function using<T>(index: SearchIndex, body: (index: SearchIndex) => T): T {
  try { return body(index); } finally { index.close(); }
}
