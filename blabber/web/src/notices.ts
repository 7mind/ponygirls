/**
 * The notice between the tabs of the page's origin that a sign-in or sign-out completed in one of them, so that the
 * others read who is signed in (a sign-in that replaced a session ends the others' socket before its own answer has
 * delivered the new cookie: their identity read right after the 4401 still carries the old one). It carries no
 * credential and no account data: only that the identity may have changed. The shared account module has no notice of
 * its own across tabs.
 */
export interface IdentityNotices {
  /** Tells the other tabs. */
  announce(): void;
  /** `listener` runs on another tab's notice; returns the function that stops it. */
  listen(listener: () => void): () => void;
}

export const NOTICE_CHANNEL = "blabber.identity";
const NOTICE = "identity-may-have-changed";

/** The notices over a `BroadcastChannel` of the dashboard's own (a channel does not deliver to the object that posts). */
export function broadcastNotices(): IdentityNotices {
  const channel = new BroadcastChannel(NOTICE_CHANNEL);
  return {
    announce: () => channel.postMessage(NOTICE),
    listen: (listener) => {
      const received = (event: MessageEvent) => { if (event.data === NOTICE) listener(); };
      channel.addEventListener("message", received);
      return () => channel.removeEventListener("message", received);
    },
  };
}
