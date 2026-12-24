// Browser notifications for inbox items that begin to wait for the person: which items are told, and what is said.
// Pure: no DOM, no browser.
import type { Snapshot, Summary } from './live.js';
import { isOpen } from './view-model.js';

/** What the browser lets this page do: `default` while the person has not been asked, `unavailable` where a page
 * cannot show a notification at all. */
export type Permission = 'unavailable' | 'default' | 'granted' | 'denied';
/** The state of the control. The person's choice counts only while the browser's permission stands. */
export type Bell = 'off' | 'on' | 'blocked' | 'unavailable';
export const bellOf = (permission: Permission, chosen: boolean): Bell =>
  (permission === 'unavailable' ? 'unavailable' : permission === 'denied' ? 'blocked' : permission === 'granted' && chosen ? 'on' : 'off');

/** Whether an item waits for the person: an open question or operator action, or an answer that arrived. Their own
 * question that the model has not answered (`asked`) waits for the model. */
export const waits = (item: Summary): boolean => (item.kind === 'a' ? item.status === 'unread' : isOpen(item));

/** What complete lists have shown the page: the keys of the items that wait, and the projects that were connected
 * with a shared inbox. */
export interface Seen { readonly waiting: ReadonlySet<string>; readonly projects: ReadonlySet<string> }
export const UNSEEN: Seen = { waiting: new Set(), projects: new Set() };
export interface Watch { readonly seen: Seen; readonly began: readonly Summary[]; readonly ended: readonly string[] }
/** One snapshot further. `began`: the items that wait, were not seen waiting, and belong to a project seen before.
 * What waits in a project when its inbox is first listed is known, not new: that is so for every project when the
 * page opens, and for one whose Pi the person starts later. `ended`: the keys of the items listed that wait no
 * longer. An item that is not listed keeps what was seen of it: one that left with its project and comes back
 * still waiting has not begun to wait. Lists that are not complete say nothing. */
export function watch(seen: Seen, snapshot: Pick<Snapshot, 'connection' | 'loading' | 'sessions' | 'items'>): Watch {
  if (snapshot.connection !== 'live' || snapshot.loading) return { seen, began: [], ended: [] };
  const waiting = new Set(seen.waiting), projects = new Set(seen.projects), began: Summary[] = [], ended: string[] = [];
  for (const item of snapshot.items) {
    if (!waits(item)) { if (waiting.delete(item.key)) ended.push(item.key); continue; }
    if (waiting.has(item.key)) continue;
    waiting.add(item.key);
    if (seen.projects.has(item.project)) began.push(item);
  }
  for (const session of snapshot.sessions) if (session.inbox) projects.add(session.project);
  return { seen: { waiting, projects }, began, ended };
}

/** A notification as the browser is given it. The browser keeps one per `tag`. */
export interface Note { readonly tag: string; readonly title: string; readonly body: string }
/** A notification with what it stands for: the items it tells of, and the one a click on it opens (`null`: the
 * Inbox). */
export interface Notice { readonly note: Note; readonly keys: readonly string[]; readonly open: string | null }

const NAME = 'Reins';
/** The most UTF-16 units of a title or a body. */
const TEXT_UNITS = 200;
/** The most items that are told one by one when they begin to wait together. */
const SINGLY = 3;
/** The tag of the notification that counts. An item's key holds a separator, so it is never this. */
export const COUNT_TAG = 'reins';

/** The text, or its beginning with an ellipsis in place of the rest; never half of a surrogate pair. */
function cut(text: string): string {
  if (text.length <= TEXT_UNITS) return text;
  const head = text.slice(0, TEXT_UNITS - 1);
  return `${/[\uD800-\uDBFF]$/.test(head) ? head.slice(0, -1) : head}…`;
}
const single = (item: Summary): Notice => ({
  note: { tag: item.key, title: cut(`${NAME} · ${item.projectName}`), body: cut(item.kind === 'a' ? `${item.id} answered: ${item.title}` : `${item.id} ${item.title}`) },
  keys: [item.key], open: item.key,
});
/** What is shown for the items that began to wait in one snapshot: one notification each, or for more than a few
 * one that says how many. `counted`: the items of the counting notification that is open, which the new one
 * replaces and therefore counts too. */
export function notices(began: readonly Summary[], counted: readonly string[]): Notice[] {
  if (began.length <= SINGLY) return began.map(single);
  const keys = [...counted, ...began.map((item) => item.key)];
  return [{ note: { tag: COUNT_TAG, title: NAME, body: `${keys.length} new items wait` }, keys, open: null }];
}
