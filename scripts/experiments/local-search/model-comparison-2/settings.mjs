/** What the protocol of the second comparison of models fixes, as constants. Subjects, bounds and the prompt's fixed text are the recall canaries'. */
import { declaredTools as declaredInFive } from '../recall-canary-5/settings.mjs';

export { MAX_CONCURRENT_RUNS, RUN_DEADLINE_MS, SUBJECTS, promptOf } from '../recall-canary-2/settings.mjs';
export { DEFERRED_READS, INDEXED, INDEX_ROOT, SESSION_EXTENSION, SESSION_TOOL, SWITCH_FILE, SWITCH_ON } from '../recall-canary-5/settings.mjs';

export const SEED = 20261227;
/** The commit of the one bundle of both arms. */
export const BUNDLE_COMMIT = '25b5aab99eab4394adb97fc6c2a0dc7cd8542422';
export const RECALL = 'recall';
export const BLABBER_TOOL = 'blabber';
/** The arms: whether the tool `recall` is active in the session. Nothing else differs. */
export const ARMS = { A: { recall: false }, B: { recall: true } };
/** The tools a session declares in its first request: the fifth canary's and Blabber's, in arm A without `recall`. */
export const declaredTools = (arm) => [...declaredInFive(), BLABBER_TOOL].filter((name) => ARMS[arm].recall || name !== RECALL).sort();
/** The seven sources, and the tools of each that a session has: direct ones by name, deferred ones (behind `tool_search`) by the prefix of their server. */
export const SOURCES = ['haystack', 'historian', 'sessions', 'chronicle', 'archive', 'manure', 'blabber'];
export const sourceOfTool = (name) => name.startsWith('mcp__haystack__') ? 'haystack' : name === 'historian_recall' ? 'historian' : name === 'session_recall' ? 'sessions' : name.startsWith('mcp__chronicle__') ? 'chronicle'
  : name === 'context_recall' ? 'archive' : name.startsWith('mcp__manure__') ? 'manure' : name === BLABBER_TOOL ? 'blabber' : null;

export const CLASSES = ['G', 'U', 'M', 'P', 'X', 'N'];
export const QUESTIONS_A_CLASS = { G: 8, U: 14, M: 6, P: 6, X: 6, N: 8 };
export const HALVES = ['dev', 'held'];
export const REPEATS = 2;
export const MAX_PILOT_RUNS = 12;
export const MAX_SUBJECT_RUNS = 420;
/** The reading, per subject (the brief's point 6). */
export const CLASS_LOSS_POINTS = 20;
export const CALL_CLASSES = ['U', 'M'];
export const BOOTSTRAP_DRAWS = 10_000;
