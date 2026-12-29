import test from 'node:test';
import assert from 'node:assert/strict';
import {
  scalarBoundary,
  scalarUtf8Bytes,
  preselectedIndex,
  moveActiveIndex,
  createHoverIntent,
  isComposingEvent,
  isPrimaryPointerEvent,
  nextEscapeAction,
  highlightMatchParts,
} from '../query-combobox.js';

test('scalarBoundary rejects surrogate splits and out-of-bounds offsets', () => {
  const text = 'a🐎b';
  assert.equal(scalarBoundary(text, 0), true);
  assert.equal(scalarBoundary(text, 1), true);
  assert.equal(scalarBoundary(text, 2), false); // inside surrogate pair
  assert.equal(scalarBoundary(text, 3), true);
  assert.equal(scalarBoundary(text, 4), true);
  assert.equal(scalarBoundary(text, -1), false);
  assert.equal(scalarBoundary(text, 5), false);
});

test('scalarUtf8Bytes counts UTF-8 bytes and rejects unpaired surrogates', () => {
  assert.equal(scalarUtf8Bytes('a🐎b'), 6);
  assert.throws(() => scalarUtf8Bytes('\ud800'));
  assert.throws(() => scalarUtf8Bytes('\udc00'));
});

test('preselectedIndex never hijacks bare field/operator words, preselects first enabled value', () => {
  const items = [{ disabled: true }, { disabled: false }, {}];
  assert.equal(preselectedIndex('field', items), null);
  assert.equal(preselectedIndex('operator', items), null);
  assert.equal(preselectedIndex('value', items), 1);
  assert.equal(preselectedIndex('operator-after-field', items), 1);
  assert.equal(preselectedIndex('value', [{ disabled: true }]), null);
  assert.equal(preselectedIndex('value', []), null);
});

test('moveActiveIndex wraps cleanly from null/-1 and skips disabled options', () => {
  const items = [{ disabled: false }, { disabled: true }, { disabled: false }];
  assert.equal(moveActiveIndex(null, 1, items), 0);
  assert.equal(moveActiveIndex(null, -1, items), 2);
  assert.equal(moveActiveIndex(-1, -1, items), 2); // regression: previously computed len - 2
  assert.equal(moveActiveIndex(0, 1, items), 2);
  assert.equal(moveActiveIndex(2, 1, items), 0);
  assert.equal(moveActiveIndex(2, -1, items), 0);
  assert.equal(moveActiveIndex(null, 1, [{ disabled: true }]), null);
});

test('createHoverIntent ignores programmatic scroll mousemove and sub-threshold jitter', () => {
  const intent = createHoverIntent(3);
  assert.equal(intent.shouldActivate(100, 100), true);
  assert.equal(intent.shouldActivate(101, 101), false);
  assert.equal(intent.shouldActivate(105, 100), true);
  intent.markProgrammaticScroll();
  assert.equal(intent.shouldActivate(150, 150), false);
  assert.equal(intent.shouldActivate(151, 150), false);
  assert.equal(intent.shouldActivate(156, 150), true);
});

test('isComposingEvent & isPrimaryPointerEvent guard IME and secondary buttons', () => {
  assert.equal(isComposingEvent({ isComposing: true }, false), true);
  assert.equal(isComposingEvent({ nativeEvent: { isComposing: true } }, false), true);
  assert.equal(isComposingEvent({ keyCode: 229 }, false), true);
  assert.equal(isComposingEvent({ keyCode: 13 }, true), true);
  assert.equal(isComposingEvent({ keyCode: 13 }, false), false);

  assert.equal(isPrimaryPointerEvent({ pointerType: 'mouse', button: 0 }), true);
  assert.equal(isPrimaryPointerEvent({ pointerType: 'mouse', button: 2 }), false);
  assert.equal(isPrimaryPointerEvent({ pointerType: 'touch', button: 0 }), true);
});

test('nextEscapeAction enforces two-stage dismiss then clear', () => {
  assert.equal(nextEscapeAction(true, true, false), 'dismiss');
  assert.equal(nextEscapeAction(false, true, false), 'arm');
  assert.equal(nextEscapeAction(false, true, true), 'clear');
  assert.equal(nextEscapeAction(false, false, true), 'noop');
});

test('highlightMatchParts splits case-insensitive prefix or substring safely', () => {
  assert.deepEqual(highlightMatchParts('type:todo', 'to'), [
    { text: 'type:', match: false },
    { text: 'to', match: true },
    { text: 'do', match: false },
  ]);
  assert.deepEqual(highlightMatchParts('status:', 'st'), [
    { text: 'st', match: true },
    { text: 'atus:', match: false },
  ]);
  assert.deepEqual(highlightMatchParts('project:', ''), [{ text: 'project:', match: false }]);
});
