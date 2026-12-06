#!/usr/bin/env node
/** Reads the stored canary runs and says whether the session is as registered. Exits with 1 on a fault.   node canary-check.mjs */
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { readLineCalls, recallAnswers } from './measure.mjs';
import { committedBaseline, profileFaults } from './profiles.mjs';
import { BLABBER_TOOL, RECALL_TOOL, hiddenToolNames } from './settings.mjs';

const directory = join(dirname(fileURLToPath(import.meta.url)), 'runs', 'canary');
const baseline = committedBaseline();
let faulty = 0;
for (const name of readdirSync(directory).filter((file) => file.endsWith('.json')).sort()) {
  const record = JSON.parse(readFileSync(join(directory, name), 'utf8'));
  const faults = profileFaults(record, baseline);
  const need = (holds, what) => { if (!holds) faults.push(what); };
  const results = new Map(record.messages.filter((message) => message.role === 'toolResult').map((message) => [message.toolCallId, message]));
  const calls = record.messages.filter((message) => message.role === 'assistant').flatMap((message) => message.toolCalls).map((call) => ({ name: call.name, result: results.get(call.id) }));
  if (record.status !== 'completed') faults.push(`the run ended as ${record.status}: ${record.errors.join('; ')}`);
  const cell = baseline.cells[record.run.subject];
  need(cell.recallDescription.includes('blabber (the messages of the chat rooms') && cell.recallDescription.includes('where a call can be named that reads that record') && cell.recallParameters.includes('manure, blabber'), 'the description of recall in the first request does not name blabber');
  const answers = recallAnswers(record);
  const texts = calls.filter((call) => call.name === RECALL_TOOL && call.result !== undefined).map((call) => call.result.text);
  need(answers.length === 3 && answers.every((answer) => !answer.refused), 'recall was not called three times, or was refused');
  let note = '';
  if (answers.length === 3) {
    need(answers[0].sources.haystack === 'answered' && answers[1].sources.manure === 'answered', 'Haystack or Manure did not answer');
    need(answers[0].sources.blabber === 'unavailable' && answers[2].sources.blabber === 'unavailable', `Blabber is not reported as unavailable: ${answers[0].sources.blabber}, ${answers[2].sources.blabber}`);
    const last = texts[0].trimEnd().split('\n').at(-1);
    need(last.startsWith('- Blabber (blabber): unavailable; '), `the last line of the first answer is not Blabber's: ${last.slice(0, 80)}`);
    note = ` the first answer's sources: ${JSON.stringify(answers[0].sources)}; its last line: ${last}`;
  }
  const made = readLineCalls(record);
  need(['mcp__haystack__get', 'mcp__manure__get_artifact'].every((tool) => made.some((call) => call.tool === tool && call.valid)) && made.every((call) => call.valid), `the calls made from read lines are not valid: ${JSON.stringify(made)}`);
  const searched = calls.filter((call) => call.name === 'tool_search' && call.result !== undefined).map((call) => call.result.text).join('\n');
  need(![...hiddenToolNames(), BLABBER_TOOL].some((hidden) => searched.includes(`- ${hidden}:`)), 'tool_search loaded a hidden tool');
  console.log(`${record.run.id}: ${faults.length === 0 ? 'as registered' : faults.join('; ')} (${calls.length} calls, ${record.requests} requests)${note}`);
  if (faults.length > 0) faulty += 1;
}
process.exitCode = faulty === 0 ? 0 : 1;
