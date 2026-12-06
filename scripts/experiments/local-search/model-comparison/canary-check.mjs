#!/usr/bin/env node
/**
 * Reads the stored canary runs and says, from the recorded calls and answers of the tool and from the first
 * request of each run, whether the subject had the tool the protocol registers. Exits with 1 on a fault.
 *
 *   node canary-check.mjs
 */
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { CANARY_LITERAL } from './plans.mjs';
import { committedBaseline, profileFaults } from './profiles.mjs';

const directory = join(dirname(fileURLToPath(import.meta.url)), 'runs', 'canary');
const baseline = committedBaseline();
const prepared = JSON.parse(readFileSync(join(directory, '..', '..', 'prepared.json'), 'utf8'));
let faulty = 0;
for (const name of readdirSync(directory).filter((file) => file.endsWith('.json')).sort()) {
  const record = JSON.parse(readFileSync(join(directory, name), 'utf8'));
  const faults = profileFaults(record, baseline);
  const results = new Map(record.messages.filter((message) => message.role === 'toolResult').map((message) => [message.toolCallId, message]));
  const calls = record.messages.filter((message) => message.role === 'assistant').flatMap((message) => message.toolCalls).map((call) => ({ ...call.arguments, result: results.get(call.id) }));
  const answered = (call) => call !== undefined && call.result !== undefined && !call.result.isError ? JSON.parse(call.result.text) : null;
  const of = (action, mode) => calls.find((call) => call.action === action && (mode === undefined ? call.mode === undefined || call.mode === null || call.mode === 'literal' : call.mode === mode));
  const need = (holds, what) => { if (!holds) faults.push(what); };
  if (record.status !== 'completed') faults.push(`the run ended as ${record.status}: ${record.errors.join('; ')}`);
  const list = answered(of('list'));
  need(list !== null && list.total === prepared.archived, `list does not count ${prepared.archived} archives`);
  const literal = answered(calls.find((call) => call.action === 'find' && call.query === CANARY_LITERAL));
  need(literal !== null && literal.matches.length > 0 && literal.matches.every((match) => match.excerpt.includes(CANARY_LITERAL)), 'the literal find gives no match that holds the literal');
  const words = answered(of('find', 'words'));
  need(words !== null && words.unindexed === 0 && words.hits.length > 0, 'the word find is partial or empty');
  const hybridCall = of('find', 'hybrid');
  if (record.run.arm === 'B') {
    const hybrid = answered(hybridCall);
    need(hybrid !== null && hybrid.pending === 0 && hybrid.unindexed === 0 && hybrid.hits.length > 0, 'the hybrid find is refused, partial or empty');
  } else need(hybridCall !== undefined && hybridCall.result !== undefined && hybridCall.result.isError && hybridCall.result.text.includes('literal, words') && !hybridCall.result.text.includes('hybrid'), 'the hybrid find of arm A is not refused as an unknown mode');
  const read = answered(of('read'));
  need(read !== null && literal !== null && literal.matches.length > 0 && JSON.parse(`"${read.payload}"`) === literal.matches[0].excerpt, 'the read does not return the excerpt of the first match');
  console.log(`${record.run.id}: ${faults.length === 0 ? 'as registered' : faults.join('; ')} (${calls.length} calls, ${record.requests} requests, ${Math.round(record.run.durationMs / 1000)} s; ready after ${record.readiness === null ? '?' : record.readiness.boundaries} boundaries)`);
  if (faults.length > 0) faulty += 1;
}
process.exitCode = faulty === 0 ? 0 : 1;
