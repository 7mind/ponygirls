import { RECALL_FIRST_LINE } from '../../ponygirls-recall/src/answer.ts';
import type { Outcome } from './asking.ts';
import type { Answer, EntryShown, Found, Hit, IndexState, Listed, ReadOut, SessionShown } from './question.ts';

// The text of an answer as a model reads it. Its first line is that of the tool `recall`, whose words for records
// of the past these are; nothing below it is worded as something to do.

const MILLISECONDS = 1_000;
const KIND_NAMES = { user: 'user', assistant: 'assistant', summary: 'summary', thinking: 'thinking', call: 'tool call', result: 'tool result' } as const;
const quoted = (text: string): string => JSON.stringify(text);
const count = (n: number, one: string, many: string): string => `${n} ${n === 1 ? one : many}`;

/** What is missing of the index, a line each; none where the answer is whole. */
function stateLines(state: IndexState): string[] {
  const lines: string[] = [];
  if (!state.built) lines.push('The index is not built yet, or is being built again: this answer is not whole.');
  if (state.unread.files > 0) lines.push(`Not read yet by the index: ${count(state.unread.files, 'session file', 'session files')}, ${state.unread.bytes} bytes.`);
  if (state.activityMissing.files > 0) lines.push(`The index is being changed: the tool calls, results and thinking of ${count(state.activityMissing.files, 'session', 'sessions')} are not indexed yet.`);
  if (state.activityToRemove > 0 || state.retired > 0) lines.push(`The index is being changed: what it holds of ${count(state.activityToRemove + state.retired, 'session file', 'session files')} is being removed.`);
  return lines;
}

function sessionLine(session: SessionShown, own: string | null): string {
  const called = session.name !== null ? ` named ${quoted(session.name)}` : session.prompt !== null ? ` beginning ${quoted(session.prompt)}` : '';
  const origin = session.origin === 'subagent' ? `; a subagent's session${session.governing === null ? '' : ` of session ${session.governing}`}` : '';
  return `session ${session.session}${called}; started ${session.started ?? 'at an unknown time'}; project ${session.project ?? 'none'}${origin}${session.session === own ? '; this session' : ''}`;
}

function hitLines(hit: Hit, at: number, own: string | null): string[] {
  const where = hit.body === 'conversation' ? 'in the conversation' : 'in the activity only';
  const passage = hit.excerpt === null ? 'its text can no longer be read from the session file' : `${hit.kind === null ? '' : `${KIND_NAMES[hit.kind]}: `}${quoted(hit.excerpt)}`;
  const more = hit.more === null ? 'more parts of the session that match were not counted'
    : `more parts of the session that match: ${hit.more.conversation} in the conversation, ${hit.more.activity} in the activity`;
  return [`${at}. ${sessionLine(hit.session, own)}`, `   matches ${where}; ${passage}`, `   ${more}; read takes session ${quoted(hit.session.session)} and place ${quoted(hit.place)}`];
}

function foundText(found: Found, offset: number, own: string | null, bound: number): string[] {
  const lines = stateLines(found.state);
  lines.push(found.exact ? `${count(found.sessions, 'session matches', 'sessions match')}.`
    : `At least ${count(found.sessions, 'session matches', 'sessions match')}: the counting was ended at the bound of ${bound / MILLISECONDS} s.`);
  if (found.cut) lines.push(`The search was ended at the bound before this page was full: the hits below are the first of it, in their order. A narrower question ends sooner: rarer words, scope "project", one session, or after and before.`);
  if (found.unchecked > 0) lines.push(`${count(found.unchecked, 'candidate of the index was', 'candidates of the index were')} not compared with the text: sessions may be missing.`);
  if (found.unreadable > 0) lines.push(`The text of ${count(found.unreadable, 'candidate', 'candidates')} could no longer be read from its session file and was not compared.`);
  found.hits.forEach((hit, at) => lines.push(...hitLines(hit, offset + at + 1, own)));
  if (found.hits.length === 0 && found.sessions > 0 && !found.cut) lines.push('No hit at this offset.');
  return lines;
}

function listedText(listed: Listed, offset: number, own: string | null): string[] {
  const lines = stateLines(listed.state);
  lines.push(`${count(listed.total, 'session', 'sessions')}, newest first by the last entry.`);
  listed.sessions.forEach((session, at) => lines.push(`${offset + at + 1}. ${sessionLine(session, own)}; last entry ${session.lastEntry ?? 'unknown'}; ${session.bytes} bytes`));
  return lines;
}

function entryLines(entry: EntryShown): string[] {
  const lines = [`${entry.asked ? '>> ' : ''}place ${quoted(entry.place)}${entry.timestamp === null ? '' : `, ${entry.timestamp}`}`];
  for (const part of entry.parts) lines.push(`   ${KIND_NAMES[part.kind]}: ${quoted(part.text)}${part.cutBytes > 0 ? ` (cut: ${part.cutBytes} more bytes)` : ''}`);
  if (entry.partsLeftOut > 0) lines.push(`   (${count(entry.partsLeftOut, 'more part', 'more parts')} of this entry not shown)`);
  return lines;
}

function readText(read: ReadOut, own: string | null): string[] {
  const lines = stateLines(read.state);
  lines.push(sessionLine(read.session, own));
  lines.push(read.earlier === null ? 'The session begins here.' : `Earlier entries: read with place ${quoted(read.earlier)} and direction "before".`);
  for (const entry of read.entries) lines.push(...entryLines(entry));
  lines.push(read.later === null ? 'The session, as far as it is written, ends here.' : `Later entries: read with place ${quoted(read.later)} and direction "after".`);
  return lines;
}

function answerLines(answer: Answer, offset: number, own: string | null, bound: number): string[] {
  switch (answer.kind) {
    case 'found': return foundText(answer, offset, own, bound);
    case 'listed': return listedText(answer, offset, own);
    case 'read': return readText(answer, own);
    case 'refused': return [`Not answered: ${answer.reason}.`];
  }
}

/** The whole text of one answer. `offset`: how many hits or sessions the question skipped; `own`: this session's id. */
export function answerText(outcome: Outcome, offset: number, own: string | null, bound: number): string {
  const lines = outcome.kind === 'answered' ? answerLines(outcome.answer, offset, own, bound)
    : outcome.kind === 'timed-out' ? [`Not answered: the question did not end within ${outcome.bound / MILLISECONDS} s and was ended; nothing of its result is given. A narrower question ends sooner: rarer words, scope "project", one session, or after and before.`]
      : [`Not answered: ${outcome.reason}.`];
  return [RECALL_FIRST_LINE, ...lines].join('\n');
}
