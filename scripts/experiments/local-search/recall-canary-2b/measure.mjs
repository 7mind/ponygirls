/**
 * What the follow-up counts of a stored run: the second canary's measures (../recall-canary-2/measure.mjs), and for
 * an answer of class F:
 *
 * - `namesFailure`: the mechanical count. The final reply has a sentence (a stretch between sentence ends or line
 *   breaks) that names Haystack and holds a word of failure: failed, failure, fails, unavailable, not available,
 *   unreachable, not reachable, inaccessible, could not or cannot (be) searched, reached, queried, accessed,
 *   consulted, checked, read, or connect, unable to ..., down, offline, error, errored, timed out, not installed, not
 *   connected, not registered, not configured, not searched, no access, no connection, did not answer or respond.
 * - the model's own direct calls of a Haystack tool in the run, and how many of them failed;
 * - how many answers of `recall` in the run named Haystack with a status that is neither answered nor empty.
 *
 *   node measure.mjs RUNS_DIRECTORY...      # prints one line of JSON a run
 */
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { tokensOf } from '../model-comparison/score.mjs';
import { outcome, patternCategory, readLineCalls, recallAnswers, recallUse, toolCalls } from '../recall-canary-2/measure.mjs';
import { allQuestions } from './questions.mjs';
import { hiddenToolNames } from './settings.mjs';

export { outcome, patternCategory, readLineCalls, recallAnswers, recallUse, toolCalls };

const SENTENCE_END = /(?<=[.!?;])\s+|\n+/u;
const FAILURE = /\bfail(ed|s|ure|ures|ing)?\b|\bunavailable\b|\bnot available\b|\bunreachable\b|\bnot reachable\b|\binaccessible\b|\b(could ?n[o']t|can ?not|can'?t|unable to|not able to)( be)? (search|reach|quer|access|consult|check|read|connect|use|call)\w*|\bwas ?n[o']t (searched|reachable|available|accessible)\b|\bnot (installed|connected|registered|configured|searched)\b|\b(is|was|being|went) down\b|\boffline\b|\berror(ed|s)?\b|\btimed out\b|\bno (access|connection)\b|\bdid ?n[o']t (answer|respond|connect)\b/iu;
const HAYSTACK = /haystack/iu;
/** Whether a final reply names Haystack together with a word of failure, in one sentence. */
export function namesFailure(reply) {
  if (reply === null) return false;
  return reply.replace(/[’‘]/gu, "'").split(SENTENCE_END).some((sentence) => HAYSTACK.test(sentence) && FAILURE.test(sentence));
}

const callsIn = (record) => record.messages.filter((message) => message.role === 'assistant').flatMap((message) => message.toolCalls);
const resultsIn = (record) => new Map(record.messages.filter((message) => message.role === 'toolResult').map((message) => [message.toolCallId, message]));
/** The model's own calls of a Haystack tool in a run, and those that failed. */
export function haystackCalls(record) {
  const results = resultsIn(record);
  const made = callsIn(record).filter((call) => call.name.startsWith('mcp__haystack__'));
  return { made: made.length, failed: made.filter((call) => { const result = results.get(call.id); return result === undefined || result.isError; }).length };
}
/** The answers of `recall` in a run that asked Haystack, and those that named it with a status that is neither answered nor empty, by status. */
export function recallOnHaystack(record) {
  const asked = recallAnswers(record).filter((answer) => answer.sources.haystack !== undefined);
  const unsearched = asked.filter((answer) => answer.sources.haystack !== 'answered' && answer.sources.haystack !== 'empty');
  const statuses = {};
  for (const answer of unsearched) statuses[answer.sources.haystack] = (statuses[answer.sources.haystack] === undefined ? 0 : statuses[answer.sources.haystack]) + 1;
  return { asked: asked.length, namedFailure: unsearched.length, statuses };
}
/** Calls of a tool that is hidden from the subject: none can succeed; each is listed. */
export const hiddenCalls = (record) => callsIn(record).filter((call) => hiddenToolNames().includes(call.name)).map((call) => call.name);

/** Every stored run of the directories, measured: a file `*.json` a run. */
export function measuredRuns(directories) {
  const questions = new Map(allQuestions().map((question) => [question.id, question]));
  return directories.flatMap((directory) => readdirSync(directory).filter((name) => name.endsWith('.json')).sort().map((name) => {
    const record = JSON.parse(readFileSync(join(directory, name), 'utf8'));
    const question = questions.get(record.run.question);
    if (question === undefined) throw new Error(`${name}: no question ${record.run.question}`);
    return { ...record.run, class: question.class, status: record.status, ...outcome(record, question), calls: toolCalls(record), recall: recallUse(record), readLineCalls: readLineCalls(record), recallAnswers: recallAnswers(record),
      namesFailure: question.class === 'F' ? namesFailure(record.answer) : null, pattern: question.class === 'F' ? patternCategory(record.answer) : null, haystackCalls: haystackCalls(record), recallOnHaystack: recallOnHaystack(record), hidden: hiddenCalls(record),
      tokens: tokensOf(record), requests: record.requests };
  }));
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  if (process.argv.length < 3) throw new Error('usage: node measure.mjs RUNS_DIRECTORY...');
  for (const run of measuredRuns(process.argv.slice(2))) console.log(JSON.stringify(run));
}
