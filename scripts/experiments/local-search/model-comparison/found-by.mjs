#!/usr/bin/env node
/**
 * For reading, no part of a coding: by which kind of call a run came to its gold token. Prints, for each subject,
 * history, class and arm, how many runs first saw the token in the answer of a literal find, a word find, a hybrid
 * find or a list (a read counts for the call that first named the entry it read; `read` is a read of an entry that
 * no earlier answer named, as the stubs of history V allow), and how many never saw it.
 *
 *   node found-by.mjs BATCH
 */
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { committedQuestions } from './questions.mjs';
import { holdsToken } from './tokens.mjs';

const [batch] = process.argv.slice(2);
if (batch === undefined) throw new Error('usage: node found-by.mjs BATCH');
const directory = join(dirname(fileURLToPath(import.meta.url)), 'runs', batch);
const questions = new Map(committedQuestions().map((question) => [question.id, question]));
const WAYS = ['literal', 'words', 'hybrid', 'read', 'list', 'never'];
const cells = new Map();
for (const name of readdirSync(directory).filter((file) => file.endsWith('.json')).sort()) {
  const record = JSON.parse(readFileSync(join(directory, name), 'utf8'));
  const question = questions.get(record.run.question);
  if (question === undefined || question.class === 'N' || !record.run.id.endsWith('-1')) continue;
  const results = new Map(record.messages.filter((message) => message.role === 'toolResult').map((message) => [message.toolCallId, message]));
  // The call whose answer first held the token; where that call is a read, the earlier call whose answer first
  // named the entry that was read stands for it: a find shows an excerpt, and the token is often seen in the read.
  const calls = record.messages.filter((message) => message.role === 'assistant').flatMap((message) => message.toolCalls);
  const kindOf = ({ action, mode }) => action === 'find' ? (mode === undefined || mode === null ? 'literal' : mode) : action;
  const answered = (call) => { const result = results.get(call.id); return result === undefined || result.isError ? null : result.text; };
  let way = 'never';
  for (const [at, call] of calls.entries()) {
    const text = answered(call);
    if (text === null || !holdsToken(text.replaceAll('\\n', ' ').replaceAll('\\"', '"'), question.gold)) continue;
    way = kindOf(call.arguments);
    if (call.arguments.action === 'read') {
      const lead = calls.slice(0, at).find((earlier) => { const shown = answered(earlier); return earlier.arguments.action !== 'read' && shown !== null && shown.includes(`"entryId":"${call.arguments.entryId}"`); });
      way = lead === undefined ? 'read' : kindOf(lead.arguments);
    }
    break;
  }
  const key = `${record.run.subject} ${record.run.history} ${question.class} ${record.run.arm}`;
  if (!cells.has(key)) cells.set(key, Object.fromEntries(WAYS.map((name) => [name, 0])));
  const cell = cells.get(key);
  cell[WAYS.includes(way) ? way : 'never'] += 1;
}
console.log(`| Subject, history, class, arm | ${WAYS.join(' | ')} |\n|---|${WAYS.map(() => '---:').join('|')}|`);
for (const [key, cell] of [...cells].sort(([left], [right]) => left.localeCompare(right))) console.log(`| ${key} | ${WAYS.map((name) => cell[name]).join(' | ')} |`);
