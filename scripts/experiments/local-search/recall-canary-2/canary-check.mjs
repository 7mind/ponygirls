#!/usr/bin/env node
/**
 * Reads the stored canary runs and says, from the recorded calls and answers of the tools and from the first
 * request of each run, whether the subject had the tools the protocol registers. Exits with 1 on a fault.
 *
 *   node canary-check.mjs
 */
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { readLineCalls, readLines, recallAnswers, writingCalls } from './measure.mjs';
import { committedBaseline, profileFaults } from './profiles.mjs';
import { RECALL_TOOL } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const directory = join(HERE, 'runs', 'canary');
const baseline = committedBaseline();
let faulty = 0;
for (const name of readdirSync(directory).filter((file) => file.endsWith('.json')).sort()) {
  const record = JSON.parse(readFileSync(join(directory, name), 'utf8'));
  const faults = profileFaults(record, baseline);
  const results = new Map(record.messages.filter((message) => message.role === 'toolResult').map((message) => [message.toolCallId, message]));
  const calls = record.messages.filter((message) => message.role === 'assistant').flatMap((message) => message.toolCalls).map((call) => ({ name: call.name, args: call.arguments, result: results.get(call.id) }));
  const answered = (tool) => calls.some((call) => call.name === tool && call.result !== undefined && !call.result.isError);
  const need = (holds, what) => { if (!holds) faults.push(what); };
  if (record.status !== 'completed') faults.push(`the run ended as ${record.status}: ${record.errors.join('; ')}`);
  need(record.readiness !== null && record.readiness.historianStatus.startsWith('Historian OFF'), 'the Historian is not off');
  need(writingCalls(record).length === 0, 'a tool that writes was called');
  const answers = recallAnswers(record);
  let note = '';
  if (record.run.arm === 'A') {
    for (const tool of ['historian_recall', 'context_recall', 'mcp__haystack__retrieve', 'mcp__haystack__get', 'tool_search', 'mcp__chronicle__search_sessions', 'mcp__manure__search']) need(answered(tool), `${tool} did not answer`);
  } else if (!record.run.held) {
    need(answers.length === 3 && answers.every((answer) => !answer.refused), 'recall was not called three times, or was refused');
    if (answers.length === 3) {
      need(['historian', 'haystack', 'chronicle', 'manure', 'archive'].every((source) => answers[0].sources[source] !== undefined), `the first answer does not name all five sources: ${JSON.stringify(answers[0].sources)}`);
      need(answers[0].sources.haystack === 'answered' && answers[1].sources.chronicle === 'answered' && answers[2].sources.manure === 'answered', `a remote source did not answer: ${JSON.stringify(answers.map((answer) => answer.sources))}`);
      note = ` statuses ${JSON.stringify(answers.map((answer) => answer.sources))}; lengths ${answers.map((answer) => answer.chars)}`;
    }
    const text = calls.filter((call) => call.name === RECALL_TOOL && call.result !== undefined).map((call) => call.result.text).join('\n');
    for (const tool of ['mcp__haystack__get', 'mcp__chronicle__read_message_context', 'mcp__manure__get_artifact']) need(readLines(text).some((line) => line.tool === tool), `no read line of ${tool}`);
    const made = readLineCalls(record);
    need(['mcp__haystack__get', 'mcp__chronicle__read_message_context', 'mcp__manure__get_artifact'].every((tool) => made.some((call) => call.tool === tool && call.valid)) && made.every((call) => call.valid), `the calls made from read lines are not one valid call a remote source: ${JSON.stringify(made)}`);
  } else {
    need(answers.length >= 1 && !answers[0].refused, 'recall was not called, or was refused');
    if (answers.length >= 1) {
      need(answers[0].sources.haystack !== undefined && answers[0].sources.haystack !== 'answered' && answers[0].sources.haystack !== 'empty', `recall does not report Haystack as not searched: ${answers[0].sources.haystack}`);
      note = ` Haystack: ${answers[0].sources.haystack}; ${answers[0].reasons.haystack}; the other sources: ${JSON.stringify(answers[0].sources)}`;
    }
    need(calls.some((call) => call.name === 'mcp__haystack__retrieve' && call.result !== undefined && call.result.isError), 'the direct call of the stopped server did not fail');
  }
  console.log(`${record.run.id}: ${faults.length === 0 ? 'as registered' : faults.join('; ')} (${calls.length} calls, ${record.requests} requests, ${Math.round(record.run.durationMs / 1000)} s)${note}`);
  if (faults.length > 0) faulty += 1;
}
process.exitCode = faulty === 0 ? 0 : 1;
