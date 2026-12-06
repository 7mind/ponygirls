// The literal leg: the index may name a document too many, never one too few.
import assert from 'node:assert/strict';
import test from 'node:test';
import type { Scope } from '../src/index.ts';
import { MAX_LITERAL_UNITS } from '../src/index.ts';
import { MAX_LITERAL_TRIGRAMS } from '../src/literal.ts';
import { ALL_ALPHABETS, EVERYWHERE, Random, generatedText, places, withIndex, type AlphabetName } from './support.ts';

const TRIGRAM_CODE_POINTS = 3;
const codePoints = (text: string): number => Array.from(text).length;
/** A literal the trigram index must be able to narrow. */
const ordinary = (literal: string): boolean => literal.isWellFormed() && codePoints(literal) >= TRIGRAM_CODE_POINTS;

/** Documents of every kind of character: some drawn freely, some put together from shared fragments so that a
 *  literal occurs in several of them, and one that is empty. */
function generatedDocuments(random: Random): Map<string, string> {
  const kinds: AlphabetName[][] = [ALL_ALPHABETS, ['ascii', 'punctuation', 'whiteSpace'], ['cjk', 'astral', 'combining'], ['unpairedSurrogates', 'astral', 'ascii'], ['controls', 'jsonEscaped', 'special', 'ascii'], ['otherLetters', 'ascii']];
  const fragments = Array.from({ length: 60 }, () => generatedText(random, 2 + random.below(12), random.pick(kinds)));
  const documents = new Map<string, string>([['empty', '']]);
  for (let number = 0; number < 150; number++) documents.set(`free-${number}`, generatedText(random, random.below(200), random.pick(kinds)));
  for (let number = 0; number < 150; number++) {
    documents.set(`joined-${number}`, Array.from({ length: random.below(14) }, () => random.pick(fragments)).join(''));
  }
  return documents;
}

function generatedLiterals(random: Random, documents: ReadonlyMap<string, string>): string[] {
  const texts = [...documents.values()].filter((text) => text.length > 0);
  const literals = ['', 'zqxj-ABSENT-7f3k9q2w', '\u0000\u0000\u0000', 'abc\ud800', '\udc00abc'];
  for (let number = 0; number < 1200; number++) {
    const text = random.pick(texts);
    // Any units of a document: such a slice may begin or end inside a surrogate pair.
    const start = random.below(text.length);
    const inside = text.slice(start, start + 1 + random.below(12));
    literals.push(inside);
    // The same with one unit changed, which mostly occurs nowhere.
    const at = random.below(inside.length);
    literals.push(inside.slice(0, at) + generatedText(random, 1, ALL_ALPHABETS) + inside.slice(at + 1));
  }
  for (let number = 0; number < 300; number++) literals.push(generatedText(random, 1 + random.below(6), ALL_ALPHABETS));
  // Across the place where two documents' texts would meet: occurs only by accident.
  for (let number = 0; number < 100; number++) literals.push(random.pick(texts).slice(-4) + random.pick(texts).slice(0, 4));
  return literals;
}

for (const place of places()) {
  test(`${place.name}: a document that contains the literal is a candidate, or the answer is unnarrowed`, () => withIndex(place, (index) => {
    const random = new Random(458);
    const documents = generatedDocuments(random);
    index.transaction(() => { for (const [key, text] of documents) index.put({ key, digest: 'first', text }); });
    const keys = [...documents.keys()];
    const half: Scope = { kind: 'keys', keys: new Set([...keys.filter(() => random.below(2) === 0), 'not-indexed']) };
    const scopes: Scope[] = [EVERYWHERE, half];
    const seen = { contained: 0, narrowed: 0, unnarrowed: 0, ordinary: 0, leftOut: 0 };
    for (const literal of generatedLiterals(random, documents)) {
      for (const scope of scopes) {
        const inScope = keys.filter((key) => scope.kind === 'all' || (scope.kind === 'keys' && scope.keys.has(key)));
        const containing = inScope.filter((key) => (documents.get(key) as string).includes(literal));
        seen.contained += containing.length;
        const answer = index.literalCandidates(literal, scope);
        if (ordinary(literal)) {
          seen.ordinary++;
          assert.equal(answer.kind, 'narrowed', `an ordinary literal is narrowed: ${JSON.stringify(literal)}`);
        }
        if (answer.kind === 'unnarrowed') { seen.unnarrowed++; continue; }
        seen.narrowed++;
        for (const key of containing) assert.ok(answer.keys.has(key), `${key} contains ${JSON.stringify(literal)} and is no candidate`);
        for (const key of answer.keys) assert.ok(inScope.includes(key), `${key} is a candidate outside the scope`);
        assert.ok(answer.keys.size < inScope.length, `the answer for ${JSON.stringify(literal)} leaves no document out`);
        seen.leftOut += inScope.length - answer.keys.size;
      }
    }
    assert.ok(seen.contained > 1000 && seen.ordinary > 1000 && seen.unnarrowed > 100, `the generated literals exercise the cases: ${JSON.stringify(seen)}`);
  }));

  test(`${place.name}: the literal is matched with its case, and short or ill-formed literals are unnarrowed`, () => withIndex(place, (index) => {
    index.put({ key: 'capital', digest: 'd', text: 'Drawer 123' });
    index.put({ key: 'small', digest: 'd', text: 'drawer 123' });
    index.put({ key: 'other', digest: 'd', text: 'drawer 124' });
    index.put({ key: 'pair', digest: 'd', text: 'ab\ud83d\ude00' });
    index.put({ key: 'null', digest: 'd', text: 'ab\u0000cd' });
    assert.deepEqual(index.literalCandidates('Drawer 123', EVERYWHERE), { kind: 'narrowed', keys: new Set(['capital']) });
    assert.deepEqual(index.literalCandidates('drawer 12', EVERYWHERE), { kind: 'narrowed', keys: new Set(['small', 'other']) });
    assert.deepEqual(index.literalCandidates('drawer 125', EVERYWHERE), { kind: 'narrowed', keys: new Set() });
    assert.deepEqual(index.literalCandidates('', EVERYWHERE), { kind: 'unnarrowed' });
    assert.deepEqual(index.literalCandidates('dr', EVERYWHERE), { kind: 'unnarrowed' });
    assert.deepEqual(index.literalCandidates('😀😀', EVERYWHERE), { kind: 'unnarrowed' }, 'two code points in four units');
    assert.deepEqual(index.literalCandidates('ab\ud83d', EVERYWHERE), { kind: 'unnarrowed' }, 'half of a pair of the document');
    const withNull = index.literalCandidates('b\u0000c', EVERYWHERE);
    assert.ok(withNull.kind === 'unnarrowed' || withNull.keys.has('null'));
  }));

  test(`${place.name}: a literal longer than the trigrams asked still finds its document`, () => withIndex(place, (index) => {
    const random = new Random(459);
    const long = generatedText(random, 12 * MAX_LITERAL_TRIGRAMS, ['ascii', 'cjk', 'punctuation']);
    assert.ok(long.length <= MAX_LITERAL_UNITS);
    index.put({ key: 'holds', digest: 'd', text: `before ${long} after` });
    index.put({ key: 'differs', digest: 'd', text: `before ${long.slice(0, 100)} after` });
    assert.deepEqual(index.literalCandidates(long, EVERYWHERE), { kind: 'narrowed', keys: new Set(['holds']) });
    const within = Array.from(long).slice(3, 3 + 7 * MAX_LITERAL_TRIGRAMS + 5).join('');
    assert.deepEqual(index.literalCandidates(within, EVERYWHERE), { kind: 'narrowed', keys: new Set(['holds']) });
  }));

  test(`${place.name}: a literal at the bound is narrowed, and one unit above it is unnarrowed`, () => withIndex(place, (index) => {
    const random = new Random(461);
    const atBound = generatedText(random, MAX_LITERAL_UNITS, ['ascii', 'cjk', 'punctuation']);
    const above = `${atBound}x`;
    assert.deepEqual([atBound.length, above.length], [MAX_LITERAL_UNITS, MAX_LITERAL_UNITS + 1]);
    index.put({ key: 'holds', digest: 'd', text: `before ${above} after` });
    index.put({ key: 'other', digest: 'd', text: 'before and after' });
    assert.deepEqual(index.literalCandidates(atBound, EVERYWHERE), { kind: 'narrowed', keys: new Set(['holds']) });
    assert.deepEqual(index.literalCandidates(above, EVERYWHERE), { kind: 'unnarrowed' });
  }));
}
