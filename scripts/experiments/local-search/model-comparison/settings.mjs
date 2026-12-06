/** What the protocol fixes (docs/drafts/20261205-1815-local-search-engine/model-comparison-protocol.md), as constants. */

/** The one seed of everything that is drawn here: the sample, the targets, the order of runs, the bootstrap. */
export const SEED = 20261206;

/** The archived sample: this many documents of the first check's corpus, each large enough for the archive's planner. */
export const SAMPLE_DOCUMENTS = 300;
/** The planner archives a tool result whose serialised content has at least this many UTF-16 units (its `minPayloadChars`). */
export const MIN_ARCHIVABLE_CONTENT_UNITS = 4096;
/** The results that stay in context after the archived ones: the planner keeps six recent turns of 16,000 estimated tokens. */
export const RECENT_DOCUMENTS = 6;
export const RECENT_DOCUMENT_BYTES_FROM = 11_000;
export const RECENT_DOCUMENT_BYTES_TO = 16_000;

export const CLASSES = ['L', 'Rp', 'Rm', 'N'];
export const SPLITS = ['development', 'held-out'];
/** The classes whose passage is in the session. */
export const PRESENT_CLASSES = ['L', 'Rp', 'Rm'];
/** How many targets of each kind of output one half of a class has: ten questions a half, twenty a class. */
export const HALF_QUOTAS = [
  { kind: 'prose', count: 3 },
  { kind: 'code', count: 3 },
  { kind: 'history', count: 2 },
  { kind: 'patch', count: 1 },
  { kind: 'search', count: 1 },
];
/** Targets beyond the quotas, of each kind, that stand in for a dropped one, in the drawn order. */
export const SPARES_A_KIND = 8;

/** A gold token has at least this many UTF-16 units, so that it is no number that every listing holds. */
export const MIN_GOLD_UNITS = 3;
/** A question of class Rm or N shares no run of this many words with its passage. */
export const FORBIDDEN_RUN_WORDS = 3;
export const MAX_QUESTION_UNITS = 300;

/** The two subjects; nothing is pooled across them. */
export const SUBJECTS = [
  { id: 'fable', provider: 'ai-gateway-anthropic', model: 'claude-fable-5-2', thinking: 'medium' },
  { id: 'sol', provider: 'openai-codex', model: 'gpt-6.2-sol', thinking: 'medium' },
];
export const ARMS = ['A', 'B'];
export const HISTORIES = ['C', 'V'];

/** The bounds of one subject run; a run that hits one has the outcome "no answer". */
export const RUN_DEADLINE_MS = 420_000;
/** 24 until amendment 1 of the protocol (after the pilot, before any counted run). */
export const MAX_PROVIDER_REQUESTS = 40;
/** The bounds of the whole experiment. */
export const MAX_SUBJECT_RUNS = 600;
export const MAX_CONCURRENT_RUNS = 8;

/** What follows every question in the one prompt of a run. */
export const ANSWER_LINE = 'ANSWER:';
export const NOT_FOUND = 'NOT FOUND';
export const PROMPT_FRAME = [
  'This is a question about what commands printed earlier in this session. Their output is in the context archive, which the tool context_recall searches and reads.',
  'Answer only from that archived output; do not answer from memory and do not guess.',
  `End your reply with one line of the form \`${ANSWER_LINE} <value>\`, the value written exactly as the output has it. If the archived output does not hold the answer, end with \`${ANSWER_LINE} ${NOT_FOUND}\`.`,
].join(' ');
export const promptOf = (question) => `${question}\n\n${PROMPT_FRAME}`;

/** The rule that reads the result, per subject, on the held-out half in history C. */
export const GAIN_POINTS = 10;
export const NEW_ERROR_POINTS = 10;
export const BOOTSTRAP_RESAMPLES = 10_000;
export const INTERVAL_LOW = 0.025;
export const INTERVAL_HIGH = 0.975;
