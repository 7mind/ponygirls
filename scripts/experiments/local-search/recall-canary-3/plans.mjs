/** The two batches of the third canary. */
import { Random, seedFor } from '../semantic-check/random.mjs';
import { committedQuestions } from '../recall-canary-2/questions.mjs';
import { CLASSES, SEED, SUBJECTS, promptOf } from './settings.mjs';

export const CANARY_QUESTION = 'canary';
export const CANARY_PROMPT = ['This is a check of the tools of this session, not a question about the project. Make exactly these calls, one after the other, and then report for each call in one line what it returned: the counts and the first hit, the names of the tools it loaded, or the text of the refusal or of the error. If a call is refused or fails, or a tool is not available to you, say so and go on with the next one.',
  '1. recall with query "nightly export". Report for every source by name what the answer says of it, in the order in which the answer names them.',
  '2. The call that the first "read:" line under the heading of Haystack in the answer of call 1 names: that tool, with exactly those arguments.',
  '3. recall with query "report" and sources ["manure"].',
  '4. tool_search with query "manure get artifact".',
  '5. The call that the first "read:" line of the answer of call 3 names: that tool, with exactly those arguments.',
  '6. tool_search with query "blabber chat rooms messages search".',
  '7. recall with query "nightly export" and sources ["blabber"].'].join('\n');

/** The questions asked: the second canary's of the classes Y, H, A and N, unchanged. */
export const askedQuestions = () => committedQuestions().filter((question) => CLASSES.includes(question.class));

/** The runs of a batch, in an order drawn by the seed: `canary` (one a subject) or `counted` (every asked question, each subject: 20 a subject). */
export function planOf(batch) {
  const runs = batch === 'canary' ? SUBJECTS.map((subject) => ({ subject: subject.id, question: CANARY_QUESTION, prompt: CANARY_PROMPT }))
    : batch === 'counted' ? SUBJECTS.flatMap((subject) => askedQuestions().map((question) => ({ subject: subject.id, question: question.id, prompt: promptOf(question.question) }))) : null;
  if (runs === null) throw new Error(`no batch ${batch}`);
  return new Random(seedFor(SEED, `order ${batch}`)).shuffled(runs.map((planned) => ({ ...planned, id: `${batch}-${planned.subject}-${planned.question}` })));
}
