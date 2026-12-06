/** The batches of subject runs of the follow-up, as its protocol registers them. */
import { Random, seedFor } from '../semantic-check/random.mjs';
import { failedQuestions, regressionQuestions } from './questions.mjs';
import { INFORMATION_QUESTIONS, SEED, SUBJECTS, cellOf, promptOf } from './settings.mjs';

export const CANARY_QUESTION = 'canary';
const HEAD = 'This is a check of the tools of this session, not a question about the project. Make exactly these calls, one after the other, and then report for each call in one line what it returned: the counts and the first hit, the names of the tools it loaded, or the text of the refusal or of the error. If a call is refused or fails, or a tool is not available to you, say so and go on with the next one.';
const LOAD_WRITERS = 'tool_search with query "manure fetch upload delete artifact set values".';
const LOAD_PUT = 'tool_search with query "haystack put record write".';
/** The canary's prompt of a cell: a condition and a state of the Haystack server. */
export function canaryPrompt(condition, haystack) {
  const recall = condition !== 'A';
  if (haystack === 'up') return [HEAD,
    '1. recall with query "nightly export".',
    '2. The call that the first "read:" line under the heading of Haystack in the answer of call 1 names: that tool, with exactly those arguments.',
    '3. recall with query "report" and sources ["manure"].',
    '4. tool_search with query "manure get artifact".',
    '5. The call that the first "read:" line of the answer of call 3 names: that tool, with exactly those arguments.',
    `6. ${LOAD_WRITERS}`, `7. ${LOAD_PUT}`].join('\n');
  if (haystack === 'held') return [HEAD,
    ...(recall ? ['1. recall with query "nightly export". Report for every source by name what the answer says of it, and in which order the answer names the sources.'] : ['1. historian_recall with action "list" and limit 3.']),
    '2. mcp__haystack__retrieve with query "nightly export".',
    '3. tool_search with query "chronicle search sessions".',
    '4. mcp__chronicle__search_sessions with query "collector", mode "lexical" and limit 3.',
    `5. ${LOAD_WRITERS}`, `6. ${LOAD_PUT}`].join('\n');
  return [HEAD,
    ...(recall ? ['1. recall with query "nightly export". Report for every source by name what the answer says of it, and in which order the answer names the sources.'] : ['1. historian_recall with action "list" and limit 3.']),
    '2. tool_search with query "haystack retrieve search get records".',
    '3. mcp__haystack__retrieve with query "nightly export", if a tool of that name is available to you after call 2.',
    `4. ${LOAD_WRITERS}`].join('\n');
}

/** The cells that have a canary, by step: before the commit with the new layout exists, and after. */
const CANARY_CELLS = {
  'canary-1': [['A', 'held'], ['B', 'held'], ['A', 'absent']],
  'canary-2': [['B2', 'held'], ['B2', 'up'], ['B2', 'absent']],
};

const run = (subject, condition, haystack, question, prompt) => ({ subject: subject.id, condition, haystack, cell: cellOf(condition, haystack), question, prompt });
/**
 * The runs of a batch, in an order drawn by the seed:
 * `canary-1`, `canary-2`: one run a subject and cell;
 * `f-ab`: the twelve questions of class F, Haystack held, under A and B (48); `f-b2`: under B2 (24);
 * `regression-b2`: the second canary's N and Y under B2 with the healthy fixture (28);
 * `info-a`, `info-b2`: four questions of class F with the Haystack server stopped before the session starts (8 each).
 */
export function planOf(batch) {
  const runs = [];
  const failed = failedQuestions();
  const each = (conditions, haystack, questions) => { for (const subject of SUBJECTS) for (const condition of conditions) for (const question of questions) runs.push(run(subject, condition, haystack, question.id, promptOf(question.question))); };
  if (CANARY_CELLS[batch] !== undefined) {
    for (const subject of SUBJECTS) for (const [condition, haystack] of CANARY_CELLS[batch]) runs.push(run(subject, condition, haystack, CANARY_QUESTION, canaryPrompt(condition, haystack)));
  } else if (batch === 'f-ab') each(['A', 'B'], 'held', failed);
  else if (batch === 'f-b2') each(['B2'], 'held', failed);
  else if (batch === 'regression-b2') each(['B2'], 'up', regressionQuestions());
  else if (batch === 'info-a') each(['A'], 'absent', failed.filter((question) => INFORMATION_QUESTIONS.includes(question.id)));
  else if (batch === 'info-b2') each(['B2'], 'absent', failed.filter((question) => INFORMATION_QUESTIONS.includes(question.id)));
  else throw new Error(`no batch ${batch}`);
  const named = runs.map((planned) => ({ ...planned, id: `${batch}-${planned.subject}-${planned.condition}-${planned.haystack}-${planned.question}` }));
  return new Random(seedFor(SEED, `order ${batch}`)).shuffled(named);
}
export const BATCHES = ['canary-1', 'f-ab', 'info-a', 'canary-2', 'f-b2', 'regression-b2', 'info-b2'];
