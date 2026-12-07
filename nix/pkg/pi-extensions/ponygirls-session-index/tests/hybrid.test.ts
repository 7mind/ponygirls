// The mode `hybrid` against an oracle: the ranking that a plain scan of the session files gives by the scripted
// vectors and by words. Every filter alone and joined, the pages, one hit a session; and the same answers of
// `words` and `literal` before and after the conversation is embedded.
import assert from 'node:assert/strict';
import { join } from 'node:path';
import test from 'node:test';
import { LEG_WINDOW, SMALL_SCOPE_VECTORS } from '@ponygirls/pi-search';
import { answerText } from '../src/answer-text.ts';
import { find } from '../src/asked.ts';
import { meaningState } from '../src/meaning-state.ts';
import type { Refused } from '../src/question.ts';
import { ALL, PAGE, againstOracle, ranked, withScene } from './hybrid-support.ts';
import { conversationParts, leaves, vectorsNow } from './meaning-support.ts';
import { jointFilters } from './recall-support.ts';
import { identityOfFile, read } from '../src/asked.ts';
import { rank } from '../src/ranked.ts';
import { NO_REDACTION, append, user } from './support.ts';

const UNBOUNDED = { over: () => false };
/** Queries of words that passages hold, of words that mean what passages hold and stand in none, and of both. */
const QUERIES = ['alpha bravo', 'the apex of applause', 'golf', 'fairway and lodging', 'charlie delta echo', 'yankee', 'estuary bravo', 'alpha zz'];

test('hybrid under every filter alone and joined gives the sessions of the oracle\'s ranking, in its order, one hit a session, on pages that follow one another; words and literal answer as before the conversation was embedded', async () => {
  await withScene(async (scene) => {
    const { bench, files, service } = scene;
    const filters = jointFilters(files);
    const asking = { index: bench.index, redaction: NO_REDACTION, own: null };
    const landed = (): string[] => (['words', 'literal'] as const).flatMap((mode) => ['alpha bravo', 'golf hotel', 'zulu', 'nowhere'].flatMap((query) => filters.slice(0, 8).map(({ filter }) =>
      answerText({ kind: 'answered', answer: find(asking, { kind: 'find', query, mode, filter, limit: 5, offset: 0, view: null, setting: 'everything', ownFile: null }, UNBOUNDED) }, 0, 4_000))));
    const before = landed();
    assert.ok(before.some((text) => /\d+ sessions match/.test(text)));

    const steps = await bench.embed();
    const parts = conversationParts(bench.index, files, NO_REDACTION);
    assert.ok(parts.length > LEG_WINDOW && parts.length < SMALL_SCOPE_VECTORS && steps > parts.length / 16);
    assert.deepEqual([...service.documents()].sort(), parts.map((part) => part.text).sort(), 'the worker embedded every part of the conversation, each once, and no other text');
    assert.deepEqual({ ...bench.index.catalogue.embedding(), changes: 0 }, { changes: 0, complete: true, unembedded: 0, countedAt: 1_000_000, failure: null });
    assert.deepEqual(landed(), before, 'words and literal give the same text as before');

    const asked = service.asked.length;
    let questions = 0;
    const seen = { cutAtTheWindow: 0, bothLegs: 0, meaningOnly: 0, nothingInScope: 0, severalPages: 0 };
    for (const query of QUERIES) {
      for (const { name, filter } of filters) {
        const queries = service.queries().length;
        const { expected, answers } = await againstOracle(scene, parts, query, filter, `"${query}", ${name}`, () => true);
        questions += answers.length;
        const inScope = files.some((file) => leaves(filter, file));
        assert.equal(service.queries().length - queries, inScope ? answers.length : 0, 'one request a question, and none for a filter that leaves no session');
        if (!inScope) seen.nothingInScope += 1;
        if (expected.passages === LEG_WINDOW) seen.cutAtTheWindow += 1;
        if (expected.wordMatches > 0 && expected.passages > expected.wordMatches) seen.bothLegs += 1;
        if (expected.wordMatches === 0 && expected.sessions.length > 0) seen.meaningOnly += 1;
        if (answers.length > 1) seen.severalPages += 1;
        for (const answer of answers) assert.deepEqual(answer.embedding, { complete: true, unembedded: 0, countedAgo: 0 });
      }
    }
    assert.ok(seen.cutAtTheWindow > 5 && seen.bothLegs > 50 && seen.meaningOnly > 50 && seen.nothingInScope > 10 && seen.severalPages > 50, JSON.stringify(seen));
    assert.deepEqual(service.asked.slice(asked).map((made) => made.kind), new Array(questions - seen.nothingInScope).fill('query'), 'a question asks the service for its query and for nothing else');

    // A session whose best passage is by meaning alone stands before one that only holds a word: the two legs are joined.
    const meant = await ranked(scene, 'fairway and lodging', ALL, { limit: 3, offset: 0, view: null });
    assert.ok(meant.kind === 'ranked' && meant.hits.every((hit) => /golf|hotel/.test(hit.excerpt!)), 'a question in other words than the passages finds what they mean');

    // The pages: a page after the first needs the view of the page before, and a page beyond the ranking is refused as such.
    const first = await ranked(scene, 'alpha bravo', ALL, { limit: PAGE, offset: 0, view: null });
    assert.ok(first.kind === 'ranked' && first.sessions > PAGE);
    assert.match(((await ranked(scene, 'alpha bravo', ALL, { limit: PAGE, offset: PAGE, view: null })) as Refused).reason, /a page after the first needs the view/);
    assert.match(((await ranked(scene, 'alpha bravo', ALL, { limit: PAGE, offset: PAGE, view: 'no-such-view' })) as Refused).reason, /this page would repeat or skip sessions/);
    assert.equal(((await ranked(scene, 'alpha bravo', ALL, { limit: PAGE, offset: first.sessions, view: first.view })) as Refused).reason,
      `the ranking holds ${first.sessions} sessions, those of its best ${LEG_WINDOW} passages, and it ranks ${LEG_WINDOW} passages at most: there is no page at offset ${first.sessions}`);
    assert.match(answerText({ kind: 'answered', answer: first }, 0, 4_000), new RegExp(`The next page: offset ${PAGE} with view "${first.view}"\\.$`));

    // What a query is refused for, before it is sent anywhere.
    const queries = service.queries().length;
    assert.equal(((await ranked(scene, '?!', ALL, { limit: PAGE, offset: 0, view: null })) as Refused).reason, 'the query has no word: a word is a run of letters or digits');
    // A filter that leaves no session: a first page is empty, and the same query and the same pages are refused
    // as under any other filter.
    const none = { ...ALL, session: 'does-not-exist' };
    const empty = await ranked(scene, 'alpha', none, { limit: PAGE, offset: 0, view: null });
    assert.ok(empty.kind === 'ranked');
    assert.deepEqual([empty.hits, empty.sessions, empty.passages], [[], 0, 0]);
    assert.equal(((await ranked(scene, 'alpha', none, { limit: PAGE, offset: 5, view: empty.view })) as Refused).reason, `the ranking holds 0 sessions, those of its best 0 passages, and it ranks ${LEG_WINDOW} passages at most: there is no page at offset 5`);
    const beyondTheWindow = `a ranking holds ${LEG_WINDOW} passages at most, and no more sessions than passages: there is no page at offset ${LEG_WINDOW}`;
    assert.equal(((await ranked(scene, 'alpha', none, { limit: PAGE, offset: LEG_WINDOW, view: empty.view })) as Refused).reason, beyondTheWindow);
    assert.equal(((await ranked(scene, '?!', none, { limit: PAGE, offset: 0, view: null })) as Refused).reason, 'the query has no word: a word is a run of letters or digits');
    assert.equal(((await ranked(scene, '   ', none, { limit: PAGE, offset: 0, view: null })) as Refused).reason, 'the query has no word: a word is a run of letters or digits');
    assert.equal(((await ranked(scene, 'a'.repeat(1_025), none, { limit: PAGE, offset: 0, view: null })) as Refused).reason, 'the query is longer than 1024 characters');
    assert.equal(service.queries().length, queries, 'none of these asked the service anything');
    // A page at or beyond the window, under a filter that leaves sessions: it is refused for the window before
    // the query is sent, so a service that fails then is not what the answer says. Below the window the query
    // is sent, and the service's failure is the reason.
    service.failing = 500;
    assert.equal(((await ranked(scene, 'alpha bravo', ALL, { limit: PAGE, offset: LEG_WINDOW, view: first.view })) as Refused).reason, beyondTheWindow);
    assert.equal(((await ranked(scene, 'alpha bravo', ALL, { limit: PAGE, offset: LEG_WINDOW + 50, view: null })) as Refused).reason, beyondTheWindow.replace(/offset \d+$/, `offset ${LEG_WINDOW + 50}`));
    assert.equal(service.queries().length, queries, 'no request was sent');
    assert.match(((await ranked(scene, 'alpha bravo', ALL, { limit: PAGE, offset: LEG_WINDOW - 1, view: first.view })) as Refused).reason, /^the query could not be embedded: the embedding service answered with status 500/);
    assert.equal(service.queries().length, queries + 1);
    service.failing = null;

    // The state as a pane reads it: no request, and nothing made.
    const askedBefore = service.asked.length;
    const state = await meaningState(scene.root, scene.meaning);
    assert.ok(state !== null && state.graph !== null && state.graph.saved !== null);
    assert.deepEqual({ ...state, model: { ...state.model, adoptedAt: 0 }, graph: { ...state.graph, savedAt: 0, saved: { ...state.graph.saved, bytes: 0, frontier: 0 } }, recorded: { ...state.recorded, changes: 0 } },
      { service: true, unavailable: null, model: { name: 'scripted/model', revision: 'r1', dimensions: 256, adoptedAt: 0 }, chunks: parts.length,
        graph: { saved: { generation: 1, vectors: parts.length, bytes: 0, frontier: 0 }, savedAt: 0, unusable: null, newer: 0, lacking: 0 }, recorded: { complete: true, changes: 0, unembedded: 0, countedAt: 1_000_000, failure: null }, completeThroughout: true });
    assert.equal(await vectorsNow(scene.root, scene.meaning), parts.length);
    assert.equal(service.asked.length, askedBefore);
    assert.equal(await meaningState(join(scene.scratch, 'no-index-here'), scene.meaning), null, 'no index: nothing is made');
  });
});

test('a hit of hybrid in a part of several passages names the passage, which read shows in its place; the session that asks is told as in the other modes', async () => {
  await withScene(async (scene) => {
    const { bench, files, corpus } = scene;
    // A part of two passages: the first is of other things, the second means the question and holds none of its words.
    const long = `${'alpha '.repeat(400)}and at the end hotel golf stand together`;
    const own = files.find((file) => file.session === 'session-1')!;
    append(own.path, [user(700, long)]);
    await bench.pass('everything');
    await bench.embed();
    const asking = { index: bench.index, redaction: NO_REDACTION, own: identityOfFile(own.path) };
    const question = { kind: 'rank', query: 'the fairway of the lodging', agentDirectory: corpus.agentDirectory, filter: { ...ALL, session: 'session-1' }, limit: 5, offset: 0, view: null, setting: 'everything', ownFile: own.path } as const;
    const answer = await rank(asking, question, scene.meaning);
    assert.ok(answer.kind === 'ranked' && answer.hits.length === 1 && answer.sessions === 1);
    const hit = answer.hits[0]!;
    const at = Number(hit.place.split(':')[3]);
    assert.ok(at > 2_000 && at < long.length, `the passage begins in the part's second chunk: ${hit.place}`);
    assert.ok(hit.excerpt!.startsWith('…') && hit.excerpt!.endsWith('and at the end hotel golf stand together'));
    assert.deepEqual([hit.session.own, answer.ownAmong, hit.kind], [true, true, 'user']);
    assert.match(answerText({ kind: 'answered', answer }, 0, 4_000), /are of 1 session \(this session\), each placed by its best passage/);
    // By a word that the passage holds, the excerpt is taken around the word.
    const worded = await rank(asking, { ...question, query: 'together' }, scene.meaning);
    assert.ok(worded.kind === 'ranked' && long.indexOf('together') === Number(worded.hits[0]!.place.split(':')[3]) && worded.hits[0]!.excerpt!.includes('hotel golf stand together'));
    const shown = read(asking, { kind: 'read', session: 'session-1', place: hit.place, direction: 'around', setting: 'everything', ownFile: own.path });
    assert.ok(shown.kind === 'read' && !shown.passageGone);
    const marked = shown.entries.flatMap((entry) => entry.parts).filter((part) => part.asked);
    assert.ok(marked.length === 1 && marked[0]!.skippedBytes > 0 && marked[0]!.text.includes('hotel golf stand together'), 'read marks the passage and shows it');
    // A word is found where it stands in the text as written. Lowered, each of these capital letters is two
    // units long: a place counted in a lowered copy would lie beyond the passage that was ranked.
    const dotted = `${'İ '.repeat(650)}needle ${'tail '.repeat(300)}`;
    append(own.path, [user(701, dotted)]);
    await bench.pass('everything');
    await bench.embed();
    const needle = await rank(asking, { ...question, query: 'needle' }, scene.meaning);
    assert.ok(needle.kind === 'ranked');
    assert.equal(Number(needle.hits[0]!.place.split(':')[3]), dotted.indexOf('needle'), 'the place is that of the word in the text as it is written');
    assert.ok(needle.hits[0]!.excerpt!.includes('İ needle tail'), needle.hits[0]!.excerpt!);
    const there = read(asking, { kind: 'read', session: 'session-1', place: needle.hits[0]!.place, direction: 'around', setting: 'everything', ownFile: own.path });
    assert.ok(there.kind === 'read' && there.entries.flatMap((entry) => entry.parts).some((part) => part.asked && part.text.includes('needle')), 'read shows the passage at that place');

    // Asked from another session, the same ranking marks nothing as its own.
    const other = await rank({ ...asking, own: null }, { ...question, ownFile: null }, scene.meaning);
    assert.ok(other.kind === 'ranked' && !other.ownAmong && !other.hits[0]!.session.own);
  });
});
