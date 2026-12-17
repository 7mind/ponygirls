// What the views show, derived from a snapshot. Pure: no DOM, no clock of its own.
import type { Change, Detail, Problem, Session, Snapshot, Summary } from './live.js';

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
export function clock(at: number, seconds = false): string {
  const date = new Date(at);
  return `${two(date.getUTCHours())}:${two(date.getUTCMinutes())}${seconds ? `:${two(date.getUTCSeconds())}` : ''} UTC`;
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
/** The waiting item after `key` in the pending order, wrapping to the first; `null` when no other waits. */
export function nextPending(items: readonly Summary[], key: string): string | null {
  const order = inboxOrder(items, 'pending'), index = order.findIndex((item) => item.key === key);
  const rest = order.filter((item) => item.key !== key);
  if (rest.length === 0) return null;
  return (order[index + 1] ?? rest[0]!).key;
}
export const sessionGroups = (sessions: readonly Session[]): Group<Session>[] =>
  grouped(sessions).map((group) => ({ ...group, rows: [...group.rows].sort((a, b) => sessionName(a).localeCompare(sessionName(b)) || a.key.localeCompare(b.key)) }));

/** Connected sessions that serve this project's inbox. */
export const bridges = (sessions: readonly Session[], project: string): number => sessions.filter((session) => session.project === project && session.inbox).length;
/** The connected session an item came from; `null` once that session is closed or not shared. */
export const sessionOf = (sessions: readonly Session[], item: Summary): Session | null => sessions.find((session) => session.project === item.project && session.id === item.session) ?? null;
export const waitingOf = (items: readonly Summary[], session: Session): Summary[] => items.filter((item) => item.project === session.project && item.session === session.id && isPending(item));
const SHORT_ID = 8;
/** The end of a long id: Pi's ids are time-based, so their tails tell two sessions apart and their heads do not. */
export const shortId = (id: string): string => (id.length > SHORT_ID + 4 ? `…${id.slice(-SHORT_ID)}` : id);
/** Most sessions have no name: then `Session …<tail of the id>`. The whole id is in the session's detail. */
export const sessionName = (session: Session): string => (session.name === '' ? `Session ${shortId(session.id)}` : session.name);

/** Why nothing can be sent for a project now. */
export function gateOf(snapshot: Snapshot, project: string): Gate {
  if (snapshot.connection !== 'live') return 'stale';
  return bridges(snapshot.sessions, project) > 0 ? null : 'gone';
}

export interface HostRow { readonly host: string; readonly sessions: readonly Session[]; readonly shared: readonly string[] }
export function hostRows(sessions: readonly Session[]): HostRow[] {
  const hosts = new Map<string, Session[]>();
  for (const session of sessions) { const list = hosts.get(session.host); if (list === undefined) hosts.set(session.host, [session]); else list.push(session); }
  return Array.from(hosts, ([host, list]) => ({ host, sessions: list, shared: Array.from(new Set(list.filter((session) => session.inbox).map((session) => session.projectName))).sort() }))
    .sort((a, b) => a.host.localeCompare(b.host));
}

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
