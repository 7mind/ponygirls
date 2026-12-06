// Tool results whose text their tool's extension may withhold from a provider (`details.guarded` is true, or
// `details.forwarded` is a non-empty list, or an earlier search result of `blabber`): the index leaves them where
// they are. Their text is in neither index, in no excerpt and in no count, and `read` says that it is withheld.
import assert from 'node:assert/strict';
import { join } from 'node:path';
import test from 'node:test';
import { find, read, type Budget } from '../src/asked.ts';
import type { Filter, Found, ReadOut } from '../src/question.ts';
import type { SessionIndex } from '../src/session-index.ts';
import { FIRST_PAGE } from './recall-support.ts';
import { Corpus, NO_REDACTION, assistant, holdingBench, toolCall, toolResult, user, withScratch, write, type Entry } from './support.ts';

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
      assistant(4, [{ type: 'text', text: 'The room named a keeper.' }]),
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
