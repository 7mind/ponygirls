// A hand-written in-memory Live for the view's tests: one world of sessions and items that answers as the real
// client is specified to (live.ts, model.ts). It lives with the tests because the production page has no way to
// choose a transport: the bundle must not be able to show invented data.
import type { Answer, Change, Detail, Entry, Live, Network, NetworkAction, Problem, Session, Snapshot, Summary, User } from '../src/live.js';
import { TAIL_ENTRIES } from '../src/model.js';

/** `transcripts`: by route, what the server has said it holds of a session's recent conversation; a listed
 * session without an entry here is one the server has said nothing about yet. */
export interface World { connection: Snapshot['connection']; sessions: Session[]; items: Detail[]; network: Network; transcripts: Record<string, Entry[]> }
type Call = 'read' | 'update' | 'prompt' | 'rename' | 'network';

export class DummyLive implements Live {
  readonly calls: { readonly call: Call; readonly key: string; readonly text: string }[] = [];
  refreshes = 0;
  closed = false;
  /** The route the view asked to read, whatever became of it, and the route the server answered for: only a live
   * connection can be asked. */
  watched: string | null = null;
  private answered: string | null = null;
  /** Answer of the next call of a kind, once. */
  private readonly failures = new Map<Call, Problem>();
  /** When set, answers wait until `release()`. */
  private held: (() => void)[] | null = null;

  constructor(readonly world: World, readonly user: User, private readonly receive: (snapshot: Snapshot) => void) { queueMicrotask(() => this.emit()); }

  failNext(call: Call, problem: Problem): void { this.failures.set(call, problem); }
  hold(): void { this.held = []; }
  release(): void { const held = this.held ?? []; this.held = null; for (const run of held) run(); }
  emit(): void {
    if (this.closed) return;
    const { connection, sessions, items, transcripts } = this.world;
    // As the real client: only a listed session has one; a lost connection keeps what was read and reads nothing
    // new; no more is held than a tail, the oldest entries go; an entry keeps its key for as long as it is held.
    for (const held of Object.values(transcripts)) held.splice(0, Math.max(0, held.length - TAIL_ENTRIES));
    const listed = sessions.some((session) => session.key === this.watched) ? this.watched : null;
    if (connection === 'live' || this.answered !== listed) this.answered = connection === 'live' ? listed : null;
    const transcript = listed === null ? null : { session: listed, entries: this.answered === listed ? transcripts[listed]?.map((entry) => ({ ...entry })) ?? null : null };
    this.receive({ connection, sessions: sessions.map((session) => ({ ...session })), items: items.map(summary), loading: false, error: null, transcript });
  }
  private answer<T>(call: Call, key: string, text: string, work: () => Answer<T>): Promise<Answer<T>> {
    this.calls.push({ call, key, text });
    const failure = this.failures.get(call);
    this.failures.delete(call);
    const result: Answer<T> = failure !== undefined ? { ok: false, error: failure } : this.world.connection !== 'live' ? { ok: false, error: 'offline' } : work();
    return new Promise((resolve) => {
      // As the real client: what Pi saved of an item, and a name it set, are in the snapshot before the answer is
      // given; anything else a call changed is told afterwards.
      const first = call === 'update' || call === 'rename';
      const settle = (): void => { if (result.ok && first) this.emit(); resolve(result); if (result.ok && !first) queueMicrotask(() => this.emit()); };
      if (this.held !== null) this.held.push(settle); else setTimeout(settle, 0);
    });
  }
  read(item: Summary): Promise<Answer<Detail>> {
    return this.answer('read', item.key, '', () => {
      const found = this.world.items.find((candidate) => candidate.key === item.key);
      return found === undefined ? { ok: false, error: 'notfound' } : { ok: true, value: { ...found, activity: [...found.activity] } };
    });
  }
  update(item: Summary, change: Change, text: string): Promise<Answer<{ rev: number }>> {
    return this.answer('update', item.key, text, () => {
      const found = this.world.items.find((candidate) => candidate.key === item.key);
      if (found === undefined) return { ok: false, error: 'notfound' };
      if (found.rev !== item.rev) return { ok: false, error: 'conflict' };
      apply(found, change, text);
      return { ok: true, value: { rev: found.rev } };
    });
  }
  prompt(session: Session, text: string): Promise<Answer<{ busy: boolean }>> {
    return this.answer('prompt', session.key, text, () => {
      const found = this.world.sessions.find((candidate) => candidate.key === session.key);
      if (found === undefined) return { ok: false, error: 'offline' };
      if (!found.prompts) return { ok: false, error: 'unavailable' };
      const busy = found.busy;
      found.busy = true;
      return { ok: true, value: { busy } };
    });
  }
  rename(session: Session, name: string): Promise<Answer<{ name: string }>> {
    return this.answer('rename', session.key, name, () => {
      const found = this.world.sessions.find((candidate) => candidate.key === session.key);
      if (found === undefined) return { ok: false, error: 'offline' };
      // As Pi: the name it sets has no space around it.
      found.name = name.trim();
      return { ok: true, value: { name: found.name } };
    });
  }
  network(action: NetworkAction): Promise<Answer<Network>> {
    return this.answer('network', typeof action === 'string' ? action : 'connect', '', () => {
      if (action === 'disconnect') this.world.network = { state: 'off', url: '', failure: null, detail: null };
      else if (action !== 'status') this.world.network = { state: 'connecting', url: '', failure: null, detail: null };
      return { ok: true, value: { ...this.world.network } };
    });
  }
  watch(session: Session | null): void { this.watched = session?.key ?? null; this.emit(); }
  refresh(): void { this.refreshes++; this.emit(); }
  close(): void { this.closed = true; }
}

export function summary(detail: Detail): Summary {
  const { key, project, projectName, host, id, kind, status, session, rev, title, created, updated } = detail;
  return { key, project, projectName, host, id, kind, status, session, rev, title, created, updated };
}
/** What Pi does with a change, as far as the views can see it. */
export function apply(item: Detail, change: Change, text: string): void {
  item.rev += 1; item.updated += 1000;
  if (change === 'answer') { item.status = 'answered'; item.answer = text; }
  else if (change === 'done') { item.status = 'done'; item.answer = text === '' ? null : text; }
  else if (change === 'dismiss') item.status = 'dismissed';
  else if (change === 'viewed') item.status = 'viewed';
  item.activity.push({ kind: change, text, at: item.updated });
}
