import type { ConnectionStatus } from "./bridge.ts";
import { connectionMeaning } from "./status.ts";

/** What the border shows of Reins: nothing while it is off, else its icon, failing or not. */
export type Indicator = "none" | "live" | "failing";

/**
 * An attempt to connect is neither a success nor a failure: the first one is no alarm, and an outage stays red
 * through its retries, until a connection works again.
 */
export function indicatorOf(connection: ConnectionStatus): Indicator {
  const meaning = connectionMeaning(connection);
  if (meaning === "settled") return "none";
  return meaning === "error" || (meaning === "running" && connection.unrecovered) ? "failing" : "live";
}
