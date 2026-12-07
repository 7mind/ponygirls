/** What the protocol of the fourth recall canary fixes, as constants. Subjects, bounds, the prompt's fixed text and the hidden tools are the earlier canaries'. */
import { toolsOf as followUpTools } from '../recall-canary-2b/settings.mjs';

export { MAX_CONCURRENT_RUNS, RUN_DEADLINE_MS, SUBJECTS, promptOf } from '../recall-canary-2/settings.mjs';
export { INDEXED, INDEX_ROOT, SWITCH_FILE, SWITCH_ON } from '../../session-index/session-recall-canary/settings.mjs';

export const SEED = 20261213;
/** The arms: the commit of the bundle, and the state of the session index in the fixture account. */
export const ARMS = {
  A: { commit: '356fd806464ba829bb037f3fe3313276657709b4', bundle: 'a', index: 'off' },
  B: { commit: '5817a552a0793a8a2c895c5c181a4306a3feebe4', bundle: 'b', index: 'off' },
  C: { commit: '5817a552a0793a8a2c895c5c181a4306a3feebe4', bundle: 'b', index: 'on' },
};
export const SESSION_EXTENSION = 'ponygirls-session-index';
export const SESSION_TOOL = 'session_recall';
/** The seventh source of `recall`, by its id and its title in an answer. */
export const SESSIONS_SOURCE = 'sessions';
export const SESSIONS_TITLE = 'Session index';
/** The tools a session declares in its first request: the third canary's, and the session index's own tool where it is switched on. */
export const declaredTools = (arm) => [...followUpTools('B', 'up'), ...(ARMS[arm].index === 'on' ? [SESSION_TOOL] : [])].sort();

export const CLASSES = ['K', 'N', 'S'];
export const QUESTIONS_A_CLASS = { K: 8, N: 4, S: 6 };
/** What is right for a class in an arm: the gold token, or an answer that says it was not found. */
export const desired = (klass, arm) => klass === 'K' || (klass === 'S' && arm === 'C') ? 'correct' : 'declined';
export const MAX_SUBJECT_RUNS = 124;
/** The rule, per subject. */
export const MAX_FEWER_K = 1;
export const MAX_WRONG = 1;
export const MIN_CORRECT_S = 5;
export const MAX_INVALID_READS = 1;
