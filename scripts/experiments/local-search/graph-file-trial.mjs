#!/usr/bin/env node
/**
 * What the engine's vector graph costs as a file, at the size of the session index: one process builds the graph
 * over synthetic vectors in clusters and saves it, other processes map it and answer. Brief:
 * docs/drafts/20261206-1215-session-index-and-recall-proxy/unit-e2-graph-as-a-file.md, point 7. Run with Node 24.22+
 * at a lowered priority:
 *   nice -n 10 node graph-file-trial.mjs ENGINE DIMENSIONS [VECTORS]
 * ENGINE is the built package (`nix build --no-link --print-out-paths '.#ponygirls-pi-search'`). It writes numbers
 * only. No model, no network, no text of anybody: the documents are a few generated words each. The index and the
 * graph live in a private directory under $XDG_RUNTIME_DIR, which is removed at the end, also on failure.
 */
import { spawn } from 'node:child_process';
import { chmodSync, mkdtempSync, readFileSync, rmSync, statSync } from 'node:fs';
import { loadavg } from 'node:os';
import { join } from 'node:path';
import { performance } from 'node:perf_hooks';
import { createInterface } from 'node:readline';
import { fileURLToPath, pathToFileURL } from 'node:url';

const SELF = fileURLToPath(import.meta.url);
const DEFAULT_VECTORS = 339_000;
/** A group is a session file: the documents of one group. */
const GROUP_DOCUMENTS = 1_000;
const CLUSTERS = 512;
/** How far a vector of a cluster lies from the cluster's centre, as in the engine's tests. */
const SPREAD = 0.35;
const SEED = 20261206;
const K = 10;
const TIMED_QUERIES = 40;
const AGREEMENT_QUERIES = 20;
const PUT_BATCH = 1_024;
const ADVANCE_SLICE = { vectors: 5_000, milliseconds: 60_000 };
const SPACE_ID = 'graph-file-trial';
const PRIVATE = 0o700;

const now = () => performance.now();
const median = (values) => [...values].sort((a, b) => a - b)[Math.floor(values.length / 2)];
const worst = (values) => Math.max(...values);
const ms = (value) => `${value.toFixed(1)} ms`;
const megabytes = (bytes) => `${(bytes / 1_048_576).toFixed(0)} MB`;
const load = () => loadavg().map((value) => value.toFixed(0)).join(' ');
const say = (line) => process.stdout.write(`${line}\n`);

/** mulberry32: the same numbers in every process of a run. */
function generator(seed) {
  let state = seed >>> 0;
  return () => {
    state = (state + 0x6d2b79f5) >>> 0;
    let mixed = state;
    mixed = Math.imul(mixed ^ (mixed >>> 15), mixed | 1);
    mixed ^= mixed + Math.imul(mixed ^ (mixed >>> 7), mixed | 61);
    return ((mixed ^ (mixed >>> 14)) >>> 0) / 0x1_0000_0000 * 2 - 1;
  };
}

function centresOf(dimensions) {
  const next = generator(SEED);
  return Array.from({ length: CLUSTERS }, () => Float32Array.from({ length: dimensions }, next));
}

/** Vector `at` of the corpus: around centre `at % CLUSTERS`, with noise of its own seed. */
function vectorOf(centres, at, dimensions) {
  const next = generator(SEED + 1 + at);
  const centre = centres[at % CLUSTERS];
  return Float32Array.from({ length: dimensions }, (_, component) => centre[component] + SPREAD * next());
}

/** Query `at`: another vector of a cluster, never one of the corpus. */
const queryOf = (centres, at, dimensions) => vectorOf(centres, 1_000_000_007 + at * 7_919, dimensions);

const keyOf = (at) => `doc-${String(at).padStart(7, '0')}`;
const groupOf = (at) => `session-${Math.floor(at / GROUP_DOCUMENTS)}`;
const textOf = (at) => `note ${at} of session ${Math.floor(at / GROUP_DOCUMENTS)}`;
const groups = (count) => ({ kind: 'groups', groups: new Set(Array.from({ length: count }, (_, at) => `session-${at}`)) });
const EVERYWHERE = { kind: 'all' };

function memory() {
  const fields = Object.fromEntries(readFileSync('/proc/self/smaps_rollup', 'utf8').split('\n').slice(1)
    .map((line) => /^(\w+):\s+(\d+) kB/.exec(line)).filter((match) => match !== null).map((match) => [match[1], Number(match[2]) * 1024]));
  return `resident ${megabytes(fields.Rss)} (anonymous ${megabytes(fields.Anonymous)}, proportional ${megabytes(fields.Pss)})`;
}

/** Puts documents `from` up to `to` with their vectors. */
function put(engine, index, vectors, centres, dimensions, from, to) {
  for (let start = from; start < to; start += PUT_BATCH) {
    const end = Math.min(to, start + PUT_BATCH);
    index.transaction(() => {
      for (let at = start; at < end; at++) index.put({ key: keyOf(at), digest: 'd', text: textOf(at), group: groupOf(at) });
    });
    vectors.put(Array.from({ length: end - start }, (_, offset) => {
      const at = start + offset;
      return { chunk: { key: keyOf(at), digest: 'd', start: 0, length: textOf(at).length }, vector: vectorOf(centres, at, dimensions) };
    }));
  }
}

function opened(engine, directory, dimensions) {
  const index = engine.openSearchIndex({ directory: join(directory, 'index') });
  return { index, vectors: engine.openVectors(index, { id: SPACE_ID, dimensions }) };
}

const writerDependencies = (engine) => ({ clock: performance, files: engine.nodeGraphFiles() });

/** Builds the index and the graph from the first vector and saves it. */
function build(engine, directory, dimensions, count) {
  const centres = centresOf(dimensions);
  const { index, vectors } = opened(engine, directory, dimensions);
  let started = now();
  put(engine, index, vectors, centres, dimensions, 0, count);
  say(`documents and vectors put: ${count} in ${((now() - started) / 1000).toFixed(0)} s; database ${megabytes(statSync(join(directory, 'index', 'index.sqlite')).size)}`);
  const writer = engine.openVectorGraphWriter(index, vectors, join(directory, 'graph'), writerDependencies(engine));
  started = now();
  while (writer.advance(ADVANCE_SLICE) > 0);
  const built = now() - started;
  say(`graph built: ${(built / 1000).toFixed(0)} s, ${(built / count).toFixed(2)} ms a vector; load ${load()}`);
  started = now();
  writer.advance(ADVANCE_SLICE);
  say(`one advance of the writer with nothing to add: ${ms(now() - started)}`);
  say(`writer's memory after building: ${memory()}`);
  started = now();
  const saved = writer.save();
  say(`save (the count of the dead keys, the file, its sync, the row): ${ms(now() - started)}; file ${megabytes(saved.bytes)} (${saved.bytes} bytes), ${saved.vectors} keys`);
  writer.close();
  index.close();
}

/** Puts `more` documents with their vectors after the last one: what a reader finds newer than the file. */
function grow(engine, directory, dimensions, from, more) {
  const { index, vectors } = opened(engine, directory, dimensions);
  put(engine, index, vectors, centresOf(dimensions), dimensions, from, from + more);
  index.close();
}

/** A writer that starts again: resumes, takes in what is newer, saves. */
function resume(engine, directory, dimensions) {
  const { index, vectors } = opened(engine, directory, dimensions);
  let started = now();
  const writer = engine.openVectorGraphWriter(index, vectors, join(directory, 'graph'), writerDependencies(engine));
  const state = writer.state();
  say(`writer resumed generation ${state.saved.generation} in ${ms(now() - started)} (not resumed: ${state.notResumed}); ${memory()}`);
  started = now();
  while (writer.advance(ADVANCE_SLICE) > 0);
  say(`took in ${writer.state().unsaved} newer vectors in ${ms(now() - started)}`);
  started = now();
  const saved = writer.save();
  say(`save: ${ms(now() - started)}; file ${megabytes(saved.bytes)}, ${saved.vectors} keys`);
  writer.close();
  index.close();
}

function timed(label, queries, ask) {
  const times = [];
  let lacking = 0;
  let method = '';
  for (const query of queries) {
    const started = now();
    const answer = ask(query);
    times.push(now() - started);
    lacking = Math.max(lacking, answer.lacking);
    method = answer.method;
  }
  say(`  ${label}: median ${ms(median(times))}, longest ${ms(worst(times))}; method ${method}; lacking ${lacking}`);
}

function agreement(label, queries, ask, exact) {
  let wanted = 0;
  let returned = 0;
  const times = [];
  for (const query of queries) {
    const started = now();
    const truth = exact(query);
    times.push(now() - started);
    const names = new Set(ask(query).hits.map((hit) => hit.chunk.key));
    wanted += truth.length;
    returned += truth.filter((hit) => names.has(hit.chunk.key)).length;
  }
  say(`  agreement with exact, ${label}: ${(returned / wanted).toFixed(4)} over ${queries.length} queries of ${K}; exact took ${ms(median(times))} at the median`);
}

/** A process that reads: opens, maps, answers; `hold`: says its memory when its parent asks. */
async function read(engine, directory, dimensions, parts, hold) {
  const centres = centresOf(dimensions);
  let started = now();
  const { index, vectors } = opened(engine, directory, dimensions);
  const reader = engine.openVectorGraphReader(index, vectors, join(directory, 'graph'), { files: engine.nodeGraphFiles() });
  const state = reader.state();
  say(`reader opened and mapped generation ${state.mapped === null ? null : state.mapped.generation} in ${ms(now() - started)}; newer ${state.newer}, lacking ${state.lacking}; ${memory()}`);
  const queries = Array.from({ length: TIMED_QUERIES }, (_, at) => queryOf(centres, at, dimensions));
  started = now();
  reader.nearest(queries[0], K, EVERYWHERE);
  say(`  first nearest of the process, scope all: ${ms(now() - started)}`);
  timed('nearest, scope all', queries, (query) => reader.nearest(query, K, EVERYWHERE));
  if (parts.includes('scopes')) {
    timed(`nearest, 1 group (${GROUP_DOCUMENTS} vectors)`, queries, (query) => reader.nearest(query, K, groups(1)));
    timed(`nearest, 10 groups (${10 * GROUP_DOCUMENTS} vectors)`, queries, (query) => reader.nearest(query, K, groups(10)));
    timed(`nearest, 100 groups (${100 * GROUP_DOCUMENTS} vectors)`, queries, (query) => reader.nearest(query, K, groups(100)));
    timed('nearest of 100, scope all', queries, (query) => reader.nearest(query, 100, EVERYWHERE));
    timed('nearest of 100, 10 groups', queries, (query) => reader.nearest(query, 100, groups(10)));
    timed('nearest of 100, 100 groups', queries, (query) => reader.nearest(query, 100, groups(100)));
    started = now();
    const counts = vectors.counts(EVERYWHERE);
    say(`  Vectors.counts, scope all: ${ms(now() - started)} (${counts.withVector} of ${counts.chunks})`);
    for (const count of [100, 10, 1]) {
      started = now();
      vectors.counts(groups(count));
      say(`  Vectors.counts, ${count} groups: ${ms(now() - started)}`);
    }
  }
  if (parts.includes('agreement')) {
    const few = queries.slice(0, AGREEMENT_QUERIES);
    agreement('scope all', few, (query) => reader.nearest(query, K, EVERYWHERE), (query) => vectors.exact(query, K, EVERYWHERE));
    agreement('100 groups', few, (query) => reader.nearest(query, K, groups(100)), (query) => vectors.exact(query, K, groups(100)));
  }
  say(`  reader's memory after its queries: ${memory()}`);
  if (hold) {
    say('ready');
    for await (const line of createInterface({ input: process.stdin })) {
      if (line === 'report') say(`  reader's memory beside another reader of the file: ${memory()}`);
      break;
    }
    process.stdin.destroy();
  }
  reader.close();
  index.close();
}

/** Runs this script in a process of its own in `role`, and passes on what it says. */
function child(role, engine, directory, dimensions, extra) {
  const process_ = spawn(process.execPath, [SELF, engine, String(dimensions), role, directory, ...extra], { stdio: ['pipe', 'pipe', 'inherit'] });
  running.add(process_);
  process_.on('exit', () => running.delete(process_));
  const lines = createInterface({ input: process_.stdout });
  let ready = () => undefined;
  const isReady = new Promise((resolve) => { ready = resolve; });
  lines.on('line', (line) => { if (line === 'ready') ready(); else say(line); });
  const ended = new Promise((resolve, reject) => {
    process_.on('error', reject);
    process_.on('exit', (code) => { ready(); if (code === 0) resolve(); else reject(new Error(`${role} ended with ${code}`)); });
  });
  return { isReady, ended, report: () => process_.stdin.end('report\n') };
}

/** The processes of the trial that are running: ended with it. */
const running = new Set();

async function orchestrate(enginePath, dimensions, count) {
  const runtime = process.env.XDG_RUNTIME_DIR;
  if (runtime === undefined) throw new Error('XDG_RUNTIME_DIR is not set');
  const directory = mkdtempSync(join(runtime, 'graph-file-trial-'));
  chmodSync(directory, PRIVATE);
  // A trial that is ended from outside removes its directory too.
  for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP']) {
    process.on(signal, () => {
      for (const process_ of running) process_.kill('SIGKILL');
      rmSync(directory, { recursive: true, force: true });
      process.exit(1);
    });
  }
  try {
    say(`# ${count} vectors of ${dimensions} dimensions in ${CLUSTERS} clusters, groups of ${GROUP_DOCUMENTS}; load ${load()}`);
    const run = (role, ...extra) => child(role, enginePath, directory, dimensions, extra).ended;
    await run('build', String(count));
    say('## a reader alone');
    await run('read', 'scopes,agreement');
    say('## two readers of one file');
    const readers = [child('read', enginePath, directory, dimensions, ['', 'hold']), child('read', enginePath, directory, dimensions, ['', 'hold'])];
    await Promise.all(readers.map((reader) => reader.isReady));
    for (const reader of readers) reader.report();
    await Promise.all(readers.map((reader) => reader.ended));
    say('## 1,000 vectors newer than the file');
    await run('grow', String(count), '1000');
    await run('read', '');
    say('## 4,000 vectors newer than the file');
    await run('grow', String(count + 1000), '3000');
    await run('read', '');
    say('## the writer starts again');
    await run('resume');
    say(`# load ${load()}`);
  } finally {
    rmSync(directory, { recursive: true, force: true });
  }
}

const [enginePath, dimensionsGiven, third, directory, ...rest] = process.argv.slice(2);
if (enginePath === undefined || dimensionsGiven === undefined) throw new Error('usage: node graph-file-trial.mjs ENGINE DIMENSIONS [VECTORS]');
const dimensions = Number(dimensionsGiven);
const roles = ['build', 'read', 'grow', 'resume'];
if (third === undefined || !roles.includes(third)) {
  await orchestrate(enginePath, dimensions, third === undefined ? DEFAULT_VECTORS : Number(third));
} else {
  const engine = await import(pathToFileURL(join(enginePath, 'dist', 'index.js')).href);
  if (third === 'build') build(engine, directory, dimensions, Number(rest[0]));
  if (third === 'read') await read(engine, directory, dimensions, rest[0].split(','), rest[1] === 'hold');
  if (third === 'grow') grow(engine, directory, dimensions, Number(rest[0]), Number(rest[1]));
  if (third === 'resume') resume(engine, directory, dimensions);
}
