#!/usr/bin/env node
/**
 * The semantic check of unit S5a, as its protocol fixes it
 * (docs/drafts/20261205-1815-local-search-engine/semantic-check-protocol.md): the corpus made twice and compared,
 * the committed questions checked, the corpus embedded through the engine against the embedding service, every
 * question ranked, the trace written to results/, the figures printed. Run with Node 24.22+:
 *
 *   search=$(nix build --no-link --print-out-paths .#ponygirls-pi-search)
 *   node run.mjs --search "$search" --operation-url URL --manifest-url URL --credential-file PATH --splits all
 *
 * `--splits development` ranks the development questions only (to make the harness work); `all` ranks both splits.
 * The credential's file is named to the engine's client and never opened here. The index is built in a private
 * directory of its own under $XDG_RUNTIME_DIR, which is removed when the process ends.
 */
import { mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { cpus, loadavg } from 'node:os';
import { dirname, join } from 'node:path';
import { performance } from 'node:perf_hooks';
import { setTimeout as sleep } from 'node:timers/promises';

import { namedArguments } from './arguments.mjs';
import { chunkText } from './chunks.mjs';
import { corpusIn } from './corpus-index.mjs';
import { failureText, loadEngine, serviceOf } from './engine.mjs';
import { report, traceFile } from './measure.mjs';
import { SPLITS, checkedQuestions } from './questions.mjs';
import { BASE_COMMIT, FUNCTION_WORDS, PAGE_LIMIT, RUN_DEADLINE_MS } from './settings.mjs';

const USAGE = 'usage: node run.mjs --search PI_SEARCH_PACKAGE --operation-url URL --manifest-url URL --credential-file PATH --splits development|all';
const SCRATCH_PREFIX = 'semantic-check-';
const ALL = { kind: 'all' };
const FIRST_PAGE = { limit: PAGE_LIMIT, offset: 0 };
/** What one step may do beside its one request: the graph takes in the vectors of several requests at once. */
const STEP_BUDGET = { vectors: 2_000, milliseconds: 500 };
/** A run stops when the service fails this many requests in a row. The protocol allows five; the coordinator asked,
 *  before the held-out run, that a failed request stop the run, so the first one does. */
const MAX_FAILED_REQUESTS = 1;
/** The steps a corpus can need, several times over: one request of chunks a step, and the steps of the graph. */
const STEPS_PER_REQUEST_OF_CHUNKS = 4;
const SPARE_STEPS = 100;
const MAX_GRAPH_ADVANCES = 10_000;
const NEAR_WORD_UNITS = 5;

const options = namedArguments(process.argv.slice(2), ['search', 'operation-url', 'manifest-url', 'credential-file', 'splits'], USAGE);
if (!['development', 'all'].includes(options.splits)) throw new Error(USAGE);
const splits = options.splits === 'all' ? SPLITS : ['development'];

const began = performance.now();
/** The whole milliseconds the run has left; AbortSignal.timeout takes whole ones. */
const remaining = () => {
  const left = Math.floor(RUN_DEADLINE_MS - (performance.now() - began));
  if (left <= 0) throw new Error('the run did not finish within its deadline');
  return left;
};
const load = () => loadavg().map((value) => Number(value.toFixed(1)));
const loadAtStart = load();

const runtime = process.env.XDG_RUNTIME_DIR;
if (runtime === undefined || runtime === '') throw new Error('XDG_RUNTIME_DIR is not set: the index needs a private directory there');
// mkdtemp creates the directory with mode 0700 whatever the umask.
const scratch = mkdtempSync(join(runtime, SCRATCH_PREFIX));
process.on('exit', () => rmSync(scratch, { recursive: true, force: true }));
for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP']) process.on(signal, () => process.exit(1));

const engine = await loadEngine(options.search);
const index = engine.openSearchIndex({ directory: join(scratch, 'index') });
const { documents, chunks, targets } = corpusIn(engine, index);
console.log(`corpus: ${documents.length} documents, ${chunks.length} chunks; two generations agree with each other and with the committed digests`);

const asked = splits.map((split) => ({ split, ...checkedQuestions(engine, split, targets) }));
const faults = asked.flatMap(({ faults: found }) => found);
if (faults.length > 0) throw new Error(`the committed questions do not pass their check: ${faults.join('; ')}`);

const byKey = new Map(documents.map((document) => [document.key, document]));
const texts = { text: (key, digest) => { const document = byKey.get(key); return document !== undefined && document.digest === digest ? document.text : null; } };
const service = serviceOf(engine, { operationUrl: options['operation-url'], manifestUrl: options['manifest-url'], credentialFile: options['credential-file'] });
const search = engine.openSemanticSearch({ index, service, texts, dependencies: { clock: Date, graph: { clock: performance } } });

/** Steps until every chunk has a vector that the graph holds; what the embedding took. */
async function embedAll() {
  const maxSteps = STEPS_PER_REQUEST_OF_CHUNKS * Math.ceil(chunks.length / engine.CHUNKS_PER_REQUEST) + SPARE_STEPS;
  const started = performance.now();
  let embeddedAfter = null, failedRequests = 0, failedInARow = 0;
  for (let steps = 1; steps <= maxSteps; steps++) {
    const stepReport = await search.step(STEP_BUDGET, AbortSignal.timeout(remaining()));
    const status = search.status();
    if (stepReport.cancelled) throw new Error('a step was cancelled: the run is beyond its deadline');
    if (status.hold !== null) throw new Error(`the engine holds: ${status.hold}`);
    if (status.unavailable > 0) throw new Error(`${status.unavailable} chunks belong to documents the engine found unavailable`);
    if (status.lastFailure !== null) {
      failedRequests++;
      if (++failedInARow >= MAX_FAILED_REQUESTS) throw new Error(`the embedding service failed ${failedInARow} requests in a row, the last with ${JSON.stringify(status.lastFailure)}`);
      console.log(`a request failed (${JSON.stringify(status.lastFailure)}); waiting as the engine asks`);
      await sleep(Math.min(Math.max(0, status.nextAttemptAt - Date.now()), remaining()));
      continue;
    }
    failedInARow = 0;
    if (embeddedAfter === null && status.adopted !== null && status.withVector === status.chunks) embeddedAfter = performance.now() - started;
    if (!stepReport.more && status.adopted !== null && status.withVector === status.chunks && status.inGraph === status.chunks) {
      const seconds = embeddedAfter / 1000;
      return { adopted: status.adopted, chunks: status.chunks, seconds, chunksPerSecond: status.chunks / seconds, steps, failedRequests, secondsUntilGraph: (performance.now() - started) / 1000 };
    }
  }
  throw new Error(`the corpus was not embedded within ${maxSteps} steps`);
}

/** One call with its time; a refusal of the engine is an answer, anything else is thrown. */
async function timed(call) {
  const started = performance.now();
  try {
    const answer = await call();
    return { answer, milliseconds: performance.now() - started };
  } catch (error) {
    if (!(error instanceof engine.SemanticRefusal) && !(error instanceof engine.SearchRefusal)) throw error;
    return { refused: error.reason, milliseconds: performance.now() - started };
  }
}
const hitsOf = (hits) => hits.map(({ key, start, length, score }) => ({ key, start, length, score }));

/** The words of a question that share their first letters with a word of the chunk, beyond the function words. */
function nearWords(question, chunk) {
  const long = (word) => word.length >= NEAR_WORD_UNITS && !FUNCTION_WORDS.includes(word);
  const stems = new Set([...engine.words(chunk), ...engine.parts(chunk)].filter(long).map((word) => word.slice(0, NEAR_WORD_UNITS)));
  return [...new Set([...engine.words(question), ...engine.parts(question)])].filter((word) => long(word) && stems.has(word.slice(0, NEAR_WORD_UNITS))).sort();
}

try {
  const embedding = await embedAll();
  const { adopted } = embedding;
  console.log(`embedded: ${embedding.chunks} chunks in ${embedding.seconds.toFixed(1)} s`);
  const vectors = engine.openVectors(index, adopted.space);
  const embedder = service.bound(adopted.manifest);
  const graph = engine.openVectorGraph(index, vectors, { clock: performance });
  for (let advances = 0; graph.advance(STEP_BUDGET) > 0; advances++) if (advances >= MAX_GRAPH_ADVANCES) throw new Error('the control graph was not built');

  for (const { split, author, questions, dropped } of asked) {
    const rows = [], queryVectors = [];
    for (const { target, paraphrase, lookup, rewrites } of questions) {
      const ranked = {};
      for (const mode of ['semantic', 'hybrid']) {
        const { answer, refused, milliseconds } = await timed(() => search[mode](paraphrase, ALL, FIRST_PAGE, AbortSignal.timeout(remaining())));
        if (answer !== undefined && answer.pending > 0) throw new Error(`a page of ${mode} reports ${answer.pending} pending chunks: no such ranking is counted`);
        ranked[mode] = answer === undefined ? { refused, milliseconds } : { hits: hitsOf(answer.hits), milliseconds };
      }
      for (const [name, query] of [['wordsOfQuestion', paraphrase], ['lookup', lookup]]) {
        const { answer, refused, milliseconds } = await timed(async () => index.words(query, ALL, FIRST_PAGE));
        ranked[name] = answer === undefined ? { refused, milliseconds } : { hits: hitsOf(answer.hits), total: answer.total, milliseconds };
      }
      const vector = await embedder.query(paraphrase, AbortSignal.timeout(remaining()));
      queryVectors.push(vector);
      ranked.exact = { hits: vectors.exact(vector, PAGE_LIMIT, ALL).map(({ chunk, score }) => ({ key: chunk.key, start: chunk.start, length: chunk.length, score })) };
      rows.push({ target: target.id, kind: target.kind, key: target.key, start: target.start, length: target.length, rewrites, nearWords: nearWords(paraphrase, chunkText(byKey.get(target.key), target)), ...ranked });
    }
    const trace = {
      protocol: 'docs/drafts/20261205-1815-local-search-engine/semantic-check-protocol.md', base: BASE_COMMIT, split, author, dropped: dropped.length,
      ranAt: new Date().toISOString(), corpus: { documents: documents.length, chunks: chunks.length },
      // The id of the manifest that the service reported to this run, as the engine computed and adopted it.
      space: adopted.space.id, dimensions: adopted.space.dimensions, adoptedAt: new Date(adopted.adoptedAt).toISOString(),
      embedding: { chunks: embedding.chunks, seconds: embedding.seconds, chunksPerSecond: embedding.chunksPerSecond, steps: embedding.steps, failedRequests: embedding.failedRequests, secondsUntilGraph: embedding.secondsUntilGraph },
      graphAgreement: graph.agreement(queryVectors, PAGE_LIMIT),
      host: { processors: cpus().length, loadAtStart, loadAtEnd: load() },
      questions: rows,
    };
    mkdirSync(dirname(traceFile(split)), { recursive: true });
    writeFileSync(traceFile(split), `${JSON.stringify(trace, null, 1)}\n`);
    console.log('');
    for (const line of report(trace)) console.log(line);
  }
  graph.close();
} catch (error) {
  console.error(`failed: ${failureText(error)}`);
  process.exitCode = 1;
} finally {
  search.close();
  index.close();
}
