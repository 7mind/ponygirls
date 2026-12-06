/** What the protocol fixes (docs/drafts/20261205-1815-local-search-engine/semantic-check-protocol.md), as constants. */

/** The commit the corpus is made from. */
export const BASE_COMMIT = '7e2ccf62c1309dbcf981b4e9d1fcc34819b4a64f';
/** The one seed of everything that is drawn: the command list, the targets, the split, the control, the bootstrap. */
export const SEED = 20261205;

/** A command whose output is outside these bounds is not in the list. */
export const MIN_DOCUMENT_BYTES = 600;
export const MAX_DOCUMENT_BYTES = 65_536;
export const COMMAND_DEADLINE_MS = 60_000;
export const MIN_DOCUMENTS = 300;
export const MIN_CHUNKS = 3_000;

/** A target chunk has at least this many UTF-16 units. */
export const MIN_TARGET_UNITS = 400;
/** A plain word is letters only and of this length; hashes and numbers are not plain words. */
export const PLAIN_WORD_UNITS_FROM = 3;
export const PLAIN_WORD_UNITS_TO = 24;
/** A target chunk has at least this many different plain words. */
export const MIN_PLAIN_WORDS = 30;
/** In a target chunk the plain words hold at least this share of the word characters. */
export const MIN_PLAIN_SHARE = 0.5;

/** The kinds of output, and how many targets of each go to the development questions and to the held-out ones. */
export const QUOTAS = [
  { kind: 'prose', development: 12, heldOut: 24 },
  { kind: 'code', development: 12, heldOut: 24 },
  { kind: 'search', development: 8, heldOut: 16 },
  { kind: 'history', development: 8, heldOut: 16 },
  { kind: 'patch', development: 6, heldOut: 12 },
  { kind: 'listing', development: 4, heldOut: 8 },
];

/** A question that fails the word rule is written again at most this many times. */
export const MAX_REWRITES = 2;
export const MAX_LOOKUP_WORDS = 3;

export const PAGE_LIMIT = 10;
export const RECALL_DEPTHS = [1, 5, 10];
export const BOOTSTRAP_RESAMPLES = 10_000;
export const INTERVAL_LOW = 0.025;
export const INTERVAL_HIGH = 0.975;

/** The rule that reads the result. */
export const PROCEED_RECALL = 0.5;
export const PROCEED_LOWER_END_ABOVE = 0.4;
export const STOP_UPPER_END_BELOW = 0.5;
export const NEGATIVE_CONTROL_AT_MOST = 0.05;
export const POSITIVE_CONTROL_AT_LEAST = 0.9;

/** The whole run is stopped after this time. */
export const RUN_DEADLINE_MS = 3_600_000;

/** English function words that a paraphrase question may share with its target chunk, as the word rule folds them. */
export const FUNCTION_WORDS = [
  'a', 'an', 'the',
  'i', 'me', 'my', 'we', 'us', 'our', 'you', 'your', 'he', 'him', 'his', 'she', 'her', 'it', 'its', 'they', 'them', 'their',
  'this', 'that', 'these', 'those', 'there', 'here',
  'who', 'whom', 'whose', 'what', 'which', 'when', 'where', 'why', 'how',
  'am', 'is', 'are', 'was', 'were', 'be', 'been', 'being',
  'do', 'does', 'did', 'done', 'doing', 'has', 'have', 'had', 'having',
  'can', 'could', 'will', 'would', 'shall', 'should', 'may', 'might', 'must',
  'not', 'no', 'nor', 'and', 'or', 'but', 'if', 'then', 'else', 'than', 'as', 'so', 'because', 'while', 'whether',
  'of', 'to', 'in', 'on', 'at', 'by', 'for', 'from', 'with', 'without', 'into', 'onto', 'upon', 'over', 'under',
  'between', 'among', 'through', 'during', 'before', 'after', 'about', 'against', 'within', 'across', 'per', 'via',
  'out', 'up', 'down', 'off',
  'any', 'some', 'all', 'each', 'every', 'both', 'either', 'neither', 'more', 'most', 'less', 'least', 'much', 'many',
  'few', 'such', 'same', 'other', 'another', 'only', 'also', 'too', 'very', 'just', 'once', 'again',
  's', 't',
];
