/** Behavioral-Active × Blackbox × Atomic; the window over blocks of unequal height. */
import assert from "node:assert/strict";
import test from "node:test";
import { windowTop } from "../src/window.ts";

test("a list that fits is shown from its first line", () => {
  assert.equal(windowTop({ start: 3, end: 6 }, 10, 20, 0), 0);
  assert.equal(windowTop({ start: 3, end: 6 }, 10, 20, 7), 0, "a window left further down than the list allows comes back");
});

test("a selected block inside the window does not move it", () => {
  assert.equal(windowTop({ start: 12, end: 15 }, 40, 10, 8), 8);
  assert.equal(windowTop({ start: 8, end: 18 }, 40, 10, 8), 8, "a block that fills the window exactly");
});

test("a block below the window comes to the window's last line, one above it to its first", () => {
  assert.equal(windowTop({ start: 20, end: 24 }, 40, 10, 8), 14);
  assert.equal(windowTop({ start: 3, end: 6 }, 40, 10, 8), 3);
  assert.equal(windowTop({ start: 17, end: 19 }, 40, 10, 8), 9, "a block cut by the window's end");
});

test("a block taller than the window is shown from its first line", () => {
  assert.equal(windowTop({ start: 12, end: 30 }, 40, 10, 0), 12);
  assert.equal(windowTop({ start: 12, end: 30 }, 40, 10, 25), 12);
});

test("the window never ends below the list", () => {
  assert.equal(windowTop({ start: 38, end: 40 }, 40, 10, 0), 30);
  assert.equal(windowTop({ start: 36, end: 60 }, 40, 10, 0), 30, "a block that claims lines the list does not have");
});

test("without a selected block the window only stays in range", () => {
  assert.equal(windowTop(null, 40, 10, 12), 12);
  assert.equal(windowTop(null, 40, 10, 35), 30);
  assert.equal(windowTop(null, 40, 10, -4), 0);
  assert.equal(windowTop(null, 0, 10, 3), 0);
});
