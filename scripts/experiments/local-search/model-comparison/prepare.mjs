#!/usr/bin/env node
/**
 * Prepares what every subject run starts from, once: the seeded session of history V and of history C, and the
 * search index of that session with every archived passage embedded. It asks no model; in the embedding step it
 * sends the sample's text (this repository's own public content) to the embedding service of the arguments.
 *
 *   node prepare.mjs --pi PI_PACKAGE --extensions EXTENSIONS_BUNDLE --search PI_SEARCH_PACKAGE --out NEW_DIRECTORY \
 *     --operation-url URL --manifest-url URL --key-file PATH
 *
 * The session is written through Pi's own session manager. The results are archived by the extension's own
 * planner (`planArchiveWith` of the bundle), called until it plans nothing more, with a context window so small
 * that every result before the tail it keeps is released. The index is filled by the extension's `ArchiveSearch`
 * and embedded by the step method of its `ArchiveHybrid`, called until the engine reports nothing left.
 */
import { createHash } from 'node:crypto';
import { chmodSync, copyFileSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { loadavg } from 'node:os';
import { join } from 'node:path';
import { performance } from 'node:perf_hooks';
import { namedArguments } from '../semantic-check/arguments.mjs';
import { loadEngine } from '../semantic-check/engine.mjs';
import { loadSample } from './corpus-sample.mjs';
import { SEARCH_SETTINGS_FILE, indexStatus, loadArchiveModules, loadSdk, searchSettings } from './harness.mjs';
import { COMPACTION_SUMMARY, appendSurvey, closingReply } from './history.mjs';

const USAGE = 'usage: node prepare.mjs --pi PI_PACKAGE --extensions EXTENSIONS_BUNDLE --search PI_SEARCH_PACKAGE --out NEW_DIRECTORY --operation-url URL --manifest-url URL --key-file PATH';
const options = namedArguments(process.argv.slice(2), ['pi', 'extensions', 'search', 'out', 'operation-url', 'manifest-url', 'key-file'], USAGE);
/** The planner is asked with this window, so that the estimate of any history is above its high watermark. */
const PLANNING_CONTEXT_WINDOW = 1000;
const MAX_PLANNING_ROUNDS = 20;
const MAX_FILL_CALLS = 2000;
/** One request of at most 16 passages a step, and the steps in which the graph takes the vectors in. */
const MAX_STEPS = 2000;
const STEP_DEADLINE_MS = 60_000;
const PREPARATION_DEADLINE_MS = 900_000;
export const SESSION_FILES = { V: 'session-V.jsonl', C: 'session-C.jsonl' };
export const INDEX_DIRECTORY = 'index-embedded';

const started = performance.now();
const remaining = () => { const left = PREPARATION_DEADLINE_MS - (performance.now() - started); if (left <= 0) throw new Error('the preparation is beyond its deadline'); return left; };
const sha256 = (path) => createHash('sha256').update(readFileSync(path)).digest('hex');

const engine = await loadEngine(options.search);
const sdk = await loadSdk(options.pi);
const { archive, search: searchModule, hybrid: hybridModule } = await loadArchiveModules(options.pi, options.extensions);
const sample = loadSample(engine);

mkdirSync(options.out, { mode: 0o700 });
const agentDirectory = join(options.out, 'agent');
const sessionDirectory = join(options.out, 'sessions');
const projectDirectory = join(options.out, 'project');
for (const directory of [agentDirectory, sessionDirectory, projectDirectory]) mkdirSync(directory, { mode: 0o700 });
writeFileSync(join(agentDirectory, SEARCH_SETTINGS_FILE), searchSettings({ operationUrl: options['operation-url'], manifestUrl: options['manifest-url'], credentialFile: options['key-file'] }), { mode: 0o600 });

// 1. The survey, through Pi's session manager.
const manager = sdk.SessionManager.create(projectDirectory, sessionDirectory);
const { results, closingTimestamp } = appendSurvey(manager, [...sample.archived, ...sample.recent]);

// 2. The extension's planner archives what it would archive under pressure.
const ledger = new archive.ArchiveLedger();
let rounds = 0;
for (; rounds < MAX_PLANNING_ROUNDS; rounds++) {
  const plan = archive.planArchiveWith(ledger, manager.getBranch(), manager.buildSessionProjection().entries, PLANNING_CONTEXT_WINDOW, archive.DEFAULT_POLICY, { tokens: null, protectedTargets: new Set() });
  if (plan.entries.length === 0) break;
  for (const draft of plan.entries) {
    if (draft.type === 'custom') manager.appendCustomEntry(draft.customType, draft.data);
    else if (draft.type === 'context_edit') manager.appendContextEdit(draft.targetId, draft.replacement);
    else throw new Error(`the planner drafted a ${draft.type}`);
  }
}
if (rounds === MAX_PLANNING_ROUNDS) throw new Error('the planner did not come to its end');
const archives = archive.archivesOnBranch(manager.getBranch(), ledger);
const archivedIds = new Set(archives.map(({ record }) => record.entryId));
const wanted = new Set(sample.archived.map((document) => results.get(document.key)));
if (archivedIds.size !== wanted.size || [...wanted].some((id) => !archivedIds.has(id)) || archives.some(({ record, active }) => record.selection.kind !== 'result' || !active)) {
  throw new Error(`the planner archived ${archivedIds.size} entries; the ${wanted.size} results of the sample were wanted, each as a result`);
}
manager.appendMessage(closingReply(closingTimestamp));
const sessionFile = manager.getSessionFile();
copyFileSync(sessionFile, join(options.out, SESSION_FILES.V));

// 3. History C: the same session after a compaction that keeps nothing.
copyFileSync(sessionFile, join(options.out, SESSION_FILES.C));
const compacted = sdk.SessionManager.open(join(options.out, SESSION_FILES.C), sessionDirectory);
const tokensBefore = compacted.buildSessionProjection().messages.reduce((total, message) => total + sdk.estimateTokens(message), 0);
compacted.appendCompaction(COMPACTION_SUMMARY, null, tokensBefore);

// 4. The text index and the vectors, by the extension's own objects.
const indexDirectory = join(options.out, INDEX_DIRECTORY);
const text = new searchModule.ArchiveSearch(searchModule.SYSTEM_SEARCH_PORTS).at(indexDirectory);
let fills = 0;
for (; fills < MAX_FILL_CALLS && (fills === 0 || text.branch(archives).unindexed > 0); fills++) text.fill([], archives);
if (text.branch(archives).unindexed > 0) throw new Error('the text index was not filled');
const semantic = new hybridModule.ArchiveHybrid(hybridModule.systemHybridPorts(agentDirectory), text);
const embeddingStarted = performance.now();
let steps = 0;
let status = null;
let embeddedAfterMs = null;
for (; steps < MAX_STEPS; steps++) {
  const report = await semantic.step(archives, AbortSignal.timeout(Math.min(STEP_DEADLINE_MS, remaining())));
  if (report.cancelled) throw new Error('a step was cancelled: the preparation is beyond a deadline');
  status = indexStatus(`\n${semantic.statusLine()}`).hybrid;
  if (status === null) throw new Error(`the embedding stopped: ${semantic.statusLine()}`);
  if (status.remark !== '.') throw new Error(`the embedding service or the index failed: ${semantic.statusLine()}`);
  if (embeddedAfterMs === null && status.passages > 0 && status.embedded === status.passages) embeddedAfterMs = performance.now() - embeddingStarted;
  if (!report.more && status.passages > 0 && status.embedded === status.passages && status.ready === status.passages) break;
}
if (steps === MAX_STEPS) throw new Error('the embedding did not come to its end');

// 5. A hybrid find of the tool's own, as a check that the prepared index answers whole.
const check = await archive.recallArchiveHybrid(ledger, semantic, manager.getBranch(), { action: 'find', mode: 'hybrid', query: 'how the server restarts', offset: 0, limit: 4 }, AbortSignal.timeout(STEP_DEADLINE_MS));
if (check.pending !== 0 || check.unindexed !== 0 || check.hits.length !== 4) throw new Error(`the prepared index does not answer whole: pending ${check.pending}, unindexed ${check.unindexed}, ${check.hits.length} hits`);
semantic.release();
text.close();
chmodSync(indexDirectory, 0o700);

const prepared = {
  preparedAt: new Date().toISOString(),
  archived: archives.length, recent: sample.recent.length, planningRounds: rounds,
  entries: manager.getEntries().length, passages: status.passages,
  sessions: Object.fromEntries(Object.entries(SESSION_FILES).map(([history, name]) => [history, { file: name, sha256: sha256(join(options.out, name)), entries: sdk.SessionManager.open(join(options.out, name), sessionDirectory).getEntries().length }])),
  index: { directory: INDEX_DIRECTORY, fillCalls: fills, steps, embeddingSeconds: embeddedAfterMs / 1000, secondsUntilReady: (performance.now() - embeddingStarted) / 1000 },
  loadAverage: loadavg()[0],
};
writeFileSync(join(options.out, 'prepared.json'), `${JSON.stringify(prepared, null, 1)}\n`);
console.log(JSON.stringify(prepared, null, 1));
