import type { ExtensionContext } from "@earendil-works/pi-coding-agent";
import { BORDER_ORDER, borderIndicator, borderIndicatorCompact, type BorderIndicator, type UiState } from "@ponygirls/pi-ui";
import { indicatorAfter, type Indicator } from "./indicator.ts";

export const GLYPH = "🪢";
/** Widget key of the border indicator; its place on the border is BORDER_ORDER.reins. */
export const BADGE_KEY = "ponygirls-reins";
const STALE_CONTEXT = "This extension ctx is stale";

/** Pi replaces a session's context without always saying so first; what belonged to the old one is gone with it. */
export function staleContext(error: unknown): boolean {
  return error instanceof Error && error.message.includes(STALE_CONTEXT);
}

type WidgetHost = Pick<ExtensionContext["ui"], "setWidget">;

/** The border indicator of one session: on the border while Reins is on, taken off while it is off. */
export class Badge {
  private readonly ui: WidgetHost;
  private shown: Indicator = "none";
  private redraw: (() => void) | null = null;

  constructor(ui: WidgetHost) { this.ui = ui; }

  /** The connection now means `meaning`: the indicator is published, redrawn or removed when what it shows changes. */
  update(meaning: UiState): void {
    const before = this.shown;
    this.shown = indicatorAfter(before, meaning);
    if (this.shown === before) return;
    if (this.shown === "none") { this.unpublish(); return; }
    if (before !== "none") { this.redraw?.(); return; }
    this.ui.setWidget(BADGE_KEY, (tui, theme) => {
      this.redraw = () => tui.requestRender();
      const indicator = (): BorderIndicator => ({ glyph: GLYPH, failing: this.shown === "failing" });
      return {
        render: (width: number) => [borderIndicator(theme, indicator(), width)],
        renderCompact: (width: number) => borderIndicatorCompact(theme, indicator(), width),
        invalidate: () => {},
        dispose: () => { this.redraw = null; },
      };
    }, { placement: "borderBottomLeft", order: BORDER_ORDER.reins });
  }

  /** The session's runtime ends: the indicator goes with it. */
  remove(): void {
    if (this.shown === "none") return;
    this.shown = "none";
    this.unpublish();
  }

  private unpublish(): void {
    this.redraw = null;
    try { this.ui.setWidget(BADGE_KEY, undefined); }
    catch (error) {
      if (!staleContext(error)) throw error;
    }
  }
}
