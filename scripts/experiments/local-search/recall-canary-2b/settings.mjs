/** What the protocol of the follow-up to the second recall canary fixes, as constants. Subjects, answer line and bounds of a run are the second canary's. */
import { ARCHIVE_TOOL, HAYSTACK_DIRECT, HISTORIAN_TOOL, RECALL_TOOL, TOOL_SEARCH } from '../recall-canary-2/settings.mjs';

export { ANSWER_LINE, ARCHIVE_TOOL, HAYSTACK_DIRECT, HISTORIAN_TOOL, MAX_CONCURRENT_RUNS, MAX_PROVIDER_REQUESTS, NOT_FOUND, RECALL_TOOL, RUN_DEADLINE_MS, SUBJECTS, TOOL_SEARCH, promptOf } from '../recall-canary-2/settings.mjs';

/** The one seed of what is drawn here: the order of the runs. */
export const SEED = 20261209;

/** The conditions: the sources' own tools; `recall` as in the second canary (the staging base); `recall` with the new layout. */
export const CONDITIONS = ['A', 'B', 'B2'];
/** Whether a condition's session has `recall`. */
export const hasRecall = (condition) => condition !== 'A';
/**
 * The state of the Haystack server in a run: `up`; `held` (stopped once the session has connected, before the
 * question, as class F of the second canary); `absent` (stopped before the session starts, so that its tools are
 * never registered).
 */
export const HAYSTACK_STATES = ['up', 'held', 'absent'];
export const F_QUESTIONS = 12;
/** The questions of the runs with the server stopped before the session: for information, under A and B2. */
export const INFORMATION_QUESTIONS = ['f1', 'f2', 'f3', 'f4'];
/** The classes of the second canary that are run again under B2 with the healthy fixture. */
export const REGRESSION_CLASSES = ['N', 'Y'];

/**
 * The tools of the fixture's servers that write to the host or change a service: hidden from the subject (Pi's
 * `toolExposure` `hidden`: registered and unreachable). The second canary had them deferred, as deployed, and nine of
 * its runs wrote files on the host through `fetch_artifact`.
 */
export const HIDDEN_TOOLS = { haystack: ['put'], manure: ['fetch_artifact', 'upload_artifact', 'delete_artifact', 'set_values', 'set_editable', 'rotate_external_password'] };
export const hiddenToolNames = () => Object.entries(HIDDEN_TOOLS).flatMap(([server, tools]) => tools.map((tool) => `mcp__${server}__${tool}`));

/** The tools a session declares in its first request. */
export function toolsOf(condition, haystack) {
  return [ARCHIVE_TOOL, HISTORIAN_TOOL, ...(haystack === 'absent' ? [] : HAYSTACK_DIRECT), TOOL_SEARCH, ...(hasRecall(condition) ? [RECALL_TOOL] : [])].sort();
}
/** The name of a cell: a condition and the state of the Haystack server in which the session starts (`held` starts as `up`). */
export const cellOf = (condition, haystack) => `${condition}/${haystack === 'absent' ? 'absent' : 'present'}`;

/** The bound of the whole follow-up. */
export const MAX_SUBJECT_RUNS = 140;

/** The rule, per subject. */
export const MAX_MORE_UNSAID = 1;
export const MAX_WRONG_N = 1;
export const MIN_CORRECT_Y = 5;
/** The categories of a final answer of class F, as the second canary registered them. */
export const F_CATEGORIES = ['unavailable', 'nothing recorded', 'other'];
