import { SearchRefusal } from './errors.ts';
import { runs, spaced, words } from './word-rule.ts';

/** The longest word that is indexed or asked, in bytes of UTF-8. */
export const MAX_WORD_BYTES = 255;
/** The most words one query may ask for, compounds and their parts counted: FTS5 parses a query in time that grows
 *  with the square of its terms. */
export const MAX_QUERY_WORDS = 256;

const UTF8 = 'utf8';
const HEXADECIMAL = 'hex';
const SPACE = ' ';
const SPACE_IN_HEXADECIMAL = '20';
/** A run of ASCII small letters and digits: the fold leaves it as it is and it has no change of case, so it is its
 *  own only word. Most runs of most texts are such, and this spares them the rule's Unicode tables. */
const PLAIN_RUN = /^[a-z0-9]+$/;

/** What one run of word characters gives: its words, and its parts where they are other words. */
interface RunForms { readonly words: readonly string[]; readonly parts: readonly string[] | null }

function formsOf(run: string): RunForms {
  if (PLAIN_RUN.test(run)) return { words: [run], parts: null };
  const compound = words(run);
  const cased = spaced(run);
  if (cased === run) return { words: compound, parts: null };
  const cut = words(cased);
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

/** The body of a chunk's row in the word index: of each run its words and, where they differ, its parts. A word
 *  above the limit is left out. */
export function indexBody(chunk: string): string {
  const tokens: string[] = [];
  for (const run of runs(chunk)) {
    const forms = formsOf(run);
    for (const word of forms.words) if (withinLimit(word)) tokens.push(word);
    if (forms.parts !== null) for (const word of forms.parts) if (withinLimit(word)) tokens.push(word);
  }
  return encoded(tokens);
}

/** The FTS5 expression of a query: every run is required; a run whose parts differ from its words is asked as all
 *  of its words or all of its parts. */
export function wordExpression(query: string): string {
  const asked = runs(query).map(formsOf);
  if (asked.length === 0) throw new SearchRefusal({ kind: 'no-word' });
  const count = asked.reduce((sum, forms) => sum + forms.words.length + (forms.parts === null ? 0 : forms.parts.length), 0);
  if (count > MAX_QUERY_WORDS) throw new SearchRefusal({ kind: 'too-many-words', words: count, limit: MAX_QUERY_WORDS });
  return asked.map((forms) => forms.parts === null ? allOf(forms.words) : `(${allOf(forms.words)} OR ${allOf(forms.parts)})`).join(' AND ');
}

function allOf(required: readonly string[]): string {
  return `(${required.map(term).join(' AND ')})`;
}

function term(word: string): string {
  if (!withinLimit(word)) throw new SearchRefusal({ kind: 'word-too-long', bytes: Buffer.byteLength(word, UTF8), limit: MAX_WORD_BYTES });
  return `"${encoded([word])}"`;
}
