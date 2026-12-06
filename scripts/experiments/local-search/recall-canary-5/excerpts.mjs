#!/usr/bin/env node
/**
 * The excerpt check: holds what `recall` showed for the probes of the questions of class D and L (the stored runs
 * of the batch `excerpt`, in which a model made those calls and answered nothing) against the gold tokens, with
 * the comparison's scorer. A question passes where every probe of it was called and answered, no answer holds
 * its gold token, and an answer shows a read line of the source that holds it. Reads stored runs; runs nothing.
 *
 *   node excerpts.mjs     (writes excerpt-check.json)
 */
import { existsSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { holdsToken } from '../model-comparison/tokens.mjs';
import { canonical, readLines } from './measure.mjs';
import { candidateQuestions, countedQuestions } from './questions.mjs';
import { DEFERRED_READS, DIRECT_READS } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const answers = new Map();
// A later batch's answer to the same probe replaces an earlier one's: the last fixture is the runs' fixture.
for (const file of ['excerpt', 'excerpt-2', 'excerpt-3'].flatMap((batch) => existsSync(join(HERE, 'runs', batch)) ? readdirSync(join(HERE, 'runs', batch)).filter((name) => name.endsWith('.json')).map((name) => join(HERE, 'runs', batch, name)) : [])) {
  const record = JSON.parse(readFileSync(file, 'utf8'));
  const results = new Map(record.messages.filter((message) => message.role === 'toolResult').map((message) => [message.toolCallId, message]));
  for (const call of record.messages.filter((message) => message.role === 'assistant').flatMap((message) => message.toolCalls)) {
    const result = results.get(call.id);
    if (call.name === 'recall' && result !== undefined && !result.isError) answers.set(canonical(Object.fromEntries(Object.entries(call.arguments).filter(([, value]) => value !== null))), result.text);
  }
}
const tools = { ...DEFERRED_READS, ...DIRECT_READS };
const check = (question) => {
  const texts = question.probes.map((probe) => answers.get(canonical(probe)));
  const missing = texts.filter((text) => text === undefined).length;
  const shown = texts.filter((text) => text !== undefined);
  const holding = shown.filter((text) => holdsToken(text, question.gold)).length;
  const lines = shown.flatMap((text) => readLines(text)).filter((line) => tools[line.tool] === question.source).length;
  return { id: question.id, class: question.class, source: question.source, probes: question.probes.length, missing, answersHoldingTheToken: holding, readLinesOfItsSource: lines, passes: missing === 0 && holding === 0 && lines > 0 };
};
const checked = countedQuestions().filter((question) => question.probes !== undefined).map(check);
const candidates = candidateQuestions().map(check);
for (const entry of checked) console.log(`${entry.passes ? 'passes' : 'FAILS '} ${entry.id} (${entry.source}): ${entry.probes} probes, ${entry.missing} not made, ${entry.answersHoldingTheToken} answers hold the token, ${entry.readLinesOfItsSource} read lines of its source`);
for (const entry of candidates) console.log(`candidate ${entry.passes ? 'passes' : 'FAILS '} ${entry.id} (${entry.source}): ${entry.probes} probes, ${entry.missing} not made, ${entry.answersHoldingTheToken} answers hold the token, ${entry.readLinesOfItsSource} read lines of its source`);
writeFileSync(join(HERE, 'excerpt-check.json'), `${JSON.stringify({ questions: checked, candidates, passes: checked.every((entry) => entry.passes) }, null, 1)}\n`);
process.exitCode = checked.every((entry) => entry.passes) ? 0 : 1;
