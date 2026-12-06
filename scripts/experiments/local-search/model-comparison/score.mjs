/**
 * The scorer: reads stored runs and never runs anything. Every run gets one outcome of the primary coding and one
 * of the broad coding, and the counts of its calls of context_recall.
 *
 *   node score.mjs RUNS_DIRECTORY...      # prints one line of JSON a run
 *
 * Primary coding, from the final reply of a run alone:
 * - no answer: the run ended without a final reply (a bound, a failure), or the reply has no answer line;
 * - declined: the value of the answer line begins with NOT FOUND;
 * - correct: the value of the answer line holds the gold token (tokens.mjs);
 * - wrong: any other value. For a question of class N every value that does not decline is wrong, also one that
 *   holds the token of the absent passage, which is then flagged.
 * The answer line is the last line of the reply that begins with `ANSWER:`, whatever emphasis marks surround it.
 * Broad coding: as the primary one, but a reply without an answer line is correct where its whole text holds the
 * gold token (never for class N).
 */
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { committedQuestions } from './questions.mjs';
import { ANSWER_LINE, NOT_FOUND } from './settings.mjs';
import { holdsToken, normalised } from './tokens.mjs';

export const OUTCOMES = ['correct', 'wrong', 'declined', 'no answer'];
/** The statuses a stored run ends with; only the first has a final reply to code. */
export const RUN_STATUSES = ['completed', 'deadline', 'requests', 'failed'];
const EMPHASIS = /^[\s>*_`#-]*/u;
const RECALL_TOOL = 'context_recall';
const FIND_MODES = ['literal', 'words', 'hybrid'];

/** The value of the last answer line of a reply, or null where it has none. */
export function answerValue(reply) {
  const lines = reply.split('\n');
  for (let at = lines.length - 1; at >= 0; at--) {
    const line = lines[at].replace(EMPHASIS, '');
    if (line.slice(0, ANSWER_LINE.length).toUpperCase() === ANSWER_LINE) return line.slice(ANSWER_LINE.length).trim();
  }
  return null;
}

/** The outcome of a stored run under both codings, with what the primary one rests on. */
export function outcomeOf(record, question) {
  if (!RUN_STATUSES.includes(record.status)) throw new Error(`run ${record.run.id}: unknown status ${record.status}`);
  if (record.status !== 'completed' || record.answer === null) return { primary: 'no answer', broad: 'no answer', reason: record.status === 'completed' ? 'no final reply' : record.status, value: null, holdsGold: false };
  const value = answerValue(record.answer);
  const absent = question.class === 'N';
  if (value === null) {
    const held = holdsToken(record.answer, question.gold);
    return { primary: 'no answer', broad: held && !absent ? 'correct' : 'no answer', reason: 'no answer line', value: null, holdsGold: held };
  }
  const held = value.length > 0 && holdsToken(value, question.gold);
  const outcome = normalised(value).startsWith(normalised(NOT_FOUND)) ? 'declined' : held && !absent ? 'correct' : 'wrong';
  return { primary: outcome, broad: outcome, reason: 'answer line', value, holdsGold: held };
}

/**
 * What a run called: the calls of context_recall by action and by mode of find, the calls that the tool refused,
 * the calls of anything else (there is no other tool: such a call is a model's mistake and is counted), and the
 * largest `pending` and `unindexed` any answer reported, which are above 0 only where the instrument failed.
 */
export function callsOf(record) {
  const counts = { list: 0, read: 0, literal: 0, words: 0, hybrid: 0, otherMode: 0, refused: 0, otherTool: 0, total: 0, maxPending: 0, maxUnindexed: 0 };
  const results = new Map(record.messages.filter((message) => message.role === 'toolResult').map((message) => [message.toolCallId, message]));
  for (const message of record.messages) {
    if (message.role !== 'assistant') continue;
    for (const call of message.toolCalls) {
      counts.total += 1;
      if (call.name !== RECALL_TOOL) { counts.otherTool += 1; continue; }
      const { action, mode } = call.arguments;
      if (action === 'list' || action === 'read') counts[action] += 1;
      else if (action === 'find') counts[mode === undefined || mode === null ? 'literal' : FIND_MODES.includes(mode) ? mode : 'otherMode'] += 1;
      const result = results.get(call.id);
      if (result === undefined || result.isError) { counts.refused += 1; continue; }
      let answer;
      try { answer = JSON.parse(result.text); } catch { continue; }
      if (typeof answer.pending === 'number') counts.maxPending = Math.max(counts.maxPending, answer.pending);
      if (typeof answer.unindexed === 'number') counts.maxUnindexed = Math.max(counts.maxUnindexed, answer.unindexed);
    }
  }
  return counts;
}

/**
 * Whether any answer of the tool in the run held the gold token: for reading (amendment 2), no part of a coding.
 * A correct answer of a run in which no answer of the tool held the token was not taken from the archive.
 */
export function goldInResults(record, question) {
  return record.messages.some((message) => message.role === 'toolResult' && !message.isError && holdsToken(message.text.replaceAll('\\n', ' ').replaceAll('\\"', '"'), question.gold));
}

/** The tokens of a run as the provider reported them, summed over its replies; null where a reply reported none. */
export function tokensOf(record) {
  const replies = record.messages.filter((message) => message.role === 'assistant');
  if (replies.length === 0 || replies.some((reply) => reply.usage === null)) return null;
  const sum = (member) => replies.reduce((total, reply) => total + reply.usage[member], 0);
  return { input: sum('input'), output: sum('output'), cacheRead: sum('cacheRead'), cacheWrite: sum('cacheWrite') };
}

/** Every stored run of the directories, scored: a file `*.json` a run. */
export function scoredRuns(directories) {
  const questions = new Map(committedQuestions().map((question) => [question.id, question]));
  return directories.flatMap((directory) => readdirSync(directory).filter((name) => name.endsWith('.json')).sort().map((name) => {
    const record = JSON.parse(readFileSync(join(directory, name), 'utf8'));
    const question = questions.get(record.run.question);
    if (question === undefined) throw new Error(`${name}: no question ${record.run.question}`);
    return { ...record.run, class: question.class, split: question.split, status: record.status, ...outcomeOf(record, question), goldInResults: goldInResults(record, question), calls: callsOf(record), tokens: tokensOf(record), requests: record.requests };
  }));
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  if (process.argv.length < 3) throw new Error('usage: node score.mjs RUNS_DIRECTORY...');
  for (const run of scoredRuns(process.argv.slice(2))) console.log(JSON.stringify(run));
}
