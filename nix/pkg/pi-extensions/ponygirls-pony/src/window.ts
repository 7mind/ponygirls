/**
 * The window over a list of blocks of unequal height: which lines of the whole
 * body to show so that the selected block is on screen.
 */

/** Lines `start` up to, not including, `end` of the whole body. */
export interface BlockRange {
  readonly start: number;
  readonly end: number;
}

/**
 * The first line to show of `total` lines in a viewport of `visible`, moving as
 * little as possible from `top`: a block above the window comes to its first
 * line, one below it to its last, and one taller than the viewport is shown
 * from its first line. Without a selected block the window only stays in range.
 */
export function windowTop(selected: BlockRange | null, total: number, visible: number, top: number): number {
  const last = Math.max(0, total - visible);
  const kept = Math.min(Math.max(0, top), last);
  if (selected === null) return kept;
  if (selected.start < kept) return Math.min(selected.start, last);
  if (selected.end > kept + visible) return Math.min(selected.start, selected.end - visible, last);
  return kept;
}
