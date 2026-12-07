// The fact `Meaning` of the status pane /session-index: its words in every state of the search by meaning, from
// catalogues and indices that a real worker and a scripted embedding service made; the count is the worker's
// record and nothing is counted when the pane opens; the text outside the terminal interface says the same.
import assert from 'node:assert/strict';
import { chmodSync, mkdirSync, readdirSync, rmSync, utimesSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import test from 'node:test';
import { SEARCH_SETTINGS_FILE, openSearchIndex, openSemanticReader } from '@ponygirls/pi-search';
import { GRAPH_DIRECTORY } from '../src/embedding.ts';
import { meaningState } from '../src/meaning-state.ts';
import { SWITCH_FILE } from '../src/settings.ts';
import { withScene } from './hybrid-support.ts';
import { conversationParts, writeSettings } from './meaning-support.ts';
import { readMeaning } from '../src/meaning-state.ts';
import { NARROW, WIDE, factsOf, harness, listing } from './pane-support.mjs';
import { NO_REDACTION, holdingBench } from './support.ts';

const ON = JSON.stringify({ version: 2, enabled: true });
/** The clock of the scene's worker, which no test moves, and the clock of a pane that reads 40 s later. */
const WORKER_NOW = 1_000_000;
const LATER_MILLISECONDS = 40_000;
const MODEL = 'model scripted/model, 256 wide';
const NOTHING = 'mode hybrid has nothing to rank with yet';
const OFF = 'off · no embedding service in the search settings';

/** The panes over the scene's index, in a session that has the switch on and whose worker is the scene's. */
const panes = scene => panesReading(scene, readMeaning);
/** The same, with the search by meaning read through `meaning`. */
function panesReading(scene, meaning) {
  const cwd = join(scene.scratch, 'pane-project');
  mkdirSync(cwd, { recursive: true });
  writeFileSync(join(scene.corpus.agentDirectory, SWITCH_FILE), ON);
  const h = harness({ agentDir: scene.corpus.agentDirectory, cwd, root: scene.root, clock: { now: () => WORKER_NOW + LATER_MILLISECONDS }, meaning });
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
/** The state of the confirmed mockup's third picture, as the function of the search by meaning would give it. */
const MOCKUP = {
  service: true, unavailable: null, chunks: 339_004,
  model: { name: 'nomic-embed-text-v1.5', revision: 'r1', dimensions: 768, adoptedAt: WORKER_NOW },
  graph: { saved: { generation: 7, vectors: 208_896, bytes: 641_728_512 }, savedAt: WORKER_NOW, unusable: null, newer: 2_504, lacking: 0 },
  recorded: { complete: false, changes: 0, unembedded: 127_604, countedAt: WORKER_NOW, failure: null }, completeThroughout: false,
};
const HOUR = 3_600_000;
/** Runs `body` while the named methods of the engine's semantic reader throw: a reading that calls one fails.
 *  `unembedded` is the engine's count of the passages without a vector, a join over every vector; `status` counts
 *  the vectors newer than the mapped graph, which without a mapped graph is every vector too. */
async function forbidding(scene, methods, body) {
  const index = openSearchIndex({ directory: null });
  const reader = openSemanticReader({ index, service: null, graphDirectory: join(scene.scratch, 'no-graph'), dependencies: { files: scene.meaning.files } });
  const engine = Object.getPrototypeOf(reader);
  reader.close(); index.close();
  const landed = methods.map((name) => { assert.equal(typeof engine[name], 'function', name); return [name, engine[name]]; });
  const called = [];
  for (const [name] of landed) engine[name] = function forbidden() { called.push(name); throw new Error(`the pane's reading called the engine's ${name}`); };
  try {
    const result = await body();
    assert.deepEqual(called, []);
    return result;
  } finally {
    for (const [name, method] of landed) engine[name] = method;
  }
}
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
    const before = await forbidding(scene, ['unembedded', 'status'], () => facts(h));
    assert.equal(before.facts.Meaning, `${count} passages · how many have a vector is not counted yet · ${NOTHING}`);
    assert.deepEqual(rowsOf(before.wide), [`  Meaning  ${count} passages · how many have a vector is not counted yet`, `           · ${NOTHING}`]);
    assert.deepEqual(rowsOf(before.narrow), [`  Meaning  ${count} passages`, '           · how many have a vector is not counted yet', `           · ${NOTHING}`]);
    // Three steps: the model is adopted, the passages without a vector are counted, and no graph is saved yet.
    await scene.bench.embedSteps(3);
    assert.deepEqual(recordOf(scene), { complete: false, unembedded: parts, countedAt: WORKER_NOW, failure: null });
    // No file of a graph is on disk: the reader's status, which would count every vector, is not asked.
    const adopted = await forbidding(scene, ['unembedded', 'status'], () => facts(h));
    assert.equal(adopted.facts.Meaning, `${count} passages · ${count} not embedded 40s ago · ${NOTHING}`);
    assert.deepEqual(rowsOf(adopted.wide), [`  Meaning  ${count} passages · ${count} not embedded 40s ago · ${NOTHING}`]);
    assert.deepEqual(rowsOf(adopted.narrow), [`  Meaning  ${count} passages · ${count} not embedded 40s ago`, `           · ${NOTHING}`]);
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
    // The worker's doing at its last renewal, made through the catalogue's own method: the scene's clock stands still.
    assert.equal(scene.bench.index.catalogue.renewLease('worker-one', WORKER_NOW + 38_000, 'embedding'), true);
    const embedding = await forbidding(scene, ['unembedded'], () => facts(h));
    // The record is of the worker's last count, which it made when it adopted the model: it says no more
    // embedded than that, whatever was embedded since.
    assert.deepEqual(recordOf(scene), { complete: false, unembedded: parts, countedAt: WORKER_NOW, failure: null });
    assert.equal(embedding.facts.Meaning, `${count} passages · ${count} not embedded 40s ago · ${MODEL} · graph of 48 vectors saved 30s ago · 16 not in it yet`);
    assert.deepEqual(rowsOf(embedding.wide), [`  Meaning  ${count} passages · ${count} not embedded 40s ago · ${MODEL}`, '           · graph of 48 vectors saved 30s ago · 16 not in it yet']);
    assert.deepEqual(rowsOf(embedding.narrow), [`  Meaning  ${count} passages · ${count} not embedded 40s ago`, `           · ${MODEL}`, '           · graph of 48 vectors saved 30s ago', '           · 16 not in it yet']);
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
    // The worker says "not complete", removes text and says "complete" again while a reading maps the graph: the
    // record says "complete" when the reading ends, but the passages it counted are not those of that record.
    // The fact then gives the passages and the record's dated count apart, and no figure of both.
    const { catalogue } = scene.bench.index;
    let turns = 0;
    const completedAgain = { ...scene.meaning, files: { ...scene.meaning.files, size: (path) => {
      if (turns === 0) catalogue.holding('worker-one', () => { catalogue.setEmbeddingIncomplete(); catalogue.setEmbeddingCount(0, WORKER_NOW, true, 'worker-one'); });
      turns += 1;
      return scene.meaning.files.size(path);
    } } };
    const between = await meaningState(scene.root, completedAgain);
    assert.deepEqual([turns > 0, between.recorded.complete, between.recorded.unembedded, between.completeThroughout], [true, true, 0, false]);
    turns = 0;
    const again = await facts(panesReading(scene, () => meaningState(scene.root, completedAgain)));
    assert.equal(again.facts.Meaning, `${count} passages · 0 not embedded 40s ago · ${MODEL} · graph of ${count} vectors saved 3m ago`);
    assert.equal((await meaningState(scene.root, scene.meaning)).completeThroughout, true);
    // The worker says "not complete", as it does before it puts text, while a reading maps the graph: the
    // reading has the later record, and the pane does not say `embedded` of passages that were put meanwhile.
    let said = 0;
    const meanwhile = { ...scene.meaning, files: { ...scene.meaning.files, size: (path) => {
      if (said === 0) scene.bench.index.catalogue.holding('worker-one', () => scene.bench.index.catalogue.setEmbeddingIncomplete());
      said += 1;
      return scene.meaning.files.size(path);
    } } };
    const during = await meaningState(scene.root, meanwhile);
    assert.deepEqual([said > 0, during.recorded.complete, during.recorded.unembedded], [true, false, 0]);
    // Text is put after the count that found nothing left: the record is not complete, its count is of before.
    // Made through the catalogue's own method, as the worker's transaction that puts text makes it.
    scene.bench.index.catalogue.holding('worker-one', () => scene.bench.index.catalogue.setEmbeddingIncomplete());
    assert.deepEqual(recordOf(scene), { complete: false, unembedded: 0, countedAt: WORKER_NOW, failure: null });
    const changed = await facts(h);
    assert.equal(changed.facts.Meaning, `${count} passages · 0 not embedded 40s ago · ${MODEL} · graph of ${count} vectors saved 3m ago`);
    assert.deepEqual(rowsOf(changed.wide), [`  Meaning  ${count} passages · 0 not embedded 40s ago · ${MODEL}`, `           · graph of ${count} vectors saved 3m ago`]);
    // Complete with passages that cannot be embedded: a record made through the catalogue's own method, since
    // the fixture has no such passage.
    scene.bench.index.catalogue.holding('worker-one', () => scene.bench.index.catalogue.setEmbeddingCount(3, WORKER_NOW + 20_000, true, 'worker-one'));
    const cannot = await facts(h);
    assert.equal(cannot.facts.Meaning, `embedding complete · ${count} passages · 3 could not be embedded 20s ago · ${MODEL} · graph of ${count} vectors saved 3m ago`);
    assert.deepEqual(rowsOf(cannot.wide), [`  Meaning  embedding complete · ${count} passages · 3 could not be embedded 20s ago`, `           · ${MODEL} · graph of ${count} vectors saved 3m ago`]);
    assert.deepEqual(rowsOf(cannot.narrow), [`  Meaning  embedding complete · ${count} passages`, '           · 3 could not be embedded 20s ago', `           · ${MODEL}`, `           · graph of ${count} vectors saved 3m ago`]);
    // The text outside the terminal interface says what the pane says.
    await h.command('', { ...h.ctx, mode: 'print', hasUI: false });
    assert.ok(h.written.at(-1).split('\n').includes(`Meaning: ${cannot.facts.Meaning}`), h.written.at(-1));
    assert.equal(scene.service.queries().length, 0, 'no pane asked the embedding service a question');
    // The file of the saved graph is gone: nothing can be mapped, and the reader's status, which would count
    // every vector of the complete index, is not asked.
    rmSync(join(scene.root, GRAPH_DIRECTORY), { recursive: true });
    const gone = await forbidding(scene, ['unembedded', 'status'], () => facts(h));
    assert.equal(gone.facts.Meaning, `embedding complete · ${count} passages · 3 could not be embedded 20s ago · ${NOTHING}`);
  });
});

test('session files are removed between the worker\'s count and the pane\'s opening: the passages of now and the count of then stand apart', async () => {
  await withScene(async (scene) => {
    const h = panes(scene);
    settingsOf(scene);
    const parts = conversationParts(scene.bench.index, scene.files, NO_REDACTION).length;
    await scene.bench.embedSteps(3);
    assert.deepEqual(recordOf(scene), { complete: false, unembedded: parts, countedAt: WORKER_NOW, failure: null });
    const directory = dirname(scene.corpus.mainPath('--p4--', 'large-0'));
    const large = readdirSync(directory).filter(name => name.includes('large-'));
    assert.ok(large.length > 0);
    for (const name of large) rmSync(join(directory, name));
    await scene.bench.pass('everything');
    const now = (await meaningState(scene.root, scene.meaning)).chunks;
    assert.ok(now > 0 && now < parts, `${now} of ${parts}`);
    assert.deepEqual(recordOf(scene), { complete: false, unembedded: parts, countedAt: WORKER_NOW, failure: null });
    const shown = await facts(h);
    assert.equal(shown.facts.Meaning, `${now} passages · ${parts} not embedded 40s ago · ${NOTHING}`);
    assert.deepEqual(rowsOf(shown.wide), [`  Meaning  ${now} passages · ${parts} not embedded 40s ago · ${NOTHING}`]);
  });
});

test('the settings pane reads the catalogue alone: nothing of the search by meaning is asked for, and the conversation index is not opened', async () => {
  await withScene(async (scene) => {
    let read = 0;
    const h = panesReading(scene, async () => { read += 1; return null; });
    settingsOf(scene);
    const open = async () => {
      const { showing } = await h.settings();
      await h.close(showing);
      await h.command('settings', { ...h.ctx, mode: 'print', hasUI: false });
    };
    await open();
    assert.deepEqual([read, h.asked.length, h.asked.every(asked => asked.meaning === false)], [0, 2, true]);
    await h.status([WIDE]);
    assert.deepEqual([read, h.asked.at(-1).meaning], [1, true]);
    // With the real reading, over an index whose conversation directory is there and empty, as a worker leaves it
    // that stops between making the directory and opening the index in it: the settings pane makes nothing there.
    const root = join(scene.scratch, 'second-index');
    const made = holdingBench({ root, agentDirectory: scene.corpus.agentDirectory });
    await made.pass('everything');
    made.close();
    const conversation = join(root, 'conversation');
    rmSync(conversation, { recursive: true });
    mkdirSync(conversation);
    chmodSync(conversation, 0o700);
    const real = harness({ agentDir: scene.corpus.agentDirectory, cwd: join(scene.scratch, 'pane-project'), root, clock: { now: () => WORKER_NOW + LATER_MILLISECONDS } });
    real.state.half = { offered: true, setting: 'everything', worker: null, ended: null };
    // A reading of a catalogue that no process has open leaves its two files beside it: made here, before the look.
    await real.command('settings', { ...real.ctx, mode: 'print', hasUI: false });
    const before = listing(root);
    const { showing } = await real.settings();
    await real.close(showing);
    await real.command('settings', { ...real.ctx, mode: 'print', hasUI: false });
    assert.equal(real.asked.length, 3);
    assert.deepEqual(listing(root), before);
    assert.deepEqual(readdirSync(conversation), []);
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
    assert.equal(failing.facts.Meaning, `${count} passages · ${count} not embedded 40s ago · ${MODEL} · graph of 48 vectors saved 30s ago`);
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

test('the mockup\'s figures at any age, and the words that the scene\'s worker does not come to: over a state that the test gives', async () => {
  await withScene(async (scene) => {
    let state = MOCKUP, now = WORKER_NOW + LATER_MILLISECONDS;
    const cwd = join(scene.scratch, 'pane-project');
    mkdirSync(cwd, { recursive: true });
    writeFileSync(join(scene.corpus.agentDirectory, SWITCH_FILE), ON);
    const h = harness({ agentDir: scene.corpus.agentDirectory, cwd, root: scene.root, clock: { now: () => now }, meaning: async () => { if (state instanceof Error) throw state; return state; } });
    h.state.half = { offered: true, setting: 'everything', worker: process.pid, ended: null };
    const model = 'model nomic-embed-text-v1.5, 768 wide';
    // The mockup's third state: two lines at 100 columns, a segment a line at 60.
    const mockup = await facts(h);
    assert.deepEqual(rowsOf(mockup.wide), [`  Meaning  339,004 passages · 127,604 not embedded 40s ago · ${model}`, '           · graph of 208,896 vectors saved 40s ago · 2,504 not in it yet']);
    assert.deepEqual(rowsOf(mockup.narrow), ['  Meaning  339,004 passages · 127,604 not embedded 40s ago', `           · ${model}`, '           · graph of 208,896 vectors saved 40s ago', '           · 2,504 not in it yet']);
    // The same after 59 minutes, after 2 hours 13 minutes and after 3 days 5 hours: the same lines, an age in one unit.
    for (const [later, age] of [[59 * 60_000 + 59_000, '59m ago'], [2 * HOUR + 13 * 60_000, '2h ago'], [77 * HOUR, '3d ago']]) {
      now = WORKER_NOW + later;
      const aged = await facts(h);
      assert.deepEqual(rowsOf(aged.wide), [`  Meaning  339,004 passages · 127,604 not embedded ${age} · ${model}`, `           · graph of 208,896 vectors saved ${age} · 2,504 not in it yet`]);
      assert.deepEqual(rowsOf(aged.narrow), [`  Meaning  339,004 passages · 127,604 not embedded ${age}`, `           · ${model}`, `           · graph of 208,896 vectors saved ${age}`, '           · 2,504 not in it yet']);
    }
    now = WORKER_NOW + LATER_MILLISECONDS;
    // A model's name of more than 24 characters is cut.
    state = { ...MOCKUP, model: { ...MOCKUP.model, name: 'organisation/a-very-long-embedding-model-name-v2' } };
    assert.equal((await facts(h)).facts.Meaning, '339,004 passages · 127,604 not embedded 40s ago · model organisation/a-very-lon…, 768 wide · graph of 208,896 vectors saved 40s ago · 2,504 not in it yet');
    // The file of the saved graph could not be told: no age.
    state = { ...MOCKUP, graph: { ...MOCKUP.graph, savedAt: null } };
    assert.equal((await facts(h)).facts.Meaning, `339,004 passages · 127,604 not embedded 40s ago · ${model} · graph of 208,896 vectors saved · 2,504 not in it yet`);
    // A saved graph that cannot be used: nothing to rank with, and why.
    state = { ...MOCKUP, graph: { saved: null, savedAt: null, unusable: 'another-graph', newer: 211_400, lacking: 207_304 } };
    assert.equal((await facts(h)).facts.Meaning, `339,004 passages · 127,604 not embedded 40s ago · ${NOTHING} · ${model} · the saved graph cannot be used (another-graph)`);
    // The service cannot be asked as the adopted model: the function's reason in the place of what stands in the way.
    state = { ...MOCKUP, unavailable: 'the embedding service answers as another model than the index adopted', graph: null };
    assert.equal((await facts(h)).facts.Meaning, `339,004 passages · 127,604 not embedded 40s ago · the embedding service answers as another model than the index adopted · ${model}`);
    // The reading of the search by meaning throws: the other facts stand, and this one says so.
    state = new Error('the conversation index is locked');
    const failed = await facts(h);
    assert.deepEqual(Object.keys(failed.facts), ['State', 'Indexes', 'Indexed', 'Waiting', 'Meaning', 'Worker', 'Index']);
    assert.equal(failed.facts.Meaning, 'could not be read · the conversation index is locked');
  });
});

test('the service serves another model than the index adopted: the worker\'s one failed request is an Error until it has adopted the model; then no words of their own, the fact reads as embedding under the adopted one', async () => {
  await withScene(async (scene) => {
    const h = panes(scene);
    settingsOf(scene);
    const count = conversationParts(scene.bench.index, scene.files, NO_REDACTION).length.toLocaleString('en-US');
    await scene.bench.embedSteps(4);
    scene.bench.embedding.save();
    savedAt(scene, WORKER_NOW);
    assert.equal((await facts(h)).facts.Meaning, `${count} passages · ${count} not embedded 40s ago · ${MODEL} · graph of 48 vectors saved 40s ago`);
    scene.service.revision = 'r2';
    // The worker's next request is answered as another model: that request fails, and the worker records it.
    await scene.bench.embedSteps(1);
    const noticed = await facts(h);
    assert.equal(noticed.facts.Error, 'embedding failed 40s ago: the embedding service answers as another model than the one the index adopted');
    assert.equal(noticed.facts.Meaning, `${count} passages · ${count} not embedded 40s ago · ${MODEL} · graph of 48 vectors saved 40s ago`);
    // Its next step adopts the model that the service serves and counts: the saved graph is of the other model,
    // and the fact reads as it does for any index that embeds under its adopted model with no graph saved yet.
    await scene.bench.embedSteps(1);
    assert.deepEqual(recordOf(scene), { complete: false, unembedded: Number(count), countedAt: WORKER_NOW, failure: null });
    const again = await facts(h);
    assert.equal(again.facts.Error, undefined);
    assert.equal(again.facts.Meaning, `${count} passages · ${count} not embedded 40s ago · ${NOTHING} · ${MODEL}`);
    assert.equal(again.wide[0].endsWith(' on · global ──'), true);
  });
});
