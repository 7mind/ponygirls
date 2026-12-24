import type { UiState } from "@ponygirls/pi-ui";

/** What the border shows of Reins: nothing while it is off, else its icon, failing or not. */
export type Indicator = "none" | "live" | "failing";

/**
 * The indicator once the connection means `meaning`. An attempt to connect is neither a success nor a failure: the
 * indicator keeps what it showed, so that an outage stays red through its retries, and a first attempt is no alarm.
 */
export function indicatorAfter(shown: Indicator, meaning: UiState): Indicator {
  switch (meaning) {
    case "settled": return "none";
    case "error": return "failing";
    case "running": return shown === "none" ? "live" : shown;
    case "ok": case "attention": return "live";
  }
}
