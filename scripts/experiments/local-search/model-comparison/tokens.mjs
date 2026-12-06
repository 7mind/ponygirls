/**
 * How a gold token is looked for in a text: the one normalisation of the checker of the questions and of the
 * scorer. A token is held where it stands in the normalised text and neither neighbour is a letter, a digit, an
 * underscore or a hyphen, so `12` is not held by `112` and `pi-search` not by `pi-search-hub`.
 */

const DROPPED = /[`*"'\u2018\u2019\u201c\u201d]/gu;
const JOINING = /[\p{L}\p{N}_-]/u;
/** A comma that groups the digits of a number: 185,398 is 185398. */
const DIGIT_GROUPING = /(?<=\d),(?=\d{3}(?!\d))/gu;

/** Compatibility form, lower case, without quotation marks, backticks, asterisks and the commas that group digits, white space as one space. */
export function normalised(text) {
  return text.normalize('NFKC').toLowerCase().replace(DROPPED, '').replace(DIGIT_GROUPING, '').replace(/\s+/gu, ' ').trim();
}

/** Whether `text` holds `token` as a whole token, both normalised here. */
export function holdsToken(text, token) {
  return holdsNormalised(normalised(text), normalised(token));
}

/** As `holdsToken`, of a text and a token that are normalised already: for a caller that looks into many texts. */
export function holdsNormalised(within, wanted) {
  if (wanted.length === 0) throw new Error('an empty token');
  for (let at = within.indexOf(wanted); at >= 0; at = within.indexOf(wanted, at + 1)) {
    const before = at === 0 ? '' : String.fromCodePoint(within.codePointAt(at - 1 - (isLowSurrogate(within, at - 1) ? 1 : 0)));
    const afterAt = at + wanted.length;
    const after = afterAt >= within.length ? '' : String.fromCodePoint(within.codePointAt(afterAt));
    if (!JOINING.test(before) && !JOINING.test(after)) return true;
  }
  return false;
}

function isLowSurrogate(text, at) {
  const unit = text.charCodeAt(at);
  return at > 0 && unit >= 0xdc00 && unit <= 0xdfff;
}
