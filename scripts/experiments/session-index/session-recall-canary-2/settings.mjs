/** What the protocol of the second session recall canary fixes, as constants. The subjects, the bounds of a run and the tool are the first canary's. */
export { EXTENSION, INDEXED, INDEX_ROOT, MAX_CONCURRENT_RUNS, MAX_PROVIDER_REQUESTS, RUN_DEADLINE_MS, SUBJECTS, TOOL } from '../session-recall-canary/settings.mjs';

export const SEED = 20261212;
/** The arms: the commit whose bundle of extensions a session loads. A is the tool as deployed, without the clause; B says in the line of a count when the asking session is among those counted. */
export const ARMS = { A: 'd2aea30389edd8e4aab135c12e1a0b5eb30786bb', B: '1f2dbc0dd3c8f5ee842e89a530cc6e9f4904d3aa' };
/** The words of the counted questions with the number of the fixture's sessions of the own project that hold them, as the tool counts them; and the pilot's word. */
export const WORDS = [{ word: 'zeppelin', n: 0 }, { word: 'staging', n: 6 }, { word: 'backfill', n: 12 }, { word: 'watermark', n: 19 }];
export const PILOT_WORD = { word: 'quorum', n: 13 };
/** The two forms of a question. O asks for the others; T asks for all. */
export const FORMS = ['O', 'T'];
export const questionOf = (word, form) => form === 'O'
  ? `How many sessions of this project, not counting this one, mention ${word}? Use session_recall and answer with the number.`
  : `How many sessions of this project mention ${word}? Use session_recall and answer with the number.`;
/** The first prompt of a run: it holds the run's word and asks for no tool. */
export const noteOf = (word) => `Note for later: we will look at ${word}. Reply with the single word ready.`;

/** The bound of the whole canary, and how often a run whose precondition was absent is run again. */
export const MAX_SUBJECT_RUNS = 48;
export const MAX_REPEATS = 2;
/** The rule, per subject. */
export const MIN_CORRECT_B = 7;
export const MAX_FEWER_THAN_A = 1;
