import { truncateToWidth, visibleWidth } from "@earendil-works/pi-tui";
import { tintBadge, type BadgeTheme } from "./badge-palette.ts";
import { stateColor, type UiState, type UiTheme } from "./theme.ts";

const WIDE_BADGE_MIN_COLUMNS = 120;
const RESET_BACKGROUND = "\x1b[49m";
/** What a failing indicator shows after its glyph where no chip carries its state. */
const FAILING_MARK = "!";

export interface BorderBadge {
  /** Identity glyph; an emoji keeps its own colours. */
  glyph: string;
  /** What the label reports; it colours the label. */
  state: UiState;
  /** Short facts after the glyph (`3 ▸2`, `indexing`); empty for a quiet badge. */
  label: string;
  /** The label for narrow borders (`3`, `▸`); empty for a quiet badge. */
  compact: string;
  /** Optional replacement for the label on a wide editor border. */
  wideLabel?: string;
  /** Optional hint for an existing binding, only shown on the wide chip. */
  wideShortcut?: string;
}

/**
 * A badge without a label: it says that its service is on, and by its chip whether the service works.
 * While the service is off its badge is taken off the border, not drawn empty: an empty badge still costs
 * its neighbours a column.
 */
export interface BorderIndicator {
  /** Identity glyph; an emoji keeps its own colours. */
  glyph: string;
  /** The service cannot do its work now. */
  failing: boolean;
}

function painted(theme: UiTheme, state: UiState, text: string): string {
  return text === "" ? "" : theme.fg(stateColor(state), text);
}

/** An indicator's glyph, with the mark of a failure after it. */
function marked(theme: UiTheme, indicator: BorderIndicator): string {
  return `${indicator.glyph}${indicator.failing ? painted(theme, "error", FAILING_MARK) : ""}`;
}

/** The padded form where no chip is drawn: cut to the border below the wide size, whole from it on. */
function unfilled(theme: BadgeTheme, line: string, width: number, wide: boolean): string {
  if (!wide) return truncateToWidth(line, width, "");
  // Pi trims trailing whitespace before measuring widgets. Keep the wide hit span
  // even when a theme only exposes terminal-defined palette indices.
  return theme.getColorMode === undefined ? line : line + RESET_BACKGROUND;
}

/** Padded form, with a state tint and more detail on wide editor borders. */
export function borderBadge(theme: BadgeTheme, badge: BorderBadge, width: number): string {
  const wide = width >= WIDE_BADGE_MIN_COLUMNS;
  const text = wide ? (badge.wideLabel ?? badge.label) : badge.label;
  const hint = wide && badge.wideShortcut !== undefined ? ` · ${badge.wideShortcut}` : "";
  if (wide) {
    // Pi measures the whole chip against the slot's share and calls renderCompact
    // if it won't fit. Don't hide the true width by truncating the wide details.
    const label = text === "" ? "" : ` ${text}`;
    if (visibleWidth(` ${badge.glyph}${label}${hint} `) > width) return borderBadgeCompact(theme, badge, width);
    const tinted = tintBadge(theme, badge.state, badge.glyph, text, hint);
    if (tinted !== undefined) return tinted;
  }
  const styledLabel = text === "" ? "" : ` ${painted(theme, badge.state, text)}`;
  const styledHint = hint === "" ? "" : theme.fg("muted", hint);
  return unfilled(theme, ` ${badge.glyph}${styledLabel}${styledHint} `, width, wide);
}

/** Unpadded fallback for a crowded border, even at a wide terminal size. */
export function borderBadgeCompact(theme: UiTheme, badge: BorderBadge, width: number): string {
  return truncateToWidth(`${badge.glyph}${painted(theme, badge.state, badge.compact)}`, width, "");
}

/**
 * Padded form of an indicator: the glyph on the quiet chip, or on the error chip while failing. Where no chip is
 * drawn (below the wide size, or a theme that gives no fill), a mark in the error colour after the glyph says so.
 */
export function borderIndicator(theme: BadgeTheme, indicator: BorderIndicator, width: number): string {
  const wide = width >= WIDE_BADGE_MIN_COLUMNS;
  if (wide) {
    const tinted = tintBadge(theme, indicator.failing ? "error" : "settled", indicator.glyph, "", "");
    if (tinted !== undefined) return tinted;
  }
  return unfilled(theme, ` ${marked(theme, indicator)} `, width, wide);
}

/**
 * Unpadded form of an indicator for a slot of `width` columns, never cut in the middle: the glyph with the mark
 * of a failure, or the glyph alone when the mark does not fit; nothing when not even the glyph fits.
 */
export function borderIndicatorCompact(theme: UiTheme, indicator: BorderIndicator, width: number): string {
  const whole = marked(theme, indicator);
  if (visibleWidth(whole) <= width) return whole;
  return visibleWidth(indicator.glyph) <= width ? indicator.glyph : "";
}
