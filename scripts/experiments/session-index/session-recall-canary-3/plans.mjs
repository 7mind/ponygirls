/** The batches: `pilot` (the pilot's three questions of K and N in arm A, each subject: 6) and `counted` (every question in every arm, each subject: 132), in an order drawn by the seed. */
import { Random, seedFor } from '../../local-search/semantic-check/random.mjs';
import { countedQuestions, pilotQuestions } from './questions.mjs';
import { ARMS, SEED, SUBJECTS, promptOf } from './settings.mjs';

export function planOf(batch) {
  const [questions, arms] = batch === 'pilot' ? [pilotQuestions(), ['A']] : batch === 'counted' ? [countedQuestions(), Object.keys(ARMS)] : [null, null];
  if (questions === null) throw new Error(`no batch ${batch}`);
  if (batch === 'pilot' && questions.some((question) => question.class !== 'K' && question.class !== 'N')) throw new Error('the pilot asks K and N only');
  const runs = SUBJECTS.flatMap((subject) => arms.flatMap((arm) => questions.map((question) => ({ id: `${batch}-${subject.id}-${arm}-${question.id}`, subject: subject.id, arm, question: question.id, prompt: promptOf(question.question) }))));
  return new Random(seedFor(SEED, `order ${batch}`)).shuffled(runs);
}
