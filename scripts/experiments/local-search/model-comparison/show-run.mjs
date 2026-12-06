#!/usr/bin/env node
/**
 * Prints stored runs for reading: the calls with their arguments, the head of each answer of the tool, the final
 * reply and the scorer's outcome.
 *
 *   node show-run.mjs RECORD.json...
 */
import { readFileSync } from 'node:fs';
import { committedQuestions } from './questions.mjs';
import { outcomeOf } from './score.mjs';

const RESULT_HEAD_UNITS = 300;
const questions = new Map(committedQuestions().map((question) => [question.id, question]));
for (const file of process.argv.slice(2)) {
  const record = JSON.parse(readFileSync(file, 'utf8'));
  const question = questions.get(record.run.question);
  const outcome = question === undefined ? null : outcomeOf(record, question);
  console.log(`=== ${record.run.id} ${record.status} ${record.requests} requests ${Math.round(record.run.durationMs / 1000)} s${question === undefined ? '' : ` | class ${question.class} ${question.split} | gold ${question.gold} | ${outcome.primary}${outcome.broad === outcome.primary ? '' : ` (broad ${outcome.broad})`}`}`);
  if (question !== undefined) console.log(`Q: ${question.question}`);
  const results = new Map(record.messages.filter((message) => message.role === 'toolResult').map((message) => [message.toolCallId, message]));
  for (const message of record.messages) {
    if (message.role !== 'assistant') continue;
    for (const call of message.toolCalls) {
      const result = results.get(call.id);
      const { action, ...rest } = call.arguments;
      const head = result === undefined ? 'no result' : `${result.isError ? 'REFUSED ' : ''}${result.text.replace(/^\{"warning":"[^"]*",/u, '{').slice(0, RESULT_HEAD_UNITS)}`;
      console.log(`  ${action} ${JSON.stringify(rest)}\n      -> ${head}`);
    }
  }
  if (record.errors.length > 0) console.log(`  errors: ${record.errors.join('; ')}`);
  console.log(`  reply: ${record.answer === null ? null : record.answer.replace(/\n/gu, ' / ').slice(0, 600)}\n`);
}
