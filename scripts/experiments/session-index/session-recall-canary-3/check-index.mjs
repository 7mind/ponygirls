#!/usr/bin/env node
/**
 * The checks of the classes P and Q against a prepared index, with the bundle's own question code (`ask`), as a
 * search of the tool makes it; asks no model.
 *
 * - **P**: a search by words, over every project, with the whole question and with each of its words that carries
 *   meaning, finds the session that holds the answer among no first ten.
 * - **Q**: a search by words with the quoted passage finds its session first, and at least three of the quote's
 *   words of five letters or more are each held by three sessions or more (so a shorter query has several hits).
 *
 *   node check-index.mjs --extensions BUNDLE --prepared PREPARED_DIRECTORY     (writes index-check.json)
 */
import { writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { namedArguments } from '../../local-search/semantic-check/arguments.mjs';
import { EXTENSION, INDEXED, INDEX_ROOT } from '../session-recall-canary/settings.mjs';
import { OWN_PROJECT, SESSIONS, sessionId } from './fixture.mjs';
import { countedQuestions, queryWords, words } from './questions.mjs';

const options = namedArguments(process.argv.slice(2), ['extensions', 'prepared'], 'usage: node check-index.mjs --extensions BUNDLE --prepared DIRECTORY');
const { ask, QUESTION_THREAD, WALL_CLOCK } = await import(join(options.extensions, EXTENSION, 'src', 'asking.ts'));
const idOf = (short) => sessionId(SESSIONS.find((session) => session.id === short));
async function firstTen(query) {
  const outcome = await ask({ root: join(options.prepared, 'agent', INDEX_ROOT), question: { kind: 'find', query, mode: 'words', filter: { project: null, session: null, after: null, before: null }, limit: 10, offset: 0, view: null, ownFile: null, setting: INDEXED },
    projectOf: join(options.prepared, OWN_PROJECT), bound: 4_000, thread: QUESTION_THREAD, signal: new AbortController().signal, clock: WALL_CLOCK });
  if (outcome.kind !== 'answered' || outcome.answer.kind !== 'found') throw new Error(`the index did not answer ${JSON.stringify(query)}: ${JSON.stringify(outcome).slice(0, 300)}`);
  return { sessions: outcome.answer.sessions, hits: outcome.answer.hits.map((hit) => hit.session.session) };
}
const checked = [];
for (const question of countedQuestions()) {
  const own = idOf(question.session ?? 't01');
  if (question.class === 'P') {
    const queries = [question.question.replace(/[?"']/gu, ' '), ...words(question.question)];
    const found = [];
    for (const query of queries) { const { hits } = await firstTen(query); if (hits.includes(own)) found.push(query); }
    checked.push({ id: question.id, class: 'P', queries: queries.length, findingItsSession: found, passes: found.length === 0 });
  } else if (question.class === 'Q') {
    const whole = await firstTen(question.quote);
    const shared = [];
    for (const word of new Set(queryWords(question.quote).filter((each) => each.length >= 5))) { const { sessions } = await firstTen(word); if (sessions >= 3) shared.push(`${word} ${sessions}`); }
    checked.push({ id: question.id, class: 'Q', byTheQuote: { sessions: whole.sessions, itsSessionAt: whole.hits.indexOf(own) + 1 }, wordsOfThreeSessionsOrMore: shared, passes: whole.hits[0] === own && shared.length >= 3 });
  }
}
for (const entry of checked) console.log(`${entry.passes ? 'passes' : 'FAILS '} ${entry.id}: ${entry.class === 'P' ? `${entry.queries} searches by words, ${entry.findingItsSession.length} find its session${entry.findingItsSession.length === 0 ? '' : `: ${entry.findingItsSession}`}` : `the quote finds ${entry.byTheQuote.sessions} session(s), its own at ${entry.byTheQuote.itsSessionAt}; words of the quote that three sessions or more hold: ${entry.wordsOfThreeSessionsOrMore.join(', ')}`}`);
writeFileSync(join(dirname(fileURLToPath(import.meta.url)), 'index-check.json'), `${JSON.stringify({ questions: checked, passes: checked.every((entry) => entry.passes) }, null, 1)}\n`);
process.exitCode = checked.every((entry) => entry.passes) ? 0 : 1;
