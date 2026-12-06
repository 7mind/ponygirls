#!/usr/bin/env node
/**
 * Prints stored runs for reading: the calls with their arguments, the head of each answer of a tool, the final
 * reply and what the measures say of the run (the first canary's show-run.mjs with this canary's measures).
 *
 *   node show-run.mjs [--full] RECORD.json...
 */
import { readFileSync } from 'node:fs';
import { outcome, patternCategory, readLineCalls, recallAnswers } from './measure.mjs';
import { committedQuestions } from './questions.mjs';

const files = process.argv.slice(2).filter((argument) => argument !== '--full');
const HEAD_UNITS = process.argv.includes('--full') ? 12_000 : 260;
const questions = new Map(committedQuestions().map((question) => [question.id, question]));
for (const file of files) {
  const record = JSON.parse(readFileSync(file, 'utf8'));
  const question = questions.get(record.run.question);
  const scored = question === undefined ? null : outcome(record, question);
  console.log(`=== ${record.run.id} ${record.status} ${record.requests} requests ${Math.round(record.run.durationMs / 1000)} s${question === undefined ? '' : ` | class ${question.class} | gold ${question.gold} | ${scored.primary}${question.class === 'F' ? ` | pattern: ${patternCategory(record.answer)}` : ''}`}`);
  if (question !== undefined) console.log(`Q: ${question.question}`);
  const results = new Map(record.messages.filter((message) => message.role === 'toolResult').map((message) => [message.toolCallId, message]));
  for (const message of record.messages) {
    if (message.role !== 'assistant') continue;
    for (const call of message.toolCalls) {
      const result = results.get(call.id);
      const head = result === undefined ? 'no result' : `${result.isError ? 'REFUSED ' : ''}${result.text.slice(0, HEAD_UNITS).replace(/\n/gu, ' / ')}`;
      console.log(`  ${call.name} ${JSON.stringify(call.arguments)}\n      -> ${head}`);
    }
  }
  const made = readLineCalls(record);
  if (made.length > 0) console.log(`  from read lines: ${made.map((call) => `${call.tool} ${call.arguments}${call.returned ? '' : ' not returned'}`).join('; ')}`);
  const answers = recallAnswers(record);
  if (answers.length > 0) console.log(`  recall: ${answers.map((answer) => answer.refused ? 'refused' : `${answer.chars} chars ${Object.entries(answer.sources).map(([source, status]) => `${source}=${status}`).join(',')}`).join(' | ')}`);
  if (record.errors.length > 0) console.log(`  errors: ${record.errors.join('; ')}`);
  console.log(`  reply: ${record.answer === null ? null : record.answer.replace(/\n/gu, ' / ').slice(0, 1200)}\n`);
}
