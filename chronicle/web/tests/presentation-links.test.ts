// Specified contracts. Behavioral-Active Blackbox / Atomic; the switch rendered in the two views is checked in shell.mjs.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { EXPRESSION_PARAM, NO_PARAMS, RouteParams, parseFragment, presentationLinks, type Route } from '../src/router.ts';
function route(link: string): Route {
  const fragment = parseFragment(link);
  if (fragment.kind !== 'route') throw new Error(`not a route: ${link}`);
  return fragment.route;
}
// Archive's own retained parameters: a manual column order that replaced relevance, and an earlier expression of its own.
const ORDER: readonly (readonly [string, string])[] = [['dir', 'Asc'], ['rel', '0'], ['sort', 'Title']];
const ARCHIVE_OWN = new RouteParams([...ORDER, [EXPRESSION_PARAM, 'branch:"main"']]);
const EXPRESSIONS: readonly (readonly [string, string])[] = [
  ['a plain word', 'migration'],
  ['adjacent words', 'lock timeout'],
  ['quotes', 'project:"Project 1" AND "claim order"'],
  ['OR and NOT in a group', '(tag:"flaky" OR NOT branch:"main") AND retry'],
  ['a mode directive', '(A OR B) mode:lexical'],
  ['characters with a meaning in an address', 'a&b=c+d #1 100% ?x /y \\"z\\" {k}'],
  ['an escaped quote and a percent escape as text', '"say \\"hi\\"" %20 %zz'],
  ['text outside ASCII and outside the BMP', 'café 猫🦄 naïve'],
  ['outer and repeated spaces', '  two  spaces  '],
];
test('BA: List is Archive\'s route with its own order and only the expression replaced; Cards is Search\'s route with the expression; both carry it character for character', () => {
  for (const [name, expression] of EXPRESSIONS) {
    const links = presentationLinks(ARCHIVE_OWN, expression), list = route(links.list), cards = route(links.cards);
    assert.equal(list.view, 'archive', name); assert.equal(cards.view, 'search', name);
    assert.deepEqual(list.params.entries(), new RouteParams([...ORDER, [EXPRESSION_PARAM, expression]]).entries(), `${name}: Archive keeps its order and gets the expression`);
    assert.deepEqual(cards.params.entries(), [[EXPRESSION_PARAM, expression]], `${name}: Search gets the expression and nothing else`);
    assert.equal(list.params.get(EXPRESSION_PARAM), expression, name); assert.equal(cards.params.get(EXPRESSION_PARAM), expression, name);
    assert.deepEqual(presentationLinks(list.params, cards.params.get(EXPRESSION_PARAM)), links, `${name}: the links of the target view are the same`);
  }
});
test('BA: without an applied expression the links carry none, and List still carries Archive\'s own order', () => {
  for (const none of [null, '']) {
    assert.deepEqual(presentationLinks(ARCHIVE_OWN, none), { list: '#/archive?dir=Asc&rel=0&sort=Title', cards: '#/search' });
    assert.deepEqual(presentationLinks(NO_PARAMS, none), { list: '#/archive', cards: '#/search' });
  }
});
test('BA: the links are the addresses of the existing routes', () => {
  assert.deepEqual(presentationLinks(NO_PARAMS, 'mode:semantic source'), { list: '#/archive?q=mode%3Asemantic+source', cards: '#/search?q=mode%3Asemantic+source' });
  assert.deepEqual(presentationLinks(ARCHIVE_OWN, 'project:"Project 1"'), { list: '#/archive?dir=Asc&q=project%3A%22Project+1%22&rel=0&sort=Title', cards: '#/search?q=project%3A%22Project+1%22' });
});
