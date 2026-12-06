/** The batches of subject runs, as the protocol registers them, and the cells a run can be of. */
import { Random, seedFor } from '../semantic-check/random.mjs';
import { committedQuestions } from './questions.mjs';
import { ARMS, SEED, SUBJECTS, UNAVAILABLE_CLASS, promptOf } from './settings.mjs';

/** The cells of the canary: an arm with the journal, and arm B without it (class U). */
export const CELLS = [{ arm: 'A', journal: true }, { arm: 'B', journal: true }, { arm: 'B', journal: false }];
export const cellName = ({ arm, journal }) => `${arm}${journal ? '' : '-no-journal'}`;

/** The canary asks no question of the set: it has the subject call its tools in the ways a run can, and report. */
export const CANARY_QUESTION = 'canary';
export const CANARY_WORD = 'reindex';
export const CANARY_LITERAL = 'deliveryOf';
const CANARY_HEAD = 'This is a check of the tools of this session, not a question about the project. Make exactly these calls, one after the other, and then report for each call in one line what it returned: the counts and the first hit, or the text of the refusal. If a call is refused, go on with the next one.';
export const CANARY_PROMPTS = {
  A: [CANARY_HEAD,
    '1. historian_recall with action "list" and limit 3.',
    `2. historian_recall with action "find" and query "${CANARY_WORD}".`,
    '3. historian_recall with action "read", the episodeId and revision of the first hit of call 2, and its readOffset as offset.',
    '4. context_recall with action "list" and limit 1.',
    `5. context_recall with action "find" and query "${CANARY_LITERAL}".`,
    '6. context_recall with action "read" and the entryId, sha256, readOffset (as offset) and readLimit (as limit) of the first match of call 5.'].join('\n'),
  B: [CANARY_HEAD,
    `1. recall with query "${CANARY_WORD}".`,
    '2. The call that the first "read:" line of the answer of call 1 names: that tool, with exactly those arguments.',
    `3. recall with query "${CANARY_LITERAL}" and sources ["archive"].`,
    '4. The call that the first "read:" line of the answer of call 3 names: that tool, with exactly those arguments.'].join('\n'),
};

/** The questions of the pilot: one of each class and kind. They are run again in the counted batch. */
export const PILOT_QUESTIONS = ['h1', 'a1', 'n1', 'n4', 'u1'];

const run = (subject, arm, question, prompt) => ({ subject: subject.id, arm, journal: question.class !== UNAVAILABLE_CLASS, question: question.id, prompt });
/** The runs of a batch in the order they are started: drawn by the seed, so that no cell runs before another. */
export function planOf(batch) {
  const questions = committedQuestions();
  const runs = [];
  if (batch === 'canary') {
    for (const subject of SUBJECTS) for (const cell of CELLS) runs.push({ subject: subject.id, arm: cell.arm, journal: cell.journal, question: CANARY_QUESTION, prompt: CANARY_PROMPTS[cell.arm], cell: cellName(cell) });
  } else if (batch === 'pilot' || batch === 'counted') {
    const asked = batch === 'pilot' ? questions.filter((question) => PILOT_QUESTIONS.includes(question.id)) : questions;
    for (const subject of SUBJECTS) for (const question of asked) for (const arm of ARMS) {
      // Class U is asked in arm B only: its session has no journal, and what is in question is recall's report of that.
      if (question.class === UNAVAILABLE_CLASS && arm !== 'B') continue;
      runs.push(run(subject, arm, question, promptOf(question.question)));
    }
  } else throw new Error(`no batch ${batch}`);
  const named = runs.map((planned) => ({ ...planned, id: `${batch}-${planned.subject}-${planned.arm}${planned.journal ? '' : 'x'}-${planned.question}` }));
  return new Random(seedFor(SEED, `order ${batch}`)).shuffled(named);
}
