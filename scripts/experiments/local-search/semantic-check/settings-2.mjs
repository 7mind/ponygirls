/** What the addendum to the protocol fixes for the second check
 *  (docs/drafts/20261205-1815-local-search-engine/semantic-check-protocol-addendum.md), as constants. Everything
 *  it does not name is the first check's (settings.mjs). */
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));

/** The seed of everything the second check draws: its targets, the pairing of its controls, its bootstrap. */
export const SEED_2 = 20261206;

export const SET_P = 'set-p';
export const SET_R = 'set-r';
export const SETS = [SET_P, SET_R];
export const TARGETS_2_FILE = join(HERE, 'targets-2.json');
export const questionsFile2 = (set) => join(HERE, 'questions', `${set}.json`);

/** How many targets of each kind a set has: the held-out quotas of the first check. */
export const QUOTAS_2 = [
  { kind: 'prose', each: 24 },
  { kind: 'code', each: 24 },
  { kind: 'search', each: 16 },
  { kind: 'history', each: 16 },
  { kind: 'patch', each: 12 },
  { kind: 'listing', each: 8 },
];

/** A word of a question counts as shared with a chunk when it has at least this many UTF-16 units. */
export const SHARED_WORD_UNITS = 5;
/** A question of set R is one sentence of at most this many UTF-16 units. */
export const MAX_RECALL_QUESTION_UNITS = 300;
