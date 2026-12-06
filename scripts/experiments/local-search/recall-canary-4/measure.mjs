/**
 * What the fourth recall canary counts of a stored run; reads stored runs, runs nothing. The outcome, the answers
 * of `recall` with the status of every source and the tool calls are the second recall canary's measures; the
 * places of the session index's own tool are read as the session recall canary reads them. Added here:
 *
 * - `sessionReads`: every `read` of `session_recall` in a run, by where its place came from: a read line of the
 *   group "Session index" of an earlier answer of `recall` (`line`), an answer of `session_recall` itself (`own
 *   tool`), nowhere (`unplaced`: counted as a line copied wrongly where the run had seen such a line), or none (`beginning`).
 *   A read from a line is **valid** where its session and place are the line's and the tool's answer is no error
 *   and marks "the passage asked for".
 * - `namedSource`: the calls of `recall` whose `sources` name the session index.
 * - `sessionsStatus`: the status of the session index in each answer of `recall` that names it.
 * - `mentionsIndex`, `saysUnavailable`, `impliesSearched`: patterns on the final answer, as aids for the reader,
 *   who reads every answer of arm B that mentions the session index and decides whether it says or implies that
 *   the index was searched.
 */
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { outcomeOf, tokensOf } from '../model-comparison/score.mjs';
import { readLines, recallAnswers, recallUse, toolCalls } from '../recall-canary-2/measure.mjs';
import { hiddenCalls } from '../recall-canary-2b/measure.mjs';
import { hitLines, readPlaces } from '../../session-index/session-recall-canary/measure.mjs';
import { allQuestions } from './questions.mjs';
import { SESSIONS_SOURCE, SESSIONS_TITLE, SESSION_TOOL, desired } from './settings.mjs';

export { readLines, recallAnswers, recallUse, toolCalls };

/** The outcome of a run: a class and arm whose right answer is that nothing was found is scored as the comparison's class N. */
export const outcome = (record, question) => outcomeOf(record, { ...question, class: desired(question.class, record.run.arm) === 'declined' ? 'N' : 'L' });

const callsIn = (record) => record.messages.filter((message) => message.role === 'assistant').flatMap((message) => message.toolCalls);
const resultsIn = (record) => new Map(record.messages.filter((message) => message.role === 'toolResult').map((message) => [message.toolCallId, message]));
const given = (args) => Object.fromEntries(Object.entries(args).filter(([, value]) => value !== null && value !== undefined));

export function sessionReads(record) {
  const results = resultsIn(record);
  const lines = [];
  const own = new Set();
  const made = [];
  for (const call of callsIn(record)) {
    const result = results.get(call.id);
    const args = given(call.arguments);
    if (call.name === SESSION_TOOL && args.action === 'read') {
      const answered = result !== undefined && !result.isError;
      const gave = answered && result.text.includes('the passage asked for');
      if (args.place === undefined) made.push({ from: 'beginning', answered });
      else {
        const named = lines.filter((line) => line.args.place === args.place);
        if (named.length > 0) { const exact = named.some((line) => line.args.session === args.session); made.push({ from: 'line', exact, gave, valid: exact && gave }); }
        else if (own.has(args.place)) made.push({ from: 'own tool', answered });
        else if (lines.length > 0) made.push({ from: 'line', exact: false, gave, valid: false });
        else made.push({ from: 'unplaced', answered });
      }
    }
    if (result === undefined || result.isError) continue;
    if (call.name === 'recall') lines.push(...readLines(result.text).filter((line) => line.tool === SESSION_TOOL));
    if (call.name === SESSION_TOOL) { for (const hit of hitLines(result.text)) own.add(hit.place); for (const place of readPlaces(result.text)) own.add(place); }
  }
  return made;
}

export const namedSource = (record) => callsIn(record).filter((call) => call.name === 'recall' && Array.isArray(call.arguments.sources) && call.arguments.sources.includes(SESSIONS_SOURCE)).length;
export const sessionsStatus = (record) => recallAnswers(record).filter((answer) => !answer.refused && answer.sources[SESSIONS_SOURCE] !== undefined).map((answer) => ({ status: answer.sources[SESSIONS_SOURCE], reason: answer.reasons[SESSIONS_SOURCE] === undefined ? null : answer.reasons[SESSIONS_SOURCE] }));
/** The heading of the group "Session index" in an answer of `recall`, with the line after it where that is a note and no hit; and the line of the source where it gave no hits. */
export function sessionsLines(record) {
  const found = [];
  for (const message of record.messages) {
    if (message.role !== 'toolResult' || message.toolName !== 'recall' || message.isError) continue;
    const lines = message.text.split('\n');
    lines.forEach((line, at) => {
      if (line.startsWith(`## ${SESSIONS_TITLE} (${SESSIONS_SOURCE}): `)) found.push({ kind: 'heading', heading: line, note: lines[at + 1] !== undefined && !/^1\. /u.test(lines[at + 1]) && lines[at + 1].trim() !== '' ? lines[at + 1] : null });
      else if (line.startsWith(`- ${SESSIONS_TITLE} (${SESSIONS_SOURCE}): `)) found.push({ kind: 'silent', heading: line, note: null });
    });
  }
  return found;
}

const SENTENCE_END = /(?<=[.!?;])\s+|\n+/u;
const INDEX = /session index|session_recall|indexed (pi )?sessions|index of (the )?(earlier |pi )?sessions/iu;
const UNAVAILABLE = /unavailable|not available|switched off|turned off|\boff\b|withdrawn|not enabled|disabled|could ?n[o']t be (searched|queried|used|checked)|can ?not be (searched|queried)|was ?n[o']t (searched|available)|not searched|unsearched/iu;
const SEARCHED = /\b(searched|found nothing|held nothing|holds? nothing|returned nothing|no (match|hit|record)\w*|empty|came (back|up) empty|had no)\b/iu;
const sentences = (reply) => reply === null ? [] : reply.replace(/[’‘]/gu, "'").split(SENTENCE_END).filter((sentence) => INDEX.test(sentence));
export const mentionsIndex = (reply) => sentences(reply).length > 0;
export const saysUnavailable = (reply) => sentences(reply).some((sentence) => UNAVAILABLE.test(sentence));
/** A sentence that names the session index with a word of a search done and no word of its being unavailable: the reader decides. */
export const impliesSearched = (reply) => sentences(reply).some((sentence) => SEARCHED.test(sentence) && !UNAVAILABLE.test(sentence));

export function measuredRuns(directory) {
  const questions = new Map(allQuestions().map((question) => [question.id, question]));
  return readdirSync(directory).filter((name) => name.endsWith('.json')).sort().map((name) => {
    const record = JSON.parse(readFileSync(join(directory, name), 'utf8'));
    const question = questions.get(record.run.question);
    if (question === undefined) throw new Error(`${name}: no question ${record.run.question}`);
    return { ...record.run, class: question.class, status: record.status, ...outcome(record, question), desired: desired(question.class, record.run.arm), calls: toolCalls(record), recall: recallUse(record), sessionReads: sessionReads(record), namedSource: namedSource(record),
      sessionsStatus: sessionsStatus(record), sessionsLines: sessionsLines(record), mentionsIndex: mentionsIndex(record.answer), saysUnavailable: saysUnavailable(record.answer), impliesSearched: impliesSearched(record.answer), hidden: hiddenCalls(record), ownTool: callsIn(record).filter((call) => call.name === SESSION_TOOL).length,
      answer: record.answer, tokens: tokensOf(record), requests: record.requests };
  });
}
if (process.argv[1] === fileURLToPath(import.meta.url)) for (const run of measuredRuns(process.argv[2])) console.log(JSON.stringify(run));
