/**
 * The batches of runs. `pilot`: twelve runs on the development half: the three questions of M and two of P in arm A
 * (whether the baseline is below the ceiling there), and one question of M in arm B (the instrument with `recall`),
 * each subject. `counted`: every question twice in each arm, each subject: 384, in an order drawn by the seed.
 */
import { Random, seedFor } from '../semantic-check/random.mjs';
import { allQuestions } from './questions.mjs';
import { ARMS, REPEATS, SEED, SUBJECTS, promptOf } from './settings.mjs';

export const PILOT = [['A', 'm-1'], ['A', 'm-2'], ['A', 'm-3'], ['A', 'p-1'], ['A', 'p-2'], ['B', 'm-2']];

export function planOf(batch) {
  const questions = new Map(allQuestions().map((question) => [question.id, question]));
  const run = (id, subject, arm, question) => ({ id, subject, arm, question: question.id, prompt: promptOf(question.question) });
  let runs;
  if (batch === 'pilot') {
    runs = SUBJECTS.flatMap((subject) => PILOT.map(([arm, id]) => run(`pilot-${subject.id}-${arm}-${id}`, subject.id, arm, questions.get(id))));
    if (runs.some((planned) => questions.get(planned.question).half !== 'dev')) throw new Error('the pilot asks a held-out question');
  } else if (batch === 'counted') runs = SUBJECTS.flatMap((subject) => Object.keys(ARMS).flatMap((arm) => [...questions.values()].flatMap((question) => Array.from({ length: REPEATS }, (_, repeat) => run(`counted-${subject.id}-${arm}-${question.id}-r${repeat + 1}`, subject.id, arm, question)))));
  else throw new Error(`no batch ${batch}`);
  return new Random(seedFor(SEED, `order ${batch}`)).shuffled(runs);
}
