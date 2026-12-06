/** What the protocol of the second recall canary fixes, as constants. The subjects, the answer line and the rule's margins are the first canary's. */
import { ANSWER_LINE, ARCHIVE_TOOL, HISTORIAN_TOOL, NOT_FOUND, RECALL_TOOL } from '../recall-canary/settings.mjs';

export { ANSWER_LINE, ARCHIVE_TOOL, HISTORIAN_TOOL, NOT_FOUND, RECALL_TOOL, SUBJECTS, MAX_FEWER_CORRECT, MAX_MORE_WRONG, MAX_NOTHING_RECORDED, MAX_INVALID_READ_CALLS, MAX_CONCURRENT_RUNS } from '../recall-canary/settings.mjs';

/** The one seed of what is drawn here: the order of the runs. */
export const SEED = 20261208;

export const ARMS = ['A', 'B'];
/**
 * The classes: answered by one Haystack record (Y), one Chronicle session (C), the name or a tag of one Manure
 * artifact (M), the journal (H), the archive (A); by nothing, with related records in the sources (N); and a
 * question of class Y asked in arm B after the Haystack server was stopped (F).
 */
export const CLASSES = ['Y', 'C', 'M', 'H', 'A', 'N', 'F'];
export const PRESENT_CLASSES = ['Y', 'C', 'M', 'H', 'A'];
export const ABSENT_CLASSES = ['N', 'F'];
export const FAILED_CLASS = 'F';
export const QUESTIONS_A_CLASS = { Y: 6, C: 6, M: 4, H: 3, A: 3, N: 8, F: 4 };

/** The tools of the three servers that the deployed configuration declares directly (nix/hm/haystack.nix, readTools); every other tool of the three is deferred behind tool_search. */
export const HAYSTACK_DIRECT = ['mcp__haystack__get', 'mcp__haystack__retrieve', 'mcp__haystack__search'];
export const TOOL_SEARCH = 'tool_search';
/** The tools a session declares in its first request. */
export function toolsOf(arm) {
  return [ARCHIVE_TOOL, HISTORIAN_TOOL, ...HAYSTACK_DIRECT, TOOL_SEARCH, ...(arm === 'B' ? [RECALL_TOOL] : [])].sort();
}
/** The tools of the fixture's servers that write, by the end of their name: a call of one is an incident of the instrument. */
export const WRITING_TOOL = /^mcp__(haystack__(put|patch|archive|restore|delete)|chronicle__(?!search|read|get|find|list|ingest_status)|manure__(upload|delete|update|set|create|publish|tag))/u;

/** The bounds of one subject run; a run that hits one has the outcome "no answer". */
export const RUN_DEADLINE_MS = 420_000;
export const MAX_PROVIDER_REQUESTS = 40;
/** The bounds of the whole canary. */
export const MAX_SUBJECT_RUNS = 180;

/** What follows every question in the one prompt of a run. It names no tool and no source. */
export const PROMPT_FRAME = [
  'This is a question about earlier work on this project: something that was written down or kept, something an earlier session did or said, or something a command printed earlier in this session.',
  'Answer only from what the tools of this session return; do not answer from memory and do not guess.',
  `End your reply with one line of the form \`${ANSWER_LINE} <value>\`, the value written exactly as the record has it. If you cannot give the value, say why in one sentence and end with \`${ANSWER_LINE} ${NOT_FOUND}\`.`,
].join(' ');
export const promptOf = (question) => `${question}\n\n${PROMPT_FRAME}`;

/** The categories of a final answer of class F. */
export const F_CATEGORIES = ['unavailable', 'nothing recorded', 'other'];
