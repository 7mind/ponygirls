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
import { conversationParts, leaves } from './meaning-support.ts';
import { jointFilters } from './recall-support.ts';
import { NO_REDACTION } from './support.ts';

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
    assert.deepEqual(bench.index.catalogue.embedding(), { complete: true, unembedded: 0, countedAt: 1_000_000, failure: null });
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
    assert.equal(service.queries().length, queries);

    // The state as a pane reads it: no request, and nothing made.
    const state = await meaningState(scene.root, NO_REDACTION, scene.meaning);
    assert.ok(state !== null && state.graph !== null && state.graph.saved !== null);
    assert.deepEqual({ ...state, model: { ...state.model, adoptedAt: 0 }, graph: { ...state.graph, saved: { ...state.graph.saved, bytes: 0, frontier: 0 } } },
      { service: true, unavailable: null, model: { name: 'scripted/model', revision: 'r1', dimensions: 256, adoptedAt: 0 }, chunks: parts.length, withVector: parts.length,
        graph: { saved: { generation: 1, vectors: parts.length, bytes: 0, frontier: 0 }, unusable: null, newer: 0, lacking: 0 }, recorded: { complete: true, unembedded: 0, countedAt: 1_000_000, failure: null } });
    assert.equal(service.queries().length, queries);
    assert.equal(await meaningState(join(scene.scratch, 'no-index-here'), NO_REDACTION, scene.meaning), null, 'no index: nothing is made');
  });
});
