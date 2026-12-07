// What the tests share: generated session files, a count of their parts made by other code than the reader's, an
// index with a worker on it, and the state of an index in a form that two builds can be compared in.
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { appendFileSync, mkdirSync, mkdtempSync, readFileSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, relative } from 'node:path';
import { GRAPH_SAVE_AFTER_VECTORS, GRAPH_SAVE_INTERVAL_MILLISECONDS, nodeGraphFiles, type EmbeddingConfiguration, type EmbeddingService, type SearchIndex } from '@ponygirls/pi-search';
import { COUNT_INTERVAL_MILLISECONDS, GRAPH_DIRECTORY, STEP_BUDGET, conversationEmbedding, type Embedding, type EmbeddingPorts } from '../src/embedding.ts';
import { partDocuments } from '../src/engine.ts';
import { Indexer, LIMITS, TIMES, type Clock, type Control, type IndexerOptions, type IndexerPorts, type Limits, type PassResult, type Step, type Times } from '../src/indexer.ts';
import { groupOf } from '../src/keys.ts';
import type { PartKind } from '../src/parts.ts';
import type { Redaction } from '../src/redaction.ts';
import { openSessionIndex, type SessionIndex } from '../src/session-index.ts';
import { activityWanted, type Origin, type Setting } from '../src/setting.ts';

/** A word that every generated text holds, so that the documents of a group can be listed through the engine. */
export const MARKER = 'quillon';

/** Leaves every text as it is: for tests whose subject is not redaction. */
export const NO_REDACTION: Redaction = { identity: 'none', text: (value) => value, json: (value) => JSON.stringify(value) };

/** A deterministic stream of numbers (mulberry32). */
export class Random {
  private state: number;
  constructor(seed: number) { this.state = seed >>> 0; }
  below(bound: number): number {
    this.state = (this.state + 0x6d2b79f5) >>> 0;
    let mixed = this.state;
    mixed = Math.imul(mixed ^ (mixed >>> 15), mixed | 1);
    mixed ^= mixed + Math.imul(mixed ^ (mixed >>> 7), mixed | 61);
    return Math.floor((((mixed ^ (mixed >>> 14)) >>> 0) / 0x1_0000_0000) * bound);
  }
}

export function withScratch<T>(body: (scratch: string) => T): T {
  const scratch = realpathSync(mkdtempSync(join(tmpdir(), 'session-index-')));
  const remove = (): void => rmSync(scratch, { recursive: true, force: true });
  let result: T;
  try { result = body(scratch); } catch (error) { remove(); throw error; }
  if (result instanceof Promise) return result.finally(remove) as T;
  remove();
  return result;
}

// ------------------------------------------------------------------------------------------------ session files

export type Entry = Readonly<Record<string, unknown>>;
const TIMESTAMP = '2026-12-01T10:00:00.000Z';
const base = (type: string, at: number): Record<string, unknown> => ({ type, id: at.toString(16).padStart(8, '0'), parentId: at === 0 ? null : (at - 1).toString(16).padStart(8, '0'), timestamp: new Date(Date.parse(TIMESTAMP) + at * 1000).toISOString() });

export const header = (session: string, cwd: string): Entry => ({ type: 'session', version: 3, id: session, timestamp: TIMESTAMP, cwd });
export const message = (at: number, body: Entry): Entry => ({ ...base('message', at), message: { ...body, timestamp: Date.parse(TIMESTAMP) + at * 1000 } });
export const user = (at: number, text: string): Entry => message(at, { role: 'user', content: text });
export const assistant = (at: number, content: readonly Entry[]): Entry => message(at, { role: 'assistant', content, api: 'a', provider: 'p', model: 'm', usage: {}, stopReason: 'stop' });
export const toolResult = (at: number, text: string): Entry => message(at, { role: 'toolResult', toolCallId: `call-${at}`, toolName: 'bash', content: [{ type: 'text', text }], isError: false });
export const compaction = (at: number, summary: string): Entry => ({ ...base('compaction', at), summary, firstKeptEntryId: '00000001', tokensBefore: 5 });
export const text = (value: string): Entry => ({ type: 'text', text: value, textSignature: 'signature-of-a-text' });
export const thinking = (value: string): Entry => ({ type: 'thinking', thinking: value, thinkingSignature: 'signature-of-a-thought' });
export const toolCall = (name: string, args: Entry): Entry => ({ type: 'toolCall', id: `call-${name}`, name, arguments: args });

export const lineOf = (entry: unknown): string => `${JSON.stringify(entry)}\n`;

/** An agent directory with its two trees. */
export class Corpus {
  readonly agentDirectory: string;
  constructor(scratch: string) {
    this.agentDirectory = join(scratch, 'agent');
    mkdirSync(join(this.agentDirectory, 'sessions'), { recursive: true });
    mkdirSync(join(this.agentDirectory, 'subagents'), { recursive: true });
  }
  mainPath(directory: string, session: string): string {
    mkdirSync(join(this.agentDirectory, 'sessions', directory), { recursive: true });
    return join(this.agentDirectory, 'sessions', directory, `2026-12-01T10-00-00-000Z_${session}.jsonl`);
  }
  subagentPath(governing: string, agent: string, session: string): string {
    mkdirSync(join(this.agentDirectory, 'subagents', governing, 'sessions', agent), { recursive: true });
    return join(this.agentDirectory, 'subagents', governing, 'sessions', agent, `2026-12-01T10-00-00-000Z_${session}.jsonl`);
  }
  relative(path: string): string { return relative(this.agentDirectory, path); }
}

export function write(path: string, entries: readonly unknown[]): void { writeFileSync(path, entries.map(lineOf).join('')); }
export function append(path: string, entries: readonly unknown[]): void { appendFileSync(path, entries.map(lineOf).join('')); }

const WORDS = ['restart', 'server', 'compile', 'ledger', 'harbour', 'window', 'timeout', 'branch', 'cache', 'socket', 'lantern', 'meadow'];
/** Entries of every kind of part, each text with the marker, drawn from `random`: `count` entries after `from`. */
export function entries(random: Random, from: number, count: number): Entry[] {
  const words = (n: number): string => [MARKER, ...Array.from({ length: n }, () => WORDS[random.below(WORDS.length)])].join(' ');
  const made: Entry[] = [];
  for (let at = from; at < from + count; at++) {
    const kind = random.below(6);
    if (kind === 0) made.push(user(at, words(4 + random.below(8))));
    else if (kind === 1) made.push(assistant(at, [thinking(words(6)), text(words(10)), toolCall('bash', { command: words(3) }), toolCall('read', { path: words(1) })]));
    else if (kind === 2) made.push(toolResult(at, words(20 + random.below(200))));
    else if (kind === 3) made.push(compaction(at, words(30)));
    else if (kind === 4) made.push({ ...base('custom', at), customType: 'an-extension', data: { note: words(3) } });
    else made.push({ ...base('session_info', at), name: `name ${at}` });
  }
  return made;
}

// --------------------------------------------------------------------------------- a count by other code than the reader's

export interface CountedPart { readonly offset: number; readonly place: number; readonly kind: PartKind; readonly text: string }

/** The parts of a session file up to `upTo` bytes, found without the reader: the file is taken whole, cut where a
 *  byte is 10, and each entry walked here. Texts pass through `redaction` as the reader's do. */
export function countedParts(path: string, redaction: Redaction, upTo: number): CountedPart[] {
  const bytes = readFileSync(path);
  const parts: CountedPart[] = [];
  let start = 0;
  for (let at = 0; at < bytes.length && at < upTo; at++) {
    if (bytes[at] !== 10) continue;
    const offset = start;
    const line = bytes.subarray(start, at).toString('utf8');
    start = at + 1;
    let entry: any;
    try { entry = JSON.parse(line); } catch { continue; }
    if (entry === null || typeof entry !== 'object' || Array.isArray(entry)) continue;
    const add = (place: number, kind: PartKind, value: string | null): void => { if (value !== null && value !== '') parts.push({ offset, place, kind, text: value }); };
    if (entry.type === 'compaction' || entry.type === 'branch_summary') {
      if (typeof entry.summary === 'string') add(0, 'summary', redaction.text(entry.summary));
    } else if (entry.type === 'message' && entry.message !== null && typeof entry.message === 'object') {
      const role = entry.message.role;
      const content = entry.message.content;
      if (role !== 'user' && role !== 'assistant' && role !== 'toolResult') continue;
      if (typeof content === 'string') { if (role === 'user') add(0, 'user', redaction.text(content)); continue; }
      if (!Array.isArray(content)) continue;
      content.forEach((block: any, place: number) => {
        if (block === null || typeof block !== 'object') return;
        if (block.type === 'text' && typeof block.text === 'string') add(place, role === 'user' ? 'user' : role === 'assistant' ? 'assistant' : 'result', redaction.text(block.text));
        else if (role === 'assistant' && block.type === 'thinking' && typeof block.thinking === 'string') add(place, 'thinking', redaction.text(block.thinking));
        else if (role === 'assistant' && block.type === 'toolCall' && 'arguments' in block) add(place, 'call', redaction.json(block.arguments));
      });
    }
  }
  return parts;
}

/** For `countedParts`: the file to its end. */
export const WHOLE_FILE = Number.MAX_SAFE_INTEGER;
export const sha256 = (value: string): string => createHash('sha256').update(value, 'utf8').digest('hex');
export const isConversation = (kind: PartKind): boolean => kind === 'user' || kind === 'assistant' || kind === 'summary';

// ------------------------------------------------------------------------------------------ an index with a worker

export class ManualClock implements Clock {
  private time: number;
  constructor(start: number) { this.time = start; }
  now(): number { return this.time; }
  advance(milliseconds: number): void { this.time += milliseconds; }
}

export const RUNNING: Pick<Control, 'stopped'> = { stopped: () => false };
/** Git is not asked in tests whose subject is not the project: a directory is its own project. */
export const OWN_DIRECTORY = (directory: string): string => directory;

/** The conversation's embedding as the worker's process makes it, but for what a test brings: the service that
 *  the settings name (none unless the test names one), the clocks, and the signal of a stop. */
export function embeddingOf(index: SessionIndex, root: string, brought: Partial<Pick<EmbeddingPorts, 'configured' | 'service' | 'save' | 'clocks' | 'halted' | 'files'>>): Embedding {
  return conversationEmbedding({
    configured: brought.configured ?? (() => Promise.resolve(null)),
    service: brought.service ?? ((_configuration: EmbeddingConfiguration): EmbeddingService => { throw new Error('no embedding service is configured in this test'); }),
    conversation: index.conversation, read: index.read, graphDirectory: join(root, GRAPH_DIRECTORY),
    save: brought.save ?? { afterVectors: GRAPH_SAVE_AFTER_VECTORS, intervalMilliseconds: GRAPH_SAVE_INTERVAL_MILLISECONDS },
    budget: STEP_BUDGET, countEvery: COUNT_INTERVAL_MILLISECONDS, clocks: brought.clocks ?? { wall: Date, work: performance }, files: brought.files ?? nodeGraphFiles(),
    halted: brought.halted ?? new AbortController().signal,
  });
}

export interface Bench {
  readonly index: SessionIndex; readonly indexer: Indexer; readonly steps: Step[]; readonly embedding: Embedding;
  pass(setting: Setting): Promise<PassResult>;
  /** Embeds, look after look, until a look makes no step: nothing is left to embed now. How many steps it took. */
  embed(): Promise<number>;
  /** Makes this many steps of the embedding, over as many looks as they take, or fewer where nothing is left. */
  embedSteps(count: number): Promise<void>;
  close(): void;
}

export interface BenchOptions {
  readonly root: string;
  readonly agentDirectory: string;
  readonly redaction?: Redaction;
  readonly clock?: Clock;
  readonly holder?: string;
  readonly times?: Times;
  readonly limits?: Limits;
  readonly resolveProject?: (directory: string) => string;
  readonly observe?: (step: Step) => void;
  readonly breathe?: () => Promise<void>;
  /** What the conversation's embedding is given; without it no embedding service is configured. */
  readonly embedding?: Parameters<typeof embeddingOf>[2];
}

/** Opens the index under `root` with a worker of its own on it. The worker has not taken the lease yet. */
export function bench(options: BenchOptions): Bench {
  const redaction = options.redaction ?? NO_REDACTION;
  const index = openSessionIndex(options.root, redaction);
  const steps: Step[] = [];
  const embedding = embeddingOf(index, options.root, options.embedding ?? {});
  const ports: IndexerPorts = {
    catalogue: index.catalogue, conversation: index.conversation, activity: index.activity, redaction, embedding,
    clock: options.clock ?? new ManualClock(1_000_000),
    resolveProject: options.resolveProject ?? OWN_DIRECTORY,
    observe: (step) => { steps.push(step); options.observe?.(step); },
    breathe: options.breathe ?? (() => Promise.resolve()),
  };
  const indexerOptions: IndexerOptions = { agentDirectory: options.agentDirectory, holder: options.holder ?? 'worker-one', pid: process.pid, times: options.times ?? TIMES, limits: options.limits ?? LIMITS };
  const indexer = new Indexer(ports, indexerOptions);
  const made = (): number => steps.filter((step) => step === 'embedded').length;
  const embedSteps = async (count: number): Promise<void> => {
    const target = made() + count;
    for (let before = -1; made() < target && made() !== before;) {
      before = made();
      await indexer.embed({ stopped: () => made() >= target });
    }
  };
  const embed = async (): Promise<number> => {
    const first = made();
    for (let before = -1; made() !== before;) {
      before = made();
      await indexer.embed(RUNNING);
    }
    return made() - first;
  };
  return { index, indexer, steps, embedding, pass: (setting) => indexer.pass(setting, RUNNING), embed, embedSteps, close: () => { embedding.close(); index.close(); } };
}

/** A bench whose worker holds the lease. */
export function holdingBench(options: BenchOptions): Bench {
  const made = bench(options);
  assert.equal(made.indexer.acquire(), true);
  return made;
}

// ------------------------------------------------------------------------------- the state of an index, comparable

function keysOfGroup(index: SearchIndex, group: string): string[] {
  const answer = index.literalCandidates(MARKER, { kind: 'groups', groups: new Set([group]) });
  assert.equal(answer.kind, 'narrowed');
  return answer.kind === 'narrowed' ? [...answer.keys] : [];
}

/** The documents of one index as lines `<file's path>:<offset>:<place> <digest>`, sorted: every document that
 *  holds the marker in the group of a live file. The count of the index's documents is asserted to be theirs, so
 *  no document is outside these groups. */
export function documentsOf(index: SearchIndex, session: SessionIndex, corpus: Corpus): string[] {
  const lines: string[] = [];
  for (const file of session.catalogue.files()) {
    for (const key of keysOfGroup(index, groupOf(file.id))) {
      const [id, offset, place] = key.split(':');
      assert.equal(id, String(file.id), 'a document in a file\'s group has that file in its key');
      lines.push(`${corpus.relative(file.path)}:${offset}:${place} ${index.digestOf(key)}`);
    }
  }
  assert.equal(partDocuments(index), lines.length, 'every document of the index is in the group of a live file');
  return lines.sort();
}

/** Everything that two builds over the same files must agree in: the documents of both indices with their
 *  groups, and the catalogue's rows without the ids, which follow the order in which files were found. */
export function stateOf(session: SessionIndex, corpus: Corpus): unknown {
  return {
    conversation: documentsOf(session.conversation, session, corpus),
    activity: documentsOf(session.activity, session, corpus),
    conversationChunks: session.conversation.counts().chunks,
    activityChunks: session.activity.counts().chunks,
    files: session.catalogue.files().map((file) => ({ ...file, id: undefined, path: corpus.relative(file.path), text: session.catalogue.textSeenOf(file.id) }))
      .sort((a, b) => a.path < b.path ? -1 : 1),
    setting: session.catalogue.setting(),
    texts: session.catalogue.texts(),
    progress: session.catalogue.progress(session.catalogue.setting() ?? 'everything'),
    failure: session.catalogue.failure(),
  };
}

/** What an index over these files must hold under `setting`, from the count that does not use the reader. */
export function expectedDocuments(corpus: Corpus, files: ReadonlyArray<{ readonly path: string; readonly origin: Origin }>, setting: Setting, redaction: Redaction): { conversation: string[]; activity: string[] } {
  const conversation: string[] = [];
  const activity: string[] = [];
  for (const file of files) {
    for (const part of countedParts(file.path, redaction, WHOLE_FILE)) {
      const line = `${corpus.relative(file.path)}:${part.offset}:${part.place} ${sha256(part.text)}`;
      if (isConversation(part.kind)) conversation.push(line);
      else if (activityWanted(setting, file.origin)) activity.push(line);
    }
  }
  return { conversation: conversation.sort(), activity: activity.sort() };
}
