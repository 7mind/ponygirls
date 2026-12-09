import assert from 'node:assert/strict';
import test from 'node:test';
import { readFileSync } from 'node:fs';
import { oneItemTermTexts } from '../src/expression.ts';

// What a highlighted match's link asks of the submitted expression (Search.tsx, matchLink): Find starts only for an
// operand that is the text of a term of ONE item. The server's reading: ExpressionSyntax.Dialect.Archive.
test('specified: the terms of one item of the five expressions of a match link: one word; one quoted phrase; two bare words; a AND b; mode:lexical with two words', () => {
  assert.deepEqual(oneItemTermTexts('budget'), ['budget']);
  assert.deepEqual(oneItemTermTexts('"read budget"'), ['read budget']);
  assert.deepEqual(oneItemTermTexts('read budget'), [], 'two words typed together are one term of two items');
  assert.deepEqual(oneItemTermTexts('read AND budget'), ['read', 'budget']);
  assert.deepEqual(oneItemTermTexts('mode:lexical read budget'), ['read', 'budget'], 'in mode:lexical every item is an operand of its own');
});

test('specified: a term of one item counts beside a term of several items of the same text; a text is listed once', () => {
  assert.deepEqual(oneItemTermTexts('(read budget) OR "read budget"'), ['read budget']);
  assert.deepEqual(oneItemTermTexts('read OR read'), ['read']);
  assert.deepEqual(oneItemTermTexts('"read budget" deadline'), [], 'a phrase and a word typed together are one term of two items');
  assert.deepEqual(oneItemTermTexts('mode:lexical "read budget" deadline'), ['read budget', 'deadline']);
});

test('specified: only AND, OR and NOT in capitals end a run; in small letters, quoted or escaped they are items', () => {
  assert.deepEqual(oneItemTermTexts('cats and dogs'), []);
  assert.deepEqual(oneItemTermTexts('cats AND dogs'), ['cats', 'dogs']);
  assert.deepEqual(oneItemTermTexts('cats OR dogs birds'), ['cats']);
  assert.deepEqual(oneItemTermTexts('cats "AND" dogs'), []);
  assert.deepEqual(oneItemTermTexts(String.raw`cats \AND dogs`), []);
  assert.deepEqual(oneItemTermTexts('mode:lexical cats or dogs'), ['cats', 'or', 'dogs']);
  assert.deepEqual(oneItemTermTexts('and'), ['and']);
});

test('specified: a field and the mode directive are no items and end no run; a group ends one; the operand of NOT stands by itself', () => {
  assert.deepEqual(oneItemTermTexts('budget project:"chronicle"'), ['budget']);
  assert.deepEqual(oneItemTermTexts('read project:"chronicle" budget'), [], 'the field stands inside the run');
  assert.deepEqual(oneItemTermTexts('tag:review'), []);
  assert.deepEqual(oneItemTermTexts('mode:hybrid budget'), ['budget']);
  assert.deepEqual(oneItemTermTexts('read mode:semantic budget'), []);
  assert.deepEqual(oneItemTermTexts('MODE:Lexical read budget'), ['read', 'budget']);
  assert.deepEqual(oneItemTermTexts('(read) budget'), ['read', 'budget']);
  assert.deepEqual(oneItemTermTexts('{read budget} deadline'), ['deadline']);
  assert.deepEqual(oneItemTermTexts('read NOT budget deadline'), ['read', 'budget', 'deadline']);
  assert.deepEqual(oneItemTermTexts('NOT tag:review read'), ['read']);
  assert.deepEqual(oneItemTermTexts('NOT (read budget)'), []);
});

test('specified: an item\'s text is what the server reads: a phrase without its quotation marks, a word without its escapes', () => {
  assert.deepEqual(oneItemTermTexts(String.raw`"say \"hi\""`), ['say "hi"']);
  assert.deepEqual(oneItemTermTexts(String.raw`read\ budget`), ['read budget']);
  assert.deepEqual(oneItemTermTexts(String.raw`mode\:lexical`), ['mode:lexical'], 'an escaped colon makes no directive');
  assert.deepEqual(oneItemTermTexts('"mode:lexical" OR budget'), ['mode:lexical', 'budget']);
});

test('specified: an expression that is incomplete, or whose mode directive is no outer conjunct or stands twice, has no such term: the link then lands without Find', () => {
  for (const expression of ['', '   ', 'read AND', '"unterminated', '(read', 'read OR mode:lexical budget', 'mode:lexical mode:hybrid read', 'project:']) assert.deepEqual(oneItemTermTexts(expression), [], expression);
  assert.deepEqual(oneItemTermTexts('ab"cd"'), [], 'a quotation mark inside a word: the server refuses it');
});

// The server accepts a colon inside a field's unquoted value (ExpressionSyntax, fieldValue: "Colons inside an unquoted
// field value retain ISO Instant and other literal syntax"); the quick-filter gate does not. The reading of the terms
// must not ask the gate: with such a field in the expression every link of the search would lose Find.
test('regression: a field whose unquoted value holds colons is a field like another: the terms of one item beside it are found', () => {
  assert.deepEqual(oneItemTermTexts('budget after:2026-12-01'), ['budget'], 'a date');
  assert.deepEqual(oneItemTermTexts('budget after:"2026-12-01T00:00:00Z"'), ['budget'], 'the Instant quoted');
  assert.deepEqual(oneItemTermTexts('budget after:2026-12-01T00:00:00Z'), ['budget'], 'the Instant unquoted');
  assert.deepEqual(oneItemTermTexts('"read budget" project:a:b'), ['read budget']);
  assert.deepEqual(oneItemTermTexts('mode:lexical read budget tag:x:y'), ['read', 'budget']);
  assert.deepEqual(oneItemTermTexts('after:2026-12-01T00:00:00Z budget deadline'), [], 'the value ends where a space stands: two items follow');
  assert.deepEqual(oneItemTermTexts('budget tag:x:"y"'), [], 'a quoted part after a colon: the server refuses it');
  assert.deepEqual(oneItemTermTexts('budget tag:x :y'), [], 'a colon that nothing joins: the server refuses it');
});

test('regression: a bare word with an escaped quotation mark is an item, the mark part of its text', () => {
  assert.deepEqual(oneItemTermTexts(String.raw`a\"b`), ['a"b']);
  assert.deepEqual(oneItemTermTexts(String.raw`\"a`), ['"a']);
  assert.deepEqual(oneItemTermTexts(String.raw`a\\b`), [String.raw`a\b`]);
  assert.deepEqual(oneItemTermTexts(String.raw`a\"b c`), []);
});

// Search by clauses reports a clause's text as the operand of a match: for `copper AND zinc` the operand `copper zinc`.
// The link itself is held where a card's link is read: tests-browser/search-serp.mjs, "the link of a match".
test('specified: the text of texts joined by AND is no term of one item, unless the expression also has it as a term of one item; each joined text stays one', () => {
  assert.deepEqual(oneItemTermTexts('copper AND zinc'), ['copper', 'zinc']);
  assert.equal(oneItemTermTexts('copper AND zinc').includes('copper zinc'), false);
  assert.deepEqual(oneItemTermTexts('"copper zinc" OR (copper AND zinc)'), ['copper zinc', 'copper', 'zinc']);
});

interface TermsCase { kind: string; expression: string; oneItemTerms: string[] }
test('specified: the terms of one item of each expression of the fixture shared with the server (tests/archive-one-item-terms.json, which ArchiveTermExpressionTest holds the parser to)', () => {
  const cases = JSON.parse(readFileSync(new URL('../../tests/archive-one-item-terms.json', import.meta.url), 'utf8')) as TermsCase[];
  assert.ok(cases.length >= 36);
  for (const item of cases) assert.deepEqual([...oneItemTermTexts(item.expression)].sort(), [...item.oneItemTerms].sort(), `${item.kind}: «${item.expression}»`);
});
