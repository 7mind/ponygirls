import { RECALL_FIRST_LINE } from '../../ponygirls-recall/src/answer.ts';
import type { Outcome } from './asking.ts';
import { CHECKING_SHARE, RANKING_MODE, type Answer, type EntryShown, type Found, type Hit, type IndexState, type Listed, type PartShown, type Ranked, type RankedHit, type ReadOut, type SessionShown } from './question.ts';

// The text of an answer as a model reads it. Its first line is that of the tool `recall`, whose words for records
// of the past these are; nothing below it is worded as something to do.

const MILLISECONDS = 1_000;
const KIND_NAMES = { user: 'user', assistant: 'assistant', summary: 'summary', thinking: 'thinking', call: 'tool call', result: 'tool result' } as const;
const quoted = (text: string): string => JSON.stringify(text);
const TAB = '\t';
/** An excerpt as a quoted string in one line: a line break stands as `\n`; a tab stays a tab, so that an exact
 *  text with spaces and tabs is there as it was asked. */
const quotedExcerpt = (text: string): string => `"${text.split(TAB).map((piece) => JSON.stringify(piece).slice(1, -1)).join(TAB)}"`;
const count = (n: number, one: string, many: string): string => `${n} ${n === 1 ? one : many}`;
/** What a count says where the session that asks is one of those counted: the others are one fewer. */
const ownClause = (among: boolean, counted: number): string => !among ? '' : counted === 1 ? ' (this session)' : ', this session among them';

/** What is missing of the index, a line each; none where the answer is whole. */
function stateLines(state: IndexState): string[] {
  const lines: string[] = [];
  if (!state.built) lines.push('The index is not built yet, or is being built again: this answer is not whole.');
  if (state.unread.files > 0) lines.push(`Not read yet by the index: ${count(state.unread.files, 'session file', 'session files')}, ${state.unread.bytes} bytes.`);
  if (state.activityMissing.files > 0) lines.push(`The index is being changed: the tool calls, results and thinking of ${count(state.activityMissing.files, 'session', 'sessions')} are not indexed yet.`);
  if (state.activityToRemove > 0 || state.retired > 0) lines.push(`The index is being changed: what it holds of ${count(state.activityToRemove + state.retired, 'session file', 'session files')} is being removed.`);
  return lines;
}

function sessionLine(session: SessionShown): string {
  const called = session.name !== null ? ` named ${quoted(session.name)}` : session.prompt !== null ? ` beginning ${quoted(session.prompt)}` : '';
  const origin = session.origin === 'subagent' ? `; a subagent's session${session.governing === null ? '' : ` of session ${session.governing}`}` : '';
  return `session ${session.session}${called}; started ${session.started ?? 'at an unknown time'}; project ${session.project ?? 'none'}${origin}${session.own ? '; this session' : ''}`;
}

function hitLines(hit: Hit, at: number): string[] {
  const where = hit.body === 'conversation' ? 'in the conversation' : 'in the activity only';
  const passage = hit.excerpt === null ? 'its text can no longer be read from the session file' : `${hit.kind === null ? '' : `${KIND_NAMES[hit.kind]}: `}${quotedExcerpt(hit.excerpt)}`;
  const more = hit.more === null ? 'more parts of the session that match were not counted'
    : `more parts of the session that match: ${hit.more.conversation} in the conversation, ${hit.more.activity} in the activity`;
  return [`${at}. ${sessionLine(hit.session)}`, `   matches ${where}; ${passage}`, `   ${more}; read takes session ${quoted(hit.session.session)} and place ${quoted(hit.place)}`];
}

/** When a question stops what it can leave undone, in words. */
const checkingTime = (bound: number): string => `${(bound * CHECKING_SHARE) / MILLISECONDS} s, the time a question has for it of its ${bound / MILLISECONDS} s`;

function foundText(found: Found, offset: number, bound: number): string[] {
  const lines = stateLines(found.state);
  const matching = `${count(found.sessions, 'session matches', 'sessions match')}${ownClause(found.ownAmong, found.sessions)}`;
  lines.push(found.exact ? `${matching}.` : `At least ${matching}: what was not compared is said below.`);
  if (found.cut) lines.push(`The search was ended after ${checkingTime(bound)}, before this page was full: the hits below are the first of it, in their order. A narrower question ends sooner: rarer words, scope "project", one session, or after and before.`);
  if (found.unchecked > 0) lines.push(`${count(found.unchecked, 'candidate of the index was', 'candidates of the index were')} not compared with the text: the comparing was ended after ${checkingTime(bound)}.`);
  if (found.unreadable > 0) lines.push(`The text of ${count(found.unreadable, 'candidate', 'candidates')} could not be read back from its session file, which changed since it was indexed: whether it holds the text is not known.`);
  if (found.undecided > 0) lines.push(`${count(found.undecided, 'of these candidates is', 'of these candidates are')} in sessions that are no hit: sessions may be missing.`);
  else if (found.unchecked + found.unreadable > 0) lines.push('All of these candidates are in sessions that are hits: no session is missing.');
  found.hits.forEach((hit, at) => lines.push(...hitLines(hit, offset + at + 1)));
  if (found.hits.length === 0 && found.sessions > 0 && !found.cut) lines.push('No hit at this offset.');
  // A next page where more may come: sessions beyond this page, or what the clock left unsearched. Texts that
  // cannot be read back are no more readable on a next page.
  if (offset + found.hits.length < found.sessions || found.cut || (!found.exact && found.unchecked > 0)) lines.push(`The next page: offset ${offset + found.hits.length} with view ${quoted(found.view)}.`);
  return lines;
}

const SECOND = 1_000;
const MINUTE = 60 * SECOND;
const HOUR = 60 * MINUTE;
/** An age in the largest unit that it fills twice: seconds, minutes or hours. */
const ageWords = (milliseconds: number): string => milliseconds < 2 * MINUTE ? `${Math.round(milliseconds / SECOND)} s` : milliseconds < 2 * HOUR ? `${Math.round(milliseconds / MINUTE)} min` : `${Math.round(milliseconds / HOUR)} h`;

function rankedHitLines(hit: RankedHit, at: number): string[] {
  const passage = hit.excerpt === null ? 'its text can no longer be read from the session file' : `${hit.kind === null ? '' : `${KIND_NAMES[hit.kind]}: `}${quotedExcerpt(hit.excerpt)}`;
  return [`${at}. ${sessionLine(hit.session)}`, `   its best passage; ${passage}`,
    `   ${count(hit.passages, 'of the ranked passages is', 'of the ranked passages are')} of this session; read takes session ${quoted(hit.session.session)} and place ${quoted(hit.place)}`];
}

function rankedText(ranked: Ranked, offset: number): string[] {
  const lines = stateLines(ranked.state);
  lines.push(`Ranked by meaning and by words together (mode "${RANKING_MODE}"), in the conversation only: what the user and the assistant wrote and summaries of compactions.`);
  lines.push(`A ranking, not a count of matches: the best ${count(ranked.passages, 'passage is', 'passages are')} of ${count(ranked.sessions, 'session', 'sessions')}${ownClause(ranked.ownAmong, ranked.sessions)}, each placed by its best passage; ${ranked.hits.length} of them on this page. At most ${ranked.window} passages are ranked.`);
  if (ranked.notRanked > 0) lines.push(`${count(ranked.notRanked, 'passage of the sessions asked about has', 'passages of the sessions asked about have')} a vector that the saved graph does not hold yet: the ranking by meaning was made without them.`);
  const { complete, unembedded, countedAgo } = ranked.embedding;
  const counted = unembedded === null || countedAgo === null ? null : `${count(unembedded, 'passage', 'passages')} of the whole conversation, of every session and not only of those asked about, had no vector ${ageWords(countedAgo)} ago`;
  if (!complete) lines.push(`The embedding of the conversation is not complete: ${counted ?? 'how many passages have no vector has not been counted yet'}. A passage without a vector is ranked by its words only.`);
  else if (unembedded !== null && unembedded > 0 && counted !== null) lines.push(`${counted}, and cannot be embedded: their text can no longer be read from the session files, or is more than the embedding service takes. They are ranked by their words only.`);
  ranked.hits.forEach((hit, at) => lines.push(...rankedHitLines(hit, offset + at + 1)));
  if (offset + ranked.hits.length < ranked.sessions) lines.push(`The next page: offset ${offset + ranked.hits.length} with view ${quoted(ranked.view)}.`);
  return lines;
}

function listedText(listed: Listed, offset: number): string[] {
  const lines = stateLines(listed.state);
  lines.push(`${count(listed.total, 'session', 'sessions')}${ownClause(listed.ownAmong, listed.total)}, newest first by the last entry.`);
  listed.sessions.forEach((session, at) => lines.push(`${offset + at + 1}. ${sessionLine(session)}; last entry ${session.lastEntry ?? 'unknown'}; ${session.bytes} bytes`));
  if (offset + listed.sessions.length < listed.total) lines.push(`The next page: offset ${offset + listed.sessions.length} with view ${quoted(listed.view)}.`);
  return lines;
}

function partLine(part: PartShown): string {
  const before = part.skippedBytes > 0 ? `${part.skippedBytes} bytes before it not shown` : '';
  const asked = part.asked ? 'the passage asked for' : '';
  const note = [asked, before].filter((said) => said !== '').join('; ');
  return `   ${KIND_NAMES[part.kind]}${note === '' ? '' : ` (${note})`}: ${quoted(part.text)}${part.cutBytes > 0 ? ` (cut: ${part.cutBytes} more bytes)` : ''}`;
}

function entryLines(entry: EntryShown): string[] {
  const lines = [`${entry.asked ? '>> ' : ''}place ${quoted(entry.place)}${entry.timestamp === null ? '' : `, ${entry.timestamp}`}`];
  for (const part of entry.parts) lines.push(partLine(part));
  if (entry.partsLeftOut > 0) lines.push(`   (${count(entry.partsLeftOut, 'more part', 'more parts')} of this entry not shown)`);
  return lines;
}

function readText(read: ReadOut): string[] {
  const lines = stateLines(read.state);
  lines.push(sessionLine(read.session));
  if (read.passageGone) lines.push('The passage of that hit is no longer in the session file as it was indexed: nothing is marked, and what follows is the session\'s text at that place as it is now.');
  lines.push(read.earlier === null ? 'The session begins here.' : `Earlier entries: read with place ${quoted(read.earlier)} and direction "before".`);
  for (const entry of read.entries) lines.push(...entryLines(entry));
  lines.push(read.later === null ? 'The session, as far as it is written, ends here.' : `Later entries: read with place ${quoted(read.later)} and direction "after".`);
  return lines;
}

function answerLines(answer: Answer, offset: number, bound: number): string[] {
  switch (answer.kind) {
    case 'found': return foundText(answer, offset, bound);
    case 'ranked': return rankedText(answer, offset);
    case 'listed': return listedText(answer, offset);
    case 'read': return readText(answer);
    case 'refused': return [`Not answered: ${answer.reason}.`];
  }
}

/** The whole text of one answer. `offset`: how many hits or sessions the question skipped. */
export function answerText(outcome: Outcome, offset: number, bound: number): string {
  const lines = outcome.kind === 'answered' ? answerLines(outcome.answer, offset, bound)
    : outcome.kind === 'timed-out' ? [`Not answered: the question did not end within ${outcome.bound / MILLISECONDS} s and was ended; nothing of its result is given. A narrower question ends sooner: rarer words, scope "project", one session, or after and before.`]
      : [`Not answered: ${outcome.reason}.`];
  return [RECALL_FIRST_LINE, ...lines].join('\n');
}
