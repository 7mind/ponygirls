// The count of an answer when the session that asks is one of those counted: the line of the count says so, in
// `find` and in `list`, on every page and where a count is "at least"; without that session among them the line
// is as it was.
import assert from 'node:assert/strict';
import { join } from 'node:path';
import test from 'node:test';
import { answerText } from '../src/answer-text.ts';
import { find, identityOfFile, list, type Budget } from '../src/asked.ts';
import type { Filter } from '../src/question.ts';
import { Corpus, NO_REDACTION, holdingBench, user, withScratch, write } from './support.ts';

const UNBOUNDED: Budget = { over: () => false };
const ALL: Filter = { project: null, session: null, after: null, before: null };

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
