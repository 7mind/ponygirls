// The word rule of chronicle.WordRule (docs/drafts/20261204-2000-chronicle-word-search-spec.md, section 2), on the
// Unicode tables of the running Node. The index and the query cut text with these functions and no others.

const WORD_CHARACTER = /^[\p{Alphabetic}\p{Nd}]$/u;
const WORD_RUN = /[\p{Alphabetic}\p{Nd}]+/gu;
/** R3: after a small letter or a digit before a capital, and before the last of several capitals that a small letter follows. */
const CHANGE_OF_CASE = /(?<=[\p{Lowercase}\p{Nd}])(?=\p{Uppercase})|(?<=\p{Uppercase})(?=\p{Uppercase}\p{Lowercase})/gu;
const SPACE = ' ';

/** Whether a code point belongs to a word: it is Alphabetic or of general category Nd. An unpaired surrogate does not. */
export function wordCharacter(codePoint: number): boolean {
  return WORD_CHARACTER.test(String.fromCodePoint(codePoint));
}

/** The lowercase of the Unicode Standard without a language: one code point each, two for U+0130, and a capital
 *  sigma as the final small sigma where the standard's condition Final_Sigma holds in `text`. */
export function fold(text: string): string {
  return text.toLowerCase();
}

/** The longest runs of word characters of `text`, as written. */
export function runs(text: string): string[] {
  return text.match(WORD_RUN) ?? [];
}

/** `text` with a space at each change of case (R3). A space is only ever put between two word characters. */
export function spaced(text: string): string {
  return text.replace(CHANGE_OF_CASE, SPACE);
}

/** The words of `text`. Each run is folded on its own, so that a run gives the same words wherever it stands: in a
 *  chunk, in a query, beside any punctuation. The fold can end a word inside a run (U+0130 folds to `i` and a
 *  combining dot, which is no word character), hence the second cut. */
export function words(text: string): string[] {
  return runs(text).flatMap((run) => runs(fold(run)));
}

/** The parts of `text`: the words of its spaced form. */
export function parts(text: string): string[] {
  return words(spaced(text));
}
