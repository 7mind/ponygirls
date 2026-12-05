// The join of the two legs of a hybrid search by reciprocal rank.
import { RECIPROCAL_RANK_CONSTANT } from './settings.ts';

/** A chunk as a leg ranks it: the place of a chunk in a leg's answer is its rank less one. */
export interface LegHit { readonly key: string; readonly start: number; readonly length: number }
export interface JoinedHit { readonly key: string; readonly start: number; readonly length: number; readonly score: number }

const UTF8 = 'utf8';
const FIRST_RANK = 1;
/** No key can hold it, so it separates the parts of a chunk's name. */
const NAME_SEPARATOR = '\u0000';

function nameOf(hit: LegHit): string {
  return [hit.key, hit.start, hit.length].join(NAME_SEPARATOR);
}

/** The order of a joined answer: the higher score, then the key by code point, then the start. */
function inOrder(left: JoinedHit, right: JoinedHit): number {
  if (left.score !== right.score) return right.score - left.score;
  const keys = Buffer.compare(Buffer.from(left.key, UTF8), Buffer.from(right.key, UTF8));
  return keys !== 0 ? keys : left.start - right.start;
}

/** Joins the answers of the legs, each best first. A chunk's score is the sum, over the legs that returned it, of
 *  `1 / (RECIPROCAL_RANK_CONSTANT + rank)`, ranks from 1: a chunk that one leg alone returned has that leg's term
 *  alone. Higher scores first, equal ones by key, then start. */
export function joinedByReciprocalRank(legs: readonly (readonly LegHit[])[]): JoinedHit[] {
  const joined = new Map<string, JoinedHit>();
  for (const leg of legs) {
    leg.forEach((hit, place) => {
      const name = nameOf(hit);
      const term = 1 / (RECIPROCAL_RANK_CONSTANT + FIRST_RANK + place);
      const held = joined.get(name);
      joined.set(name, { key: hit.key, start: hit.start, length: hit.length, score: held === undefined ? term : held.score + term });
    });
  }
  return [...joined.values()].sort(inOrder);
}
