/** A calendar date, or a date and time with its zone: the forms that the tool `recall` takes for its bounds. */
const DATE = /^\d{4}-\d{2}-\d{2}(T\d{2}:\d{2}(:\d{2}(\.\d+)?)?(Z|[+-]\d{2}:\d{2}))?$/;
const DAY_CHARACTERS = 'YYYY-MM-DD'.length;
export const DATE_FORMS = 'a date as YYYY-MM-DD, or a date and time with its zone as 2026-12-06T10:00:00Z';

/** The instant a bound names, in milliseconds: a date is its first instant in UTC. Null for any other text, also
 *  for a day that the calendar does not have. */
export function instantOf(value: string): number | null {
  if (!DATE.test(value)) return null;
  const instant = Date.parse(value);
  if (Number.isNaN(instant)) return null;
  const day = value.slice(0, DAY_CHARACTERS);
  // The parser alone takes 31 February for 3 March.
  return new Date(Date.parse(day)).toISOString().slice(0, DAY_CHARACTERS) === day ? instant : null;
}
