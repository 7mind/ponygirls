/** The questions of the second canary as committed, and the mechanical check that each gold token is in exactly one place of the five sources, or in none. */
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { readJson } from '../semantic-check/corpus.mjs';
import { holdsNormalised, holdsToken, normalised } from '../model-comparison/tokens.mjs';
import { committedQuestions as firstQuestions } from '../recall-canary/questions.mjs';
import { servicePlaces } from './content.mjs';
import { CLASSES, QUESTIONS_A_CLASS } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
export const QUESTIONS_FILE = join(HERE, 'questions.json');
const COMPARISON_TARGETS = join(HERE, '..', 'model-comparison', 'targets.json');
const MIN_GOLD_UNITS = 3;
/** The sources of the three services, by the member of a question's `source` that names one. */
const SERVICES = ['haystack', 'chronicle', 'manure'];

export const committedQuestions = () => readJson(QUESTIONS_FILE).questions;

/**
 * The faults of the committed questions; an empty list means: every class has its number of questions; a question
 * ends with its one question mark and does not hold its gold token; the token of a question of class Y, C or M is
 * held by the one record, session or artifact that its `source` names and by nothing else of the five sources;
 * a question of class H or A is a question of the first canary with its token and its place, and no text of the
 * three services holds the token; the token of class N is held by no place; and a question of class F is a
 * question of class Y word for word. `places` are the first canary's (the archive's documents and the journal).
 */
export function questionFaults(places) {
  const questions = committedQuestions();
  const first = firstQuestions();
  const targets = new Map(readJson(COMPARISON_TARGETS).map((target) => [target.id, target]));
  const services = servicePlaces();
  const faults = [];
  for (const klass of CLASSES) {
    const have = questions.filter((question) => question.class === klass).length;
    if (have !== QUESTIONS_A_CLASS[klass]) faults.push(`class ${klass}: ${have} questions, ${QUESTIONS_A_CLASS[klass]} wanted`);
  }
  if (new Set(questions.map(({ id }) => id)).size !== questions.length) faults.push('an id is used twice');
  for (const { id, class: klass, question, gold, source } of questions) {
    if (question.trim() !== question || question.indexOf('?') !== question.length - 1) faults.push(`${id}: the question does not end with its one question mark`);
    if (gold.length < MIN_GOLD_UNITS) faults.push(`${id}: the gold token is shorter than ${MIN_GOLD_UNITS} units`);
    if (holdsToken(question, gold)) faults.push(`${id}: the question holds its gold token`);
    const local = places.holding(gold);
    const wanted = normalised(gold);
    const held = { archive: local.archive, journal: local.journal, ...Object.fromEntries(SERVICES.map((service) => [service, services[service].filter(({ text }) => holdsNormalised(normalised(text), wanted)).map(({ id: place }) => place)])) };
    const expected = { archive: [], journal: [], haystack: [], chronicle: [], manure: [] };
    if (klass === 'Y' || klass === 'C' || klass === 'M') {
      const [service] = Object.keys(source);
      expected[service] = [source[service]];
    } else if (klass === 'H' || klass === 'A') {
      const original = first.find((other) => other.class === klass && other.question === question && other.gold === gold && JSON.stringify(other.source) === JSON.stringify(source));
      if (original === undefined) faults.push(`${id}: is no question of class ${klass} of the first canary`);
      if (klass === 'H') expected.journal = [source.journal]; else expected.archive = [targets.get(source.archive).key];
    } else if (klass === 'F') {
      const twin = questions.find((other) => other.class === 'Y' && other.question === question && other.gold === gold);
      if (twin === undefined) faults.push(`${id}: is no question of class Y`);
      else expected.haystack = [twin.source.haystack];
    }
    if (JSON.stringify(held) !== JSON.stringify(expected)) faults.push(`${id}: the gold token is held by ${JSON.stringify(held)}; expected ${JSON.stringify(expected)}`);
  }
  return faults;
}
