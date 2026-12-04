/** Behavioral-Active × Blackbox × Atomic; the window over blocks of unequal height. */
import assert from "node:assert/strict";
import test from "node:test";
import { firstShown, type BlockRange } from "../src/window.ts";

/** Blocks of these heights, one after the other; a `gap` of blank lines follows a block where one is given. */
function blocks(heights: readonly number[], gaps: Readonly<Record<number, number>> = {}): BlockRange[] {
  const ranges: BlockRange[] = [];
  let line = 0;
  heights.forEach((height, index) => {
    ranges.push({ start: line, end: line + height });
    line += height + (gaps[index] ?? 0);
  });
  return ranges;
}

const EVEN = blocks([3, 3, 3, 3, 3, 3]);

test("a list that fits is shown from its first block, wherever the window was", () => {
  assert.equal(firstShown(EVEN, 4, 18, 0), 0);
  assert.equal(firstShown(EVEN, 4, 40, 3), 0, "a window left further down than the list needs comes back");
});

test("a selected block inside the window does not move it", () => {
  assert.equal(firstShown(EVEN, 2, 9, 1), 1, "blocks 1 to 3 are shown");
  assert.equal(firstShown(EVEN, 3, 9, 1), 1, "the last block of the window");
});

test("a block above the window becomes its first block", () => {
  assert.equal(firstShown(EVEN, 0, 9, 2), 0);
  assert.equal(firstShown(EVEN, 1, 9, 3), 1);
});

test("a block that ends below the window moves it down by whole blocks, and no further than needed", () => {
  assert.equal(firstShown(EVEN, 4, 9, 0), 2, "blocks 2 to 4");
  assert.equal(firstShown(EVEN, 3, 10, 0), 1, "a line to spare does not show part of block 0: the window starts at a block");
  assert.equal(firstShown(blocks([1, 1, 1, 4, 1]), 3, 5, 0), 2, "a tall block takes the place of several short ones");
});

test("a block taller than the window is shown from its first line", () => {
  assert.equal(firstShown(blocks([2, 12, 2]), 1, 5, 0), 1);
  assert.equal(firstShown(blocks([2, 12, 2]), 1, 5, 2), 1);
});

test("a window that would end past the list takes in earlier blocks while they fit whole", () => {
  assert.equal(firstShown(EVEN, 5, 9, 5), 3, "the last three blocks");
  assert.equal(firstShown(EVEN, 5, 10, 5), 3, "a fourth does not fit whole");
  assert.equal(firstShown(EVEN, 5, 12, 5), 2);
});

test("blank lines between blocks count as lines of the list", () => {
  const grouped = blocks([1, 1, 1, 1], { 1: 1 });
  assert.equal(firstShown(grouped, 3, 4, 0), 1, "block 1, the blank line, blocks 2 and 3");
  assert.equal(firstShown(grouped, 3, 3, 0), 2, "the window starts behind the blank line");
});

test("a selection or a window outside the list is brought into it; an empty list has no first block to move", () => {
  assert.equal(firstShown(EVEN, 9, 9, 0), 3);
  assert.equal(firstShown(EVEN, -2, 9, 4), 0);
  assert.equal(firstShown(EVEN, 5, 6, 40), 4);
  assert.equal(firstShown([], 0, 9, 3), 0);
});
