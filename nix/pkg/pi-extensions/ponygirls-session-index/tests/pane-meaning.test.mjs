// The fact `Meaning` of the status pane /session-index: its words in every state of the search by meaning, from
// catalogues and indices that a real worker and a scripted embedding service made; the count is the worker's
// record and nothing is counted when the pane opens; the text outside the terminal interface says the same.
import assert from 'node:assert/strict';
import { mkdirSync, readdirSync, utimesSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import test from 'node:test';
import { SEARCH_SETTINGS_FILE, openSearchIndex, openSemanticReader } from '@ponygirls/pi-search';
import { GRAPH_DIRECTORY } from '../src/embedding.ts';
import { SWITCH_FILE } from '../src/settings.ts';
import { withScene } from './hybrid-support.ts';
import { conversationParts, writeSettings } from './meaning-support.ts';
import { NARROW, WIDE, factsOf, harness } from './pane-support.mjs';
import { NO_REDACTION } from './support.ts';

const ON = JSON.stringify({ version: 2, enabled: true });
/** The clock of the scene's worker, which no test moves, and the clock of a pane that reads 40 s later. */
const WORKER_NOW = 1_000_000;
const LATER_MILLISECONDS = 40_000;
const MODEL = 'model scripted/model, 256 wide';
const NOTHING = 'mode hybrid has nothing to rank with yet';
const OFF = 'off · no embedding service in the search settings';

/** The panes over the scene's index, in a session that has the switch on and whose worker is the scene's. */
function panes(scene) {
  const cwd = join(scene.scratch, 'pane-project');
  mkdirSync(cwd, { recursive: true });
  writeFileSync(join(scene.corpus.agentDirectory, SWITCH_FILE), ON);
  const h = harness({ agentDir: scene.corpus.agentDirectory, cwd, root: scene.root, clock: { now: () => WORKER_NOW + LATER_MILLISECONDS } });
  h.state.half = { offered: true, setting: 'everything', worker: process.pid, ended: null };
  return h;
}
/** The facts at both widths, which must be the same facts, and the lines of each width. */
async function facts(h) {
  const { drawn: [wide, narrow], details } = await h.status([WIDE, NARROW]);
  for (const [drawn, width] of [[wide, WIDE], [narrow, NARROW]]) for (const line of drawn) assert.ok(line.length <= width, `${width}: ${line}`);
  const unspaced = drawn => Object.fromEntries(Object.entries(factsOf(drawn)).map(([label, value]) => [label, value.replace(/\s+/g, '')]));
  assert.deepEqual(unspaced(narrow), unspaced(wide), 'the facts at 60 columns are those at 100');
  return { facts: factsOf(wide), wide, narrow, details };
}
/** The rows of the fact as a pane draws them: its first line and the lines that continue it. */
function rowsOf(drawn) {
  const first = drawn.findIndex(line => line.startsWith('  Meaning  '));
  assert.notEqual(first, -1, drawn.join('\n'));
  const rows = [drawn[first]];
  for (let at = first + 1; /^ {11}\S/.test(drawn[at]); at += 1) rows.push(drawn[at]);
  return rows;
}
/** Sets the time of the one file of the saved graph, by which the pane tells when the graph was saved. */
function savedAt(scene, time) {
  const directory = join(scene.root, GRAPH_DIRECTORY);
  const files = readdirSync(directory);
  assert.equal(files.length, 1, 'one saved graph');
  utimesSync(join(directory, files[0]), time / 1000, time / 1000);
}
/** The worker's record, without the count of how often it wrote `complete`. */
const recordOf = (scene) => { const { changes: _changes, ...record } = scene.bench.index.catalogue.embedding(); return record; };
const settingsOf = scene => writeSettings(scene.corpus.agentDirectory, scene.service);

test('no embedding service: one short fact after Waiting, with the landed facts around it unchanged; settings that cannot be read are said in its place', async () => {
  await withScene(async (scene) => {
    const h = panes(scene);
    const shown = await facts(h);
    assert.deepEqual(Object.keys(shown.facts), ['State', 'Indexes', 'Indexed', 'Waiting', 'Meaning', 'Worker', 'Index']);
    assert.equal(shown.facts.Meaning, OFF);
    assert.deepEqual(rowsOf(shown.wide), [`  Meaning  ${OFF}`]);
    assert.deepEqual(rowsOf(shown.narrow), [`  Meaning  ${OFF}`]);
    assert.match(shown.facts.Indexed, /^\d+ of \d+ session files in full · /);
    assert.equal(shown.wide[0].endsWith(' on · global ──'), true);
    // The text outside the terminal interface says what the pane says.
    await h.command('', { ...h.ctx, mode: 'print', hasUI: false });
    const text = h.written.at(-1).trimEnd().split('\n');
    assert.deepEqual(text.slice(1), Object.entries(shown.facts).map(([label, value]) => `${label}: ${value}`));
    assert.equal(text[5], `Meaning: ${OFF}`);
    // Search settings that are no JSON: the reader's reason stands where the fact is.
    writeFileSync(join(scene.corpus.agentDirectory, SEARCH_SETTINGS_FILE), '{');
    const unreadable = await facts(h);
    assert.equal(unreadable.facts.Meaning, 'the account\'s search settings cannot be read (not-json)');
    assert.equal(scene.service.asked.length, 0, 'the embedding service was asked nothing');
  });
});

test('a service and nothing to rank with: before the worker has counted, and with a model adopted and no graph saved', async () => {
  await withScene(async (scene) => {
    const h = panes(scene);
    settingsOf(scene);
    const parts = conversationParts(scene.bench.index, scene.files, NO_REDACTION).length;
    assert.ok(parts > 100);
    const count = parts.toLocaleString('en-US');
    // The worker has embedded nothing and counted nothing.
    assert.deepEqual(recordOf(scene), { complete: false, unembedded: null, countedAt: null, failure: null });
    const before = await facts(h);
    assert.equal(before.facts.Meaning, `${count} passages · how many have a vector is not counted yet · ${NOTHING}`);
    assert.deepEqual(rowsOf(before.wide), [`  Meaning  ${count} passages · how many have a vector is not counted yet`, `           · ${NOTHING}`]);
    assert.deepEqual(rowsOf(before.narrow), [`  Meaning  ${count} passages`, '           · how many have a vector is not counted yet', `           · ${NOTHING}`]);
    // Three steps: the model is adopted, the passages without a vector are counted, and no graph is saved yet.
    await scene.bench.embedSteps(3);
    assert.deepEqual(recordOf(scene), { complete: false, unembedded: parts, countedAt: WORKER_NOW, failure: null });
    const adopted = await facts(h);
    assert.equal(adopted.facts.Meaning, `${count} of ${count} passages not embedded 40s ago · ${NOTHING} · ${MODEL}`);
    assert.deepEqual(rowsOf(adopted.wide), [`  Meaning  ${count} of ${count} passages not embedded 40s ago · ${NOTHING}`, `           · ${MODEL}`]);
    assert.deepEqual(rowsOf(adopted.narrow), [`  Meaning  ${count} of ${count} passages not embedded 40s ago`, `           · ${NOTHING}`, `           · ${MODEL}`]);
    assert.equal(adopted.wide[0].endsWith(' on · global ──'), true);
  });
});

test('embedding, then complete: the worker\'s count with its age, the model, the saved graph with its age and what it lacks; nothing is counted when the pane opens', async () => {
  await withScene(async (scene) => {
    const h = panes(scene);
    settingsOf(scene);
    const parts = conversationParts(scene.bench.index, scene.files, NO_REDACTION).length;
    const count = parts.toLocaleString('en-US');
    // Four steps and a save: 48 passages have a vector and are in the saved graph; one more step puts 16 beside it.
    await scene.bench.embedSteps(4);
    scene.bench.embedding.save();
    await scene.bench.embedSteps(1);
    savedAt(scene, WORKER_NOW + 10_000);
    // The engine's count of the passages without a vector is a join over every vector: a pane's reading that
    // called it would fail here.
    const index = openSearchIndex({ directory: null });
    const reader = openSemanticReader({ index, service: null, graphDirectory: join(scene.scratch, 'no-graph'), dependencies: { files: scene.meaning.files } });
    const engine = Object.getPrototypeOf(reader);
    reader.close(); index.close();
    const counting = engine.unembedded;
    assert.equal(typeof counting, 'function');
    let counted = 0;
    engine.unembedded = function unembedded() { counted += 1; throw new Error('the pane\'s reading counted the passages without a vector'); };
    let embedding;
    try {
      // The worker's doing at its last renewal, made through the catalogue's own method: the scene's clock stands still.
      assert.equal(scene.bench.index.catalogue.renewLease('worker-one', WORKER_NOW + 38_000, 'embedding'), true);
      embedding = await facts(h);
    } finally {
      engine.unembedded = counting;
    }
    assert.equal(counted, 0);
    // The record is of the worker's last count, which it made when it adopted the model: it says no more
    // embedded than that, whatever was embedded since.
    assert.deepEqual(recordOf(scene), { complete: false, unembedded: parts, countedAt: WORKER_NOW, failure: null });
    assert.equal(embedding.facts.Meaning, `${count} of ${count} passages not embedded 40s ago · ${MODEL} · graph of 48 vectors saved 30s ago · 16 not in it yet`);
    assert.deepEqual(rowsOf(embedding.wide), [`  Meaning  ${count} of ${count} passages not embedded 40s ago · ${MODEL}`, '           · graph of 48 vectors saved 30s ago · 16 not in it yet']);
    assert.deepEqual(rowsOf(embedding.narrow), [`  Meaning  ${count} of ${count} passages not embedded 40s ago`, `           · ${MODEL}`, '           · graph of 48 vectors saved 30s ago', '           · 16 not in it yet']);
    assert.equal(embedding.facts.Worker, `this session's worker holds the lease (pid ${process.pid}) · embedding · lease renewed 2s ago`);
    assert.equal(embedding.facts.Error, undefined);
    // Complete: every passage has a vector, and the stop's save holds them all.
    await scene.bench.embed();
    scene.bench.embedding.save();
    savedAt(scene, WORKER_NOW - 140_000);
    assert.deepEqual(recordOf(scene), { complete: true, unembedded: 0, countedAt: WORKER_NOW, failure: null });
    const complete = await facts(h);
    assert.equal(complete.facts.Meaning, `${count} passages embedded · ${MODEL} · graph of ${count} vectors saved 3m ago`);
    assert.deepEqual(rowsOf(complete.wide), [`  Meaning  ${count} passages embedded · ${MODEL}`, `           · graph of ${count} vectors saved 3m ago`]);
    assert.deepEqual(rowsOf(complete.narrow), [`  Meaning  ${count} passages embedded`, `           · ${MODEL}`, `           · graph of ${count} vectors saved 3m ago`]);
    // Text is put after the count that found nothing left: the record is not complete, its count is of before.
    // Made through the catalogue's own method, as the worker's transaction that puts text makes it.
    scene.bench.index.catalogue.holding('worker-one', () => scene.bench.index.catalogue.setEmbeddingIncomplete());
    assert.deepEqual(recordOf(scene), { complete: false, unembedded: 0, countedAt: WORKER_NOW, failure: null });
    const changed = await facts(h);
    assert.equal(changed.facts.Meaning, `0 of ${count} passages not embedded 40s ago · not counted again since a change · ${MODEL} · graph of ${count} vectors saved 3m ago`);
    assert.deepEqual(rowsOf(changed.wide), [`  Meaning  0 of ${count} passages not embedded 40s ago · not counted again since a change`, `           · ${MODEL} · graph of ${count} vectors saved 3m ago`]);
    // Complete with passages that cannot be embedded: a record made through the catalogue's own method, since
    // the fixture has no such passage.
    scene.bench.index.catalogue.holding('worker-one', () => scene.bench.index.catalogue.setEmbeddingCount(3, WORKER_NOW + 20_000, true, 'worker-one'));
    const cannot = await facts(h);
    assert.equal(cannot.facts.Meaning, `embedding complete · 3 of ${count} passages cannot be embedded · ${MODEL} · graph of ${count} vectors saved 3m ago`);
    assert.deepEqual(rowsOf(cannot.wide), [`  Meaning  embedding complete · 3 of ${count} passages cannot be embedded`, `           · ${MODEL} · graph of ${count} vectors saved 3m ago`]);
    assert.deepEqual(rowsOf(cannot.narrow), ['  Meaning  embedding complete', `           · 3 of ${count} passages cannot be embedded`, `           · ${MODEL}`, `           · graph of ${count} vectors saved 3m ago`]);
    // The text outside the terminal interface says what the pane says.
    await h.command('', { ...h.ctx, mode: 'print', hasUI: false });
    assert.ok(h.written.at(-1).split('\n').includes(`Meaning: ${cannot.facts.Meaning}`), h.written.at(-1));
    assert.equal(scene.service.queries().length, 0, 'no pane asked the embedding service a question');
  });
});

test('a failure of embedding that stands: an Error fact in the pane\'s form and the title attention; cleared, both are gone', async () => {
  await withScene(async (scene) => {
    const h = panes(scene);
    settingsOf(scene);
    const count = conversationParts(scene.bench.index, scene.files, NO_REDACTION).length.toLocaleString('en-US');
    await scene.bench.embedSteps(4);
    scene.bench.embedding.save();
    savedAt(scene, WORKER_NOW + 10_000);
    // The worker's record of a failed request, written as the worker writes it, through the catalogue's own method.
    const { catalogue } = scene.bench.index;
    catalogue.holding('worker-one', () => catalogue.setEmbeddingFailure({ at: WORKER_NOW - 80_000, text: 'the embedding service answered with status 503' }));
    const failing = await facts(h);
    assert.deepEqual(Object.keys(failing.facts), ['Error', 'State', 'Indexes', 'Indexed', 'Waiting', 'Meaning', 'Worker', 'Index']);
    assert.equal(failing.facts.Error, 'embedding failed 2m ago: the embedding service answered with status 503');
    assert.equal(failing.wide[0].endsWith(' attention ──'), true);
    assert.equal(failing.narrow[0].endsWith(' attention ──'), true);
    assert.equal(failing.facts.Meaning, `${count} of ${count} passages not embedded 40s ago · ${MODEL} · graph of 48 vectors saved 30s ago`);
    assert.equal(failing.details[1], 'Session index: attention');
    assert.equal(failing.details[2], 'Error: embedding failed 2m ago: the embedding service answered with status 503');
    // The worker clears its record when a request succeeds.
    catalogue.holding('worker-one', () => catalogue.setEmbeddingFailure(null));
    const cleared = await facts(h);
    assert.equal(cleared.facts.Error, undefined);
    assert.equal(cleared.wide[0].endsWith(' on · global ──'), true);
    assert.equal(cleared.facts.Meaning, failing.facts.Meaning);
  });
});
