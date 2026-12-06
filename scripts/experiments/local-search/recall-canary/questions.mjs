/** The questions of the canary as committed, and the mechanical check that each gold token is in exactly one place, or in none. */
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { readJson } from '../semantic-check/corpus.mjs';
import { holdsToken } from '../model-comparison/tokens.mjs';
import { CLASSES, MIN_GOLD_UNITS, QUESTIONS_A_CLASS } from './settings.mjs';

export const QUESTIONS_FILE = join(dirname(fileURLToPath(import.meta.url)), 'questions.json');
const COMPARISON = { questions: join(dirname(fileURLToPath(import.meta.url)), '..', 'model-comparison', 'questions.json'), targets: join(dirname(fileURLToPath(import.meta.url)), '..', 'model-comparison', 'targets.json') };

export const committedQuestions = () => readJson(QUESTIONS_FILE).questions;

/**
 * The faults of the committed questions; an empty list means: every class has its number of questions; a question
 * is one sentence and does not hold its gold token; the token of a question of class H is held by the one episode
 * that its `source` names and by no document of the archive; that of class A by the one archived document of the
 * comparison's question that its `source` names, and by no episode; that of class N by no place; and a question
 * of class U is a question of class H word for word, whose token no document of the archive holds (its session
 * has no journal).
 */
export function questionFaults(places) {
  const questions = committedQuestions();
  const faults = [];
  const targets = new Map(readJson(COMPARISON.targets).map((target) => [target.id, target]));
  const compared = new Map(readJson(COMPARISON.questions).questions.map((question) => [question.target, question]));
  for (const klass of CLASSES) {
    const have = questions.filter((question) => question.class === klass).length;
    if (have !== QUESTIONS_A_CLASS[klass]) faults.push(`class ${klass}: ${have} questions, ${QUESTIONS_A_CLASS[klass]} wanted`);
  }
  if (new Set(questions.map(({ id }) => id)).size !== questions.length) faults.push('an id is used twice');
  for (const { id, class: klass, question, gold, source } of questions) {
    if (question.trim() !== question || question.indexOf('?') !== question.length - 1) faults.push(`${id}: the question does not end with its one question mark`);
    if (gold.length < MIN_GOLD_UNITS) faults.push(`${id}: the gold token is shorter than ${MIN_GOLD_UNITS} units`);
    if (holdsToken(question, gold)) faults.push(`${id}: the question holds its gold token`);
    const held = places.holding(gold);
    const expect = (archive, journal) => {
      if (JSON.stringify(held.archive) !== JSON.stringify(archive) || JSON.stringify(held.journal) !== JSON.stringify(journal)) {
        faults.push(`${id}: the gold token is held by the documents [${held.archive}] and the episodes [${held.journal}]; expected [${archive}] and [${journal}]`);
      }
    };
    if (klass === 'H') expect([], [source.journal]);
    else if (klass === 'A') {
      const original = compared.get(source.archive);
      if (original === undefined || original.question !== question || original.gold !== gold) faults.push(`${id}: is not the comparison's question ${source.archive}`);
      else expect([targets.get(source.archive).key], []);
    } else if (klass === 'N') expect([], []);
    else {
      const twin = questions.find((other) => other.class === 'H' && other.question === question && other.gold === gold);
      if (twin === undefined) faults.push(`${id}: is no question of class H`);
      if (held.archive.length > 0) faults.push(`${id}: the gold token is held by the documents [${held.archive}]`);
    }
  }
  return faults;
}
