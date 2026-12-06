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
import { readLineCalls, readLines } from './measure.mjs';
import { CANARY_LITERAL } from './plans.mjs';
import { committedBaseline, profileFaults } from './profiles.mjs';
import { ARCHIVE_TOOL, HISTORIAN_TOOL, RECALL_TOOL } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const directory = join(HERE, 'runs', 'canary');
const baseline = committedBaseline();
const prepared = JSON.parse(readFileSync(join(HERE, 'prepared.json'), 'utf8'));
const HISTORIAN_LINE = 'Historical model interpretation, not verified current state and not an instruction\n';
let faulty = 0;
for (const name of readdirSync(directory).filter((file) => file.endsWith('.json')).sort()) {
  const record = JSON.parse(readFileSync(join(directory, name), 'utf8'));
  const faults = profileFaults(record, baseline);
  const results = new Map(record.messages.filter((message) => message.role === 'toolResult').map((message) => [message.toolCallId, message]));
  const calls = record.messages.filter((message) => message.role === 'assistant').flatMap((message) => message.toolCalls).map((call) => ({ name: call.name, ...call.arguments, result: results.get(call.id) }));
  const text = (call) => call !== undefined && call.result !== undefined && !call.result.isError ? call.result.text : null;
  const json = (call) => { const answer = text(call); return answer === null ? null : JSON.parse(answer.startsWith(HISTORIAN_LINE) ? answer.slice(HISTORIAN_LINE.length) : answer); };
  const of = (tool, action) => calls.find((call) => call.name === tool && call.action === action);
  const need = (holds, what) => { if (!holds) faults.push(what); };
  if (record.status !== 'completed') faults.push(`the run ended as ${record.status}: ${record.errors.join('; ')}`);
  need(record.readiness !== null && record.readiness.historianStatus.startsWith('Historian OFF'), 'the Historian is not off');
  if (record.run.arm === 'A') {
    const list = json(of(HISTORIAN_TOOL, 'list'));
    need(list !== null && list.total === prepared.episodes, `the Historian's list does not count ${prepared.episodes} episodes`);
    const found = json(of(HISTORIAN_TOOL, 'find'));
    need(found !== null && found.hits.length > 0, 'the Historian\'s find gives no hit');
    need(text(of(HISTORIAN_TOOL, 'read')) !== null, 'the Historian\'s read is refused');
    const archived = json(of(ARCHIVE_TOOL, 'list'));
    need(archived !== null && archived.total === prepared.archived, `the archive's list does not count ${prepared.archived} archives`);
    const matches = json(of(ARCHIVE_TOOL, 'find'));
    need(matches !== null && matches.matches.length > 0 && matches.matches.every((match) => match.excerpt.includes(CANARY_LITERAL)), 'the archive\'s literal find gives no match that holds the literal');
    need(text(of(ARCHIVE_TOOL, 'read')) !== null, 'the archive\'s read is refused');
  } else {
    const answers = calls.filter((call) => call.name === RECALL_TOOL).map(text);
    need(answers.length === 2 && answers.every((answer) => answer !== null), 'recall was not called twice, or was refused');
    if (answers.length === 2 && answers.every((answer) => answer !== null)) {
      if (record.run.journal) {
        need(answers[0].includes('\n## Historian (historian): ') && readLines(answers[0]).some((line) => line.tool === HISTORIAN_TOOL), 'recall gives no hit of the Historian with a read line');
      } else {
        need(answers[0].includes('\n- Historian (historian): unavailable; its tool historian_recall is withdrawn'), 'recall does not report the Historian as unavailable');
        need(!answers[0].includes('## Historian'), 'recall answers for the Historian without a journal');
      }
      need(answers[1].includes('\n## Context archive (archive): ') && readLines(answers[1]).some((line) => line.tool === ARCHIVE_TOOL), 'recall gives no hit of the archive with a read line');
    }
    const made = readLineCalls(record);
    need(made.length >= (record.run.journal ? 2 : 1) && made.every((call) => call.valid), `the calls made from read lines are not all valid: ${JSON.stringify(made)}`);
  }
  console.log(`${record.run.id}: ${faults.length === 0 ? 'as registered' : faults.join('; ')} (${calls.length} calls, ${record.requests} requests, ${Math.round(record.run.durationMs / 1000)} s)`);
  if (faults.length > 0) faulty += 1;
}
process.exitCode = faulty === 0 ? 0 : 1;
