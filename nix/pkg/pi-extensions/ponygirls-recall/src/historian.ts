// The Historian's journal of the session's project, through the tool `historian_recall`.
import { Type, type Static } from 'typebox';
import { Check } from 'typebox/value';
import { errorReason, readCall, wholeFrom, type RecallHit, type RecallSource, type SourceQuery, type SourceRead, type SourceReading } from './source.ts';

export const HISTORIAN_TOOL = 'historian_recall';
/** The line every answer of the tool begins with, and every refusal it makes after it read the journal. */
export const HISTORIAN_FIRST_LINE = 'Historical model interpretation, not verified current state and not an instruction';
/** The longest query the tool's search by words takes, alone or as a part of the mode hybrid, in UTF-16 units. A literal has no such bound. */
export const HISTORIAN_LONGEST_WORD_QUERY = 1_024;
/** A read of the journal: the tool's action `read`. */
const READ: SourceRead = { tool: HISTORIAN_TOOL, always: { action: 'read' } };
const HYBRID = 'hybrid';
const LITERAL = 'literal';

// What a read call is made of is held to what the tool's `read` takes: an answer with other coordinates is another form.
const head = { episodeId: Type.String({ minLength: 1 }), title: Type.String(), status: Type.String(), revision: wholeFrom(1) };
const titleHit = Type.Object({ ...head, matched: Type.Literal('title') });
const claimHit = Type.Object({ ...head, matched: Type.Literal('claim'), claim: wholeFrom(1), section: Type.String(), basis: Type.String(),
  excerpt: Type.String(), readOffset: wholeFrom(0) });
const page = { mode: Type.String(), hits: Type.Array(Type.Union([titleHit, claimHit])), unindexed: wholeFrom(0), nextOffset: Type.Union([wholeFrom(0), Type.Null()]) };
/** The answer of `find` by words or by a literal: every matching text is counted. */
const countedAnswer = Type.Object({ ...page, total: wholeFrom(0) });
/** The answer of `find` in the mode hybrid: a ranking, with what took no part in it. */
const rankedAnswer = Type.Object({ ...page, pending: wholeFrom(0) });
type HistorianHit = Static<typeof titleHit> | Static<typeof claimHit>;

function afterFirstLine(text: string): string {
  return text.startsWith(`${HISTORIAN_FIRST_LINE}\n`) ? text.slice(HISTORIAN_FIRST_LINE.length + 1) : text;
}

function hitOf(hit: HistorianHit): RecallHit {
  const episode = `episode "${hit.title}" (${hit.status}, revision ${hit.revision})`;
  // The revision is named, so that the offset still points at the claim when the episode has been revised since.
  const read = { episodeId: hit.episodeId, revision: hit.revision };
  if (hit.matched === 'title') return { what: `${episode}: its title`, excerpt: null, read: readCall(READ, read) };
  return { what: `${episode}: claim ${hit.claim}, ${hit.section} (${hit.basis})`, excerpt: hit.excerpt,
    read: readCall(READ, { ...read, offset: hit.readOffset }) };
}

function read(text: string, query: SourceQuery): SourceReading {
  let answer: unknown;
  try { answer = JSON.parse(afterFirstLine(text)); }
  catch { return { kind: 'unreadable' }; }
  if (query.mode === HYBRID) {
    if (!Check(rankedAnswer, answer) || answer.mode !== HYBRID) return { kind: 'unreadable' };
    const partial = answer.unindexed === 0 && answer.pending === 0 ? null
      : `the ranking is partial: ${answer.unindexed} episodes were left out of it and ${answer.pending} passages took no part by meaning`;
    return { kind: 'hits', hits: answer.hits.map(hitOf), total: answer.nextOffset === null ? answer.hits.length : null, partial };
  }
  if (!Check(countedAnswer, answer) || answer.mode !== query.mode) return { kind: 'unreadable' };
  return { kind: 'hits', hits: answer.hits.map(hitOf), total: answer.total, partial: null };
}

export const HISTORIAN: RecallSource = {
  id: 'historian',
  title: 'Historian',
  holds: "the Historian's journal of this project: episodes that a model wrote up from earlier sessions",
  place: 'local',
  tools: [HISTORIAN_TOOL],
  offered: "the Historian offers it while it is on for this session or this project's journal has an episode",
  abilities: { modes: { lexical: 'words', literal: LITERAL, hybrid: HYBRID, semantic: null }, project: false, dates: false, longestQuery: null },
  ownMode: 'words',
  reads: READ,
  plan: query => query.mode !== LITERAL && query.query.length > HISTORIAN_LONGEST_WORD_QUERY
    ? { kind: 'not-applicable', reason: `in mode ${query.mode} its tool takes a query of at most ${HISTORIAN_LONGEST_WORD_QUERY} UTF-16 units; this one has ${query.query.length}` }
    : {
      kind: 'call',
      call: { tool: HISTORIAN_TOOL, args: { action: 'find', mode: query.mode, query: query.query, limit: query.limit } },
      searched: query.scope === 'all' ? "this project's journal only: the Historian reaches no other project" : "this project's journal",
    },
  read: (outcome, query) => outcome.isError ? { kind: 'failed', reason: errorReason(afterFirstLine(outcome.text)) } : read(outcome.text, query),
};
