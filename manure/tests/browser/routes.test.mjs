// Specified Behavioral-Active / Blackbox-Atomic: the addresses of the dashboard's views (common.js).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { LIST_ROUTES, routeAddress, parseAddress, modelsFragment, workspaceAddress, openRequest, contentPage } from '../../web/dashboard/common.js';

// Applied expressions with quotes, characters an address must encode, and text beyond the Basic Multilingual Plane.
const expressions = [
  'tag:report access:public',
  'mode:lexical "two  words" OR -third',
  'tag:"a b" hostname:h&x=1 project:"/w#y%z+q?" "q \\"x\\" ü 🦄\\\\"',
  'text:"https://example.test/?a=1&b=2#frag"',
  'mode:catalogue 100%+sure;semi\'quote',
  ' leading and trailing ',
];

test('the list is #/artifacts and the cards are #/search; an empty expression adds no query', () => {
  assert.equal(routeAddress(LIST_ROUTES.catalogue, ''), '#/artifacts');
  assert.equal(routeAddress(LIST_ROUTES.search, ''), '#/search');
  assert.equal(routeAddress(LIST_ROUTES.search, 'tag:report quarterly numbers'), '#/search?query=tag%3Areport+quarterly+numbers');
  assert.equal(routeAddress(LIST_ROUTES.catalogue, 'tag:report quarterly numbers'), '#/artifacts?query=tag%3Areport+quarterly+numbers');
});

test('an address names its view; anything else is the list', () => {
  const id = '7c1e4a9b02d34f6e8a5b9c0d1e2f3a41';
  for (const [hash, view] of [['#/search', 'search'], ['#/search?query=x', 'search'], ['#/artifacts', 'catalogue'], ['', 'catalogue'],
    ['#/searching', 'catalogue'], ['#/search/x', 'catalogue'], ['#/upload', 'upload'], ['#/cli?x=1', 'cli'], ['#/artifact/' + id + '?query=x', 'detail']]) {
    assert.equal(parseAddress(hash).view, view, hash);
  }
  assert.equal(parseAddress('#/artifact/' + id).id, id);
  assert.equal(parseAddress('#/search?query=x').id, null);
  assert.equal(parseAddress('#/artifact/' + id + '?query=tag%3Areport').params.get('query'), 'tag:report');
});

test('an expression survives List to Cards and back, character for character', () => {
  for (const expression of expressions) {
    const list = routeAddress(LIST_ROUTES.catalogue, expression);
    assert.equal(list.slice(1).includes('#'), false, 'one fragment: ' + list);
    assert.equal(list.split('?').length, 2, 'one query: ' + list);
    const listed = parseAddress(list);
    assert.equal(listed.view, 'catalogue');
    assert.deepEqual([...listed.params.keys()], ['query'], 'one parameter: ' + list);
    assert.equal(listed.params.get('query'), expression);
    const cards = parseAddress(routeAddress(LIST_ROUTES.search, listed.params.get('query')));
    assert.equal(cards.view, 'search');
    assert.equal(cards.params.get('query'), expression);
    assert.equal(routeAddress(LIST_ROUTES.catalogue, cards.params.get('query')), list);
  }
});

test('a fragment that begins #models is the Models view\'s on a server that has the view and until the server has answered: the workspace reads nothing of it; on a server without the view it is read as every fragment that names no view', () => {
  for (const hash of ['#models', '#models?project=notes', '#models/anything?query=tag%3Areport', '#modelsx']) {
    for (const modelsView of [true, null]) {
      assert.equal(modelsFragment(hash, modelsView), true, hash);
      const address = workspaceAddress(hash, modelsView);
      assert.deepEqual([address.view, address.id, [...address.params.keys()]], ['catalogue', null, []], hash);
    }
    assert.equal(modelsFragment(hash, false), false, hash);
  }
  // Without the view the parameters of such a fragment are the list's, as those of any unknown fragment are.
  assert.equal(workspaceAddress('#models?project=notes', false).params.get('project'), 'notes');
  assert.equal(workspaceAddress('#models/anything?query=tag%3Areport', false).params.get('query'), 'tag:report');
  // Every other fragment is read as it is, whatever the server said.
  for (const modelsView of [true, false, null]) {
    assert.equal(modelsFragment('#/search?query=models', modelsView), false);
    assert.equal(modelsFragment('#account/models', modelsView), false);
    assert.equal(workspaceAddress('#/search?query=x', modelsView).view, 'search');
    assert.equal(workspaceAddress('#/artifacts?project=notes', modelsView).params.get('project'), 'notes');
  }
});

// The open address: /?open=<id>&next=<path>, where an artifact's own host sends a browser that presents no grant.
const artifact = '7c1e4a9b02d34f6e8a5b9c0d1e2f3a41';

test('an open address is read as the server wrote it: the id, and the path decoded once', () => {
  assert.deepEqual(openRequest('?open=' + artifact + '&next=%2Fnested%2Fa%2520b%2526open%253Dx.md'), { id: artifact, next: '/nested/a%20b%26open%3Dx.md' });
  assert.deepEqual(openRequest('?next=%2F&open=' + artifact), { id: artifact, next: '/' });
  assert.equal(openRequest(''), null);
  assert.equal(openRequest('?next=%2Fx&query=tag%3Areport'), null);
});

// Taking the first of two values, or passing over what it does not know, would let the address say one thing to the
// server's redirect and another to the page.
test('a query with an open that is not exactly an id and a path is no open address', () => {
  for (const search of ['?open=' + artifact, '?open=' + artifact + '&next=', '?open=' + artifact + '&next=x', '?open=' + artifact + '&next=%2Fa&next=%2Fb',
    '?open=' + artifact + '&open=' + artifact + '&next=%2F', '?open=' + artifact.slice(1) + '&next=%2F', '?open=' + artifact.toUpperCase() + '&next=%2F',
    '?open=&next=%2F', '?open=' + artifact + '&next=%2F&utm_source=mail', '?open=' + artifact + '&next=https%3A%2F%2Fevil.example%2F']) {
    assert.deepEqual(openRequest(search), { invalid: true }, search);
  }
});

test('the page of a content link is under that link, without a query or a fragment, or it is none', () => {
  const host = 'https://' + artifact + '.artifacts.example.org';
  assert.equal(contentPage(host + '/', '/nested/a%20b.md'), host + '/nested/a%20b.md');
  assert.equal(contentPage(host + '/', '/'), host + '/');
  assert.equal(contentPage(host + '/', '/a.md?run=17#fig3'), host + '/a.md');
  assert.equal(contentPage('https://manure.example.org/view/' + artifact, '/nested/'), 'https://manure.example.org/view/' + artifact + '/nested/');
  for (const next of ['//evil.example/', '/\\evil.example/', '/..//evil.example/']) {
    assert.equal(new URL(contentPage(host + '/', next)).origin, host, next);
  }
  for (const next of ['@evil.example/', '.evil.example/', ':8443/']) { assert.equal(contentPage(host + '/', next), null, next); }
  for (const next of ['/../x', '/../../x', '/%2e%2e/x', '/..', '/../' + artifact + 'x/']) {
    for (const mount of ['https://manure.example.org/view/' + artifact, 'https://manure.example.org/view/' + artifact + '/']) { assert.equal(contentPage(mount, next), null, next); }
  }
});
