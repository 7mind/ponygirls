import assert from 'node:assert/strict';
import test from 'node:test';
import { readFileSync } from 'node:fs';
import { addExpressionFilter, addExpressionField, addMetadataField, splitGlobalMode, incompleteExpression } from '../src/expression.ts';

test('BA specified: quick filters conjoin the entire opaque Boolean expression', () => {
  assert.equal(addExpressionFilter('A OR B', 'project', 'chronicle'), '(A OR B) AND project:"chronicle"');
  assert.equal(addExpressionFilter('{A OR B} AND NOT tag:"archived"', 'owner', 'alice'), '({A OR B} AND NOT tag:"archived") AND owner:"alice"');
  assert.equal(addExpressionFilter('', 'tag', 'source fidelity'), 'tag:"source fidelity"');
});

test('BA specified: recorded-agent shortcut composes an opaque server field, never title inference', () => {
  assert.equal(addExpressionFilter('producer:"harness" OR format:"pi"', 'agent', 'subagent'), '(producer:"harness" OR format:"pi") AND agent:"subagent"');
  assert.equal(addExpressionFilter('model:"source-model"', 'agent', 'main'), '(model:"source-model") AND agent:"main"');
  assert.equal(addMetadataField('producer:"harness"', 'agent'), '(producer:"harness") AND agent:');
});

test('BA specified: global mode directives stay outside new Boolean groups', () => {
  assert.equal(addExpressionFilter('mode:semantic AND (A OR B)', 'tag', 'review'), 'mode:semantic ((A OR B)) AND tag:"review"');
  assert.equal(addExpressionFilter('A AND mode : lexical AND B', 'tag', 'review'), 'mode : lexical (A AND B) AND tag:"review"');
  assert.equal(addExpressionFilter('(A OR B) mode:hybrid', 'project', 'chronicle'), 'mode:hybrid ((A OR B)) AND project:"chronicle"');
  assert.equal(addExpressionFilter('MODE:Lexical', 'owner', 'alice'), 'MODE:Lexical owner:"alice"');
  assert.equal(addExpressionFilter('(A)mode:lexical{B}', 'tag', 'review'), 'mode:lexical ((A) {B}) AND tag:"review"');
});

test('BA specified: quoted, escaped and nested mode-like values are not directives', () => {
  assert.equal(addExpressionFilter('(tag:"mode:lexical" OR "mode:semantic") mode:hybrid', 'tag', 'review'), 'mode:hybrid ((tag:"mode:lexical" OR "mode:semantic")) AND tag:"review"');
  const quoted = String.raw`(tag:"say \"mode:lexical\"" OR NOT {tag:"mode:hybrid"}) mode:semantic`;
  assert.equal(addExpressionFilter(quoted, 'branch', String.raw`a"b\c`), String.raw`mode:semantic ((tag:"say \"mode:lexical\"" OR NOT {tag:"mode:hybrid"})) AND branch:"a\"b\\c"`);
  assert.equal(addExpressionFilter(String.raw`mode\:lexical OR NOT tag:"mode:hybrid"`, 'tag', 'review'), String.raw`(mode\:lexical OR NOT tag:"mode:hybrid") AND tag:"review"`);
});

test('BA specified: ambiguous unfinished input is not silently rewritten', () => {
  for (const expression of ['(A OR B', 'tag:"unterminated', '{A)', 'A\\']) assert.throws(() => addExpressionFilter(expression, 'tag', 'review'), /Close quotes and groups/);
  assert.throws(() => addExpressionFilter('A', 'tag:injection', 'review'), /Invalid quick-filter attribute/);
  for (const expression of ['mode:lexical AND A OR B', 'A OR B AND mode:lexical', 'A OR B mode:lexical', 'NOT mode:lexical', '(mode:lexical OR A)']) assert.throws(() => addExpressionFilter(expression, 'tag', 'review'), /outer AND directive/);
  assert.throws(() => addExpressionFilter('mode:lexical mode:semantic', 'tag', 'review'), /only one global mode/);
});

test('BA specified: inline field shortcuts preserve global directives and the entire Boolean body', () => {
  assert.equal(addExpressionField('', 'project'), 'project:');
  assert.equal(addExpressionField('(A OR B) mode:lexical', 'project'), 'mode:lexical ((A OR B)) AND project:');
  assert.equal(addMetadataField('project:"猫🦄" OR status:failed', 'branch'), '(project:"猫🦄" OR status:failed) AND branch:');
  assert.throws(() => addExpressionField('A OR B mode:lexical', 'tag'), /outer AND directive/);
  assert.throws(() => addExpressionField('tag:"unfinished', 'tag'), /Close quotes/);
  assert.throws(() => addMetadataField('(mode:semantic)', 'tag'), /not supported in Activity/);
  assert.throws(() => addExpressionField('', 'field:injection'), /Invalid quick-filter attribute/);
});

test('BA: live editing holds incomplete structure but is not a second server validator', () => {
  for (const expression of ['project:', 'project : ', 'after:2026-10-27T12:30:', 'project:foo:', 'A AND', 'A OR', 'NOT', 'tag:"unfinished', '(A OR B', 'A\\', String.raw`project:"bad\q" AND`, String.raw`project:"bad\q" AND tag:"unfinished`]) assert.equal(incompleteExpression(expression), true, expression);
  for (const expression of ['', 'mode:lexical migration', 'after:2026-10-27T12:30:00Z', 'after:2026-10-27T12:30:00+00:00', 'tag:"AND"', 'project:AND', 'mode:unknown', 'unknown:value', 'tag:""', '""', '{A)', String.raw`tag:"invalid\q"`]) assert.equal(incompleteExpression(expression), false, expression);
});

interface ModeCase { input: string; valid: boolean; mode?: string; body?: string }
const modeCases = JSON.parse(readFileSync(new URL('../../tests/archive-expression-cases.json', import.meta.url), 'utf8')) as ModeCase[];
test('BG specified: shared server/editor mode fixtures retain global scope and reject invalid directive rewrites', () => {
  for (const item of modeCases) {
    if (!item.valid) { assert.throws(() => addExpressionFilter(item.input, 'tag', 'review'), Error, item.input); continue; }
    const parts = splitGlobalMode(item.input);
    assert.equal(parts.mode, item.mode, item.input);
    const composed = addExpressionFilter(item.input, 'tag', 'review');
    assert.ok(composed.endsWith('tag:"review"'), item.input);
    assert.equal(splitGlobalMode(composed).mode, item.mode, item.input);
  }
});

// Regression: removing a mode's AND must not turn malformed syntax into a different valid query.
test('BA: invalid structural syntax cannot be repaired by directive extraction', () => {
  for (const expression of ['NOT AND mode:lexical A', 'A AND AND mode:lexical B', 'tag:mode:lexical AND A', '(NOT AND A) mode:lexical']) {
    assert.throws(() => addExpressionFilter(expression, 'tag', 'review'), Error, expression);
  }
});

test('specified: and, or and not in small letters are words of a conversation expression; AND, OR and NOT are its operators', () => {
  assert.equal(addExpressionFilter('cats and', 'tag', 'review'), '(cats and) AND tag:"review"');
  assert.equal(addExpressionFilter('not', 'tag', 'review'), '(not) AND tag:"review"');
  assert.equal(addExpressionFilter('which sessions worked on lenses and subagents', 'tag', 'review'), '(which sessions worked on lenses and subagents) AND tag:"review"');
  assert.equal(addExpressionFilter('a or b mode:lexical', 'tag', 'review'), 'mode:lexical (a or b) AND tag:"review"');
  assert.equal(addExpressionFilter('not mode:semantic', 'tag', 'review'), 'mode:semantic (not) AND tag:"review"');
  // Taking the mode out leaves a word in small letters where it stands: it is no operator that joined the directive.
  assert.equal(addExpressionFilter('a and mode:hybrid b', 'tag', 'review'), 'mode:hybrid (a and b) AND tag:"review"');
  // A written AND beside the directive stays between what it joined: without it the two sides would be one term.
  assert.equal(addExpressionFilter('a AND mode:hybrid b', 'tag', 'review'), 'mode:hybrid (a AND b) AND tag:"review"');
  assert.equal(addExpressionFilter('a mode:hybrid AND b', 'tag', 'review'), 'mode:hybrid (a AND b) AND tag:"review"');
  assert.equal(addExpressionFilter('a AND mode:hybrid AND b', 'tag', 'review'), 'mode:hybrid (a AND b) AND tag:"review"');
  assert.equal(addExpressionFilter('a AND mode:hybrid NOT b', 'tag', 'review'), 'mode:hybrid (a AND NOT b) AND tag:"review"');
  assert.equal(addExpressionFilter('a mode:hybrid b', 'tag', 'review'), 'mode:hybrid (a b) AND tag:"review"');
  assert.equal(addExpressionFilter('mode:hybrid AND b', 'tag', 'review'), 'mode:hybrid (b) AND tag:"review"');
  assert.equal(addExpressionFilter('a AND mode:hybrid', 'tag', 'review'), 'mode:hybrid (a) AND tag:"review"');
  assert.equal(addExpressionField('cats or', 'project'), '(cats or) AND project:');
  for (const expression of ['cats and', 'x or', 'not', 'a and not', 'x Or', 'x aND']) assert.equal(incompleteExpression(expression), false, expression);
  for (const expression of ['cats AND', 'x OR', 'NOT', 'a AND NOT']) assert.equal(incompleteExpression(expression), true, expression);
  for (const expression of ['cats AND', 'OR x', 'a AND OR b', 'NOT']) assert.throws(() => addExpressionFilter(expression, 'tag', 'review'), /Complete Boolean operands/, expression);
  for (const expression of ['A OR B mode:lexical', 'NOT mode:lexical']) assert.throws(() => addExpressionFilter(expression, 'tag', 'review'), /outer AND directive/, expression);
});
