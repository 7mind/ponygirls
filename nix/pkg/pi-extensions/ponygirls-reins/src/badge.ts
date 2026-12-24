import type { ExtensionContext } from "@earendil-works/pi-coding-agent";
import { BORDER_ORDER, borderIndicator, borderIndicatorCompact, type BorderIndicator } from "@ponygirls/pi-ui";
import type { Indicator } from "./indicator.ts";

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
  private readonly host: () => WidgetHost;
  private shown: Indicator = "none";
  private redraw: (() => void) | null = null;

  /**
   * `host` reads the session context's `ui` anew at every use. Pi guards that read, not the object it returns:
   * a host kept from a replaced context would still act on the border, where the key may be another session's by now.
   */
  constructor(host: () => WidgetHost) { this.host = host; }

  /** Publishes, redraws or removes the indicator when what it is to show has changed. */
  show(indicator: Indicator): void {
    const before = this.shown;
    if (indicator === before) return;
    this.shown = indicator;
    if (indicator === "none") { this.unpublish(); return; }
    if (before !== "none") { this.redraw?.(); return; }
    this.host().setWidget(BADGE_KEY, (tui, theme) => {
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
  remove(): void { this.show("none"); }

  private unpublish(): void {
    this.redraw = null;
    try { this.host().setWidget(BADGE_KEY, undefined); }
    catch (error) {
      if (!staleContext(error)) throw error;
    }
  }
}
