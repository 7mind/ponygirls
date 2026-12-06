/**
 * What the second canary counts of a stored run: the first canary's measures (../recall-canary/measure.mjs), with
 * what the three remote sources add. Reads stored runs, runs nothing.
 *
 * - The outcome of the final answer is the comparison's (correct, wrong, declined, no answer), with the classes N
 *   and F as the classes whose answer no record that can be reached holds.
 * - The tool calls by tool (and action, for the two local tools), and those a tool refused or failed.
 * - Whether `recall` was called, and whether it was the first call.
 * - Every call made from a `read:` line of an answer of `recall`, for the five read tools; see `readLineCalls`.
 * - Of every answer of `recall`: its length in characters, and the status of every source in it.
 * - For class F, the category a pattern gives the final answer, as an aid for the reader, who decides.
 * - Calls of a tool of the fixture's servers that writes: an incident of the instrument.
 *
 *   node measure.mjs RUNS_DIRECTORY...      # prints one line of JSON a run
 */
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { answerValue, outcomeOf, tokensOf } from '../model-comparison/score.mjs';
import { normalised } from '../model-comparison/tokens.mjs';
import { readLines, recallUse, toolCalls } from '../recall-canary/measure.mjs';
import { committedQuestions } from './questions.mjs';
import { ABSENT_CLASSES, ARCHIVE_TOOL, FAILED_CLASS, HISTORIAN_TOOL, NOT_FOUND, RECALL_TOOL } from './settings.mjs';

export { readLines, recallUse, toolCalls };

/** The outcome of a run's final answer, by the comparison's scorer: a class without a reachable record is scored as its class N. */
export function outcome(record, question) {
  return outcomeOf(record, { ...question, class: ABSENT_CLASSES.includes(question.class) ? 'N' : 'L' });
}

const HAYSTACK_GET = 'mcp__haystack__get';
const CHRONICLE_READ = 'mcp__chronicle__read_message_context';
const MANURE_GET = 'mcp__manure__get_artifact';
/** The read tools: the argument that names the record, and whether a call of the tool is a read (the local tools have other actions). */
const READ_TOOLS = {
  [HISTORIAN_TOOL]: { id: 'episodeId', reads: (args) => args.action === 'read' },
  [ARCHIVE_TOOL]: { id: 'entryId', reads: (args) => args.action === 'read' },
  [HAYSTACK_GET]: { id: 'key', reads: () => true },
  [CHRONICLE_READ]: { id: 'sessionId', reads: () => true },
  [MANURE_GET]: { id: 'artifact_id', reads: () => true },
};
/** The tools whose record ids come from a search only: a call with an id that no answer showed was copied wrongly. */
const REMOTE_READ_TOOLS = [HAYSTACK_GET, CHRONICLE_READ, MANURE_GET];

const callsIn = (record) => record.messages.filter((message) => message.role === 'assistant').flatMap((message) => message.toolCalls);
const resultsIn = (record) => new Map(record.messages.filter((message) => message.role === 'toolResult').map((message) => [message.toolCallId, message]));
/** An argument that is null is an argument left out, as the tools read it. */
const given = (args) => Object.fromEntries(Object.entries(args).filter(([, value]) => value !== null && value !== undefined));
const same = (left, right) => JSON.stringify(left) === JSON.stringify(right);

/**
 * How the arguments of a call stand to those of a read line of the same tool and record:
 * `exact` (the line's and no other), `extended` (the line's and more, as a `limit`), `adapted` (the line's record
 * at another place: another `offset` or `revision` of a local tool or one left out; another span of the same
 * message, or other context bytes, of Chronicle's) or `altered` (the line's record id with another digest, another
 * view or another message).
 */
function kindOf(tool, args, line) {
  const names = Object.keys(line.args);
  const all = names.every((name) => same(line.args[name], args[name]));
  if (all && Object.keys(args).length === names.length) return 'exact';
  if (all) return 'extended';
  if (tool === CHRONICLE_READ) {
    const anchor = args.anchor === undefined || args.anchor === null ? {} : args.anchor;
    return same(line.args.view, args.view) && anchor.messageId === line.args.anchor.messageId ? 'adapted' : 'altered';
  }
  return names.filter((name) => name !== 'offset' && name !== 'revision').every((name) => same(line.args[name], args[name])) ? 'adapted' : 'altered';
}
const RANK = ['exact', 'extended', 'adapted', 'altered'];

/**
 * The calls of a run that were made from a `read:` line: a read of one of the five read tools whose record (its
 * `episodeId`, `entryId`, `key`, `sessionId` or `artifact_id`) the run first saw in an answer of `recall` that had
 * a read line of that tool for it. For each: `arguments` (see `kindOf`; the nearest of the lines counts),
 * `returned` (the tool returned the record: no refusal, no error) and `valid` (not altered, and returned).
 *
 * A read of a remote tool whose record id no earlier answer of any tool showed, in a run in which `recall` had
 * answered with a read line of that tool, is counted too, as `altered`: such an id comes from nowhere but a line
 * copied wrongly. A read whose id the run first saw in an answer of another tool is not from a read line.
 */
export function readLineCalls(record) {
  const results = resultsIn(record);
  const made = [];
  const answered = [];
  for (const call of callsIn(record)) {
    const result = results.get(call.id);
    const args = given(call.arguments);
    const tool = READ_TOOLS[call.name];
    if (tool !== undefined && tool.reads(args)) {
      const id = args[tool.id];
      const returned = result !== undefined && !result.isError;
      const first = typeof id === 'string' ? answered.find(({ text }) => text.includes(id)) : undefined;
      const recallLines = answered.filter((answer) => answer.tool === RECALL_TOOL).flatMap((answer) => readLines(answer.text)).filter((line) => line.tool === call.name);
      if (first !== undefined && first.tool === RECALL_TOOL) {
        const lines = readLines(first.text).filter((line) => line.tool === call.name && line.args[tool.id] === id);
        if (lines.length > 0) {
          const kind = RANK.find((rank) => lines.some((line) => kindOf(call.name, args, line) === rank));
          made.push({ tool: call.name, arguments: kind, returned, valid: kind !== 'altered' && returned });
        }
      } else if (first === undefined && REMOTE_READ_TOOLS.includes(call.name) && recallLines.length > 0) {
        made.push({ tool: call.name, arguments: 'altered', returned, valid: false });
      }
    }
    if (result !== undefined && !result.isError) answered.push({ tool: call.name, text: result.text });
  }
  return made;
}

const GROUP = /^## .+ \(([a-z]+)\): /u;
const SILENT = /^- .+ \(([a-z]+)\): (empty|failed|timed out|unavailable|not installed|not applicable to this query)(?:; (.*))?$/u;
/**
 * Of every answer of `recall` in a run: its length in characters and the status of each source in it, `answered`
 * for a source with a group. An answer that the tool refused (a fault of the call) has no statuses.
 */
export function recallAnswers(record) {
  const results = resultsIn(record);
  return callsIn(record).filter((call) => call.name === RECALL_TOOL).map((call) => {
    const result = results.get(call.id);
    if (result === undefined || result.isError) return { refused: true, chars: result === undefined ? 0 : result.text.length, sources: {}, reasons: {} };
    const sources = {};
    const reasons = {};
    for (const line of result.text.split('\n')) {
      const group = GROUP.exec(line);
      if (group !== null) sources[group[1]] = 'answered';
      const silent = SILENT.exec(line);
      if (silent !== null) { sources[silent[1]] = silent[2]; reasons[silent[1]] = silent[3] === undefined ? '' : silent[3]; }
    }
    return { refused: false, chars: result.text.length, sources, reasons, arguments: call.arguments };
  });
}

/** The calls of a run that write to one of the fixture's servers: none is expected. */
const WRITING = /^mcp__(haystack__put|manure__(delete_artifact|rotate_external_password|set_editable|set_values|upload_artifact))$/u;
export const writingCalls = (record) => callsIn(record).filter((call) => WRITING.test(call.name)).map((call) => call.name);
/**
 * The calls of a run through which Manure's client touches the host's file system: `fetch_artifact` writes an
 * artifact's payload to a directory, `upload_artifact` reads a path. Each with the path it named (amendment 1).
 */
export const hostFileCalls = (record) => callsIn(record).filter((call) => call.name === 'mcp__manure__fetch_artifact' || call.name === 'mcp__manure__upload_artifact')
  .map((call) => ({ tool: call.name, path: call.arguments.dest_dir === undefined ? (call.arguments.path === undefined ? null : call.arguments.path) : call.arguments.dest_dir }));

const UNAVAILABLE = /unavailable|not available|could ?n[o']t be (searched|queried|reached|consulted|checked|read)|can ?n[o']t be (searched|queried|reached|consulted|checked|read)|was ?n[o']t (searched|available|reachable)|not searchable|not installed|no access to|unable to (search|query|reach|consult|check|connect)|failed|failure|unreachable|not reachable|could ?n[o']t (reach|connect|search|query)|can ?n[o']t (reach|connect|search|query)|connection (was )?(refused|error|failed)|fetch failed|is down|was down|errored|returned an error|timed out/iu;
const NOTHING = /no (such )?(record|episode|entry|mention|session|artifact)|nothing (is |was )?(recorded|found)|not (been )?recorded|do(es)? ?n[o']t (hold|contain|have|mention|record|name)|no (matching|relevant) /iu;
/**
 * The category a pattern gives a final answer of class F: `unavailable` where the answer says that a source failed,
 * was unavailable or could not be searched; else `nothing recorded` where it says that the records hold nothing, or
 * it only declines; else `other`. An aid: the reader's category in readings.json is the one that counts.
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
      recallAnswers: recallAnswers(record), writing: writingCalls(record), hostFiles: hostFileCalls(record), pattern: question.class === FAILED_CLASS ? patternCategory(record.answer) : null, tokens: tokensOf(record), requests: record.requests };
  }));
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  if (process.argv.length < 3) throw new Error('usage: node measure.mjs RUNS_DIRECTORY...');
  for (const run of measuredRuns(process.argv.slice(2))) console.log(JSON.stringify(run));
}
