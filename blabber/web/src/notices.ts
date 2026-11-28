/**
 * The notice between the tabs of the page's origin (P9): what an identification of the sending tab established, the
 * user id and the credential's id (`Identity.tokenId`), or "signed out"; no secret, no name, no role. A tab sends it after
 * its first definitive identification since the load and after an identification the shared account module's own
 * events caused, never after one a notice caused. The shared account module has no notice of its own across tabs.
 */
export type IdentityNotice = { readonly kind: "identity"; readonly userId: string; readonly tokenId: string } | { readonly kind: "signed-out" };

export interface IdentityNotices {
  /** Tells the other tabs. */
  announce(notice: IdentityNotice): void;
  /** `listener` runs on another tab's notice; returns the function that stops it. */
  listen(listener: (notice: IdentityNotice | null) => void): () => void;
}

export const NOTICE_CHANNEL = "blabber.identity";

/** A received message read through its exact shape; anything else is `null` (the receiver treats it as an unknown
 * change: the actor may have ended). */
export function readNotice(data: unknown): IdentityNotice | null {
  if (typeof data !== "object" || data === null || Array.isArray(data)) return null;
  const record = data as Record<string, unknown>;
  const keys = Object.keys(record).sort().join(",");
  if (record.kind === "signed-out" && keys === "kind") return { kind: "signed-out" };
  if (record.kind === "identity" && keys === "kind,tokenId,userId" && typeof record.userId === "string" && typeof record.tokenId === "string") {
    return { kind: "identity", userId: record.userId, tokenId: record.tokenId };
  }
  return null;
}

/** The notices over a `BroadcastChannel` of the dashboard's own (a channel does not deliver to the object that posts). */
export function broadcastNotices(): IdentityNotices {
  const channel = new BroadcastChannel(NOTICE_CHANNEL);
  return {
    announce: (notice) => channel.postMessage(notice),
    listen: (listener) => {
      const received = (event: MessageEvent) => listener(readNotice(event.data));
      channel.addEventListener("message", received);
      return () => channel.removeEventListener("message", received);
    },
  };
}
