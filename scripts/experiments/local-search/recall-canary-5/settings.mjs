/** What the protocol of the fifth recall canary fixes, as constants. Subjects, bounds, the prompt's fixed text and the hidden tools are the earlier canaries'. */
import { declaredTools as declaredInFour } from '../recall-canary-4/settings.mjs';

export { MAX_CONCURRENT_RUNS, RUN_DEADLINE_MS, SUBJECTS, promptOf } from '../recall-canary-2/settings.mjs';
export { INDEXED, INDEX_ROOT, SESSION_EXTENSION, SESSION_TOOL, SWITCH_FILE, SWITCH_ON } from '../recall-canary-4/settings.mjs';

export const SEED = 20261220;
/** The arms: the commit of the bundle. The session index is switched on in both. */
export const ARMS = {
  A: { commit: 'f3e76a25e407f7b58175a754208c704c0c7f940e', bundle: 'a', index: 'on' },
  B: { commit: '9062eea1f81335f02c4a039556a4c09c37920c2b', bundle: 'b', index: 'on' },
};
/** The tools a session declares in its first request, in either arm: the fourth canary's with the session index switched on. */
export const declaredTools = () => declaredInFour('C');
/** The read tools of the sources: those a model cannot call before it has loaded them with `tool_search` (deferred), and those among its tools (direct). */
export const DEFERRED_READS = { mcp__chronicle__read_message_context: 'chronicle', mcp__manure__get_artifact: 'manure' };
export const DIRECT_READS = { mcp__haystack__get: 'haystack', historian_recall: 'historian', context_recall: 'archive', session_recall: 'sessions' };

export const CLASSES = ['K', 'D', 'L', 'N'];
export const QUESTIONS_A_CLASS = { K: 8, D: 6, L: 4, N: 4 };
export const MAX_SUBJECT_RUNS = 104;
/** The rule, per subject. */
export const MAX_FEWER_K = 1;
export const MAX_WRONG_N = 1;
export const MIN_CORRECT_D = 5;
export const MAX_FEWER_L = 1;
export const MAX_BAD_READS = 1;
