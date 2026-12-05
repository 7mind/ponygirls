/**
 * The `/chronicle` pane: the collector's state in the title, its facts below, and the collector's complete
 * status text behind `d`. While it is open it follows the readings. The complete status is fetched once, after
 * the first reading with a summary that arrives while the pane is open: asking for it creates the collector's
 * state where there is none, which a pane must not do. It has no action keys.
 */
import { FactsView, type FactsViewOptions, type InlinePane } from "@ponygirls/pi-ui";
import type { TextAnswer } from "./collector.ts";
import { TITLE, chronicleDetails, chronicleFacts, chronicleState } from "./presentation.ts";
import type { Readings } from "./readings.ts";

export type ChroniclePaneHost = Pick<FactsViewOptions, "theme" | "keys" | "rows" | "requestRender" | "close">;

export interface ChroniclePaneDeps {
  readonly readings: Readings;
  /** Milliseconds since the epoch. */
  readonly clock: () => number;
  readonly home: string;
}

export function chroniclePane(deps: ChroniclePaneDeps, host: ChroniclePaneHost): InlinePane {
  const { readings, clock, home } = deps;
  let status: TextAnswer | null = null;
  let open = true;
  const view = new FactsView({
    ...host,
    title: TITLE,
    // Read at every frame: the pane's state is the state of the reading it shows.
    get state() { return chronicleState(readings.last, clock()); },
    facts: () => chronicleFacts(readings.last, { now: clock(), home }),
    details: () => chronicleDetails(status, readings.last),
  });
  const redraw = (): void => {
    view.invalidate();
    host.requestRender();
  };
  let asked = false;
  const unwatch = readings.watch(() => {
    if (!asked && readings.last.kind === "summary") {
      asked = true;
      void readings.statusText().then((answer) => {
        if (!open) return;
        status = answer;
        redraw();
      });
    }
    redraw();
  });
  return Object.assign(view, {
    dispose: (): void => {
      open = false;
      unwatch();
    },
  });
}
