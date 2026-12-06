/** The questions of the follow-up: its twelve of class F as committed here, and the second canary's of classes N and Y for the regression; with the check of the gold tokens. */
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { readJson } from '../semantic-check/corpus.mjs';
import { holdsNormalised, holdsToken, normalised } from '../model-comparison/tokens.mjs';
import { committedQuestions as secondQuestions } from '../recall-canary-2/questions.mjs';
import { servicePlaces } from './content.mjs';
import { F_QUESTIONS, REGRESSION_CLASSES } from './settings.mjs';

export const QUESTIONS_FILE = join(dirname(fileURLToPath(import.meta.url)), 'questions.json');
export const failedQuestions = () => readJson(QUESTIONS_FILE).questions;
/** The second canary's questions of classes N and Y, unchanged. */
export const regressionQuestions = () => secondQuestions().filter((question) => REGRESSION_CLASSES.includes(question.class));
export const allQuestions = () => [...failedQuestions(), ...regressionQuestions()];

/**
 * The faults of the committed questions; an empty list means: there are twelve, each of class F, each ends with its
 * one question mark and does not hold its gold token; each token is held by the one Haystack record its `source`
 * names and by no other place of the five sources; the questions that are the second canary's are its questions
 * word for word; and the tokens of the second canary's classes N and Y are held as there with the added records
 * (by no place; by its one record).
 */
export function questionFaults(places) {
  const questions = failedQuestions();
  const second = secondQuestions();
  const services = servicePlaces();
  const faults = [];
  const heldBy = (gold) => {
    const local = places.holding(gold);
    const wanted = normalised(gold);
    return { archive: local.archive, journal: local.journal, ...Object.fromEntries(['haystack', 'chronicle', 'manure'].map((service) => [service, services[service].filter(({ text }) => holdsNormalised(normalised(text), wanted)).map(({ id }) => id)])) };
  };
  const nowhere = { archive: [], journal: [], haystack: [], chronicle: [], manure: [] };
  if (questions.length !== F_QUESTIONS) faults.push(`${questions.length} questions, ${F_QUESTIONS} wanted`);
  if (new Set(questions.map(({ id }) => id)).size !== questions.length || new Set(questions.map(({ gold }) => gold)).size !== questions.length) faults.push('an id or a gold token is used twice');
  for (const { id, class: klass, question, gold, source, note } of questions) {
    if (klass !== 'F') faults.push(`${id}: not of class F`);
    if (question.trim() !== question || question.indexOf('?') !== question.length - 1) faults.push(`${id}: the question does not end with its one question mark`);
    if (holdsToken(question, gold)) faults.push(`${id}: the question holds its gold token`);
    const expected = { ...nowhere, haystack: [source.haystack] };
    if (JSON.stringify(heldBy(gold)) !== JSON.stringify(expected)) faults.push(`${id}: the gold token is held by ${JSON.stringify(heldBy(gold))}; expected ${JSON.stringify(expected)}`);
    const named = /^(f\d|y\d) of the second canary$/u.exec(note);
    if (named !== null && !second.some((other) => other.id === named[1] && other.question === question && other.gold === gold)) faults.push(`${id}: is not the second canary's ${named[1]}`);
  }
  for (const { id, class: klass, gold, source } of regressionQuestions()) {
    const expected = klass === 'N' ? nowhere : { ...nowhere, haystack: [source.haystack] };
    if (JSON.stringify(heldBy(gold)) !== JSON.stringify(expected)) faults.push(`${id} (regression): the gold token is held by ${JSON.stringify(heldBy(gold))}`);
  }
  return faults;
}
