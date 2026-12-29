// The signed-in Reins view: inbox, sessions, hosts. It owns what is on screen and what the person has typed (in
// memory only, for one account: the page mounts a new App when the account changes). It sends through `Live` and
// never repeats a request by itself.
import type { Change, Detail, Entry, Live, Network, NetworkFailure, Problem, Session, Snapshot, Summary, User } from './live.js';
import { clampAnchoredPanel, focusFirstMenuItem, handleMenuKeydown } from '../../ui/overlay-menu.js';
import { h, icon, MADE, morph, SYNC, type Child } from './dom.js';
import { Parsed, type Align, type Block, type Inline, type Item, type Level } from './markdown.js';
import {
  KIND_WORDS, PAST, account, afterUncertain, ago, agoWords, clock, dateTime, duration, filterSessions, filterShown, gateOf, hostRows, inboxGroups, inboxOrder, isOpen, isPending,
  modesOf, needsText, nextPending, pathParts, peek, pendingCount, problemWords, sessionGroups, sessionOf, sessionOrder, sessionTitle, shortId, span, stamp,
  statusOf, tailFull, waitingOf, type Mode, type Tab,
  accountFragment, itemPlace, namedItem, namedSession, readPlace, sessionPlace, viewPlace, writePlace, type Place,
} from './view-model.js';
import { COUNT_TAG, UNSEEN, bellOf, notices, watch, type Bell, type Note, type Notice, type Permission, type Seen } from './notify.js';

export type Connect = (user: User, receive: (snapshot: Snapshot) => void) => Live;
export interface Environment {
  now(): number;
  /** Minutes east of UTC that the reader's clock shows at an instant. */
  zone(at: number): number;
  /** The address Pi hosts are told to use: this page's origin. */
  readonly origin: string;
  phone(): boolean;
  copy(text: string): Promise<void>;
  reload(): void;
  /** Whether this browser lets the page show notifications. */
  permission(): Permission;
  /** Asks the person with the browser's own prompt; what the browser lets the page do after it. */
  askPermission(): Promise<Permission>;
  /** Shows a notification; `clicked` runs when the person clicks it. `null`: the browser refused to show one. */
  notify(note: Note, clicked: () => void): Shown | null;
  /** Whether the page is what the person looks at: visible and focused. */
  inFront(): boolean;
  toFront(): void;
  /** Whether the person chose to be notified. The choice is kept in this browser. */
  notifying(): boolean;
  setNotifying(on: boolean): void;
}
/** A notification that is shown. */
export interface Shown { close(): void }

type View = 'inbox' | 'sessions' | 'hosts';
type Outcome =
  | { readonly type: 'conflict' }
  | { readonly type: 'uncertain'; readonly before: Summary; checking: boolean }
  | { readonly type: 'checked'; readonly result: 'changed' | 'unchanged' | Problem }
  | { readonly type: 'refused'; readonly problem: Problem };
/** `basis`: the revision the person was looking at when they began to write or staged a dismissal; `null` while
 * nothing is written. What was written for one revision is never sent against another without their say-so. */
interface ItemUi { mode: Mode | null; drafts: Partial<Record<Mode, string>>; chosen: number | null; sending: Change | null; outcome: Outcome | null; confirm: boolean; sync: number; basis: number | null }
interface Receipt { readonly at: number; readonly text: string; readonly out: 'idle' | 'working' | Problem }
/** `receipt`: how the last prompt sent from this tab ended. The prompt itself appears among the session's messages
 * once Pi has read it. */
interface SessionUi { draft: string; sending: boolean; receipt: Receipt | null; sync: number }
/** The name being written for the session of one route. It is sent to that route or not at all. */
interface Renaming { readonly route: string; draft: string; sending: boolean; problem: Problem | null }
/** `asked`: the revision of the summary the latest read was started for. */
interface DetailEntry { detail: Detail | null; loading: boolean; problem: Problem | null; asked: number }
interface Dialog { readonly title: string; readonly text: string; readonly ok: string; run(): void }
interface NetworkUi { status: Network | null; problem: Problem | null; busy: boolean; form: boolean; fieldError: string | null }
/** What the page keeps with an entry of the browser's history. `before`: the address of the entry before it, when
 * that entry is this page's too: the way back to a list can then be the browser's own. `key`: the item or the
 * route that was open, which an address does not always tell apart from another. */
interface Mark { readonly before: string | null; readonly key: string | null }
function markOf(state: unknown): Mark {
  const mark: unknown = typeof state === 'object' && state !== null ? (state as { reins?: unknown }).reins : undefined;
  if (typeof mark !== 'object' || mark === null) return { before: null, key: null };
  const { before, key } = mark as { before?: unknown; key?: unknown };
  return { before: typeof before === 'string' ? before : null, key: typeof key === 'string' ? key : null };
}

const TOAST_MS = 4200;
// What the tailnet card says about a failed enrollment, by the reason the gateway gave. A refusal's lead is
// followed by the tailnet's own words.
interface FailureWords { readonly title: string; readonly lead: string; readonly steps: readonly string[] }
const REMOVE_DEVICE = 'Remove this enrollment here, and the device “reins” in the tailnet admin console.';
const UNEXPLAINED: FailureWords = { title: 'The tailnet connection failed',
  lead: 'Remove the failed enrollment before adding a new key. The previous key may already have been used. Check the following:',
  steps: ['Create a fresh key: one-time, not expired, not used before.', 'Turn on HTTPS certificates and MagicDNS in the tailnet; signing in needs HTTPS.', 'If the tailnet approves devices by hand, approve the new Reins node.', 'Check that the node was not removed or disabled in the admin console.'] };
const FAILURES: Record<NetworkFailure, FailureWords> = {
  unreachable: { title: 'Reins could not reach Tailscale',
    lead: "The Reins server got no connection to Tailscale's coordination server within two minutes. The cause is on the network path from where Reins runs, not in your key or your tailnet.",
    steps: ['Ask whoever runs this Reins to check that it may open outbound HTTPS (TCP 443).', 'Then remove this enrollment and join again. The key was normally not used: it works until it expires.'] },
  refused: { title: 'Tailscale refused the key', lead: 'Tailscale answered: ',
    steps: ['Create a fresh auth key: one-time, not expired, not used before.', 'Remove this enrollment and join again with the new key.'] },
  'approval-pending': { title: 'The new device was not approved in time',
    lead: 'Your tailnet approves devices by hand. The node “reins” registered, but it was not approved within two minutes.',
    steps: [REMOVE_DEVICE, 'Join again with a new key and approve the device at once, or create the key as pre-approved.'] },
  'magicdns-off': { title: 'MagicDNS is off in your tailnet', lead: 'The node joined, but without MagicDNS it has no name to sign in at.',
    steps: ['Turn on MagicDNS and HTTPS certificates on the DNS page of the tailnet admin console.', REMOVE_DEVICE, 'Join again with a new key.'] },
  'https-off': { title: 'HTTPS certificates are off in your tailnet', lead: 'The node joined, but the tailnet offers no certificate for its name, and signing in needs HTTPS.',
    steps: ['Turn on HTTPS certificates on the DNS page of the tailnet admin console.', REMOVE_DEVICE, 'Join again with a new key.'] },
  'node-invalid': { title: 'The saved node can no longer sign in',
    lead: 'Reins restarted and could not bring this node back: it was never registered, was removed from the tailnet, or its key expired.',
    steps: ['Remove this enrollment and join again with a new key.'] },
  timeout: { title: 'Joining took longer than two minutes', lead: 'The node did not come up in time, and Reins could not tell why.',
    steps: ['Remove this enrollment and try again with a new key.', "If it happens again, whoever runs this Reins can find the cause in the gateway's log."] },
  internal: { title: 'The node failed on the Reins server', lead: "The tailnet node could not start, or it stopped. The fault is on the Reins server; its gateway's log has the cause.",
    steps: ['Tell whoever runs this Reins.', 'Remove this enrollment before joining again.'] },
};
const NETWORK_POLL_MS = 2000;
/** How near its end a pane counts as scrolled to it: new messages then keep it there. */
const END_PX = 32;
/** Who an entry is from. A call and its output carry the name of their tool, a note that of its sort. */
const WHO: Readonly<Record<Entry['kind'], (entry: Entry) => string>> = {
  user: () => 'You', assistant: () => 'Assistant', thinking: () => 'Thinking',
  call: (entry) => entry.label, output: (entry) => `${entry.label} · ${entry.failed ? 'failed' : 'output'}`,
  note: (entry) => (entry.label === '' ? 'Note' : entry.label),
};
/** What is read in passing is one line until the reader opens it. */
const ASIDE: ReadonlySet<Entry['kind']> = new Set(['thinking', 'call', 'output', 'note']);
/** The elements of rendered Markdown that differ by a heading's level and by a column's alignment. */
const HEADING: Readonly<Record<Level, string>> = { 1: 'h1', 2: 'h2', 3: 'h3', 4: 'h4', 5: 'h5', 6: 'h6' };
const ALIGNED: Readonly<Record<Align, string>> = { left: '', right: '.md-right', center: '.md-center' };
/** The largest number that has room where a list's numbers hang, beside its items. */
const NUMBER_HANGS = 999;
const TITLE = 'Reins';
const BELL_WORDS: Readonly<Record<Bell, string>> = { off: 'off', on: 'on', blocked: 'blocked by the browser', unavailable: 'not available in this browser' };
const NO_ITEM = 'That item is not in the inbox.';
const NO_SESSION = 'That session is not connected.';
const FILTER = 'Filter sessions';
/** The key code of a key that an input method took for itself. */
const IME_KEY = 229;
const SEND_KEY = /Mac|iPhone|iPad/.test(navigator.platform) ? '⌘⏎' : 'Ctrl ⏎';
/** A session on screen is one route: one connection of one Pi process. Two processes may open the same session id,
 * and a reconnect gives a new route; neither is ever the target of what was written for another route. */
const routeOf = (session: Session): string => session.key;
const spinner = (): HTMLElement => h('span.spin', null);
const dot = (kind: 'ok' | 'run' | 'idle' | 'off' | 'bad'): HTMLElement => h(`span.dot.dot-${kind}`, null);

export class App {
  private snapshot: Snapshot = { connection: 'connecting', sessions: [], items: [], loading: true, error: null, transcript: null };
  private view: View = 'inbox';
  private tab: Tab = 'pending';
  private selectedItem: string | null = null;
  private selectedSession: string | null = null;
  private readonly show: { inbox: 'list' | 'detail'; sessions: 'list' | 'detail' } = { inbox: 'list', sessions: 'list' };
  private readonly items = new Map<string, ItemUi>();
  /** By route. What was typed for a route that has left can be copied, never sent. */
  private readonly sessions = new Map<string, SessionUi>();
  private readonly details = new Map<string, DetailEntry>();
  /** The last summary and session seen under a key, for what has left the snapshot while it is open. */
  private readonly knownItems = new Map<string, Summary>();
  private readonly knownSessions = new Map<string, Session>();
  /** The session whose messages the server is asked for; the entries of it that the reader opened; the session
   * whose messages were last brought to their end; and the entry a click opened or closed, until the next rendering. */
  private watched: string | null = null;
  private readonly unfolded = new Set<number>();
  private endShown: string | null = null;
  private toggled: number | null = null;
  /** The entry the reader was last kept at: the place it is to have, and the scroll position that gave it that
   * place as nearly as a scroll position can. */
  private kept: { readonly key: string; readonly at: number; readonly top: number } | null = null;
  /** The Markdown on screen, parsed once per text. */
  private readonly parsed = new Parsed();
  private renaming: Renaming | null = null;
  /** What the filter of the session list holds. It narrows what is listed and nothing else: the open session
   * stays open, and the text goes nowhere. */
  private filter = '';
  private filterSync = 0;
  /** What the lists have shown of items that wait; the notifications this page has open, by tag, each with the
   * items it still stands for; and whether the browser's prompt is open. */
  private seen: Seen = UNSEEN;
  private readonly notes = new Map<string, { readonly shown: Shown; readonly keys: Set<string>; readonly open: string | null }>();
  private asking = false;
  /** What the address named that could not be opened yet, and the item or the route its entry of the browser's
   * history was made for: it is opened once the page holds it, unless the person chose something else meanwhile.
   * Until then the address is left as it is. */
  private wanted: { readonly place: Place; readonly key: string | null } | null = null;
  /** Whether the next address written is a new entry of the browser's history: the person chose what it names. */
  private entry = false;
  /** The view whose list the page's own back arrow is on its way to, through the browser's history. */
  private returning: 'inbox' | 'sessions' | null = null;
  /** The address named Hosts before the page was connected: the tailnet's state is read once it is. */
  private unasked = false;
  private resizing = false;
  private readonly network: NetworkUi = { status: null, problem: null, busy: false, form: false, fieldError: null };
  private lostAt: number | null = null;
  private menu = false;
  private menuWasOpen = false;
  private pairing = false;
  private dialog: Dialog | null = null;
  private dialogOpener: HTMLElement | null = null;
  private revealActiveRow = false;
  private readonly textareaSizes = new WeakMap<HTMLTextAreaElement, string>();
  private toast: { readonly text: string; readonly open: string | null; readonly failed: boolean } | null = null;
  private toastTimer: number | undefined;
  private pollTimer: number | undefined;
  private readonly ticker: number;
  private autoSelected = false;
  private disposed = false;
  /** The page: its header, what it shows, the place of the shared account module's pages, and a narrow screen's tab
   * bar. While an account page is open the module hides `main`, which is only its to hide and to show again: the
   * header and the tab bar stay, and a rendering leaves that attribute alone. */
  private readonly frame = h('div.app', null);
  private readonly main = h('main.main', { id: 'main' });
  private readonly outlet: HTMLElement;
  private head: Node;
  private body: Node;
  private tabs: Node;
  private readonly live: Live;

  constructor(private readonly root: HTMLElement, private readonly user: User, connect: Connect, private readonly env: Environment) {
    this.outlet = h('div', { 'data-account-outlet': true, 'data-account-user-id': user.id, hidden: true });
    this.main.tabIndex = -1;
    const skip = document.createElement('a');
    skip.className = 'skip-link';
    skip.href = '#main';
    skip.textContent = 'Skip to content';
    this.adopt();
    this.head = this.masthead(); this.body = this.build(); this.tabs = this.tabbar();
    this.main.append(this.body);
    this.frame.append(skip, this.head, this.main, this.outlet, this.tabs);
    root.replaceChildren(this.frame);
    root.addEventListener('click', this.onClick);
    root.addEventListener('input', this.onInput);
    document.addEventListener('keydown', this.onKey);
    window.addEventListener('resize', this.onResize);
    // Back and Forward are told by the first; an address edited by hand, and the account module's way back from
    // its pages, by the second.
    window.addEventListener('popstate', this.onAddress);
    window.addEventListener('hashchange', this.onAddress);
    document.addEventListener('account:route', this.onAccount);
    this.ticker = window.setInterval(this.tick, 1000);
    this.live = connect(user, (snapshot) => { if (!this.disposed) this.receive(snapshot); });
    this.record();
  }

  dispose(): void {
    this.disposed = true;
    this.live.close();
    this.closeNotes();
    window.clearInterval(this.ticker);
    window.clearTimeout(this.toastTimer);
    window.clearTimeout(this.pollTimer);
    this.root.removeEventListener('click', this.onClick);
    this.root.removeEventListener('input', this.onInput);
    document.removeEventListener('keydown', this.onKey);
    window.removeEventListener('resize', this.onResize);
    window.removeEventListener('popstate', this.onAddress);
    window.removeEventListener('hashchange', this.onAddress);
    document.removeEventListener('account:route', this.onAccount);
    this.root.replaceChildren();
    // The count of what waits is this account's: it does not outlive its page in the tab's title.
    document.title = TITLE;
  }

  // ── State ────────────────────────────────────────────────────────────────────────────────────────────────────────
  private receive(snapshot: Snapshot): void {
    if (this.snapshot.connection === 'live' && snapshot.connection !== 'live') this.lostAt = this.env.now();
    if (snapshot.connection === 'live') this.lostAt = null;
    this.snapshot = snapshot;
    this.tell(snapshot);
    for (const item of snapshot.items) {
      this.knownItems.set(item.key, item);
      this.carry(item);
    }
    for (const session of snapshot.sessions) this.knownSessions.set(routeOf(session), session);
    this.seek();
    this.firstSession();
    // Not while the address names an item that is still to be opened: that one is the first to be open.
    if (!this.autoSelected && !this.env.phone() && snapshot.items.length > 0 && this.wanted === null) {
      this.autoSelected = true;
      if (this.selectedItem === null) this.selectedItem = inboxOrder(snapshot.items, 'pending')[0]?.key ?? null;
    }
    this.askUnasked();
    this.ensureDetail();
    this.render();
  }
  /** What was written and staged for an item, after the item may have changed. While something is being sent for it,
   * the answer to that decides over the text: the item may have changed because of it. */
  private carry(item: Summary): void {
    const ui = this.items.get(item.key);
    if (ui === undefined || ui.sending !== null) return;
    // A staged dismissal was a decision about the revision on screen then; it does not carry over.
    if (ui.basis !== null && ui.basis !== item.rev) ui.confirm = false;
    // What was written as an answer or a note for an item that can no longer take one stays on screen: it moves
    // into the follow-up box, where the person decides.
    const modes = modesOf(item);
    for (const mode of ['answer', 'done'] as const) {
      const text = ui.drafts[mode] ?? '';
      if (modes.includes(mode) || text.trim() === '') continue;
      const followup = ui.drafts.followup ?? '';
      ui.drafts.followup = followup.trim() === '' ? text : `${followup}\n\n${text}`;
      delete ui.drafts[mode];
      ui.chosen = null; ui.mode = 'followup'; ui.sync++;
    }
  }
  private itemUi(key: string): ItemUi {
    let ui = this.items.get(key);
    if (ui === undefined) { ui = { mode: null, drafts: {}, chosen: null, sending: null, outcome: null, confirm: false, sync: 0, basis: null }; this.items.set(key, ui); }
    return ui;
  }
  private sessionUi(key: string): SessionUi {
    let ui = this.sessions.get(key);
    if (ui === undefined) { ui = { draft: '', sending: false, receipt: null, sync: 0 }; this.sessions.set(key, ui); }
    return ui;
  }
  private currentItem(): Summary | null { return this.selectedItem === null ? null : this.snapshot.items.find((item) => item.key === this.selectedItem) ?? null; }
  private currentSession(): Session | null { return this.selectedSession === null ? null : this.snapshot.sessions.find((session) => routeOf(session) === this.selectedSession) ?? null; }

  /** Reads the open item when no read was started for its current revision. Only while live: a stale detail stays.
   * Not while something is being sent for it: it is then left, or read once, when that was answered. */
  private ensureDetail(): void {
    const item = this.currentItem();
    if (item === null || this.snapshot.connection !== 'live' || (this.items.get(item.key)?.sending ?? null) !== null) return;
    const entry = this.details.get(item.key);
    if (entry !== undefined && (entry.loading || entry.asked === item.rev)) return;
    this.readDetail(item);
  }
  private readDetail(item: Summary, again = false): void {
    const entry: DetailEntry = { detail: this.details.get(item.key)?.detail ?? null, loading: true, problem: null, asked: item.rev };
    this.details.set(item.key, entry);
    void this.live.read(item).then((answer) => {
      if (this.disposed || this.details.get(item.key) !== entry) return;
      entry.loading = false;
      if (answer.ok) entry.detail = answer.value; else entry.problem = answer.error;
      // `conflict` on a read says the answer was older than what the list knows. A read changes nothing, so it is
      // asked once more for the item as the list has it now; after that the person decides.
      const current = this.snapshot.items.find((candidate) => candidate.key === item.key);
      if (!answer.ok && answer.error === 'conflict' && !again && current !== undefined && this.snapshot.connection === 'live') { this.readDetail(current, true); return; }
      // The revision may have moved while this read was under way: then the current one is read now.
      this.ensureDetail();
      this.render();
    });
  }
  /** The detail on screen is the one of the item's current revision. */
  private fresh(item: Summary): boolean { const entry = this.details.get(item.key); return entry !== undefined && !entry.loading && entry.detail?.rev === item.rev; }
  /** The item moved to another revision after the person began to write. */
  private moved(item: Summary, ui: ItemUi): boolean { return ui.basis !== null && ui.basis !== item.rev; }
  private touch(item: Summary, ui: ItemUi): void { if (ui.basis === null) ui.basis = item.rev; }
  private openItem(key: string): void {
    const item = this.snapshot.items.find((candidate) => candidate.key === key);
    if (item === undefined) return;
    if (!isPending(item) && this.tab === 'pending') this.tab = 'all';
    this.view = 'inbox'; this.selectedItem = key; this.show.inbox = 'detail';
    const entry = this.details.get(key);
    if (entry !== undefined && entry.detail === null && !entry.loading) this.details.delete(key);
    this.ensureDetail();
  }
  private bell(): Bell { return bellOf(this.env.permission(), this.env.notifying()); }
  /** Follows what waits. A notification of an item that waits no longer is taken back; what began to wait is
   * told to the browser while notifications are on and the page is not in front, where it shows the item itself. */
  private tell(snapshot: Snapshot): void {
    const { seen, began, ended } = watch(this.seen, snapshot);
    this.seen = seen;
    for (const [tag, note] of this.notes) {
      for (const key of ended) note.keys.delete(key);
      if (note.keys.size === 0) this.closeNote(tag);
    }
    if (began.length === 0 || this.bell() !== 'on' || this.env.inFront()) return;
    const counting = this.notes.get(COUNT_TAG);
    for (const notice of notices(began, counting === undefined ? [] : [...counting.keys])) this.showNote(notice);
  }
  private showNote({ note, keys, open }: Notice): void {
    // One of the same tag is closed first: the browser would put the new one in its place without a sign.
    this.closeNote(note.tag);
    const shown = this.env.notify(note, () => this.clickNote(note.tag));
    if (shown !== null) this.notes.set(note.tag, { shown, keys: new Set(keys), open });
  }
  private closeNote(tag: string): void {
    const note = this.notes.get(tag);
    if (note === undefined) return;
    this.notes.delete(tag);
    note.shown.close();
  }
  private closeNotes(): void { for (const tag of [...this.notes.keys()]) this.closeNote(tag); }
  /** A click on a notification brings the page to the front with its item open, as a click on the item's row
   * opens it; with the Inbox list for an item that is no longer listed and for a notification that counts. It
   * is the person's choice, and so a new entry of the browser's history. */
  private clickNote(tag: string): void {
    const note = this.notes.get(tag);
    if (this.disposed || note === undefined) return;
    this.env.toFront();
    this.closeNote(tag);
    // As a click beside them: a confirmation that is open is cancelled, and the person's menu closes.
    this.dialog = null; this.dialogOpener = null; this.menu = false;
    const item = note.open === null ? undefined : this.snapshot.items.find((candidate) => candidate.key === note.open);
    if (accountFragment(window.location.hash)) { this.leaveAccount(item === undefined ? viewPlace('inbox') : itemPlace(item)); return; }
    this.choice();
    if (item === undefined) { this.view = 'inbox'; this.show.inbox = 'list'; }
    else { this.toast = null; this.openItem(item.key); }
    this.follow();
    this.render();
  }
  /** The person's click on the control. Turning on needs the browser's permission, which is asked for once. */
  private toggleNotify(): void {
    const bell = this.bell();
    if (bell === 'on') { this.env.setNotifying(false); this.closeNotes(); return; }
    if (bell !== 'off' || this.asking) return;
    if (this.env.permission() === 'granted') { this.env.setNotifying(true); return; }
    this.asking = true;
    void this.env.askPermission().then((permission) => {
      this.asking = false;
      if (permission === 'granted') this.env.setNotifying(true);
      this.render();
    });
  }
  private say(text: string, open: string | null = null): void { this.announce(text, open, false); }
  /** Says in passing what was not done: it is not marked as done. */
  private sayFailed(text: string, open: string | null = null): void { this.announce(text, open, true); }
  private announce(text: string, open: string | null, failed: boolean): void {
    this.toast = { text, open, failed };
    window.clearTimeout(this.toastTimer);
    this.toastTimer = window.setTimeout(() => { this.toast = null; this.render(); }, TOAST_MS);
  }

  // ── Sending ──────────────────────────────────────────────────────────────────────────────────────────────────────
  private send(change: Change): void {
    const item = this.currentItem();
    if (item === null) return;
    const ui = this.itemUi(item.key);
    if (ui.sending !== null || gateOf(this.snapshot, item.project) !== null || ui.outcome?.type === 'uncertain') return;
    // Never against a revision the person has not seen, and never with text written for another one.
    if (!this.fresh(item) || this.moved(item, ui)) return;
    if (change === 'dismiss' && !ui.confirm) return;
    const mode: Mode | null = change === 'answer' || change === 'done' || change === 'followup' ? change : null;
    const text = mode === null ? '' : (ui.drafts[mode] ?? '').trim();
    if (needsText(change) && text === '') return;
    ui.sending = change; ui.outcome = null;
    this.render();
    void this.live.update(item, change, text).then((answer) => {
      if (this.disposed) return;
      ui.sending = null; ui.confirm = false;
      if (answer.ok) {
        const next = change === 'followup' ? item.key : nextPending(this.snapshot.items, item);
        if (mode !== null) { ui.drafts[mode] = ''; ui.sync++; }
        ui.chosen = null;
        if (Object.values(ui.drafts).every((value) => value === undefined || value === '')) ui.basis = null;
        this.say(`${item.id} ${PAST[change]} · saved as r${answer.value.rev}`, change === 'followup' ? null : item.key);
        if (change !== 'followup' && this.selectedItem === item.key) { this.selectedItem = next; if (next === null) this.show.inbox = 'list'; }
      } else if (answer.error === 'conflict') {
        ui.outcome = { type: 'conflict' };
        this.live.refresh();
      } else if (answer.error === 'uncertain') {
        ui.outcome = { type: 'uncertain', before: item, checking: false };
      } else {
        ui.outcome = { type: 'refused', problem: answer.error };
      }
      this.carry(this.knownItems.get(item.key) ?? item);
      this.ensureDetail();
      this.render();
      // What was not saved is said with the item, and over the page when the person went on to something else.
      if (answer.ok || this.reading(item)) return;
      this.sayFailed(answer.error === 'uncertain' ? `${item.id} may or may not have been saved.` : `${item.id} was not saved. ${problemWords(answer.error)}`, item.key);
      this.render();
    });
  }
  /** Whether the item is what the person has open on screen. */
  private reading(item: Summary): boolean {
    return this.view === 'inbox' && this.selectedItem === item.key && !this.covered() && (!this.env.phone() || this.show.inbox === 'detail');
  }
  /** After a send that was not confirmed: read the item and say what is there. Nothing is sent again. */
  private readAgain(): void {
    const key = this.selectedItem, item = key === null ? null : this.knownItems.get(key) ?? null;
    if (key === null || item === null) return;
    const ui = this.itemUi(key), outcome = ui.outcome;
    if (outcome === null || outcome.type !== 'uncertain' || outcome.checking) return;
    outcome.checking = true;
    this.render();
    void this.live.read(item).then((answer) => {
      if (this.disposed || ui.outcome !== outcome) return;
      if (answer.ok) {
        this.details.set(key, { detail: answer.value, loading: false, problem: null, asked: answer.value.rev });
        ui.outcome = { type: 'checked', result: afterUncertain(outcome.before, answer.value) };
        this.live.refresh();
      } else ui.outcome = { type: 'checked', result: answer.error };
      this.render();
    });
  }
  /** Sends the name that was written for the open session. An empty one takes the session's name away. Pi says
   * which name it set; the list then has it from the session itself. */
  private rename(): void {
    const session = this.currentSession(), renaming = this.renaming;
    if (session === null || renaming === null || renaming.route !== routeOf(session) || renaming.sending || this.snapshot.connection !== 'live') return;
    const name = renaming.draft.trim();
    if (name === session.name) { this.closeRename(); return; }
    renaming.sending = true; renaming.problem = null;
    this.render();
    void this.live.rename(session, name).then((answer) => {
      if (this.disposed) return;
      // The box still belongs to the open session, whether or not it is on screen now.
      const kept = this.renaming === renaming && this.currentSession() !== null;
      if (answer.ok) { if (kept) this.closeRename(); return; }
      const left = this.renamingLeft();
      if (kept) { renaming.sending = false; renaming.problem = answer.error; } else if (this.renaming === renaming) this.renaming = null;
      this.render();
      // A name that was not set is said where it is seen: in its box, and over the page when the box is not on
      // screen (another session is open, this one left, or a narrow screen shows the list).
      const box = kept ? this.root.querySelector<HTMLElement>('.r-rename') : null;
      if (box !== null && box.offsetParent !== null) { if (!left) box.querySelector<HTMLInputElement>('input')?.focus(); return; }
      this.sayFailed(answer.error === 'uncertain' ? `Not confirmed: “${sessionTitle(session)}” may or may not have been renamed.` : `“${sessionTitle(session)}” was not renamed. ${problemWords(answer.error)}`);
      this.render();
    });
  }
  private prompt(): void {
    const session = this.currentSession();
    if (session === null || !session.prompts || this.snapshot.connection !== 'live') return;
    const ui = this.sessionUi(routeOf(session)), text = ui.draft.trim();
    if (ui.sending || text === '') return;
    ui.sending = true;
    this.render();
    // The session object of the selected route. If that route ends meanwhile the answer is a refusal or `uncertain`;
    // the text is never sent to another route.
    void this.live.prompt(session, text).then((answer) => {
      if (this.disposed) return;
      ui.sending = false;
      if (answer.ok) { ui.receipt = { at: this.env.now(), text, out: answer.value.busy ? 'working' : 'idle' }; ui.draft = ''; ui.sync++; }
      else ui.receipt = { at: this.env.now(), text, out: answer.error };
      this.render();
    });
  }
  private askNetwork(action: 'status' | 'disconnect' | { authKey: string }): void {
    const net = this.network;
    if (net.busy) return;
    net.busy = true; net.problem = null;
    window.clearTimeout(this.pollTimer);
    this.render();
    void this.live.network(action).then((answer) => {
      if (this.disposed) return;
      net.busy = false;
      if (answer.ok) {
        net.status = answer.value;
        if (answer.value.state !== 'off') net.form = false;
        if (answer.value.state === 'connecting') this.pollTimer = window.setTimeout(() => { if (this.view === 'hosts') this.askNetwork('status'); }, NETWORK_POLL_MS);
      } else net.problem = answer.error;
      this.render();
    });
  }

  // ── Events ───────────────────────────────────────────────────────────────────────────────────────────────────────
  private readonly onClick = (event: MouseEvent): void => {
    const target = event.target instanceof Element ? event.target : null;
    const element = target?.closest<HTMLElement>('[data-act]') ?? null;
    if (element === null) {
      if (this.menu) { this.menu = false; this.render(); }
      return;
    }
    if (element instanceof HTMLButtonElement && element.disabled) return;
    const value = element.dataset['v'] ?? '', key = element.dataset['key'] ?? '';
    switch (element.dataset['act']) {
      case 'nav':
        if (accountFragment(window.location.hash)) { this.menu = false; this.leaveAccount(viewPlace(value as View)); return; }
        // Another view is a new entry of the browser's history. The name of the view on screen leads to its list
        // as the back arrow does.
        if (value === this.view) { if (this.env.phone()) this.toList(); }
        else { this.choice(); this.view = value as View; if (this.env.phone() && this.view !== 'hosts') this.show[this.view] = 'list'; }
        this.menu = false;
        if (this.view === 'hosts') this.askNetwork('status');
        if (this.view === 'hosts' && element.dataset['pair'] === '1') this.pairing = true;
        this.firstSession();
        break;
      case 'menu': this.menu = !this.menu; break;
      case 'theme': {
        const nextTheme = value !== '' ? value : (document.documentElement.dataset['theme'] === 'dark' ? 'light' : 'dark');
        document.dispatchEvent(new CustomEvent('ui:theme-choice', { detail: nextTheme }));
        this.menu = false;
        break;
      }
      case 'host-sessions':
        this.choice();
        this.view = 'sessions';
        this.filter = value;
        this.filterSync++;
        if (this.env.phone()) this.show.sessions = 'list';
        this.firstSession();
        break;
      // The click was on the state the row showed. If the browser's side has changed since, the row is shown
      // anew and nothing else is done: the next click is on what is seen.
      case 'notify': if (value === this.bell()) this.toggleNotify(); break;
      case 'retry': this.live.refresh(); break;
      case 'reload': this.env.reload(); break;
      case 'tab': this.tab = value as Tab; break;
      case 'open-item': this.toast = null; this.choice(); this.openItem(key); break;
      case 'open-session': this.choice(); this.view = 'sessions'; this.selectedSession = key; this.show.sessions = 'detail'; break;
      case 'back': this.toList(); break;
      case 'close-item': this.wanted = null; this.selectedItem = null; this.show.inbox = 'list'; break;
      case 'step': this.step(Number(value)); break;
      case 'choose': this.choose(Number(value)); break;
      case 'mode': if (this.selectedItem !== null) this.itemUi(this.selectedItem).mode = value as Mode; break;
      case 'send': this.send(value as Change); return;
      case 'confirm-dismiss': { const item = this.currentItem(); if (item !== null) { const ui = this.itemUi(item.key); ui.confirm = value === '1' && this.fresh(item) && !this.moved(item, ui); if (ui.confirm) this.touch(item, ui); } break; }
      case 'adopt': { const item = this.currentItem(); if (item !== null && this.fresh(item)) { const ui = this.itemUi(item.key); ui.basis = item.rev; ui.outcome = null; } break; }
      case 'discard': if (this.selectedItem !== null) { const ui = this.itemUi(this.selectedItem); ui.drafts = {}; ui.chosen = null; ui.confirm = false; ui.basis = null; ui.outcome = null; ui.sync++; } break;
      case 'outcome-clear': if (this.selectedItem !== null) this.itemUi(this.selectedItem).outcome = null; break;
      case 'reread': this.readAgain(); return;
      case 'read-item': { const item = this.currentItem(); if (item !== null) this.readDetail(item); break; }
      case 'next-pending': if (this.selectedItem !== null) { this.itemUi(this.selectedItem).outcome = null; const from = this.knownItems.get(this.selectedItem); this.selectedItem = from === undefined ? null : nextPending(this.snapshot.items, from); if (this.selectedItem === null) this.show.inbox = 'list'; this.ensureDetail(); } break;
      case 'prompt': this.prompt(); return;
      case 'unfold': { const entry = Number(key); if (!this.unfolded.delete(entry)) this.unfolded.add(entry); this.toggled = entry; break; }
      case 'rename-open': { const session = this.currentSession(); if (session !== null) this.renaming = { route: routeOf(session), draft: session.name, sending: false, problem: null }; this.render(); this.focusRename(); return; }
      case 'rename-cancel': this.closeRename(); return;
      case 'rename-save': this.rename(); return;
      case 'filter-clear': this.clearFilter(); return;
      case 'filter-clear-inline': this.clearFilter(); return;
      case 'copy': void this.env.copy(element.dataset['text'] ?? '').then(() => { this.say('Copied'); this.render(); }, () => { this.sayFailed('Could not copy. Select the text instead.'); this.render(); }); return;
      case 'pair': this.pairing = value === '1'; break;
      case 'tn-form': this.network.form = value === '1'; this.network.fieldError = null; break;
      case 'tn-join': this.join(); return;
      case 'tn-status': this.askNetwork('status'); return;
      case 'tn-disconnect':
        this.dialogOpener = document.activeElement instanceof HTMLElement ? document.activeElement : null;
        this.dialog = { title: 'Disconnect your tailnet?', text: 'The tailnet address stops working at once, for you and for any host that uses it. Joining again needs a new one-time key.', ok: 'Disconnect', run: () => this.askNetwork('disconnect') };
        break;
      case 'dialog-cancel': if (target === element || element instanceof HTMLButtonElement) { this.closeDialog(); return; } else return;
      case 'dialog-ok': { const dialog = this.dialog; this.dialog = null; this.dialogOpener = null; dialog?.run(); break; }
      case 'account': this.menu = false; break;
      default: return;
    }
    this.follow();
    this.render();
  };
  /** Whether a narrow screen shows the open session at all, and whether a session is open beside the list, depend
   * on the width. */
  private readonly onResize = (): void => {
    if (this.resizing) return;
    this.resizing = true;
    window.requestAnimationFrame(() => { this.resizing = false; this.firstSession(); this.render(); });
  };

  // ── Address ──────────────────────────────────────────────────────────────────────────────────────────────────────
  /** The address of what is on screen, and the item or the route it names. A narrow screen shows an item or a
   * session only over its list; a wide one has it open beside the list. */
  private shown(): { readonly fragment: string; readonly key: string | null } {
    const view = this.view, open = view !== 'hosts' && (!this.env.phone() || this.show[view] === 'detail');
    const item = open && view === 'inbox' && this.selectedItem !== null ? this.knownItems.get(this.selectedItem) : undefined;
    const session = open && view === 'sessions' && this.selectedSession !== null ? this.knownSessions.get(this.selectedSession) : undefined;
    if (item !== undefined) return { fragment: writePlace(itemPlace(item)), key: item.key };
    if (session !== undefined) return { fragment: writePlace(sessionPlace(session)), key: routeOf(session) };
    return { fragment: writePlace(viewPlace(view)), key: null };
  }
  /** Writes the address of what is on screen, unless the address is the account module's or names what is still
   * to be opened. What the person chose is a new entry of the browser's history; everything else takes the place
   * of the current one. */
  private record(): void {
    const entry = this.entry, fragment = window.location.hash, shown = this.shown();
    this.entry = false;
    if (accountFragment(fragment) || this.wanted !== null) return;
    // Compared as read, not as written: a browser may spell the same address in another way.
    const place = readPlace(fragment), current = place === null ? null : writePlace(place), mark = markOf(window.history.state);
    if (current === shown.fragment && mark.key === shown.key) return;
    try {
      if (entry) window.history.pushState({ reins: { before: current, key: shown.key } }, '', shown.fragment);
      else window.history.replaceState({ reins: { before: mark.before, key: shown.key } }, '', shown.fragment);
    } catch {
      // A browser may refuse (Safari allows a hundred in half a minute). The page goes on with the address it has.
    }
  }
  /** Shows what the address names: the view at once, and an item or a session as soon as `seek` can tell which.
   * An address that names nothing of Reins, as those of the account pages do, leaves the page as it is. */
  private adopt(): void {
    const place = readPlace(window.location.hash);
    if (place === null) return;
    this.wanted = null;
    if (place.view === 'hosts' && this.view !== 'hosts') this.unasked = true;
    this.view = place.view;
    if (place.view === 'hosts') return;
    if (place.view === 'inbox' ? place.item === null : place.session === null) {
      // A wide screen keeps what is open beside the list; the address is then written with it.
      if (this.env.phone()) this.show[place.view] = 'list';
      return;
    }
    this.wanted = { place, key: markOf(window.history.state).key };
    this.seek();
    if (this.wanted === null) return;
    // Until it can be opened, nothing else stands under its address: another item or session that is open in this
    // view is closed. What was written for that one stays with it.
    const fragment = writePlace(place);
    const item = this.selectedItem === null ? undefined : this.knownItems.get(this.selectedItem), session = this.selectedSession === null ? undefined : this.knownSessions.get(this.selectedSession);
    if (place.view === 'inbox' ? item !== undefined && writePlace(itemPlace(item)) === fragment : session !== undefined && writePlace(sessionPlace(session)) === fragment) return;
    if (place.view === 'inbox') this.selectedItem = null; else this.selectedSession = null;
    this.show[place.view] = 'list';
  }
  /** Opens what the address named. The very item or route that the entry of the browser's history was made for is
   * opened at once while the page knows it, connected or not: Back shows what was left, with what was written for
   * it. Otherwise it is what the page holds under that address as soon as it is connected. What it does not hold is
   * said, over the list, once that can be told: of a session with the connection, which brings all of them; of an
   * item when every list has been read. */
  private seek(): void {
    const wanted = this.wanted;
    if (wanted === null) return;
    const { place, key } = wanted, view = place.view, fragment = writePlace(place);
    const live = this.snapshot.connection === 'live', complete = live && (view !== 'inbox' || !this.snapshot.loading);
    const item = key === null ? undefined : this.knownItems.get(key), session = key === null ? undefined : this.knownSessions.get(key);
    let found: string | null = null;
    if (item !== undefined && writePlace(itemPlace(item)) === fragment) found = item.key;
    else if (session !== undefined && writePlace(sessionPlace(session)) === fragment) found = routeOf(session);
    else if (live) {
      const listed = namedSession(this.snapshot.sessions, place);
      found = listed === null ? namedItem(this.snapshot.items, place)?.key ?? null : routeOf(listed);
    }
    if (found === null && !complete) return;
    this.wanted = null;
    if (view === 'hosts') return;
    if (found === null) {
      this.show[view] = 'list';
      this.sayFailed(view === 'inbox' ? NO_ITEM : NO_SESSION);
    } else {
      // On a wide screen what is already open beside its list stays as it is there, chosen by the person or not.
      const show = !this.env.phone() && found === (view === 'inbox' ? this.selectedItem : this.selectedSession) ? this.show[view] : 'detail';
      if (view === 'inbox') { this.openItem(found); this.selectedItem = found; } else this.selectedSession = found;
      this.show[view] = show;
    }
    this.follow();
  }
  /** The person chose what is shown next: its address is a new entry of the browser's history, and what an
   * earlier address named is no longer to be opened. A key or an arrow that moves through a list ends that wait
   * as well (`step`, `stepSession`), and so does going back to a list or closing what is open (`toList`,
   * `close-item`); nothing else does. */
  private choice(): void { this.entry = true; this.wanted = null; }
  /** An account page is open: it stands where the page's own view is. */
  private covered(): boolean { return this.main.hasAttribute('hidden'); }
  /** The account module opened one of its pages, or closed them. */
  private readonly onAccount = (): void => this.render();
  /** From an account page to a place of this page. Nothing is opened in place behind the account pages: the address
   * is a navigation that the account module routes like any other, and may hold back; the page shows what an address
   * of its own names (`onAddress`). Rendered first: a rendering after it would write the address of what is on
   * screen now. */
  private leaveAccount(place: Place): void {
    this.render();
    window.location.hash = writePlace(place);
  }
  private askUnasked(): void {
    if (!this.unasked || this.snapshot.connection !== 'live') return;
    this.unasked = false;
    if (this.view === 'hosts') this.askNetwork('status');
  }
  /** Back, Forward, or an address that was edited: the page shows what the address says now. */
  private readonly onAddress = (): void => {
    this.adopt();
    // The back arrow came this way for the list, whatever that entry has come to name since it was left.
    if (this.returning !== null && this.view === this.returning) { this.wanted = null; this.show[this.returning] = 'list'; }
    this.returning = null;
    this.askUnasked();
    this.firstSession();
    this.follow();
    this.render();
  };
  /** From what a narrow screen shows over a list, back to that list. Where the entry before this one in the
   * browser's history is that list, this is the browser's Back; otherwise the list takes the place of this entry,
   * so that the page is never left this way. */
  private toList(): void {
    const view = this.view;
    if (view === 'hosts' || this.show[view] === 'list') return;
    // The person chose the list: what an address named is not opened over it later.
    this.wanted = null;
    if (markOf(window.history.state).before === writePlace(viewPlace(view))) { this.returning = view; window.history.back(); return; }
    this.show[view] = 'list';
  }
  /** The session that is open in Sessions is the one whose messages the server is asked for. A narrow screen that
   * shows the list keeps it: whether the session is visible then depends on the width alone. */
  private follow(): void {
    const session = this.view === 'sessions' ? this.currentSession() : null;
    const route = session === null ? null : routeOf(session);
    if (route === this.watched) return;
    this.watched = route;
    this.unfolded.clear();
    this.renaming = null;
    this.live.watch(session);
  }
  private focusRename(): void {
    const input = this.root.querySelector<HTMLInputElement>('input[data-draft="rename"]');
    input?.focus(); input?.select();
  }
  /** Whether the person went on to something else than the name being written: the keyboard is then left there. */
  private renamingLeft(): boolean {
    const active = document.activeElement;
    return active !== null && active !== document.body && this.root.querySelector('.r-rename')?.contains(active) !== true;
  }
  /** Ends the writing of a name. The keyboard is back at the button that began it. */
  private closeRename(): void {
    const left = this.renamingLeft();
    this.renaming = null;
    this.render();
    if (!left) this.root.querySelector<HTMLElement>('[data-act="rename-open"]')?.focus();
  }
  /** The sessions that are listed, in the list's order: those the filter leaves. */
  private listed(): Session[] { return sessionOrder(filterSessions(this.snapshot.sessions, this.filter)); }
  /** The filter's field, while it is on screen. */
  private filterField(): HTMLInputElement | null {
    const field = this.root.querySelector<HTMLInputElement>('input[data-draft="filter"]');
    return field === null || field.offsetParent === null ? null : field;
  }
  /** Empties the filter. The keyboard is in its field afterwards, if the list still has one. */
  private clearFilter(): void {
    this.filter = ''; this.filterSync++;
    this.firstSession();
    this.render();
    this.filterField()?.focus();
  }
  /** Beside the list a wide screen shows a session: the first one listed, until the person chooses. */
  private firstSession(): void {
    if (this.view !== 'sessions' || this.env.phone() || this.selectedSession !== null || this.wanted !== null) return;
    // Selected, not opened over the list: a screen that turns narrow later still shows its list.
    const first = this.listed()[0];
    if (first === undefined) return;
    this.selectedSession = routeOf(first);
    this.follow();
  }
  private closeDialog(): void {
    const opener = this.dialogOpener;
    this.dialog = null;
    this.dialogOpener = null;
    this.render();
    if (opener !== null && opener.isConnected) opener.focus();
  }
  /** The session `direction` rows from the open one in the list; the first when none is open or the open one is
   * not listed. */
  private stepSession(direction: number): void {
    const order = this.listed(), index = order.findIndex((session) => routeOf(session) === this.selectedSession);
    const next = order[index < 0 ? 0 : index + direction];
    if (next !== undefined) { this.selectedSession = routeOf(next); this.show.sessions = 'detail'; this.wanted = null; this.revealActiveRow = true; }
  }
  private join(): void {
    const input = this.root.querySelector<HTMLInputElement>('#r-tn-key');
    if (input === null) return;
    const authKey = input.value.trim();
    // The key is read from the field for this one request and is held nowhere else.
    input.value = '';
    if (authKey === '') { this.network.fieldError = 'Paste the one-time auth key.'; this.render(); return; }
    this.network.fieldError = null;
    this.askNetwork({ authKey });
  }
  private step(direction: number): void {
    const order = inboxOrder(this.snapshot.items, this.tab), index = order.findIndex((item) => item.key === this.selectedItem);
    const next = order[index < 0 ? 0 : index + direction];
    if (next !== undefined) { this.selectedItem = next.key; this.show.inbox = 'detail'; this.wanted = null; this.revealActiveRow = true; this.ensureDetail(); }
  }
  private choose(index: number): void {
    const item = this.currentItem(), detail = item === null ? null : this.details.get(item.key)?.detail ?? null;
    if (item === null || detail === null || item.kind !== 'q' || !isOpen(item)) return;
    const option = detail.options[index];
    if (option === undefined) return;
    const ui = this.itemUi(item.key);
    if (ui.sending !== null || !this.fresh(item) || this.moved(item, ui)) return;
    this.touch(item, ui);
    ui.chosen = index; ui.mode = 'answer'; ui.drafts.answer = option; ui.sync++;
  }
  private readonly onInput = (event: Event): void => {
    const element = event.target;
    if (element instanceof HTMLInputElement && element.dataset['draft'] === 'rename') { if (this.renaming !== null) this.renaming.draft = element.value; return; }
    if (element instanceof HTMLInputElement && element.dataset['draft'] === 'filter') { this.filter = element.value; this.firstSession(); this.render(); return; }
    if (!(element instanceof HTMLTextAreaElement)) return;
    const key = element.dataset['item'] ?? '';
    if (element.dataset['draft'] === 'item') {
      const ui = this.itemUi(key), mode = element.dataset['mode'] as Mode, item = this.knownItems.get(key);
      ui.drafts[mode] = element.value;
      if (item !== undefined) this.touch(item, ui);
      if (Object.values(ui.drafts).every((value) => value === undefined || value === '') && !ui.confirm) ui.basis = null;
      const option = ui.chosen === null ? undefined : this.details.get(key)?.detail?.options[ui.chosen];
      if (option === undefined || !element.value.startsWith(option)) ui.chosen = null;
    } else if (element.dataset['draft'] === 'session') this.sessionUi(element.dataset['route'] ?? '').draft = element.value;
    else return;
    // The buttons and the option marks follow the text; the textarea itself is kept by morph.
    this.render();
  };
  private readonly onKey = (event: KeyboardEvent): void => {
    if (this.dialog !== null) { if (event.key === 'Escape') { event.preventDefault(); this.closeDialog(); } return; }
    const target = event.target instanceof HTMLElement ? event.target : null;
    if (target !== null && !this.root.contains(target) && target !== document.body) return;
    if (this.menu) {
      const menuEl = this.root.querySelector<HTMLElement>('.r-menu');
      const triggerEl = this.root.querySelector<HTMLElement>('.r-user-button');
      if (handleMenuKeydown(event, menuEl, { onClose: () => { this.menu = false; this.render(); }, returnFocusTo: triggerEl })) return;
    }
    // Under an account page no key is this page's, but for the one that closes the menu of its header.
    if (this.covered() && !(this.menu && event.key === 'Escape')) return;
    // A key pressed inside a composition of an input method belongs to that composition: its Enter is not "save".
    // Safari sends the key that ends one after the composition, marked only by this key code.
    if (event.isComposing || event.keyCode === IME_KEY) return;
    const typing = target instanceof HTMLTextAreaElement || target instanceof HTMLInputElement;
    if (target instanceof HTMLInputElement && target.dataset['draft'] === 'rename' && (event.key === 'Enter' || event.key === 'Escape')) {
      event.preventDefault();
      if (event.key === 'Enter') this.rename(); else this.closeRename();
      return;
    }
    // In the filter Enter opens the first session listed, and Escape empties it. Escape in an empty one is the
    // Escape of any text field.
    if (target instanceof HTMLInputElement && target.dataset['draft'] === 'filter' && (event.key === 'Enter' || (event.key === 'Escape' && this.filter !== ''))) {
      event.preventDefault();
      if (event.key === 'Escape') { this.clearFilter(); return; }
      const first = this.listed()[0];
      if (first === undefined) return;
      // Chosen by the person, as a click on that row is.
      this.choice();
      this.selectedSession = routeOf(first); this.show.sessions = 'detail';
      this.follow();
      this.render();
      // A narrow screen now shows the session over the list: the keyboard is not left in a field out of sight.
      // Beside the list it goes to the row of the session that opened, from where j and k move on.
      if (target.offsetParent === null) target.blur(); else this.root.querySelector<HTMLElement>('.r-pane-list [aria-current="true"]')?.focus();
      return;
    }
    if ((event.metaKey || event.ctrlKey) && event.key === 'Enter' && target instanceof HTMLTextAreaElement) {
      event.preventDefault();
      if (target.dataset['draft'] === 'item') this.send(target.dataset['mode'] as Change); else if (target.dataset['draft'] === 'session') this.prompt();
      return;
    }
    if (event.key === 'Escape') {
      if (this.menu) { this.menu = false; this.render(); return; }
      if (typing) { target.blur(); return; }
      if (this.env.phone() && this.view !== 'hosts' && this.show[this.view] === 'detail') { this.toList(); this.render(); }
      return;
    }
    if (typing || event.metaKey || event.ctrlKey || event.altKey || this.view === 'hosts') return;
    if (this.view === 'sessions') {
      if (event.key === 'j' || event.key === 'k') { this.stepSession(event.key === 'j' ? 1 : -1); this.follow(); this.render(); }
      const field = event.key === '/' ? this.filterField() : null;
      // The key is taken: it is not typed into the field it leads to. An open menu closes: Escape in the field
      // is then the field's.
      if (field !== null) { event.preventDefault(); if (this.menu) { this.menu = false; this.render(); } field.focus(); field.select(); }
      return;
    }
    if (event.key === 'j' || event.key === 'k') { this.step(event.key === 'j' ? 1 : -1); this.render(); return; }
    const item = this.currentItem();
    if (item === null) return;
    if (/^[1-9]$/.test(event.key)) { this.choose(Number(event.key) - 1); this.render(); }
    else if (event.key === 'v' && item.status === 'unread') this.send('viewed');
    else if (event.key === 'a' || event.key === 'c') {
      event.preventDefault();
      this.itemUi(item.key).mode = event.key === 'c' ? 'followup' : modesOf(item)[0]!;
      this.render();
      this.root.querySelector<HTMLTextAreaElement>('textarea[data-draft="item"]')?.focus();
    }
  };
  private readonly tick = (): void => {
    const now = this.env.now();
    for (const element of this.root.querySelectorAll<HTMLElement>('[data-since]')) element.textContent = duration(Number(element.dataset['since']), now);
    for (const element of this.root.querySelectorAll<HTMLElement>('[data-rest]')) element.textContent = span(Number(element.dataset['rest']), now);
    for (const element of this.root.querySelectorAll<HTMLElement>('[data-at]')) element.textContent = ago(Number(element.dataset['at']), now);
  };

  // ── Rendering ────────────────────────────────────────────────────────────────────────────────────────────────────
  private render(): void {
    if (this.disposed) return;
    const before = this.place(), pending = pendingCount(this.snapshot.items);
    // What waits is in the tab's title too: it is seen while another tab is open.
    document.title = pending > 0 ? `(${pending}) ${TITLE}` : TITLE;
    this.head = morph(this.head, this.masthead());
    this.body = morph(this.body, this.build());
    this.tabs = morph(this.tabs, this.tabbar());
    // An open item or session takes the place of the tab bar on a narrow screen; an account page does not.
    this.frame.dataset['deep'] = String(this.view !== 'hosts' && this.show[this.view] === 'detail' && !this.covered());
    this.parsed.sweep();
    for (const area of this.main.querySelectorAll('textarea')) {
      const key = `${area.clientWidth}:${area.value}`;
      if (this.textareaSizes.get(area) !== key) {
        area.style.height = 'auto';
        area.style.height = `${Math.min(area.scrollHeight + 2, window.innerHeight * 0.4)}px`;
        this.textareaSizes.set(area, key);
      }
    }
    if (this.menu && !this.menuWasOpen) {
      const menuEl = this.root.querySelector<HTMLElement>('.r-menu');
      const triggerEl = this.root.querySelector<HTMLElement>('.r-user-button');
      if (menuEl !== null) {
        clampAnchoredPanel(menuEl, triggerEl);
        focusFirstMenuItem(menuEl);
      }
    }
    this.menuWasOpen = this.menu;
    if (this.dialog !== null) {
      const dialogEl = this.root.querySelector<HTMLDialogElement>('dialog.r-dialog');
      if (dialogEl !== null && !dialogEl.open) {
        dialogEl.addEventListener('cancel', (event) => { event.preventDefault(); this.closeDialog(); }, { once: true });
        dialogEl.showModal();
        dialogEl.querySelector<HTMLElement>('[data-act="dialog-cancel"]')?.focus();
      }
    }
    if (this.revealActiveRow) {
      this.revealActiveRow = false;
      this.root.querySelector<HTMLElement>('.r-pane-list [aria-current="true"]')?.scrollIntoView({ block: 'nearest' });
    }
    this.replace(before);
    this.record();
  }
  /** The pane of the open session's messages, while it has messages and is on screen. */
  private messages(): HTMLElement | null {
    const pane = this.root.querySelector<HTMLElement>('[data-tail]');
    return pane === null || pane.dataset['tail'] === '' || pane.clientHeight === 0 ? null : pane;
  }
  /** Where the reader is in the messages before they change: at their end, or at the entries now on screen, each
   * with the distance of its top from the pane's. An entry that a click opens or closes comes first: the click was
   * on its heading, and the entry then begins where that heading was shown, which for an opened text read further
   * down is the top of the pane. Otherwise the entry the reader was last kept at comes first, with
   * the place it was to have, while they have not scrolled since: a scroll position is a whole number of pixels
   * and an entry's height is not, and a place measured again after every arrival would creep by the difference. */
  private place(): { readonly atEnd: boolean; readonly held: readonly { readonly key: string; readonly at: number }[] } | null {
    const pane = this.messages();
    if (pane === null) return null;
    const edge = pane.getBoundingClientRect(), held: { key: string; at: number }[] = [];
    const kept = this.toggled === null && this.kept !== null && this.kept.top === pane.scrollTop ? this.kept : null;
    for (const line of pane.querySelectorAll<HTMLElement>('.r-line')) {
      const box = line.getBoundingClientRect(), key = line.dataset['key'] ?? '';
      if (this.toggled !== null && key === `e${this.toggled}`) held.unshift({ key, at: Math.max(0, (line.querySelector('.r-line-row') ?? line).getBoundingClientRect().top - edge.top) });
      else if (kept !== null && key === kept.key) held.unshift({ key, at: kept.at });
      else if (box.bottom > edge.top && box.top < edge.bottom) held.push({ key, at: box.top - edge.top });
    }
    return { atEnd: this.toggled === null && pane.scrollHeight - pane.scrollTop - pane.clientHeight <= END_PX, held };
  }
  /** After a rendering: the reader's place. The newest message is at the end: a session opens there and stays
   * there while its reader has not scrolled away. A reader elsewhere keeps the entry they were at where it was,
   * whatever came or went above it. */
  private replace(before: ReturnType<App['place']>): void {
    const pane = this.messages();
    this.toggled = null;
    this.kept = null;
    if (pane === null) { this.endShown = null; return; }
    const shown = pane.dataset['tail'] ?? null;
    if (shown !== this.endShown || (before !== null && before.atEnd)) pane.scrollTop = pane.scrollHeight;
    else if (before !== null) {
      for (const { key, at } of before.held) {
        const line = pane.querySelector<HTMLElement>(`.r-line[data-key="${key}"]`);
        if (line === null) continue;
        pane.scrollTop += line.getBoundingClientRect().top - pane.getBoundingClientRect().top - at;
        this.kept = { key, at, top: pane.scrollTop };
        break;
      }
    }
    this.endShown = shown;
  }
  /** What stands between the header and the tab bar. */
  private build(): HTMLElement {
    const stale = this.snapshot.connection !== 'live';
    const body = this.snapshot.connection === 'incompatible'
      ? h('div.page', null, h('div.empty', null, h('h2', null, 'Reins was updated'), h('p', null, 'Reload to continue. Text that you have not sent is lost on reload.'), h('button.btn.btn-primary', { 'data-act': 'reload', type: 'button' }, 'Reload')))
      : this.view === 'inbox' ? this.inboxView() : this.view === 'sessions' ? this.sessionsView() : this.hostsView();
    return h('div.body', null,
      this.staleBar(),
      h('div.view', { 'data-stale': stale ? 'true' : null }, body),
      h('div.toasts', { 'aria-live': 'polite' }, this.toast === null ? null : h('div.toast', { 'data-failed': this.toast.failed ? 'true' : null }, icon(this.toast.failed ? 'info' : 'check'), h('span', null, this.toast.text),
        this.toast.open === null ? null : h('button.link-button', { 'data-act': 'open-item', 'data-key': this.toast.open, type: 'button' }, 'Show'))),
      this.dialog === null ? null : h('dialog.dialog', { role: 'alertdialog', 'aria-labelledby': 'r-dialog-title', 'data-act': 'dialog-cancel' },
        h('div.dialog-body', null,
          h('h2', { id: 'r-dialog-title' }, this.dialog.title), h('p', null, this.dialog.text),
          h('div.dialog-actions', null, h('button.btn', { 'data-act': 'dialog-cancel', type: 'button' }, 'Cancel'), h('button.btn.btn-danger', { 'data-act': 'dialog-ok', type: 'button' }, this.dialog.ok)))),
    );
  }
  /** The view that the header and the tab bar name as open: none while an account page is. */
  private named(): View | null { return this.covered() ? null : this.view; }
  private masthead(): HTMLElement {
    const pending = pendingCount(this.snapshot.items);
    const nav = (view: View, label: string, count: number | null, attention: boolean): HTMLElement =>
      h('button', { 'data-act': 'nav', 'data-v': view, 'aria-current': this.named() === view ? 'page' : null, type: 'button' }, label,
        count === null ? null : h(`span.count${attention && count > 0 ? '.count-attn' : ''}`, null, count));
    const connection = this.snapshot.connection;
    const themeChoice = document.documentElement.dataset['themeChoice'] ?? 'system';
    const themeItem = (choice: 'system' | 'light' | 'dark', label: string, name: 'monitor' | 'sun' | 'moon'): HTMLElement =>
      h('button.menu-item', { role: 'menuitemradio', 'aria-checked': String(themeChoice === choice), 'data-act': 'theme', 'data-v': choice, type: 'button' },
        icon(name), label, themeChoice === choice ? h('span.menu-state', null, 'active') : null);
    return h('header.masthead', null,
      h('button.brand', { 'data-act': 'nav', 'data-v': 'inbox', type: 'button' }, h('span.brand-mark', null, icon('reins')), 'Reins'),
      h('nav.nav', { 'aria-label': 'Sections' }, nav('inbox', 'Inbox', pending, true), nav('sessions', 'Sessions', this.snapshot.sessions.length, false), nav('hosts', 'Hosts', null, false)),
      h('div.masthead-end', null,
        h('span.conn', { 'data-state': connection === 'live' ? 'live' : 'reconnecting', role: 'status' }, connection === 'live' ? 'Live' : connection === 'connecting' ? 'Connecting…' : connection === 'lost' ? 'Reconnecting…' : 'Not connected'),
        h('button.user-button', { 'data-act': 'menu', 'aria-expanded': String(this.menu), 'aria-haspopup': 'menu', type: 'button' },
          h('span.avatar', null, (this.user.displayName || this.user.login).slice(0, 1)), h('span.user-name', null, this.user.displayName || this.user.login), icon('down', true))),
      !this.menu ? null : h('div.menu', { role: 'menu' },
        h('div.menu-label', null, `Signed in as ${this.user.login || this.user.displayName}`),
        h('button.menu-item', { role: 'menuitem', 'data-act': 'account', 'data-account-settings': true, type: 'button' }, icon('user'), 'Account'),
        h('button.menu-item', { role: 'menuitem', 'data-act': 'account', 'data-account-settings': 'tokens', type: 'button' }, icon('key'), 'Access tokens'),
        h('div.menu-sep', null),
        this.bellItem(),
        h('div.menu-sep', null),
        h('div.menu-label', null, 'Theme'),
        themeItem('system', 'System', 'monitor'),
        themeItem('light', 'Light', 'sun'),
        themeItem('dark', 'Dark', 'moon'),
        h('div.menu-sep', null),
        h('button.menu-item', { role: 'menuitem', 'data-act': 'account', 'data-account-logout': true, type: 'button' }, icon('out'), 'Sign out')));
  }
  /** The control of the notifications. It is built with the open menu only: to say what the browser permits,
   * the browser may have to be tried. */
  private bellItem(): HTMLElement {
    const bell = this.bell();
    return h('button.menu-item', { role: 'menuitemcheckbox', 'aria-checked': String(bell === 'on'), 'aria-disabled': bell === 'blocked' || bell === 'unavailable' ? 'true' : null, 'data-act': 'notify', 'data-v': bell, type: 'button' },
      icon('bell'), 'Notifications', h('span.menu-state', null, BELL_WORDS[bell]));
  }
  private staleBar(): HTMLElement | null {
    if (this.snapshot.connection !== 'lost') return null;
    // Keyed: it comes and goes before the view, which must stay the element it is, with its scroll and its focus.
    return h('div.stale-bar', { 'data-key': 'stale', role: 'status' }, icon('unplug'),
      h('span.grow', null, h('b', null, 'Reconnecting.'), this.lostAt === null ? '' : ` Showing what was known at ${clock(this.lostAt, this.env.zone, true)}.`, ' Sending is paused.'),
      h('button.btn.btn-sm', { 'data-act': 'retry', type: 'button' }, 'Retry now'));
  }
  private tabbar(): HTMLElement {
    const pending = pendingCount(this.snapshot.items);
    const tab = (view: View, name: 'inbox' | 'sessions' | 'hosts', label: string, count: number): HTMLElement =>
      h('button', { 'data-act': 'nav', 'data-v': view, 'aria-current': this.named() === view ? 'page' : null, type: 'button' }, icon(name), label, count > 0 ? h('span.count.count-attn', null, count) : null);
    return h('nav.tabbar', { 'aria-label': 'Sections' }, tab('inbox', 'inbox', 'Inbox', pending), tab('sessions', 'sessions', 'Sessions', 0), tab('hosts', 'hosts', 'Hosts', 0));
  }
  private groupHead(name: string, where: string, count: number): HTMLElement {
    return h('div.group-head', null, h('strong', null, name), where === '' ? null : h('span.at', null, where), h('span.push.num', null, count));
  }
  /** A session as other places name it: its state and what it is called, in one line. */
  private sessionRef(session: Session): HTMLElement {
    return h('span.state.ref', null, dot(this.snapshot.connection !== 'live' ? 'off' : session.busy ? 'run' : 'idle'), h('span.clip', null, sessionTitle(session)));
  }

  // Inbox
  private inboxView(): HTMLElement { return h('div.split', { 'data-show': this.show.inbox }, this.inboxList(), this.itemDetail()); }
  /** Nothing is connected for a view: what to turn on in Pi, and where a host is paired. */
  private unpaired(title: string, setting: string): HTMLElement {
    return h('div.empty', null, h('h2', null, title), h('p', null, 'In Pi, run ', h('code', null, '/reins settings'), ` and turn on ${setting}.`),
      h('button.btn', { 'data-act': 'nav', 'data-v': 'hosts', 'data-pair': '1', type: 'button' }, 'Pair a host'));
  }
  /** What stands in place of an item's status while something is being sent for it. */
  private sendingOf(item: Summary): HTMLElement | null {
    return (this.items.get(item.key)?.sending ?? null) === null ? null : h('span.st.st-run.state', null, spinner(), 'sending…');
  }
  private itemRow(item: Summary): HTMLElement {
    const status = statusOf(item), session = sessionOf(this.snapshot.sessions, item), open = isPending(item);
    const at = this.tab === 'all' ? item.updated : item.created;
    // Under Pending an item that simply waits says nothing more of its status: the list says it.
    const sending = this.sendingOf(item), plain = this.tab === 'pending' && item.status === 'pending' && sending === null;
    return h('li', { 'data-key': item.key }, h(`button.row-item.${open ? 'is-open' : 'is-closed'}`, { 'data-act': 'open-item', 'data-key': item.key, 'aria-current': this.selectedItem === item.key ? 'true' : null, type: 'button' },
      h(`span.tag.tag-${open ? item.kind : 'closed'}`, null, item.id),
      h('span.ri-title', null, item.title),
      h('span.ri-age', { 'data-at': at }, ago(at, this.env.now())),
      h('span.ri-meta', null, plain ? null : sending ?? h(`span.st.st-${status.tone}`, null, status.text),
        h(plain ? 'span.ri-from' : 'span.ri-from.sep', null, session === null ? h('span.muted', { title: item.session }, 'closed session') : this.sessionRef(session)))));
  }
  private inboxList(): HTMLElement {
    const items = this.snapshot.items, groups = inboxGroups(items, this.tab), pending = pendingCount(items);
    let body: Child;
    if (groups.length > 0) {
      body = groups.map((group) => h('section', { 'aria-label': group.projectName, 'data-key': group.project }, this.groupHead(group.projectName, group.host, group.rows.length), h('ul', null, group.rows.map((item) => this.itemRow(item)))));
    } else if (this.snapshot.connection === 'connecting' || this.snapshot.loading) {
      body = h('div.empty', null, spinner(), h('p', null, this.snapshot.connection === 'connecting' ? 'Connecting…' : 'Loading…'));
    } else if (this.snapshot.sessions.some((session) => session.inbox)) {
      const working = this.snapshot.sessions.filter((session) => session.busy).length;
      body = this.tab === 'all' && items.length === 0 ? h('div.empty', null, h('h2', null, 'No items'))
        : h('div.empty', null, h('span.empty-mark', null, icon('check')), h('h2', null, 'All clear'), working === 0 ? null : h('p', null, `${working} ${working === 1 ? 'session' : 'sessions'} working`));
    } else body = this.unpaired('No inbox connected', '“Share project inbox”');
    return h('div.pane-list', null,
      h('div.list-head', null, h('div.seg', { role: 'group', 'aria-label': 'Filter' },
        h('button', { 'data-act': 'tab', 'data-v': 'pending', 'aria-pressed': String(this.tab === 'pending'), type: 'button' }, 'Pending', h(`span.count${pending > 0 ? '.count-attn' : ''}`, null, pending)),
        h('button', { 'data-act': 'tab', 'data-v': 'all', 'aria-pressed': String(this.tab === 'all'), type: 'button' }, 'All', h('span.count', null, items.length)))),
      this.snapshot.error === null ? null : h('div.notice.notice-warn.list-notice', { role: 'alert' }, icon('alert'), h('div.notice-body', null, h('span', null, 'The inboxes could not be read completely. ', problemWords(this.snapshot.error)), h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'retry', type: 'button' }, 'Retry')))),
      h('div.pane', null, body));
  }
  private history(detail: Detail): HTMLElement | null {
    if (detail.activity.length === 0) return null;
    const now = this.env.now();
    return h('div.sect', null, h('h2.eyebrow', null, 'History'), h('div.activity', null, detail.activity.map((entry) =>
      h('div.act', null, h('time', { title: dateTime(entry.at, this.env.zone) }, agoWords(entry.at, now)), h('div', null, h('b', null, entry.kind), entry.text === '' ? null : h('div.quote.wrap-any', null, entry.text))))));
  }
  private itemBody(item: Summary, entry: DetailEntry | undefined): Child {
    const detail = entry?.detail ?? null;
    if (detail === null) {
      if (entry !== undefined && entry.problem !== null) return h('div.notice.notice-warn', { role: 'alert' }, icon('alert'), h('div.notice-body', null, h('span.notice-title', null, `${item.id} could not be read`), h('span', null, problemWords(entry.problem)), h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'read-item', type: 'button' }, icon('refresh'), 'Read again'))));
      return h('p.state.muted', null, spinner(), this.snapshot.connection === 'live' ? 'Loading…' : 'Not loaded yet.');
    }
    const ui = this.itemUi(item.key), open = isOpen(item);
    const parts: Child[] = [];
    if (entry !== undefined && entry.problem !== null && detail.rev !== item.rev) parts.push(h('div.notice.notice-warn', { role: 'alert' }, icon('alert'), h('div.notice-body', null,
      h('span.notice-title', null, `r${item.rev} of ${item.id} could not be read`), h('span', null, `What follows is r${detail.rev}. `, problemWords(entry.problem)),
      h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'read-item', type: 'button' }, icon('refresh'), 'Read again')))));
    const section = (title: string, ...children: Child[]): HTMLElement => h('div.sect', null, h('h2.eyebrow', null, title), children);
    if (detail.blocker !== null && item.status === 'blocked') parts.push(h('div.notice', null, icon('info'), h('div.notice-body', null, h('span', null, h('b', null, 'Blocked: '), detail.blocker))));
    if (item.kind === 'oa' && detail.instructions !== '') parts.push(section('What to do', this.rich('div.steps', detail.instructions)));
    if (detail.context !== '') parts.push(section('Context', this.rich('div.prose', detail.context)));
    if (item.kind === 'q' && detail.options.length > 0) {
      parts.push(section('Options', h('div.sect', { role: 'radiogroup', 'aria-label': 'Options', 'data-sending': ui.sending === null ? null : 'true' }, detail.options.map((option, index) =>
        h('button.opt', { role: 'radio', 'aria-checked': String(ui.chosen === index), disabled: !open || ui.sending !== null || !this.fresh(item) || this.moved(item, ui), 'data-act': 'choose', 'data-v': index, type: 'button' },
          h('span.opt-key', null, index + 1), h('span.opt-text', null, option), detail.recommended.includes(index) ? h('span.opt-star', null, '★ Recommended') : h('span', null))))));
    }
    if (item.kind === 'q' && detail.recommendation !== '') parts.push(section('Recommendation', this.rich('div.prose.quote.quote-agent', detail.recommendation)));
    if (item.kind === 'a') parts.push(detail.answer === null
      ? h('p.muted', null, 'No answer yet.')
      : section('Answer', this.rich('div.prose', detail.answer)));
    else if (detail.answer !== null && detail.answer !== '') parts.push(section(item.kind === 'q' ? 'Answer' : 'Your note', this.rich('div.prose.saved', detail.answer)));
    parts.push(this.history(detail));
    return parts;
  }
  private outcomeNotice(item: Summary, ui: ItemUi): HTMLElement | null {
    const outcome = ui.outcome;
    if (outcome === null) return null;
    if (outcome.type === 'conflict') return h('div.notice.notice-warn', { role: 'alert', 'data-key': 'outcome' }, icon('alert'), h('div.notice-body', null,
      h('span.notice-title', null, `${item.id} changed while you were writing`), h('span', null, `Not saved. It is now ${item.status}, r${item.rev}; read it before you send anything. Your text is kept below.`),
      h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'outcome-clear', type: 'button' }, 'I have read it'), h('button.btn.btn-ghost.btn-sm', { 'data-act': 'discard', type: 'button' }, 'Discard my text'))));
    if (outcome.type === 'uncertain') return h('div.notice.notice-danger', { role: 'alert' }, icon('alert'), h('div.notice-body', null,
      h('span.notice-title', null, 'Not confirmed'), h('span', null, `Pi disconnected before it replied: ${item.id} may or may not have changed. Nothing is sent again by itself.`),
      h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'reread', disabled: outcome.checking || gateOf(this.snapshot, item.project) !== null, type: 'button' }, outcome.checking ? [spinner(), 'Reading…'] : [icon('refresh'), `Read ${item.id} again`]))));
    if (outcome.type === 'checked') {
      if (outcome.result === 'changed') return h('div.notice.notice-ok', { role: 'status' }, icon('check'), h('div.notice-body', null, h('span.notice-title', null, 'It has changed'), h('span', null, `${item.id} is now ${item.status}, r${item.rev}. Check above that it says what you sent.`),
        h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'next-pending', type: 'button' }, 'Next waiting item'))));
      if (outcome.result === 'unchanged') return h('div.notice.notice-warn', { role: 'status' }, icon('info'), h('div.notice-body', null, h('span.notice-title', null, 'It has not changed'), h('span', null, `${item.id} is still r${item.rev}. Your text is kept below.`),
        h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'outcome-clear', type: 'button' }, 'Continue'))));
      return h('div.notice.notice-danger', { role: 'alert' }, icon('alert'), h('div.notice-body', null, h('span.notice-title', null, 'Still not known'), h('span', null, `${item.id} could not be read. `, problemWords(outcome.result)),
        h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'outcome-clear', type: 'button' }, 'Close'))));
    }
    return h('div.notice.notice-warn', { role: 'alert' }, icon('alert'), h('div.notice-body', null, h('span.notice-title', null, 'Not saved'), h('span', null, problemWords(outcome.problem), ' Your text is kept below.'),
      h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'outcome-clear', type: 'button' }, 'Close'))));
  }
  private itemComposer(item: Summary): HTMLElement {
    const ui = this.itemUi(item.key), modes = modesOf(item), gate = gateOf(this.snapshot, item.project);
    if (ui.mode === null || !modes.includes(ui.mode)) ui.mode = modes[0]!;
    const mode = ui.mode, text = ui.drafts[mode] ?? '';
    const labels: Record<Mode, string> = { answer: 'Answer', followup: 'Follow-up', done: 'Done' };
    const placeholders: Record<Mode, string> = { answer: 'Choose an option or write an answer', followup: 'Comment without changing the status', done: 'Note for the agent (optional)' };
    const primary: Record<Mode, string> = { answer: 'Send answer', followup: 'Add follow-up', done: 'Mark done' };
    const empty = needsText(mode) && text.trim() === '';
    const moved = this.moved(item, ui), fresh = this.fresh(item);
    const held = gate !== null || ui.sending !== null || ui.outcome?.type === 'uncertain' || moved || !fresh;
    let note = '';
    if (gate === 'stale') note = 'Sending is paused while reconnecting.';
    else if (gate === null && !fresh) note = this.details.get(item.key)?.loading === false ? `r${item.rev} is not loaded.` : `Loading r${item.rev}…`;
    else if (gate === 'gone') note = `${item.projectName} is not connected.`;
    const button = (change: Change, label: string, main: boolean, disabled: boolean, hint: string | null): HTMLElement => ui.sending === change
      ? h(main ? 'button.btn.btn-primary.btn-sending' : 'button.btn.btn-sending', { 'data-act': 'send', 'data-v': change, disabled: true, type: 'button' }, spinner(), 'Sending…')
      : h(main ? 'button.btn.btn-primary' : 'button.btn', { 'data-act': 'send', 'data-v': change, disabled, type: 'button' }, label, hint === null ? null : h('kbd', null, hint));
    let actions: Child;
    if (ui.confirm) {
      actions = [h('span.small.grow', null, item.kind === 'q' ? `Dismiss ${item.id}? It records “no answer”, not approval.` : `Dismiss ${item.id}? It records that this was not done.`),
        ui.sending === 'dismiss' ? h('button.btn.btn-danger.btn-sending', { 'data-act': 'send', 'data-v': 'dismiss', disabled: true, type: 'button' }, spinner(), 'Sending…')
          : h('button.btn.btn-danger', { 'data-act': 'send', 'data-v': 'dismiss', disabled: held, type: 'button' }, 'Dismiss'),
        h('button.btn', { 'data-act': 'confirm-dismiss', 'data-v': '0', disabled: ui.sending !== null, type: 'button' }, 'Keep')];
    } else {
      actions = [item.kind === 'a' && item.status === 'unread'
        ? [button('viewed', 'Mark viewed', true, held, 'v'), button('followup', 'Add follow-up', false, held || empty, null)]
        : button(mode, primary[mode], true, held || empty, SEND_KEY),
        isOpen(item) ? h('button.btn.btn-ghost.push', { 'data-act': 'confirm-dismiss', 'data-v': '1', disabled: held, type: 'button' }, 'Dismiss…') : null];
    }
    const id = 'r-draft';
    return h('div.composer', null, h('div.composer-in', null,
      moved ? h('div.notice.notice-warn', { role: 'alert', 'data-key': 'moved' }, icon('alert'), h('div.notice-body', null,
        h('span.notice-title', null, `${item.id} changed while you were writing`),
        h('span', null, `You wrote this for r${ui.basis}; it is now ${item.status}, r${item.rev}. Nothing was sent; your text is kept below.`),
        h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'adopt', disabled: !fresh, type: 'button' }, `Use my text for r${item.rev}`), h('button.btn.btn-ghost.btn-sm', { 'data-act': 'discard', type: 'button' }, 'Discard my text'))))
        : this.outcomeNotice(item, ui),
      h('div.composer-top', null,
        modes.length > 1 ? h('div.seg', { role: 'group', 'aria-label': 'What to send' }, modes.map((candidate) => h('button', { 'data-act': 'mode', 'data-v': candidate, 'aria-pressed': String(candidate === mode), disabled: ui.sending !== null, type: 'button' }, labels[candidate])))
          : h('label.label', { for: id }, 'Follow-up'),
        h('span.composer-note.grow', null, note)),
      h('textarea.textarea', { id, rows: 2, 'data-key': `draft:${item.key}/${mode}`, 'data-draft': 'item', 'data-item': item.key, 'data-mode': mode, [SYNC]: ui.sync, readonly: ui.sending !== null, placeholder: placeholders[mode], 'aria-label': `${labels[mode]} for ${item.id}`, value: text }),
      h('div.composer-actions', null, actions)));
  }
  private itemDetail(): HTMLElement {
    const live = this.currentItem();
    const item = live ?? (this.selectedItem === null ? null : this.knownItems.get(this.selectedItem) ?? null);
    if (item === null) {
      const pending = pendingCount(this.snapshot.items);
      return h('div.pane-detail', null, h('div.empty', null, pending > 0
        ? [h('h2', null, `${pending} waiting`), h('p.keys', null, h('kbd', null, 'j'), h('kbd', null, 'k'), h('span', null, 'move'), h('kbd', null, '1'), '–', h('kbd', null, '9'), h('span', null, 'choose'), h('kbd', null, SEND_KEY), h('span', null, 'send'))]
        : [h('span.empty-mark', null, icon('check')), h('h2', null, 'All clear')]));
    }
    const entry = this.details.get(item.key), detail = entry?.detail ?? null;
    const status = statusOf(item), session = sessionOf(this.snapshot.sessions, item), now = this.env.now();
    const order = inboxOrder(this.snapshot.items, this.tab), index = order.findIndex((candidate) => candidate.key === item.key);
    const from: Child = session === null ? h('span.muted', { title: item.session }, 'a closed session')
      : h('button.link-button.from', { 'data-act': 'open-session', 'data-key': routeOf(session), type: 'button' }, this.sessionRef(session));
    const gone = live === null || gateOf(this.snapshot, item.project) === 'gone';
    return h('div.pane-detail', null,
      h('div.detail-bar', null,
        h('button.btn.btn-ghost.btn-sm.back', { 'data-act': 'back', type: 'button' }, icon('left'), 'Inbox'),
        h('div.crumbs', null, h('span.proj', null, item.projectName), h('span', null, item.host)),
        h('span.push.num.nowrap', null, index >= 0 ? `${index + 1} of ${order.length}` : ''),
        h('button.btn.btn-ghost.btn-sm.btn-icon', { 'data-act': 'step', 'data-v': '-1', disabled: index <= 0, 'aria-label': 'Previous item', title: 'Previous (k)', type: 'button' }, icon('up')),
        h('button.btn.btn-ghost.btn-sm.btn-icon', { 'data-act': 'step', 'data-v': '1', disabled: index < 0 || index >= order.length - 1, 'aria-label': 'Next item', title: 'Next (j)', type: 'button' }, icon('down'))),
      h('div.pane.pane-col', { 'data-key': `item:${item.key}` },
        h('article.detail', null,
          !gone || this.snapshot.connection !== 'live' ? null : h('div.notice.notice-warn', { role: 'alert' }, icon('unplug'), h('div.notice-body', null, h('span.notice-title', null, `${item.projectName} is not connected`),
            h('span', null, `This is ${item.id} as it was last read. Nothing can be sent until a Pi shares this inbox again.`),
            h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'close-item', type: 'button' }, 'Close')))),
          h('header.d-head', null,
            h('div.d-kicker', null, h(`span.tag.tag-${isPending(item) ? item.kind : 'closed'}`, null, item.id), h('span', null, KIND_WORDS[item.kind]), h('span.sep', { role: 'status' }, this.sendingOf(item) ?? h(`span.st.st-${status.tone}`, null, status.text)), h('span.sep', { title: 'Revision' }, `r${item.rev}`),
              entry?.loading === true && detail !== null ? h('span.sep.state', null, spinner(), 'updating') : null),
            h('h1.d-title', null, detail?.title ?? item.title),
            h('div.d-kicker', null, h('span.d-where', null, item.projectName), h('span.d-where.sep', null, item.host), h('span.d-from', null, 'from', from), h('span.sep', { title: dateTime(item.created, this.env.zone) }, `${item.kind === 'oa' ? 'requested' : 'asked'} ${agoWords(item.created, now)}`))),
          this.itemBody(item, entry)),
        this.itemComposer(item)));
  }

  // Sessions
  private sessionState(session: Session): Child {
    const since = session.since;
    if (session.busy) return since === null ? 'working' : ['working ', h('span.num', { 'data-since': since }, duration(since, this.env.now()))];
    return since === null ? 'idle' : ['idle ', h('span.num', { 'data-rest': since }, span(since, this.env.now()))];
  }
  /** A directory, shortened in its middle where there is no room for all of it: the last name stays whole. */
  private path(cwd: string): HTMLElement {
    const { head, tail } = pathParts(cwd);
    return h('span.path', { title: cwd }, head === '' ? null : h('span.path-head', null, head), h('span.path-tail', null, tail));
  }
  private flags(session: Session): Child {
    return [session.prompts ? null : h('span.chip.chip-line', null, icon('lock', true), 'prompts off'), session.inbox ? null : h('span.chip.chip-line', null, 'inbox off')];
  }
  private sessionsView(): HTMLElement { return h('div.split', { 'data-show': this.show.sessions }, this.sessionList(), this.sessionDetail()); }
  private sessionList(): HTMLElement {
    const sessions = this.snapshot.sessions, fleets = sessionGroups(filterSessions(sessions, this.filter)), live = this.snapshot.connection === 'live', now = this.env.now(), zone = this.env.zone;
    const row = (session: Session): HTMLElement => {
      const waiting = waitingOf(this.snapshot.items, session).length;
      const chips: Child[] = [waiting > 0 ? h('span.chip.chip-warn', null, `${waiting} waiting`) : null, this.flags(session)];
      return h('li', { 'data-key': session.key }, h('button.row-item.sess', { 'data-act': 'open-session', 'data-key': routeOf(session), 'aria-current': this.selectedSession === routeOf(session) ? 'true' : null, type: 'button' },
        h('span.sess-dot', null, dot(!live ? 'off' : session.busy ? 'run' : 'idle')),
        h(session.name === '' ? 'span.sess-name.sess-said' : 'span.sess-name', null, sessionTitle(session)),
        h(session.busy ? 'span.ri-age.st-run' : 'span.ri-age', null, this.sessionState(session)),
        h('span.sess-meta', null, this.path(session.cwd),
          session.started === null ? null : h('span.sess-start', { title: `Started ${dateTime(session.started, zone)}` }, `started ${stamp(session.started, now, zone)}`)),
        waiting > 0 || !session.prompts || !session.inbox ? h('span.sess-chips', null, chips) : null));
    };
    const body: Child = fleets.length > 0
      ? fleets.map((fleet) => h('section', { 'aria-label': account(fleet), 'data-key': account(fleet) }, this.groupHead(account(fleet), '', fleet.rows.length), h('ul', null, fleet.rows.map(row))))
      : sessions.length > 0 ? h('div.empty', null, h('p', null, 'No session matches.'), h('button.btn', { 'data-act': 'filter-clear', type: 'button' }, 'Clear filter'))
      : this.snapshot.connection === 'connecting' ? h('div.empty', null, spinner(), h('p', null, 'Connecting…'))
        : this.unpaired('No sessions connected', '“Share project inbox” or “Accept prompts”');
    // Keyed: it comes and goes above the list, which must stay the element it is, with its scroll.
    const matchedCount = fleets.reduce((sum, fleet) => sum + fleet.rows.length, 0);
    const hasFilter = this.filter !== '';
    const filter = !filterShown(sessions.length, this.filter) ? null : h('div.list-head', { 'data-key': 'filter' }, h('div.filter', null, icon('search'),
      h('input.input', { type: 'text', 'data-draft': 'filter', 'data-has-value': hasFilter ? 'true' : null, [SYNC]: this.filterSync, autocomplete: 'off', spellcheck: 'false', placeholder: FILTER, 'aria-label': FILTER, value: this.filter }),
      !hasFilter ? null : h('span.filter-end', null,
        h('span.filter-count.num', { 'aria-live': 'polite' }, `${matchedCount}/${sessions.length}`),
        h('button.btn.btn-ghost.btn-sm.btn-icon', { 'data-act': 'filter-clear-inline', 'aria-label': 'Clear filter', title: 'Clear filter (Esc)', type: 'button' }, icon('x', true)))));
    return h('div.pane-list', null, filter, h('div.pane', null, body));
  }
  private receipt(receipt: Receipt): HTMLElement {
    const out: Child = receipt.out === 'idle' ? h('span.chip.chip-ok', null, icon('check', true), 'sent')
      : receipt.out === 'working' ? [h('span.chip.chip-accent', null, 'queued'), h('span.muted', null, 'waits in Pi until the current turn ends')]
        : receipt.out === 'uncertain' ? [h('span.chip.chip-danger', null, 'not confirmed'), h('span.muted', null, 'it may or may not have reached Pi; it is not sent again')]
          : [h('span.chip.chip-danger', null, 'not sent'), h('span.muted', null, problemWords(receipt.out))];
    return h('div.receipt', { 'data-key': 'receipt' }, h('time', { title: 'Sent from this tab' }, clock(receipt.at, this.env.zone)), h('p', null, receipt.text), h('div.out', null, out));
  }
  private renameForm(session: Session, renaming: Renaming): HTMLElement {
    return h('div.rename', { 'data-key': 'rename' },
      h('input.input', { type: 'text', 'data-draft': 'rename', [SYNC]: 0, maxlength: 200, autocomplete: 'off', spellcheck: 'false', disabled: renaming.sending, placeholder: session.firstMessage === '' ? 'Name this session' : session.firstMessage, 'aria-label': 'Session name', value: renaming.draft }),
      h('button.btn.btn-primary.btn-sm', { 'data-act': 'rename-save', disabled: renaming.sending || this.snapshot.connection !== 'live', type: 'button' }, renaming.sending ? spinner() : null, 'Save'),
      h('button.btn.btn-ghost.btn-sm', { 'data-act': 'rename-cancel', disabled: renaming.sending, type: 'button' }, 'Cancel'),
      renaming.problem === null ? null : h('span.field-error', { role: 'alert' }, renaming.problem === 'uncertain' ? 'Not confirmed: the name may or may not have changed.' : `Not renamed. ${problemWords(renaming.problem)}`));
  }
  private sessionDetail(): HTMLElement {
    const key = this.selectedSession, live = this.currentSession(), session = live ?? (key === null ? null : this.knownSessions.get(key) ?? null);
    if (key === null || session === null) return h('div.pane-detail', null);
    const ui = this.sessionUi(key), stale = this.snapshot.connection !== 'live', gone = live === null, zone = this.env.zone;
    const waiting = live === null ? [] : waitingOf(this.snapshot.items, session), title = sessionTitle(session), id = 'r-prompt';
    const renaming = this.renaming !== null && this.renaming.route === key && live !== null ? this.renaming : null;
    // How the last prompt ended stays beside the box it was written in, under the newest message.
    const sent = ui.receipt === null ? null : this.receipt(ui.receipt);
    let composer: HTMLElement;
    if (gone) {
      composer = h('div.composer', null, h('div.composer-in', null, h('div.notice.notice-warn', { role: 'alert' }, icon('unplug'), h('div.notice-body', null, h('span.notice-title', null, 'This session disconnected'),
        h('span', null, 'Nothing more can be sent on this connection. If the session returns, it is listed again.', ui.draft === '' ? '' : ' Your text is kept below for copying.'))),
        ui.draft === '' ? null : [h('textarea.textarea', { rows: 2, readonly: true, 'data-key': `gone:${key}`, 'aria-label': 'Unsent text', value: ui.draft }), h('div.composer-actions', null, h('button.btn', { 'data-act': 'copy', 'data-text': ui.draft, type: 'button' }, icon('copy'), 'Copy text'))],
        sent));
    } else if (!session.prompts) {
      composer = h('div.composer', null, h('div.composer-in', null, h('p.composer-off', null, icon('lock'), h('span', null, 'Prompts are off for this session. Turn them on in Pi with ', h('code', null, '/reins settings'), '.')), sent));
    } else {
      const busy = session.busy, label = `${busy ? 'Follow-up' : 'Prompt'} for ${title}`;
      composer = h('div.composer', null, h('div.composer-in.prompt-in', null,
        h('textarea.textarea', { id, rows: 2, 'data-key': `prompt:${key}`, 'data-draft': 'session', 'data-route': key, [SYNC]: ui.sync, placeholder: busy ? 'Write a follow-up…' : 'Write a prompt…', 'aria-label': label, value: ui.draft }),
        h('div.composer-actions', null,
          h('button.btn.btn-primary', { 'data-act': 'prompt', disabled: stale || ui.sending || ui.draft.trim() === '', type: 'button' }, ui.sending ? spinner() : icon('send'), busy ? 'Queue follow-up' : 'Send prompt', h('kbd', null, SEND_KEY)),
          h('span.composer-note.grow', null, stale ? 'Sending is paused while reconnecting.' : busy ? 'Runs after the current turn.' : '')),
        sent));
    }
    const read = this.snapshot.transcript, entries = read !== null && read.session === key ? read.entries : null;
    const messages: Child = gone ? h('p.tail-none', null, 'Messages are not kept after a session disconnects.')
      : entries === null ? h('p.tail-none', null, stale ? 'Not loaded before the connection was lost.' : [spinner(), 'Loading…'])
        : entries.length === 0 ? h('p.tail-none', null, 'No messages yet.')
          : [tailFull(entries) ? h('p.tail-more', null, 'Earlier messages are not shown.') : null, h('ol.tail-list', null, entries.map((entry) => this.line(entry)))];
    return h('div.pane-detail', null,
      h('header.s-head', { 'data-key': `head:${key}` },
        h('div.s-top', null,
          h('button.btn.btn-ghost.btn-sm.btn-icon.back', { 'data-act': 'back', 'aria-label': 'Sessions', type: 'button' }, icon('left')),
          renaming !== null ? this.renameForm(session, renaming)
            : [h(session.name === '' ? 'h1.s-title.sess-said' : 'h1.s-title', { title }, title),
              live === null ? null : h('button.btn.btn-ghost.btn-sm.btn-icon', { 'data-act': 'rename-open', disabled: stale, 'aria-label': 'Rename session', title: 'Rename', type: 'button' }, icon('edit')),
              h('span.s-id', null, h('span.mono', { title: session.id }, shortId(session.id)), h('button.btn.btn-ghost.btn-sm.btn-icon', { 'data-act': 'copy', 'data-text': session.id, 'aria-label': 'Copy session id', title: 'Copy session id', type: 'button' }, icon('copy', true)))]),
        h('div.s-meta', null,
          gone ? h('span.state', null, dot('bad'), 'disconnected') : h(session.busy && !stale ? 'span.state.st-run' : 'span.state', null, dot(stale ? 'off' : session.busy ? 'run' : 'idle'), this.sessionState(session)),
          h('span.s-where', null, h('span.s-account', null, `${account(session)}:`), this.path(session.cwd)),
          session.started === null ? null : h('span', { title: dateTime(session.started, zone) }, `started ${stamp(session.started, this.env.now(), zone)}`),
          this.flags(session))),
      waiting.length === 0 ? null : h('div.s-waiting', { 'data-key': 'waiting', role: 'group', 'aria-label': 'Waiting on you' }, waiting.map((item) =>
        h('button.mini-item', { 'data-act': 'open-item', 'data-key': item.key, type: 'button' }, h(`span.tag.tag-${item.kind}`, null, item.id), h('span.t', null, item.title), h('span.muted.xs.num', { 'data-at': item.created }, ago(item.created, this.env.now())), icon('right', true)))),
      h('div.pane.pane-col', { 'data-key': `session:${key}`, 'data-tail': entries !== null && entries.length > 0 ? key : '' },
        h('div.tail', { 'data-key': 'messages' }, messages),
        composer));
  }
  private line(entry: Entry): HTMLElement {
    const time = entry.at === null ? null : h('time', { 'data-at': entry.at, title: dateTime(entry.at, this.env.zone) }, ago(entry.at, this.env.now()));
    const who = h('span.line-who', null, WHO[entry.kind](entry)), cut = entry.cut ? h('span.line-cut', null, 'shortened') : null;
    if (!ASIDE.has(entry.kind)) return h(`li.line.line-${entry.kind}`, { 'data-key': `e${entry.key}` }, h('div.line-head', null, who, cut, time), entry.text === '' ? null : this.rich('div.line-text', entry.text));
    // Read in passing: its first line, and all of it when the reader opens it.
    const first = peek(entry.text), open = this.unfolded.has(entry.key) && first !== '';
    const head: Child[] = [first === '' ? h('span.line-mark', null) : h('span.line-mark', null, icon(open ? 'down' : 'right', true)), who, open ? null : h('span.line-peek', null, first), cut, time];
    return h(`li.line.line-aside.line-${entry.kind}`, { 'data-key': `e${entry.key}`, 'data-failed': entry.failed ? 'true' : null, 'data-open': open ? 'true' : null },
      first === '' ? h('div.line-row', null, head) : h('button.line-row', { 'data-act': 'unfold', 'data-key': entry.key, 'aria-expanded': String(open), type: 'button' }, head),
      open ? h('div.line-text', null, entry.text) : null);
  }
  /** A reply, a prompt or a text of an item with its Markdown rendered. Each element is one of a fixed few, made
   * for a node of the parsed text: the text itself only ever becomes text, or the address of a link, which the
   * parser lets through for http and https alone.
   * The inner element carries the number of the parsing it was made from, and a rendering leaves such an element
   * as it is without visiting what it holds (`morph`). So it, its attributes and everything `block`, `listItem`
   * and `inlines` make under it must follow from the parsed text alone: nothing of the time, of where the text is
   * shown, or of what is open or selected. What depends on the place (`spec`) is on the outer element. */
  private rich(spec: string, text: string): HTMLElement {
    const reading = this.parsed.of(text);
    return h(spec, null, h('div.md-flow', { [MADE]: reading.made }, reading.blocks.map((block) => this.block(block))));
  }
  private block(block: Block): HTMLElement {
    switch (block.kind) {
      case 'paragraph': return h('p', null, this.inlines(block.children));
      case 'heading': return h(HEADING[block.level], null, this.inlines(block.children));
      case 'code': return h('pre.md-code', null, block.label === '' ? null : h('span.md-lang', null, block.label), h('code', null, block.text));
      case 'list':
        // A longer number would be cut where the pane begins: it is written into its item instead.
        if (block.ordered && block.start + block.items.length - 1 > NUMBER_HANGS) return h('ol.md-wide', null, block.items.map((item, index) => this.listItem(item, `${block.start + index}.`)));
        return h(block.ordered ? 'ol' : 'ul', block.ordered && block.start !== 1 ? { start: block.start } : null, block.items.map((item) => this.listItem(item, null)));
      case 'quote': return h('blockquote', null, block.blocks.map((inner) => this.block(inner)));
      case 'rule': return h('hr', null);
      case 'table': {
        const row = (tag: 'th' | 'td', cells: (typeof block.rows)[number]): HTMLElement => h('tr', null, cells.map((cell) => h(tag + ALIGNED[cell.align], null, this.inlines(cell.children))));
        return h('div.md-table', null, h('table', null, h('thead', null, row('th', block.head)), block.rows.length === 0 ? null : h('tbody', null, block.rows.map((cells) => row('td', cells)))));
      }
    }
  }
  /** An item begins with its text on the line of its bullet; a task has a box there, which is not a control.
   * `number`: what stands before the item where the list writes its numbers itself, or `null`. */
  private listItem(item: Item, number: string | null): HTMLElement {
    const [first, ...rest] = item.blocks;
    const held: Child = [item.done === null ? null : h('span.md-box', { 'data-done': item.done, role: 'img', 'aria-label': item.done ? 'done' : 'not done' }, item.done ? icon('check') : null),
      first === undefined ? null : first.kind === 'paragraph' ? this.inlines(first.children) : this.block(first), rest.map((block) => this.block(block))];
    return h(item.done === null ? 'li' : 'li.md-task', null, number === null ? held : [h('span.md-number', null, number), h('div.md-body', null, held)]);
  }
  private inlines(nodes: readonly Inline[]): Child {
    return nodes.map((node): Child => {
      switch (node.kind) {
        case 'text': return node.text;
        case 'code': return h('code', null, node.text);
        case 'strong': return h('strong', null, this.inlines(node.children));
        case 'em': return h('em', null, this.inlines(node.children));
        case 'del': return h('del', null, this.inlines(node.children));
        case 'link': return h('a', { href: node.href, target: '_blank', rel: 'noopener noreferrer' }, this.inlines(node.children));
        case 'target': return [' ', h('span.md-target', null, `(${node.text})`)];
      }
    });
  }

  // Hosts
  private codeLine(text: string, label: string): HTMLElement {
    return h('div.cmd', null, h('span', null, text), h('button.btn.btn-ghost.btn-sm.btn-icon', { 'data-act': 'copy', 'data-text': text, 'aria-label': `Copy ${label}`, type: 'button' }, icon('copy')));
  }
  private pairCard(): HTMLElement | null {
    if (!this.pairing) return null;
    const step = (index: number, title: string, ...body: Child[]): HTMLElement => h('li.step', null, h('span.step-n', null, index), h('div.step-body', null, h('h3', null, title), body));
    const tailnet = this.network.status?.state === 'online' ? this.network.status.url : null;
    return h('section.card', { 'aria-label': 'Pair a host' },
      h('div.card-head', null, h('h2.card-title', null, 'Pair a Pi host'), h('button.btn.btn-ghost.btn-sm.push', { 'data-act': 'pair', 'data-v': '0', type: 'button' }, 'Close')),
      h('div.card-body', null, h('ol.stepper', null,
        step(1, 'Create an access token for the host', h('p', null, 'One token per host, named after it: revoking it cuts off that host alone.'),
          h('div', null, h('button.btn', { 'data-account-settings': 'tokens', type: 'button' }, icon('key'), 'Open Access tokens'))),
        step(2, 'Save the token on the host', h('p', null, 'The second command waits for you to paste the token and press Enter. Nothing is shown or kept in the shell history.'),
          this.codeLine('install -d -m 700 ~/.config/reins', 'first command'), this.codeLine('( umask 077; IFS= read -rs t && printf \'%s\\n\' "$t" > ~/.config/reins/token )', 'second command')),
        step(3, 'Point Pi at Reins', h('p', null, 'Set both in the environment Pi starts from.'),
          this.codeLine(`export PI_REINS_URL=${this.env.origin}`, 'URL variable'), this.codeLine('export PI_REINS_TOKEN_FILE=~/.config/reins/token', 'token file variable'),
          tailnet === null || tailnet === '' ? null : h('p.hint', null, `A host on your tailnet can use ${tailnet} as the URL.`)),
        step(4, 'Choose what a session shares', h('p', null, 'In Pi, run ', h('code', null, '/reins settings'), ' and turn on “Share project inbox”, “Accept prompts” or both. A session with either one on is listed here and sends its recent messages.')))));
  }
  private tailnetCard(): HTMLElement {
    const net = this.network, state = net.status?.state ?? null;
    let body: Child;
    const problem = net.problem === null ? null : h('div.notice.notice-warn', { role: 'alert' }, icon('alert'), h('div.notice-body', null, h('span', null, 'The tailnet state could not be read or changed. ', problemWords(net.problem)), h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'tn-status', type: 'button' }, 'Check again'))));
    if (state === null) body = net.busy ? h('p.state.muted', null, spinner(), 'Loading…') : null;
    else if (net.form || (state === 'off' && net.busy)) {
      body = [h('p.muted', null, 'Create a ', h('b', null, 'one-time'), ' auth key in your tailnet’s admin console (an hour of validity is enough) and paste it here. Reins uses it once, to join.'),
        h('div.field', null, h('label.label', { for: 'r-tn-key' }, 'One-time auth key'),
          h('input.input.mono', { id: 'r-tn-key', type: 'password', autocomplete: 'off', spellcheck: 'false', disabled: net.busy, 'aria-invalid': net.fieldError === null ? null : 'true' }),
          net.fieldError === null ? null : h('span.field-error', { role: 'alert' }, net.fieldError)),
        h('div.composer-actions', null, h('button.btn.btn-primary', { 'data-act': 'tn-join', disabled: net.busy, type: 'button' }, net.busy ? spinner() : null, 'Join the tailnet'), h('button.btn.btn-ghost', { 'data-act': 'tn-form', 'data-v': '0', disabled: net.busy, type: 'button' }, 'Cancel'))];
    } else if (state === 'off') {
      body = [h('p.muted', null, 'Reach Reins over your own tailnet instead of the public web. Signing in stays the same.'),
        h('div', null, h('button.btn', { 'data-act': 'tn-form', 'data-v': '1', type: 'button' }, icon('plus'), 'Add your tailnet'))];
    } else if (state === 'connecting') {
      body = h('div.notice.notice-info', null, spinner(), h('div.notice-body', null, h('span.notice-title', null, 'Joining your tailnet…'), h('span', null, 'This can take up to two minutes.')));
    } else if (state === 'failed') {
      const failure = net.status?.failure ?? null, detail = net.status?.detail ?? null;
      const words = failure === null ? UNEXPLAINED : FAILURES[failure];
      const lead = failure !== 'refused' ? h('span', null, words.lead) : detail === null ? null : h('span', null, words.lead, h('code.wrap-any', null, detail));
      body = h('div.notice.notice-danger', { role: 'alert' }, icon('alert'), h('div.notice-body', null, h('span.notice-title', null, words.title), lead,
        h('ul.small', null, words.steps.map((line) => h('li', null, `· ${line}`))),
        h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'tn-disconnect', disabled: net.busy, type: 'button' }, 'Remove failed enrollment…'))));
    } else {
      const url = net.status?.url ?? '';
      body = [h('div.cmd', null, h('span', null, url), url === '' ? null : h('button.btn.btn-ghost.btn-sm.btn-icon', { 'data-act': 'copy', 'data-text': url, 'aria-label': 'Copy address', type: 'button' }, icon('copy'))),
        h('p.hint', null, 'Reins listens at this address and asks everyone there to sign in. It does not test that your devices can reach it.'),
        h('div', null, h('button.btn.btn-danger-quiet', { 'data-act': 'tn-disconnect', disabled: net.busy, type: 'button' }, 'Disconnect…'))];
    }
    const badge: Record<Network['state'], readonly ['ok' | 'run' | 'off' | 'bad', string]> = { off: ['off', 'off'], connecting: ['run', 'connecting'], online: ['ok', 'online'], failed: ['bad', 'failed'] };
    return h('section.card', { 'aria-label': 'Tailnet' },
      h('div.card-head', null, h('h2.card-title', null, 'Tailnet'), state === null ? null : h('span.state.push.small', null, dot(badge[state][0]), badge[state][1])),
      h('div.card-body', null, problem, body));
  }
  private hostsView(): HTMLElement {
    const rows = hostRows(this.snapshot.sessions), live = this.snapshot.connection === 'live';
    return h('div.page', null, h('div.page-in', null,
      h('header.page-head', null, h('h1.page-title', null, 'Hosts'), h('button.btn.btn-primary.push', { 'data-act': 'pair', 'data-v': '1', disabled: this.pairing, type: 'button' }, icon('plus'), 'Pair a host')),
      this.pairCard(),
      h('section.card', { 'aria-label': 'Pi hosts' },
        h('table.table', null,
          h('thead', null, h('tr', null, h('th', null, 'Host'), h('th', null, 'Sessions'), h('th', null, 'Inboxes shared'))),
          h('tbody', null, rows.length === 0 ? h('tr', null, h('td.muted', { colspan: 3 }, 'No host is connected.'))
            : rows.map((row) => h('tr', { 'data-key': row.key },
              h('td', null, h('div.t-name.state.mono', null, dot(live ? 'ok' : 'off'), account(row))),
              h('td', { 'data-th': 'Sessions' }, h('button.link-button', { 'data-act': 'host-sessions', 'data-v': account(row), type: 'button' }, row.sessions.length === 1 ? '1 session' : `${row.sessions.length} sessions`), row.working === 0 ? null : h('span.muted', null, ` · ${row.working} working`)),
              h('td', { 'data-th': 'Inboxes shared' }, row.shared.length > 0 ? row.shared.join(', ') : h('span.muted', null, 'none')))))),
        h('div.card-foot', null, h('span.grow', null, 'A host connects with one of your access tokens. Revoke the token to cut the host off.'),
          h('button.btn.btn-sm', { 'data-account-settings': 'tokens', type: 'button' }, icon('key'), 'Access tokens'))),
      this.tailnetCard()));
  }
}
