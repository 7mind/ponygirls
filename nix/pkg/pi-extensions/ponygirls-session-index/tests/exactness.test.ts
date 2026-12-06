// What a question may say when the index or a file changes under it, or when a text cannot be read back: pages that
// neither repeat nor skip, one state of each index a question, candidates that are neither hits nor misses, a
// first prompt and a name that are only given as indexed and redacted, and the bounds of `read`.
import assert from 'node:assert/strict';
import { closeSync, mkdirSync, openSync, readFileSync, renameSync, writeFileSync, writeSync } from 'node:fs';
import { join } from 'node:path';
import test from 'node:test';
import { openSearchIndex } from '@ponygirls/pi-search';
import { find, list, read, type Budget } from '../src/asked.ts';
import { instantOf } from '../src/dates.ts';
import { PARTS_AN_ENTRY, READ_BYTES_EACH_WAY, RESULT_BYTES, type Filter, type Found, type Listed, type Question, type ReadOut } from '../src/question.ts';
import { repositoryRedaction } from '../src/redaction.ts';
import { INDEX_DIRECTORIES, type SessionIndex } from '../src/session-index.ts';
import { FIRST_PAGE, keyOfPlace } from './recall-support.ts';
import { Corpus, NO_REDACTION, assistant, holdingBench, text, toolResult, user, withScratch, write, type Bench, type Entry } from './support.ts';

const UNBOUNDED: Budget = { over: () => false };
const ALL: Filter = { project: null, session: null, after: null, before: null };
const header = (session: string, cwd: string, started: string): Entry => ({ type: 'session', version: 3, id: session, timestamp: started, cwd });
const day = (n: number): string => `2026-11-${String(n).padStart(2, '0')}T08:00:00.000Z`;

async function withBench(redaction: 'none' | 'repository', body: (scene: { scratch: string; corpus: Corpus; bench: Bench; index: SessionIndex }) => Promise<void>): Promise<void> {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    const bench = holdingBench({ root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory, redaction: redaction === 'none' ? NO_REDACTION : repositoryRedaction() });
    try { await body({ scratch, corpus, bench, index: bench.index }); } finally { bench.close(); }
  });
}
const found = (index: SessionIndex, question: Partial<Extract<Question, { kind: 'find' }>> & { query: string }, budget: Budget = UNBOUNDED): Found => {
  const answer = find({ index, redaction: NO_REDACTION, ownFile: null }, { kind: 'find', mode: 'words', filter: ALL, limit: 10, offset: 0, setting: 'everything', ...FIRST_PAGE, ...question }, budget);
  if (answer.kind !== 'found') throw new Error(`not found: ${answer.reason}`);
  return answer;
};

test('pages of one view neither repeat nor skip: after the worker indexed more, a later page of the earlier view is refused, for find by words, by a literal, and for list', async () => {
  await withBench('none', async ({ scratch, corpus, bench, index }) => {
    for (const [at, name] of ['a', 'b'].entries()) write(corpus.mainPath('--p--', name), [header(name, scratch, day(10 - at)), user(1, 'the needle lies here'), { type: 'custom', id: 'x', parentId: null, timestamp: day(20 - at), customType: 'x', data: {} }]);
    await bench.pass('everything');
    const asking = { index, redaction: NO_REDACTION, ownFile: null };
    const page = (kind: 'words' | 'literal' | 'list', offset: number, view: string | null) => kind === 'list'
      ? list(asking, { kind: 'list', filter: ALL, limit: 1, offset, setting: 'everything', ownFile: null, view })
      : find(asking, { kind: 'find', query: 'needle', mode: kind, filter: ALL, limit: 1, offset, setting: 'everything', ownFile: null, view }, UNBOUNDED);
    const sessionsOf = (answer: Found | Listed): string[] => answer.kind === 'found' ? answer.hits.map((hit) => hit.session.session) : answer.sessions.map((session) => session.session);
    const first = new Map<string, Found | Listed>();
    for (const kind of ['words', 'literal', 'list'] as const) {
      const one = page(kind, 0, null);
      assert.ok(one.kind !== 'refused');
      first.set(kind, one);
      // The index as it was: the second page of the same view goes on where the first ended.
      const two = page(kind, 1, one.view);
      assert.ok(two.kind !== 'refused');
      assert.equal(two.view, one.view);
      assert.deepEqual([...sessionsOf(one), ...sessionsOf(two)].sort(), ['a', 'b']);
      // A later page without the view of the first is not given.
      const blind = page(kind, 1, null);
      assert.ok(blind.kind === 'refused' && /needs the view/.test(blind.reason));
    }

    // The worker indexes a newer session that matches: it would stand first, and push the others a place on.
    write(corpus.mainPath('--p--', 'c'), [header('c', scratch, day(12)), user(1, 'another needle'), { type: 'custom', id: 'x', parentId: null, timestamp: day(25), customType: 'x', data: {} }]);
    await bench.pass('everything');
    for (const kind of ['words', 'literal', 'list'] as const) {
      const stale = page(kind, 1, first.get(kind)!.view);
      assert.ok(stale.kind === 'refused' && /the index changed since the first page of this view/.test(stale.reason), `${kind}: the earlier view's second page is refused`);
      const again = page(kind, 0, null);
      assert.ok(again.kind !== 'refused' && again.view !== first.get(kind)!.view);
      const rest = [page(kind, 1, again.view), page(kind, 2, again.view)];
      assert.deepEqual([again, ...rest].flatMap((answer) => answer.kind === 'refused' ? [] : sessionsOf(answer)).sort(), ['a', 'b', 'c'], `${kind}: the pages of the new view hold each session once`);
    }
  });
});

test('one state of each index a question: documents removed by another connection between the count and the ranking change nothing of the answer', async () => {
  await withBench('none', async ({ scratch, corpus, bench, index }) => {
    write(corpus.mainPath('--p--', 'a'), [header('a', scratch, day(1)), user(1, 'the needle lies here')]);
    await bench.pass('everything');
    const whole = found(index, { query: 'needle' });
    assert.deepEqual({ sessions: whole.sessions, hits: whole.hits.length }, { sessions: 1, hits: 1 });

    // A second connection, as the worker's is, removes the session's documents right after the question has named them.
    const second = openSearchIndex({ directory: join(scratch, 'index', INDEX_DIRECTORIES.conversation) });
    const group = String(index.catalogue.files()[0]!.id);
    let removed = 0;
    const conversation = index.conversation;
    const interleaved: SessionIndex = { ...index, conversation: {
      ...conversation, read: <T>(inside: () => T) => conversation.read(inside as never) as T, counts: () => conversation.counts(), digestOf: (key: string) => conversation.digestOf(key),
      words: (...given: Parameters<typeof conversation.words>) => conversation.words(...given),
      wordKeys: (...given: Parameters<typeof conversation.wordKeys>) => {
        const keys = conversation.wordKeys(...given);
        while (second.removeGroup(group).more) { /* until none is left */ }
        removed += 1;
        return keys;
      },
    } as SessionIndex['conversation'] };
    const during = found(interleaved, { query: 'needle' });
    second.close();
    assert.equal(removed, 1);
    assert.deepEqual(during, whole, 'the answer is that of the index as the question found it');
    // The next question sees the index as it is now.
    assert.deepEqual({ sessions: found(index, { query: 'needle' }).sessions, hits: found(index, { query: 'needle' }).hits.length }, { sessions: 0, hits: 0 });
  });
});

test('literal: a candidate whose text cannot be read back is neither a hit nor a miss: the count is not exact, and the answer says why', async () => {
  await withBench('none', async ({ scratch, corpus, bench, index }) => {
    const filler = Array.from({ length: 80 }, (_, at) => toolResult(100 + at, `filler ${'lorem ipsum dolor '.repeat(12)}${at}`));
    const changing = corpus.mainPath('--p--', 'changing');
    write(changing, [header('changing', scratch, day(2)), ...filler.slice(0, 40), user(1, 'the harbour light was told of'), ...filler.slice(40)]);
    const twice = corpus.mainPath('--p--', 'twice');
    write(twice, [header('twice', scratch, day(1)), ...filler.slice(0, 40), user(1, 'a harbour light, first'), user(2, 'a harbour light, second, with more said'), ...filler.slice(40)]);
    await bench.pass('everything');
    const inPlace = (path: string, from: string, to: string): void => {
      const descriptor = openSync(path, 'r+');
      writeSync(descriptor, to, readFileSync(path).indexOf(from));
      closeSync(descriptor);
    };
    // Other words of the lines change, in place and between the worker's windows; 'harbour light' is still in both.
    inPlace(changing, 'told of', 'said of');
    inPlace(twice, 'with more said', 'with less said');

    const answer = found(index, { query: 'harbour light', mode: 'literal' });
    assert.deepEqual(answer.hits.map((hit) => hit.session.session), ['twice']);
    assert.deepEqual({ sessions: answer.sessions, exact: answer.exact, unchecked: answer.unchecked, unreadable: answer.unreadable, undecided: answer.undecided, cut: answer.cut },
      { sessions: 1, exact: false, unchecked: 0, unreadable: 2, undecided: 1, cut: false }, 'the session whose only candidate cannot be read may be a second one');
    assert.equal(answer.hits[0]!.more, null, 'a hit whose other candidate cannot be read has no count of further parts');
    // Without the candidate that could not be read, the same questions are exact.
    const other = found(index, { query: 'harbour light', mode: 'literal', filter: { ...ALL, session: 'changing' } });
    assert.deepEqual({ sessions: other.sessions, exact: other.exact, undecided: other.undecided }, { sessions: 0, exact: false, undecided: 1 });
    assert.deepEqual({ sessions: found(index, { query: 'filler lorem', mode: 'literal' }).sessions, exact: found(index, { query: 'filler lorem', mode: 'literal' }).exact }, { sessions: 2, exact: true });
  });
});

test('literal: every candidate left uncompared is counted, also in a session that is a hit already; only the others leave the count open', async () => {
  await withBench('none', async ({ scratch, corpus, bench, index }) => {
    write(corpus.mainPath('--p--', 'one'), [header('one', scratch, day(1)), user(1, 'a needle here'), user(2, 'a needle there'), assistant(3, [text('and a needle again')])]);
    await bench.pass('everything');
    // The time for comparing is over once one text was read back to be compared.
    let compared = 0, asked = false;
    const counting: SessionIndex = { ...index, read: (key) => { if (asked) compared += 1; asked = false; return index.read(key); } };
    const answer = found(counting, { query: 'needle', mode: 'literal', limit: 1 }, { over: () => { asked = compared < 1; return !asked; } });
    assert.deepEqual({ hits: answer.hits.length, sessions: answer.sessions, exact: answer.exact, unchecked: answer.unchecked, undecided: answer.undecided, more: answer.hits[0]!.more },
      { hits: 1, sessions: 1, exact: true, unchecked: 2, undecided: 0, more: null });
    assert.deepEqual(found(index, { query: 'needle', mode: 'literal', limit: 1 }).hits[0]!.more, { conversation: 2, activity: 0 });
  });
});

test('a literal of spaces is a text to look for', async () => {
  await withBench('none', async ({ scratch, corpus, bench, index }) => {
    write(corpus.mainPath('--p--', 'spaced'), [header('spaced', scratch, day(1)), user(1, 'left   right'), user(2, 'left  right')]);
    write(corpus.mainPath('--p--', 'plain'), [header('plain', scratch, day(2)), user(1, 'left right')]);
    await bench.pass('everything');
    const answer = found(index, { query: '   ', mode: 'literal' });
    assert.deepEqual(answer.hits.map((hit) => [hit.session.session, hit.excerpt, hit.more]), [['spaced', 'left right', { conversation: 0, activity: 0 }]]);
    assert.equal(answer.exact, true);
  });
});

test('a bound of time finer than a millisecond is on the side of a start that it is written on', async () => {
  await withBench('none', async ({ scratch, corpus, bench, index }) => {
    write(corpus.mainPath('--p--', 'at-ten'), [header('at-ten', scratch, '2026-12-06T10:00:00.000Z'), user(1, 'the needle')]);
    await bench.pass('everything');
    const asking = { index, redaction: NO_REDACTION, ownFile: null };
    const sessions = (filter: Partial<Filter>): number[] => {
      const listed = list(asking, { kind: 'list', filter: { ...ALL, ...filter }, limit: 5, offset: 0, setting: 'everything', ...FIRST_PAGE });
      assert.ok(listed.kind === 'listed');
      return [found(index, { query: 'needle', filter: { ...ALL, ...filter } }).sessions, found(index, { query: 'needle', mode: 'literal', filter: { ...ALL, ...filter } }).sessions, listed.total];
    };
    const [start, within] = [instantOf('2026-12-06T10:00:00.000Z')!, instantOf('2026-12-06T10:00:00.0001Z')!];
    assert.deepEqual(sessions({ after: start }), [1, 1, 1], 'a session that started at the bound started "at this time or later"');
    assert.deepEqual(sessions({ after: within }), [0, 0, 0], 'a bound a tenth of a millisecond later is later than the start');
    assert.deepEqual(sessions({ before: within }), [1, 1, 1], 'and the start is before it');
    assert.deepEqual(sessions({ before: start }), [0, 0, 0]);
  });
});

test('the beginning of a first prompt is given only as it was indexed: not of a line that changed, and not of another file at the path', async () => {
  await withBench('none', async ({ scratch, corpus, bench, index }) => {
    const filler = Array.from({ length: 80 }, (_, at) => toolResult(100 + at, `filler ${'lorem ipsum dolor '.repeat(12)}${at}`));
    const [changed, replaced, kept] = ['changed', 'replaced', 'kept'].map((name) => corpus.mainPath('--p--', name));
    for (const [at, path] of [changed, replaced, kept].entries()) write(path!, [header(['changed', 'replaced', 'kept'][at]!, scratch, day(at + 1)), ...filler.slice(0, 40), user(1, 'the first prompt holds a needle'), ...filler.slice(40)]);
    await bench.pass('everything');
    const prompts = (): Record<string, string | null> => {
      const listed = list({ index, redaction: NO_REDACTION, ownFile: null }, { kind: 'list', filter: ALL, limit: 5, offset: 0, setting: 'everything', ...FIRST_PAGE });
      assert.ok(listed.kind === 'listed');
      return Object.fromEntries(listed.sessions.map((session) => [session.session, session.prompt]));
    };
    assert.deepEqual(prompts(), { changed: 'the first prompt holds a needle', replaced: 'the first prompt holds a needle', kept: 'the first prompt holds a needle' });

    // One line changes in place; another file, of another session's text, is put at the second path.
    const descriptor = openSync(changed!, 'r+');
    writeSync(descriptor, 'another prompt', readFileSync(changed!).indexOf('the first prom'));
    closeSync(descriptor);
    writeFileSync(`${replaced}.new`, readFileSync(replaced!).toString().replace('the first prompt holds a needle', 'what another session was asked'));
    renameSync(`${replaced}.new`, replaced!);
    assert.deepEqual(prompts(), { changed: null, replaced: null, kept: 'the first prompt holds a needle' });
    const hits = found(index, { query: 'needle' }).hits;
    assert.deepEqual(Object.fromEntries(hits.map((hit) => [hit.session.session, [hit.session.prompt, hit.excerpt]])),
      { changed: [null, null], replaced: [null, null], kept: ['the first prompt holds a needle', 'the first prompt holds a needle'] }, 'neither the excerpt nor the prompt is other text than the indexed one');
    const out = read({ index, redaction: NO_REDACTION, ownFile: null }, { kind: 'read', session: 'replaced', place: null, direction: 'around', setting: 'everything', ownFile: null });
    assert.ok(out.kind === 'refused' && /was replaced/.test(out.reason));
  });
});

test('a session\'s name is redacted as every text is, in list, find and read', async () => {
  await withBench('repository', async ({ scratch, corpus, bench, index }) => {
    write(corpus.mainPath('--p--', 'named'), [header('named', scratch, day(1)), user(1, 'the needle'), { type: 'session_info', id: 'n', parentId: null, timestamp: day(1), name: 'rotate token=abcd1234efgh5678 today' }]);
    await bench.pass('everything');
    const asking = { index, redaction: repositoryRedaction(), ownFile: null };
    const listed = list(asking, { kind: 'list', filter: ALL, limit: 5, offset: 0, setting: 'everything', ...FIRST_PAGE });
    const hit = find(asking, { kind: 'find', query: 'needle', mode: 'words', filter: ALL, limit: 5, offset: 0, setting: 'everything', ...FIRST_PAGE }, UNBOUNDED);
    const out = read(asking, { kind: 'read', session: 'named', place: null, direction: 'around', setting: 'everything', ownFile: null });
    assert.ok(listed.kind === 'listed' && hit.kind === 'found' && out.kind === 'read');
    for (const session of [listed.sessions[0]!, hit.hits[0]!.session, out.session]) assert.deepEqual({ name: session.name, prompt: session.prompt }, { name: 'rotate token=[REDACTED] today', prompt: null });
    assert.ok(!JSON.stringify([listed, hit, out]).includes('abcd1234efgh5678'));
  });
});

test('two files of one session id: both are found, each is read at its own place, and only the file of the session that asks is "this session"', async () => {
  await withBench('none', async ({ scratch, corpus, bench, index }) => {
    const [here, there] = [corpus.mainPath('--here--', 'shared'), corpus.mainPath('--there--', 'shared')];
    for (const name of ['here', 'there']) mkdirSync(join(scratch, name));
    write(here, [header('shared', join(scratch, 'here'), day(2)), user(1, 'the needle of this project')]);
    write(there, [header('shared', join(scratch, 'there'), day(1)), user(1, 'the needle of the other project')]);
    await bench.pass('everything');
    const asking = { index, redaction: NO_REDACTION, ownFile: here };
    const ask = (filter: Partial<Filter>) => {
      const answer = find(asking, { kind: 'find', query: 'needle', mode: 'words', filter: { ...ALL, ...filter }, limit: 5, offset: 0, setting: 'everything', view: null, ownFile: here }, UNBOUNDED);
      assert.ok(answer.kind === 'found');
      return answer.hits.map((hit) => ({ excerpt: hit.excerpt, own: hit.session.own, project: hit.session.project, place: hit.place }));
    };
    const both = ask({ session: 'shared' });
    assert.deepEqual(both.map((hit) => [hit.excerpt, hit.own]).sort(), [['the needle of the other project', false], ['the needle of this project', true]]);
    assert.deepEqual(ask({ session: 'shared', project: both.find((hit) => !hit.own)!.project }).map((hit) => [hit.excerpt, hit.own]), [['the needle of the other project', false]]);
    for (const hit of both) {
      const out = read(asking, { kind: 'read', session: 'shared', place: hit.place, direction: 'around', setting: 'everything', ownFile: here });
      assert.ok(out.kind === 'read');
      assert.deepEqual({ text: out.entries.find((entry) => entry.asked)!.parts[0]!.text, own: out.session.own }, { text: hit.excerpt, own: hit.own });
    }
    const listed = list(asking, { kind: 'list', filter: ALL, limit: 5, offset: 0, setting: 'everything', view: null, ownFile: here });
    assert.ok(listed.kind === 'listed');
    assert.deepEqual(listed.sessions.map((session) => session.own), [true, false]);
  });
});

test('read: each way within its bound also where the first entry alone is larger, and reading on still moves', async () => {
  await withBench('none', async ({ scratch, corpus, bench, index }) => {
    const big = (at: number): Entry => assistant(at, Array.from({ length: 4 }, (_, block) => text(`block ${block} of entry ${at} ${'short words '.repeat(200)}`)));
    const path = corpus.mainPath('--p--', 'big');
    write(path, [header('big', scratch, day(1)), big(1), big(2), user(3, 'the needle between'), big(4), big(5)]);
    await bench.pass('everything');
    const asking = { index, redaction: NO_REDACTION, ownFile: null };
    const out = (place: string | null, direction: 'around' | 'before' | 'after'): ReadOut => {
      const answer = read(asking, { kind: 'read', session: 'big', place, direction, setting: 'everything', ownFile: null });
      if (answer.kind !== 'read') throw new Error('not read');
      return answer;
    };
    const bytesOf = (entries: ReadOut['entries']): number => entries.reduce((sum, entry) => sum + entry.parts.reduce((bytes, part) => bytes + Buffer.byteLength(part.text), 0), 0);
    const hit = found(index, { query: 'needle' }).hits[0]!;
    const around = out(hit.place, 'around');
    const asked = around.entries.findIndex((entry) => entry.asked);
    assert.equal(asked, 1, 'one entry before the place: the first of that way, cut to the bound');
    assert.ok(bytesOf(around.entries.slice(0, asked)) <= READ_BYTES_EACH_WAY && bytesOf(around.entries.slice(asked)) <= READ_BYTES_EACH_WAY);
    assert.equal(bytesOf(around.entries.slice(0, asked)), READ_BYTES_EACH_WAY, 'the first entry fills its way and no more');
    assert.deepEqual(around.entries[0]!.parts.map((part) => [Buffer.byteLength(part.text), part.cutBytes > 0]), [[2000, true], [2000, true], [2000, true]]);
    assert.equal(around.entries[0]!.partsLeftOut, 1);

    // From the beginning: the first entry alone is larger than the bound; each further read moves on by an entry.
    const places: string[] = [];
    for (let answer = out(null, 'around'), reads = 0; ; answer = out(answer.later, 'after'), reads += 1) {
      assert.ok(bytesOf(answer.entries) <= READ_BYTES_EACH_WAY && answer.entries.length >= 1);
      places.push(...answer.entries.map((entry) => entry.place));
      if (answer.later === null) break;
      assert.ok(reads < 20);
    }
    assert.equal(new Set(places).size, 5);
    assert.equal(places.length, 5, 'every entry once');
    const back: string[] = [];
    for (let answer = out(`${keyOfPlace(hit.place).split(':')[0]}:${readFileSync(path).length}`, 'before'); ; answer = out(answer.earlier, 'before')) {
      assert.ok(bytesOf(answer.entries) <= READ_BYTES_EACH_WAY);
      back.unshift(...answer.entries.map((entry) => entry.place));
      if (answer.earlier === null) break;
    }
    assert.deepEqual(back, places);
  });
});

test('read at a hit shows the passage that was found: a later block of an entry of many, and what lies beyond the cut of a long result', async () => {
  await withBench('none', async ({ scratch, corpus, bench, index }) => {
    write(corpus.mainPath('--p--', 'deep'), [
      header('deep', scratch, day(1)),
      assistant(1, [...Array.from({ length: 11 }, (_, block) => text(`block ${block} ${'padding words '.repeat(100)}`)), text('the twelfth block holds the needle'), text('a thirteenth block')]),
      toolResult(2, `${'output line '.repeat(1500)}and far down the haystack word stands ${'more output '.repeat(500)}`),
    ]);
    await bench.pass('everything');
    const asking = { index, redaction: NO_REDACTION, ownFile: null };
    for (const [query, mode] of [['needle', 'words'], ['holds the needle', 'literal'], ['haystack', 'words'], ['the haystack word', 'literal']] as const) {
      const hit = found(index, { query, mode }).hits[0]!;
      const out = read(asking, { kind: 'read', session: 'deep', place: hit.place, direction: 'around', setting: 'everything', ownFile: null });
      assert.ok(out.kind === 'read');
      const entry = out.entries.find((candidate) => candidate.asked)!;
      const part = entry.parts.filter((candidate) => candidate.asked);
      assert.equal(part.length, 1, `${query}: one part of the entry is the one asked for`);
      assert.ok(part[0]!.text.includes(query.split(' ').at(-1)!), `${query}: and it shows the passage`);
      assert.ok(entry.parts.length <= PARTS_AN_ENTRY);
      const shown = entry.parts.reduce((bytes, each) => bytes + Buffer.byteLength(each.text), 0);
      assert.ok(shown <= READ_BYTES_EACH_WAY);
      if (query.includes('haystack')) {
        assert.ok(Buffer.byteLength(part[0]!.text) <= RESULT_BYTES && part[0]!.skippedBytes > 15_000 && part[0]!.cutBytes > 1_000, 'the result is cut on both sides of the passage, within its bound');
      } else {
        assert.equal(entry.partsLeftOut, 13 - entry.parts.length);
        assert.ok(entry.partsLeftOut > 0);
      }
    }
    // A place without a part, as read gives it to read on, shows the entry from its first part.
    const plain = read(asking, { kind: 'read', session: 'deep', place: keyOfPlace(found(index, { query: 'needle' }).hits[0]!.place).split(':').slice(0, 2).join(':'), direction: 'after', setting: 'everything', ownFile: null });
    assert.ok(plain.kind === 'read' && plain.entries[0]!.parts[0]!.text.startsWith('block 0') && plain.entries[0]!.parts.every((part) => !part.asked));
  });
});
