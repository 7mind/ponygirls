// Tool results whose text their tool's extension may withhold from a provider (`details.guarded` is true, or
// `details.forwarded` is a non-empty list, or an earlier search result of `blabber`): the index leaves them where
// they are. Their text is in neither index, in no excerpt and in no count, and `read` says that it is withheld.
import assert from 'node:assert/strict';
import { mkdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import test from 'node:test';
import { SOURCES_SHA256 } from '@ponygirls/chronicle-privacy/identity.js';
import { answerText } from '../src/answer-text.ts';
import { find, identityOfFile, list, read, type Budget } from '../src/asked.ts';
import { partDocuments, putPart } from '../src/engine.ts';
import { READ_BYTES_EACH_WAY, WITHHELD_BYTES, type Filter, type Found, type ReadOut } from '../src/question.ts';
import { OWN_RULE_SOURCES, identityOf, repositoryRedaction } from '../src/redaction.ts';
import type { SessionIndex } from '../src/session-index.ts';
import { FIRST_PAGE } from './recall-support.ts';
import { Corpus, MARKER, NO_REDACTION, assistant, documentsOf, expectedDocuments, holdingBench, text, toolCall, toolResult, user, withScratch, write, type Entry } from './support.ts';

const UNBOUNDED: Budget = { over: () => false };
const ALL: Filter = { project: null, session: null, after: null, before: null };
const header = (session: string, cwd: string): Entry => ({ type: 'session', version: 3, id: session, timestamp: '2026-11-01T08:00:00.000Z', cwd });
/** A tool result as Pi writes it, of a tool and with the details that the tool gave. */
export function resultOf(at: number, tool: string, text: string, details: unknown): Entry {
  const plain = toolResult(at, text) as { message: Entry };
  return { ...plain, message: details === undefined ? { ...plain.message, toolName: tool } : { ...plain.message, toolName: tool, details } };
}
const found = (index: SessionIndex, query: string, mode: 'words' | 'literal'): Found => {
  const answer = find({ index, redaction: NO_REDACTION, own: null }, { kind: 'find', query, mode, filter: ALL, limit: 10, offset: 0, setting: 'everything', ...FIRST_PAGE }, UNBOUNDED);
  if (answer.kind !== 'found') throw new Error(answer.reason);
  return answer;
};
const readAll = (index: SessionIndex, session: string): ReadOut => {
  const out = read({ index, redaction: NO_REDACTION, own: null }, { kind: 'read', session, place: null, direction: 'around', setting: 'everything', ownFile: null });
  if (out.kind !== 'read') throw new Error(out.reason);
  return out;
};

test('a search result of blabber that is marked as guarded is not found by its text, and read does not show it', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    write(corpus.mainPath('--p--', 'chat'), [
      header('chat', scratch), user(1, 'what did the room say about the ledger'),
      assistant(2, [toolCall('blabber', { action: 'search', query: 'ledger' })]),
      resultOf(3, 'blabber', 'room general, message 41: the quiet harbour ledger is kept by Mara', { action: 'search', v: 1, endpoint: 'https://chat.example', owner: 'pavel', room: 'general', guarded: true }),
      assistant(4, [text('The room named a keeper.')]),
    ]);
    const bench = holdingBench({ root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory });
    try {
      await bench.pass('everything');
      const index = bench.index;
      const byWords = found(index, 'harbour ledger', 'words');
      const byLiteral = found(index, 'quiet harbour ledger', 'literal');
      const shown = JSON.stringify(readAll(index, 'chat'));
      assert.deepEqual({
        byWords: { sessions: byWords.sessions, excerpts: byWords.hits.map((hit) => hit.excerpt) },
        byLiteral: { sessions: byLiteral.sessions, excerpts: byLiteral.hits.map((hit) => hit.excerpt) },
        readShowsTheText: shown.includes('harbour'),
      }, { byWords: { sessions: 0, excerpts: [] }, byLiteral: { sessions: 0, excerpts: [] }, readShowsTheText: false });
      // What stands beside it is there as before: the call's arguments and the conversation.
      assert.equal(found(index, 'ledger', 'words').sessions, 1);
      assert.ok(shown.includes('{\\"action\\":\\"search\\",\\"query\\":\\"ledger\\"}') && shown.includes('The room named a keeper.'));
    } finally {
      bench.close();
    }
  });
});

// ------------------------------------------------------------------ every form of the rule, and every form that is none

interface Case { readonly name: string; readonly tool: unknown; readonly details: unknown; readonly withheld: boolean }
const SEARCH_MARK = { action: 'search', v: 1, endpoint: 'https://chat.example', owner: 'pavel', room: 'general' };
const CASES: readonly Case[] = [
  { name: 'guarded', tool: 'blabber', details: { ...SEARCH_MARK, guarded: true }, withheld: true },
  { name: 'forwarded', tool: 'recall', details: { notice: 'n', groups: [], silent: [], forwarded: [{ tool: 'blabber', details: SEARCH_MARK }] }, withheld: true },
  { name: 'earlier', tool: 'blabber', details: SEARCH_MARK, withheld: true },
  { name: 'othertool', tool: 'vault_lookup', details: { guarded: true }, withheld: true },
  { name: 'both', tool: 'recall', details: { guarded: true, forwarded: [{ tool: 'x', details: null }] }, withheld: true },
  { name: 'unnamed', tool: 17, details: { guarded: true }, withheld: true },
  { name: 'reading', tool: 'blabber', details: { action: 'read', room: 'general', count: 3, firstSeq: 1, lastSeq: 3 }, withheld: false },
  { name: 'roster', tool: 'blabber', details: { action: 'who', room: 'general', count: 2, online: 1 }, withheld: false },
  { name: 'searchofanother', tool: 'bash', details: { action: 'search' }, withheld: false },
  { name: 'nodetails', tool: 'bash', details: undefined, withheld: false },
  { name: 'null', tool: 'bash', details: null, withheld: false },
  { name: 'array', tool: 'bash', details: [{ guarded: true }], withheld: false },
  { name: 'string', tool: 'bash', details: 'guarded', withheld: false },
  { name: 'number', tool: 'bash', details: 1, withheld: false },
  { name: 'guardedtext', tool: 'bash', details: { guarded: 'true' }, withheld: false },
  { name: 'guardedone', tool: 'bash', details: { guarded: 1 }, withheld: false },
  { name: 'guardedfalse', tool: 'blabber', details: { action: 'read', guarded: false }, withheld: false },
  { name: 'forwardedempty', tool: 'recall', details: { notice: 'n', groups: [], silent: [], forwarded: [] }, withheld: false },
  { name: 'forwardedtext', tool: 'recall', details: { forwarded: 'blabber' }, withheld: false },
  { name: 'forwardedobject', tool: 'recall', details: { forwarded: { length: 1, 0: { tool: 'blabber' } } }, withheld: false },
  { name: 'nested', tool: 'bash', details: { inner: { guarded: true, forwarded: [1] } }, withheld: false },
];
/** The text of a case's result: its name is a word that stands nowhere else. */
const textOf = (each: Case): string => `${MARKER} room general, message 41: the ${each.name} lantern ledger`;
const WITHHELD_LINE = (tool: string): string => `   tool result${tool === '' ? '' : ` of ${JSON.stringify(tool)}`}: withheld, because this tool guards the text of its results`;

test('every form of a guarded result is left out of both indices, of every excerpt and of every count, and read says that it is withheld; every other form of details is indexed as before', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    const projects = ['one', 'two'].map((name) => { const directory = join(scratch, name); mkdirSync(directory); return directory; });
    const files = CASES.map((each, at) => {
      const path = corpus.mainPath(`--${at % 2}--`, each.name);
      write(path, [
        { type: 'session', version: 3, id: each.name, timestamp: new Date(Date.parse('2026-11-01T08:00:00.000Z') + at * 3_600_000).toISOString(), cwd: projects[at % 2]! },
        user(1, `${MARKER} a prompt of ${each.name}`), assistant(2, [toolCall('some_tool', { action: 'search', query: `${MARKER} asked` })]),
        resultOf(3, each.tool as string, textOf(each), each.details), assistant(4, [text(`${MARKER} an answer`)]),
      ]);
      return { path, origin: 'main' as const, each, project: projects[at % 2]! };
    });
    const bench = holdingBench({ root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory });
    try {
      await bench.pass('everything');
      const index = bench.index;
      const asking = { index, redaction: NO_REDACTION, own: null };
      // The index holds what a count by other code says it must: every part but the guarded results.
      const expected = expectedDocuments(corpus, files, 'everything', NO_REDACTION);
      assert.deepEqual(documentsOf(index.activity, index, corpus), expected.activity);
      assert.deepEqual(documentsOf(index.conversation, index, corpus), expected.conversation);
      assert.equal(expected.activity.length, CASES.length + CASES.filter((each) => !each.withheld).length, 'a call a session, and a result where it is not guarded');
      for (const { path, each, project } of files) {
        const row = index.catalogue.fileAt(path)!;
        // By words and by an exact text, in the session's project and in all.
        for (const [query, mode] of [[`${each.name} lantern`, 'words'], [`the ${each.name} lantern ledger`, 'literal'], ['general, message 41', 'literal']] as const) {
          for (const scope of [project, null]) {
            const answer = find(asking, { kind: 'find', query, mode, filter: { ...ALL, project: scope, session: each.name }, limit: 10, offset: 0, setting: 'everything', ...FIRST_PAGE }, UNBOUNDED);
            assert.ok(answer.kind === 'found');
            assert.deepEqual({ sessions: answer.sessions, exact: answer.exact, unreadable: answer.unreadable, excerpts: answer.hits.map((hit) => hit.excerpt) },
              { sessions: each.withheld ? 0 : 1, exact: true, unreadable: 0, excerpts: each.withheld ? [] : [textOf(each)] }, `${each.name}: ${mode} "${query}" in ${scope === null ? 'all' : 'its project'}`);
          }
        }
        // The catalogue's counts of text by kind.
        assert.deepEqual(index.catalogue.textSeenOf(row.id).result, each.withheld ? { parts: 0, bytes: 0 } : { parts: 1, bytes: Buffer.byteLength(textOf(each)) }, `${each.name}: the count of results`);
        assert.deepEqual(index.catalogue.textSeenOf(row.id).call.parts, 1);
        // read, from the beginning and at the result's own position.
        const whole = readAll(index, each.name);
        const position = whole.entries[2]!;
        const at = read(asking, { kind: 'read', session: each.name, place: position.place, direction: 'after', setting: 'everything', ownFile: null });
        assert.ok(at.kind === 'read');
        for (const [out, entry] of [[whole, position], [at, at.entries[0]!]] as const) {
          const tool = typeof each.tool === 'string' ? each.tool : '';
          assert.deepEqual({ withheld: entry.withheld, parts: entry.parts.map((part) => [part.kind, part.text]) },
            each.withheld ? { withheld: tool, parts: [] } : { withheld: null, parts: [['result', textOf(each)]] }, `${each.name}: read`);
          assert.equal(JSON.stringify(out).includes('lantern'), !each.withheld, `${each.name}: the text in what read gives`);
          const lines = answerText({ kind: 'answered', answer: out }, 0, 4_000).split('\n');
          assert.equal(lines.includes(WITHHELD_LINE(tool)), each.withheld, `${each.name}: the line that says it is withheld`);
          assert.equal(lines.some((line) => line.includes('withheld')), each.withheld);
        }
        // What stands beside the result is there in every case: the call's arguments, the prompt, the answer.
        assert.deepEqual(whole.entries.map((entry) => entry.parts.map((part) => part.kind)), [['user'], ['call'], each.withheld ? [] : ['result'], ['assistant']]);
        assert.equal(whole.entries[1]!.parts[0]!.text, `{"action":"search","query":"${MARKER} asked"}`);
      }
      // The counts of the whole index, and nothing that could not be read.
      assert.deepEqual(index.catalogue.textSeen('main').result.parts, CASES.filter((each) => !each.withheld).length);
      assert.ok(index.catalogue.files().every((file) => file.unreadableParts === 0 && file.skippedLines === 0));
      assert.ok(CASES.filter((each) => each.withheld).length >= 6 && CASES.filter((each) => !each.withheld).length >= 12);
    } finally {
      bench.close();
    }
  });
});

test('a guarded result of a content that is one string, of several blocks, and without text; and a way of read that is all withheld results stays within its bound', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    const guarded = { guarded: true };
    const withContent = (at: number, content: unknown): Entry => { const plain = resultOf(at, 'blabber', 'x', guarded) as { message: Entry }; return { ...plain, message: { ...plain.message, content } }; };
    write(corpus.mainPath('--p--', 'forms'), [
      header('forms', scratch), user(1, 'a prompt'),
      withContent(2, 'the lantern ledger as one string'),
      withContent(3, [{ type: 'text', text: 'the lantern ledger, block one' }, { type: 'image', data: 'aGVsbG8=', mimeType: 'image/png' }, { type: 'text', text: 'the lantern ledger, block two' }]),
      withContent(4, [{ type: 'text', text: '' }]), withContent(5, []), withContent(6, null),
      user(7, 'the last prompt'),
    ]);
    write(corpus.mainPath('--p--', 'many'), [header('many', scratch), ...Array.from({ length: 150 }, (_, at) => resultOf(at + 1, 'blabber', `the lantern ledger ${at}`, guarded)), user(200, 'after them all')]);
    const bench = holdingBench({ root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory });
    try {
      await bench.pass('everything');
      const index = bench.index;
      assert.equal(found(index, 'lantern ledger', 'words').sessions, 0);
      assert.equal(found(index, 'lantern ledger', 'literal').sessions, 0);
      assert.equal(partDocuments(index.activity), 0, 'no part in the activity index');
      // A result with text is said to be withheld; one without any text is passed over, as it was.
      assert.deepEqual(readAll(index, 'forms').entries.map((entry) => [entry.withheld, entry.parts.map((part) => part.text)]), [[null, ['a prompt']], ['blabber', []], ['blabber', []], [null, ['the last prompt']]]);
      // Each withheld line counts for the bound of a way: reading on comes to the end, each entry once.
      const asking = { index, redaction: NO_REDACTION, own: null };
      const seen: string[] = [];
      let reads = 0;
      for (let out = readAll(index, 'many'); ; reads += 1) {
        assert.ok(out.entries.length * WITHHELD_BYTES <= READ_BYTES_EACH_WAY + WITHHELD_BYTES && out.entries.length >= 1);
        seen.push(...out.entries.map((entry) => entry.place));
        if (out.later === null) break;
        const next = read(asking, { kind: 'read', session: 'many', place: out.later, direction: 'after', setting: 'everything', ownFile: null });
        assert.ok(next.kind === 'read' && reads < 20);
        out = next;
      }
      assert.deepEqual([seen.length, new Set(seen).size, reads >= 2], [151, 151, true]);
    } finally {
      bench.close();
    }
  });
});

// ------------------------------------------------------------------------------- an index built before the rule

test('an index built without the rule holds the guarded text; no answer of it claims to be whole or shows the text, and one pass of the worker leaves the text nowhere', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    const guardedText = `${MARKER} room general, message 41: the quiet harbour ledger is kept by Mara`;
    const path = corpus.mainPath('--p--', 'chat');
    const entries = [header('chat', scratch), user(1, `${MARKER} what did the room say`), assistant(2, [toolCall('blabber', { action: 'search', query: `${MARKER} ledger` })]),
      resultOf(3, 'blabber', guardedText, { ...SEARCH_MARK, guarded: true }), toolResult(4, `${MARKER} an open result about a harbour`)];
    write(path, entries);
    const redaction = repositoryRedaction();
    const bench = holdingBench({ root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory, redaction });
    try {
      await bench.pass('everything');
      const index = bench.index;
      // The index as a worker without the rule left it: the result's text is a document under its key, and the
      // identity of the texts is that of the same sources without the rule's.
      const without = identityOf(SOURCES_SHA256, OWN_RULE_SOURCES.filter((source) => source !== './guarded.ts').map((source) => readFileSync(new URL(source, new URL('../src/redaction.ts', import.meta.url)))));
      const row = index.catalogue.fileAt(path)!;
      const offset = readFileSync(path).indexOf(JSON.stringify(entries[3]));
      assert.ok(offset > 0);
      putPart(index.activity, { file: row.id, offset, place: 0 }, guardedText);
      index.catalogue.setTexts(without);
      assert.equal(index.activity.wordKeys('quiet harbour ledger', { kind: 'all' }).size, 1, 'the index holds the guarded text');

      // In between: whatever is asked, the answer says that the index is not whole, and the text is in none.
      const asking = { index, redaction, own: null };
      const between = [
        find(asking, { kind: 'find', query: 'quiet harbour ledger', mode: 'words', filter: ALL, limit: 10, offset: 0, setting: 'everything', ...FIRST_PAGE }, UNBOUNDED),
        find(asking, { kind: 'find', query: 'quiet harbour ledger', mode: 'literal', filter: ALL, limit: 10, offset: 0, setting: 'everything', ...FIRST_PAGE }, UNBOUNDED),
        list(asking, { kind: 'list', filter: ALL, limit: 10, offset: 0, setting: 'everything', ...FIRST_PAGE }),
        read(asking, { kind: 'read', session: 'chat', place: null, direction: 'around', setting: 'everything', ownFile: null }),
        read(asking, { kind: 'read', session: 'chat', place: `${row.id}:${offset}:0:5`, direction: 'around', setting: 'everything', ownFile: null }),
      ];
      for (const answer of between) {
        assert.ok(answer.kind !== 'refused');
        assert.equal(answer.state.built, false);
        assert.ok(!JSON.stringify(answer).includes('Mara') && !JSON.stringify(answer).includes('quiet'));
        assert.equal(answerText({ kind: 'answered', answer }, 0, 4_000).split('\n')[1], 'The index is not built yet, or is being built again: this answer is not whole.');
      }
      // Nothing of such an index is searched: a search would say of the guarded text whether it holds what is asked.
      for (const answer of between.slice(0, 2)) assert.ok(answer.kind === 'found' && answer.sessions === 0 && answer.hits.length === 0 && answer.unreadable === 0 && answer.unchecked === 0);
      assert.ok(between[4]!.kind === 'read' && between[4]!.passageGone && between[4]!.entries.every((entry) => !entry.asked));

      // One pass of this unit's worker.
      await bench.pass('everything');
      assert.equal(index.catalogue.texts(), redaction.identity);
      assert.equal(index.built(), true);
      for (const body of [index.conversation, index.activity]) {
        assert.equal(body.wordKeys('quiet harbour ledger', { kind: 'all' }).size, 0);
        assert.equal(body.wordKeys('mara', { kind: 'all' }).size, 0);
        const candidates = body.literalCandidates('quiet harbour', { kind: 'all' });
        assert.ok(candidates.kind === 'narrowed' && candidates.keys.size === 0);
      }
      for (const mode of ['words', 'literal'] as const) {
        const after = find(asking, { kind: 'find', query: 'quiet harbour ledger', mode, filter: ALL, limit: 10, offset: 0, setting: 'everything', ...FIRST_PAGE }, UNBOUNDED);
        assert.ok(after.kind === 'found');
        assert.deepEqual({ sessions: after.sessions, exact: after.exact, built: after.state.built, unread: after.state.unread.files }, { sessions: 0, exact: true, built: true, unread: 0 });
      }
      // What is not guarded is there again.
      assert.equal(found(index, 'open result harbour', 'words').sessions, 1);
      assert.deepEqual(documentsOf(index.activity, index, corpus), expectedDocuments(corpus, [{ path, origin: 'main' }], 'everything', redaction).activity);
    } finally {
      bench.close();
    }
  });
});

// ------------------------------------------------------------------------------------------ the count's clause

test('a count that includes the session that asks says so, in find and in list, whichever page that session is on', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    const paths = ['asker', 'other', 'third'].map((name, at) => {
      const path = corpus.mainPath('--p--', name);
      write(path, [{ type: 'session', version: 3, id: name, timestamp: `2026-11-0${at + 1}T08:00:00.000Z`, cwd: scratch }, user(1, name === 'third' ? 'nothing of the kind' : `where is the brass sextant, asks ${name}`)]);
      return path;
    });
    const bench = holdingBench({ root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory });
    try {
      await bench.pass('everything');
      const index = bench.index;
      const lines = (own: string | null, question: Record<string, unknown>, kind: 'find' | 'list'): { ownAmong: boolean; line: string; marked: number } => {
        const asking = { index, redaction: NO_REDACTION, own: identityOfFile(own) };
        const answer = kind === 'list' ? list(asking, { kind: 'list', filter: ALL, limit: 1, offset: 0, setting: 'everything', view: null, ownFile: own, ...question })
          : find(asking, { kind: 'find', query: 'brass sextant', mode: 'words', filter: ALL, limit: 1, offset: 0, setting: 'everything', view: null, ownFile: own, ...question }, UNBOUNDED);
        assert.ok(answer.kind !== 'refused');
        const text = answerText({ kind: 'answered', answer }, 0, 4_000).split('\n');
        return { ownAmong: answer.ownAmong, line: text[1]!, marked: text.filter((line) => line.endsWith('; this session') || line.includes('; this session;')).length };
      };
      const [asker, other, third] = paths as [string, string, string];
      for (const mode of ['words', 'literal'] as const) {
        // Asked from a session whose own prompt holds the words: it is one of the two, whether or not it is on the page.
        const fromAsker = lines(asker, { mode }, 'find');
        assert.deepEqual({ ownAmong: fromAsker.ownAmong, line: fromAsker.line }, { ownAmong: true, line: '2 sessions match, this session among them.' }, mode);
        const marks = [0, 1].map((offset) => { const first = offset === 0 ? null : find({ index, redaction: NO_REDACTION, own: identityOfFile(asker) }, { kind: 'find', query: 'brass sextant', mode, filter: ALL, limit: 1, offset: 0, setting: 'everything', view: null, ownFile: asker }, UNBOUNDED); return lines(asker, { mode, offset, view: first !== null && first.kind === 'found' ? first.view : null }, 'find'); });
        assert.deepEqual(marks.map((page) => [page.line, page.marked]).sort(), [['2 sessions match, this session among them.', 0], ['2 sessions match, this session among them.', 1]], `${mode}: the clause on both pages, the hit's own mark on one`);
        // From another session that matches too; from one that does not match; from none.
        assert.equal(lines(other, { mode }, 'find').line, '2 sessions match, this session among them.');
        assert.deepEqual(lines(third, { mode }, 'find'), { ownAmong: false, line: '2 sessions match.', marked: 0 }, `${mode}: asked from a session that does not match, the bytes are as before`);
        assert.deepEqual(lines(null, { mode }, 'find'), { ownAmong: false, line: '2 sessions match.', marked: 0 });
        // The asking session alone, and not at all.
        assert.equal(lines(asker, { mode, filter: { ...ALL, session: 'asker' } }, 'find').line, '1 session matches (this session).');
        assert.deepEqual(lines(asker, { mode, filter: { ...ALL, session: 'other' } }, 'find'), { ownAmong: false, line: '1 session matches.', marked: 0 });
      }
      // The first page of the list shows one session: asked from that one the row has its mark, asked from another
      // the clause is there all the same, though the asking session stands on a later page.
      const marked = [asker, other, third].map((own) => lines(own, {}, 'list'));
      assert.ok(marked.every((page) => page.ownAmong && page.line === '3 sessions, this session among them, newest first by the last entry.'));
      assert.deepEqual(marked.map((page) => page.marked).sort(), [0, 0, 1]);
      assert.deepEqual(lines(null, {}, 'list'), { ownAmong: false, line: '3 sessions, newest first by the last entry.', marked: 0 });
      assert.deepEqual(lines(asker, { filter: { ...ALL, session: 'other' } }, 'list'), { ownAmong: false, line: '1 session, newest first by the last entry.', marked: 0 });
      assert.equal(lines(asker, { filter: { ...ALL, session: 'asker' } }, 'list').line, '1 session (this session), newest first by the last entry.');
      // The later pages of a list, each asked with the view of the page before: the clause on every page, the row's mark on one.
      const pagesOfList: Array<{ line: string; marked: number }> = [];
      for (let offset = 0, view: string | null = null; offset < 3; offset += 1) {
        const answer = list({ index, redaction: NO_REDACTION, own: identityOfFile(asker) }, { kind: 'list', filter: ALL, limit: 1, offset, setting: 'everything', view, ownFile: asker });
        assert.ok(answer.kind === 'listed' && answer.ownAmong);
        view = answer.view;
        const shown = answerText({ kind: 'answered', answer }, offset, 4_000).split('\n');
        pagesOfList.push({ line: shown[1]!, marked: shown.filter((line) => line.includes('; this session;')).length });
      }
      assert.deepEqual(pagesOfList.map((page) => page.line), Array.from({ length: 3 }, () => '3 sessions, this session among them, newest first by the last entry.'));
      assert.deepEqual(pagesOfList.map((page) => page.marked).sort(), [0, 0, 1]);
      // A literal whose comparing the clock ended after the asking session was found and before the other was
      // compared: the count is "at least", and the asking session is known to be in it. `other` is the newer of
      // the two and is compared first.
      let asked = 0;
      const partly = find({ index, redaction: NO_REDACTION, own: identityOfFile(other) }, { kind: 'find', query: 'brass sextant', mode: 'literal', filter: ALL, limit: 5, offset: 0, setting: 'everything', view: null, ownFile: other }, { over: () => (asked += 1) > 1 });
      assert.ok(partly.kind === 'found');
      assert.deepEqual({ sessions: partly.sessions, exact: partly.exact, ownAmong: partly.ownAmong, undecided: partly.undecided, hits: partly.hits.map((hit) => [hit.session.session, hit.session.own]) },
        { sessions: 1, exact: false, ownAmong: true, undecided: 1, hits: [['other', true]] });
      assert.equal(answerText({ kind: 'answered', answer: partly }, 0, 4_000).split('\n')[1], 'At least 1 session matches (this session): what was not compared is said below.');
      // The same clock, asked from the session that was not reached: it is not known to be among the matches, and is not said to be.
      asked = 0;
      const unreached = find({ index, redaction: NO_REDACTION, own: identityOfFile(asker) }, { kind: 'find', query: 'brass sextant', mode: 'literal', filter: ALL, limit: 5, offset: 0, setting: 'everything', view: null, ownFile: asker }, { over: () => (asked += 1) > 1 });
      assert.ok(unreached.kind === 'found');
      assert.deepEqual({ sessions: unreached.sessions, exact: unreached.exact, ownAmong: unreached.ownAmong }, { sessions: 1, exact: false, ownAmong: false });
      assert.equal(answerText({ kind: 'answered', answer: unreached }, 0, 4_000).split('\n')[1], 'At least 1 session matches: what was not compared is said below.');
      // A literal whose comparing the clock ended before the asking session was reached does not say what it does not know.
      const cut = find({ index, redaction: NO_REDACTION, own: identityOfFile(asker) }, { kind: 'find', query: 'brass sextant', mode: 'literal', filter: ALL, limit: 5, offset: 0, setting: 'everything', view: null, ownFile: asker }, { over: () => true });
      assert.ok(cut.kind === 'found');
      assert.deepEqual({ sessions: cut.sessions, exact: cut.exact, ownAmong: cut.ownAmong }, { sessions: 0, exact: false, ownAmong: false });
      assert.equal(answerText({ kind: 'answered', answer: cut }, 0, 4_000).split('\n')[1], 'At least 0 sessions match: what was not compared is said below.');
    } finally {
      bench.close();
    }
  });
});
