/** A calendar date, or a date and time with its zone: the forms that the tool `recall` takes for its bounds. */
const DATE = /^\d{4}-\d{2}-\d{2}(T\d{2}:\d{2}(:\d{2}(\.\d+)?)?(Z|[+-]\d{2}:\d{2}))?$/;
const DAY_CHARACTERS = 'YYYY-MM-DD'.length;
/** The digits of a second's fraction that a millisecond holds; a time can be written with more. */
const MILLISECOND_DIGITS = 3;
const FRACTION = /(T[^.]*\.)(\d+)/;
export const DATE_FORMS = 'a date as YYYY-MM-DD, or a date and time with its zone as 2026-12-06T10:00:00Z';

/** A point in time as exactly as it was written: whole milliseconds, and the digits that the text has beyond
 *  them, without the zeros at their end: `''` for a whole millisecond, `'1'` for a tenth of one more. */
export interface Instant { readonly milliseconds: number; readonly beyond: string }
const ZEROS_AT_THE_END = /0+$/;

/** The instant a text of a time names, or null where the language's parser reads none in it. */
export function stampOf(value: string): Instant | null {
  const fraction = FRACTION.exec(value);
  const digits = fraction === null || fraction[2] === undefined ? '' : fraction[2];
  // The parser drops what a millisecond does not hold; it is kept apart, so that two times order as written.
  const milliseconds = Date.parse(digits.length > MILLISECOND_DIGITS ? value.replace(FRACTION, `$1${digits.slice(0, MILLISECOND_DIGITS)}`) : value);
  if (Number.isNaN(milliseconds)) return null;
  return { milliseconds, beyond: digits.slice(MILLISECOND_DIGITS).replace(ZEROS_AT_THE_END, '') };
}

/** The instant a bound names: a date is its first instant in UTC. Null for any other text than the forms above,
 *  also for a day that the calendar does not have. */
export function instantOf(value: string): Instant | null {
  if (!DATE.test(value)) return null;
  const instant = stampOf(value);
  if (instant === null) return null;
  const day = value.slice(0, DAY_CHARACTERS);
  // The parser alone takes 31 February for 3 March.
  return new Date(Date.parse(day)).toISOString().slice(0, DAY_CHARACTERS) === day ? instant : null;
}

/** Below zero where `a` is earlier than `b`, zero where they are one instant. */
export function compareInstants(a: Instant, b: Instant): number {
  // Digits after a point order as texts do: no digit is lost, however many there are.
  return a.milliseconds - b.milliseconds || (a.beyond < b.beyond ? -1 : a.beyond > b.beyond ? 1 : 0);
}
