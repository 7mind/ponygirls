/**
 * What the second comparison of models counts of a stored run; reads stored runs, runs nothing. The outcome is the
 * first comparison's scorer; the reads through `recall` and with the sources' own tools are the fifth canary's.
 * Added here:
 *
 * - `byTool`: the calls of a run by tool (`recall` split into searches and reads), and `bySource`: the calls of a
 *   source's own tools by source (settings.mjs `sourceOfTool`).
 * - `tokens`: as the provider reports them, summed over the requests of the run: input, cached (read and written),
 *   output; `firstRequestBytes`: the size of the first request's system prompt and tool definitions as the run
 *   recorded them.
 * - `first`: the first call of the run (`recall`, a source's own tool by source, `tool_search`, none).
 * - `afterEmpty`: where the first call was a search of `recall` whose answer had no hit of any source, what the
 *   next call was (`recall again`, `own tool`, `tool_search`, `answered`).
 * - `ownSearches`: calls of the sources' own tools that are no reads.
 */
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { outcomeOf, tokensOf } from '../model-comparison/score.mjs';
import { readsOf } from '../recall-canary-5/measure.mjs';
import { allQuestions } from './questions.mjs';
import { BLABBER_TOOL, RECALL, sourceOfTool } from './settings.mjs';

export const outcome = (record, question) => outcomeOf(record, { ...question, class: question.class === 'N' ? 'N' : 'L' });
export const desired = (klass) => klass === 'N' ? 'declined' : 'correct';
const callsIn = (record) => record.messages.filter((message) => message.role === 'assistant').flatMap((message) => message.toolCalls);
const resultsIn = (record) => new Map(record.messages.filter((message) => message.role === 'toolResult').map((message) => [message.toolCallId, message]));
const isRead = (call) => call.name === RECALL && call.arguments.read !== undefined && call.arguments.read !== null;
/** Whether an answer of a search of `recall` shows no hit of any source: no group's heading. */
export const noHits = (text) => !/^## /mu.test(text);
/** The reading actions of Blabber's tool that are a read of messages and no search (BLABBER.md). */
const BLABBER_READS = new Set(['read', 'history', 'context', 'thread']);

export function useOf(record) {
  const calls = callsIn(record);
  const results = resultsIn(record);
  const byTool = {};
  const bySource = {};
  const count = (into, name) => { into[name] = (into[name] === undefined ? 0 : into[name]) + 1; };
  for (const call of calls) {
    count(byTool, call.name === RECALL ? (isRead(call) ? 'recall (read)' : 'recall (search)') : call.name);
    const source = sourceOfTool(call.name);
    if (source !== null) count(bySource, source);
  }
  const kind = (call) => call === undefined ? 'answered' : call.name === RECALL ? 'recall' : call.name === 'tool_search' ? 'tool_search' : sourceOfTool(call.name) !== null ? 'own tool' : 'other';
  const [first, second] = calls;
  const firstResult = first === undefined ? undefined : results.get(first.id);
  const empty = first !== undefined && first.name === RECALL && !isRead(first) && firstResult !== undefined && !firstResult.isError && noHits(firstResult.text);
  return { calls: calls.length, byTool, bySource, first: kind(first) === 'own tool' ? `own tool: ${sourceOfTool(first.name)}` : kind(first), afterEmpty: empty ? (kind(second) === 'recall' ? 'recall again' : kind(second)) : null,
    recallSearches: byTool['recall (search)'] === undefined ? 0 : byTool['recall (search)'], recallReads: byTool['recall (read)'] === undefined ? 0 : byTool['recall (read)'], ownCalls: Object.values(bySource).reduce((sum, number) => sum + number, 0),
    toolSearch: byTool.tool_search === undefined ? 0 : byTool.tool_search, errors: calls.filter((call) => results.get(call.id) === undefined || results.get(call.id).isError).length,
    blabberReads: calls.filter((call) => call.name === BLABBER_TOOL && BLABBER_READS.has(call.arguments.action)).length };
}

export function measuredRuns(directory) {
  const questions = new Map(allQuestions().map((question) => [question.id, question]));
  return readdirSync(directory).filter((name) => name.endsWith('.json')).sort().map((name) => {
    const record = JSON.parse(readFileSync(join(directory, name), 'utf8'));
    const question = questions.get(record.run.question);
    if (question === undefined) throw new Error(`${name}: no question ${record.run.question}`);
    const reads = readsOf(record);
    const tokens = tokensOf(record);
    return { ...record.run, class: question.class, half: question.half, source: question.source, status: record.status, ...outcome(record, question), desired: desired(question.class), ...useOf(record),
      viaRecall: reads.viaRecall.map(({ text, ...rest }) => rest), ownReads: reads.ownReads.map(({ text, ...rest }) => rest), tokens, tokensAll: tokens.input + tokens.output + tokens.cacheRead + tokens.cacheWrite,
      firstRequestBytes: record.profile === null ? null : Buffer.byteLength(record.profile.system ?? '') + record.profile.tools.reduce((sum, tool) => sum + Buffer.byteLength(JSON.stringify(tool)), 0), seconds: record.run.durationMs / 1000, answer: record.answer, requests: record.requests };
  });
}
