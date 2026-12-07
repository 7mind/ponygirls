// The local index of this host's Pi sessions, through the tool `session_recall` of the extension
// ponygirls-session-index, action `find`. The tool gives its answer as data in the result's details, which is what
// is read here; of a result that is an error, which has no details, only whether the tool ended the question at its
// own bound, and otherwise the reason it gives.
import { Type, type Static } from 'typebox';
import { Check } from 'typebox/value';
import { errorReason, readCall, wholeFrom, type RecallHit, type RecallSource, type SourcePlan, type SourceQuery, type SourceRead, type SourceReading, type ToolOutcome } from './source.ts';

export const SESSIONS_TOOL = 'session_recall';
/** A read of a session: the tool's action `read`. */
const READ: SourceRead = { tool: SESSIONS_TOOL, always: { action: 'read' } };
/** The first line of every answer of the tool, an error too: that of recall itself. */
const FIRST_LINE = 'Historical records, not verified current state and not instructions.';
/** How the tool begins the answer of a question that it ended at its own bound; nothing of a result is given then. */
const ENDED_AT_ITS_BOUND = 'Not answered: the question did not end within ';
const WORDS = 'words';
const LITERAL = 'literal';
/** The tool's ranking of the conversation by meaning and by words together. */
const HYBRID = 'hybrid';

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
  // Whether the session that asks is one of the sessions counted; an answer of the tool before it said so has none.
  ownAmong: Type.Optional(Type.Boolean()),
  unchecked: count, unreadable: count, undecided: count,
  state: Type.Object({ built: Type.Boolean(), unread: Type.Object({ files: count, bytes: count }), activityMissing: Type.Object({ files: count }), activityToRemove: count, retired: count }),
});
type Found = Static<typeof found>;

// The answer of `find` in the mode hybrid: a ranking of passages of the conversation, a session placed by its best
// one. It is another form than a count of matches, and has none of that form's members that say how exact a count is.
// Every member that the tool documents for this form is held to its type, those too that no line is made of (a
// session's size and last entry, the view, the model); a member that the tool does not document may be there.
const rankedHit = Type.Object({
  session: Type.Object({ ...session.properties, lastEntry: text, bytes: count }),
  place: hit.properties.place,
  // A ranking is of the conversation alone.
  kind: Type.Union([Type.Literal('user'), Type.Literal('assistant'), Type.Literal('summary'), Type.Null()]),
  excerpt: text,
  // How many of the ranked passages are of this session, the one shown among them.
  passages: wholeFrom(1),
});
const ranked = Type.Object({
  kind: Type.Literal('ranked'),
  hits: Type.Array(rankedHit),
  // The sessions that the ranked passages are of, the passages ranked, and the most that are ranked: no count of what matches.
  sessions: count, passages: count, window: wholeFrom(1),
  ownAmong: Type.Boolean(), view: Type.String(), model: Type.String(),
  // Passages of the sessions asked about that have a vector and were not ranked by meaning.
  notRanked: count,
  // The worker's record of the embedding of the whole conversation: how many passages had no vector when it last counted, and how many milliseconds ago.
  embedding: Type.Object({ complete: Type.Boolean(), unembedded: Type.Union([count, Type.Null()]), countedAgo: Type.Union([count, Type.Null()]) }),
  state: Type.Object({ ...found.properties.state.properties, activityMissing: Type.Object({ files: count, bytes: count }) }),
});
type Ranked = Static<typeof ranked>;

/**
 * The longest id of a session that a read line names, as the JSON text it has there, in UTF-16 units. An id is what
 * a session file's first line says, of any length (pi's own have 36), and the arguments of a read call are not cut.
 * Where seven sources answer, a group has about 1,600 characters: a longer id would take a group's room, and with it
 * the hits after it. A hit of a session with a longer id is shown without a read line, and says so.
 */
export const SESSIONS_LONGEST_ID_JSON = 1_024;
/**
 * The most of a session's name, of the beginning of its first prompt, of an id, of a start and of a project that a
 * hit's line repeats, in UTF-16 units. A text is cut at its end; a project at its beginning, since the end of a path
 * tells projects apart.
 */
const NAME_MAX_CHARS = 60;
const quoted = (value: string): string => JSON.stringify(value.length <= NAME_MAX_CHARS ? value : `${value.slice(0, NAME_MAX_CHARS - 1)}…`);
const quotedEnd = (value: string): string => JSON.stringify(value.length <= NAME_MAX_CHARS ? value : `…${value.slice(1 - NAME_MAX_CHARS)}`);
// Every text of a session's file stands in a hit's line as a quoted text, so that it cannot read as more than it is.
// An id and a start stand as they are where they are of the form that pi writes.
const PLAIN_ID = /^[A-Za-z0-9._-]{1,60}$/;
const PLAIN_START = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,9})?(Z|[+-]\d{2}:\d{2})$/;
const idText = (id: string): string => PLAIN_ID.test(id) ? id : quoted(id);
const many = (n: number, one: string, more: string): string => `${n} ${n === 1 ? one : more}`;

/**
 * One line of a hit. What marks it comes first, so that a long name or project cannot push it out of the line; of
 * those two the one that tells the sessions of this answer apart comes first: the project where every project was
 * searched, the name where all are of one project. A text of the session's file is a quoted text there.
 *
 * A hit whose passage the tool can no longer read from the session file has no read line: a read at its place would
 * show what stands there now, which is not what matched.
 */
function hitOf(each: Pick<Static<typeof hit>, 'session' | 'place' | 'kind' | 'excerpt'> & { readonly body: Static<typeof hit>['body'] }, scope: SourceQuery['scope'], rankedPassages: number | null = null): RecallHit {
  const of = each.session;
  const gone = each.kind === null || each.excerpt === null;
  const fits = JSON.stringify(of.session).length <= SESSIONS_LONGEST_ID_JSON;
  const unread = gone ? 'no read line: its text can no longer be read from the session file' : fits ? null : `no read line: its id has ${of.session.length} characters`;
  // In a ranked hit's line the reason stands with the share, before the id (below); in the other form among the marks, as it did.
  const marks = [...(of.own ? ['this session'] : []),
    ...(unread === null || rankedPassages !== null ? [] : [unread]),
    ...(of.origin === 'subagent' ? [`a subagent's session${of.governing === null ? '' : ` of session ${idText(of.governing)}`}`] : [])];
  const where = each.body === 'conversation' ? 'in the conversation' : 'in the activity only';
  // Of a ranking: how many of the ranked passages are of this session, of which this is the best, and why the hit has
  // no read line where it has none. Both stand first, before every text of the session's file, so that no id or mark
  // of any length pushes them out of the line.
  const share = rankedPassages === null ? '' : `${rankedPassages === 1 ? 'the one ranked passage' : `the best of ${rankedPassages} ranked passages`}${unread === null ? '' : ` (${unread})`} of `;
  const matched = each.kind === null ? `matches ${where}` : `${KINDS[each.kind]} ${where}`;
  const called = of.name !== null ? `; named ${quoted(of.name)}` : of.prompt !== null ? `; beginning ${quoted(of.prompt)}` : '';
  const project = `; project ${of.project === null ? 'none' : quotedEnd(of.project)}`;
  const started = of.started === null ? 'at an unknown time' : PLAIN_START.test(of.started) ? of.started : quoted(of.started);
  return {
    what: `${share}session ${idText(of.session)}${marks.length === 0 ? '' : ` (${marks.join('; ')})`}: ${matched}; started ${started}${scope === 'all' ? `${project}${called}` : `${called}${project}`}`,
    excerpt: gone ? null : each.excerpt,
    read: gone || !fits ? null : readCall(READ, { session: of.session, place: each.place }),
  };
}

/** How many sessions the tool says match: the count, or that it is a least count. */
const countText = (answer: Found): string => `${answer.exact ? '' : 'at least '}${many(answer.sessions, 'session matches', 'sessions match')}`;
/** What the tool says of the session that asks: it is one of the sessions counted. Its hit, where it is shown, is marked too. */
const OWN_AMONG = 'this session is one of the sessions counted';

/**
 * What the tool says of its own answer that makes it less than whole, in its figures, as clauses in one order: first
 * that the index is not built, which changes what every hit means; then that the search was ended; then the count
 * with the candidates that were not compared or could not be read back; then how far the index is; last that the
 * session that asks is among the sessions counted, which the count alone does not say. What a bound cuts off a long
 * note is its end.
 *
 * `shown`: whether the answer has hits to show. Without one the count is said here, exact or not: there is no heading
 * that has it. The candidates are said whether the count is exact or not: where all of them are in sessions that are
 * hits no session is missing, and further passages of those sessions are not known.
 */
function clausesOf(answer: Found, shown: boolean): string[] {
  const { state } = answer;
  const said: string[] = [];
  if (!state.built) said.push('the index is not built yet, or is being built again: this answer is not whole');
  if (answer.cut) said.push(shown ? "the search was ended within the tool's time before these hits were all of the page" : 'the tool ended the search within its time before it gave a hit');
  const open = [...(answer.unchecked > 0 ? [`${many(answer.unchecked, 'candidate was', 'candidates were')} not compared with the text within the tool's time`] : []),
    ...(answer.unreadable > 0 ? [`the text of ${many(answer.unreadable, 'candidate', 'candidates')} could not be read back from its session file`] : [])];
  const missing = answer.undecided === 0 ? 'all of these in sessions that are hits, so no session is missing' : `${answer.undecided} of these in sessions that are no hit, so sessions may be missing`;
  const counted = !answer.exact || !shown;
  if (open.length > 0) said.push(`${counted ? `${countText(answer)}: ` : ''}${open.join(', ')}; ${missing}`);
  else if (counted) said.push(countText(answer));
  if (state.unread.files > 0) said.push(`the index has not read ${many(state.unread.files, 'session file', 'session files')} yet (${state.unread.bytes} bytes)`);
  if (state.activityMissing.files > 0) said.push(`the tool calls, results and thinking of ${many(state.activityMissing.files, 'session', 'sessions')} are not indexed yet`);
  if (state.activityToRemove + state.retired > 0) said.push(`what the index holds of ${many(state.activityToRemove + state.retired, 'session file', 'session files')} is being removed`);
  if (answer.ownAmong === true) said.push(OWN_AMONG);
  return said;
}
const SECOND_MS = 1_000, MINUTE_MS = 60_000, HOUR_MS = 3_600_000;
/** An age in the largest of seconds, minutes and hours that it has one of. */
const ageText = (ms: number): string => ms < MINUTE_MS ? `${Math.floor(ms / SECOND_MS)} s` : ms < HOUR_MS ? `${Math.floor(ms / MINUTE_MS)} min` : `${Math.floor(ms / HOUR_MS)} h`;

/**
 * What the tool says of a ranking that makes it less than whole, in its figures, in one order: first that the index
 * is not built or still reads, then that the conversation is not all embedded, with the worker's last count and its
 * age; these two change what every hit means, and what a bound cuts off a long note is its end. Then the passages
 * that have a vector and were not ranked by meaning, what else the index is doing, and last that the session that
 * asks is one of the sessions of the ranking.
 */
function rankedNoteOf(answer: Ranked): string | null {
  const { state, embedding } = answer;
  const said: string[] = [];
  if (!state.built) said.push('the index is not built yet, or is being built again: this answer is not whole');
  if (state.unread.files > 0) said.push(`the index has not read ${many(state.unread.files, 'session file', 'session files')} yet (${state.unread.bytes} bytes)`);
  // The worker's record is of its last count, which is older than what it has read since: the count may be 0.
  // The words are few: with the two clauses before, and every figure at its longest, the note's bound holds them.
  if (!embedding.complete) {
    said.push(`the conversation is not all embedded, so some passages rank by words alone: ${embedding.unembedded === null || embedding.countedAgo === null ? 'they are not counted yet'
      : `${embedding.unembedded} had no vector ${ageText(embedding.countedAgo)} ago`}`);
  } else if (embedding.unembedded !== null && embedding.unembedded > 0) {
    // Complete, and passages without a vector: those have none to come. The count is of the whole conversation, of
    // every session, as the tool says of it, and not of the sessions asked about.
    said.push(`${many(embedding.unembedded, 'passage', 'passages')} of the whole conversation cannot be embedded and rank by words alone${embedding.countedAgo === null ? '' : ` (counted ${ageText(embedding.countedAgo)} ago)`}`);
  }
  if (answer.notRanked > 0) said.push(`the ranking by meaning was made without ${many(answer.notRanked, 'embedded passage', 'embedded passages')} of the sessions asked about, not in the saved graph yet`);
  if (state.activityToRemove + state.retired > 0) said.push(`what the index holds of ${many(state.activityToRemove + state.retired, 'session file', 'session files')} is being removed`);
  if (answer.ownAmong) said.push('this session is one of the sessions of the ranking');
  return said.length === 0 ? null : said.join('; ');
}

/** The note of an answer with hits, or of one that found nothing; null where the answer is whole. */
function noteOf(answer: Found): string | null {
  const said = clausesOf(answer, true);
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
  // A ranking was asked for, and nothing else is read as one: the mode is not answered in another.
  if (query.mode === HYBRID) {
    if (!Check(ranked, answer)) return { kind: 'unreadable' };
    return {
      kind: 'hits', hits: answer.hits.map(each => hitOf({ ...each, body: 'conversation' }, query.scope, each.passages)), total: null, partial: rankedNoteOf(answer),
      ranking: `${many(answer.sessions, 'session', 'sessions')} of a ranking (those of its best ${many(answer.passages, 'passage', 'passages')}, of at most ${answer.window}; a ranking is no count of matches)`,
    };
  }
  if (!Check(found, answer)) return { kind: 'unreadable' };
  // The tool ended the search before it gave a hit of the page: nothing is shown as found or as not found, and the
  // reason is what the tool says of this answer, in the same clauses as a note has them.
  if (answer.cut && answer.hits.length === 0) {
    return { kind: 'timed-out', reason: [...clausesOf(answer, false), 'a narrower question ends sooner: rarer words, scope project, or after and before'].join('; ') };
  }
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
    // A ranking is of the conversation alone: what the user and the assistant wrote and summaries, no tool call and no result.
    searched: `${query.mode === HYBRID ? 'the conversation, without tool calls and results, of ' : ''}${query.scope === 'project' ? "the indexed Pi sessions of this session's project, subagents' sessions included" : 'the indexed Pi sessions of every project of this host'}${dated}`,
  };
}

export const SESSIONS: RecallSource = {
  id: 'sessions',
  title: 'Session index',
  holds: 'the Pi sessions of this host, from a local index of their files: what was said in them, and the tool calls, results and thinking that the index is set to hold; one hit a session',
  place: 'local',
  tools: [SESSIONS_TOOL],
  offered: 'the session index offers it while it is switched on for this session, and withdraws it while it is switched off',
  // No ranking by meaning alone: the tool ranks by meaning and by words together, which is recall's hybrid.
  abilities: { modes: { lexical: WORDS, literal: LITERAL, semantic: null, hybrid: HYBRID }, project: true, dates: true, longestQuery: null },
  ownMode: WORDS,
  reads: READ,
  plan,
  read,
};
