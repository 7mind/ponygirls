// The worker's embedding of the conversation: only with a service and only under the lease, after what was
// appended is indexed, in steps between which it hears a stop; a restart, a lost lease, a change of the model, a
// retired file, a service that fails and settings that change. The embedding service is the scripted one,
// asked by the engine's own client.
import assert from 'node:assert/strict';
import { existsSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import test from 'node:test';
import { BACKOFF_FIRST_MILLISECONDS, SEARCH_SETTINGS_FILE, nodeGraphFiles, nodeSearchSettingsDependencies, readSearchSettings, type GraphFiles } from '@ponygirls/pi-search';
import { COUNT_INTERVAL_MILLISECONDS, GRAPH_DIRECTORY, STEP_BUDGET, STEP_MILLISECONDS, STEP_VECTORS, type Embedding } from '../src/embedding.ts';
import { Indexer, LEASE_EXPIRY_MILLISECONDS, LIMITS, PASS_INTERVAL_MILLISECONDS, TIMES, type Control, type Step } from '../src/indexer.ts';
import { meaningState } from '../src/meaning-state.ts';
import { ALL, againstOracle, ranked, withScene, type Scene } from './hybrid-support.ts';
import { clientOf, conversationParts, writeSettings, vectorsNow } from './meaning-support.ts';
import { ACTIVITY_WORD } from './recall-support.ts';
import { STOP_GRACE_MILLISECONDS } from '../src/worker-host.ts';
import { openSessionIndex } from '../src/session-index.ts';
import { ManualClock, NO_REDACTION, OWN_DIRECTORY, append, bench, user, write, type Bench } from './support.ts';

const START = 2_000_000;
const sorted = (texts: readonly string[]): string[] => [...texts].sort();

/** A worker's loop whose sleeps move the clock, until `stop` says so at a sleep. */
function runOf(worker: Bench, clock: ManualClock, stop: () => boolean): { run: Promise<void>; halt(): void } {
  let stopped = false;
  let sleeps = 0;
  const control: Control = {
    setting: () => 'everything', stopped: () => stopped,
    sleep: async (milliseconds) => {
      sleeps += 1;
      assert.ok(sleeps < 500, 'the worker came to what the test waits for');
      if (stop()) stopped = true;
      clock.advance(milliseconds);
      await Promise.resolve();
    },
  };
  return { run: worker.indexer.run(control), halt: () => { stopped = true; } };
}
const sources = (scene: Scene) => ({ configured: () => Promise.resolve(scene.configuration), service: clientOf });
const documentsOf = (scene: Scene, revision: string): string[] => scene.service.asked.flatMap((asked) => asked.kind === 'documents' && asked.revision === revision ? asked.texts : []);
const graphFiles = (scene: Scene): string[] => { try { return readdirSync(join(scene.root, GRAPH_DIRECTORY)); } catch { return []; } };

test('the constants of the embedding: a step of at most 4,096 vectors and 5 s, which is a renewal of the lease and half of a stop\'s grace; a count at the pace of the graph\'s saves; a graph of its own directory', () => {
  assert.deepEqual([STEP_VECTORS, STEP_MILLISECONDS, STEP_BUDGET, COUNT_INTERVAL_MILLISECONDS, GRAPH_DIRECTORY], [4_096, 5_000, { vectors: 4_096, milliseconds: 5_000 }, 60_000, 'conversation-graph']);
  assert.ok(STEP_MILLISECONDS === TIMES.leaseRenewal && 2 * STEP_MILLISECONDS <= STOP_GRACE_MILLISECONDS);
});

test('without a service a worker embeds nothing, asks nothing and makes no directory; with one it embeds every part of the conversation, each once, and nothing of the activity, only after it has indexed, and says so in the lease', async () => {
  await withScene(async (scene) => {
    const { service, root, corpus, files } = scene;
    scene.bench.indexer.release();
    const clock = new ManualClock(START);
    const without = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'without' });
    try {
      await runOf(without, clock, () => true).run;
      assert.ok(!without.steps.includes('embedded') && service.asked.length === 0 && !existsSync(join(root, GRAPH_DIRECTORY)));
      assert.deepEqual({ ...without.index.catalogue.embedding(), changes: 0 }, { changes: 0, complete: false, unembedded: null, countedAt: null, failure: null });
    } finally {
      without.close();
    }

    const doing = new Set<string>();
    const steps: Step[] = [];
    append(files[0]!.path, [user(300, 'bravo charlie of the second look')]);
    const times = { ...TIMES, leaseRenewal: 1_000 };
    const worker = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'with', times, embedding: sources(scene), observe: (step) => { steps.push(step); doing.add(worker.index.catalogue.lease()!.doing); } });
    try {
      // Each request takes the service as long as a renewal of the lease: the worker's word in the lease is written then.
      service.coming = () => { clock.advance(times.leaseRenewal); };
      await runOf(worker, clock, () => worker.index.catalogue.embedding().complete).run;
      const parts = conversationParts(worker.index, files, NO_REDACTION);
      assert.deepEqual(sorted(service.documents()), sorted(parts.map((part) => part.text)), 'every part of the conversation, each once');
      assert.ok(!service.documents().some((text) => text.includes(ACTIVITY_WORD)), 'no thinking, tool call or tool result');
      assert.ok(steps.indexOf('conversation-put') >= 0 && steps.indexOf('conversation-put') < steps.indexOf('embedded'), 'what was appended is put before the first step');
      assert.ok(doing.has('embedding'));
      assert.equal(worker.index.catalogue.lease(), null, 'the lease is given back');
      assert.equal(graphFiles(scene).length, 1, 'a graph is saved');
      const state = await meaningState(root, scene.meaning);
      assert.deepEqual([state!.chunks, await vectorsNow(root, scene.meaning), state!.graph!.saved!.vectors, state!.recorded.complete], [parts.length, parts.length, parts.length, true]);
      // Nothing is left: a worker that runs on makes no step and no request.
      const asked = service.asked.length;
      const rests = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'rests', embedding: sources(scene) });
      try {
        let sleeps = 0;
        await runOf(rests, clock, () => (sleeps += 1) > 6).run;
        // The writer it opened looks once whether the model is still the one adopted, and finds nothing to embed.
        assert.deepEqual(service.asked.slice(asked).map((made) => made.kind), ['manifest']);
        assert.equal(rests.steps.filter((step) => step === 'embedded').length, 2, 'the step that adopts and the step that finds nothing left; none after them');
      } finally {
        rests.close();
      }
    } finally {
      worker.close();
    }
  });
});

test('a worker that does not hold the lease embeds nothing', async () => {
  await withScene(async (scene) => {
    const { service, root, corpus } = scene;
    const clock = new ManualClock(START);
    const waiting = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'waiting', times: { ...TIMES, leaseExpiry: Number.MAX_SAFE_INTEGER }, embedding: sources(scene) });
    try {
      let sleeps = 0;
      await runOf(waiting, clock, () => (sleeps += 1) > 5).run;
      assert.ok(sleeps > 5 && !waiting.indexer.holding);
      assert.deepEqual([service.asked.length, waiting.steps.length, existsSync(join(root, GRAPH_DIRECTORY))], [0, 0, false]);
    } finally {
      waiting.close();
    }
  });
});

test('what is appended while the worker embeds is indexed at the next look, before another step is spent on vectors', async () => {
  await withScene(async (scene) => {
    const { service, root, corpus, files } = scene;
    scene.bench.indexer.release();
    const clock = new ManualClock(START);
    const steps: Step[] = [];
    let appendedAt = -1;
    const worker = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'worker', embedding: sources(scene), observe: (step) => steps.push(step) });
    try {
      service.coming = (asked) => {
        if (asked.kind !== 'documents' || appendedAt >= 0 || service.documents().length < 48) return;
        append(files[1]!.path, [user(400, 'delta echo appended while the worker embedded')]);
        // The time between two looks is over when this request is answered.
        clock.advance(PASS_INTERVAL_MILLISECONDS);
        appendedAt = steps.length;
      };
      await runOf(worker, clock, () => worker.index.catalogue.embedding().complete).run;
      const after = steps.slice(appendedAt);
      assert.equal(after[0], 'embedded', 'the step whose request was out');
      const nextStep = after.indexOf('embedded', 1);
      const put = after.indexOf('conversation-put');
      assert.ok(put > 0 && put < nextStep, `the appended text was put before the next step: ${after.slice(0, 12).join(' ')}`);
      assert.ok(service.documents().includes('delta echo appended while the worker embedded'));
      assert.deepEqual(sorted(service.documents()), sorted(conversationParts(worker.index, files, NO_REDACTION).map((part) => part.text)));
    } finally {
      worker.close();
    }
  });
});

test('a worker that is told to stop makes no further step and saves its graph; the next one resumes from it and embeds nothing twice', async () => {
  await withScene(async (scene) => {
    const { service, root, corpus, files } = scene;
    scene.bench.indexer.release();
    const clock = new ManualClock(START);
    const first = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'first', embedding: sources(scene) });
    const parts = conversationParts(first.index, files, NO_REDACTION);
    try {
      const running = runOf(first, clock, () => false);
      // The stop comes while the third request of passages is out: that step ends, and none follows.
      service.coming = (asked) => { if (asked.kind === 'documents' && service.documents().length === 48) running.halt(); };
      await running.run;
      assert.equal(service.documents().length, 48);
      assert.equal(first.index.catalogue.lease(), null);
      const state = await meaningState(root, scene.meaning);
      assert.deepEqual([await vectorsNow(root, scene.meaning), state!.graph!.saved!.vectors, state!.graph!.saved!.generation, state!.graph!.newer, state!.recorded.complete], [48, 48, 1, 0, false], 'what was embedded is in the graph that the stop saved');
    } finally {
      first.close();
    }
    // A stop that ends a request that is out keeps nothing of it.
    const halted = new AbortController();
    const second = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'second', embedding: { ...sources(scene), halted: halted.signal } });
    try {
      const running = runOf(second, clock, () => false);
      service.coming = (asked) => { if (asked.kind === 'documents' && service.documents().length === 64) { running.halt(); halted.abort(); } };
      await running.run;
      const state = await meaningState(root, scene.meaning);
      assert.deepEqual([service.documents().length, await vectorsNow(root, scene.meaning), state!.graph!.saved!.vectors], [64, 48, 48]);
    } finally {
      second.close();
    }
    service.coming = () => {};
    const sizes: Array<number | null> = [];
    const files_: GraphFiles = { ...nodeGraphFiles(), size: (path) => { const size = nodeGraphFiles().size(path); if (path.startsWith(join(root, GRAPH_DIRECTORY))) sizes.push(size); return size; } };
    const third = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'third', embedding: { ...sources(scene), files: files_ } });
    try {
      const asked = service.documents().length;
      await runOf(third, clock, () => third.index.catalogue.embedding().complete).run;
      assert.ok(sizes.length > 0 && sizes[0] !== null && sizes[0] > 0, 'the worker opened the graph that was saved');
      assert.equal(service.documents().length - asked, parts.length - 48, 'only what had no vector was sent');
      assert.deepEqual(sorted([...new Set(service.documents())]), sorted([...new Set(parts.map((part) => part.text))]));
      const state = await meaningState(root, scene.meaning);
      assert.deepEqual([await vectorsNow(root, scene.meaning), state!.graph!.saved!.vectors, state!.graph!.saved!.generation, state!.graph!.newer], [parts.length, parts.length, 2, 0], 'the graph that this stop saved holds every vector');
      await againstOracle(scene, parts, 'the apex of applause', ALL, 'after two restarts', () => true);
    } finally {
      third.close();
    }
  });
});

test('a worker that loses the lease makes no further step, and the one that took it embeds the rest', async () => {
  await withScene(async (scene) => {
    const { service, root, corpus, files } = scene;
    scene.bench.indexer.release();
    const clock = new ManualClock(START);
    // The lease expires within the time between two looks: what ends the stepping is the renewal before a step.
    const times = { ...TIMES, leaseExpiry: 1_000, leaseRenewal: 500 };
    assert.ok(times.leaseExpiry < times.passInterval && LEASE_EXPIRY_MILLISECONDS > times.leaseExpiry);
    const second = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'second', times, embedding: sources(scene) });
    let taken = -1;
    const first = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'first', times, embedding: sources(scene) });
    try {
      service.coming = (asked) => {
        if (asked.kind !== 'documents' || taken >= 0 || service.documents().length < 32) return;
        clock.advance(times.leaseExpiry);
        assert.equal(second.indexer.acquire(), true);
        taken = first.steps.length;
      };
      // It is told to stop at its first wait after that, which comes when it has found the lease gone and cannot
      // take it back.
      await runOf(first, clock, () => taken >= 0).run;
      assert.deepEqual(first.steps.slice(taken), ['embedded'], 'only the step whose request was out when the lease went');
      assert.equal(service.documents().length, 32);
      assert.deepEqual([first.indexer.holding, second.index.catalogue.lease()!.holder, graphFiles(scene).length], [false, 'second', 0], 'it keeps no lease and saved no graph');
      service.coming = () => {};
      await runOf(second, clock, () => second.index.catalogue.embedding().complete).run;
      const parts = conversationParts(second.index, files, NO_REDACTION);
      assert.deepEqual(sorted(service.documents()), sorted(parts.map((part) => part.text)), 'nothing was embedded twice');
      await againstOracle(scene, parts, 'alpha bravo', ALL, 'after the lease changed hands', () => true);
    } finally {
      first.close();
      second.close();
    }
  });
});

test('another model at the service: everything is embedded again, by the next worker and by a worker that meets it while it runs; until then a question says what it lacks', async () => {
  await withScene(async (scene) => {
    const { service, root, corpus, files } = scene;
    await scene.bench.embed();
    scene.bench.indexer.release();
    const clock = new ManualClock(START);
    const parts = conversationParts(scene.bench.index, files, NO_REDACTION);
    assert.deepEqual(sorted(documentsOf(scene, 'r1')), sorted(parts.map((part) => part.text)));

    service.revision = 'r2';
    const next = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'next', embedding: sources(scene) });
    try {
      const said: string[] = [];
      service.coming = async (asked) => {
        if (asked.kind !== 'documents' || said.length > 0) return;
        const answer = await ranked({ ...scene, meaning: { ...scene.meaning, now: () => clock.now() } }, 'alpha', ALL, { limit: 3, offset: 0, view: null });
        said.push(answer.kind === 'refused' ? answer.reason : 'ranked');
        assert.deepEqual({ ...next.index.catalogue.embedding(), changes: 0 }, { changes: 0, complete: false, unembedded: parts.length, countedAt: START, failure: null }, 'the worker said "not complete" before it adopted the model, and counted when it had');
      };
      await runOf(next, clock, () => next.index.catalogue.embedding().complete).run;
      assert.deepEqual(said, ['mode "hybrid" has nothing to rank with yet: no graph of the vectors is saved yet; modes "words" and "literal" answer meanwhile']);
      assert.deepEqual(sorted(documentsOf(scene, 'r2')), sorted(parts.map((part) => part.text)), 'every part again, under the new model');
      const state = await meaningState(root, scene.meaning);
      assert.deepEqual([state!.model!.revision, await vectorsNow(root, scene.meaning), state!.graph!.saved!.vectors], ['r2', parts.length, parts.length]);
      await againstOracle(scene, parts, 'the apex of applause', ALL, 'under the second model', () => true);
    } finally {
      next.close();
    }

    // The model changes while a worker embeds what was appended: it holds, says why, and embeds all again.
    service.coming = () => {};
    append(files[2]!.path, Array.from({ length: 40 }, (_unused, at) => user(500 + at, `foxtrot golf appended ${at}`)));
    const failures: Array<string | null> = [];
    const running = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'running', embedding: sources(scene), observe: () => {
      const failure = running.index.catalogue.embedding().failure?.text ?? null;
      if (failures.at(-1) !== failure) failures.push(failure);
    } });
    try {
      service.coming = (asked) => { if (asked.kind === 'documents' && asked.revision === 'r2' && asked.texts.some((text) => text.startsWith('foxtrot golf appended'))) service.revision = 'r3'; };
      await runOf(running, clock, () => running.index.catalogue.embedding().complete && service.revision === 'r3').run;
      const now = conversationParts(running.index, files, NO_REDACTION);
      assert.deepEqual(failures, [null, 'the embedding service answers as another model than the one the index adopted', null], 'the failure is recorded while it lasts');
      // The first request that the third model answered was asked of the second: its vectors were refused.
      const underThird = scene.service.asked.filter((asked) => asked.kind === 'documents' && asked.revision === 'r3');
      assert.deepEqual(sorted(underThird.slice(1).flatMap((asked) => asked.texts)), sorted(now.map((part) => part.text)));
      await againstOracle(scene, now, 'ballroom fairway', ALL, 'under the third model', () => true);
    } finally {
      running.close();
    }
  });
});

test('a file that is replaced takes its vectors with its documents, and texts of other rules are embedded as other documents', async () => {
  await withScene(async (scene) => {
    const { service, root, corpus, files } = scene;
    await scene.bench.embed();
    const before = conversationParts(scene.bench.index, files, NO_REDACTION);
    const replaced = files.find((file) => file.session === 'session-8')!;
    const gone = before.filter((part) => part.path === replaced.path);
    assert.ok(gone.length > 3);
    write(replaced.path, [{ type: 'session', version: 3, id: replaced.session, timestamp: new Date(replaced.started).toISOString(), cwd: replaced.project }, user(1, 'hotel hotel written anew')]);
    const complete: boolean[] = [];
    const asked = service.documents().length;
    scene.bench.indexer.release();
    const clock = new ManualClock(START);
    const worker = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'worker', embedding: sources(scene), observe: (step) => { if (step === 'removed') complete.push(worker.index.catalogue.embedding().complete); } });
    try {
      await runOf(worker, clock, () => worker.index.catalogue.embedding().complete).run;
      assert.ok(complete.length > 0 && complete.every((said) => !said), 'the catalogue said "not complete" before a document was removed');
      const now = conversationParts(worker.index, files, NO_REDACTION);
      assert.equal(now.length, before.length - gone.length + 1);
      assert.deepEqual(service.documents().slice(asked), ['hotel hotel written anew'], 'only the new text was sent');
      const state = await meaningState(root, scene.meaning);
      assert.deepEqual([state!.chunks, await vectorsNow(root, scene.meaning), state!.recorded.unembedded], [now.length, now.length, 0], 'no vector of the old documents is counted');
      for (const query of ['alpha bravo', 'the apex of applause', 'lodging']) await againstOracle(scene, now, query, ALL, `"${query}" after a file was replaced`, () => true);
    } finally {
      worker.close();
    }
    // Other rules of redaction: every file is retired, and the parts are embedded again under their new keys.
    const other = { ...NO_REDACTION, identity: 'other-rules' };
    const again = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'again', redaction: other, embedding: sources(scene) });
    try {
      const sent = service.documents().length;
      await runOf(again, clock, () => again.index.catalogue.embedding().complete).run;
      const now = conversationParts(again.index, files, other);
      assert.deepEqual(sorted(service.documents().slice(sent)), sorted(now.map((part) => part.text)));
      const state = await meaningState(root, scene.meaning);
      assert.deepEqual([state!.chunks, await vectorsNow(root, scene.meaning)], [now.length, now.length]);
      await againstOracle({ ...scene, bench: again }, now, 'alpha bravo', ALL, 'after every file was retired', () => true);
    } finally {
      again.close();
    }
  });
});

test('a service that fails is recorded and asked again only after the engine\'s wait, by the clock; settings that cannot be read stop the embedding, and settings that name no service end it', async () => {
  await withScene(async (scene) => {
    const { service, root, corpus, files } = scene;
    scene.bench.indexer.release();
    const clock = new ManualClock(START);
    const times = { ...TIMES, passInterval: 1_000, leaseRenewal: 1_000 };
    const settings = nodeSearchSettingsDependencies();
    const read = { configured: async () => (await readSearchSettings(corpus.agentDirectory, settings)).embedding, service: clientOf, clocks: { wall: clock, work: clock } };
    writeSettings(corpus.agentDirectory, service);
    const worker = bench({ root, agentDirectory: corpus.agentDirectory, clock, holder: 'worker', times, embedding: read });
    try {
      service.failing = 503;
      const failed: number[] = [];
      service.coming = (asked) => { if (asked.kind === 'documents') failed.push(clock.now()); };
      await runOf(worker, clock, () => failed.length === 3).run;
      assert.deepEqual(failed.slice(1).map((at, place) => at - failed[place]! >= BACKOFF_FIRST_MILLISECONDS * 2 ** place), [true, true], `no request before the wait was over: ${failed.join(' ')}`);
      assert.ok(failed[2]! - failed[1]! > failed[1]! - failed[0]!, 'the wait grows');
      assert.equal(worker.index.catalogue.embedding().failure?.text, 'the embedding service answered with status 503');
      assert.equal(worker.index.catalogue.embedding().complete, false);

      // The settings become unreadable: the worker asks no service, and says why.
      service.failing = null;
      service.coming = () => {};
      writeFileSync(join(corpus.agentDirectory, SEARCH_SETTINGS_FILE), '{');
      const asked = service.asked.length;
      let sleeps = 0;
      await runOf(worker, clock, () => (sleeps += 1) > 8).run;
      assert.equal(service.asked.length, asked);
      assert.equal(worker.index.catalogue.embedding().failure?.text, 'the account\'s search settings cannot be read (not-json)');

      // They name the service again: the worker follows at its next look, embeds, and the failure is gone.
      writeSettings(corpus.agentDirectory, service);
      await runOf(worker, clock, () => worker.index.catalogue.embedding().complete).run;
      const parts = conversationParts(worker.index, files, NO_REDACTION);
      // The three requests that failed sent the same sixteen passages; each passage was embedded once.
      assert.deepEqual(sorted(service.documents().slice(48)), sorted(parts.map((part) => part.text)));
      assert.deepEqual({ ...worker.index.catalogue.embedding(), countedAt: 0, changes: 0 }, { changes: 0, complete: true, unembedded: 0, countedAt: 0, failure: null });

      // They name none: what is appended is indexed and not sent anywhere.
      rmSync(join(corpus.agentDirectory, SEARCH_SETTINGS_FILE));
      append(files[3]!.path, [user(600, 'charlie charlie after the service was taken away')]);
      const sent = service.asked.length;
      sleeps = 0;
      await runOf(worker, clock, () => (sleeps += 1) > 8).run;
      assert.equal(service.asked.length, sent);
      assert.equal(worker.index.catalogue.embedding().complete, false, 'text was put that has no vector');
      const state = await meaningState(root, { ...scene.meaning, configured: read.configured });
      assert.deepEqual([state!.service, state!.model, await vectorsNow(root, { ...scene.meaning, configured: read.configured }), state!.chunks], [false, null, null, parts.length + 1]);
    } finally {
      worker.close();
    }
  });
});

test('steps that embed nothing and say that there is more cost a step a look: between two of them the worker waits, renews its lease and hears a stop', async () => {
  await withScene(async (scene) => {
    const { root, corpus } = scene;
    scene.bench.indexer.release();
    const clock = new ManualClock(START);
    // An embedding whose steps never move, as the engine's did where the read of the chunks without a vector
    // outlasted a step's time: nothing is embedded, nothing fails, and there is always more.
    let steps = 0;
    const stuck: Embedding = {
      follow: () => Promise.resolve({ open: true, opened: false, failure: null }),
      step: () => {
        steps += 1;
        if (steps > 100) throw new Error('the worker makes step after step without a wait');
        return Promise.resolve({ kind: 'stepped', embedded: 0, more: true, failure: null, counted: null });
      },
      save: () => {}, close: () => {},
    };
    const index = openSessionIndex(root, NO_REDACTION);
    try {
      const made: Step[] = [];
      const indexer = new Indexer({
        catalogue: index.catalogue, conversation: index.conversation, activity: index.activity, redaction: NO_REDACTION, embedding: stuck, clock, resolveProject: OWN_DIRECTORY,
        observe: (step) => made.push(step), breathe: () => Promise.resolve(),
      }, { agentDirectory: corpus.agentDirectory, holder: 'stuck', pid: process.pid, times: TIMES, limits: LIMITS });
      let stopped = false;
      const sleeps: Array<{ steps: number; renewed: number }> = [];
      await indexer.run({
        setting: () => 'everything', stopped: () => stopped,
        sleep: async (milliseconds) => {
          sleeps.push({ steps, renewed: index.catalogue.lease()!.renewed });
          if (sleeps.length === 20) stopped = true;
          clock.advance(milliseconds);
          await Promise.resolve();
        },
      });
      assert.deepEqual(sleeps.map((sleep) => sleep.steps), Array.from({ length: 20 }, (_unused, at) => at + 1), 'one step, then a wait, at every look');
      assert.equal(steps, 20, 'the stop that came in a wait was heard: no step followed it');
      assert.ok(sleeps.every((sleep, at) => at === 0 || sleep.renewed - sleeps[at - 1]!.renewed === TIMES.passInterval), 'the lease was renewed at every look');
      assert.equal(index.catalogue.lease(), null);
      assert.equal(index.catalogue.embedding().complete, false, 'and the embedding is not said to be complete');
    } finally {
      index.close();
    }
  });
});
