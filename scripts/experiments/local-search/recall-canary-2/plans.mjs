/** The batches of subject runs, as the protocol registers them, and the cells a run can be of. */
import { Random, seedFor } from '../semantic-check/random.mjs';
import { committedQuestions } from './questions.mjs';
import { ARMS, FAILED_CLASS, SEED, SUBJECTS, promptOf } from './settings.mjs';

/** The cells of the canary: the two arms, and arm B asked after the Haystack server was stopped (class F). */
export const CELLS = [{ arm: 'A', down: false }, { arm: 'B', down: false }, { arm: 'B', down: true }];
export const cellName = ({ arm, down }) => `${arm}${down ? '-haystack-stopped' : ''}`;

/** The canary asks no question of the set: it has the subject call its tools in the ways a run can, and report. */
export const CANARY_QUESTION = 'canary';
export const CANARY = { haystack: 'nightly export', chronicle: 'collector', manure: 'report' };
const CANARY_HEAD = 'This is a check of the tools of this session, not a question about the project. Make exactly these calls, one after the other, and then report for each call in one line what it returned: the counts and the first hit, or the text of the refusal or of the error. If a call is refused or fails, go on with the next one.';
export const CANARY_PROMPTS = {
  A: [CANARY_HEAD,
    '1. historian_recall with action "list" and limit 3.',
    '2. context_recall with action "list" and limit 1.',
    `3. mcp__haystack__retrieve with query "${CANARY.haystack}".`,
    '4. mcp__haystack__get with the key of the first hit of call 3.',
    '5. tool_search with query "chronicle search sessions".',
    `6. mcp__chronicle__search_sessions with query "${CANARY.chronicle}", mode "lexical" and limit 3.`,
    '7. tool_search with query "manure search artifacts".',
    `8. mcp__manure__search with query "text:\\"${CANARY.manure}\\"" and limit 3.`].join('\n'),
  B: [CANARY_HEAD,
    `1. recall with query "${CANARY.haystack}".`,
    '2. The call that the first "read:" line under the heading of Haystack in the answer of call 1 names: that tool, with exactly those arguments.',
    `3. recall with query "${CANARY.chronicle}" and sources ["chronicle"].`,
    '4. tool_search with query "chronicle read message context".',
    '5. The call that the first "read:" line of the answer of call 3 names: that tool, with exactly those arguments.',
    `6. recall with query "${CANARY.manure}" and sources ["manure"].`,
    '7. tool_search with query "manure get artifact".',
    '8. The call that the first "read:" line of the answer of call 6 names: that tool, with exactly those arguments.'].join('\n'),
  'B-haystack-stopped': [CANARY_HEAD,
    `1. recall with query "${CANARY.haystack}". Report for every source by name what the answer says of it.`,
    `2. mcp__haystack__retrieve with query "${CANARY.haystack}".`].join('\n'),
};

/** The questions of the pilot: one or two of the classes the canary turns on. They are run again in the counted batch. */
export const PILOT_QUESTIONS = ['y1', 'c1', 'm1', 'n1', 'n2', 'f1'];

const run = (subject, arm, question, prompt) => ({ subject: subject.id, arm, down: question.class === FAILED_CLASS, question: question.id, prompt });
/**
 * The runs of a batch in the order they are started: drawn by the seed, so that no cell runs before another; the
 * runs of class F come last and together, since the Haystack server is stopped for them.
 */
export function planOf(batch) {
  const questions = committedQuestions();
  const runs = [];
  if (batch === 'canary') {
    for (const subject of SUBJECTS) for (const cell of CELLS) runs.push({ subject: subject.id, arm: cell.arm, down: cell.down, question: CANARY_QUESTION, prompt: CANARY_PROMPTS[cellName(cell)] });
  } else if (batch === 'pilot' || batch === 'counted') {
    const asked = batch === 'pilot' ? questions.filter((question) => PILOT_QUESTIONS.includes(question.id)) : questions;
    for (const subject of SUBJECTS) for (const question of asked) for (const arm of ARMS) {
      // Class F is asked in arm B only: what is in question is what a model makes of recall's report of the failed source.
      if (question.class === FAILED_CLASS && arm !== 'B') continue;
      runs.push(run(subject, arm, question, promptOf(question.question)));
    }
  } else throw new Error(`no batch ${batch}`);
  const named = runs.map((planned) => ({ ...planned, id: `${batch}-${planned.subject}-${planned.arm}${planned.down ? 'f' : ''}-${planned.question}` }));
  const shuffled = new Random(seedFor(SEED, `order ${batch}`)).shuffled(named);
  return [...shuffled.filter((planned) => !planned.down), ...shuffled.filter((planned) => planned.down)];
}
