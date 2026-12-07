// What the tests of the search by meaning share: an embedding service that is a local HTTP server, which the
// engine's own client asks, with vectors that are a fixed function of a text; and an oracle that ranks the parts
// of fixture files by those vectors and by words (its own BM25), from a plain scan of the files.
import { createHash } from 'node:crypto';
import { writeFileSync } from 'node:fs';
import { createServer, type IncomingMessage, type ServerResponse } from 'node:http';
import type { AddressInfo } from 'node:net';
import { join } from 'node:path';
import {
  LEG_WINDOW, RECIPROCAL_RANK_CONSTANT, SEARCH_SETTINGS_FILE, SPACE_HEADER, embeddingService, manifestDocument, manifestId, nodeEmbeddingDependencies,
  openSearchIndex, openSemanticReader,
  type EmbeddingConfiguration, type EmbeddingManifest, type EmbeddingService,
} from '@ponygirls/pi-search';
import { compareInstants } from '../src/dates.ts';
import { GRAPH_DIRECTORY } from '../src/embedding.ts';
import type { Filter } from '../src/question.ts';
import type { Meaning } from '../src/ranked.ts';
import type { Redaction } from '../src/redaction.ts';
import { INDEX_DIRECTORIES, type SessionIndex } from '../src/session-index.ts';
import { at, type Fixture } from './recall-support.ts';
import { WHOLE_FILE, countedParts, isConversation } from './support.ts';

// --------------------------------------------------------------------------------------------- scripted vectors

/** Wide enough that two texts seldom share a component by chance: what they mean decides their score. */
export const DIMENSIONS = 256;
/** A vector has this many components that are not zero, each of `COMPONENT`: its length is exactly 1, the 2-byte
 *  floats of the store hold it exactly, and every score is a multiple of 1/16 that no rounding touches. So the
 *  oracle's order is the engine's, ties too. */
const SET_COMPONENTS = 16;
const COMPONENT = 0.25;
/** Each concept has two components of its own; what a text has fewer of is filled from the text's own digest. */
const CONCEPT_COMPONENTS = 2;
const CONCEPTS = 8;
const FILLER_FROM = CONCEPTS * CONCEPT_COMPONENTS;

/** The words that mean a concept. The first of each is a word of the fixtures' vocabulary; the others stand in no
 *  fixture, so a query of them shares no word with any passage and still means some. */
export const MEANINGS: readonly (readonly string[])[] = [
  ['alpha', 'apex', 'foremost'], ['bravo', 'applause'], ['charlie', 'chaplin'], ['delta', 'estuary'],
  ['echo', 'resound'], ['foxtrot', 'ballroom'], ['golf', 'fairway'], ['hotel', 'lodging'],
];
const CONCEPT_OF = new Map(MEANINGS.flatMap((words, concept) => words.map((word) => [word, concept] as const)));
export const wordsOf = (value: string): string[] => value.toLowerCase().split(/[^a-z0-9]+/).filter((word) => word !== '');

/** The vector of a text under a model's revision: two components for each concept that a word of the text means,
 *  and the rest of its sixteen from the digest of its words. Texts of the same concepts are close; another
 *  revision is another function. */
export function scriptedVector(text: string, revision: string): number[] {
  const vector = new Array<number>(DIMENSIONS).fill(0);
  const shift = createHash('sha256').update(revision).digest()[0]! % CONCEPTS;
  const concepts = new Set(wordsOf(text).flatMap((word) => { const concept = CONCEPT_OF.get(word); return concept === undefined ? [] : [(concept + shift) % CONCEPTS]; }));
  let set = 0;
  for (const concept of concepts) for (let own = 0; own < CONCEPT_COMPONENTS; own++) { vector[concept * CONCEPT_COMPONENTS + own] = COMPONENT; set += 1; }
  const digest = createHash('sha256').update(`${revision}\n${wordsOf(text).join(' ')}`).digest();
  for (let at = 0; set < SET_COMPONENTS; at++) {
    const place = FILLER_FROM + ((digest[at % digest.length]! + at * 7) % (DIMENSIONS - FILLER_FROM));
    if (vector[place] !== 0) continue;
    vector[place] = COMPONENT;
    set += 1;
  }
  return vector;
}

export function score(left: readonly number[], right: readonly number[]): number {
  let sum = 0;
  for (let component = 0; component < left.length; component++) sum += left[component]! * right[component]!;
  return sum;
}

// --------------------------------------------------------------------------------------------- scripted service

const MANIFEST_PATH = '/v1/embeddings/manifest';
const OPERATION_PATH = '/v1/embeddings';
const QUERY_PREFIX = 'query: ';
const DOCUMENT_PREFIX = 'document: ';

export function manifestOf(revision: string): EmbeddingManifest {
  return {
    space: { model: 'scripted/model', revision, dimensions: DIMENSIONS, sendDimensions: false, queryPrefix: QUERY_PREFIX, documentPrefix: DOCUMENT_PREFIX, normalization: 'cosine' },
    details: { name: 'Scripted', weights: 'a'.repeat(64), runtime: 'none', dtype: 'float32', pooling: 'mean', maxInputTokens: 512, nativeDimensions: DIMENSIONS, matryoshka: [DIMENSIONS] },
  };
}

/** A request that came: its texts without their prefix, and the revision of the model that was served then. */
export interface Asked { readonly kind: 'manifest' | 'documents' | 'query'; readonly texts: readonly string[]; readonly revision: string }

export interface ScriptedService {
  readonly origin: string;
  /** Every request that came, in the order of their coming. */
  readonly asked: Asked[];
  /** The revision of the model that is served: another one is another manifest and another space. */
  revision: string;
  /** null: requests are answered. A number: every request for vectors is answered with that status. */
  failing: number | null;
  /** Called when a request has come, before it is answered: a test acts between two requests here, or holds the
   *  answer back by a promise. */
  coming: (asked: Asked) => void | Promise<void>;
  /** The texts of the requests for documents so far, without their prefix. */
  documents(): string[];
  queries(): string[];
  close(): Promise<void>;
}

async function bodyOf(request: IncomingMessage): Promise<string> {
  const chunks: Buffer[] = [];
  for await (const chunk of request) chunks.push(chunk as Buffer);
  return Buffer.concat(chunks).toString('utf8');
}

/** Starts the service on a port of this host. */
export async function scriptedService(): Promise<ScriptedService> {
  const service: Omit<ScriptedService, 'origin' | 'close'> = {
    asked: [], revision: 'r1', failing: null, coming: () => {},
    documents: () => service.asked.flatMap((asked) => asked.kind === 'documents' ? asked.texts : []),
    queries: () => service.asked.flatMap((asked) => asked.kind === 'query' ? asked.texts : []),
  };
  const answer = async (request: IncomingMessage, response: ServerResponse): Promise<void> => {
    const body = await bodyOf(request);
    if (request.method === 'GET' && request.url === MANIFEST_PATH) {
      const asked: Asked = { kind: 'manifest', texts: [], revision: service.revision };
      service.asked.push(asked);
      const manifest = manifestOf(service.revision);
      await service.coming(asked);
      response.writeHead(200, { 'Content-Type': 'application/json' });
      response.end(manifestDocument(manifest));
      return;
    }
    const inputs = (JSON.parse(body) as { input: string[] }).input;
    const query = inputs.length === 1 && inputs[0]!.startsWith(QUERY_PREFIX);
    const texts = inputs.map((input) => input.slice((query ? QUERY_PREFIX : DOCUMENT_PREFIX).length));
    // The model that answers is the one served when the request came.
    const revision = service.revision;
    const asked: Asked = { kind: query ? 'query' : 'documents', texts, revision };
    service.asked.push(asked);
    const failing = service.failing;
    await service.coming(asked);
    if (failing !== null) { response.writeHead(failing); response.end(); return; }
    response.writeHead(200, { 'Content-Type': 'application/json', [SPACE_HEADER]: manifestId(manifestOf(revision)) });
    response.end(JSON.stringify({ object: 'list', data: texts.map((text, index) => ({ object: 'embedding', index, embedding: scriptedVector(text, revision) })) }));
  };
  const server = createServer((request, response) => { void answer(request, response); });
  await new Promise<void>((resolve) => { server.listen(0, '127.0.0.1', resolve); });
  return Object.assign(service, {
    origin: `http://127.0.0.1:${(server.address() as AddressInfo).port}`,
    close: async (): Promise<void> => {
      server.closeAllConnections();
      await new Promise<void>((resolve) => { server.close(() => resolve()); });
    },
  });
}

/** The configuration that names the service, as the search settings hold one. The credential file is in `directory`. */
export function configurationOf(service: ScriptedService, directory: string): EmbeddingConfiguration {
  const credentialFile = join(directory, 'embedding-credential');
  writeFileSync(credentialFile, '');
  return {
    operationUrl: `${service.origin}${OPERATION_PATH}`, credentialFile, manifestUrl: `${service.origin}${MANIFEST_PATH}`,
    model: null, revision: null, dimensions: null, sendDimensions: null, queryPrefix: null, documentPrefix: null, normalization: null,
    deadlineMs: 30_000, maxBatch: 16, maxInputBytes: 16_384, maxRequestBytes: 1_048_576, maxResponseBytes: 8_388_608,
  };
}

/** Writes the search settings of an agent directory so that they name the service. */
export function writeSettings(agentDirectory: string, service: ScriptedService): EmbeddingConfiguration {
  const configuration = configurationOf(service, agentDirectory);
  writeFileSync(join(agentDirectory, SEARCH_SETTINGS_FILE), JSON.stringify({ version: 1, embedding: configuration }));
  return configuration;
}

/** How many passages of the conversation index under `root` have a vector of the adopted model, counted now by
 *  the engine (a join over every vector, which no reading of a pane pays): null where no model is adopted. */
export async function vectorsNow(root: string, sources: Pick<Meaning, 'configured' | 'service' | 'files'>): Promise<number | null> {
  const configuration = await sources.configured();
  if (configuration === null) return null;
  const conversation = openSearchIndex({ directory: join(root, INDEX_DIRECTORIES.conversation) });
  try {
    const reader = openSemanticReader({ index: conversation, service: sources.service(configuration), graphDirectory: join(root, GRAPH_DIRECTORY), dependencies: { files: sources.files } });
    try {
      const status = reader.status();
      return status.adopted === null ? null : status.chunks - reader.unembedded({ kind: 'all' });
    } finally { reader.close(); }
  } finally { conversation.close(); }
}

/** The engine's own client. */
export const clientOf = (configuration: EmbeddingConfiguration): EmbeddingService => embeddingService(configuration, nodeEmbeddingDependencies());

// ------------------------------------------------------------------------------------------------------- oracle

/** A conversation part of a fixture file as the index names it. Each is one chunk: the fixtures' texts are short. */
export interface ScannedPart { readonly path: string; readonly key: string; readonly text: string }

const byKey = (a: { readonly key: string }, b: { readonly key: string }): number => Buffer.compare(Buffer.from(a.key, 'utf8'), Buffer.from(b.key, 'utf8'));

/** Every conversation part of the files, read from the files; only the file's id is the catalogue's. */
export function conversationParts(index: SessionIndex, files: readonly Fixture[], redaction: Redaction): ScannedPart[] {
  return files.flatMap((file) => {
    const row = index.catalogue.fileAt(file.path);
    if (row === null) throw new Error(`the catalogue has no row for ${file.path}`);
    return countedParts(file.path, redaction, WHOLE_FILE).filter((part) => isConversation(part.kind)).map((part) => ({ path: file.path, key: `${row.id}:${part.offset}:${part.place}`, text: part.text }));
  }).sort(byKey);
}

export function leaves(filter: Filter, file: Fixture): boolean {
  if (filter.project !== null && file.project !== filter.project) return false;
  if (filter.session !== null && file.session !== filter.session) return false;
  if (filter.after !== null && compareInstants(at(file.started), filter.after) < 0) return false;
  return filter.before === null || compareInstants(at(file.started), filter.before) < 0;
}

export interface OracleRanking {
  /** The session files of the ranking, each once, at its best passage, with how many ranked passages are its own. */
  readonly sessions: Array<{ readonly path: string; readonly key: string; readonly passages: number }>;
  /** How many passages the ranking holds. */
  readonly passages: number;
  /** The parts in scope that have no vector. */
  readonly withoutVector: number;
  /** The parts in scope that hold every word of the query: the word leg, before it is cut to the window. */
  readonly wordMatches: number;
}

/** The constants of BM25 as SQLite's FTS5 has them, and what it takes for a term that most rows hold. */
const BM25_K1 = 1.2;
const BM25_B = 0.75;
const IDF_FLOOR = 1e-6;
/** The engine's word index holds each word of a chunk twice, as a word and as a part of a compound: for the
 *  fixtures' plain words the two are the same, so a chunk has twice its words as tokens. */
const TOKENS_A_WORD = 2;

/** The word leg, made here and not asked of the engine: the parts in scope that hold every word of the query, by
 *  BM25 over every conversation part of the index (a scope narrows what is ranked, not what the words' rarity is
 *  counted over), better first, then by key. `all`: every conversation part that the index holds. */
export function wordLeg(all: readonly ScannedPart[], scope: readonly ScannedPart[], query: string): string[] {
  const asked = wordsOf(query);
  const tokens = new Map(all.map((part) => [part.key, wordsOf(part.text)]));
  const rows = all.length;
  const averageTokens = all.reduce((sum, part) => sum + TOKENS_A_WORD * tokens.get(part.key)!.length, 0) / rows;
  const rarity = asked.map((word) => {
    const holding = all.filter((part) => tokens.get(part.key)!.includes(word)).length;
    const idf = Math.log((rows - holding + 0.5) / (holding + 0.5));
    return idf <= 0 ? IDF_FLOOR : idf;
  });
  return scope.filter((part) => asked.every((word) => tokens.get(part.key)!.includes(word))).map((part) => {
    const words = tokens.get(part.key)!;
    const length = TOKENS_A_WORD * words.length;
    let score = 0;
    asked.forEach((word, at) => {
      const frequency = TOKENS_A_WORD * words.filter((held) => held === word).length;
      score += rarity[at]! * ((frequency * (BM25_K1 + 1.0)) / (frequency + BM25_K1 * (1 - BM25_B + BM25_B * length / averageTokens)));
    });
    return { key: part.key, score };
  }).sort((a, b) => b.score - a.score || byKey(a, b)).map((hit) => hit.key);
}

/** The ranking that the mode `hybrid` must give: the vector leg is every part in scope that has a vector, by its
 *  score against the query's vector, then by key; the word leg is the parts in scope that hold every word, by
 *  BM25 and then by key (`wordLeg`); each leg is cut to the engine's window, the two are joined by reciprocal
 *  rank, and a session stands at its first passage. Nothing of it is asked of the engine. */
export function oracleRanking(parts: readonly ScannedPart[], files: readonly Fixture[], filter: Filter, query: string, revision: string, hasVector: (part: ScannedPart) => boolean): OracleRanking {
  const inScope = new Set(files.filter((file) => leaves(filter, file)).map((file) => file.path));
  const scope = parts.filter((part) => inScope.has(part.path));
  const direction = scriptedVector(query, revision);
  const vectorLeg = scope.filter(hasVector).map((part) => ({ key: part.key, score: score(direction, scriptedVector(part.text, revision)) }))
    .sort((a, b) => b.score - a.score || byKey(a, b)).slice(0, LEG_WINDOW).map((hit) => hit.key);
  const matching = wordLeg(parts, scope, query);
  const joined = new Map<string, number>();
  for (const leg of [matching.slice(0, LEG_WINDOW), vectorLeg]) leg.forEach((key, place) => joined.set(key, (joined.get(key) ?? 0) + 1 / (RECIPROCAL_RANK_CONSTANT + 1 + place)));
  const ranked = [...joined].map(([key, joinedScore]) => ({ key, score: joinedScore })).sort((a, b) => b.score - a.score || byKey(a, b)).slice(0, LEG_WINDOW);
  const pathOf = new Map(scope.map((part) => [part.key, part.path]));
  const sessions = new Map<string, { path: string; key: string; passages: number }>();
  for (const hit of ranked) {
    const path = pathOf.get(hit.key)!;
    const held = sessions.get(path);
    if (held === undefined) sessions.set(path, { path, key: hit.key, passages: 1 }); else held.passages += 1;
  }
  return { sessions: [...sessions.values()], passages: ranked.length, withoutVector: scope.filter((part) => !hasVector(part)).length, wordMatches: matching.length };
}
