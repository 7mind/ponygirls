/** A number of a JSON document as the document writes it: `4`, `4.0` and `4e0` are three of them. */
export class JsonNumber {
  readonly source: string;
  constructor(source: string) { this.source = source; }
}

/** An object of a JSON document. Of a member written twice the last one is held. */
export class JsonObject {
  readonly members: ReadonlyMap<string, JsonValue>;
  constructor(members: ReadonlyMap<string, JsonValue>) { this.members = members; }
}

export type JsonValue = null | boolean | string | JsonNumber | JsonObject | readonly JsonValue[];

export type JsonReading = { readonly kind: 'value'; readonly value: JsonValue } | { readonly kind: 'not-json' };

interface ParseContext { readonly source?: string }
type SourceReviver = (key: string, value: unknown, context: ParseContext) => unknown;
// The third argument of a reviver (the source text of a primitive value) is in Node 22 and later; the type
// declarations in use do not have it yet.
const parseWithSource = JSON.parse as (text: string, reviver: SourceReviver) => unknown;

function asWritten(context: ParseContext): JsonNumber {
  if (context.source === undefined) throw new Error('this runtime gives no source text of a JSON number');
  return new JsonNumber(context.source);
}

function revived(_key: string, value: unknown, context: ParseContext): unknown {
  if (typeof value === 'number') return asWritten(context);
  if (typeof value === 'object' && value !== null && !Array.isArray(value)) {
    return new JsonObject(new Map(Object.entries(value)));
  }
  return value;
}

/** Reads a JSON document, keeping every number as it is written. */
export function readJson(text: string): JsonReading {
  try {
    return { kind: 'value', value: parseWithSource(text, revived) as JsonValue };
  } catch (error) {
    if (error instanceof SyntaxError || error instanceof RangeError) return { kind: 'not-json' };
    throw error;
  }
}

/** Reads a JSON document as `JSON.parse` does, except that a number that is the member `name` of an object is kept
 *  as it is written. Throws what `JSON.parse` throws. */
export function parseKeepingNumbersOf(text: string, name: string): unknown {
  return parseWithSource(text, (key, value, context) => (key === name && typeof value === 'number' ? asWritten(context) : value));
}

const JSON_NUMBER = /^(-?)([0-9]+)(?:\.([0-9]+))?(?:[eE]([+-]?[0-9]+))?$/;
const LEADING_ZEROS = /^0+/;
const TRAILING_ZEROS = /0+$/;
const MAX_INT32 = 2147483647;
const MIN_INT32 = -2147483648;
const MAX_INT32_DIGITS = 10;

/** The value of a number that is, exactly as it is written, a whole number of 32 bits (`1`, `1.0`, `10e-1`); null
 *  for every other one. A 64-bit float would take `1e-400` for 0. */
export function wholeValue(number: JsonNumber): number | null {
  const written = JSON_NUMBER.exec(number.source);
  if (written === null) throw new Error('not the source text of a JSON number');
  const [, sign, integer, fraction, exponent] = written;
  const fractionDigits = fraction === undefined ? '' : fraction;
  const digits = `${integer}${fractionDigits}`.replace(LEADING_ZEROS, '');
  if (digits.length === 0) return 0;
  const significant = digits.replace(TRAILING_ZEROS, '');
  // The value is `significant` times ten to the power of `power`; an exponent beyond every float is an infinity here.
  const power = (exponent === undefined ? 0 : Number(exponent)) - fractionDigits.length + (digits.length - significant.length);
  if (power < 0 || significant.length + power > MAX_INT32_DIGITS) return null;
  const value = Number(`${sign}${significant}${'0'.repeat(power)}`);
  return value >= MIN_INT32 && value <= MAX_INT32 ? value : null;
}
