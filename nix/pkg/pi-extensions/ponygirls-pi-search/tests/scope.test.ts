// A scope restricts both searches to the documents whose keys it lists.
import assert from 'node:assert/strict';
import test from 'node:test';
import { MAX_PAGE_LIMIT, type Scope } from '../src/index.ts';
import { EVERYWHERE, places, withIndex } from './support.ts';

const LARGE_SCOPE_KEYS = 20_000;
const DOCUMENTS_OUTSIDE = 500;
const FIRST_PAGE = { limit: MAX_PAGE_LIMIT, offset: 0 };
const keysOf = (...keys: string[]): Scope => ({ kind: 'keys', keys: new Set(keys) });

for (const place of places()) {
  test(`${place.name}: both searches answer within the scope only`, () => withIndex(place, (index) => {
    for (const key of ['a', 'b', 'c', 'd']) index.put({ key, digest: 'd', text: `shared Needle of ${key}` });
    index.put({ key: 'e', digest: 'd', text: 'nothing in common' });
    const literal = (scope: Scope): unknown => index.literalCandidates('Needle', scope);
    const words = (scope: Scope): string[] => index.words('needle shared', scope, FIRST_PAGE).hits.map((hit) => hit.key);
    assert.deepEqual(literal(EVERYWHERE), { kind: 'narrowed', keys: new Set(['a', 'b', 'c', 'd']) });
    assert.deepEqual(literal(keysOf('b', 'd', 'e', 'not indexed')), { kind: 'narrowed', keys: new Set(['b', 'd']) });
    assert.deepEqual(literal(keysOf('e')), { kind: 'narrowed', keys: new Set() });
    assert.deepEqual(literal(keysOf()), { kind: 'narrowed', keys: new Set() });
    assert.deepEqual(index.literalCandidates('Ne', keysOf('b')), { kind: 'unnarrowed' }, 'a scope does not make a short literal narrowable');
    assert.deepEqual(words(EVERYWHERE), ['a', 'b', 'c', 'd']);
    assert.deepEqual(words(keysOf('d', 'b', 'e', 'not indexed')), ['b', 'd']);
    assert.deepEqual(index.words('needle', keysOf('e'), FIRST_PAGE), { hits: [], total: 0 });
    assert.deepEqual(index.words('needle', keysOf(), FIRST_PAGE), { hits: [], total: 0 });
    assert.equal(index.words('needle', keysOf('a', 'c'), FIRST_PAGE).total, 2);
    const odd = 'tab\tquote" backslash\\ control\u0001 separator\u2028 astral🔑 replacement\ufffd';
    index.put({ key: odd, digest: 'd', text: 'shared Needle of an odd key' });
    assert.deepEqual(literal(keysOf(odd, 'a')), { kind: 'narrowed', keys: new Set([odd, 'a']) });
    assert.deepEqual(words(keysOf(odd)), [odd]);
  }));

  test(`${place.name}: a scope of ${LARGE_SCOPE_KEYS} keys`, () => withIndex(place, (index) => {
    const key = (number: number): string => `document "${number}" 🔑`;
    const marked = (number: number): boolean => number % 7 === 0;
    const total = LARGE_SCOPE_KEYS + DOCUMENTS_OUTSIDE;
    index.transaction(() => {
      for (let number = 0; number < total; number++) index.put({ key: key(number), digest: 'd', text: `common w${number}${marked(number) ? ' Needle-7' : ''}` });
    });
    // Every second document outside the scope stands before the scope's last key, so the scope is no range of keys.
    const inScope = (number: number): boolean => number < 2 * DOCUMENTS_OUTSIDE ? number % 2 === 0 : number < total;
    const numbers = Array.from({ length: total }, (_, number) => number).filter(inScope);
    assert.equal(numbers.length, LARGE_SCOPE_KEYS);
    const scope: Scope = { kind: 'keys', keys: new Set(numbers.map(key)) };
    assert.deepEqual(index.literalCandidates('Needle-7', scope), { kind: 'narrowed', keys: new Set(numbers.filter(marked).map(key)) });
    assert.equal(index.words('common', scope, FIRST_PAGE).total, LARGE_SCOPE_KEYS);
    assert.equal(index.words('common', EVERYWHERE, FIRST_PAGE).total, total);
    assert.equal(index.words('needle', scope, FIRST_PAGE).total, numbers.filter(marked).length);
    assert.deepEqual(index.words('w0', scope, FIRST_PAGE).hits.map((hit) => hit.key), [key(0)]);
    assert.deepEqual(index.words('w1', scope, FIRST_PAGE), { hits: [], total: 0 }, 'a document outside the scope');
    const lastPage = index.words('common', scope, { limit: MAX_PAGE_LIMIT, offset: LARGE_SCOPE_KEYS - 1 });
    assert.equal(lastPage.hits.length, 1);
    assert.ok(scope.keys.has(lastPage.hits[0]?.key as string));
  }));
}
