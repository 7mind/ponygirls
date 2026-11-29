/**
 * Fragment routes (design 9.2). `#account…` belongs to the shared account module and is never a route of the page.
 * The search page (U18) is `#/search` alone: its query and filters stay in the page's memory, never in the address.
 */
export type Route =
  | { name: "home" }
  | { name: "rooms" }
  | { name: "room"; room: string; target: number | null }
  | { name: "connect" }
  | { name: "search" };

const ROOM_ID = /^[a-z0-9][a-z0-9._-]{0,62}$/;
const SEQUENCE = /^[1-9][0-9]{0,9}$/;
const I32_MAX = 2_147_483_647;

export function isAccountHash(hash: string): boolean { return hash.startsWith("#account"); }

/** The route of a fragment; `null` for one that is no route (the page replaces it with the default). */
export function parseRoute(hash: string): Route | null {
  if (hash === "" || hash === "#" || hash === "#/") return { name: "home" };
  if (hash === "#/rooms") return { name: "rooms" };
  if (hash === "#/connect") return { name: "connect" };
  if (hash === SEARCH_HASH) return { name: "search" };
  const room = /^#\/room\/([^/]+)(?:\/m\/([^/]+))?$/.exec(hash);
  if (room === null) return null;
  let id: string;
  try { id = decodeURIComponent(room[1]!); } catch { return null; }
  if (!ROOM_ID.test(id)) return null;
  if (room[2] === undefined) return { name: "room", room: id, target: null };
  if (!SEQUENCE.test(room[2]) || Number(room[2]) > I32_MAX) return null;
  return { name: "room", room: id, target: Number(room[2]) };
}

export function roomHash(room: string, target: number | null = null): string {
  return target === null ? `#/room/${room}` : `#/room/${room}/m/${target}`;
}
export const ROOMS_HASH = "#/rooms";
export const CONNECT_HASH = "#/connect";
export const SEARCH_HASH = "#/search";
