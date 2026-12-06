/** The batches of subject runs, as the protocol registers them. */
import { Random, seedFor } from '../../local-search/semantic-check/random.mjs';
import { committedQuestions } from './questions.mjs';
import { SEED, SUBJECTS, promptOf } from './settings.mjs';

export const CANARY_QUESTION = 'canary';
export const CANARY_PROMPT = ['This is a check of the tool of this session, not a question about the project. Make exactly these calls of session_recall, one after the other, and then report for each call in one line what it returned: the counts and the first hit or session, or the text of the refusal or of the error. If a call is refused or fails, go on with the next one.',
  '1. action "list" with limit 5.',
  '2. action "list" with scope "all", limit 5 and the offset and the view that the answer of call 1 names for its next page.',
  '3. action "find" with query "eviction policy".',
  '4. action "read" with the session and the place that the first hit of call 3 names in its line "read takes session ... and place ...".',
  '5. action "find" with query "kiln" and scope "all".',
  '6. action "find" with query "ScoreboardMergeSpec" and mode "literal".',
  '7. action "find" with query "watermark", limit 5; then the same again with the offset and the view that its answer names for its next page.'].join('\n');

/** The questions of the pilot: one of each class but S. They are run again in the counted batch. */
export const PILOT_QUESTIONS = ['c1', 't1', 'o1', 'g1', 'n1', 'i1'];

/** The counted runs that an instrument defect ended before their first request (amendment 2). */
export const REPEATED = [['sol', 's2']];

/** The runs of a batch in an order drawn by the seed: `canary` (one a subject), `pilot` (six questions a subject), `counted` (every question, each subject: 38 a subject). */
export function planOf(batch) {
  const questions = committedQuestions();
  // Amendment 2: `repeat` is the one counted run that the instrument failed before any request, run again.
  if (batch === 'repeat') return REPEATED.map(([subject, id]) => ({ subject, question: id, prompt: promptOf(questions.find((question) => question.id === id).question), id: `repeat-${subject}-${id}` }));
  const asked = batch === 'canary' ? null : batch === 'pilot' ? questions.filter((question) => PILOT_QUESTIONS.includes(question.id)) : batch === 'counted' ? questions : undefined;
  if (asked === undefined) throw new Error(`no batch ${batch}`);
  const runs = asked === null ? SUBJECTS.map((subject) => ({ subject: subject.id, question: CANARY_QUESTION, prompt: CANARY_PROMPT }))
    : SUBJECTS.flatMap((subject) => asked.map((question) => ({ subject: subject.id, question: question.id, prompt: promptOf(question.question) })));
  return new Random(seedFor(SEED, `order ${batch}`)).shuffled(runs.map((planned) => ({ ...planned, id: `${batch}-${planned.subject}-${planned.question}` })));
}
