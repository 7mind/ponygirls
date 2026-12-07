// What an answer of the mode `hybrid` claims in each state of the service, the vectors and the graph: it is a
// ranking with what it was made without, or a refusal that says why, and never an answer in another mode.
import assert from 'node:assert/strict';
import { closeSync, mkdirSync, openSync, readFileSync, writeFileSync, writeSync } from 'node:fs';
import { join } from 'node:path';
import test from 'node:test';
import { SEARCH_SETTINGS_FILE, nodeGraphFiles } from '@ponygirls/pi-search';
import { answerText } from '../src/answer-text.ts';
import { ask, QUESTION_THREAD, WALL_CLOCK } from '../src/asking.ts';
import { QUESTION_BOUND_MILLISECONDS, type Filter, type Ranked, type Refused } from '../src/question.ts';
import { answerAskedBy, WALL, type AnsweringClock } from '../src/answering.ts';
import { meaningState } from '../src/meaning-state.ts';
import { nodeMeaning } from '../src/ranked.ts';
import { againstOracle, ranked, withScene } from './hybrid-support.ts';
import { clientOf, conversationParts, writeSettings, vectorsNow } from './meaning-support.ts';
import { RECALL_FIRST_LINE } from '../../ponygirls-recall/src/answer.ts';
import { Corpus, NO_REDACTION, RUNNING, append, holdingBench, user, withScratch, write } from './support.ts';

const ALL: Filter = { project: null, session: null, after: null, before: null };
const FIRST = { limit: 5, offset: 0, view: null };
const NEVER = new AbortController().signal;
const reasonOf = (answer: Ranked | Refused): string => { assert.equal(answer.kind, 'refused'); return (answer as Refused).reason; };
const linesOf = (answer: Ranked | Refused): string[] => answerText({ kind: 'answered', answer }, 0, QUESTION_BOUND_MILLISECONDS).split('\n');
const NOT_AVAILABLE = '; modes "words" and "literal" need no embedding service';
const NOT_YET = '; modes "words" and "literal" answer meanwhile';
const NOT_RANKED = ': nothing was ranked, and mode "hybrid" is not answered in another mode';

test('without a service, with settings that cannot be read, with nothing embedded and with no saved graph, hybrid is refused with its reason and nothing is asked of any service', async () => {
  await withScene(async (scene) => {
    const { service, corpus, root } = scene;
    const none = { ...scene, meaning: { ...scene.meaning, configured: () => Promise.resolve(null) } };
    assert.equal(reasonOf(await ranked(none, 'alpha', ALL, FIRST)), `mode "hybrid" is not available: no embedding service is configured in this account's search settings${NOT_AVAILABLE}`);
    // The settings as a Node process reads them: a file that is no JSON names no service that could be asked.
    writeFileSync(join(corpus.agentDirectory, SEARCH_SETTINGS_FILE), '{');
    assert.equal(reasonOf(await ranked({ ...scene, meaning: nodeMeaning(corpus.agentDirectory, root, NEVER, () => 0) }, 'alpha', ALL, FIRST)), `mode "hybrid" is not available: the account's search settings cannot be read (not-json)${NOT_AVAILABLE}`);
    assert.equal(reasonOf(await ranked(scene, 'alpha', ALL, FIRST)), `mode "hybrid" has nothing to rank with yet: nothing of the conversation is embedded so far${NOT_YET}`);

    // Three steps: the model is adopted and two requests of passages are stored. No graph is saved yet.
    await scene.bench.embedSteps(3);
    assert.equal(service.documents().length, 32);
    assert.equal(reasonOf(await ranked(scene, 'alpha', ALL, FIRST)), `mode "hybrid" has nothing to rank with yet: no graph of the vectors is saved yet${NOT_YET}`);
    assert.deepEqual(service.asked.map((made) => made.kind), ['manifest', 'documents', 'documents'], 'no question asked the service anything');
    assert.deepEqual(linesOf(await ranked(scene, 'alpha', ALL, FIRST)), [RECALL_FIRST_LINE, `Not answered: mode "hybrid" has nothing to rank with yet: no graph of the vectors is saved yet${NOT_YET}.`]);
  });
});

test('while passages have no vector, hybrid ranks those that have one by meaning and the others by their words only, and says that the embedding is not complete with the worker\'s last count and its age', async () => {
  await withScene(async (scene) => {
    const { service, bench, files } = scene;
    await bench.embedSteps(4);
    bench.embedding.save();
    const parts = conversationParts(bench.index, files, NO_REDACTION);
    // The engine embeds in the order of the keys.
    const embedded = new Set(parts.slice(0, service.documents().length).map((part) => part.key));
    assert.equal(embedded.size, 48);
    assert.deepEqual({ ...bench.index.catalogue.embedding(), changes: 0 }, { changes: 0, complete: false, unembedded: parts.length, countedAt: 1_000_000, failure: null }, 'the worker counted when it adopted the model, and not at every step');
    const late = { ...scene, meaning: { ...scene.meaning, now: () => 1_000_000 + 95_000 } };
    let withWordsOnly = 0;
    for (const query of ['alpha bravo', 'the apex of applause', 'golf']) {
      const { expected, answers } = await againstOracle(late, parts, query, ALL, `"${query}" with ${embedded.size} of ${parts.length} vectors`, (part) => embedded.has(part.key));
      assert.equal(expected.withoutVector, parts.length - embedded.size);
      if (expected.sessions.some((session) => !embedded.has(session.key))) withWordsOnly += 1;
      for (const answer of answers) assert.deepEqual(answer.embedding, { complete: false, unembedded: parts.length, countedAgo: 95_000 });
    }
    assert.ok(withWordsOnly > 0, 'a passage without a vector was ranked by its words');
    const answer = await ranked(late, 'the apex of applause', ALL, FIRST);
    assert.ok(answer.kind === 'ranked');
    assert.deepEqual(linesOf(answer).slice(1, 5), [
      'Not read yet by the index: 1 session file, 187 bytes.',
      'Ranked by meaning and by words together (mode "hybrid"), in the conversation only: what the user and the assistant wrote and summaries of compactions.',
      `A ranking, not a count of matches: the best ${embedded.size} passages are of ${answer.sessions} sessions, each placed by its best passage; ${answer.hits.length} of them on this page. At most 100 passages are ranked.`,
      `The embedding of the conversation is not complete: ${parts.length} passages of the whole conversation, of every session and not only of those asked about, had no vector 95 s ago. A passage without a vector is ranked by its words only.`,
    ]);

    // The rest is embedded: the answer says nothing of the embedding, and every passage is ranked by meaning.
    await bench.embed();
    assert.equal(bench.index.catalogue.embedding().complete, true);
    const whole = await againstOracle(late, parts, 'the apex of applause', ALL, 'all embedded', () => true);
    assert.ok(!linesOf(whole.answers[0]!).some((line) => /embedding|vector/.test(line)));

    // Text is put, and the worker ends before a step: from before the put, the catalogue says "not complete".
    const complete: boolean[] = [];
    scene.hooks.observe = (step) => { if (step === 'conversation-put') complete.push(bench.index.catalogue.embedding().complete); };
    append(files[0]!.path, [user(200, 'hotel golf of the latecomer')]);
    await bench.pass('everything');
    assert.deepEqual(complete, [false], 'the state was written before the text was put');
    const after = await ranked(late, 'latecomer', ALL, FIRST);
    assert.ok(after.kind === 'ranked' && after.hits.slice(0, 2).some((hit) => hit.excerpt === 'hotel golf of the latecomer'), 'the passage that has no vector is found by its words');
    assert.deepEqual(after.embedding, { complete: false, unembedded: 0, countedAgo: 95_000 });
    assert.ok(linesOf(after).includes('The embedding of the conversation is not complete: 0 passages of the whole conversation, of every session and not only of those asked about, had no vector 95 s ago. A passage without a vector is ranked by its words only.'));

    // A worker of a version that does not embed takes the lease, by the statement that every version takes it by:
    // whatever it puts has no vector and it will not say so, and the catalogue says "not complete" from its taking.
    await bench.embed();
    assert.equal(bench.index.catalogue.embedding().complete, true);
    bench.indexer.release();
    assert.equal(bench.index.catalogue.embedding().complete, true, 'giving the lease back changes nothing');
    const older = holdingBench({ root: scene.root, agentDirectory: scene.corpus.agentDirectory, holder: 'a-worker-that-does-not-embed' });
    try {
      assert.equal(older.index.catalogue.embedding().complete, false);
      append(files[1]!.path, [user(201, 'charlie of the older worker')]);
      await older.pass('everything');
      older.indexer.release();
    } finally {
      older.close();
    }
    const mixed = await ranked(late, 'charlie', ALL, FIRST);
    assert.ok(mixed.kind === 'ranked' && mixed.embedding.complete === false && linesOf(mixed).some((line) => line.startsWith('The embedding of the conversation is not complete')));
    // The worker that had found it complete takes the lease back: it is complete only once it has embedded what the other put.
    assert.equal(bench.indexer.acquire(), true);
    assert.equal(bench.index.catalogue.embedding().complete, false);
    await bench.embed();
    assert.deepEqual([bench.index.catalogue.embedding().complete, service.documents().includes('charlie of the older worker')], [true, true]);
  });
});

test('a service that fails, one that does not answer in time and one that answers as another model each refuse hybrid with what happened, after one request', async () => {
  await withScene(async (scene) => {
    const { service, bench } = scene;
    await bench.embed();
    const queries = (): number => service.queries().length;

    service.failing = 500;
    let before = queries();
    assert.equal(reasonOf(await ranked(scene, 'alpha', ALL, FIRST)), `the query could not be embedded: the embedding service answered with status 500${NOT_RANKED}`);
    assert.equal(queries() - before, 1);
    service.failing = null;

    // The time a question has for the service ends while the request is out: the service answers only afterwards.
    const expiry = new AbortController();
    let release = (): void => {};
    const held = new Promise<void>((resolve) => { release = resolve; });
    service.coming = (asked) => { if (asked.kind !== 'query') return; expiry.abort(); return held; };
    before = queries();
    assert.equal(reasonOf(await ranked({ ...scene, meaning: { ...scene.meaning, expired: expiry.signal } }, 'alpha', ALL, FIRST)), `the embedding service did not answer the query within the time a question has for it${NOT_RANKED}`);
    assert.equal(queries() - before, 1);
    release();
    service.coming = () => {};

    service.revision = 'r2';
    before = queries();
    assert.equal(reasonOf(await ranked(scene, 'alpha', ALL, FIRST)), `the query could not be embedded: the embedding service answers as another model than the one the index adopted${NOT_RANKED}`);
    assert.equal(queries() - before, 1);
    service.revision = 'r1';
    assert.equal((await ranked(scene, 'alpha', ALL, FIRST)).kind, 'ranked', 'and the same question is answered when the service answers');
  });
});

test('text that is put while the query is with the service: the answer, which ranks the index as it is then, says that the embedding is not complete', async () => {
  await withScene(async (scene) => {
    const { service, bench, files } = scene;
    await bench.embed();
    assert.equal((await ranked(scene, 'fairway', ALL, FIRST) as Ranked).embedding.complete, true);
    // The service holds its reply while a session is written and the worker's look puts the new text. No step
    // follows: the passage has no vector when the reply comes and the index is ranked.
    let put = false;
    service.coming = async (asked) => {
      if (asked.kind !== 'query' || put) return;
      put = true;
      append(files[0]!.path, [user(900, 'golf was the plan')]);
      await bench.pass('everything');
    };
    const answer = await ranked(scene, 'fairway', ALL, FIRST);
    assert.ok(put && answer.kind === 'ranked');
    assert.equal(answer.embedding.complete, false, 'the catalogue said "complete" when the question began');
    assert.ok(linesOf(answer).some((line) => line.startsWith('The embedding of the conversation is not complete')));
    // The same holds where the worker has embedded the text and found the embedding complete again before the
    // question reads the catalogue a second time: both readings say "complete", and only the count of the
    // record's writes tells that the index that was ranked may have been the one between them.
    service.coming = () => {};
    await bench.embed();
    const settled = await ranked(scene, 'lodging', ALL, FIRST);
    assert.ok(settled.kind === 'ranked' && settled.embedding.complete, 'the embedding is complete before the second question');
    const before = bench.index.catalogue.embedding();
    assert.equal(before.complete, true);
    let embedded = false;
    service.coming = async (asked) => {
      if (asked.kind !== 'query' || embedded) return;
      embedded = true;
      append(files[0]!.path, [user(901, 'hotel was the plan')]);
      await bench.pass('everything');
      assert.equal(bench.index.catalogue.embedding().complete, false);
      await bench.embed();
    };
    const between = await ranked(scene, 'lodging', ALL, FIRST);
    const after = bench.index.catalogue.embedding();
    assert.ok(embedded && after.complete && after.changes > before.changes, 'the record says "complete" again, after two more writes');
    assert.ok(between.kind === 'ranked' && between.embedding.complete === false, 'and the answer does not say that the embedding was complete');
    service.coming = () => {};
    assert.equal((await ranked(scene, 'lodging', ALL, FIRST) as Ranked).embedding.complete, true, 'and a question that nothing is put under says nothing of it');
  });
});

test('the time that a question gives the service comes from the clock that the answering is given: when it fires while the request is out, the request is ended and the mode refused', async () => {
  await withScene(async (scene) => {
    const { service, bench, corpus, root } = scene;
    await bench.embed();
    writeSettings(corpus.agentDirectory, service);
    const CHECK_UNTIL = 9_000_000;
    const asked = { root, projectOf: null, checkUntil: CHECK_UNTIL, question: { kind: 'rank', query: 'alpha', agentDirectory: corpus.agentDirectory, filter: ALL, limit: 5, offset: 0, view: null, setting: 'everything', ownFile: null } } as const;
    const waits: number[] = [];
    let fire = (): void => {};
    let takenBack = 0;
    const clock: AnsweringClock = { now: () => CHECK_UNTIL - 3_000, after: (milliseconds, come) => { waits.push(milliseconds); fire = come; return () => { takenBack += 1; }; } };
    // The service has the query and does not answer; the clock then brings the end of the question's time for it.
    let release = (): void => {};
    const held = new Promise<void>((resolve) => { release = resolve; });
    service.coming = (made) => { if (made.kind !== 'query') return; fire(); return held; };
    const queries = service.queries().length;
    const answer = await answerAskedBy(asked, clock);
    assert.deepEqual(answer, { kind: 'refused', reason: `the embedding service did not answer the query within the time a question has for it${NOT_RANKED}` });
    assert.deepEqual([waits, takenBack, service.queries().length - queries], [[3_000], 1, 1], 'the wait is what is left until the question stops what it can leave; one request was made');
    release();
    // Where the clock does not fire, the same question is answered.
    service.coming = () => {};
    const answered = await answerAskedBy(asked, clock);
    assert.ok(answered.kind === 'ranked' && answered.hits.length > 0);
    assert.deepEqual([waits, takenBack], [[3_000, 3_000], 2]);
    assert.deepEqual([WALL.now() > 1_700_000_000_000, typeof WALL.after(1, () => {})], [true, 'function'], 'the question\'s process brings the host\'s clock');
  });
});

test('vectors that the saved graph does not hold: a question ranks the first 4,096 of its own sessions one by one and says how many of its own it left out, whatever other sessions have', async () => {
  await withScratch(async (scratch) => {
    const { scriptedService, configurationOf } = await import('./meaning-support.ts');
    const service = await scriptedService();
    try {
      const corpus = new Corpus(scratch);
      const [here, elsewhere] = [join(scratch, 'here'), join(scratch, 'elsewhere')];
      for (const project of [here, elsewhere]) mkdirSync(project);
      const sessionOf = (directory: string, id: string, cwd: string, texts: readonly string[]): string => {
        const path = corpus.mainPath(directory, id);
        write(path, [{ type: 'session', version: 3, id, timestamp: '2026-11-01T08:00:00.000Z', cwd }, ...texts.map((text, at) => user(at + 1, text))]);
        return path;
      };
      const numbered = (word: string, count: number, from: number): string[] => Array.from({ length: count }, (_unused, at) => `${word} number ${from + at}`);
      sessionOf('--here--', 'first', here, numbered('alpha', 30, 0));
      const growing = sessionOf('--here--', 'growing', here, ['bravo to begin with']);
      const other = sessionOf('--elsewhere--', 'other', elsewhere, numbered('charlie', 10, 0));
      const configuration = configurationOf(service, scratch);
      const root = join(scratch, 'index');
      const sources = { configured: () => Promise.resolve(configuration), service: clientOf };
      // The engine's own policy never saves here: the graph is saved once, when everything was embedded first.
      const bench = holdingBench({ root, agentDirectory: corpus.agentDirectory, embedding: { ...sources, save: { afterVectors: Number.MAX_SAFE_INTEGER, intervalMilliseconds: 0 } } });
      try {
        await bench.pass('everything');
        await bench.embed();
        const TAIL = 4_096;
        append(growing, numbered('golf', TAIL + 4, 0).map((text, at) => user(100 + at, text)));
        append(other, numbered('hotel', 50, 0).map((text, at) => user(100 + at, text)));
        await bench.pass('everything');
        await bench.embed();
        const scene = { bench, corpus, meaning: { ...sources, root, files: nodeGraphFiles(), expired: NEVER, now: () => 0 } };
        const state = await meaningState(root, scene.meaning);
        assert.deepEqual([state!.graph!.saved!.vectors, state!.graph!.newer, await vectorsNow(root, scene.meaning), state!.recorded.complete], [41, TAIL + 54, 41 + TAIL + 54, true], 'every passage has a vector, and the saved graph holds the first 41');
        const inScope = await ranked(scene, 'the fairway', { ...ALL, project: here }, FIRST);
        assert.ok(inScope.kind === 'ranked');
        assert.deepEqual([inScope.notRanked, inScope.embedding.complete], [4, true], 'four passages of this project stand beyond what a question ranks one by one; the 50 of the other project are none of its own');
        assert.ok(linesOf(inScope).includes('4 passages of the sessions asked about have a vector that the saved graph does not hold yet: the ranking by meaning was made without them.'));
        assert.ok(inScope.hits[0]!.session.session === 'growing' && inScope.hits[0]!.excerpt!.startsWith('golf number'), 'and what it ranked one by one is found by its meaning');
        // A scope of few vectors is ranked whole, and lacks nothing.
        const few = await ranked(scene, 'the lodging', { ...ALL, project: elsewhere }, FIRST);
        assert.ok(few.kind === 'ranked' && few.notRanked === 0 && few.hits[0]!.excerpt!.startsWith('hotel number'));
        assert.ok(!linesOf(few).some((line) => line.includes('does not hold yet')));
        const everywhere = await ranked(scene, 'the fairway', ALL, FIRST);
        assert.ok(everywhere.kind === 'ranked' && everywhere.notRanked === 54);
      } finally {
        bench.close();
      }
    } finally {
      await service.close();
    }
  });
});

test('a part whose text can no longer be read back is not embedded, and an answer says so once everything else is', async () => {
  await withScratch(async (scratch) => {
    const { scriptedService, configurationOf } = await import('./meaning-support.ts');
    const service = await scriptedService();
    try {
      const corpus = new Corpus(scratch);
      const path = corpus.mainPath('--p--', 'changing');
      // The line that changes stands between the two windows that the worker compares.
      write(path, [{ type: 'session', version: 3, id: 'changing', timestamp: '2026-11-01T08:00:00.000Z', cwd: scratch },
        ...Array.from({ length: 40 }, (_unused, at) => user(at + 1, `alpha bravo ${'charlie '.repeat(40)}line ${at}`)), user(60, 'golf hotel MARKED delta'), ...Array.from({ length: 40 }, (_unused, at) => user(at + 100, `echo foxtrot ${'golf '.repeat(40)}line ${at}`))]);
      const configuration = configurationOf(service, scratch);
      const root = join(scratch, 'index');
      const sources = { configured: () => Promise.resolve(configuration), service: clientOf };
      const bench = holdingBench({ root, agentDirectory: corpus.agentDirectory, embedding: sources });
      try {
        await bench.pass('everything');
        // The same bytes but for one word of the same length: the worker would have to read the file again to see it.
        const bytes = readFileSync(path);
        const at = bytes.indexOf('MARKED');
        const descriptor = openSync(path, 'r+');
        try { writeSync(descriptor, 'CHANGE', at); } finally { closeSync(descriptor); }
        await bench.embed();
        assert.ok(!service.documents().some((text) => /MARKED|CHANGE/.test(text)), 'neither the text that was indexed nor the one that is there now was sent');
        assert.deepEqual({ ...bench.index.catalogue.embedding(), changes: 0 }, { changes: 0, complete: true, unembedded: 1, countedAt: 1_000_000, failure: null });
        const answer = await ranked({ bench, corpus, meaning: { ...sources, root, files: nodeGraphFiles(), expired: NEVER, now: () => 1_000_000 + 7_200_000 } }, 'golf hotel marked delta', ALL, FIRST);
        assert.ok(answer.kind === 'ranked');
        assert.ok(linesOf(answer).includes('1 passage of the whole conversation, of every session and not only of those asked about, had no vector 2 h ago, and cannot be embedded: their text can no longer be read from the session files, or is more than the embedding service takes. They are ranked by their words only.'));
        assert.deepEqual([answer.hits[0]!.excerpt, answer.hits[0]!.kind], [null, null], 'the passage is found by the words that were indexed, and its text is not given');
      } finally {
        bench.close();
      }
    } finally {
      await service.close();
    }
  });
});

test('through the question\'s own process: a hybrid question makes one request, the query\'s, and is refused where the account names no service', async () => {
  await withScratch(async (scratch) => {
    const { scriptedService } = await import('./meaning-support.ts');
    const service = await scriptedService();
    try {
      const corpus = new Corpus(scratch);
      write(corpus.mainPath('--p--', 'one'), [{ type: 'session', version: 3, id: 'one', timestamp: '2026-11-01T08:00:00.000Z', cwd: scratch }, user(1, 'the daemon was restarted at noon'), user(2, 'alpha bravo')]);
      write(corpus.mainPath('--p--', 'two'), [{ type: 'session', version: 3, id: 'two', timestamp: '2026-11-02T08:00:00.000Z', cwd: scratch }, user(1, 'golf and hotel')]);
      const configuration = writeSettings(corpus.agentDirectory, service);
      const root = join(scratch, 'index');
      const bench = holdingBench({ root, agentDirectory: corpus.agentDirectory, embedding: { configured: () => Promise.resolve(configuration), service: clientOf } });
      try {
        await bench.pass('everything');
        await bench.embed();
        bench.indexer.release();
      } finally {
        bench.close();
      }
      const asked = service.asked.length;
      const question = { kind: 'rank', query: 'the fairway of the lodging', agentDirectory: corpus.agentDirectory, filter: ALL, limit: 5, offset: 0, view: null, setting: 'everything', ownFile: null } as const;
      const asking = { root, projectOf: null, bound: QUESTION_BOUND_MILLISECONDS, thread: QUESTION_THREAD, signal: NEVER, clock: WALL_CLOCK };
      const outcome = await ask({ ...asking, question });
      assert.ok(outcome.kind === 'answered' && outcome.answer.kind === 'ranked', JSON.stringify(outcome));
      assert.deepEqual([outcome.answer.hits[0]!.session.session, outcome.answer.hits[0]!.excerpt, outcome.answer.sessions], ['two', 'golf and hotel', 2], 'the passage that means the query stands first, though it shares no word with it');
      assert.deepEqual(service.asked.slice(asked), [{ kind: 'query', texts: ['the fairway of the lodging'], revision: 'r1' }], 'one request, the query\'s: no manifest is asked for and no passage is sent');
      // An account whose settings name no service: the same index refuses the mode and still answers by words.
      const elsewhere = join(scratch, 'no-settings');
      const refused = await ask({ ...asking, question: { ...question, agentDirectory: elsewhere } });
      assert.ok(refused.kind === 'answered' && refused.answer.kind === 'refused');
      assert.equal(refused.answer.reason, `mode "hybrid" is not available: no embedding service is configured in this account's search settings${NOT_AVAILABLE}`);
      const words = await ask({ ...asking, question: { kind: 'find', query: 'golf hotel', mode: 'words', filter: ALL, limit: 5, offset: 0, view: null, setting: 'everything', ownFile: null } });
      assert.ok(words.kind === 'answered' && words.answer.kind === 'found' && words.answer.sessions === 1);
      assert.equal(service.asked.length, asked + 1);
    } finally {
      await service.close();
    }
  });
});
