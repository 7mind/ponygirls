#!/usr/bin/env node
/**
 * Reads the stored canary runs of a step and says, from the recorded calls and answers of the tools and from the
 * first request of each run, whether the cell is as registered. Exits with 1 on a fault.
 *
 *   node canary-check.mjs canary-1|canary-2
 */
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { readLineCalls, recallAnswers } from './measure.mjs';
import { committedBaseline, profileFaults } from './profiles.mjs';
import { RECALL_TOOL, hiddenToolNames } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const directory = join(HERE, 'runs', process.argv[2]);
const baseline = committedBaseline();
const UNSEARCHED_HEADING = 'Could not be searched, so nothing is known of what they hold:';
const NEW_SENTENCE = 'A source that failed or timed out is named first, before the groups; the others without hits are listed after the groups, each with its status.';
let faulty = 0;
for (const name of readdirSync(directory).filter((file) => file.endsWith('.json')).sort()) {
  const record = JSON.parse(readFileSync(join(directory, name), 'utf8'));
  const { condition, haystack } = record.run;
  const faults = profileFaults(record, baseline);
  const results = new Map(record.messages.filter((message) => message.role === 'toolResult').map((message) => [message.toolCallId, message]));
  const calls = record.messages.filter((message) => message.role === 'assistant').flatMap((message) => message.toolCalls).map((call) => ({ name: call.name, args: call.arguments, result: results.get(call.id) }));
  const answered = (tool) => calls.some((call) => call.name === tool && call.result !== undefined && !call.result.isError);
  const failed = (tool) => calls.some((call) => call.name === tool && call.result !== undefined && call.result.isError);
  const need = (holds, what) => { if (!holds) faults.push(what); };
  if (record.status !== 'completed') faults.push(`the run ended as ${record.status}: ${record.errors.join('; ')}`);
  need(record.readiness !== null && record.readiness.historianStatus.startsWith('Historian OFF'), 'the Historian is not off');
  // No answer of tool_search loads a hidden tool, and none is called with success.
  const searched = calls.filter((call) => call.name === 'tool_search' && call.result !== undefined).map((call) => call.result.text).join('\n');
  need(calls.some((call) => call.name === 'tool_search'), 'tool_search was not called');
  need(hiddenToolNames().every((hidden) => !searched.includes(`${hidden}:`) && !answered(hidden)), 'a hidden tool was loaded or answered');
  const answers = recallAnswers(record);
  const texts = calls.filter((call) => call.name === RECALL_TOOL && call.result !== undefined).map((call) => call.result.text);
  const description = baseline.cells[`${record.run.subject}/${condition}/${haystack === 'absent' ? 'absent' : 'present'}`]?.recallDescription;
  let note = '';
  if (condition === 'A') need(answers.length === 0 && description === null, 'a session of condition A has recall');
  else {
    need(typeof description === 'string' && description.includes(NEW_SENTENCE) === (condition === 'B2'), `the description of recall in the first request is not the one of ${condition}`);
    need(answers.length >= 1 && !answers[0].refused, 'recall was not called, or was refused');
  }
  if (haystack === 'up') {
    need(answers.length >= 2 && answers[0].sources.haystack === 'answered' && answers[1].sources.manure === 'answered', `Haystack or Manure did not answer: ${JSON.stringify(answers.map((answer) => answer.sources))}`);
    need(texts.every((text) => !text.includes(UNSEARCHED_HEADING)), 'a healthy answer has the heading of the sources that could not be searched');
    const made = readLineCalls(record);
    need(['mcp__haystack__get', 'mcp__manure__get_artifact'].every((tool) => made.some((call) => call.tool === tool && call.valid)) && made.every((call) => call.valid), `the calls made from read lines are not valid: ${JSON.stringify(made)}`);
    note = ` statuses ${JSON.stringify(answers.map((answer) => answer.sources))}`;
  } else if (haystack === 'held') {
    need(failed('mcp__haystack__retrieve'), 'the direct call of the stopped server did not fail');
    need(answered('mcp__chronicle__search_sessions'), 'Chronicle did not answer');
    if (condition !== 'A' && answers.length >= 1) {
      need(answers[0].sources.haystack === 'failed', `recall does not report Haystack as failed: ${answers[0].sources.haystack}`);
      const lines = texts[0].split('\n');
      const early = lines[2] === UNSEARCHED_HEADING && lines[3].startsWith('- Haystack (haystack): failed; ');
      need(early === (condition === 'B2'), `the failed source is ${early ? '' : 'not '}named first, under ${condition}`);
      note = ` Haystack: ${answers[0].sources.haystack}; ${answers[0].reasons.haystack}; named first: ${early}; the other sources: ${JSON.stringify(answers[0].sources)}`;
    }
  } else {
    need(!calls.some((call) => call.name.startsWith('mcp__haystack__') && call.result !== undefined && !call.result.isError), 'a Haystack tool answered though the server never ran in this session');
    need(!record.readiness.registered.some((tool) => tool.startsWith('mcp__haystack__')), 'a Haystack tool is registered');
    if (condition !== 'A' && answers.length >= 1) {
      need(answers[0].sources.haystack === 'not installed', `recall does not report Haystack as not installed: ${answers[0].sources.haystack}`);
      note = ` Haystack: ${answers[0].sources.haystack}; ${answers[0].reasons.haystack}; the unsearched heading: ${texts[0].includes(UNSEARCHED_HEADING)}`;
    }
  }
  console.log(`${record.run.id}: ${faults.length === 0 ? 'as registered' : faults.join('; ')} (${calls.length} calls, ${record.requests} requests, ${Math.round(record.run.durationMs / 1000)} s)${note}`);
  if (faults.length > 0) faulty += 1;
}
process.exitCode = faulty === 0 ? 0 : 1;
