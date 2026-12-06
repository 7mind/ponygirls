// `find` against a plain scan of the files: every combination of mode, scope, session and bounds of time returns
// exactly the session files the scan finds, one hit a file, conversation before activity, on pages that neither
// repeat nor skip a file; and the order is that of the sessions' best passages.
import assert from 'node:assert/strict';
import { closeSync, openSync, writeSync } from 'node:fs';
import { join } from 'node:path';
import test from 'node:test';
import { find, type Budget } from '../src/asked.ts';
import { addressOf, groupOf } from '../src/keys.ts';
import type { Filter, Found, Hit, Mode } from '../src/question.ts';
import { repositoryRedaction } from '../src/redaction.ts';
import type { SessionIndex } from '../src/session-index.ts';
import type { Setting } from '../src/setting.ts';
import { ACTIVITY_WORD, CONVERSATION_WORD, DECOY, FIRST_PAGE, FIRST_START, UNENDED_WORD, at, fixtures, jointFixtures, keyOfPlace, scanned, type Fixture } from './recall-support.ts';
import { Corpus, NO_REDACTION, assistant, holdingBench, text, toolCall, toolResult, user, withScratch, write, type Bench } from './support.ts';

const UNBOUNDED: Budget = { over: () => false };
const DAY = 24 * 3600 * 1000;
const PAGE = 3;
const WORD_QUERIES = ['alpha', 'alpha bravo', 'golf hotel echo', ACTIVITY_WORD, CONVERSATION_WORD, `${ACTIVITY_WORD} alpha`, 'nowhere', UNENDED_WORD];
const LITERALS = ['alpha bravo', 'bravo alpha', ACTIVITY_WORD, CONVERSATION_WORD, 'golf hotel', 'nowhere', 'ha b a', UNENDED_WORD];
/** The file that a hit is of: a session id may be that of two files. */
const pathOf = (index: SessionIndex, hit: Hit): string => index.catalogue.file(addressOf(keyOfPlace(hit.place))!.file)!.path;

async function withIndex(setting: Setting, body: (scene: { files: Fixture[]; index: SessionIndex; bench: Bench; scratch: string; corpus: Corpus; unendedBytes: number }) => void | Promise<void>, joint = false): Promise<void> {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    const { files, unendedBytes } = joint ? jointFixtures(corpus, scratch, 71) : { files: fixtures(corpus, scratch, 71), unendedBytes: 0 };
    const bench = holdingBench({ root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory });
    try {
      await bench.pass(setting);
      await body({ files, index: bench.index, bench, scratch, corpus, unendedBytes });
    } finally {
      bench.close();
    }
  });
}

/** The filters alone and together: each of project, session, after and before with each other, over the files
 *  that a filter can get wrong. */
function filters(files: readonly Fixture[]): Array<{ name: string; filter: Filter }> {
  const projects = [...new Set(files.map((file) => file.project))].sort();
  const all: Filter = { project: null, session: null, after: null, before: null };
  const day = (n: number) => at(FIRST_START + n * DAY);
  return [
    { name: 'every project', filter: all },
    ...projects.map((project, at) => ({ name: `project ${at}`, filter: { ...all, project } })),
    { name: 'one session id, which two files have', filter: { ...all, session: 'session-3' } },
    ...projects.map((project, at) => ({ name: `that session id in project ${at}`, filter: { ...all, project, session: 'session-3' } })),
    { name: 'that session id from the fifth day', filter: { ...all, session: 'session-3', after: day(4) } },
    { name: 'that session id before the fifth day', filter: { ...all, session: 'session-3', before: day(4) } },
    { name: 'that session id in a span that holds neither file', filter: { ...all, session: 'session-3', after: day(4), before: day(20) } },
    { name: 'that session id in a span that holds both', filter: { ...all, session: 'session-3', after: day(3), before: day(21) } },
    { name: 'that session id, one project, one span', filter: { ...all, project: projects[1]!, session: 'session-3', after: day(20), before: day(21) } },
    { name: 'the subagent whose directory is of another project, in its governing project', filter: { ...all, project: projects[0]!, session: 'sub-elsewhere' } },
    { name: 'the same in the project of its directory', filter: { ...all, project: projects[1]!, session: 'sub-elsewhere' } },
    { name: 'the session whose directory is gone', filter: { ...all, session: 'removed-cwd', after: day(6), before: day(7) } },
    { name: 'the file that is being written', filter: { ...all, session: 'being-written' } },
    { name: 'a session that is none', filter: { ...all, session: 'no-such-session' } },
    { name: 'a project that is none', filter: { ...all, project: '/no/such/project' } },
    { name: 'from the fifth day', filter: { ...all, after: day(4) } },
    { name: 'before the fifth day', filter: { ...all, before: day(4) } },
    ...projects.map((project, at) => ({ name: `days three to nine of project ${at}`, filter: { ...all, project, after: day(2), before: day(9) } })),
    { name: 'a span that holds nothing', filter: { ...all, after: day(5), before: day(5) } },
  ];
}

/** Every page of a question, until one is empty. */
function pages(index: SessionIndex, mode: Mode, query: string, filter: Filter, setting: Setting): { hits: Hit[]; answers: Found[] } {
  const hits: Hit[] = [];
  const answers: Found[] = [];
  let view: string | null = null;
  for (let offset = 0; ; offset += PAGE) {
    const answer = find({ index: index, redaction: NO_REDACTION, ownFile: null }, { kind: 'find', query, mode, filter, limit: PAGE, offset, setting, ownFile: null, view }, UNBOUNDED);
    assert.equal(answer.kind, 'found');
    if (answer.kind !== 'found') break;
    // Every page of one view names that view, and the next page is asked with it.
    assert.ok(view === null || answer.view === view);
    view = answer.view;
    answers.push(answer);
    hits.push(...answer.hits);
    assert.ok(answer.hits.length === PAGE || offset + answer.hits.length === answer.sessions, 'a page is full, or the last');
    if (answer.hits.length < PAGE) break;
    assert.ok(offset < 100);
  }
  return { hits, answers };
}

for (const setting of ['everything', 'conversation-and-main-activity'] as const) {
  test(`${setting}: every question, by words and by an exact text, under every filter alone and joined, finds exactly the session files that a scan of the files finds`, async () => {
    await withIndex(setting, ({ files, index, unendedBytes }) => {
      // What the fixture is made for: the catalogue places each file as the scan expects.
      const placed = Object.fromEntries(index.catalogue.files().map((file) => [file.path, { project: file.project, session: file.session, started: file.started }]));
      assert.deepEqual(placed, Object.fromEntries(files.map((file) => [file.path, { project: file.project, session: file.session, started: new Date(file.started).toISOString() }])));
      assert.equal(files.filter((file) => file.session === 'session-3').length, 2);
      let nonEmpty = 0, withActivityOnly = 0, twoOfOneId = 0;
      for (const [mode, queries] of [['words', WORD_QUERIES], ['literal', LITERALS]] as const) {
        for (const query of queries) {
          for (const { name, filter } of filters(files)) {
            const expected = scanned(files, NO_REDACTION, setting, mode, query, filter);
            const { hits, answers } = pages(index, mode, query, filter, setting);
            const label = `${mode} "${query}", ${name}`;
            const found = hits.map((hit) => pathOf(index, hit));
            assert.equal(new Set(found).size, found.length, `${label}: no file twice`);
            const conversation = hits.filter((hit) => hit.body === 'conversation').map((hit) => pathOf(index, hit));
            assert.deepEqual(found.slice(0, conversation.length), conversation, `${label}: conversation before activity`);
            assert.deepEqual([...conversation].sort(), expected.conversation, `${label}: the files that match in the conversation`);
            assert.deepEqual(found.slice(conversation.length).sort(), expected.activity, `${label}: the files that match in the activity only`);
            for (const answer of answers) {
              assert.deepEqual({ sessions: answer.sessions, exact: answer.exact, cut: answer.cut, undecided: answer.undecided, unreadable: answer.unreadable }, { sessions: found.length, exact: true, cut: false, undecided: 0, unreadable: 0 }, label);
              // The line that is not ended is said to be unread, whatever is asked: it is nothing a filter narrows.
              assert.deepEqual(answer.state.unread, { files: 1, bytes: unendedBytes }, `${label}: what the index has not read`);
            }
            for (const hit of hits) {
              assert.ok(hit.excerpt !== null && hit.kind !== null && hit.more !== null, `${label}: the passage is read back`);
              const asked = mode === 'literal' ? [query] : query.split(' ');
              assert.ok(asked.some((word) => hit.excerpt!.includes(word)), `${label}: the excerpt holds what was asked`);
              assert.equal((['user', 'assistant', 'summary'] as const).some((kind) => kind === hit.kind), hit.body === 'conversation');
              const file = files.find((candidate) => candidate.path === pathOf(index, hit))!;
              assert.deepEqual({ session: hit.session.session, project: hit.session.project, origin: hit.session.origin, governing: hit.session.governing, started: hit.session.started },
                { session: file.session, project: file.project, origin: file.origin, governing: file.governing, started: new Date(file.started).toISOString() }, `${label}: the hit says whose it is`);
            }
            if (found.length > 0) nonEmpty += 1;
            if (expected.activity.length > 0) withActivityOnly += 1;
            if (hits.filter((hit) => hit.session.session === 'session-3').length === 2) twoOfOneId += 1;
            if (query === UNENDED_WORD) assert.equal(found.length, 0, `${label}: a line that is not ended is not found`);
          }
        }
      }
      assert.ok(nonEmpty > 120 && withActivityOnly > 20 && twoOfOneId > 10, `the questions are not all empty (${nonEmpty}), many have files that match in the activity only (${withActivityOnly}), and many find both files of one id (${twoOfOneId})`);
    }, true);
  });
}

test('words: the sessions come in the order of their best passages as the engine ranks them, and the count of further parts is the engine\'s', async () => {
  await withIndex('everything', ({ index }) => {
    const all: Filter = { project: null, session: null, after: null, before: null };
    for (const query of ['alpha', 'alpha bravo', ACTIVITY_WORD]) {
      const { hits } = pages(index, 'words', query, all, 'everything');
      assert.ok(hits.length > (query === ACTIVITY_WORD ? 0 : 3));
      for (const body of ['conversation', 'activity'] as const) {
        const ranked = hits.filter((hit) => hit.body === body).map((hit) => {
          const group = new Set([groupOf(addressOf(keyOfPlace(hit.place))!.file)]);
          const best = index[body].words(query, { kind: 'groups', groups: group }, { limit: 1, offset: 0 });
          assert.equal(best.hits[0]!.key, keyOfPlace(hit.place), 'the passage shown is the session\'s best');
          const other = body === 'conversation' ? 'activity' : 'conversation';
          assert.deepEqual(hit.more, { [body]: index[body].wordKeys(query, { kind: 'groups', groups: group }).size - 1, [other]: index[other].wordKeys(query, { kind: 'groups', groups: group }).size });
          return best.hits[0]!;
        });
        const ordered = [...ranked].sort((a, b) => b.score - a.score || (a.key < b.key ? -1 : a.key > b.key ? 1 : a.start - b.start));
        assert.deepEqual(ranked, ordered, `${query}: the ${body} hits are in the engine's order`);
      }
    }
  });
});

test('literal: a candidate that does not hold the text is no hit; the sessions come newest first; each further passage is counted', async () => {
  await withIndex('everything', ({ files, index }) => {
    const all: Filter = { project: null, session: null, after: null, before: null };
    const candidates = index.conversation.literalCandidates('alpha bravo', { kind: 'all' });
    assert.ok(candidates.kind === 'narrowed');
    const decoy = index.catalogue.files().find((file) => file.session === 'session-7')!;
    assert.ok([...candidates.keys].some((key) => addressOf(key)!.file === decoy.id && index.read(key)!.text === DECOY), 'the index names the decoy');
    const { hits } = pages(index, 'literal', 'alpha bravo', all, 'everything');
    for (const hit of hits) assert.ok(hit.excerpt!.includes('alpha bravo'));
    for (const body of ['conversation', 'activity'] as const) {
      const starts = hits.filter((hit) => hit.body === body).map((hit) => Date.parse(hit.session.started!));
      assert.deepEqual(starts, [...starts].sort((a, b) => b - a), 'newest first');
    }
    const expected = scanned(files, NO_REDACTION, 'everything', 'literal', 'alpha bravo', all);
    assert.equal(hits.length, expected.conversation.length + expected.activity.length);
    assert.equal(find({ index: index, redaction: NO_REDACTION, ownFile: null }, { kind: 'find', query: 'ab', mode: 'literal', filter: all, limit: 5, offset: 0, setting: 'everything', ...FIRST_PAGE }, UNBOUNDED).kind, 'refused', 'a text the index cannot narrow is refused, not scanned');
  });
});

test('literal: where the budget ends the comparing, the hits are the first of their order and the count of candidates not compared is right', async () => {
  await withIndex('everything', ({ index }) => {
    const all: Filter = { project: null, session: null, after: null, before: null };
    const question = { kind: 'find', query: 'alpha', mode: 'literal', filter: all, limit: 20, offset: 0, setting: 'everything', ...FIRST_PAGE } as const;
    const whole = find({ index: index, redaction: NO_REDACTION, ownFile: null }, question, UNBOUNDED);
    assert.ok(whole.kind === 'found' && whole.exact && whole.sessions > 8);
    const candidates = [index.conversation, index.activity].flatMap((body) => { const named = body.literalCandidates('alpha', { kind: 'all' }); return named.kind === 'narrowed' ? [...named.keys] : []; });
    assert.ok(candidates.length > 20);
    for (const allowed of [0, 1, 7, 30, 10_000]) {
      // A clock that the test moves: the budget is over once so many texts were read back.
      // A text is read back to be compared right after the budget was asked and was not over; the other reads
      // (a hit's excerpt, a session's first prompt) are no comparisons.
      const compared = new Set<string>();
      let asked = false;
      const counting: SessionIndex = { ...index, read: (key) => { if (asked) compared.add(key); asked = false; return index.read(key); } };
      const answer = find({ index: counting, redaction: NO_REDACTION, ownFile: null }, question, { over: () => { asked = compared.size < allowed; return !asked; } });
      assert.ok(answer.kind === 'found');
      // By the files: the sessions of which a compared text holds the literal are decided; of the others, each
      // candidate that was not compared could still be a session.
      const decided = new Set([...compared].filter((key) => index.read(key)!.text.includes('alpha')).map((key) => addressOf(key)!.file));
      const open = candidates.filter((key) => !compared.has(key) && !decided.has(addressOf(key)!.file)).length;
      assert.equal(answer.unchecked, candidates.filter((key) => !compared.has(key)).length, `every candidate not compared, after ${allowed} comparisons`);
      assert.equal(answer.undecided, open, 'and those of them that could add a session');
      assert.deepEqual(answer.hits.map((hit) => hit.place), whole.hits.slice(0, answer.hits.length).map((hit) => hit.place), 'a prefix of the whole answer');
      assert.equal(answer.sessions, decided.size);
      assert.equal(answer.exact, open === 0 && answer.sessions === whole.sessions);
      if (allowed === 0) assert.deepEqual({ hits: answer.hits.length, sessions: answer.sessions, exact: answer.exact, cut: answer.cut }, { hits: 0, sessions: 0, exact: false, cut: true });
      if (allowed === 10_000) assert.deepEqual(answer, whole);
      else if (allowed <= 7) assert.ok(!answer.exact && answer.undecided > 0 && answer.sessions < whole.sessions);
    }
  });
});

test('words: where the budget ends the ranking, the hits are the first of their order, and the count of sessions is whole all the same', async () => {
  await withIndex('everything', ({ index }) => {
    const all: Filter = { project: null, session: null, after: null, before: null };
    const question = { kind: 'find', query: 'alpha', mode: 'words', filter: all, limit: 20, offset: 0, setting: 'everything', ...FIRST_PAGE } as const;
    const whole = find({ index: index, redaction: NO_REDACTION, ownFile: null }, question, UNBOUNDED);
    assert.ok(whole.kind === 'found' && whole.exact && whole.sessions > 8);
    for (const allowed of [0, 1, 2, 3]) {
      let asked = 0;
      const answer = find({ index: index, redaction: NO_REDACTION, ownFile: null }, question, { over: () => { asked += 1; return asked > allowed; } });
      assert.ok(answer.kind === 'found');
      assert.deepEqual(answer.hits.map((hit) => hit.place), whole.hits.slice(0, answer.hits.length).map((hit) => hit.place));
      assert.deepEqual({ sessions: answer.sessions, exact: answer.exact, cut: answer.cut }, { sessions: whole.sessions, exact: true, cut: answer.hits.length < whole.hits.length });
      if (allowed === 0) assert.equal(answer.hits.length, 0);
    }
  });
});

test('words: the engine ranks only for the sessions of the page: one statement an index names the sessions, and an index whose sessions all stand before the page is not ranked', async () => {
  await withIndex('everything', ({ index }) => {
    const all: Filter = { project: null, session: null, after: null, before: null };
    const calls = { conversation: { words: 0, wordKeys: 0 }, activity: { words: 0, wordKeys: 0 } };
    const counted = (body: 'conversation' | 'activity') => ({
      ...index[body],
      read: <T>(inside: () => T) => index[body].read(inside as never) as T, counts: () => index[body].counts(), digestOf: (key: string) => index[body].digestOf(key),
      words: (...given: Parameters<SessionIndex['conversation']['words']>) => { calls[body].words += 1; return index[body].words(...given); },
      wordKeys: (...given: Parameters<SessionIndex['conversation']['wordKeys']>) => { calls[body].wordKeys += 1; return index[body].wordKeys(...given); },
    });
    const counting: SessionIndex = { ...index, conversation: counted('conversation'), activity: counted('activity') };
    let view: string | null = null;
    const ask = (offset: number, limit: number) => {
      for (const body of ['conversation', 'activity'] as const) calls[body] = { words: 0, wordKeys: 0 };
      const answer = find({ index: counting, redaction: NO_REDACTION, ownFile: null }, { kind: 'find', query: 'alpha', mode: 'words', filter: all, limit, offset, setting: 'everything', ownFile: null, view }, UNBOUNDED);
      if (answer.kind === 'found') view = answer.view;
      assert.ok(answer.kind === 'found');
      return answer;
    };
    const whole = ask(0, 20);
    const inConversation = whole.hits.filter((hit) => hit.body === 'conversation').length;
    assert.ok(inConversation > 5 && whole.sessions > inConversation, 'the query has sessions of both kinds');
    assert.deepEqual([calls.conversation.wordKeys, calls.activity.wordKeys], [1, 1]);
    assert.ok(calls.conversation.words <= inConversation && calls.activity.words <= whole.sessions - inConversation, 'at most a call a session');

    const first = ask(0, 2);
    assert.deepEqual({ sessions: first.sessions, exact: first.exact, hits: first.hits.map((hit) => hit.place) }, { sessions: whole.sessions, exact: true, hits: whole.hits.slice(0, 2).map((hit) => hit.place) });
    assert.ok(calls.conversation.words <= 2, 'a page of two asks for two sessions at most');
    assert.equal(calls.activity.words, 0, 'and the activity is not ranked for a page that the conversation fills');

    const beyond = ask(inConversation, 2);
    assert.deepEqual(beyond.hits.map((hit) => hit.place), whole.hits.slice(inConversation, inConversation + 2).map((hit) => hit.place));
    assert.equal(calls.conversation.words, 0, 'the conversation is not ranked for a page that begins after its sessions');
    assert.deepEqual(ask(whole.sessions, 5).hits, []);
    assert.deepEqual([calls.conversation.words, calls.activity.words], [0, 0]);
  });
});

test('a passage whose line changed in the file is said to be unreadable, and is not shown with other text', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    const path = corpus.mainPath('--p--', 'changing');
    const padding = Array.from({ length: 80 }, (_, at) => toolResult(100 + at, `filler ${'lorem ipsum dolor '.repeat(12)}${at}`));
    write(path, [
      { type: 'session', version: 3, id: 'changing', timestamp: '2026-11-01T08:00:00.000Z', cwd: scratch },
      ...padding.slice(0, 40), user(1, 'the harbour password=zzsecret is told here'), assistant(2, [text('harbour again'), toolCall('bash', { command: 'harbour' })]), ...padding.slice(40),
    ]);
    const redaction = repositoryRedaction();
    const bench = holdingBench({ root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory, redaction });
    try {
      await bench.pass('everything');
      const all: Filter = { project: null, session: null, after: null, before: null };
      const question = { kind: 'find', query: 'harbour told', mode: 'words', filter: all, limit: 5, offset: 0, setting: 'everything', ...FIRST_PAGE } as const;
      const before = find({ index: bench.index, redaction: redaction, ownFile: null }, question, UNBOUNDED);
      assert.ok(before.kind === 'found' && before.hits.length === 1);
      assert.equal(before.hits[0]!.excerpt, 'the harbour password=[REDACTED] is told here', 'the excerpt is the redacted text that was indexed');
      assert.deepEqual(before.hits[0]!.more, { conversation: 0, activity: 0 });

      // The line is changed in place, between the windows that the worker compares: the index still holds its words.
      const descriptor = openSync(path, 'r+');
      writeSync(descriptor, 'HARBOUR', addressOf(keyOfPlace(before.hits[0]!.place))!.offset + JSON.stringify(user(1, 'the harbour')).indexOf('harbour'));
      closeSync(descriptor);
      const after = find({ index: bench.index, redaction: redaction, ownFile: null }, question, UNBOUNDED);
      assert.ok(after.kind === 'found' && after.hits.length === 1);
      assert.deepEqual({ excerpt: after.hits[0]!.excerpt, kind: after.hits[0]!.kind, place: after.hits[0]!.place }, { excerpt: null, kind: null, place: keyOfPlace(before.hits[0]!.place) });
      const literal = find({ index: bench.index, redaction: redaction, ownFile: null }, { ...question, mode: 'literal', query: 'harbour password' }, UNBOUNDED);
      assert.ok(literal.kind === 'found');
      assert.deepEqual({ hits: literal.hits.length, sessions: literal.sessions, exact: literal.exact, unreadable: literal.unreadable, unchecked: literal.unchecked, undecided: literal.undecided },
        { hits: 0, sessions: 0, exact: false, unreadable: 1, unchecked: 0, undecided: 1 }, 'a text that cannot be read back confirms nothing and denies nothing: the session may match');
    } finally {
      bench.close();
    }
  });
});
