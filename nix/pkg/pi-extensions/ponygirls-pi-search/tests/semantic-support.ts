// What the tests of the semantic search share: an embedding service that is scripted (a text's vector is made of
// its words, so texts that share words are near), a source of texts, clocks that move when a test says so, and
// the running of steps.
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import {
  EmbeddingError, SemanticRefusal, manifestId, openSemanticSearch, words,
  type BoundEmbedder, type EmbeddingFailure, type EmbeddingManifest, type EmbeddingService, type GraphClock, type SearchIndex, type SemanticClock, type SemanticRefusalReason,
  type SemanticSearch, type StepReport, type TextSource, type WorkBudget,
} from '../src/index.ts';
import { storeOf } from '../src/search-index.ts';

export const NEVER_ABORTED = new AbortController().signal;
/** As much as a step can be given: its graph takes in every stored vector. */
export const WHOLE: WorkBudget = { vectors: Number.MAX_SAFE_INTEGER, milliseconds: Number.MAX_VALUE };
/** A clock on which no time passes: a budget ends by its number of vectors only. */
export const STOPPED: GraphClock = { now: () => 0 };

export function manifestOf(revision: string, dimensions: number): EmbeddingManifest {
  return {
    space: { model: 'scripted/words', revision, dimensions, sendDimensions: false, queryPrefix: 'query: ', documentPrefix: 'document: ', normalization: 'cosine' },
    details: { name: 'Scripted', weights: 'a'.repeat(64), runtime: 'none', dtype: 'float32', pooling: 'sum', maxInputTokens: 512, nativeDimensions: dimensions, matryoshka: [] },
  };
}
export const FIRST_MANIFEST = manifestOf('r1', 64);
export const SECOND_MANIFEST = manifestOf('r2', 48);

const FNV_OFFSET = 0x811c9dc5;
const FNV_PRIME = 0x01000193;
/** What every vector has in its last place, so that a text without a word has a direction too. */
const BIAS = 0.05;

function hashOf(word: string, seed: number): number {
  let hash = (FNV_OFFSET ^ seed) >>> 0;
  for (let unit = 0; unit < word.length; unit++) hash = Math.imul(hash ^ word.charCodeAt(unit), FNV_PRIME) >>> 0;
  return hash;
}

/** The vector of a text under a manifest: one place for each word, by a hash that the revision seeds, counted and
 *  brought to unit length. Texts that share words are near; another revision gives other vectors. */
export function wordsVector(text: string, manifest: EmbeddingManifest): Float32Array {
  const { dimensions, revision } = manifest.space;
  const vector = new Float32Array(dimensions);
  for (const word of words(text)) {
    const place = hashOf(word, hashOf(revision, 0)) % (dimensions - 1);
    vector[place] = (vector[place] as number) + 1;
  }
  vector[dimensions - 1] = BIAS;
  const norm = Math.hypot(...vector);
  return vector.map((value) => value / norm);
}

type Operation = 'current' | 'documents' | 'query';

/** An embedding service whose answers a test decides. */
export class ScriptedService implements EmbeddingService {
  /** What the service serves now. An embedder bound to another manifest is answered under another identity. */
  serving: EmbeddingManifest;
  /** The vector of a text; a test may give its own. */
  vectorOf: (text: string, manifest: EmbeddingManifest) => Float32Array = wordsVector;
  /** How often the manifest was asked for. */
  asked = 0;
  /** The texts of each request for documents, and the queries, in the order they came. */
  readonly documentRequests: string[][] = [];
  readonly queries: string[] = [];
  /** How many texts one request of this service's client holds. */
  perRequest = Number.MAX_SAFE_INTEGER;
  private readonly failing = new Map<Operation, EmbeddingFailure[]>();
  private waiting: Promise<void> | null = null;
  private waitingFor: Operation | null = null;
  private release: () => void = () => undefined;

  constructor(serving: EmbeddingManifest) { this.serving = serving; }

  /** The next `times` calls of `operation` fail with `failure`. */
  fail(operation: Operation, failure: EmbeddingFailure, times: number): void {
    const queued = this.failing.get(operation) ?? [];
    for (let count = 0; count < times; count++) queued.push(failure);
    this.failing.set(operation, queued);
  }

  /** From now on a call waits before it answers, until `answer` is called. */
  wait(): void {
    this.waiting = new Promise<void>((resolve) => { this.release = resolve; });
    this.waitingFor = null;
  }

  /** As `wait`, for the calls of one operation only. */
  waitFor(operation: Operation): void {
    this.wait();
    this.waitingFor = operation;
  }

  answer(): void {
    this.waiting = null;
    this.release();
  }

  /** The texts of all requests for documents. */
  get documentTexts(): string[] { return this.documentRequests.flat(); }

  async current(signal: AbortSignal): Promise<EmbeddingManifest> {
    this.asked += 1;
    await this.answered('current', signal);
    return this.serving;
  }

  bound(manifest: EmbeddingManifest): BoundEmbedder {
    const answeredUnder = async (operation: Operation, signal: AbortSignal): Promise<void> => {
      await this.answered(operation, signal);
      if (manifestId(this.serving) !== manifestId(manifest)) throw new EmbeddingError({ kind: 'stamp', stamp: 'other' });
    };
    const requested = async (texts: readonly string[], signal: AbortSignal): Promise<Float32Array[]> => {
      this.documentRequests.push([...texts]);
      await answeredUnder('documents', signal);
      return texts.map((text) => this.vectorOf(text, manifest));
    };
    return {
      manifest,
      documents: async (texts, signal) => {
        const vectors: Float32Array[] = [];
        for (let from = 0; from < texts.length; from += this.perRequest) vectors.push(...await requested(texts.slice(from, from + this.perRequest), signal));
        return vectors;
      },
      documentsInOneRequest: (texts, signal) => requested(texts.slice(0, this.perRequest), signal),
      query: async (text, signal) => {
        this.queries.push(text);
        await answeredUnder('query', signal);
        return this.vectorOf(text, manifest);
      },
    };
  }

  private async answered(operation: Operation, signal: AbortSignal): Promise<void> {
    if (signal.aborted) throw new EmbeddingError({ kind: 'cancelled' });
    if (this.waiting !== null && (this.waitingFor === null || this.waitingFor === operation)) {
      const cancelled = new Promise<never>((_resolve, reject) => { signal.addEventListener('abort', () => reject(new EmbeddingError({ kind: 'cancelled' })), { once: true }); });
      await Promise.race([this.waiting, cancelled]);
    }
    const failure = this.failing.get(operation)?.shift();
    if (failure !== undefined) throw new EmbeddingError(failure);
  }
}

export const digestOf = (text: string): string => createHash('sha256').update(text, 'utf8').digest('hex');

/** The texts a consumer has, by key. What it answers for a key can be set apart from what the index was given. */
export class Texts implements TextSource {
  private readonly held = new Map<string, string>();
  private readonly answers = new Map<string, string | null>();
  /** The keys the source was asked for, in order. */
  readonly asked: string[] = [];

  /** Puts `text` into the index under `key`, with the digest of the text, and keeps it. */
  put(index: SearchIndex, key: string, text: string): void {
    this.held.set(key, text);
    index.put({ key, digest: digestOf(text), text });
  }

  /** From now on the source answers `answer` for `key`, whatever the index holds. */
  answerWith(key: string, answer: string | null): void {
    this.answers.set(key, answer);
  }

  text(key: string, digest: string): string | null {
    this.asked.push(key);
    if (this.answers.has(key)) return this.answers.get(key) ?? null;
    const text = this.held.get(key);
    return text !== undefined && digestOf(text) === digest ? text : null;
  }
}

/** A clock that moves when a test moves it. */
export class ManualClock implements SemanticClock {
  private time: number;
  constructor(start: number) { this.time = start; }
  now(): number { return this.time; }
  advance(milliseconds: number): void { this.time += milliseconds; }
}

export interface Setting { readonly search: SemanticSearch; readonly service: ScriptedService; readonly texts: Texts; readonly clock: ManualClock }

export const START_TIME = 1_800_000_000_000;

/** A semantic search over `index` with a service that serves `FIRST_MANIFEST`, a source of texts and clocks. */
export function setting(index: SearchIndex): Setting {
  const service = new ScriptedService(FIRST_MANIFEST);
  const texts = new Texts();
  const clock = new ManualClock(START_TIME);
  return { search: openSemanticSearch({ index, service, texts, dependencies: { clock, graph: { clock: STOPPED } } }), service, texts, clock };
}

/** Another object over the same index, with the same service, texts and clock. */
export function again(index: SearchIndex, from: Setting): SemanticSearch {
  return openSemanticSearch({ index, service: from.service, texts: from.texts, dependencies: { clock: from.clock, graph: { clock: STOPPED } } });
}

/** More steps than any test needs: a search that never says it is done fails its test. */
const MOST_STEPS = 500;

/** Runs steps of `budget` until a report says that nothing is left, and gives the reports. */
export async function stepsToTheEnd(search: SemanticSearch, budget: WorkBudget): Promise<StepReport[]> {
  const reports: StepReport[] = [];
  for (let report = await search.step(budget, NEVER_ABORTED); ; report = await search.step(budget, NEVER_ABORTED)) {
    reports.push(report);
    if (!report.more) return reports;
    assert.ok(reports.length < MOST_STEPS, 'the steps do not come to an end');
    assert.equal(report.nextAttemptAt, null, 'a step waits for a time that the test did not let pass');
  }
}

/** The reason a call is refused with. */
export async function refusalOf(call: Promise<unknown>): Promise<SemanticRefusalReason> {
  try {
    await call;
  } catch (error) {
    assert.ok(error instanceof SemanticRefusal, `refused with a SemanticRefusal, not ${String(error)}`);
    return error.reason;
  }
  return assert.fail('the call was answered, not refused');
}

/** Sentences of different subjects; those of one subject share words. */
export const SENTENCES: ReadonlyMap<string, string> = new Map([
  ['mars', 'Mars has two small moons, Phobos and Deimos, which circle the red planet.'],
  ['saturn', 'Saturn is a planet with wide rings of ice and many moons.'],
  ['venus', 'Venus is the hottest planet, wrapped in thick clouds of acid.'],
  ['bread', 'The bakery on the corner sells sourdough bread and rye loaves on Saturdays.'],
  ['cake', 'A sponge cake needs eggs, sugar, flour and a hot oven in the bakery.'],
  ['soup', 'Leek and potato soup is simmered with butter, salt and stock.'],
  ['tram', 'The tram to the harbour leaves the central station every ten minutes.'],
  ['ferry', 'A ferry crosses the harbour to the island twice a day in winter.'],
  ['train', 'The night train from the central station reaches the mountains at dawn.'],
  ['parser', 'The parser reads tokens and builds a syntax tree for the compiler.'],
  ['compiler', 'The compiler turns the syntax tree into machine code and reports errors.'],
  ['linker', 'The linker joins object files of machine code into one program.'],
]);

/** Puts `SENTENCES` into the index. */
export function putSentences(index: SearchIndex, texts: Texts): void {
  index.transaction(() => { for (const [key, text] of SENTENCES) texts.put(index, key, text); });
}

/** The text of the document `key` of the series `prefix`: one chunk, with a word of its own beside shared ones. */
export const numberedText = (prefix: string, key: string): string => `document ${key} of the ${prefix} series tells of item ${key}`;

/** `count` documents of one chunk each, `prefix-000` and so on. */
export function putNumbered(index: SearchIndex, texts: Texts, prefix: string, count: number): string[] {
  const keys = Array.from({ length: count }, (_unused, number) => `${prefix}-${String(number).padStart(3, '0')}`);
  index.transaction(() => { for (const key of keys) texts.put(index, key, numberedText(prefix, key)); });
  return keys;
}

/** Gives `act`, from now on, the rows that the store of `index` answers to a statement whose text holds `marker`,
 *  each time it is asked for them. Statements prepared before are not touched. */
export function watchingReads(index: SearchIndex, marker: string, act: (rows: readonly Record<string, unknown>[]) => void): void {
  const { database } = storeOf(index);
  const prepare = database.prepare.bind(database);
  database.prepare = (sql: string) => {
    const statement = prepare(sql);
    if (sql.includes(marker)) {
      const all = statement.all.bind(statement);
      statement.all = ((...parameters: Parameters<typeof all>) => {
        const rows = all(...parameters);
        act(rows);
        return rows;
      }) as typeof statement.all;
    }
    return statement;
  };
}

/** Counts, from now on, how often the store of `index` is asked for rows by a statement whose text holds `marker`:
 *  how a test sees how much of the store a piece of work read. Statements prepared before are not counted. */
export function countingReads(index: SearchIndex, marker: string): () => number {
  let reads = 0;
  watchingReads(index, marker, () => { reads += 1; });
  return () => reads;
}
/** What the statements of `Vectors.missing` and `missingAfter` have and no other statement has. */
export const MISSING_CHUNKS_STATEMENT = 'ORDER BY d.key, c.start LIMIT';
/** What the statement of `vectorSpaces` has: the proof before a removal begins with it. */
export const VECTOR_SPACES_STATEMENT = 'FROM vector_space s';

/** A clock on which a millisecond passes at every reading, and which does what a test gives it at one reading:
 *  so a test acts between two pieces of the work of a step. */
export class ActingClock implements GraphClock {
  private readings = 0;
  private readonly at: number;
  private readonly act: () => void;
  constructor(at: number, act: () => void) {
    this.at = at;
    this.act = act;
  }
  now(): number {
    this.readings += 1;
    if (this.readings === this.at) this.act();
    return this.readings;
  }
}
