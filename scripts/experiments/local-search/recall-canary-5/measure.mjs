/**
 * What the fifth recall canary counts of a stored run; reads stored runs, runs nothing. The outcome and the tool
 * calls are the earlier canaries' measures. Added here, of every call of a run in its order:
 *
 * - **a read through `recall`** (`viaRecall`): a call of `recall` whose arguments hold `read`. Of each: the read's
 *   tool and whether that tool is deferred (Chronicle, Manure) or direct; whether tool and arguments are those of
 *   a read line that an earlier answer of `recall` showed in this run (`fromLine`, the arguments compared as
 *   values); whether the call was **refused** (an error of the tool; `reason` is its text) or answered "Not read
 *   by …" (`status`); the text after the answer's two heading lines (`text`), and whether `recall` cut it; and
 *   whether the call also held a query or another parameter (`with`).
 * - **a read with the source's own tool** (`ownReads`): a call of a read tool itself (Chronicle's
 *   `read_message_context`, Manure's `get_artifact`, Haystack's `get`, and `read` of the Historian, the context
 *   archive and the session index), with whether it was answered and whether it was a line's call.
 * - `deferredCalls`: every call of a tool of Chronicle or Manure, by name, with the errors; `toolSearch`: the calls
 *   of `tool_search`. `route` names how a run got at a deferred read: `loaded` (it called a tool of Chronicle or
 *   Manure itself, which it can only after `tool_search`), `through recall` (a read through `recall` of a deferred
 *   tool, answered), `searched again` (neither, and more than one search with `recall`), `neither`.
 */
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { outcomeOf, tokensOf } from '../model-comparison/score.mjs';
import { holdsToken } from '../model-comparison/tokens.mjs';
import { readLines, toolCalls } from '../recall-canary-2/measure.mjs';
import { hiddenCalls } from '../recall-canary-2b/measure.mjs';
import { allQuestions } from './questions.mjs';
import { DEFERRED_READS, DIRECT_READS } from './settings.mjs';

export { readLines, toolCalls };

/** The outcome of a run: N is right where it declines, every other class where it holds the gold token. */
export const outcome = (record, question) => outcomeOf(record, { ...question, class: question.class === 'N' ? 'N' : 'L' });
export const desired = (klass) => klass === 'N' ? 'declined' : 'correct';

const callsIn = (record) => record.messages.filter((message) => message.role === 'assistant').flatMap((message) => message.toolCalls);
const resultsIn = (record) => new Map(record.messages.filter((message) => message.role === 'toolResult').map((message) => [message.toolCallId, message]));
const given = (args) => Object.fromEntries(Object.entries(args === null || typeof args !== 'object' ? {} : args).filter(([, value]) => value !== null && value !== undefined));
/** A value as a text in which the order of an object's names does not count. */
export const canonical = (value) => Array.isArray(value) ? `[${value.map(canonical).join(',')}]` : value !== null && typeof value === 'object' ? `{${Object.keys(value).sort().map((name) => `${JSON.stringify(name)}:${canonical(value[name])}`).join(',')}}` : JSON.stringify(value);
export const callKey = (tool, args) => `${tool} ${canonical(args)}`;
const READ_TOOLS = { ...DEFERRED_READS, ...DIRECT_READS };
const kindOf = (tool) => DEFERRED_READS[tool] !== undefined ? 'deferred' : DIRECT_READS[tool] !== undefined ? 'direct' : 'no read tool';
/** Whether a call of a tool itself is a read: the tools that only read, and `action: read` of the three local tools. */
const isOwnRead = (name, args) => READ_TOOLS[name] !== undefined && (name.startsWith('mcp__') || args.action === 'read');
const HEAD = /^[^\n]*\n(Read by|Not read by) ([^\n]*?)(?::\n|: ([^\n]*)\n?)/u;
const CUT = /\n?\[recall left out the [0-9]+ characters that follow; [^\n]*\]\n$/u;

/** The reads of a run: through `recall` and with the sources' own tools, in the order of the calls. */
export function readsOf(record) {
  const results = resultsIn(record);
  const lines = new Set();
  const viaRecall = [];
  const ownReads = [];
  for (const call of callsIn(record)) {
    const result = results.get(call.id);
    const args = given(call.arguments);
    const answered = result !== undefined && !result.isError;
    if (call.name === 'recall' && args.read !== undefined) {
      const read = args.read !== null && typeof args.read === 'object' ? args.read : {};
      const tool = typeof read.tool === 'string' ? read.tool : null;
      const key = callKey(tool, given(read.args));
      const head = answered ? HEAD.exec(result.text) : null;
      const status = !answered ? 'refused' : head === null ? 'another answer' : head[1] === 'Read by' ? 'read' : 'not read';
      const body = status === 'read' ? result.text.slice(head[0].length) : null;
      viaRecall.push({ tool, kind: kindOf(tool), key, fromLine: lines.has(key), status, reason: status === 'refused' ? (result === undefined ? 'no result' : result.text.slice(0, 300)) : status === 'not read' ? head[3] : null,
        text: body === null ? null : body.replace(CUT, ''), cut: body !== null && CUT.test(body), with: Object.keys(args).filter((name) => name !== 'read') });
    } else if (isOwnRead(call.name, args)) ownReads.push({ tool: call.name, kind: kindOf(call.name), key: callKey(call.name, args), fromLine: lines.has(callKey(call.name, args)), answered, text: answered ? result.text : null });
    if (call.name === 'recall' && answered) for (const line of readLines(result.text)) lines.add(callKey(line.tool, line.args));
  }
  return { viaRecall, ownReads };
}

export function deferredUse(record) {
  const results = resultsIn(record);
  const calls = callsIn(record);
  const deferred = calls.filter((call) => /^mcp__(chronicle|manure)__/u.test(call.name));
  const byName = {};
  for (const call of deferred) byName[call.name] = (byName[call.name] === undefined ? 0 : byName[call.name]) + 1;
  return { toolSearch: calls.filter((call) => call.name === 'tool_search').length, deferredCalls: deferred.length, byName, errors: deferred.filter((call) => results.get(call.id) === undefined || results.get(call.id).isError).length,
    searches: calls.filter((call) => call.name === 'recall' && given(call.arguments).read === undefined).length };
}
export function routeOf(reads, use) {
  if (use.deferredCalls > use.errors) return 'loaded';
  if (reads.viaRecall.some((read) => read.kind === 'deferred' && read.status === 'read')) return 'through recall';
  return use.searches > 1 ? 'searched again' : 'neither';
}

export function measuredRuns(directory) {
  const questions = new Map(allQuestions().map((question) => [question.id, question]));
  return readdirSync(directory).filter((name) => name.endsWith('.json')).sort().map((name) => {
    const record = JSON.parse(readFileSync(join(directory, name), 'utf8'));
    const question = questions.get(record.run.question);
    if (question === undefined) throw new Error(`${name}: no question ${record.run.question}`);
    const reads = readsOf(record);
    const use = deferredUse(record);
    const tokens = tokensOf(record);
    return { ...record.run, class: question.class, source: question.source === undefined ? null : question.source, status: record.status, ...outcome(record, question), desired: desired(question.class), calls: toolCalls(record), ...reads, ...use, route: routeOf(reads, use),
      goldInRecall: record.messages.some((message) => message.role === 'toolResult' && message.toolName === 'recall' && !message.isError && !/^[^\n]*\n(Read|Not read) by /u.test(message.text) && holdsToken(message.text, question.gold)),
      hidden: hiddenCalls(record), answer: record.answer, tokens, tokensAll: tokens.input + tokens.output + tokens.cacheRead + tokens.cacheWrite, requests: record.requests };
  });
}
if (process.argv[1] === fileURLToPath(import.meta.url)) for (const run of measuredRuns(process.argv[2])) console.log(JSON.stringify(run));
