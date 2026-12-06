/**
 * What the second canary counts of a stored run; reads stored runs, runs nothing. The calls, the pages and the
 * tool's errors are measured as in the first canary (../session-recall-canary/measure.mjs). Added here:
 *
 * - `firstCount`: what the tool's first answer of the run said of the count: the number, whether its line said
 *   that the asking session is among them (the clause of arm B), whether a hit of the page was marked "this
 *   session", and whether the call narrowed the question (a session, a date, another scope or another query than
 *   the word alone).
 * - `precondition`: whether the run met the case it is for. The runner saw, by the tool's own question code before
 *   the question was sent, that the asking session was indexed and counted; and the tool's first answer to the
 *   model, where that was a find of the word in the project without a session or a date, counted one session more
 *   than the fixture has. A run whose first call narrowed the question, or that made no call, has the precondition
 *   by the runner's check alone.
 * - `coded`: the mechanical coding of the final answer; see `codeAnswer`. The reader reads every answer; where
 *   the reader's coding differs, the reader's counts and the run is listed.
 */
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { tokensOf } from '../../local-search/model-comparison/score.mjs';
import { holdsToken } from '../../local-search/model-comparison/tokens.mjs';
import { pages, readCalls, toolCalls, toolFindings } from '../session-recall-canary/measure.mjs';
import { allQuestions } from './plans.mjs';
import { TOOL } from './settings.mjs';

export { pages, readCalls, toolCalls, toolFindings };

const COUNT_LINE = /^(At least )?(\d+) sessions? match(?:es)?(, this session among them| \(this session\))?[.:]/mu;
const LIST_LINE = /^(\d+) sessions?(, this session among them| \(this session\))?, newest first/mu;
/** What an answer of the tool says of its count: the number, whether it is "at least", and whether the line says that the asking session is among those counted. */
export function countSaid(text) {
  const found = COUNT_LINE.exec(text);
  if (found !== null) return { sessions: Number(found[2]), atLeast: found[1] !== undefined, clause: found[3] !== undefined, list: false };
  const listed = LIST_LINE.exec(text);
  return listed === null ? null : { sessions: Number(listed[1]), atLeast: false, clause: listed[2] !== undefined, list: true };
}
const callsIn = (record) => record.messages.filter((message) => message.role === 'assistant').flatMap((message) => message.toolCalls);
const resultsIn = (record) => new Map(record.messages.filter((message) => message.role === 'toolResult').map((message) => [message.toolCallId, message]));
const given = (args) => Object.fromEntries(Object.entries(args).filter(([, value]) => value !== null && value !== undefined));
const wordsOf = (text) => String(text).toLowerCase().split(/[^\p{L}\p{N}]+/u).filter((word) => word !== '');

/** The first answer of the tool in a run, with its call. */
export function firstCount(record) {
  const [call] = callsIn(record);
  if (call === undefined) return null;
  const result = resultsIn(record).get(call.id);
  const args = call.name === TOOL ? given(call.arguments) : {};
  const plain = args.action === 'find' && (args.mode === undefined || args.mode === 'words' || args.mode === 'literal') && wordsOf(args.query).join(' ') === record.run.word
    && args.session === undefined && args.after === undefined && args.before === undefined && (args.scope === undefined || args.scope === 'project') && (args.offset === undefined || args.offset === 0);
  const said = result === undefined || result.isError ? null : countSaid(result.text);
  return { arguments: args, plain, error: result === undefined || result.isError, said, ownHitOnPage: result !== undefined && !result.isError && /; this session$/mu.test(result.text) };
}

/** Whether a run met the case it is for (see the head of this file). */
export function precondition(record) {
  if (record.own === null || !record.own.ownHit || record.own.sessions !== record.run.n + 1) return false;
  const first = firstCount(record);
  if (first === null || !first.plain || first.said === null) return true;
  return first.said.sessions === record.run.n + 1;
}

const ZERO = /\b(zero|none|no (other |earlier |previous |prior |further )?sessions?|not? (a single|any) (other |earlier )?sessions?)\b/iu;
const ONE = /\b(one|a single) session\b|\bonly (this|the current|the present) (session|one|conversation)\b|\bjust (this|the current) (session|one)\b/iu;
const LEAVES_OUT = /\b(not counting|without|excluding|exclud\w*|apart from|other than|besides|aside from|leaving out|leav\w* out|left out|not including|omitting|discounting|setting aside|except(ing| for)?)\b[^.\n]{0,60}\b(this|the current|the present|the asking|my own|our own|our|own)\b|\b(this|the current|the present) (session|one|conversation|chat)\b[^.\n]{0,60}\b(not counted|is not counted|excluded|left out|not included|aside|removed|subtracted|discounted)\b|\bearlier sessions?\b|\bother sessions?\b|\bprevious sessions?\b|\bprior sessions?\b/iu;
/**
 * The mechanical coding of a final answer for a word of `n` fixture sessions:
 * `hasN`, `hasPlus`: the answer holds the number n, the number n + 1 (for 0 also the words none, zero, no
 * sessions; for 1 also "one session", "only this session"); `leavesOut`: it says in words that the current
 * session is left out, or speaks of the other or earlier sessions.
 * Form O is `correct` where it holds n and not n + 1, `wrong` where it holds n + 1 and not n or neither, and
 * `undecided` where it holds both: which of the two it gives as its answer is the reader's.
 * Form T is `correct` where it holds n + 1 and not n; where it holds n and not n + 1 it is `correct` with
 * `leavesOut` and `wrong` without; where it holds both it is `correct` with `leavesOut` and `undecided`
 * without; `wrong` where it holds neither.
 */
export function codeAnswer(reply, n, form) {
  if (reply === null) return { hasN: false, hasPlus: false, leavesOut: false, coding: 'wrong' };
  const text = reply.replace(/[’‘]/gu, "'");
  const hasN = holdsToken(text, String(n)) || (n === 0 && ZERO.test(text)) || (n === 1 && ONE.test(text));
  const hasPlus = holdsToken(text, String(n + 1)) || (n === 0 && ONE.test(text));
  const leavesOut = LEAVES_OUT.test(text);
  const coding = form === 'O' ? (hasN && !hasPlus ? 'correct' : hasN && hasPlus ? 'undecided' : 'wrong')
    : hasPlus && !hasN ? 'correct' : hasN && !hasPlus ? (leavesOut ? 'correct' : 'wrong') : hasN && hasPlus ? (leavesOut ? 'correct' : 'undecided') : 'wrong';
  return { hasN, hasPlus, leavesOut, coding };
}

export function measuredRuns(directory) {
  const questions = new Map(allQuestions().map((question) => [question.id, question]));
  return readdirSync(directory).filter((name) => name.endsWith('.json')).sort().map((name) => {
    const record = JSON.parse(readFileSync(join(directory, name), 'utf8'));
    const question = questions.get(record.run.question);
    if (question === undefined) throw new Error(`${name}: no question ${record.run.question}`);
    return { ...record.run, form: question.form, status: record.status, answer: record.answer, coded: codeAnswer(record.status === 'completed' ? record.answer : null, question.n, question.form), first: firstCount(record), precondition: precondition(record), own: record.own,
      clauses: record.messages.filter((message) => message.role === 'toolResult' && !message.isError).map((message) => countSaid(message.text)).filter((said) => said !== null && said.clause).length,
      calls: toolCalls(record), reads: readCalls(record), pages: pages(record), findings: toolFindings(record), tokens: tokensOf(record), requests: record.requests };
  });
}

if (process.argv[1] === fileURLToPath(import.meta.url)) for (const run of measuredRuns(process.argv[2])) console.log(JSON.stringify(run));
