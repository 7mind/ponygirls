#!/usr/bin/env node
/**
 * The semantic check again (unit S5a2), as the addendum to the protocol fixes it
 * (docs/drafts/20261205-1815-local-search-engine/semantic-check-protocol-addendum.md): the first check's corpus made
 * twice and compared, the committed questions checked, the corpus embedded through the engine, and every question
 * of set P, of set R and of the first check's held-out set ranked in four arms. Run with Node 24.22+:
 *
 *   search=$(nix build --no-link --print-out-paths .#ponygirls-pi-search)
 *   node run-2.mjs --search "$search" --operation-url URL --manifest-url URL --credential-file PATH --groups all
 *
 * `--groups smoke` ranks the 50 development questions of the first check only, which were ranked before: it is for
 * making this runner work. The credential's file is named to the engine's client and never opened here. The index
 * is built in a private directory of its own under $XDG_RUNTIME_DIR, which is removed when the process ends. A
 * failed request stops the run.
 */
import { execFileSync } from 'node:child_process';
import { mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { cpus, loadavg } from 'node:os';
import { basename, dirname, join } from 'node:path';
import { performance } from 'node:perf_hooks';

import { namedArguments } from './arguments.mjs';
import { chunkText } from './chunks.mjs';
import { corpusIn } from './corpus-index.mjs';
import { ownRepository } from './corpus.mjs';
import { STEP_BUDGET, embedAll } from './embed.mjs';
import { failureText, loadEngine, serviceOf } from './engine.mjs';
import { GROUP_FIRST_HELD_OUT, GROUP_SMOKE, report, traceFile2 } from './measure-2.mjs';
import { checkedSet, sharedLongWords } from './questions-2.mjs';
import { checkedQuestions } from './questions.mjs';
import { SETS, TARGETS_2_FILE } from './settings-2.mjs';
import { BASE_COMMIT, FUNCTION_WORDS, PAGE_LIMIT, RUN_DEADLINE_MS } from './settings.mjs';
import { targetsIn } from './targets.mjs';

const USAGE = 'usage: node run-2.mjs --search PI_SEARCH_PACKAGE --operation-url URL --manifest-url URL --credential-file PATH --groups smoke|all';
const SCRATCH_PREFIX = 'semantic-check-2-';
const ALL = { kind: 'all' };
const FIRST_PAGE = { limit: PAGE_LIMIT, offset: 0 };
const MAX_GRAPH_ADVANCES = 10_000;
const NEAR_WORD_UNITS = 5;

const options = namedArguments(process.argv.slice(2), ['search', 'operation-url', 'manifest-url', 'credential-file', 'groups'], USAGE);
if (![GROUP_SMOKE, 'all'].includes(options.groups)) throw new Error(USAGE);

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
const { documents, chunks, targets: firstTargets } = corpusIn(engine, index);
console.log(`corpus: ${documents.length} documents, ${chunks.length} chunks; two generations agree with each other and with the committed digests`);

/** The questions of a split of the first check, in the shape of the second check's. */
function firstCheck(group, split) {
  const { author, questions, dropped, faults } = checkedQuestions(engine, split, firstTargets);
  return { group, author, dropped, faults, questions: questions.map(({ target, paraphrase, lookup, rewrites }) => ({ target, question: paraphrase, lookup, rewrites, sharedLong: sharedLongWords(engine, paraphrase, target.text) })) };
}
function groupsAsked() {
  if (options.groups === GROUP_SMOKE) return [firstCheck(GROUP_SMOKE, 'development')];
  const secondTargets = targetsIn(TARGETS_2_FILE, documents, chunks);
  return [...SETS.map((set) => ({ group: set, ...checkedSet(engine, set, secondTargets) })), firstCheck(GROUP_FIRST_HELD_OUT, 'held-out')];
}
const asked = groupsAsked();
const faults = asked.flatMap(({ faults: found }) => found);
if (faults.length > 0) throw new Error(`the committed questions do not pass their check: ${faults.join('; ')}`);

const byKey = new Map(documents.map((document) => [document.key, document]));
const texts = { text: (key, digest) => { const document = byKey.get(key); return document !== undefined && document.digest === digest ? document.text : null; } };
const service = serviceOf(engine, { operationUrl: options['operation-url'], manifestUrl: options['manifest-url'], credentialFile: options['credential-file'] });
const search = engine.openSemanticSearch({ index, service, texts, dependencies: { clock: Date, graph: { clock: performance } } });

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

/** A ranking of the word index: `words` or `anyWords`. */
async function byWords(method, query) {
  const { answer, refused, milliseconds } = await timed(async () => index[method](query, ALL, FIRST_PAGE));
  return answer === undefined ? { refused, milliseconds } : { hits: hitsOf(answer.hits), total: answer.total, milliseconds };
}
/** A ranking of the semantic search: `semantic` or `hybrid`. No page that reports pending chunks is counted. */
async function byMeaning(mode, query) {
  const { answer, refused, milliseconds } = await timed(() => search[mode](query, ALL, FIRST_PAGE, AbortSignal.timeout(remaining())));
  if (answer !== undefined && answer.pending > 0) throw new Error(`a page of ${mode} reports ${answer.pending} pending chunks: no such ranking is counted`);
  return answer === undefined ? { refused, milliseconds } : { hits: hitsOf(answer.hits), milliseconds };
}

/** The words of a question that share their first letters with a word of the chunk, beyond the function words. */
function nearWords(question, chunk) {
  const long = (word) => word.length >= NEAR_WORD_UNITS && !FUNCTION_WORDS.includes(word);
  const stems = new Set([...engine.words(chunk), ...engine.parts(chunk)].filter(long).map((word) => word.slice(0, NEAR_WORD_UNITS)));
  return [...new Set([...engine.words(question), ...engine.parts(question)])].filter((word) => long(word) && stems.has(word.slice(0, NEAR_WORD_UNITS))).sort();
}

try {
  const embedding = await embedAll(engine, search, chunks.length, remaining);
  const { adopted } = embedding;
  console.log(`embedded: ${embedding.chunks} chunks in ${embedding.seconds.toFixed(1)} s; manifest id ${adopted.space.id}`);
  const vectors = engine.openVectors(index, adopted.space);
  const embedder = service.bound(adopted.manifest);
  const graph = engine.openVectorGraph(index, vectors, { clock: performance });
  for (let advances = 0; graph.advance(STEP_BUDGET) > 0; advances++) if (advances >= MAX_GRAPH_ADVANCES) throw new Error('the control graph was not built');
  const worktreeCommit = execFileSync('git', ['-C', ownRepository(), 'rev-parse', 'HEAD'], { encoding: 'utf8' }).trim();

  for (const { group, author, questions, dropped } of asked) {
    const rows = [], queryVectors = [];
    for (const { target, question, lookup, rewrites, sharedLong } of questions) {
      const ranked = {
        words: await byWords('words', question),
        anyWords: await byWords('anyWords', question),
        semantic: await byMeaning('semantic', question),
        hybrid: await byMeaning('hybrid', question),
        lookupWords: await byWords('words', lookup),
        lookupAnyWords: await byWords('anyWords', lookup),
        lookupHybrid: await byMeaning('hybrid', lookup),
      };
      const vector = await embedder.query(question, AbortSignal.timeout(remaining()));
      queryVectors.push(vector);
      ranked.exact = { hits: vectors.exact(vector, PAGE_LIMIT, ALL).map(({ chunk, score }) => ({ key: chunk.key, start: chunk.start, length: chunk.length, score })) };
      rows.push({ target: target.id, kind: target.kind, key: target.key, start: target.start, length: target.length, rewrites, sharedLong, nearWords: nearWords(question, chunkText(byKey.get(target.key), target)), ...ranked });
    }
    const trace = {
      protocol: 'docs/drafts/20261205-1815-local-search-engine/semantic-check-protocol-addendum.md', base: BASE_COMMIT, group, author, dropped: dropped.length,
      ranAt: new Date().toISOString(), corpus: { documents: documents.length, chunks: chunks.length },
      // The package as it was given, and the commit this worktree was at when it ran.
      engine: { package: basename(options.search), worktreeCommit },
      // The id of the manifest that the service reported to this run, as the engine computed and adopted it.
      space: adopted.space.id, dimensions: adopted.space.dimensions, adoptedAt: new Date(adopted.adoptedAt).toISOString(),
      embedding: { chunks: embedding.chunks, seconds: embedding.seconds, chunksPerSecond: embedding.chunksPerSecond, steps: embedding.steps, secondsUntilGraph: embedding.secondsUntilGraph },
      graphAgreement: graph.agreement(queryVectors, PAGE_LIMIT),
      host: { processors: cpus().length, loadAtStart, loadAtEnd: load() },
      questions: rows,
    };
    mkdirSync(dirname(traceFile2(group)), { recursive: true });
    writeFileSync(traceFile2(group), `${JSON.stringify(trace, null, 1)}\n`);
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
