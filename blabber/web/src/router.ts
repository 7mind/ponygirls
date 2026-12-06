/**
 * Fragment routes (design 9.2). `#account…` belongs to the shared account module and is never a route of the page.
 * `#models…` belongs to the shared Models view, whatever follows the prefix, on a server that has the view and until
 * the server has said whether it has one: the page then reads nothing of it (`isForeignHash`). Once the server is
 * known to have no Models view such a fragment is as any other that is no route.
 * The search page (U18) is `#/search` alone: its query string stays in the page's memory, never in the address.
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
export function isModelsHash(hash: string): boolean { return hash.startsWith("#models"); }

/** Whether the server has a Models view; `null` until it has answered. */
export type ModelsView = boolean | null;

/** Whether a fragment is another module's: the page reads nothing of it and leaves the address as it is. An account
 * fragment always; a models fragment unless the server is known to have no Models view (`modelsView` false). */
export function isForeignHash(hash: string, modelsView: ModelsView): boolean {
  return isAccountHash(hash) || (modelsView !== false && isModelsHash(hash));
}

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
