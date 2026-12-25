// What the views show, derived from a snapshot. Pure: no DOM, no clock of its own.
import type { Change, Detail, Entry, Problem, Session, Snapshot, Summary } from './live.js';
import { TAIL_ENTRIES, TAIL_SIZE } from './model.js';

export type Tab = 'pending' | 'all';
export type Mode = 'answer' | 'done' | 'followup';
export type Gate = 'stale' | 'gone' | null;

const MINUTE = 60_000, HOUR = 60 * MINUTE, DAY = 24 * HOUR;
const two = (value: number): string => String(value).padStart(2, '0');

/** `12m`, `2h 5m`, `3d`; `now` under a minute. */
export function ago(at: number, now: number): string {
  const elapsed = Math.max(0, now - at), minutes = Math.floor(elapsed / MINUTE), hours = Math.floor(elapsed / HOUR);
  if (minutes < 1) return 'now';
  if (minutes < 60) return `${minutes}m`;
  if (hours < 24) return minutes % 60 === 0 ? `${hours}h` : `${hours}h ${minutes % 60}m`;
  return `${Math.floor(elapsed / DAY)}d`;
}
export const agoWords = (at: number, now: number): string => (ago(at, now) === 'now' ? 'just now' : `${ago(at, now)} ago`);
/** `45s`, `4m12s`, `1h05m`. */
export function duration(since: number, now: number): string {
  const seconds = Math.max(0, Math.floor((now - since) / 1000)), minutes = Math.floor(seconds / 60), hours = Math.floor(minutes / 60);
  if (hours > 0) return `${hours}h${two(minutes % 60)}m`;
  if (minutes > 0) return `${minutes}m${two(seconds % 60)}s`;
  return `${seconds}s`;
}
/** `12m`, `2h`, `3d`; empty under a minute. For how long something has been as it is, when the minute is enough. */
export function span(since: number, now: number): string {
  const elapsed = Math.max(0, now - since);
  if (elapsed < MINUTE) return '';
  if (elapsed < HOUR) return `${Math.floor(elapsed / MINUTE)}m`;
  return elapsed < DAY ? `${Math.floor(elapsed / HOUR)}h` : `${Math.floor(elapsed / DAY)}d`;
}
/** Minutes east of UTC that the reader's clock shows at an instant. Times are shown as that clock shows them. */
export type Zone = (at: number) => number;
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'] as const;
const DAYS = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'] as const;
/** The instant as a date whose UTC fields read what the reader's clock shows. */
const local = (at: number, zone: Zone): Date => new Date(at + zone(at) * MINUTE);
const dayOf = (date: Date): number => Math.floor(date.getTime() / DAY);
export function clock(at: number, zone: Zone, seconds = false): string {
  const date = local(at, zone);
  return `${two(date.getUTCHours())}:${two(date.getUTCMinutes())}${seconds ? `:${two(date.getUTCSeconds())}` : ''}`;
}
/** When something happened, as short as tells it apart: `17:29` today, `Mon 09:14` within the last six days, then
 * `24 Dec`, and `24 Dec 2025` in another year. A host whose clock is a little ahead of the reader's can date
 * something after now: within a day that is a time too, also when midnight lies between. */
export function stamp(at: number, now: number, zone: Zone): string {
  const date = local(at, zone), today = local(now, zone), days = dayOf(today) - dayOf(date);
  if (days === 0 || (at > now && at - now < DAY)) return clock(at, zone);
  if (days > 0 && days < 7) return `${DAYS[date.getUTCDay()]!} ${clock(at, zone)}`;
  const day = `${date.getUTCDate()} ${MONTHS[date.getUTCMonth()]!}`;
  return date.getUTCFullYear() === today.getUTCFullYear() ? day : `${day} ${date.getUTCFullYear()}`;
}
/** `24 Dec 2026, 17:29`. */
export function dateTime(at: number, zone: Zone): string {
  const date = local(at, zone);
  return `${date.getUTCDate()} ${MONTHS[date.getUTCMonth()]!} ${date.getUTCFullYear()}, ${clock(at, zone)}`;
}

export const isPending = (item: Summary): boolean => item.status === 'pending' || item.status === 'blocked' || item.status === 'asked' || item.status === 'unread';
export const isOpen = (item: Summary): boolean => item.status === 'pending' || item.status === 'blocked';

export interface Group<Row> { readonly project: string; readonly projectName: string; readonly host: string; readonly rows: readonly Row[] }

function grouped<Row extends { project: string; projectName: string; host: string }>(rows: readonly Row[]): Group<Row>[] {
  const groups = new Map<string, Row[]>();
  for (const row of rows) { const list = groups.get(row.project); if (list === undefined) groups.set(row.project, [row]); else list.push(row); }
  return Array.from(groups.values(), (list) => ({ project: list[0]!.project, projectName: list[0]!.projectName, host: list[0]!.host, rows: list }))
    .sort((a, b) => a.projectName.localeCompare(b.projectName) || a.host.localeCompare(b.host) || a.project.localeCompare(b.project));
}

/** The inbox as listed: by project; pending longest waiting first, all newest change first. */
export function inboxGroups(items: readonly Summary[], tab: Tab): Group<Summary>[] {
  const shown = tab === 'all' ? items : items.filter(isPending);
  return grouped(shown).map((group) => ({ ...group, rows: [...group.rows].sort(tab === 'all' ? (a, b) => b.updated - a.updated || b.key.localeCompare(a.key) : (a, b) => a.created - b.created || a.key.localeCompare(b.key)) }));
}
export const inboxOrder = (items: readonly Summary[], tab: Tab): Summary[] => inboxGroups(items, tab).flatMap((group) => group.rows);
export const pendingCount = (items: readonly Summary[]): number => items.filter(isPending).length;
/** The waiting item after `from` in the pending order, wrapping to the first; `null` when no other waits. `from`
 * has its place in that order whether or not it still waits. */
export function nextPending(items: readonly Summary[], from: Summary): string | null {
  const rest = items.filter((item) => item.key !== from.key && isPending(item));
  if (rest.length === 0) return null;
  const order = inboxOrder([...rest, { ...from, status: 'pending' }], 'pending');
  return (order[order.findIndex((item) => item.key === from.key) + 1] ?? order[0]!).key;
}
/** The sessions one user runs on one host, which is where a Pi process lives. */
export interface Fleet { readonly key: string; readonly host: string; readonly user: string; readonly rows: readonly Session[] }
/** Sessions as listed: by host and user; within one the newest session first, so that a row keeps its place
 * whatever its session does. */
export function sessionGroups(sessions: readonly Session[]): Fleet[] {
  const fleets = new Map<string, Session[]>();
  for (const session of sessions) { const key = `${session.host}\n${session.user}`, list = fleets.get(key); if (list === undefined) fleets.set(key, [session]); else list.push(session); }
  return Array.from(fleets, ([key, list]) => ({ key, host: list[0]!.host, user: list[0]!.user,
    rows: [...list].sort((a, b) => (b.started ?? 0) - (a.started ?? 0) || a.id.localeCompare(b.id) || a.key.localeCompare(b.key)) }))
    // Names that are written differently can compare equal: their keys decide, so that the order of groups never
    // depends on the order the sessions came in.
    .sort((a, b) => a.host.localeCompare(b.host) || a.user.localeCompare(b.user) || (a.key < b.key ? -1 : a.key > b.key ? 1 : 0));
}
export const sessionOrder = (sessions: readonly Session[]): Session[] => sessionGroups(sessions).flatMap((fleet) => fleet.rows);
/** `user@host`, or the host alone for a user that is not known. */
export const account = (from: { readonly user: string; readonly host: string }): string => (from.user === '' ? from.host : `${from.user}@${from.host}`);
/** The most sessions that are listed without a filter above them: that many are their own overview. */
const UNFILTERED_SESSIONS = 6;
/** Whether the session list has its filter: above that many connected sessions, and for as long as it holds text. */
export const filterShown = (connected: number, text: string): boolean => connected > UNFILTERED_SESSIONS || text !== '';
/** The sessions a filter's text leaves, in the order given: those in which every word of the text occurs, whatever
 * the letters' case, each word in any of what the session is called by, where it runs and what it belongs to. A
 * text without a word leaves all of them. */
export function filterSessions(sessions: readonly Session[], text: string): Session[] {
  const words = text.toLowerCase().split(/\s+/).filter((word) => word !== '');
  return sessions.filter((session) => {
    const fields = [sessionTitle(session), session.firstMessage, session.cwd, account(session), session.projectName, session.id].map((field) => field.toLowerCase());
    return words.every((word) => fields.some((field) => field.includes(word)));
  });
}

/** Connected sessions that serve this project's inbox. */
export const bridges = (sessions: readonly Session[], project: string): number => sessions.filter((session) => session.project === project && session.inbox).length;
/** The connected session an item came from; `null` once that session is closed or not shared. */
export const sessionOf = (sessions: readonly Session[], item: Summary): Session | null => sessions.find((session) => session.project === item.project && session.id === item.session) ?? null;
export const waitingOf = (items: readonly Summary[], session: Session): Summary[] => items.filter((item) => item.project === session.project && item.session === session.id && isPending(item));
const SHORT_ID = 8;
/** The end of a long id: Pi's ids are time-based, so their tails tell two sessions apart and their heads do not. */
export const shortId = (id: string): string => (id.length > SHORT_ID + 4 ? `…${id.slice(-SHORT_ID)}` : id);
export const UNTITLED = 'New session';
/** What a session is called: the name it was given, else the beginning of its first prompt, as in Pi's own list
 * of sessions. Before its first prompt it has neither. The id is in the session's detail. */
export const sessionTitle = (session: Session): string => session.name || session.firstMessage || UNTITLED;
/** A directory in two parts, so that a narrow place can shorten the first and keep the last name whole. */
export function pathParts(path: string): { readonly head: string; readonly tail: string } {
  const cut = path.lastIndexOf('/', path.length - 2);
  return cut <= 0 ? { head: '', tail: path } : { head: path.slice(0, cut), tail: path.slice(cut) };
}
/** The most text one entry has, and the length of a time, as the wire carries them (UTF-16 units). */
const TAIL_ENTRY = 8000, TIME_UNITS = 24;
/** Whether a tail holds as much as a tail can, by number or by size: then its session has, or soon will have,
 * earlier messages that are not in it. The page is not told what was left out; a tail with room has all of them. */
export function tailFull(entries: readonly Entry[]): boolean {
  if (entries.length >= TAIL_ENTRIES) return true;
  let size = 0;
  for (const entry of entries) size += entry.text.length + entry.label.length + TIME_UNITS;
  return size > TAIL_SIZE - TAIL_ENTRY;
}
/** The first line of a text that says something. */
export const peek = (text: string): string => text.split('\n').find((line) => line.trim() !== '')?.trim() ?? '';

/** Why nothing can be sent for a project now. */
export function gateOf(snapshot: Snapshot, project: string): Gate {
  if (snapshot.connection !== 'live') return 'stale';
  return bridges(snapshot.sessions, project) > 0 ? null : 'gone';
}

export interface HostRow { readonly key: string; readonly host: string; readonly user: string; readonly sessions: readonly Session[]; readonly working: number; readonly shared: readonly string[] }
export const hostRows = (sessions: readonly Session[]): HostRow[] => sessionGroups(sessions).map(({ key, host, user, rows }) => ({ key, host, user, sessions: rows,
  working: rows.filter((session) => session.busy).length, shared: Array.from(new Set(rows.filter((session) => session.inbox).map((session) => session.projectName))).sort() }));

export type Tone = 'pending' | 'unread' | 'blocked' | 'closed';
export function statusOf(item: Summary): { readonly text: string; readonly tone: Tone } {
  switch (item.status) {
    case 'pending': return { text: item.kind === 'oa' ? '! pending' : '? pending', tone: 'pending' };
    case 'blocked': return { text: '‖ blocked', tone: 'blocked' };
    case 'answered': return { text: '✓ answered', tone: 'closed' };
    case 'done': return { text: '✓ done', tone: 'closed' };
    case 'dismissed': return { text: '– dismissed', tone: 'closed' };
    case 'asked': return { text: '◌ asked', tone: 'blocked' };
    case 'unread': return { text: '✉\uFE0E unread', tone: 'unread' };
    case 'viewed': return { text: '✓ viewed', tone: 'closed' };
  }
}
export const KIND_WORDS: Readonly<Record<Summary['kind'], string>> = { q: 'Question', oa: 'Operator action', a: 'Answer to your question' };

/** What can be written for an item; the first is the default. */
export function modesOf(item: Summary): readonly Mode[] {
  if (item.kind === 'q' && isOpen(item)) return ['answer', 'followup'];
  if (item.kind === 'oa' && isOpen(item)) return ['done', 'followup'];
  return ['followup'];
}
/** Whether this change needs text. */
export const needsText = (change: Change): boolean => change === 'answer' || change === 'followup';
export const PAST: Readonly<Record<Change, string>> = { answer: 'answered', done: 'marked done', dismiss: 'dismissed', viewed: 'marked viewed', followup: 'follow-up added' };

/** What a refused request means for the person, in a sentence. `uncertain` and `conflict` have their own notices. */
export function problemWords(problem: Problem): string {
  switch (problem) {
    case 'offline': return 'No connected Pi could take it. Nothing was sent.';
    case 'conflict': return 'It changed in the meantime. Nothing was saved.';
    case 'invalid': return 'Pi refused it as not valid for this item now. Nothing was saved.';
    case 'unavailable': return 'The session does not allow this now (the setting is off in Pi). Nothing was sent.';
    case 'uncertain': return 'Not confirmed: it may or may not have arrived.';
    case 'notfound': return 'It no longer exists in the project inbox.';
    case 'busy': return 'Pi is busy and did not take it. Nothing was sent.';
  }
}

/** After a send that was not confirmed, what reading the item again showed. */
export function afterUncertain(before: Summary, after: Detail): 'changed' | 'unchanged' { return after.rev !== before.rev || after.status !== before.status ? 'changed' : 'unchanged'; }

/** What a fragment of the page's address names: a view, and in Inbox or Sessions the item or the session that is
 * open there, if one is. An item is named by the beginning of its project's key and its id, a session by its id;
 * both as an address can carry them. */
export type Place =
  | { readonly view: 'inbox'; readonly item: { readonly project: string; readonly id: string } | null }
  | { readonly view: 'sessions'; readonly session: string | null }
  | { readonly view: 'hosts' };
/** How much of a project's key an address carries. */
const PROJECT_PART = 12;
/** Fragments that begin so are the shared account module's: they name its pages, not anything of Reins. */
const ACCOUNT_FRAGMENT = '#account/';
export const accountFragment = (fragment: string): boolean => fragment.startsWith(ACCOUNT_FRAGMENT);
/** Half a surrogate pair cannot be percent-encoded: an address carries a replacement character in its place. */
const sound = (text: string): string => text.replace(/\p{Surrogate}/gu, '\uFFFD');
const projectPart = (project: string): string => sound(project.slice(0, PROJECT_PART));
export const viewPlace = (view: Place['view']): Place => (view === 'inbox' ? { view, item: null } : view === 'sessions' ? { view, session: null } : { view });
export const itemPlace = (item: Summary): Place => ({ view: 'inbox', item: { project: projectPart(item.project), id: sound(item.id) } });
export const sessionPlace = (session: Session): Place => ({ view: 'sessions', session: sound(session.id) });
/** The fragment that names a place: `#/inbox`, `#/inbox/<project>/<item id>`, `#/sessions`, `#/sessions/<session id>`
 * or `#/hosts`. */
export function writePlace(place: Place): string {
  const parts: string[] = [place.view];
  if (place.view === 'inbox' && place.item !== null) parts.push(place.item.project, place.item.id);
  if (place.view === 'sessions' && place.session !== null) parts.push(place.session);
  return `#/${parts.map((part) => encodeURIComponent(part)).join('/')}`;
}
/** What a fragment names; `null` for one that is not written as `writePlace` writes them: a project part is never
 * longer than an address carries. */
export function readPlace(fragment: string): Place | null {
  if (!fragment.startsWith('#/')) return null;
  let parts: string[];
  try { parts = fragment.slice(2).split('/').map((part) => decodeURIComponent(part)); } catch { return null; }
  if (parts.includes('')) return null;
  const [view, first, second] = parts;
  if (view === 'inbox' && first !== undefined && second !== undefined && parts.length === 3) return first.length > PROJECT_PART ? null : { view, item: { project: first, id: second } };
  if (view === 'sessions' && first !== undefined && parts.length === 2) return { view, session: first };
  return (view === 'inbox' || view === 'sessions' || view === 'hosts') && parts.length === 1 ? viewPlace(view) : null;
}
/** The item a place names among those listed. Where the keys of two projects begin alike, the first project in
 * the list's order is meant, and only an item of that project. */
export function namedItem(items: readonly Summary[], place: Place): Summary | null {
  if (place.view !== 'inbox' || place.item === null) return null;
  const { project, id } = place.item;
  const group = inboxGroups(items, 'all').find((candidate) => projectPart(candidate.project) === project);
  return group?.rows.find((item) => sound(item.id) === id) ?? null;
}
/** The connected session a place names. Where several have that id, the first in the list's order is meant. */
export function namedSession(sessions: readonly Session[], place: Place): Session | null {
  if (place.view !== 'sessions' || place.session === null) return null;
  const id = place.session;
  return sessionOrder(sessions).find((session) => sound(session.id) === id) ?? null;
}
