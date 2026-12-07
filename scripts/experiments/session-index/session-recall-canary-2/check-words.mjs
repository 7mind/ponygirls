#!/usr/bin/env node
/**
 * Checks the words of the questions against the prepared index with the tool's own question code of both arms, no
 * model: each word is held by exactly its number of sessions of the own project, and neither arm says that an
 * asking session is among them where none asks. Writes prepared.json here. The fixture is the first canary's,
 * prepared by its prepare.mjs.
 *
 *   node check-words.mjs --extensions-a BUNDLE --extensions-b BUNDLE --prepared PREPARED_DIRECTORY
 */
import { readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { namedArguments } from '../../local-search/semantic-check/arguments.mjs';
import { OWN_PROJECT } from '../session-recall-canary/fixture.mjs';
import { sessionsMentioning } from '../session-recall-canary/questions.mjs';
import { questionFaults } from './plans.mjs';
import { EXTENSION, INDEXED, INDEX_ROOT, PILOT_WORD, WORDS } from './settings.mjs';

const options = namedArguments(process.argv.slice(2), ['extensions-a', 'extensions-b', 'prepared'], 'usage: node check-words.mjs --extensions-a BUNDLE --extensions-b BUNDLE --prepared PREPARED_DIRECTORY');
const faults = questionFaults();
const first = JSON.parse(readFileSync(join(options.prepared, 'prepared.json'), 'utf8'));
const counts = {};
for (const arm of ['a', 'b']) {
  const { ask, QUESTION_THREAD, WALL_CLOCK } = await import(join(options[`extensions-${arm}`], EXTENSION, 'src', 'asking.ts'));
  for (const { word, n } of [...WORDS, PILOT_WORD]) {
    const outcome = await ask({ root: join(options.prepared, 'agent', INDEX_ROOT), question: { kind: 'find', query: word, mode: 'words', filter: { project: null, session: null, after: null, before: null }, limit: 20, offset: 0, view: null, ownFile: null, setting: INDEXED },
      projectOf: join(options.prepared, OWN_PROJECT), bound: 4_000, thread: QUESTION_THREAD, signal: new AbortController().signal, clock: WALL_CLOCK });
    const answer = outcome.kind === 'answered' && outcome.answer.kind === 'found' ? outcome.answer : null;
    counts[`${arm.toUpperCase()} ${word}`] = answer === null ? null : answer.sessions;
    if (answer === null || !answer.exact || answer.sessions !== n || answer.ownAmong === true) faults.push(`arm ${arm.toUpperCase()}: the tool counts ${answer === null ? 'nothing' : answer.sessions} sessions for ${word}; ${n} expected`);
    if (sessionsMentioning(word).length !== n) faults.push(`${word}: the fixture's own scan counts ${sessionsMentioning(word).length} sessions; ${n} expected`);
  }
}
for (const fault of faults) console.log(fault);
const prepared = { checkedAt: new Date().toISOString(), contentSha256: first.contentSha256, catalogue: first.catalogue, counts, faults };
writeFileSync(join(dirname(fileURLToPath(import.meta.url)), 'prepared.json'), `${JSON.stringify(prepared, null, 1)}\n`);
console.log(JSON.stringify(prepared));
process.exitCode = faults.length === 0 ? 0 : 1;
