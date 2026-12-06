import { SearchRefusal } from './errors.ts';
import { parts, runs, words } from './word-rule.ts';

/** The longest word that is indexed or asked, in bytes of UTF-8. */
export const MAX_WORD_BYTES = 255;
/** The longest query, in UTF-16 units. FTS5 parses a query in time that grows with the square of its terms. */
export const MAX_QUERY_UNITS = 1024;

const UTF8 = 'utf8';
const HEXADECIMAL = 'hex';
const SPACE = ' ';
const SPACE_IN_HEXADECIMAL = '20';

/** What one run of word characters of a query asks for: its words, and its parts where they are other words. */
interface RunForms { readonly words: readonly string[]; readonly parts: readonly string[] | null }

function formsOf(run: string): RunForms {
  const compound = words(run);
  const cut = parts(run);
  const same = cut.length === compound.length && cut.every((part, index) => part === compound[index]);
  return { words: compound, parts: same ? null : cut };
}

/** Words as FTS5 gets them: each as the hexadecimal digits of its UTF-8 bytes, with spaces between. The `ascii`
 *  tokenizer keeps a run of such digits whole and unchanged, so the word rule alone decides what a token is. No
 *  byte of a word is below 0x30, so the digits `20` occur only where a space was encoded. */
function encoded(tokens: readonly string[]): string {
  return Buffer.from(tokens.join(SPACE), UTF8).toString(HEXADECIMAL).replaceAll(SPACE_IN_HEXADECIMAL, SPACE);
}

/** A UTF-16 unit is at most this many bytes of UTF-8, so a short word needs no count of its bytes. */
const MAX_BYTES_OF_UNIT = 3;

function withinLimit(word: string): boolean {
  return word.length * MAX_BYTES_OF_UNIT <= MAX_WORD_BYTES || Buffer.byteLength(word, UTF8) <= MAX_WORD_BYTES;
}

/** The body of a chunk's row in the word index: the words of the chunk, then the words of its spaced form, without
 *  the words above the limit. */
export function indexBody(chunk: string): string {
  return encoded([...words(chunk), ...parts(chunk)].filter(withinLimit));
}

/** The FTS5 expression of a query: every run of word characters, as written, is required; a run whose parts differ
 *  from its words is asked as all of its words or all of its parts. */
export function wordExpression(query: string): string {
  if (query.length > MAX_QUERY_UNITS) throw new SearchRefusal({ kind: 'query-too-long', units: query.length, limit: MAX_QUERY_UNITS });
  const asked = runs(query).map(formsOf);
  if (asked.length === 0) throw new SearchRefusal({ kind: 'no-word' });
  return asked.map((forms) => forms.parts === null ? allOf(forms.words) : `(${allOf(forms.words)} OR ${allOf(forms.parts)})`).join(' AND ');
}

/** The FTS5 expression of a query for a ranking by any of its words: the words of every run of word characters,
 *  and the parts of a run where they are other words, each once, any of them enough. The refusals are those of
 *  `wordExpression`. */
export function anyWordExpression(query: string): string {
  if (query.length > MAX_QUERY_UNITS) throw new SearchRefusal({ kind: 'query-too-long', units: query.length, limit: MAX_QUERY_UNITS });
  const asked = runs(query).map(formsOf);
  if (asked.length === 0) throw new SearchRefusal({ kind: 'no-word' });
  // A word that is asked twice is one term: BM25 adds up the terms of an expression, and would count it twice.
  const distinct = new Set(asked.flatMap((forms) => forms.parts === null ? forms.words : [...forms.words, ...forms.parts]));
  return [...distinct].map(term).join(' OR ');
}

function allOf(required: readonly string[]): string {
  return `(${required.map(term).join(' AND ')})`;
}

function term(word: string): string {
  if (!withinLimit(word)) throw new SearchRefusal({ kind: 'word-too-long', bytes: Buffer.byteLength(word, UTF8), limit: MAX_WORD_BYTES });
  return `"${encoded([word])}"`;
}
