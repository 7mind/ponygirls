import type { InboxItem } from "./store.ts";

/** Other-session pairs compare equal so callers can retain or supply their existing order. */
export function currentSessionFirst(sessionId: string): (a: InboxItem, b: InboxItem) => number {
  return (a, b) => {
    const aCurrent = a.sessionId === sessionId;
    const bCurrent = b.sessionId === sessionId;
    if (aCurrent !== bCurrent) return aCurrent ? -1 : 1;
    if (!aCurrent) return 0;
    return Date.parse(a.createdAt) - Date.parse(b.createdAt) || a.number - b.number;
  };
}
