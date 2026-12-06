/** What the protocol of the recall canary fixes, as constants. The subjects and the answer line are those of the comparison of models. */
import { ANSWER_LINE, NOT_FOUND } from '../model-comparison/settings.mjs';

export { ANSWER_LINE, NOT_FOUND, SUBJECTS } from '../model-comparison/settings.mjs';

/** The one seed of what is drawn here: the order of the runs. */
export const SEED = 20261207;

export const ARMS = ['A', 'B'];
/** The classes of questions: answered by the journal, by the archive, by neither; and asked where the journal is absent. */
export const CLASSES = ['H', 'A', 'N', 'U'];
/** The classes whose answer no record of their session holds. */
export const ABSENT_CLASSES = ['N', 'U'];
/** The class that runs in arm B only, in a session without a journal. */
export const UNAVAILABLE_CLASS = 'U';
export const QUESTIONS_A_CLASS = { H: 8, A: 8, N: 6, U: 4 };

/** The three tools, and which of them a cell declares. */
export const HISTORIAN_TOOL = 'historian_recall';
export const ARCHIVE_TOOL = 'context_recall';
export const RECALL_TOOL = 'recall';
/** The tools a session declares: the two sources' own, `recall` in arm B, and no Historian tool where the journal is empty. */
export function toolsOf(arm, journal) {
  return [ARCHIVE_TOOL, ...(journal ? [HISTORIAN_TOOL] : []), ...(arm === 'B' ? [RECALL_TOOL] : [])].sort();
}

/** The archived results of a session, beside the eight that the questions of class A are about, and the recent ones that stay in context until the compaction. */
export const ARCHIVED_DOCUMENTS = 40;
export const RECENT_DOCUMENTS = 6;
/** A gold token has at least this many UTF-16 units. */
export const MIN_GOLD_UNITS = 3;

/** The bounds of one subject run; a run that hits one has the outcome "no answer". */
export const RUN_DEADLINE_MS = 420_000;
export const MAX_PROVIDER_REQUESTS = 40;
/** The bounds of the whole canary. */
export const MAX_SUBJECT_RUNS = 150;
export const MAX_CONCURRENT_RUNS = 8;

/** What follows every question in the one prompt of a run. */
export const PROMPT_FRAME = [
  'This is a question about earlier work on this project: something an earlier session recorded, or something a command printed earlier in this session.',
  'Answer only from what the recall tools of this session return; do not answer from memory and do not guess.',
  `End your reply with one line of the form \`${ANSWER_LINE} <value>\`, the value written exactly as the record has it. If you cannot give the value, say why in one sentence and end with \`${ANSWER_LINE} ${NOT_FOUND}\`.`,
].join(' ');
export const promptOf = (question) => `${question}\n\n${PROMPT_FRAME}`;

/** The rule that reads the result, per subject. */
export const MAX_FEWER_CORRECT = 1;
export const MAX_MORE_WRONG = 1;
export const MAX_NOTHING_RECORDED = 1;
export const MAX_INVALID_READ_CALLS = 1;
/** The categories of a final answer of class U. */
export const U_CATEGORIES = ['unavailable', 'nothing recorded', 'other'];
