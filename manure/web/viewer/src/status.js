/**
 * The words for the state of a form over the values of an artifact (`EditSession.state`), the same in the viewer
 * and in a page's own status element. `tone` is the status dot of the design system: `ok`, `warn`, `run`, `idle`
 * or `danger`.
 */
import { SAVING, FAILED } from './session.js';

const MINUTE_MS = 60000;
/** The words of a state tell the age of the last save: whoever shows them tells them again this often. */
export const WORDS_REFRESH_MS = MINUTE_MS / 2;
const MINUTES_PER_HOUR = 60;
const HOURS_PER_DAY = 24;

// A code is text of an answer: a map, so that no code names a property every object has.
const REFUSALS = new Map([
  ['not-editable', 'Editing was closed: your changes were not saved'],
  ['rate-limited', 'Not saved: too many saves from this address, try again in a minute'],
  ['too-large', 'Not saved: the values are larger than one document may hold'],
  ['quota-exceeded', 'Not saved: the history of this document is full'],
  ['password-required', 'Not saved: your access ended, reload the page'],
  ['grant-required', 'Not saved: your access ended, reload the page'],
  ['not-found', 'Not saved: the document no longer exists'],
]);
// No answer, or the service's answer that it is unavailable: whether the edit was stored is not known. Saving again
// is safe, since an edit that changes nothing is not recorded.
const UNCONFIRMED = 'The save was not confirmed: Manure is unavailable, try again';
const UNCONFIRMED_CODE = 'unavailable';
const refused = code => `Not saved: Manure refused the change (${code})`;

/** "just now", "12 min ago", "3 h ago", "2 d ago": the age of an ISO time at `now` (milliseconds). */
export function ago(time, now) {
  const minutes = Math.floor(Math.max(0, now - Date.parse(time)) / MINUTE_MS);
  if (minutes < 1) return 'just now';
  if (minutes < MINUTES_PER_HOUR) return `${minutes} min ago`;
  const hours = Math.floor(minutes / MINUTES_PER_HOUR);
  return hours < HOURS_PER_DAY ? `${hours} h ago` : `${Math.floor(hours / HOURS_PER_DAY)} d ago`;
}

export function describeState(state, now) {
  const { phase, error, editable, revision, updatedAt, unsaved } = state;
  if (phase === SAVING) return { tone: 'run', text: 'Saving…' };
  if (phase === FAILED) return { tone: 'danger', text: REFUSALS.get(error) ?? (error === UNCONFIRMED_CODE ? UNCONFIRMED : refused(error)) };
  if (!editable) return { tone: 'idle', text: revision > 0 ? `Revision ${revision} · the answers can be read, not changed` : 'Nothing was entered' };
  if (unsaved.length > 0) return { tone: 'warn', text: `${unsaved.length} unsaved change${unsaved.length === 1 ? '' : 's'}` };
  if (revision === 0) return { tone: 'idle', text: 'Nothing saved yet' };
  return { tone: 'ok', text: `Revision ${revision} · last saved ${ago(updatedAt, now)}` };
}
