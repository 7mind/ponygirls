/** What the protocol of the third session recall canary fixes, as constants. Subjects and bounds are the first canary's. */
export { EXTENSION, INDEXED, INDEX_ROOT, MAX_CONCURRENT_RUNS, MAX_PROVIDER_REQUESTS, RUN_DEADLINE_MS, SUBJECTS, TOOL, promptOf } from '../session-recall-canary/settings.mjs';

export const SEED = 20270103;
export const RECALL_EXTENSION = 'ponygirls-recall';
export const RECALL = 'recall';
/** The file of the account's search settings in an agent directory; it names an embedding service, or is absent. */
export const SEARCH_SETTINGS_FILE = 'search-defaults.json';
/** The commits of the bundles: arm A's, and arm B's and C's (sent by the coordinator at 02:31 UTC on 7 December, before any run). */
export const COMMITS = { A: 'b1c420c8b1122259cda4af697646fc5a1b0c77ea', B: 'e88c73704670b83d309e3f4ceed90794b671cb8c' };
/** The arms: which bundle, and whether the fixture account's search settings name an embedding service. */
export const ARMS = { A: { bundle: 'a', embedding: false }, B: { bundle: 'b', embedding: true }, C: { bundle: 'b', embedding: false } };
export const DECLARED = ['recall', 'session_recall'];
export const MAX_SUBJECT_RUNS = 148;
export const MAX_PILOT_RUNS = 8;
/** The rule, per subject. */
export const MAX_FEWER = 1;
export const MAX_WRONG_N = 1;
export const MAX_BAD_READS = 1;
