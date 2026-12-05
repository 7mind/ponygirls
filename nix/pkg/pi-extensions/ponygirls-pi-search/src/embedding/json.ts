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

function revived(_key: string, value: unknown, context: ParseContext): unknown {
  if (typeof value === 'number') {
    if (context.source === undefined) throw new Error('this runtime gives no source text of a JSON number');
    return new JsonNumber(context.source);
  }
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
