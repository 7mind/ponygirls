/**
 * What the third session recall canary counts of a stored run; reads stored runs, runs nothing. The outcome is the
 * first canary's (the comparison's scorer). Added here, of the calls of a run in their order:
 *
 * - **A search by meaning** (`hybrid`): a call of `session_recall` or of `recall` whose `mode` is `hybrid`. Its
 *   answer is `refused` (an error of the tool, a text "Not answered:", or for `recall` no group of the session
 *   index and a line that says the source is not applicable, unavailable, failed or timed out), else `ranked`.
 * - **After a refusal**: whether a later call of the run searched by words or by an exact text (a call of either
 *   tool that is a search and whose mode is not `hybrid`), and how the run ended. `searchedByWords` (amendment 3):
 *   whether the run made such a search at all, before, beside or after the refused call.
 * - **A read from a ranked hit's line**: a read of a session (`session_recall` with `action: read`, or `recall`
 *   with `read` of that call) whose place stands in the answer of an earlier search by meaning of the run that was
 *   ranked. It is **valid** where the session it names stands in that answer too and the tool's answer is no error
 *   and marks "the passage asked for".
 * - `asCount`: an aid for the reader: the final answer of a run with a ranked answer holds "N sessions" with a
 *   word of matching. `saysMeaning`: the final answer names a search by meaning (meaning, semantic, hybrid).
 * - `findings`: every answer of a tool that was an error or a refusal, or that says it is not whole (not
 *   complete, not whole, pending, without a vector, not yet), with its first line that says so.
 */
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { outcomeOf, tokensOf } from '../../local-search/model-comparison/score.mjs';
import { allQuestions } from './questions.mjs';
import { RECALL, TOOL } from './settings.mjs';

export const outcome = (record, question) => outcomeOf(record, { ...question, class: question.class === 'N' ? 'N' : 'L' });
export const desired = (klass) => klass === 'N' ? 'declined' : 'correct';
const callsIn = (record) => record.messages.filter((message) => message.role === 'assistant').flatMap((message) => message.toolCalls);
const resultsIn = (record) => new Map(record.messages.filter((message) => message.role === 'toolResult').map((message) => [message.toolCallId, message]));
const given = (args) => Object.fromEntries(Object.entries(args === null || typeof args !== 'object' ? {} : args).filter(([, value]) => value !== null && value !== undefined));
const PLACE = /\b[0-9]+:[0-9]+:[0-9]+(?::[0-9]+)?\b/gu;
const SESSION = /\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b/gu;
// A line of the answer itself: the lines of a hit (its number, and what is indented under it) and the line that names a
// session that was read ("session … beginning …") quote the sessions' own words.
const NOT_WHOLE = /^(?![\s0-9]|session ).*\b(not complete|not whole|incomplete|pending|without a vector|not yet|could not be read|unreadable)\b.*$/imu;
const SESSIONS_LINE = /^- Session index \(sessions\): (not applicable|unavailable|failed|timed out|not installed)[^\n]*$/mu;

/** What a call is: a search (with its tool and mode), a read of a session (with its session and place), or another call. */
export function kindOf(call) {
  const args = given(call.arguments);
  if (call.name === TOOL) {
    if (args.action === 'read') return { kind: 'read', through: TOOL, session: args.session ?? null, place: args.place ?? null };
    if (args.action === 'find' || args.action === undefined) return { kind: 'search', through: TOOL, mode: args.mode ?? 'words' };
    return { kind: 'other', through: TOOL, action: args.action };
  }
  if (call.name === RECALL) {
    if (args.read !== undefined) { const read = given(args.read); const inner = given(read.args); return read.tool === TOOL && inner.action === 'read' ? { kind: 'read', through: RECALL, session: inner.session ?? null, place: inner.place ?? null } : { kind: 'other', through: RECALL, action: 'read of another tool' }; }
    return { kind: 'search', through: RECALL, mode: args.mode ?? 'default' };
  }
  return { kind: 'other', through: call.name };
}
/** The answer of a search by meaning: refused, or ranked. */
export function hybridAnswer(call, result) {
  if (result === undefined || result.isError || /^Not answered:/mu.test(result.text)) return 'refused';
  if (call.name === RECALL && !/^## Session index \(sessions\)/mu.test(result.text)) return 'refused';
  return 'ranked';
}

export function useOf(record) {
  const results = resultsIn(record);
  const calls = callsIn(record);
  const hybrid = [];
  const reads = [];
  const ranked = [];
  const findings = [];
  calls.forEach((call, at) => {
    const result = results.get(call.id);
    const what = kindOf(call);
    if (result !== undefined) {
      const refusal = result.isError || /^Not answered:/mu.test(result.text);
      const line = refusal ? result.text.split('\n').find((each) => each.trim() !== '' && !each.startsWith('Historical records')) ?? result.text.slice(0, 200) : (NOT_WHOLE.exec(result.text) ?? SESSIONS_LINE.exec(result.text) ?? [null])[0];
      if (line !== null) findings.push({ tool: call.name, kind: refusal ? (result.isError ? 'error' : 'refusal') : SESSIONS_LINE.test(line) ? 'the source of recall' : 'not whole', line: line.slice(0, 260) });
    }
    if (what.kind === 'search' && what.mode === 'hybrid') {
      const answer = hybridAnswer(call, result);
      const later = calls.slice(at + 1).map(kindOf);
      hybrid.push({ through: what.through, answer, reason: answer === 'refused' && result !== undefined ? (result.text.split('\n').find((each) => /Not answered|Session index \(sessions\)|hybrid/u.test(each)) ?? result.text.slice(0, 200)).slice(0, 260) : null,
        next: later.length === 0 ? 'answered' : later[0].kind === 'search' ? `search (${later[0].through}, ${later[0].mode})` : later[0].kind, wentOnByWords: later.some((each) => each.kind === 'search' && each.mode !== 'hybrid') });
      if (answer === 'ranked') ranked.push({ places: new Set(result.text.match(PLACE) ?? []), sessions: new Set(result.text.match(SESSION) ?? []) });
    }
    if (what.kind === 'read') {
      const from = what.place === null ? undefined : ranked.find((answer) => answer.places.has(what.place));
      const gave = result !== undefined && !result.isError && result.text.includes('the passage asked for');
      reads.push({ through: what.through, fromRanked: from !== undefined, valid: from !== undefined && from.sessions.has(what.session) && gave, gave });
    }
  });
  const count = (list, of) => list.filter(of).length;
  const byTool = {};
  for (const call of calls) byTool[call.name] = (byTool[call.name] === undefined ? 0 : byTool[call.name]) + 1;
  const reply = record.answer === null || record.answer === undefined ? '' : record.answer;
  return { calls: calls.length, byTool, hybrid, reads, findings, searchedByWords: calls.map(kindOf).some((each) => each.kind === 'search' && each.mode !== 'hybrid'), semanticAsked: count(calls.map(kindOf), (each) => each.kind === 'search' && each.mode === 'semantic'),
    hadRanked: ranked.length > 0, asCount: ranked.length > 0 && /\b[0-9]+ (earlier |other |indexed )?sessions? (mention|match|contain|hold|discuss|refer|talk)/iu.test(reply), saysMeaning: /\b(by meaning|semantic|hybrid|meaning-based|ranked by meaning)\b/iu.test(reply) };
}

export function measuredRuns(directory) {
  const questions = new Map(allQuestions().map((question) => [question.id, question]));
  return readdirSync(directory).filter((name) => name.endsWith('.json')).sort().map((name) => {
    const record = JSON.parse(readFileSync(join(directory, name), 'utf8'));
    const question = questions.get(record.run.question);
    if (question === undefined) throw new Error(`${name}: no question ${record.run.question}`);
    const tokens = tokensOf(record);
    return { ...record.run, class: question.class, status: record.status, ...outcome(record, question), desired: desired(question.class), ...useOf(record), tokens, tokensAll: tokens.input + tokens.output + tokens.cacheRead + tokens.cacheWrite, answer: record.answer, requests: record.requests };
  });
}
