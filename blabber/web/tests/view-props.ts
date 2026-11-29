/** The props of the timeline and the room page that a case about reading does not exercise: no Reply, nothing pending,
 * no composer, no read mark. */
import type { MessageActions, PendingActions, PendingView } from "../src/Timeline.tsx";

export const READING: { actions: MessageActions; pending: readonly PendingView[]; pendingActions: PendingActions; readFrom: number | null; displayed(seq: number): void } = {
  actions: { reply: null, outlooks: new Map() },
  pending: [],
  pendingActions: { retry: () => undefined, dismiss: () => undefined, takeBack: null, retryAt: null, now: () => 0 },
  readFrom: null,
  displayed: () => undefined,
};
export const READING_ROOM = { ...READING, composer: null, join: () => undefined, leave: null, message: null, remove: () => null, admin: null, search: null, fromSearch: false };
