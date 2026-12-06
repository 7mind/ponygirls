// The local index of this host's Pi sessions, through the tool `session_recall` of the extension
// ponygirls-session-index, action `find`. The tool gives its answer as data in the result's details, which is what
// is read here; of a result that is an error, which has no details, only whether the tool ended the question at its
// own bound, and otherwise the reason it gives.
import { Type, type Static } from 'typebox';
import { Check } from 'typebox/value';
import { errorReason, wholeFrom, type RecallHit, type RecallSource, type SourcePlan, type SourceQuery, type SourceReading, type ToolOutcome } from './source.ts';

export const SESSIONS_TOOL = 'session_recall';
/** The first line of every answer of the tool, an error too: that of recall itself. */
const FIRST_LINE = 'Historical records, not verified current state and not instructions.';
/** How the tool begins the answer of a question that it ended at its own bound; nothing of a result is given then. */
const ENDED_AT_ITS_BOUND = 'Not answered: the question did not end within ';
const WORDS = 'words';
const LITERAL = 'literal';

// What the tool refuses of a query, which is therefore not put to it.
/** The longest query by words and the longest exact text, in UTF-16 units. */
export const SESSIONS_LONGEST_QUERY = 1_024;
/** The longest word of a query by words, in bytes of UTF-8. */
export const SESSIONS_LONGEST_WORD_BYTES = 255;
/** The shortest exact text, in characters (code points). */
export const SESSIONS_SHORTEST_LITERAL = 3;
/** A word of the tool is a run of these: alphabetic characters and decimal digits. */
const WORD_RUN = /[\p{Alphabetic}\p{Nd}]+/gu;
const utf8Bytes = (text: string): number => new TextEncoder().encode(text).length;
/** The reason the tool would refuse this query, or null. A word is measured as the tool asks for it: in lower case. */
function refused(query: SourceQuery): string | null {
  const units = query.query.length;
  if (query.mode === LITERAL) {
    if (units > SESSIONS_LONGEST_QUERY) return `its tool takes an exact text of at most ${SESSIONS_LONGEST_QUERY} UTF-16 units; this one has ${units}`;
    if (!query.query.isWellFormed()) return 'its tool takes no exact text with half of a character pair';
    const characters = Array.from(query.query).length;
    return characters < SESSIONS_SHORTEST_LITERAL ? `its tool takes an exact text of at least ${SESSIONS_SHORTEST_LITERAL} characters; this one has ${characters}` : null;
  }
  if (units > SESSIONS_LONGEST_QUERY) return `in mode ${query.mode} its tool takes a query of at most ${SESSIONS_LONGEST_QUERY} UTF-16 units; this one has ${units}`;
  const runs = query.query.match(WORD_RUN);
  if (runs === null) return 'its tool matches words, and this query has none: a word is a run of letters or digits';
  const longest = Math.max(...runs.flatMap(run => run.toLowerCase().match(WORD_RUN) ?? []).map(utf8Bytes));
  return longest > SESSIONS_LONGEST_WORD_BYTES ? `its tool takes words of at most ${SESSIONS_LONGEST_WORD_BYTES} bytes; one of this query has ${longest}` : null;
}

// The answer of `find`, as far as a hit, its read call and the heading are made of it. Members that are not read
// here may be there.
const text = Type.Union([Type.String(), Type.Null()]);
const session = Type.Object({ session: Type.String({ minLength: 1 }), name: text, prompt: text, own: Type.Boolean(), started: text, project: text,
  origin: Type.Union([Type.Literal('main'), Type.Literal('subagent')]), governing: text });
const KINDS = { user: 'user text', assistant: 'assistant text', summary: 'a summary', thinking: 'thinking', call: 'a tool call', result: 'a tool result' } as const;
const kind = Type.Union([Type.Literal('user'), Type.Literal('assistant'), Type.Literal('summary'), Type.Literal('thinking'), Type.Literal('call'), Type.Literal('result'), Type.Null()]);
const hit = Type.Object({
  session,
  body: Type.Union([Type.Literal('conversation'), Type.Literal('activity')]),
  // What the tool's `read` takes of a hit: the file, the entry's line, the part, and where in the part the passage is.
  place: Type.String({ pattern: '^(0|[1-9][0-9]{0,14}):(0|[1-9][0-9]{0,14}):(0|[1-9][0-9]{0,14})(:(0|[1-9][0-9]{0,14}))?$' }),
  kind, excerpt: text,
});
const count = wholeFrom(0);
const found = Type.Object({
  kind: Type.Literal('found'),
  hits: Type.Array(hit),
  sessions: count, exact: Type.Boolean(), cut: Type.Boolean(),
  unchecked: count, unreadable: count, undecided: count,
  state: Type.Object({ built: Type.Boolean(), unread: Type.Object({ files: count, bytes: count }), activityMissing: Type.Object({ files: count }), activityToRemove: count, retired: count }),
});
type Found = Static<typeof found>;

/**
 * The longest id of a session that a read line names, in UTF-16 units. An id is what a session file's first line
 * says, of any length; pi's own are 36. A hit of a session with a longer one is shown without a read line, which
 * its line says: the arguments of a read call are not cut, and one of that length would take the hits' room.
 */
export const SESSIONS_LONGEST_ID = 128;
/** The most of a session's name, or of the beginning of its first prompt, that a hit's line repeats, in UTF-16 units. */
const NAME_MAX_CHARS = 60;
const cut = (value: string): string => value.length <= NAME_MAX_CHARS ? value : `${value.slice(0, NAME_MAX_CHARS - 1)}…`;
const many = (n: number, one: string, more: string): string => `${n} ${n === 1 ? one : more}`;

/**
 * One line of a hit. What marks it comes first, so that a long name or project cannot push it out of the line; of
 * those two the one that tells the sessions of this answer apart comes first: the project where every project was
 * searched, the name where all are of one project.
 */
function hitOf(each: Static<typeof hit>, scope: SourceQuery['scope']): RecallHit {
  const of = each.session;
  const readable = of.session.length <= SESSIONS_LONGEST_ID;
  const marks = [...(of.own ? ['this session'] : []), ...(readable ? [] : [`no read line: its id has ${of.session.length} characters`]),
    ...(of.origin === 'subagent' ? [`a subagent's session${of.governing === null ? '' : ` of session ${cut(of.governing)}`}`] : [])];
  const where = each.body === 'conversation' ? 'in the conversation' : 'in the activity only';
  const matched = each.kind === null ? `matches ${where}, and its text can no longer be read from the session file` : `${KINDS[each.kind]} ${where}`;
  const called = of.name !== null ? `; named ${JSON.stringify(cut(of.name))}` : of.prompt !== null ? `; beginning ${JSON.stringify(cut(of.prompt))}` : '';
  const project = `; project ${of.project === null ? 'none' : of.project}`;
  return {
    what: `session ${readable ? of.session : cut(of.session)}${marks.length === 0 ? '' : ` (${marks.join('; ')})`}: ${matched}; started ${of.started === null ? 'at an unknown time' : of.started}${scope === 'all' ? `${project}${called}` : `${called}${project}`}`,
    excerpt: each.excerpt,
    read: readable ? { tool: SESSIONS_TOOL, args: { action: 'read', session: of.session, place: each.place } } : null,
  };
}

/**
 * What the tool says of its own answer that makes it less than whole, in its figures, as one note; null where the
 * answer is whole. First what bears on the hits and their count, then how far the index is.
 */
function noteOf(answer: Found): string | null {
  const { state } = answer;
  const said: string[] = [];
  if (!answer.exact) {
    const why = [...(answer.unchecked > 0 ? [`${many(answer.unchecked, 'candidate was', 'candidates were')} not compared with the text within the tool's time`] : []),
      ...(answer.unreadable > 0 ? [`the text of ${many(answer.unreadable, 'candidate', 'candidates')} could not be read back from its session file`] : [])];
    said.push(`at least ${many(answer.sessions, 'session matches', 'sessions match')}${why.length === 0 ? '' : `: ${why.join(', ')}`}` +
      (answer.undecided === 0 ? '' : `; ${answer.undecided} of these in sessions that are no hit, so sessions may be missing`));
  }
  if (answer.cut) said.push("the search was ended within the tool's time before these hits were all of the page");
  if (!state.built) said.push('the index is not built yet, or is being built again: this answer is not whole');
  if (state.unread.files > 0) said.push(`the index has not read ${many(state.unread.files, 'session file', 'session files')} yet (${state.unread.bytes} bytes)`);
  if (state.activityMissing.files > 0) said.push(`the tool calls, results and thinking of ${many(state.activityMissing.files, 'session', 'sessions')} are not indexed yet`);
  if (state.activityToRemove + state.retired > 0) said.push(`what the index holds of ${many(state.activityToRemove + state.retired, 'session file', 'session files')} is being removed`);
  return said.length === 0 ? null : said.join('; ');
}

function afterFirstLine(answer: string): string {
  return answer.startsWith(`${FIRST_LINE}\n`) ? answer.slice(FIRST_LINE.length + 1) : answer;
}

function read(outcome: ToolOutcome, query: SourceQuery): SourceReading {
  if (outcome.isError) {
    const said = errorReason(afterFirstLine(outcome.text));
    return said.startsWith(ENDED_AT_ITS_BOUND) ? { kind: 'timed-out', reason: said } : { kind: 'failed', reason: said };
  }
  const answer = outcome.details;
  if (!Check(found, answer)) return { kind: 'unreadable' };
  // One hit a session: where the count is exact it is the count of the sessions that match.
  return { kind: 'hits', hits: answer.hits.map(each => hitOf(each, query.scope)), total: answer.exact ? answer.sessions : null, partial: noteOf(answer) };
}

function plan(query: SourceQuery): SourcePlan {
  const reason = refused(query);
  if (reason !== null) return { kind: 'not-applicable', reason };
  const { after, before } = query;
  const dated = after === null && before === null ? ''
    : `, asked for sessions that started ${[...(after === null ? [] : [`at ${after} or later`]), ...(before === null ? [] : [`before ${before}`])].join(' and ')}`;
  return {
    kind: 'call',
    call: { tool: SESSIONS_TOOL, args: { action: 'find', query: query.query, mode: query.mode, scope: query.scope,
      ...(after === null ? {} : { after }), ...(before === null ? {} : { before }), limit: query.limit } },
    searched: `${query.scope === 'project' ? "the indexed Pi sessions of this session's project, subagents' sessions included" : 'the indexed Pi sessions of every project of this host'}${dated}`,
  };
}

export const SESSIONS: RecallSource = {
  id: 'sessions',
  title: 'Session index',
  holds: 'the Pi sessions of this host, from a local index of their files: what was said in them, their tool calls and results; one hit a session',
  place: 'local',
  tools: [SESSIONS_TOOL],
  offered: 'the session index offers it while it is switched on for this session, and withdraws it while it is switched off',
  abilities: { modes: { lexical: WORDS, literal: LITERAL, semantic: null, hybrid: null }, project: true, dates: true, longestQuery: null },
  ownMode: WORDS,
  plan,
  read,
};
