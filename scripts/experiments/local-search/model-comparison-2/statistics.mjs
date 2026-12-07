/** The median, and the difference between the arms with its 95% interval by a bootstrap over questions. */
import { Random, seedFor } from '../semantic-check/random.mjs';
import { BOOTSTRAP_DRAWS, SEED } from './settings.mjs';

export const median = (values) => { if (values.length === 0) return null; const sorted = [...values].sort((a, b) => a - b); const middle = sorted.length >> 1; return sorted.length % 2 === 1 ? sorted[middle] : (sorted[middle - 1] + sorted[middle]) / 2; };
const mean = (values) => values.reduce((sum, value) => sum + value, 0) / values.length;

/**
 * Arm B minus arm A of a value, paired by question: a question's value in an arm is the mean of its runs there, the
 * difference is the mean over the questions of B minus A, and the interval is the 2.5th to the 97.5th percentile of
 * that mean over BOOTSTRAP_DRAWS draws of the questions with replacement (the seed and `name` fix the draws).
 * `byQuestion` maps a question to `{ A: [values], B: [values] }`; a question without a run in an arm is left out.
 */
export function bootstrapDifference(byQuestion, name) {
  const differences = [...byQuestion.values()].filter(({ A, B }) => A.length > 0 && B.length > 0).map(({ A, B }) => mean(B) - mean(A));
  if (differences.length === 0) return { difference: null, low: null, high: null, questions: 0 };
  const random = new Random(seedFor(SEED, `bootstrap ${name}`));
  const draws = [];
  for (let draw = 0; draw < BOOTSTRAP_DRAWS; draw++) { let sum = 0; for (let pick = 0; pick < differences.length; pick++) sum += differences[random.below(differences.length)]; draws.push(sum / differences.length); }
  draws.sort((a, b) => a - b);
  return { difference: mean(differences), low: draws[Math.floor(0.025 * BOOTSTRAP_DRAWS)], high: draws[Math.ceil(0.975 * BOOTSTRAP_DRAWS) - 1], questions: differences.length };
}
