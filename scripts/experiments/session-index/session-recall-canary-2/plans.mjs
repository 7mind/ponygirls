/** The questions as committed, and the batches of runs. */
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { Random, seedFor } from '../../local-search/semantic-check/random.mjs';
import { ARMS, FORMS, PILOT_WORD, SEED, SUBJECTS, WORDS, questionOf } from './settings.mjs';

const FILE = join(dirname(fileURLToPath(import.meta.url)), 'questions.json');
const committed = () => JSON.parse(readFileSync(FILE, 'utf8'));
export const countedQuestions = () => committed().questions;
export const pilotQuestions = () => committed().pilot;
export const allQuestions = () => [...countedQuestions(), ...pilotQuestions()];

/** The faults of the committed questions against the constants: each word in both forms with its number and the form's fixed text. */
export function questionFaults() {
  const faults = [];
  const questions = countedQuestions();
  if (questions.length !== WORDS.length * FORMS.length) faults.push(`${questions.length} questions`);
  for (const { word, n } of WORDS) for (const form of FORMS) {
    const found = questions.find((question) => question.id === `${word}-${form}`);
    if (found === undefined || found.word !== word || found.n !== n || found.form !== form || found.question !== questionOf(word, form)) faults.push(`${word}-${form} is not as the constants say`);
  }
  const [pilot] = pilotQuestions();
  if (pilot.word !== PILOT_WORD.word || pilot.n !== PILOT_WORD.n || pilot.question !== questionOf(pilot.word, pilot.form)) faults.push('the pilot\'s question is not as the constants say');
  return faults;
}

/**
 * The runs of a batch in an order drawn by the seed: `pilot` (the pilot's question, each arm and subject: 4) or
 * `counted` (every question, each arm and subject: 32). `attempt` 0 is the run itself; 1 and 2 are its repeats, for
 * a run whose precondition was absent.
 */
export function planOf(batch, attempt = 0) {
  const questions = batch === 'pilot' ? pilotQuestions() : batch === 'counted' ? countedQuestions() : null;
  if (questions === null) throw new Error(`no batch ${batch}`);
  const runs = SUBJECTS.flatMap((subject) => Object.keys(ARMS).flatMap((arm) => questions.map((question) => ({ subject: subject.id, arm, word: question.word, n: question.n, question: question.id, prompt: question.question,
    base: `${batch}-${subject.id}-${arm}-${question.id}`, id: `${batch}-${subject.id}-${arm}-${question.id}${attempt === 0 ? '' : `-r${attempt}`}` }))));
  return new Random(seedFor(SEED, `order ${batch} ${attempt}`)).shuffled(runs);
}
