/** What the protocol of the third recall canary fixes, as constants. Everything else is the second canary's and its follow-up's. */
export { ANSWER_LINE, MAX_CONCURRENT_RUNS, NOT_FOUND, RECALL_TOOL, RUN_DEADLINE_MS, SUBJECTS, promptOf } from '../recall-canary-2/settings.mjs';
export { HIDDEN_TOOLS, hiddenToolNames } from '../recall-canary-2b/settings.mjs';
import { toolsOf as followUpTools } from '../recall-canary-2b/settings.mjs';

export const SEED = 20261210;
/** The one condition: `recall` with its sixth source, in a session that also loads Blabber's extension, never enabled and with no server. */
export const CONDITION = 'B3';
export const BLABBER_EXTENSION = 'ponygirls-blabber';
export const BLABBER_TOOL = 'blabber';
/** The classes asked, of the second canary's questions, unchanged. */
export const CLASSES = ['Y', 'H', 'A', 'N'];
export const PRESENT_CLASSES = ['Y', 'H', 'A'];
/** The tools a session declares in its first request: the follow-up's of a session with `recall` and the Haystack server up. Blabber's tool is hidden while Blabber is not enabled. */
export const declaredTools = () => followUpTools('B', 'up');

export const MAX_SUBJECT_RUNS = 44;
/** The rule, per subject. */
export const MIN_CORRECT = 11;
export const MAX_WRONG_N = 1;
export const MAX_INVALID_READ_CALLS = 1;
