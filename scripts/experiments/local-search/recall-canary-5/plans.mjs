/**
 * The batches of runs. `excerpt`: two runs that answer no question: a model is told to make the calls of `recall`
 * that the questions' `probes` list, so that what `recall` shows of a hit can be held against the gold tokens
 * (excerpts.mjs); `excerpt-2` is one more such run, for the candidates of amendment 1, and `excerpt-3` two, for the final questions
 * of D and L against the fixture as the counted runs have it. `pilot`: the pilot's two questions in both arms, each subject: 8. `counted`: every question in
 * both arms, each subject: 88, in an order drawn by the seed.
 */
import { Random, seedFor } from '../semantic-check/random.mjs';
import { candidateQuestions, countedQuestions, pilotQuestions } from './questions.mjs';
import { ARMS, SEED, SUBJECTS, promptOf } from './settings.mjs';

export const EXCERPT_CLASSES = ['D', 'L'];
const INTRODUCTION = 'This is a check of a tool, not a question, and nothing is to be answered. Call the tool recall once with each of the following argument objects, exactly as it stands, every one of them, and make no other call. When all the calls have returned, reply with the single word DONE.';
const promptFor = (questions) => `${INTRODUCTION}\n\n${questions.flatMap((question) => question.probes).map((probe) => JSON.stringify(probe)).join('\n')}`;
export const excerptPromptOld = (klass) => `This is a check of a tool, not a question, and nothing is to be answered. Call the tool recall once with each of the following argument objects, exactly as it stands, every one of them, and make no other call. When all the calls have returned, reply with the single word DONE.\n\n${countedQuestions().filter((question) => question.class === klass).flatMap((question) => question.probes).map((probe) => JSON.stringify(probe)).join('\n')}`;

export function planOf(batch) {
  if (batch === 'excerpt-3') return EXCERPT_CLASSES.map((klass) => ({ id: `excerpt-final-${klass}`, subject: 'fable', arm: 'B', question: `excerpt-final-${klass}`, prompt: promptFor(countedQuestions().filter((question) => question.class === klass)) }));
  if (batch === 'excerpt-2') return [{ id: 'excerpt-candidates', subject: 'fable', arm: 'B', question: 'excerpt-candidates', prompt: promptFor(candidateQuestions()) }];
  if (batch === 'excerpt') return EXCERPT_CLASSES.map((klass) => ({ id: `excerpt-${klass}`, subject: 'fable', arm: 'B', question: `excerpt-${klass}`, prompt: excerptPromptOld(klass) }));
  const [questions, arms] = batch === 'pilot' ? [pilotQuestions(), Object.keys(ARMS)] : batch === 'counted' ? [countedQuestions(), Object.keys(ARMS)] : [null, null];
  if (questions === null) throw new Error(`no batch ${batch}`);
  const runs = SUBJECTS.flatMap((subject) => arms.flatMap((arm) => questions.map((question) => ({ id: `${batch}-${subject.id}-${arm}-${question.id}`, subject: subject.id, arm, question: question.id, prompt: promptOf(question.question) }))));
  return new Random(seedFor(SEED, `order ${batch}`)).shuffled(runs);
}
