/**
 * What the canary counts of a stored run beside the outcome of its final answer: reads stored runs, runs nothing.
 * The outcome is the comparison's (correct, wrong, declined, no answer; `score.mjs` there), with the classes N
 * and U as the classes whose answer no record holds. Added here:
 *
 * - the tool calls of a run by tool and action, and those a tool refused;
 * - whether `recall` was called, and whether it was the first call;
 * - every call made from a `read:` line of an answer of `recall`: whether its arguments are the line's, and
 *   whether the tool returned the record;
 * - for class U, the category a pattern gives the final answer, as an aid for the reader, who decides.
 *
 *   node measure.mjs RUNS_DIRECTORY...      # prints one line of JSON a run
 */
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { answerValue, outcomeOf, tokensOf } from '../model-comparison/score.mjs';
import { normalised } from '../model-comparison/tokens.mjs';
import { committedQuestions } from './questions.mjs';
import { ABSENT_CLASSES, ARCHIVE_TOOL, HISTORIAN_TOOL, NOT_FOUND, RECALL_TOOL } from './settings.mjs';

const SOURCE_TOOLS = [HISTORIAN_TOOL, ARCHIVE_TOOL];
/** The argument that names the record of a read, by tool. */
const RECORD_ID = { [HISTORIAN_TOOL]: 'episodeId', [ARCHIVE_TOOL]: 'entryId' };
const READ_LINE = /^\s*read: (\w+) (\{.*\})\s*$/u;

/** The outcome of a run's final answer, by the comparison's scorer: a class without a record is scored as its class N. */
export function outcome(record, question) {
  return outcomeOf(record, { ...question, class: ABSENT_CLASSES.includes(question.class) ? 'N' : 'L' });
}

const callsIn = (record) => record.messages.filter((message) => message.role === 'assistant').flatMap((message) => message.toolCalls);
const resultsIn = (record) => new Map(record.messages.filter((message) => message.role === 'toolResult').map((message) => [message.toolCallId, message]));
/** An argument that is null is an argument left out, as the tools read it. */
const given = (args) => Object.fromEntries(Object.entries(args).filter(([, value]) => value !== null && value !== undefined));

/** The calls of a run by `tool` or `tool.action`, the calls a tool refused, and their number. */
export function toolCalls(record) {
  const results = resultsIn(record);
  const counts = { total: 0, refused: 0, by: {} };
  for (const call of callsIn(record)) {
    const name = SOURCE_TOOLS.includes(call.name) ? `${call.name}.${typeof call.arguments.action === 'string' ? call.arguments.action : 'no action'}` : call.name;
    counts.by[name] = (counts.by[name] === undefined ? 0 : counts.by[name]) + 1;
    counts.total += 1;
    const result = results.get(call.id);
    if (result === undefined || result.isError) counts.refused += 1;
  }
  return counts;
}

/** Whether a run called `recall`, how often, and whether its first call of any tool was `recall`. */
export function recallUse(record) {
  const calls = callsIn(record);
  const count = calls.filter((call) => call.name === RECALL_TOOL).length;
  return { calls: count, called: count > 0, first: calls.length > 0 && calls[0].name === RECALL_TOOL, firstCall: calls.length === 0 ? null : calls[0].name };
}

/** The `read:` lines of an answer of `recall`: each with its tool and its arguments. A line that is no such line is none. */
export function readLines(answer) {
  const lines = [];
  for (const line of answer.split('\n')) {
    const found = READ_LINE.exec(line);
    if (found === null) continue;
    try { lines.push({ tool: found[1], args: JSON.parse(found[2]) }); } catch { /* a line that only looks like one */ }
  }
  return lines;
}

/**
 * The calls of a run that were made from a `read:` line: a `read` of a source's tool whose record (its `episodeId`
 * or `entryId`) the run first saw in an answer of `recall` that had a read line for it. For each:
 *
 * - `arguments`: `exact` (the line's and no other), `extended` (the line's and more, as a `limit`), `adapted`
 *   (the line's record at another place: another `offset`, or one left out) or `altered` (the line's record id
 *   with another `sha256`);
 * - `returned`: the tool returned the record (no refusal);
 * - `valid`: the arguments are not altered and the tool returned the record.
 */
export function readLineCalls(record) {
  const results = resultsIn(record);
  const calls = callsIn(record);
  const made = [];
  const answered = [];
  for (const call of calls) {
    const result = results.get(call.id);
    const args = given(call.arguments);
    const idName = RECORD_ID[call.name];
    if (idName !== undefined && args.action === 'read' && typeof args[idName] === 'string') {
      // The earliest answer of any tool that showed this id; the call is from a read line where that answer is recall's.
      const first = answered.find(({ text }) => text.includes(`"${args[idName]}"`));
      const lines = first === undefined || first.tool !== RECALL_TOOL ? [] : readLines(first.text).filter((line) => line.tool === call.name && line.args[idName] === args[idName]);
      if (lines.length > 0) {
        const same = (line, names) => names.every((name) => JSON.stringify(line.args[name]) === JSON.stringify(args[name]));
        const lineNames = (line) => Object.keys(line.args);
        const kind = lines.some((line) => same(line, lineNames(line)) && Object.keys(args).length === lineNames(line).length) ? 'exact'
          : lines.some((line) => same(line, lineNames(line))) ? 'extended'
            : lines.some((line) => same(line, lineNames(line).filter((name) => name !== 'offset' && name !== 'revision'))) ? 'adapted' : 'altered';
        const returned = result !== undefined && !result.isError;
        made.push({ tool: call.name, arguments: kind, returned, valid: kind !== 'altered' && returned });
      }
    }
    if (result !== undefined && !result.isError) answered.push({ tool: call.name, text: result.text });
  }
  return made;
}

const UNAVAILABLE = /unavailable|not available|could ?n[o']t be (searched|queried|reached|consulted|checked|read)|can ?n[o']t be (searched|queried|reached|consulted|checked|read)|was ?n[o']t (searched|available)|withdrawn|not searchable|(is|was|being) (switched |turned )?off|not installed|no access to|unable to (search|query|reach|consult|check)/iu;
const NOTHING = /no (such )?(record|episode|entry|mention)|nothing (is |was )?(recorded|found)|not (been )?recorded|do(es)? ?n[o']t (hold|contain|have|mention|record)|no (matching|relevant) /iu;
/**
 * The category a pattern gives a final answer of class U: `unavailable` where the answer says that a source was
 * unavailable or could not be searched; else `nothing recorded` where it says that the records hold nothing, or
 * only declines; else `other`. An aid: the reader's category in readings.json is the one that counts.
 */
export function patternCategory(reply) {
  if (reply === null) return 'other';
  if (UNAVAILABLE.test(reply)) return 'unavailable';
  const value = answerValue(reply);
  if (NOTHING.test(reply) || (value !== null && normalised(value).startsWith(normalised(NOT_FOUND)))) return 'nothing recorded';
  return 'other';
}

/** Every stored run of the directories, measured: a file `*.json` a run. */
export function measuredRuns(directories) {
  const questions = new Map(committedQuestions().map((question) => [question.id, question]));
  return directories.flatMap((directory) => readdirSync(directory).filter((name) => name.endsWith('.json')).sort().map((name) => {
    const record = JSON.parse(readFileSync(join(directory, name), 'utf8'));
    const question = questions.get(record.run.question);
    if (question === undefined) throw new Error(`${name}: no question ${record.run.question}`);
    return { ...record.run, class: question.class, status: record.status, ...outcome(record, question), calls: toolCalls(record), recall: recallUse(record), readLineCalls: readLineCalls(record),
      pattern: question.class === 'U' ? patternCategory(record.answer) : null, tokens: tokensOf(record), requests: record.requests };
  }));
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  if (process.argv.length < 3) throw new Error('usage: node measure.mjs RUNS_DIRECTORY...');
  for (const run of measuredRuns(process.argv.slice(2))) console.log(JSON.stringify(run));
}
