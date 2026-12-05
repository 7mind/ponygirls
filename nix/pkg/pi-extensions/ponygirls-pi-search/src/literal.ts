// What the trigram index is given and asked. FTS5's trigram tokenizer skips U+0000 in a text and a MATCH expression
// ends at one, and SQLite takes an unpaired surrogate as U+FFFD. Both are therefore written as U+FFFD on both sides.
// The replacement maps code point to code point, so a text that contains a literal still contains it afterwards:
// the index may name a document too many, never one too few.

const NULL_CHARACTER = '\u0000';
const REPLACEMENT_CHARACTER = '\ufffd';
const TRIGRAM_CODE_POINTS = 3;
const QUOTE = '"';
const ESCAPED_QUOTE = '""';
/** The longest literal the trigram index is asked for, in UTF-16 units. */
export const MAX_LITERAL_UNITS = 1024;
/** FTS5 parses a query in time that grows with the square of its terms; a long literal is asked by this many
 *  trigrams spread evenly over it. Fewer trigrams exclude fewer documents and lose none. */
export const MAX_LITERAL_TRIGRAMS = 64;

/** The form of a document's text that the trigram index tokenizes. */
export function literalForm(text: string): string {
  return text.toWellFormed().replaceAll(NULL_CHARACTER, REPLACEMENT_CHARACTER);
}

/** The FTS5 expression that every document containing `literal` matches, or null where the index is not asked or
 *  trigrams cannot say: a literal above the bound, one of fewer than three code points, and one with an unpaired
 *  surrogate, which may be half of a pair in the document and so part of another code point there. */
export function trigramExpression(literal: string): string | null {
  if (literal.length > MAX_LITERAL_UNITS || !literal.isWellFormed()) return null;
  const points = Array.from(literalForm(literal));
  const count = points.length - TRIGRAM_CODE_POINTS + 1;
  if (count < 1) return null;
  const step = Math.ceil(count / MAX_LITERAL_TRIGRAMS);
  const trigrams = new Set<string>();
  for (let at = 0; at < count; at += step) trigrams.add(points.slice(at, at + TRIGRAM_CODE_POINTS).join(''));
  return [...trigrams].map((trigram) => QUOTE + trigram.replaceAll(QUOTE, ESCAPED_QUOTE) + QUOTE).join(' AND ');
}
