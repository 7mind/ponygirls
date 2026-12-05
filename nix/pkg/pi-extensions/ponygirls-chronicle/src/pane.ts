/**
 * The `/chronicle` pane: the collector's state in the title, its facts below, and the collector's complete
 * status text behind `d`. While it is open it follows the readings; the complete status is the one fetched
 * when it opened. It has no action keys.
 */
import { FactsView, type FactsViewOptions, type InlinePane } from "@ponygirls/pi-ui";
import type { Collector, TextAnswer } from "./collector.ts";
import { TITLE, chronicleDetails, chronicleFacts, chronicleState } from "./presentation.ts";
import type { Readings } from "./readings.ts";

export type ChroniclePaneHost = Pick<FactsViewOptions, "theme" | "keys" | "rows" | "requestRender" | "close">;

export interface ChroniclePaneDeps {
  readonly readings: Readings;
  readonly collector: Collector;
  /** Milliseconds since the epoch. */
  readonly clock: () => number;
  readonly home: string;
}

export function chroniclePane(deps: ChroniclePaneDeps, host: ChroniclePaneHost): InlinePane {
  const { readings, collector, clock, home } = deps;
  let status: TextAnswer | null = null;
  let open = true;
  const view = new FactsView({
    ...host,
    title: TITLE,
    // Read at every frame: the pane's state is the state of the reading it shows.
    get state() { return chronicleState(readings.last, clock()); },
    facts: () => chronicleFacts(readings.last, { now: clock(), home }),
    details: () => chronicleDetails(status),
  });
  const redraw = (): void => {
    view.invalidate();
    host.requestRender();
  };
  const unwatch = readings.watch(redraw);
  void collector.statusText().then((answer) => {
    if (!open) return;
    status = answer;
    redraw();
  });
  return Object.assign(view, {
    dispose: (): void => {
      open = false;
      unwatch();
    },
  });
}
