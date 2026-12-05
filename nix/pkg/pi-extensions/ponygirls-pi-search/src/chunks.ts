/** The longest chunk, in bytes of UTF-8. An unpaired surrogate counts three bytes, as U+FFFD does. */
export const MAX_CHUNK_BYTES = 2048;

/** A chunk of a text, in UTF-16 units of that text. */
export interface Chunk { readonly start: number; readonly length: number }

const LINE_FEED = '\n';
const ONE_BYTE_BELOW = 0x80;
const TWO_BYTES_BELOW = 0x800;
const HIGH_SURROGATE_FROM = 0xd800;
const LOW_SURROGATE_FROM = 0xdc00;
const SURROGATE_BELOW = 0xe000;
const PAIR_UNITS = 2;
const PAIR_BYTES = 4;
/** Everything up to and including the last white space character. */
const THROUGH_LAST_WHITE_SPACE = /^[^]*\p{White_Space}/u;
/** Everything up to the last place where a word character and another code point meet. */
const UP_TO_LAST_WORD_EDGE = /^[^]*(?:(?<=[\p{Alphabetic}\p{Nd}])(?=[^\p{Alphabetic}\p{Nd}])|(?<=[^\p{Alphabetic}\p{Nd}])(?=[\p{Alphabetic}\p{Nd}]))/u;

/** Cuts `text` into chunks that cover it without gap or overlap, each at most MAX_CHUNK_BYTES and none ending
 *  inside a surrogate pair. Where the rest does not fit, the cut is the last possible one of the first kind that
 *  exists within the limit: after a line feed, after white space, between a word character and another code point,
 *  between two code points. */
export function chunksOf(text: string): Chunk[] {
  const chunks: Chunk[] = [];
  for (let start = 0; start < text.length;) {
    const end = cut(text, start);
    chunks.push({ start, length: end - start });
    start = end;
  }
  return chunks;
}

function cut(text: string, start: number): number {
  const fit = fittingEnd(text, start);
  if (fit === text.length) return fit;
  const window = text.slice(start, fit);
  const lineFeed = window.lastIndexOf(LINE_FEED);
  if (lineFeed >= 0) return start + lineFeed + 1;
  const whiteSpace = THROUGH_LAST_WHITE_SPACE.exec(window);
  if (whiteSpace !== null) return start + whiteSpace[0].length;
  // The code point after the fit takes part: the fit itself may be a word edge.
  const wordEdge = UP_TO_LAST_WORD_EDGE.exec(text.slice(start, fit + unitsAt(text, fit)));
  if (wordEdge !== null) return start + wordEdge[0].length;
  return fit;
}

/** The end of the longest run of whole code points from `start` that fits the byte limit. */
function fittingEnd(text: string, start: number): number {
  let end = start;
  for (let bytes = 0; end < text.length;) {
    const units = unitsAt(text, end);
    bytes += units === PAIR_UNITS ? PAIR_BYTES : utf8BytesOfUnit(text.charCodeAt(end));
    if (bytes > MAX_CHUNK_BYTES) break;
    end += units;
  }
  return end;
}

/** The UTF-16 units of the code point at `index`: two for a surrogate pair, one otherwise. */
function unitsAt(text: string, index: number): number {
  const unit = text.charCodeAt(index);
  if (unit < HIGH_SURROGATE_FROM || unit >= LOW_SURROGATE_FROM || index + 1 >= text.length) return 1;
  const next = text.charCodeAt(index + 1);
  return next >= LOW_SURROGATE_FROM && next < SURROGATE_BELOW ? PAIR_UNITS : 1;
}

function utf8BytesOfUnit(unit: number): number {
  return unit < ONE_BYTE_BELOW ? 1 : unit < TWO_BYTES_BELOW ? 2 : 3;
}
