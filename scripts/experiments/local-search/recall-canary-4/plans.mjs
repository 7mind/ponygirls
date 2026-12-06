/** The batches of runs: `pilot` (the pilot's two questions in arms B and C, each subject: 8) and `counted` (every question in every arm, each subject: 108), in an order drawn by the seed. */
import { Random, seedFor } from '../semantic-check/random.mjs';
import { countedQuestions, pilotQuestions } from './questions.mjs';
import { ARMS, SEED, SUBJECTS, promptOf } from './settings.mjs';

export function planOf(batch) {
  const [questions, arms] = batch === 'pilot' ? [pilotQuestions(), ['B', 'C']] : batch === 'counted' ? [countedQuestions(), Object.keys(ARMS)] : [null, null];
  if (questions === null) throw new Error(`no batch ${batch}`);
  const runs = SUBJECTS.flatMap((subject) => arms.flatMap((arm) => questions.map((question) => ({ id: `${batch}-${subject.id}-${arm}-${question.id}`, subject: subject.id, arm, question: question.id, prompt: promptOf(question.question) }))));
  return new Random(seedFor(SEED, `order ${batch}`)).shuffled(runs);
}
