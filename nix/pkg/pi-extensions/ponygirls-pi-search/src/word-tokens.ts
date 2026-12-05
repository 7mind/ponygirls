import { SearchRefusal } from './errors.ts';
import { parts, runs, words } from './word-rule.ts';

/** The longest word that is indexed or asked, in bytes of UTF-8. */
export const MAX_WORD_BYTES = 255;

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

/** The body of a chunk's row in the word index: the words of the chunk and the words of its spaced form, each as
 *  often as the list that holds it more often does, without the words above the limit. The tokens are sorted: FTS5
 *  keeps the place of every token of a row, and in the order of the text that would be a copy of the chunk's words. */
export function indexBody(chunk: string): string {
  const plain = words(chunk).filter(withinLimit).sort();
  const cut = parts(chunk).filter(withinLimit).sort();
  const tokens: string[] = [];
  for (let left = 0, right = 0; left < plain.length || right < cut.length;) {
    const word = plain[left];
    const part = cut[right];
    if (word !== undefined && (part === undefined || word <= part)) {
      tokens.push(word);
      left++;
      if (word === part) right++;
    } else if (part !== undefined) {
      tokens.push(part);
      right++;
    }
  }
  return encoded(tokens);
}

/** The FTS5 expression of a query: every run of word characters, as written, is required; a run whose parts differ
 *  from its words is asked as all of its words or all of its parts. */
export function wordExpression(query: string): string {
  const asked = runs(query).map(formsOf);
  if (asked.length === 0) throw new SearchRefusal({ kind: 'no-word' });
  return asked.map((forms) => forms.parts === null ? allOf(forms.words) : `(${allOf(forms.words)} OR ${allOf(forms.parts)})`).join(' AND ');
}

function allOf(required: readonly string[]): string {
  return `(${required.map(term).join(' AND ')})`;
}

function term(word: string): string {
  if (!withinLimit(word)) throw new SearchRefusal({ kind: 'word-too-long', bytes: Buffer.byteLength(word, UTF8), limit: MAX_WORD_BYTES });
  return `"${encoded([word])}"`;
}
