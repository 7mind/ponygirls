/**
 * The window over a list of blocks of unequal height: which block to show first so that the selected one is on
 * screen. A window starts at a block's first line, so a list never opens with the tail of an entry.
 */

/** Lines `start` up to, not including, `end` of the whole body. */
export interface BlockRange {
  readonly start: number;
  readonly end: number;
}

/**
 * The index of the first block to show in a viewport of `visible` lines, moving as little as possible from
 * `first`: a selected block above the window becomes its first block; one that ends below it moves the window
 * down by whole blocks until it fits; a window that would end past the list takes in earlier blocks while
 * they fit. A selected block taller than the viewport is shown from its first line. Zero for an empty list.
 */
export function firstShown(blocks: readonly BlockRange[], selected: number, visible: number, first: number): number {
  const last = blocks.length - 1;
  if (last < 0) return 0;
  const chosen = Math.min(Math.max(0, selected), last);
  let start = Math.min(Math.max(0, first), chosen);
  while (start < chosen && blocks[chosen]!.end - blocks[start]!.start > visible) start += 1;
  while (start > 0 && blocks[last]!.end - blocks[start - 1]!.start <= visible) start -= 1;
  return start;
}
