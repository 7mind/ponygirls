// The chunk rule, held to a plain statement of it that shares no code with the implementation.
import assert from 'node:assert/strict';
import test from 'node:test';
import { MAX_CHUNK_BYTES, chunksOf } from '../src/chunks.ts';
import { wordCharacter } from '../src/word-rule.ts';
import { ALL_ALPHABETS, Random, generatedText, type AlphabetName } from './support.ts';

const WHITE_SPACE = /^\p{White_Space}$/u;
const isHigh = (unit: number): boolean => unit >= 0xd800 && unit < 0xdc00;
const isLow = (unit: number): boolean => unit >= 0xdc00 && unit < 0xe000;
const insidePair = (text: string, at: number): boolean => at > 0 && at < text.length && isHigh(text.charCodeAt(at - 1)) && isLow(text.charCodeAt(at));
/** Node encodes an unpaired surrogate as the three bytes of U+FFFD. */
const bytesOf = (text: string): number => Buffer.byteLength(text, 'utf8');
/** The code point that ends at `at`, and the one that starts there. */
const before = (text: string, at: number): string => insidePair(text, at - 1) ? text.slice(at - 2, at) : text.slice(at - 1, at);
const after = (text: string, at: number): string => insidePair(text, at + 1) ? text.slice(at, at + 2) : text.slice(at, at + 1);
const isWord = (codePoint: string): boolean => wordCharacter(codePoint.codePointAt(0) as number);

/** The cut the rule asks for when the text from `start` does not fit: every place within the limit is tried. */
function expectedCut(text: string, start: number): number {
  const lastOf = { lineFeed: -1, whiteSpace: -1, wordEdge: -1, codePoints: -1 };
  for (let at = start + 1; at < text.length && bytesOf(text.slice(start, at)) <= MAX_CHUNK_BYTES; at++) {
    if (insidePair(text, at)) continue;
    lastOf.codePoints = at;
    if (text[at - 1] === '\n') lastOf.lineFeed = at;
    if (WHITE_SPACE.test(text[at - 1] as string)) lastOf.whiteSpace = at;
    if (isWord(before(text, at)) !== isWord(after(text, at))) lastOf.wordEdge = at;
  }
  for (const place of [lastOf.lineFeed, lastOf.whiteSpace, lastOf.wordEdge, lastOf.codePoints]) if (place >= 0) return place;
  throw new Error('no cut is possible');
}

function assertChunkedByTheRule(text: string): void {
  const chunks = chunksOf(text);
  let at = 0;
  for (const chunk of chunks) {
    assert.equal(chunk.start, at, 'a chunk starts where the one before ended');
    assert.ok(chunk.length > 0, 'a chunk is not empty');
    const end = chunk.start + chunk.length;
    assert.ok(bytesOf(text.slice(chunk.start, end)) <= MAX_CHUNK_BYTES, 'a chunk is within the byte limit');
    assert.ok(!insidePair(text, end), 'a chunk does not end inside a surrogate pair');
    if (end < text.length) {
      assert.ok(bytesOf(text.slice(chunk.start)) > MAX_CHUNK_BYTES, 'a cut is made only where the rest does not fit');
      assert.equal(end, expectedCut(text, chunk.start), `the cut after ${chunk.start}`);
    }
    at = end;
  }
  assert.equal(at, text.length, 'the chunks cover the text');
}

test('an empty text has no chunk, and a text within the limit is one chunk', () => {
  assert.deepEqual(chunksOf(''), []);
  assert.deepEqual(chunksOf('a'), [{ start: 0, length: 1 }]);
  const full = 'é'.repeat(MAX_CHUNK_BYTES / 2);
  assert.deepEqual(chunksOf(full), [{ start: 0, length: full.length }]);
  assert.deepEqual(chunksOf(`${full}a`), [{ start: 0, length: full.length }, { start: full.length, length: 1 }]);
});

test('the cut is the last line feed, else the last white space, else the last word edge, else the last code point within the limit', () => {
  const filler = 'x'.repeat(MAX_CHUNK_BYTES);
  const firstChunk = (text: string): string => { const [first] = chunksOf(text); assert.ok(first !== undefined); return text.slice(0, first.length); };
  assert.equal(firstChunk(`ab\ncd ef gh.ij\nkl mn-${filler}`), 'ab\ncd ef gh.ij\n', 'a line feed wins over later white space and word edges');
  assert.equal(firstChunk(`ab cd\u00a0ef-gh ${filler}`), 'ab cd\u00a0ef-gh ', 'white space wins over a later word edge');
  assert.equal(firstChunk(`ab-cd.${filler}`), 'ab-cd.', 'a word edge: before a word');
  assert.equal(firstChunk(`${'x'.repeat(100)}${'-'.repeat(MAX_CHUNK_BYTES)}`), 'x'.repeat(100), 'a word edge: after a word');
  assert.equal(firstChunk(`${filler}yz`), filler, 'between two code points when nothing else is there');
  assert.equal(firstChunk(`${'x'.repeat(MAX_CHUNK_BYTES - 1)}\n${filler}`), `${'x'.repeat(MAX_CHUNK_BYTES - 1)}\n`, 'a line feed that is the last byte within the limit');
  assert.equal(firstChunk(`${'x'.repeat(MAX_CHUNK_BYTES)}\n${filler}`), filler, 'a line feed beyond the limit does not count');
  assert.equal(firstChunk(`${'x'.repeat(MAX_CHUNK_BYTES)}-${filler}`), filler, 'a word edge exactly at the limit');
});

test('a chunk never ends inside a surrogate pair, and counts bytes, not units', () => {
  const emoji = '😀';
  const text = `x${emoji.repeat(MAX_CHUNK_BYTES)}`;
  const chunks = chunksOf(text);
  assert.deepEqual(chunks[0], { start: 0, length: 1 }, 'the letter and the first emoji are a word edge');
  assert.deepEqual(chunks[1], { start: 1, length: MAX_CHUNK_BYTES / 4 * 2 }, 'then as many whole pairs as fit');
  assertChunkedByTheRule(text);
  assertChunkedByTheRule(`xyz${emoji.repeat(MAX_CHUNK_BYTES)}`.slice(0, -1));
  const cjk = '語'.repeat(MAX_CHUNK_BYTES);
  assert.equal(chunksOf(cjk)[0]?.length, Math.floor(MAX_CHUNK_BYTES / 3));
  assertChunkedByTheRule(cjk);
  assertChunkedByTheRule('\ud83d'.repeat(MAX_CHUNK_BYTES) + '\ude00'.repeat(MAX_CHUNK_BYTES));
});

test('generated texts of every kind are chunked by the rule', () => {
  const random = new Random(20261205);
  const kinds: AlphabetName[][] = [
    ALL_ALPHABETS,
    ['ascii'], ['ascii', 'punctuation'], ['ascii', 'whiteSpace'], ['punctuation'], ['cjk'], ['astral'], ['unpairedSurrogates', 'astral'],
    ['ascii', 'combining', 'otherLetters'], ['controls', 'special', 'jsonEscaped'], ['astral', 'punctuation', 'cjk'],
  ];
  let cuts = 0;
  for (let round = 0; round < 6; round++) {
    for (const kind of kinds) {
      const text = generatedText(random, 3000 + random.below(6000), kind);
      assertChunkedByTheRule(text);
      cuts += chunksOf(text).length - 1;
    }
  }
  assert.ok(cuts > 100, 'the generated texts were long enough to be cut');
});
