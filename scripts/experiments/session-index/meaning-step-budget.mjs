#!/usr/bin/env node
/**
 * Does a worker whose steps have little time come to its end on an index of a host's size? The worker's own loop
 * (`Indexer.run` with the extension's embedding) runs in this process on a private index that
 * `meaning-trial.mjs` left, with the step's time given, until it records that the embedding is complete or the
 * bound of this run has passed. It tells how many steps that took, how long, and what a processor paid.
 * With --questions N it then asks N questions in each of the modes `hybrid` and `words`, under scope project and
 * scope all, through the tool's own process, and tells how long they took: the queries are the names of sessions.
 * The index, given with --root, must lie under $XDG_RUNTIME_DIR and is removed when this process ends.
 * Read-only on the sessions, numbers only.
 *
 *   nice -n 19 node meaning-step-budget.mjs --extensions "$bundle" --root "$XDG_RUNTIME_DIR/…/index" --step-milliseconds 250
 */
import { randomUUID } from 'node:crypto';
import { realpathSync, rmSync } from 'node:fs';
import { homedir, loadavg } from 'node:os';
import { dirname, join, sep } from 'node:path';
import { performance } from 'node:perf_hooks';
import { pathToFileURL } from 'node:url';

const USAGE = 'usage: node meaning-step-budget.mjs --extensions PI_EXTENSIONS_BUNDLE --root INDEX_ROOT --step-milliseconds N [--step-vectors 1024] [--bound-minutes 10] [--questions 0] [--agent-directory DIR]';
const SETTING = 'conversation-only';
const load = () => loadavg().map((value) => value.toFixed(1)).join(' ');

function argumentsOf(argv) {
  const options = { extensions: null, root: null, stepMilliseconds: null, stepVectors: 1_024, boundMinutes: 10, questions: 0, agentDirectory: join(homedir(), '.pi', 'agent') };
  const numbers = { '--step-milliseconds': 'stepMilliseconds', '--step-vectors': 'stepVectors', '--bound-minutes': 'boundMinutes', '--questions': 'questions' };
  for (let at = 0; at < argv.length; at++) {
    if (argv[at] === '--extensions') options.extensions = argv[++at];
    else if (argv[at] === '--root') options.root = argv[++at];
    else if (argv[at] === '--agent-directory') options.agentDirectory = argv[++at];
    else if (argv[at] in numbers) options[numbers[argv[at]]] = Number(argv[++at]);
    else throw new Error(USAGE);
  }
  if (options.extensions === null || options.root === null || options.stepMilliseconds === null) throw new Error(USAGE);
  return options;
}
const options = argumentsOf(process.argv.slice(2));
const runtime = process.env.XDG_RUNTIME_DIR;
if (runtime === undefined || runtime === '') throw new Error('XDG_RUNTIME_DIR is not set');
const root = realpathSync(options.root);
if (!root.startsWith(realpathSync(runtime) + sep)) throw new Error('the index must lie under $XDG_RUNTIME_DIR: it is removed when this process ends');
process.on('exit', () => { rmSync(dirname(root), { recursive: true, force: true, maxRetries: 50, retryDelay: 100 }); });
for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP']) process.on(signal, () => process.exit(1));

const moduleOf = (name) => import(pathToFileURL(join(options.extensions, 'ponygirls-session-index', 'src', name)).href);
const search = await import(pathToFileURL(join(options.extensions, 'node_modules', '@ponygirls', 'pi-search', 'dist', 'index.js')).href);
const { Indexer, LIMITS, SYSTEM_CLOCK, TIMES } = await moduleOf('indexer.ts');
const { repositoryRedaction } = await moduleOf('redaction.ts');
const { openSessionIndex } = await moduleOf('session-index.ts');
const { COUNT_INTERVAL_MILLISECONDS, GRAPH_DIRECTORY, conversationEmbedding } = await moduleOf('embedding.ts');
const { readMeaning } = await moduleOf('meaning-state.ts');
const { resolveProject } = await import(pathToFileURL(join(options.extensions, 'ponygirls-inbox', 'src', 'project.ts')).href);

const stateLine = (state) => `${state.withVector} of ${state.chunks} chunks have a vector; saved graph ${state.graph.saved === null ? `none (${state.graph.unusable})` : `generation ${state.graph.saved.generation}, ${state.graph.saved.vectors} vectors`}, ${state.graph.newer} newer than it; recorded complete ${state.recorded.complete}, ${state.recorded.unembedded} without a vector at the last count`;
console.log(`a step of ${options.stepMilliseconds} ms and ${options.stepVectors} vectors; bound ${options.boundMinutes} min; load ${load()}`);
console.log(`before: ${stateLine(await readMeaning({ root, agentDirectory: options.agentDirectory }))}`);

const redaction = repositoryRedaction();
const index = openSessionIndex(root, redaction);
const settings = search.nodeSearchSettingsDependencies();
const halted = new AbortController();
const embedding = conversationEmbedding({
  configured: async () => (await search.readSearchSettings(options.agentDirectory, settings)).embedding,
  service: (configuration) => search.embeddingService(configuration, search.nodeEmbeddingDependencies()),
  conversation: index.conversation, read: index.read, graphDirectory: join(root, GRAPH_DIRECTORY),
  save: { afterVectors: search.GRAPH_SAVE_AFTER_VECTORS, intervalMilliseconds: search.GRAPH_SAVE_INTERVAL_MILLISECONDS },
  budget: { vectors: options.stepVectors, milliseconds: options.stepMilliseconds }, countEvery: COUNT_INTERVAL_MILLISECONDS,
  clocks: { wall: SYSTEM_CLOCK, work: performance }, files: search.nodeGraphFiles(), halted: halted.signal,
});
const steps = { embedded: 0, longest: 0 };
let last = performance.now();
let stopped = false;
let outcome = 'the bound of this run passed before the worker recorded "complete"';
const began = performance.now();
const cpuBefore = process.cpuUsage();
const indexer = new Indexer({
  catalogue: index.catalogue, conversation: index.conversation, activity: index.activity, redaction, embedding, clock: SYSTEM_CLOCK, resolveProject,
  observe: (step) => {
    const now = performance.now();
    if (step === 'embedded') { steps.embedded += 1; steps.longest = Math.max(steps.longest, now - last); }
    last = now;
  },
  breathe: () => new Promise((resolve) => { last = performance.now(); setImmediate(resolve); }),
}, { agentDirectory: options.agentDirectory, holder: randomUUID(), pid: process.pid, times: TIMES, limits: LIMITS });
let completeAt = null;
await indexer.run({
  setting: () => SETTING,
  stopped: () => stopped,
  sleep: (milliseconds) => new Promise((resolve) => {
    // The worker waits here between two looks: it is told to stop once it has recorded "complete", or at the bound.
    if (index.catalogue.embedding().complete) { completeAt ??= performance.now(); outcome = 'the worker recorded "complete": a step found nothing left, and the count agreed'; stopped = true; }
    else if (performance.now() - began > options.boundMinutes * 60_000) stopped = true;
    last = performance.now();
    if (stopped) resolve(); else setTimeout(() => { last = performance.now(); resolve(); }, milliseconds);
  }),
});
const cpu = process.cpuUsage(cpuBefore);
const elapsed = ((completeAt ?? performance.now()) - began) / 1000;
index.close();
console.log(`${outcome}`);
console.log(`${steps.embedded} steps in ${elapsed.toFixed(1)} s to that wait; the longest time from one step's end to the next step's end, waits apart, ${steps.longest.toFixed(0)} ms; processor ${((cpu.user + cpu.system) / 1e6).toFixed(1)} s of this process, the looks at the session files and the stop's save with it`);
console.log(`after the stop: ${stateLine(await readMeaning({ root, agentDirectory: options.agentDirectory }))}; load ${load()}`);

if (options.questions > 0) {
  const { ask, QUESTION_THREAD, WALL_CLOCK } = await moduleOf('asking.ts');
  const { QUESTION_BOUND_MILLISECONDS } = await moduleOf('question.ts');
  const { readCatalogue } = await moduleOf('catalogue.ts');
  const catalogue = readCatalogue(root);
  const named = catalogue.files().filter((file) => file.name !== null && file.name.trim() !== '' && file.project !== null);
  catalogue.close();
  const median = (values) => [...values].sort((a, b) => a - b)[Math.floor((values.length - 1) / 2)];
  const ALL = { project: null, session: null, after: null, before: null };
  console.log(`\na question through the tool's own process (bound ${QUESTION_BOUND_MILLISECONDS} ms), no worker running: ${options.questions} questions a line, the names of ${named.length} sessions in turn, first page of 10; load ${load()}`);
  for (const mode of ['hybrid', 'words']) {
    for (const scope of ['project', 'all']) {
      const times = [];
      const outcomes = { answered: 0, refused: 0, 'timed-out': 0, failed: 0 };
      for (let at = 0; at < options.questions; at++) {
        const file = named[at % named.length];
        const filter = scope === 'project' ? { ...ALL, project: file.project } : ALL;
        const question = mode === 'hybrid'
          ? { kind: 'rank', query: file.name, agentDirectory: options.agentDirectory, filter, limit: 10, offset: 0, view: null, setting: SETTING, ownFile: null }
          : { kind: 'find', query: file.name, mode, filter, limit: 10, offset: 0, view: null, setting: SETTING, ownFile: null };
        const from = performance.now();
        const outcome = await ask({ root, question, projectOf: null, bound: QUESTION_BOUND_MILLISECONDS, thread: QUESTION_THREAD, signal: new AbortController().signal, clock: WALL_CLOCK });
        times.push(performance.now() - from);
        outcomes[outcome.kind === 'answered' && outcome.answer.kind === 'refused' ? 'refused' : outcome.kind] += 1;
      }
      console.log(`   ${mode}, scope ${scope}: ms median ${median(times).toFixed(0)}, longest ${Math.max(...times).toFixed(0)}; answered ${outcomes.answered}, refused ${outcomes.refused}, ended at the bound ${outcomes['timed-out']}, failed ${outcomes.failed}`);
    }
  }
}
process.exit(0);
