import * as api from '../../generated/typescript/reins/api/index.js';
import { BrowserLink } from './browser-link.js';
import type { Link, Signal, Tail } from './link.js';
import { TAIL_ENTRIES, TAIL_SIZE, type Answer, type Change, type Detail, type Entry, type Live, type NetworkAction, type Problem, type Session, type Snapshot, type Summary, type User } from './model.js';
export type * from './model.js';

export function connect(user: User, receive: (snapshot: Snapshot) => void): Live {
  return new LiveClient(new BrowserLink(window, user), receive);
}

const ok = <T>(value: T): Answer<T> => ({ ok: true, value });
const fail = (error: Problem): Answer<never> => ({ ok: false, error });
const statuses: Record<api.ItemStatus, Summary['status']> = {
  Pending: 'pending', Blocked: 'blocked', Answered: 'answered', Done: 'done', Dismissed: 'dismissed',
  Asked: 'asked', Unread: 'unread', Viewed: 'viewed',
};
const failures: Record<api.Failure, Problem> = {
  Invalid: 'invalid', NotFound: 'notfound', Conflict: 'conflict', Offline: 'offline',
  Busy: 'busy', Uncertain: 'uncertain', Unavailable: 'unavailable',
};
const action = (change: Change, text: string): api.Change => {
  switch (change) {
    case 'answer': return new api.Change_Answer(text);
    case 'done': return new api.Change_Done(text.trim() ? text : undefined);
    case 'dismiss': return new api.Change_Dismiss(text.trim() ? text : undefined);
    case 'followup': return new api.Change_FollowUp(text);
    case 'viewed': return new api.Change_Viewed();
  }
};
/** The status an item has once Pi has saved a change of it. A follow-up leaves the status as it is. */
const savedAs: Readonly<Record<Change, Summary['status'] | null>> = {
  answer: 'answered', done: 'done', dismiss: 'dismissed', viewed: 'viewed', followup: null,
};
/** A time a bridge sent, or `null` for none and for one that is no time. */
const instant = (text: string | undefined): number | null => {
  const at = text === undefined ? NaN : Date.parse(text);
  return Number.isNaN(at) ? null : at;
};
const asSession = ({route, presence: p}: api.Session): Session => ({
  key: route, id: p.sessionId, name: p.name, firstMessage: p.firstMessage, host: p.host, user: p.user, cwd: p.cwd,
  project: p.projectKey, projectName: p.project, started: instant(p.startedAt),
  busy: p.busy, since: instant(p.since), inbox: p.inbox, prompts: p.prompts,
});
const kinds: Record<api.EntryKind, Entry['kind']> = {
  User: 'user', Assistant: 'assistant', Thinking: 'thinking', Call: 'call', Output: 'output', Note: 'note',
};
const same = (a: Entry, b: Entry): boolean =>
  a.at === b.at && a.kind === b.kind && a.cut === b.cut && a.failed === b.failed && a.label === b.label && a.text === b.text;

type Source = Pick<Session, 'project' | 'projectName' | 'host'>;
interface Inbox extends Source {
  versions: string[];
  items: Summary[];
  loading: boolean;
  error: Problem | null;
}
function summary(s: api.Summary, from: Source): Summary {
  return {
    key: `${from.project}:${s.id}`, project: from.project, projectName: from.projectName, host: from.host,
    id: s.id, kind: s.id.startsWith('Q') ? 'q' : s.id.startsWith('OA') ? 'oa' : 'a',
    status: statuses[s.status], session: s.sessionId, rev: s.revision, title: s.title,
    created: Date.parse(s.createdAt), updated: Date.parse(s.updatedAt),
  };
}
function detail(item: api.Item, from: Source, activity: Detail['activity']): Detail {
  const content = item.content;
  const question = content instanceof api.Content_Question ? content : null;
  const operator = content instanceof api.Content_OperatorAction ? content : null;
  return {
    ...summary(item.summary, from), title: item.title, context: item.context, activity,
    blocker: item.blocker ?? null, instructions: operator?.instructions ?? '',
    options: question?.options ?? [], recommended: question ? question.recommended.map(i => i - 1) : [],
    recommendation: question?.recommendation ?? '',
    answer: content instanceof api.Content_Answer ? content.text ?? null : operator?.note ?? question?.answer ?? null,
  };
}

/** A browser projection. A project may have several connections to one inbox.
 * Only the newest roster and the read that belongs to it can replace its list. */
export class LiveClient implements Live {
  private connection: Snapshot['connection'] = 'connecting';
  private sessions: Session[] = [];
  private projects = new Map<string, Inbox>();
  private readonly link: Link;
  private readonly receive: (snapshot: Snapshot) => void;
  private closed = false;
  private reading = false;
  /** The route the view wants to read, the route this connection's server was asked for, and what it sent. */
  private wanted: string | null = null;
  private asked: string | null = null;
  private tail: { route: string; entries: Entry[] | null; weights: number[] } | null = null;
  private keys = 0;

  constructor(link: Link, receive: (snapshot: Snapshot) => void) {
    this.link = link;
    this.receive = receive;
    link.start({ signal: signal => this.onSignal(signal), transcript: tail => this.onTranscript(tail) });
  }

  private publish(): void {
    if (this.closed) return;
    const projects = [...this.projects.values()];
    this.receive({ connection: this.connection, sessions: this.sessions, items: projects.flatMap(p => p.items),
      loading: this.connection === 'live' && projects.some(p => p.loading),
      error: projects.find(p => p.error)?.error ?? null,
      transcript: this.tail === null ? null : { session: this.tail.route, entries: this.tail.entries } });
  }

  /** The wanted route while it is listed: what was read of a route that has left is dropped with it. The roster
   * of a lost connection is kept, and so is what was read. This connection's server is asked for the route once. */
  private follow(): void {
    const route = this.sessions.some(s => s.key === this.wanted) ? this.wanted : null;
    if (this.tail?.route !== route) this.tail = route === null ? null : { route, entries: null, weights: [] };
    if (this.connection !== 'live' || route === this.asked) return;
    this.asked = route;
    this.link.watch(route);
  }

  private onTranscript(sent: Tail): void {
    const tail = this.tail;
    // Only the route this connection was asked for, and never a continuation of something that was not received.
    if (this.closed || tail === null || sent.route !== this.asked || sent.route !== tail.route || (!sent.reset && tail.entries === null)) return;
    const held = tail.entries ?? [];
    const entries = sent.reset ? [] : [...held], weights = sent.reset ? [] : [...tail.weights];
    // A tail that is sent again (this page reconnected, the session moved to another branch) mostly repeats what
    // is held. An entry that is the same keeps its key, in order: what a reader unfolded and where they read
    // belong to an entry, not to a transfer.
    let known = 0;
    for (const e of sent.entries) {
      const at = Date.parse(e.at);
      const entry: Entry = { key: 0, at: Number.isNaN(at) ? null : at, kind: kinds[e.kind], label: e.label, text: e.text, cut: e.cut, failed: e.failed };
      let match = sent.reset ? known : held.length;
      while (match < held.length && !same(held[match]!, entry)) match++;
      if (match < held.length) { entry.key = held[match]!.key; known = match + 1; } else entry.key = ++this.keys;
      entries.push(entry);
      weights.push(e.text.length + e.label.length + e.at.length);
    }
    // The oldest go as on the server, so that every reader of a session ends with the same tail.
    let size = weights.reduce((sum, weight) => sum + weight, 0), dropped = 0;
    for (const weight of weights) {
      if (entries.length - dropped <= TAIL_ENTRIES && size <= TAIL_SIZE) break;
      size -= weight;
      dropped++;
    }
    tail.entries = entries.slice(dropped);
    tail.weights = weights.slice(dropped);
    this.publish();
  }

  watch(session: Session | null): void {
    const route = session?.key ?? null;
    if (this.closed || route === this.wanted) return;
    this.wanted = route;
    this.follow();
    this.publish();
  }

  private onSignal(signal: Signal): void {
    if (this.closed) return;
    const wasLive = this.connection === 'live';
    this.connection = signal.state;
    if (signal.state === 'live') {
      this.sessions = signal.roster.map(asSession);
      const next = new Map<string, Inbox>();
      for (const {route, presence: p} of signal.roster) {
        if (!p.inbox) continue;
        let entry = next.get(p.projectKey);
        if (!entry) {
          entry = { project: p.projectKey, projectName: p.project, host: p.host, versions: [], items: [], loading: true, error: null };
          next.set(p.projectKey, entry);
        }
        entry.versions.push(`${route}:${p.inboxVersion}`);
      }
      for (const [key, project] of next) {
        const old = this.projects.get(key);
        if (old && wasLive) {
          if (old.versions.length === project.versions.length && old.versions.every((v, i) => v === project.versions[i])) next.set(key, old);
          else project.items = old.items;
        }
      }
      this.projects = next;
    } else if (signal.state === 'signed-out' || signal.state === 'incompatible') {
      this.projects.clear();
      this.sessions = [];
    }
    // A new connection's server has been asked for nothing.
    if (signal.state !== 'live') this.asked = null;
    this.follow();
    this.publish();
    void this.load();
  }

  private active(project: Inbox): boolean {
    return !this.closed && this.connection === 'live' && this.projects.get(project.project) === project;
  }

  private async request(target: api.Target, command: api.Command): Promise<Answer<api.Result>> {
    if (this.closed || this.connection !== 'live') return fail('offline');
    const result = await this.link.call(target, command);
    if (result.ok && result.value instanceof api.Result_Refused) return fail(failures[result.value.code]);
    return result;
  }

  private async list(project: Inbox): Promise<Answer<Summary[]>> {
    const items = new Map<string, Summary>();
    let offset = 0;
    while (this.active(project)) {
      const result = await this.request(new api.Target_Project(project.project), new api.Command_ListInbox(false, offset));
      if (!result.ok) return result;
      if (!(result.value instanceof api.Result_Page)) return fail('unavailable');
      const page = result.value;
      for (const row of page.items) items.set(row.id, summary(row, project));
      if (page.nextOffset === undefined) return ok([...items.values()]);
      if (!page.items.length || page.nextOffset !== offset + page.items.length) return fail('unavailable');
      offset = page.nextOffset;
    }
    return fail('offline');
  }

  // Keep the number of outstanding reads independent of how many projects are
  // online. A newer generation supersedes unfinished pages, never appends to them.
  private async load(): Promise<void> {
    if (this.reading || this.closed) return;
    this.reading = true;
    try {
      while (this.connection === 'live') {
        const project = [...this.projects.values()].find(p => p.loading);
        if (!project) return;
        const result = await this.list(project);
        if (!this.active(project)) continue;
        if (result.ok) project.items = result.value;
        project.error = result.ok ? null : result.error;
        project.loading = false;
        this.publish();
      }
    } finally { this.reading = false; }
  }

  private invalidate(key: string): void {
    const project = this.projects.get(key);
    if (project) this.projects.set(key, { ...project, loading: true, error: null });
  }
  /** Lists an item as Pi said it saved it. Reading a long inbox again takes many requests, and until the last of
   * them the item would be listed as if nothing had been sent. */
  private saved(item: Summary, change: Change, rev: number): void {
    const project = this.projects.get(item.project);
    if (project) project.items = project.items.map(i => (i.id === item.id && i.rev < rev ? { ...i, rev, status: savedAs[change] ?? i.status } : i));
  }
  refresh(): void {
    if (this.closed) return;
    if (this.connection !== 'live') { this.link.reconnect(); return; }
    for (const key of this.projects.keys()) this.invalidate(key);
    this.publish();
    void this.load();
  }

  async read(item: Summary): Promise<Answer<Detail>> {
    const project = this.projects.get(item.project);
    if (!project || !this.active(project)) return fail('offline');
    const pages: Detail['activity'][] = [];
    let offset = 0;
    for (;;) {
      const result = await this.request(new api.Target_Project(item.project), new api.Command_ReadItem(item.id, offset));
      if (!result.ok) return result;
      const current = this.projects.get(item.project);
      if (!current || !this.active(current)) return fail('offline');
      if (!current.items.some(i => i.key === item.key && i.rev === item.rev && i.session === item.session)) return fail('conflict');
      if (!(result.value instanceof api.Result_Detail)) return fail('unavailable');
      const page = result.value.item;
      if (page.summary.id !== item.id || page.summary.sessionId !== item.session) return fail('unavailable');
      if (page.summary.revision !== item.rev) {
        this.invalidate(item.project);
        void this.load();
        return fail('conflict');
      }
      pages.push(page.activity.map(a => ({ kind: a.kind, text: a.text, at: Date.parse(a.at) })));
      if (page.nextActivityOffset === undefined) return ok(detail(page, project, pages.reverse().flat()));
      if (!page.activity.length || page.nextActivityOffset !== offset + page.activity.length) return fail('unavailable');
      offset = page.nextActivityOffset;
    }
  }

  async update(item: Summary, change: Change, text: string): Promise<Answer<{ rev: number }>> {
    const project = this.projects.get(item.project);
    if (!project || !this.active(project)) return fail('offline');
    if (!project.items.some(i => i.id === item.id && i.rev === item.rev && i.session === item.session)) return fail('conflict');
    const result = await this.request(new api.Target_Project(item.project), new api.Command_UpdateItem(item.id, item.rev, action(change, text)));
    const rev = result.ok && result.value instanceof api.Result_Saved && result.value.id === item.id && result.value.revision === item.rev + 1
      ? result.value.revision : null;
    if (!this.closed && this.connection === 'live') {
      this.invalidate(item.project);
      if (rev !== null) { this.saved(item, change, rev); this.publish(); }
      void this.load();
    }
    if (!result.ok) return result;
    return rev === null ? fail('uncertain') : ok({ rev });
  }

  async prompt(session: Session, text: string): Promise<Answer<{ busy: boolean }>> {
    if (!this.sessions.some(s => s.key === session.key && s.id === session.id && s.prompts)) return fail('offline');
    const result = await this.request(new api.Target_Session(session.key), new api.Command_Prompt(text));
    if (!result.ok) return result;
    return result.value instanceof api.Result_Submitted ? ok({ busy: result.value.busy }) : fail('uncertain');
  }

  async rename(session: Session, name: string): Promise<Answer<{ name: string }>> {
    if (!this.sessions.some(s => s.key === session.key && s.id === session.id)) return fail('offline');
    const result = await this.request(new api.Target_Session(session.key), new api.Command_Rename(name));
    if (!result.ok) return result;
    if (!(result.value instanceof api.Result_Renamed)) return fail('uncertain');
    // The session said which name it has: it is listed by it now, not only from its next announcement on.
    const set = result.value.name;
    this.sessions = this.sessions.map(s => (s.key === session.key ? { ...s, name: set } : s));
    this.publish();
    return ok({ name: set });
  }

  async network(operation: NetworkAction) {
    return this.closed || this.connection !== 'live' ? fail('offline') : this.link.network(operation);
  }
  close(): void {
    this.closed = true;
    this.sessions = [];
    this.projects.clear();
    this.tail = null;
    this.link.close();
  }
}
