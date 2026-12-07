// The context archive of the session's branch, through the tool `context_recall`.
import { Type, type Static } from 'typebox';
import { Check } from 'typebox/value';
import { errorReason, readCall, wholeFrom, type RecallHit, type RecallSource, type SourceQuery, type SourceRead, type SourceReading } from './source.ts';

export const ARCHIVE_TOOL = 'context_recall';
/** A read of the archive: the tool's action `read`. */
const READ: SourceRead = { tool: ARCHIVE_TOOL, always: { action: 'read' } };
/** The bounds of the tool's `find`: its query in UTF-16 units, and the hits of one page. */
export const ARCHIVE_LONGEST_QUERY = 128;
export const ARCHIVE_PAGE_HITS = 8;
const LITERAL = 'literal';

// What a read call is made of is held to what the tool's `read` takes: an answer with other coordinates is another form.
const place = { entryId: Type.String({ minLength: 1 }), sha256: Type.String({ pattern: '^[0-9a-f]{64}$' }), excerpt: Type.String(), readOffset: wholeFrom(0), readLimit: wholeFrom(0) };
const next = Type.Union([wholeFrom(0), Type.Null()]);
/** The answer of a literal `find`: every occurrence, in the order of the branch, with no count of them. */
const literalAnswer = Type.Object({ matches: Type.Array(Type.Object(place)), nextOffset: next });
/** The answer of `find` by words: ranked passages, and the archives the word search could not reach. */
const wordsAnswer = Type.Object({ hits: Type.Array(Type.Object({ ...place, score: Type.Number() })), total: wholeFrom(0), unindexed: wholeFrom(0), nextOffset: next });
type ArchivePlace = Static<typeof literalAnswer>['matches'][number];

function hitOf(found: ArchivePlace): RecallHit {
  // The read begins at the excerpt and goes on from there with the tool's own page.
  return { what: `archived tool text of entry ${found.entryId}`, excerpt: found.excerpt,
    read: readCall(READ, { entryId: found.entryId, sha256: found.sha256, offset: found.readOffset }) };
}

function read(text: string, query: SourceQuery): SourceReading {
  let answer: unknown;
  try { answer = JSON.parse(text); }
  catch { return { kind: 'unreadable' }; }
  if (query.mode === LITERAL) {
    if (!Check(literalAnswer, answer)) return { kind: 'unreadable' };
    return { kind: 'hits', hits: answer.matches.map(hitOf), total: answer.nextOffset === null ? answer.matches.length : null, partial: null };
  }
  if (!Check(wordsAnswer, answer)) return { kind: 'unreadable' };
  const partial = answer.unindexed === 0 ? null
    : `${answer.unindexed} archives of this branch are not indexed for words yet and were not searched; mode literal reaches them`;
  return { kind: 'hits', hits: answer.hits.map(hitOf), total: answer.total, partial };
}

export const ARCHIVE: RecallSource = {
  id: 'archive',
  title: 'Context archive',
  holds: "the context archive of this session: tool output and input that was moved out of the context on this branch",
  place: 'local',
  tools: [ARCHIVE_TOOL],
  offered: 'the context archive offers it while it is on for this session or this branch has archives',
  abilities: { modes: { lexical: 'words', literal: LITERAL, hybrid: null, semantic: null }, project: false, dates: false, longestQuery: ARCHIVE_LONGEST_QUERY },
  ownMode: 'words',
  reads: READ,
  plan: query => ({
    kind: 'call',
    call: { tool: ARCHIVE_TOOL, args: { action: 'find', mode: query.mode, query: query.query, limit: Math.min(query.limit, ARCHIVE_PAGE_HITS) } },
    searched: query.scope === 'all' ? "the archived tool text of this session's branch only: the archive reaches no other session"
      : "the archived tool text of this session's branch",
  }),
  read: (outcome, query) => outcome.isError ? { kind: 'failed', reason: errorReason(outcome.text) } : read(outcome.text, query),
};
