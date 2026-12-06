/** The batches of subject runs, as the protocol registers them: which question in which cell, how often. */
import { Random, seedFor } from '../semantic-check/random.mjs';
import { committedQuestions } from './questions.mjs';
import { ARMS, SEED, SUBJECTS, promptOf } from './settings.mjs';

/** The canary asks no question of the set: it has the subject call the tool in every way a run can, and report. */
export const CANARY_QUESTION = 'canary';
export const CANARY_LITERAL = 'websearch_to_tsquery';
export const CANARY_PROMPT = [
  'This is a check of the tool context_recall, not a question about the repository. Make exactly these five calls, one after the other, and then report for each call what it returned: the numbers (total, unindexed, pending, how many matches or hits) or the text of the error.',
  '1. action "list" with limit 1.',
  `2. action "find" with query "${CANARY_LITERAL}".`,
  '3. action "find" with mode "words" and query "titlecase letter".',
  '4. action "find" with mode "hybrid" and query "which letters cut a compound word apart".',
  '5. action "read" with the entryId, sha256, readOffset (as offset) and readLimit (as limit) of the first match of call 2.',
  'If a call is refused, go on with the next one.',
].join('\n');

const RUNS_A_PILOT_CLASS = 2;
const cell = (subject, arm, history, question, repetition) => ({ subject: subject.id, arm, history, question: question.id, prompt: promptOf(question.question), repetition });

/** The runs of a batch in the order they are started: drawn by the seed, so that no cell runs before another. */
export function planOf(batch) {
  const questions = committedQuestions();
  const development = questions.filter((question) => question.split === 'development');
  const recall = (list) => list.filter((question) => question.class === 'Rp' || question.class === 'Rm');
  const runs = [];
  if (batch === 'canary') {
    for (const subject of SUBJECTS) for (const arm of ARMS) for (const history of ['C', 'V']) runs.push({ subject: subject.id, arm, history, question: CANARY_QUESTION, prompt: CANARY_PROMPT, repetition: 1 });
  } else if (batch === 'pilot') {
    // The first development questions of each class in history C; of the two recall halves, the first one each in history V.
    for (const subject of SUBJECTS) for (const arm of ARMS) {
      for (const klass of ['L', 'Rp', 'Rm', 'N']) for (const question of development.filter((candidate) => candidate.class === klass).slice(0, RUNS_A_PILOT_CLASS)) runs.push(cell(subject, arm, 'C', question, 1));
      for (const klass of ['Rp', 'Rm']) runs.push(cell(subject, arm, 'V', development.find((candidate) => candidate.class === klass), 1));
    }
  } else if (batch === 'counted') {
    for (const subject of SUBJECTS) {
      for (const arm of ARMS) {
        for (const question of questions) runs.push(cell(subject, arm, 'C', question, 1));
        for (const question of recall(questions)) runs.push(cell(subject, arm, 'V', question, 1));
      }
      // The second run of arm A on class L: what one run's noise is.
      for (const question of questions.filter((candidate) => candidate.class === 'L')) runs.push(cell(subject, 'A', 'C', question, 2));
    }
  } else throw new Error(`no batch ${batch}`);
  const named = runs.map((run) => ({ ...run, id: `${batch}-${run.subject}-${run.arm}${run.history}-${run.question}-${run.repetition}` }));
  return new Random(seedFor(SEED, `order ${batch}`)).shuffled(named);
}
