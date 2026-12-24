// The signed-in Reins view: inbox, sessions, hosts. It owns what is on screen and what the person has typed (in
// memory only, for one account: the page mounts a new App when the account changes). It sends through `Live` and
// never repeats a request by itself.
import type { Change, Detail, Entry, Live, Network, NetworkFailure, Problem, Session, Snapshot, Summary, User } from './live.js';
import { TAIL_ENTRIES } from './model.js';
import { h, icon, morph, SYNC, type Child } from './dom.js';
import {
  KIND_WORDS, PAST, afterUncertain, ago, agoWords, bridges, clock, duration, gateOf, hostRows, inboxGroups, inboxOrder, isOpen, isPending,
  modesOf, needsText, nextPending, pendingCount, problemWords, sessionGroups, sessionName, sessionOf, shortId, statusOf, waitingOf,
  type Mode, type Tab,
} from './view-model.js';

export type Connect = (user: User, receive: (snapshot: Snapshot) => void) => Live;
export interface Environment {
  now(): number;
  /** The address Pi hosts are told to use: this page's origin. */
  readonly origin: string;
  phone(): boolean;
  copy(text: string): Promise<void>;
  reload(): void;
}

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
/** `asked`: the revision of the summary the latest read was started for. */
interface DetailEntry { detail: Detail | null; loading: boolean; problem: Problem | null; asked: number }
interface Dialog { readonly title: string; readonly text: string; readonly ok: string; run(): void }
interface NetworkUi { status: Network | null; problem: Problem | null; busy: boolean; form: boolean; fieldError: string | null }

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
/** What is read in passing is shown short until the reader asks for all of it. */
const FOLDED: ReadonlySet<Entry['kind']> = new Set(['thinking', 'call', 'output']);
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
  /** The session whose messages the server is asked for; the entries of it that the reader unfolded and those
   * whose folded text was measured too long for its fold; the session whose messages were last brought to their
   * end; and the entry a click folded or unfolded, until the next rendering. */
  private watched: string | null = null;
  private readonly unfolded = new Set<number>();
  private readonly long = new Set<number>();
  private endShown: string | null = null;
  private toggled: { readonly key: number; readonly folding: boolean } | null = null;
  private resizing = false;
  private readonly network: NetworkUi = { status: null, problem: null, busy: false, form: false, fieldError: null };
  private lostAt: number | null = null;
  private menu = false;
  private pairing = false;
  private dialog: Dialog | null = null;
  private toast: { readonly text: string; readonly open: string | null } | null = null;
  private toastTimer: number | undefined;
  private pollTimer: number | undefined;
  private readonly ticker: number;
  private autoSelected = false;
  private disposed = false;
  private node: Node;
  private readonly live: Live;

  constructor(private readonly root: HTMLElement, private readonly user: User, connect: Connect, private readonly env: Environment) {
    this.node = this.build();
    root.replaceChildren(this.node);
    root.addEventListener('click', this.onClick);
    root.addEventListener('input', this.onInput);
    document.addEventListener('keydown', this.onKey);
    window.addEventListener('resize', this.onResize);
    this.ticker = window.setInterval(this.tick, 1000);
    this.live = connect(user, (snapshot) => { if (!this.disposed) this.receive(snapshot); });
  }

  dispose(): void {
    this.disposed = true;
    this.live.close();
    window.clearInterval(this.ticker);
    window.clearTimeout(this.toastTimer);
    window.clearTimeout(this.pollTimer);
    this.root.removeEventListener('click', this.onClick);
    this.root.removeEventListener('input', this.onInput);
    document.removeEventListener('keydown', this.onKey);
    window.removeEventListener('resize', this.onResize);
    this.root.replaceChildren();
  }

  // ── State ────────────────────────────────────────────────────────────────────────────────────────────────────────
  private receive(snapshot: Snapshot): void {
    if (this.snapshot.connection === 'live' && snapshot.connection !== 'live') this.lostAt = this.env.now();
    if (snapshot.connection === 'live') this.lostAt = null;
    this.snapshot = snapshot;
    for (const item of snapshot.items) {
      this.knownItems.set(item.key, item);
      // A staged dismissal was a decision about the revision on screen then; it does not carry over.
      const ui = this.items.get(item.key);
      if (ui === undefined) continue;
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
    for (const session of snapshot.sessions) this.knownSessions.set(routeOf(session), session);
    if (!this.autoSelected && !this.env.phone() && snapshot.items.length > 0) {
      this.autoSelected = true;
      if (this.selectedItem === null) this.selectedItem = inboxOrder(snapshot.items, 'pending')[0]?.key ?? null;
    }
    this.ensureDetail();
    this.render();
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

  /** Reads the open item when no read was started for its current revision. Only while live: a stale detail stays. */
  private ensureDetail(): void {
    const item = this.currentItem();
    if (item === null || this.snapshot.connection !== 'live') return;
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
  private say(text: string, open: string | null = null): void {
    this.toast = { text, open };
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
        const next = change === 'followup' ? item.key : nextPending(this.snapshot.items, item.key);
        if (mode !== null) { ui.drafts[mode] = ''; ui.sync++; }
        ui.chosen = null;
        if (Object.values(ui.drafts).every((value) => value === undefined || value === '')) ui.basis = null;
        this.say(`${item.id} ${PAST[change]} · saved as r${answer.value.rev}`, change === 'followup' ? null : item.key);
        if (change !== 'followup' && this.selectedItem === item.key) { this.selectedItem = next; if (next === null) this.show.inbox = 'list'; }
        this.ensureDetail();
      } else if (answer.error === 'conflict') {
        ui.outcome = { type: 'conflict' };
        this.live.refresh();
      } else if (answer.error === 'uncertain') {
        ui.outcome = { type: 'uncertain', before: item, checking: false };
      } else {
        ui.outcome = { type: 'refused', problem: answer.error };
      }
      this.render();
    });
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
      case 'nav': this.view = value as View; this.menu = false; if (this.env.phone() && this.view !== 'hosts') this.show[this.view] = 'list'; if (this.view === 'hosts') this.askNetwork('status'); break;
      case 'menu': this.menu = !this.menu; break;
      case 'theme': document.dispatchEvent(new CustomEvent('ui:theme-choice', { detail: document.documentElement.dataset['theme'] === 'dark' ? 'light' : 'dark' })); this.menu = false; break;
      case 'retry': this.live.refresh(); break;
      case 'reload': this.env.reload(); break;
      case 'tab': this.tab = value as Tab; break;
      case 'open-item': this.toast = null; this.openItem(key); break;
      case 'open-session': this.view = 'sessions'; this.selectedSession = key; this.show.sessions = 'detail'; break;
      case 'back': if (this.view !== 'hosts') this.show[this.view] = 'list'; break;
      case 'close-item': this.selectedItem = null; this.show.inbox = 'list'; break;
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
      case 'next-pending': if (this.selectedItem !== null) { this.itemUi(this.selectedItem).outcome = null; this.selectedItem = nextPending(this.snapshot.items, this.selectedItem); if (this.selectedItem === null) this.show.inbox = 'list'; this.ensureDetail(); } break;
      case 'prompt': this.prompt(); return;
      case 'unfold': { const entry = Number(key), folding = this.unfolded.delete(entry); if (!folding) this.unfolded.add(entry); this.toggled = { key: entry, folding }; break; }
      case 'copy': void this.env.copy(element.dataset['text'] ?? '').then(() => { this.say('Copied'); this.render(); }, () => { this.say('Could not copy. Select the text instead.'); this.render(); }); return;
      case 'pair': this.pairing = value === '1'; break;
      case 'tn-form': this.network.form = value === '1'; this.network.fieldError = null; break;
      case 'tn-join': this.join(); return;
      case 'tn-status': this.askNetwork('status'); return;
      case 'tn-disconnect': this.dialog = { title: 'Disconnect your tailnet?', text: 'The tailnet address stops working at once, for you and for any host that uses it. Joining again needs a new one-time key.', ok: 'Disconnect', run: () => this.askNetwork('disconnect') }; break;
      case 'dialog-cancel': if (target === element || element instanceof HTMLButtonElement) this.dialog = null; else return; break;
      case 'dialog-ok': { const dialog = this.dialog; this.dialog = null; dialog?.run(); break; }
      case 'account': this.menu = false; break;
      default: return;
    }
    this.follow();
    this.render();
  };
  /** Which folded texts fit, and whether a narrow screen shows the open session at all, depend on the width. */
  private readonly onResize = (): void => {
    if (this.resizing) return;
    this.resizing = true;
    window.requestAnimationFrame(() => { this.resizing = false; this.render(); });
  };
  /** The session that is open in Sessions is the one whose messages the server is asked for. A narrow screen that
   * shows the list keeps it: whether the session is visible then depends on the width alone. */
  private follow(): void {
    const session = this.view === 'sessions' ? this.currentSession() : null;
    const route = session === null ? null : routeOf(session);
    if (route === this.watched) return;
    this.watched = route;
    this.unfolded.clear();
    this.long.clear();
    this.live.watch(session);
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
    if (next !== undefined) { this.selectedItem = next.key; this.show.inbox = 'detail'; this.ensureDetail(); }
  }
  private choose(index: number): void {
    const item = this.currentItem(), detail = item === null ? null : this.details.get(item.key)?.detail ?? null;
    if (item === null || detail === null || item.kind !== 'q' || !isOpen(item)) return;
    const option = detail.options[index];
    if (option === undefined) return;
    const ui = this.itemUi(item.key);
    if (!this.fresh(item) || this.moved(item, ui)) return;
    this.touch(item, ui);
    ui.chosen = index; ui.mode = 'answer'; ui.drafts.answer = option; ui.sync++;
  }
  private readonly onInput = (event: Event): void => {
    const element = event.target;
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
    if (this.dialog !== null) { if (event.key === 'Escape') { this.dialog = null; this.render(); } return; }
    const target = event.target instanceof HTMLElement ? event.target : null;
    if (target !== null && !this.root.contains(target) && target !== document.body) return;
    const typing = target instanceof HTMLTextAreaElement || target instanceof HTMLInputElement;
    if ((event.metaKey || event.ctrlKey) && event.key === 'Enter' && target instanceof HTMLTextAreaElement) {
      event.preventDefault();
      if (target.dataset['draft'] === 'item') this.send(target.dataset['mode'] as Change); else if (target.dataset['draft'] === 'session') this.prompt();
      return;
    }
    if (event.key === 'Escape') {
      if (this.menu) { this.menu = false; this.render(); return; }
      if (typing) { target.blur(); return; }
      if (this.env.phone() && this.view !== 'hosts' && this.show[this.view] === 'detail') { this.show[this.view] = 'list'; this.render(); }
      return;
    }
    if (typing || event.metaKey || event.ctrlKey || event.altKey || this.view !== 'inbox' || this.root.hidden || this.root.offsetParent === null) return;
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
    for (const element of this.root.querySelectorAll<HTMLElement>('[data-at]')) element.textContent = ago(Number(element.dataset['at']), now);
  };

  // ── Rendering ────────────────────────────────────────────────────────────────────────────────────────────────────
  private render(): void {
    if (this.disposed) return;
    const before = this.place();
    this.node = morph(this.node, this.build());
    for (const area of this.root.querySelectorAll('textarea')) {
      area.style.height = 'auto';
      area.style.height = `${Math.min(area.scrollHeight + 2, window.innerHeight * 0.4)}px`;
    }
    this.replace(before);
  }
  /** The pane of the open session's messages, while it has messages and is on screen. */
  private messages(): HTMLElement | null {
    const pane = this.root.querySelector<HTMLElement>('[data-tail]');
    return pane === null || pane.dataset['tail'] === '' || pane.clientHeight === 0 ? null : pane;
  }
  /** Where the reader is in the messages before they change: at their end, or at the entries now on screen, each
   * with the distance of its top from the pane's. For an entry that a click folds it is the entry's end instead:
   * that is where the click was. */
  private place(): { readonly atEnd: boolean; readonly held: readonly { readonly key: string; readonly end: boolean; readonly at: number }[] } | null {
    const pane = this.messages();
    if (pane === null) return null;
    const edge = pane.getBoundingClientRect(), held: { key: string; end: boolean; at: number }[] = [];
    for (const line of pane.querySelectorAll<HTMLElement>('.r-line')) {
      const box = line.getBoundingClientRect(), key = line.dataset['key'] ?? '';
      if (this.toggled !== null && key === `e${this.toggled.key}`) held.unshift({ key, end: this.toggled.folding, at: (this.toggled.folding ? box.bottom : box.top) - edge.top });
      else if (box.bottom > edge.top && box.top < edge.bottom) held.push({ key, end: false, at: box.top - edge.top });
    }
    return { atEnd: this.toggled === null && pane.scrollHeight - pane.scrollTop - pane.clientHeight <= END_PX, held };
  }
  /** After a rendering: which folded texts do not fit, and the reader's place. The newest message is at the end:
   * a session opens there and stays there while its reader has not scrolled away. A reader elsewhere keeps the
   * entry they were at where it was, whatever came or went above it. */
  private replace(before: ReturnType<App['place']>): void {
    const pane = this.messages();
    this.toggled = null;
    if (pane === null) { this.endShown = null; return; }
    // Only a text that does not fit its fold offers to show all of it. Read all, then write.
    const changed: { readonly line: HTMLElement; readonly key: number; readonly long: boolean }[] = [];
    for (const text of pane.querySelectorAll<HTMLElement>('.r-line-fold')) {
      const line = text.closest<HTMLElement>('.r-line'), key = Number((line?.dataset['key'] ?? '').slice(1)), long = text.scrollHeight > text.clientHeight + 1;
      if (line !== null && long !== this.long.has(key)) changed.push({ line, key, long });
    }
    for (const { line, key, long } of changed) {
      if (long) this.long.add(key); else this.long.delete(key);
      line.toggleAttribute('data-long', long);
    }
    const shown = pane.dataset['tail'] ?? null;
    if (shown !== this.endShown || (before !== null && before.atEnd)) pane.scrollTop = pane.scrollHeight;
    else if (before !== null) {
      for (const { key, end, at } of before.held) {
        const line = pane.querySelector<HTMLElement>(`.r-line[data-key="${key}"]`);
        if (line === null) continue;
        const box = line.getBoundingClientRect();
        pane.scrollTop += (end ? box.bottom : box.top) - pane.getBoundingClientRect().top - at;
        break;
      }
    }
    this.endShown = shown;
  }
  private build(): HTMLElement {
    const deep = this.view !== 'hosts' && this.show[this.view] === 'detail';
    const stale = this.snapshot.connection !== 'live';
    const body = this.snapshot.connection === 'incompatible'
      ? h('div.page', null, h('div.empty', null, h('h2', null, 'This page is out of step with the server'), h('p', null, 'The page and the server speak different versions of Reins. Reload to get the current page; what you have typed here is not kept across a reload.'), h('button.btn.btn-primary', { 'data-act': 'reload', type: 'button' }, 'Reload')))
      : this.view === 'inbox' ? this.inboxView() : this.view === 'sessions' ? this.sessionsView() : this.hostsView();
    return h('div.app', { 'data-deep': String(deep) },
      this.masthead(), this.staleBar(),
      h('div.view', { 'data-stale': stale ? 'true' : null }, body),
      this.tabbar(),
      h('div.toasts', { 'aria-live': 'polite' }, this.toast === null ? null : h('div.toast', null, icon('check'), h('span', null, this.toast.text),
        this.toast.open === null ? null : h('button.link-button', { 'data-act': 'open-item', 'data-key': this.toast.open, type: 'button' }, 'Show'))),
      this.dialog === null ? null : h('div.scrim', { 'data-act': 'dialog-cancel' }, h('div.dialog', { role: 'alertdialog', 'aria-modal': 'true', 'aria-labelledby': 'r-dialog-title' },
        h('h2', { id: 'r-dialog-title' }, this.dialog.title), h('p', null, this.dialog.text),
        h('div.dialog-actions', null, h('button.btn', { 'data-act': 'dialog-cancel', type: 'button' }, 'Cancel'), h('button.btn.btn-danger', { 'data-act': 'dialog-ok', type: 'button' }, this.dialog.ok)))),
    );
  }
  private masthead(): HTMLElement {
    const pending = pendingCount(this.snapshot.items);
    const nav = (view: View, label: string, count: number | null, attention: boolean): HTMLElement =>
      h('button', { 'data-act': 'nav', 'data-v': view, 'aria-current': this.view === view ? 'page' : null, type: 'button' }, label,
        count === null ? null : h(`span.count${attention && count > 0 ? '.count-attn' : ''}`, null, count));
    const connection = this.snapshot.connection;
    const dark = document.documentElement.dataset['theme'] === 'dark';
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
        h('button.menu-item', { role: 'menuitem', 'data-act': 'theme', type: 'button' }, icon(dark ? 'sun' : 'moon'), dark ? 'Light theme' : 'Dark theme'),
        h('button.menu-item', { role: 'menuitem', 'data-act': 'account', 'data-account-logout': true, type: 'button' }, icon('out'), 'Sign out')));
  }
  private staleBar(): HTMLElement | null {
    if (this.snapshot.connection !== 'lost') return null;
    // Keyed: it comes and goes before the view, which must stay the element it is, with its scroll and its focus.
    return h('div.stale-bar', { 'data-key': 'stale', role: 'status' }, icon('unplug'),
      h('span.grow', null, h('b', null, 'Reconnecting.'), this.lostAt === null ? ' What you see may be out of date.' : ` This is what was known at ${clock(this.lostAt, true)}.`, ' Sending is paused; what you have written stays in this tab.'),
      h('button.btn.btn-sm', { 'data-act': 'retry', type: 'button' }, 'Retry now'));
  }
  private tabbar(): HTMLElement {
    const pending = pendingCount(this.snapshot.items);
    const tab = (view: View, name: 'inbox' | 'sessions' | 'hosts', label: string, count: number): HTMLElement =>
      h('button', { 'data-act': 'nav', 'data-v': view, 'aria-current': this.view === view ? 'page' : null, type: 'button' }, icon(name), label, count > 0 ? h('span.count.count-attn', null, count) : null);
    return h('nav.tabbar', { 'aria-label': 'Sections' }, tab('inbox', 'inbox', 'Inbox', pending), tab('sessions', 'sessions', 'Sessions', 0), tab('hosts', 'hosts', 'Hosts', 0));
  }
  private groupHead(name: string, host: string, project: string): HTMLElement {
    const count = bridges(this.snapshot.sessions, project);
    const right = this.snapshot.connection !== 'live' ? h('span.state', null, dot('off'), 'last known')
      : count > 0 ? h('span.state', { title: "Connected Pi sessions that share this project's inbox" }, dot('ok'), `${count} Pi`) : h('span.muted', null, 'inbox not shared');
    return h('div.group-head', null, h('strong', null, name), h('span.at', null, `on ${host}`), h('span.push', null, right));
  }

  // Inbox
  private inboxView(): HTMLElement { return h('div.split', { 'data-show': this.show.inbox }, this.inboxList(), this.itemDetail()); }
  private itemRow(item: Summary): HTMLElement {
    const status = statusOf(item), session = sessionOf(this.snapshot.sessions, item), open = isPending(item);
    const at = this.tab === 'all' ? item.updated : item.created;
    return h('li', { 'data-key': item.key }, h(`button.row-item.${open ? 'is-open' : 'is-closed'}`, { 'data-act': 'open-item', 'data-key': item.key, 'aria-current': this.selectedItem === item.key ? 'true' : null, type: 'button' },
      h(`span.tag.tag-${open ? item.kind : 'closed'}`, null, item.id),
      h('span.ri-title', null, item.title),
      h('span.ri-age', { 'data-at': at }, ago(at, this.env.now())),
      h('span.ri-meta', null, h(`span.st.st-${status.tone}`, null, status.text),
        h('span.sep', null, session === null ? `closed session ${shortId(item.session)}` : h('span.state', null, dot(session.busy ? 'run' : 'idle'), sessionName(session))))));
  }
  private inboxList(): HTMLElement {
    const items = this.snapshot.items, groups = inboxGroups(items, this.tab), pending = pendingCount(items);
    let body: Child;
    if (groups.length > 0) {
      body = [groups.map((group) => h('section', { 'aria-label': group.projectName, 'data-key': group.project }, this.groupHead(group.projectName, group.host, group.project), h('ul', null, group.rows.map((item) => this.itemRow(item))))),
        h('p.list-end', null, this.tab === 'pending' ? 'Longest waiting first.' : 'Newest change first.', ' Projects appear while a Pi shares their inbox.')];
    } else if (this.snapshot.connection === 'connecting' || this.snapshot.loading) {
      body = h('div.empty', null, spinner(), h('p', null, this.snapshot.connection === 'connecting' ? 'Connecting…' : 'Reading the inboxes…'));
    } else if (this.snapshot.sessions.some((session) => session.inbox)) {
      const working = this.snapshot.sessions.filter((session) => session.busy).length;
      body = this.tab === 'all' && items.length === 0
        ? h('div.empty', null, h('h2', null, 'These inboxes are empty'), h('p', null, 'Questions and requests appear here as the agents post them.'))
        : h('div.empty', null, h('span.empty-mark', null, icon('check')), h('h2', null, 'Nothing is waiting for you'), h('p', null, `${working} ${working === 1 ? 'session is' : 'sessions are'} working. New questions appear here as they are asked.`), h('button.btn', { 'data-act': 'nav', 'data-v': 'sessions', type: 'button' }, 'Look at sessions'));
    } else {
      body = h('div.empty', null, h('h2', null, 'No project inbox is shared'), h('p', null, 'A project appears here while a connected Pi has “Share project inbox” on.'), h('button.btn', { 'data-act': 'nav', 'data-v': 'hosts', type: 'button' }, 'Hosts and pairing'));
    }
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
      h('div.act', null, h('time', { title: clock(entry.at) }, agoWords(entry.at, now)), h('div', null, h('b', null, entry.kind), entry.text === '' ? null : h('div.quote.wrap-any', null, entry.text))))));
  }
  private itemBody(item: Summary, entry: DetailEntry | undefined): Child {
    const detail = entry?.detail ?? null;
    if (detail === null) {
      if (entry !== undefined && entry.problem !== null) return h('div.notice.notice-warn', { role: 'alert' }, icon('alert'), h('div.notice-body', null, h('span.notice-title', null, `${item.id} could not be read`), h('span', null, problemWords(entry.problem)), h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'read-item', type: 'button' }, icon('refresh'), 'Read again'))));
      return h('p.state.muted', null, spinner(), this.snapshot.connection === 'live' ? 'Reading…' : 'Not read yet. It is read when the connection is back.');
    }
    const ui = this.itemUi(item.key), open = isOpen(item);
    const parts: Child[] = [];
    if (entry !== undefined && entry.problem !== null && detail.rev !== item.rev) parts.push(h('div.notice.notice-warn', { role: 'alert' }, icon('alert'), h('div.notice-body', null,
      h('span.notice-title', null, `r${item.rev} of ${item.id} could not be read`), h('span', null, `What follows is r${detail.rev}. `, problemWords(entry.problem)),
      h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'read-item', type: 'button' }, icon('refresh'), 'Read again')))));
    const section = (title: string, ...children: Child[]): HTMLElement => h('div.sect', null, h('h2.eyebrow', null, title), children);
    if (detail.blocker !== null && item.status === 'blocked') parts.push(h('div.notice', null, icon('info'), h('div.notice-body', null, h('span', null, h('b', null, 'Blocked in Pi: '), detail.blocker), h('span.muted', null, 'You can still resolve it from here.'))));
    if (item.kind === 'oa' && detail.instructions !== '') parts.push(section('What to do', h('div.steps', null, detail.instructions)));
    if (detail.context !== '') parts.push(section('Context', h('p.prose', null, detail.context)));
    if (item.kind === 'q' && detail.options.length > 0) {
      parts.push(section('Options', h('div.sect', { role: 'radiogroup', 'aria-label': 'Options' }, detail.options.map((option, index) =>
        h('button.opt', { role: 'radio', 'aria-checked': String(ui.chosen === index), disabled: !open || !this.fresh(item) || this.moved(item, ui), 'data-act': 'choose', 'data-v': index, type: 'button' },
          h('span.opt-key', null, index + 1), h('span.opt-text', null, option), detail.recommended.includes(index) ? h('span.opt-star', null, '★ Recommended') : h('span', null))))));
    }
    if (item.kind === 'q' && detail.recommendation !== '') parts.push(section('Recommendation', h('p.prose.quote.quote-agent', null, detail.recommendation)));
    if (item.kind === 'a') parts.push(detail.answer === null
      ? h('div.notice', null, icon('info'), h('div.notice-body', null, h('span', null, h('b', null, 'No answer yet.'), ' The model has the question. This entry turns into “✉\uFE0E unread” when it answers.')))
      : section('Answer', h('p.prose', null, detail.answer)));
    else if (detail.answer !== null && detail.answer !== '') parts.push(section(item.kind === 'q' ? 'Answer' : 'Your note', h('p.prose.saved', null, detail.answer)));
    parts.push(this.history(detail));
    return parts;
  }
  private outcomeNotice(item: Summary, ui: ItemUi): HTMLElement | null {
    const outcome = ui.outcome;
    if (outcome === null) return null;
    if (outcome.type === 'conflict') return h('div.notice.notice-warn', { role: 'alert', 'data-key': 'outcome' }, icon('alert'), h('div.notice-body', null,
      h('span.notice-title', null, `${item.id} changed while you were writing`), h('span', null, `Pi refused it because ${item.id} had changed. It is ${item.status}, r${item.rev}. Your text was not saved and is kept below. Read what is there now before you send anything.`),
      h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'outcome-clear', type: 'button' }, 'I have read it'), h('button.btn.btn-ghost.btn-sm', { 'data-act': 'discard', type: 'button' }, 'Discard my text'))));
    if (outcome.type === 'uncertain') return h('div.notice.notice-danger', { role: 'alert' }, icon('alert'), h('div.notice-body', null,
      h('span.notice-title', null, 'Not confirmed'), h('span', null, `The Pi that took this disconnected before it replied. ${item.id} may or may not have changed. Nothing is sent again by itself; read the item first.`),
      h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'reread', disabled: outcome.checking || gateOf(this.snapshot, item.project) !== null, type: 'button' }, outcome.checking ? [spinner(), 'Reading…'] : [icon('refresh'), `Read ${item.id} again`]))));
    if (outcome.type === 'checked') {
      if (outcome.result === 'changed') return h('div.notice.notice-ok', { role: 'status' }, icon('check'), h('div.notice-body', null, h('span.notice-title', null, 'It has changed'), h('span', null, `${item.id} is now ${item.status} (r${item.rev}). Check above that it says what you sent.`),
        h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'next-pending', type: 'button' }, 'Next waiting item'))));
      if (outcome.result === 'unchanged') return h('div.notice.notice-warn', { role: 'status' }, icon('info'), h('div.notice-body', null, h('span.notice-title', null, 'It has not changed'), h('span', null, `${item.id} is still r${item.rev}. Your text is below; send it again if you still want to.`),
        h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'outcome-clear', type: 'button' }, 'Continue'))));
      return h('div.notice.notice-danger', { role: 'alert' }, icon('alert'), h('div.notice-body', null, h('span.notice-title', null, 'Still not known'), h('span', null, `${item.id} could not be read. `, problemWords(outcome.result)),
        h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'outcome-clear', type: 'button' }, 'Close'))));
    }
    return h('div.notice.notice-warn', { role: 'alert' }, icon('alert'), h('div.notice-body', null, h('span.notice-title', null, 'Not saved'), h('span', null, problemWords(outcome.problem), ' Your text is kept below.'),
      h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'outcome-clear', type: 'button' }, 'Close'))));
  }
  private itemComposer(item: Summary, detail: Detail | null): HTMLElement {
    const ui = this.itemUi(item.key), modes = modesOf(item), gate = gateOf(this.snapshot, item.project);
    if (ui.mode === null || !modes.includes(ui.mode)) ui.mode = modes[0]!;
    const mode = ui.mode, text = ui.drafts[mode] ?? '';
    const labels: Record<Mode, string> = { answer: 'Answer', followup: 'Follow-up', done: 'Done' };
    const placeholders: Record<Mode, string> = { answer: 'Choose an option above or write your own answer', followup: 'Ask a further question or leave a note. The status does not change.', done: 'Note for the agent (optional)' };
    const primary: Record<Mode, string> = { answer: 'Send answer', followup: 'Add follow-up', done: 'Mark done' };
    const empty = needsText(mode) && text.trim() === '';
    const moved = this.moved(item, ui), fresh = this.fresh(item);
    const held = gate !== null || ui.sending !== null || ui.outcome?.type === 'uncertain' || moved || !fresh;
    let note = '';
    if (gate === 'stale') note = 'Sending is paused while reconnecting. You can keep writing.';
    else if (gate === null && !fresh) note = this.details.get(item.key)?.loading === false ? `r${item.rev} is not read. Sending waits until you can see it.` : `Reading r${item.rev}… Sending waits until you can see it.`;
    else if (gate === 'gone') note = `${item.projectName} is not connected: nothing can be sent. Your text stays in this tab.`;
    else if (mode === 'done') note = 'Done is your report. The agent checks the result where it can.';
    else if (mode === 'answer' && ui.chosen !== null && detail !== null && text === detail.options[ui.chosen]) note = `Option ${ui.chosen + 1}. Edit the text to add a condition.`;
    const button = (change: Change, label: string, main: boolean, disabled: boolean, hint: string | null): HTMLElement =>
      h(main ? 'button.btn.btn-primary' : 'button.btn', { 'data-act': 'send', 'data-v': change, disabled, type: 'button' }, ui.sending === change ? spinner() : null, label, hint === null ? null : h('kbd', null, hint));
    let actions: Child;
    if (ui.confirm) {
      actions = [h('span.small.grow', null, item.kind === 'q' ? `Dismiss ${item.id}? It records “no answer”, not approval.` : `Dismiss ${item.id}? It records that this was not done.`),
        h('button.btn.btn-danger', { 'data-act': 'send', 'data-v': 'dismiss', disabled: held, type: 'button' }, ui.sending === 'dismiss' ? spinner() : null, 'Dismiss'),
        h('button.btn', { 'data-act': 'confirm-dismiss', 'data-v': '0', type: 'button' }, 'Keep')];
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
        h('span', null, `You wrote this for r${ui.basis}; it is now ${item.status}, r${item.rev}. Nothing was sent. Your text is kept below. Read what is there now, then decide what to do with it.`),
        h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'adopt', disabled: !fresh, type: 'button' }, `Use my text for r${item.rev}`), h('button.btn.btn-ghost.btn-sm', { 'data-act': 'discard', type: 'button' }, 'Discard my text'))))
        : this.outcomeNotice(item, ui),
      h('div.composer-top', null,
        modes.length > 1 ? h('div.seg', { role: 'group', 'aria-label': 'What to send' }, modes.map((candidate) => h('button', { 'data-act': 'mode', 'data-v': candidate, 'aria-pressed': String(candidate === mode), type: 'button' }, labels[candidate])))
          : h('label.label', { for: id }, 'Follow-up'),
        h('span.composer-note.grow', null, note)),
      h('textarea.textarea', { id, rows: 2, 'data-key': `draft:${item.key}/${mode}`, 'data-draft': 'item', 'data-item': item.key, 'data-mode': mode, [SYNC]: ui.sync, placeholder: placeholders[mode], 'aria-label': `${labels[mode]} for ${item.id}`, value: text }),
      h('div.composer-actions', null, actions)));
  }
  private itemDetail(): HTMLElement {
    const live = this.currentItem();
    const item = live ?? (this.selectedItem === null ? null : this.knownItems.get(this.selectedItem) ?? null);
    if (item === null) {
      const pending = pendingCount(this.snapshot.items);
      return h('div.pane-detail', null, h('div.empty', null, pending > 0
        ? [h('h2', null, `${pending} waiting for you`), h('p', null, 'Choose an item on the left. Keys: ', h('code', null, 'j'), ' ', h('code', null, 'k'), ' move, ', h('code', null, '1'), '–', h('code', null, '9'), ' choose an option, ', h('code', null, SEND_KEY), ' sends.')]
        : [h('span.empty-mark', null, icon('check')), h('h2', null, 'All clear'), h('p', null, 'Nothing is waiting for you in the projects that are connected now.')]));
    }
    const entry = this.details.get(item.key), detail = entry?.detail ?? null;
    const status = statusOf(item), session = sessionOf(this.snapshot.sessions, item), now = this.env.now();
    const order = inboxOrder(this.snapshot.items, this.tab), index = order.findIndex((candidate) => candidate.key === item.key);
    const from: Child = session === null ? h('span.muted', { title: item.session }, `a closed session (${shortId(item.session)})`)
      : [h('button.link-button', { 'data-act': 'open-session', 'data-key': routeOf(session), type: 'button' }, sessionName(session)), ' ',
        h('span.state.muted', null, dot(session.busy ? 'run' : 'idle'), session.busy ? ['working', session.busySince === null ? null : [' ', h('span.num', { 'data-since': session.busySince }, duration(session.busySince, now))]] : 'idle')];
    const gone = live === null || gateOf(this.snapshot, item.project) === 'gone';
    return h('div.pane-detail', null,
      h('div.detail-bar', null,
        h('button.btn.btn-ghost.btn-sm.back', { 'data-act': 'back', type: 'button' }, icon('left'), 'Inbox'),
        h('div.crumbs', null, h('span.proj', null, item.projectName), h('span', null, `on ${item.host}`)),
        h('span.push.num.nowrap', null, index >= 0 ? `${index + 1} of ${order.length}` : ''),
        h('button.btn.btn-ghost.btn-sm.btn-icon', { 'data-act': 'step', 'data-v': '-1', disabled: index <= 0, 'aria-label': 'Previous item', title: 'Previous (k)', type: 'button' }, icon('up')),
        h('button.btn.btn-ghost.btn-sm.btn-icon', { 'data-act': 'step', 'data-v': '1', disabled: index < 0 || index >= order.length - 1, 'aria-label': 'Next item', title: 'Next (j)', type: 'button' }, icon('down'))),
      h('div.pane.pane-col', { 'data-key': `item:${item.key}` },
        h('article.detail', null,
          !gone || this.snapshot.connection !== 'live' ? null : h('div.notice.notice-warn', { role: 'alert' }, icon('unplug'), h('div.notice-body', null, h('span.notice-title', null, `${item.projectName} is no longer connected`),
            h('span', null, `No connected Pi shares its inbox now. This is ${item.id} as it was last read; nothing can be sent. The project returns when a Pi with “Share project inbox” on opens it.`),
            h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'close-item', type: 'button' }, 'Close')))),
          h('header.d-head', null,
            h('div.d-kicker', null, h(`span.tag.tag-${isPending(item) ? item.kind : 'closed'}`, null, item.id), h('span', null, KIND_WORDS[item.kind]), h(`span.st.st-${status.tone}.sep`, null, status.text), h('span.sep', { title: 'Revision' }, `r${item.rev}`),
              entry?.loading === true && detail !== null ? h('span.sep.state', null, spinner(), 'updating') : null),
            h('h1.d-title', null, detail?.title ?? item.title),
            h('div.d-kicker', null, h('span', null, `${item.projectName} on ${item.host}`), h('span.sep', null, 'from ', from), h('span.sep', { title: clock(item.created) }, `${item.kind === 'oa' ? 'requested' : 'asked'} ${agoWords(item.created, now)}`))),
          this.itemBody(item, entry)),
        this.itemComposer(item, detail)));
  }

  // Sessions
  private sessionState(session: Session): Child {
    if (!session.busy) return 'idle';
    return session.busySince === null ? 'working' : ['working ', h('span.num', { 'data-since': session.busySince }, duration(session.busySince, this.env.now()))];
  }
  private sessionsView(): HTMLElement { return h('div.split', { 'data-show': this.show.sessions }, this.sessionList(), this.sessionDetail()); }
  private sessionList(): HTMLElement {
    const sessions = this.snapshot.sessions, groups = sessionGroups(sessions), live = this.snapshot.connection === 'live';
    const row = (session: Session): HTMLElement => {
      const waiting = waitingOf(this.snapshot.items, session).length;
      const chips: Child[] = [waiting > 0 ? h('span.chip.chip-warn', null, `${waiting} waiting on you`) : null, session.prompts ? null : h('span.chip.chip-line', null, icon('lock', true), 'prompts off'), session.inbox ? null : h('span.chip.chip-line', null, 'inbox not shared')];
      return h('li', { 'data-key': session.key }, h('button.row-item', { 'data-act': 'open-session', 'data-key': routeOf(session), 'aria-current': this.selectedSession === routeOf(session) ? 'true' : null, type: 'button' },
        h('span.sess-dot', null, dot(!live ? 'off' : session.busy ? 'run' : 'idle')), h('span.ri-title.sess-name', null, sessionName(session)), h('span.ri-age', null, this.sessionState(session)),
        chips.some((chip) => chip !== null) ? h('span.ri-meta', null, chips) : null));
    };
    const body: Child = groups.length > 0
      ? [groups.map((group) => h('section', { 'data-key': group.project }, this.groupHead(group.projectName, group.host, group.project), h('ul', null, group.rows.map(row)))), h('p.list-end', null, 'A session is listed while its Pi is connected and shares its inbox or accepts prompts.')]
      : this.snapshot.connection === 'connecting' ? h('div.empty', null, spinner(), h('p', null, 'Connecting…'))
        : h('div.empty', null, h('h2', null, 'No session is connected'), h('p', null, 'Open Pi on a paired host and turn on “Share project inbox” or “Accept prompts”.'), h('button.btn', { 'data-act': 'nav', 'data-v': 'hosts', type: 'button' }, 'Hosts and pairing'));
    return h('div.pane-list', null,
      h('div.list-head', null, h('span.label.grow', null, 'Live sessions'), h('span.state.small.muted', null, dot(live ? 'ok' : 'off'), `${sessions.length} on ${new Set(sessions.map((session) => session.host)).size} hosts`)),
      h('div.pane', null, body));
  }
  private receipt(receipt: Receipt): HTMLElement {
    const out: Child = receipt.out === 'idle' ? [h('span.chip.chip-ok', null, icon('check', true), 'submitted'), h('span.muted', null, 'Pi took it while the session was idle')]
      : receipt.out === 'working' ? [h('span.chip.chip-accent', null, 'submitted'), h('span.muted', null, 'Pi took it while the session was working; it waits behind the current turn')]
        : receipt.out === 'uncertain' ? [h('span.chip.chip-danger', null, 'not confirmed'), h('span.muted', null, 'it may or may not have reached Pi; it is not sent again')]
          : [h('span.chip.chip-danger', null, 'not sent'), h('span.muted', null, problemWords(receipt.out))];
    return h('div.receipt', { 'data-key': 'receipt' }, h('time', { title: 'Sent from this tab' }, clock(receipt.at).slice(0, 5)), h('div', null, h('p', null, receipt.text), h('div.out', null, out)));
  }
  private sessionDetail(): HTMLElement {
    const key = this.selectedSession, live = this.currentSession(), session = live ?? (key === null ? null : this.knownSessions.get(key) ?? null);
    if (key === null || session === null) return h('div.pane-detail', null, h('div.empty', null, h('h2', null, 'Choose a session'), h('p', null, 'You see what each session is doing, what it waits for and its recent messages, and you can type a prompt where the session accepts them.')));
    const ui = this.sessionUi(key), stale = this.snapshot.connection !== 'live', waiting = waitingOf(this.snapshot.items, session);
    const name = sessionName(session), id = 'r-prompt';
    const area = (label: string, placeholder: string | null): HTMLElement => h('textarea.textarea', { id, rows: 2, 'data-key': `prompt:${key}`, 'data-draft': 'session', 'data-route': key, [SYNC]: ui.sync, placeholder, 'aria-label': label, value: ui.draft });
    // How the last prompt ended stays beside the box it was written in, under the newest message.
    const sent = ui.receipt === null ? null : this.receipt(ui.receipt);
    let composer: HTMLElement;
    if (live === null && !stale) {
      composer = h('div.composer', null, h('div.composer-in', null, h('div.notice.notice-warn', { role: 'alert' }, icon('unplug'), h('div.notice-body', null, h('span.notice-title', null, `${name} is no longer connected`),
        h('span', null, 'This connection of the session has ended. A prompt is never held for it and never sent to another connection, also when the session returns: it is then listed again and starts with an empty box.', ui.draft === '' ? '' : ' Your text is kept below for copying.'))),
        ui.draft === '' ? null : [h('textarea.textarea', { rows: 2, readonly: true, 'data-key': `gone:${key}`, 'aria-label': 'Unsent text', value: ui.draft }), h('div.composer-actions', null, h('button.btn', { 'data-act': 'copy', 'data-text': ui.draft, type: 'button' }, icon('copy'), 'Copy text'))],
        sent));
    } else if (!session.prompts) {
      composer = h('div.composer', null, h('div.composer-in', null, h('div.notice', null, icon('lock'), h('div.notice-body', null, h('span.notice-title', null, 'This session does not accept prompts'),
        h('span', null, '“Accept prompts” is off for it. It is turned on in Pi, on the host, with ', h('code', null, '/reins settings'), '; it cannot be turned on from a browser.'))),
        sent));
    } else {
      const busy = session.busy;
      composer = h('div.composer', null, h('div.composer-in', null,
        h('div.composer-top', null, h('label.label', { for: id }, `${busy ? 'Follow-up' : 'Prompt'} for ${name}`),
          h('span.composer-note.grow', null, stale ? 'Sending is paused while reconnecting. You can keep writing.' : busy ? 'It is working: Pi takes your text as a follow-up after the current turn. It waits inside Pi and is lost if Pi exits first.' : 'It is idle: Pi takes your text as the next prompt.')),
        area(`${busy ? 'Follow-up' : 'Prompt'} for ${name}`, busy ? 'Write a follow-up…' : 'Write a prompt…'),
        h('div.composer-actions', null,
          h('button.btn.btn-primary', { 'data-act': 'prompt', disabled: stale || ui.sending || ui.draft.trim() === '', type: 'button' }, ui.sending ? spinner() : icon('send'), busy ? 'Queue follow-up' : 'Send prompt', h('kbd', null, SEND_KEY)),
          session.inbox ? null : h('span.composer-note.grow', null, 'This session’s inbox is not shared.')),
        sent));
    }
    const read = this.snapshot.transcript, entries = read !== null && read.session === key ? read.entries : null;
    const messages: Child = live === null && !stale ? h('p.muted.small', null, 'Reins keeps nothing of a connection that has ended.')
      : entries === null ? h('p.muted.small', null, stale ? 'Not read before the connection was lost.' : 'Reading…')
        : entries.length === 0 ? h('p.muted.small', null, 'Reins holds no messages of this session yet. They appear as the session writes them; a Pi that was started before it could send its messages sends none until it is restarted.')
          : [h('p.hint', null, `The last ${TAIL_ENTRIES} entries at most; a tool call and its output are one each. Reins holds them in memory while this session is connected and drops them when it disconnects. A reply that is still being written appears when it is finished.`),
            h('ol.tail-list', null, entries.map((entry) => this.line(entry)))];
    return h('div.pane-detail', null,
      h('div.detail-bar', null, h('button.btn.btn-ghost.btn-sm.back', { 'data-act': 'back', type: 'button' }, icon('left'), 'Sessions'), h('div.crumbs', null, h('span.proj', null, session.projectName), h('span', null, `on ${session.host}`)), h('span.push.mono.xs', { title: session.id }, shortId(session.id))),
      h('div.pane.pane-col', { 'data-key': `session:${key}`, 'data-tail': entries !== null && entries.length > 0 ? key : '' },
        h('article.detail', null,
          h('header.d-head', null,
            h('div.d-kicker', null, live === null && !stale ? h('span.state', null, dot('bad'), 'disconnected') : [h('span.state', null, dot(stale ? 'off' : session.busy ? 'run' : 'idle'), this.sessionState(session)), stale ? h('span.sep', null, 'last known') : null]),
            h('h1.d-title', null, name),
            h('div.d-kicker', null, h('span', null, `${session.projectName} on ${session.host}`), h('span.sep.mono.wrap-any', null, session.id)),
            h('div.caps', null, session.inbox ? h('span.chip.chip-ok', null, icon('check', true), 'shares project inbox') : h('span.chip.chip-line', null, 'inbox not shared'),
              session.prompts ? h('span.chip.chip-ok', null, icon('check', true), 'accepts prompts') : h('span.chip.chip-line', null, icon('lock', true), 'prompts off'))),
          h('div.sect', null, h('h2.eyebrow', null, 'Waiting on you from this session'),
            !session.inbox ? h('p.muted.small', null, 'This session does not share its project inbox, so its items are not visible here.')
              : waiting.length > 0 ? waiting.map((item) => h('button.mini-item', { 'data-act': 'open-item', 'data-key': item.key, type: 'button' }, h(`span.tag.tag-${item.kind}`, null, item.id), h('span.t', null, item.title), h('span.muted.xs.num', { 'data-at': item.created }, ago(item.created, this.env.now())), icon('right', true)))
                : h('p.muted.small', null, 'Nothing. It is not waiting for you.')),
          h('div.sect', { 'data-key': 'messages' }, h('h2.eyebrow', null, 'Recent messages'), messages)),
        composer));
  }
  private line(entry: Entry): HTMLElement {
    const fold = FOLDED.has(entry.kind) && entry.text !== '', open = this.unfolded.has(entry.key);
    return h(`li.line.line-${entry.kind}`, { 'data-key': `e${entry.key}`, 'data-failed': entry.failed ? 'true' : null, 'data-open': open ? 'true' : null, 'data-long': fold && !open && this.long.has(entry.key) },
      h('div.line-head', null, h('span.line-who', null, WHO[entry.kind](entry)), entry.cut ? h('span.line-cut', null, 'shortened') : null,
        entry.at === null ? null : h('time', { 'data-at': entry.at }, ago(entry.at, this.env.now()))),
      entry.text === '' ? null : h('div.line-text', null, h(fold && !open ? 'div.line-fold' : 'div', null, entry.text)),
      fold ? h('button.link-button.line-more', { 'data-act': 'unfold', 'data-key': entry.key, type: 'button' }, open ? 'Show less' : 'Show all') : null);
  }

  // Hosts
  private codeLine(text: string, label: string): HTMLElement {
    return h('div.cmd', null, h('span', null, text), h('button.btn.btn-ghost.btn-sm.btn-icon', { 'data-act': 'copy', 'data-text': text, 'aria-label': `Copy ${label}`, type: 'button' }, icon('copy')));
  }
  private pairCard(): HTMLElement | null {
    if (!this.pairing) return null;
    const step = (index: number, title: string, ...body: Child[]): HTMLElement => h('li.step', { 'data-now': index === 1 ? 'true' : null }, h('span.step-n', null, index), h('div.step-body', null, h('h3', null, title), body));
    const tailnet = this.network.status?.state === 'online' ? this.network.status.url : null;
    return h('section.card', { 'aria-label': 'Pair a host' },
      h('div.card-head', null, h('h2.card-title', null, 'Pair a Pi host'), h('button.btn.btn-ghost.btn-sm.push', { 'data-act': 'pair', 'data-v': '0', type: 'button' }, 'Close')),
      h('div.card-body', null, h('ol.stepper', null,
        step(1, 'Create an access token for the host', h('p', null, 'Tokens are made in the standard Access tokens section of your account. Make one per host, named after it, so that you can cut off one host alone.'),
          h('div', null, h('button.btn', { 'data-account-settings': 'tokens', type: 'button' }, icon('key'), 'Open Access tokens'))),
        step(2, 'On the host, save the token without showing it', h('p', null, 'Run the two commands one at a time. The second waits for you to paste the token and press Enter; nothing is shown, and nothing lands in the shell history.'),
          this.codeLine('install -d -m 700 ~/.config/reins', 'first command'), this.codeLine('( umask 077; IFS= read -rs t && printf \'%s\\n\' "$t" > ~/.config/reins/token )', 'second command'),
          h('p.hint', null, 'For bash or zsh. Any way that leaves the token in a file only you can read will do.')),
        step(3, 'Point Pi at Reins', h('p', null, 'Set both variables in the environment Pi starts from (shell profile or Home Manager). They are read from there only: a project or a session cannot change them.'),
          this.codeLine(`export PI_REINS_URL=${this.env.origin}`, 'URL variable'), this.codeLine('export PI_REINS_TOKEN_FILE=~/.config/reins/token', 'token file variable'),
          tailnet === null || tailnet === '' ? null : h('p.hint', null, `A host on your tailnet can use ${tailnet} as the URL.`)),
        step(4, 'In Pi, choose what a session shares', h('p', null, 'Run ', h('code', null, '/reins settings'), '. “Share project inbox” and “Accept prompts” are both off until you turn them on, for a session, a project or everywhere. A session with either one on also sends its recent messages.')),
        step(5, 'The host appears above when its Pi connects', h('p', null, 'This page updates by itself. Nothing connects until one of the two settings is on.')))));
  }
  private tailnetCard(): HTMLElement {
    const net = this.network, state = net.status?.state ?? null;
    let body: Child;
    const problem = net.problem === null ? null : h('div.notice.notice-warn', { role: 'alert' }, icon('alert'), h('div.notice-body', null, h('span', null, 'The tailnet state could not be read or changed. ', problemWords(net.problem)), h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'tn-status', type: 'button' }, 'Check again'))));
    if (state === null) body = net.busy ? h('p.state.muted', null, spinner(), 'Reading…') : null;
    else if (net.form || (state === 'off' && net.busy)) {
      body = h('ol.stepper', null,
        h('li.step', { 'data-now': 'true' }, h('span.step-n', null, 1), h('div.step-body', null, h('h3', null, "Create an auth key in your tailnet's admin console"), h('p', null, 'Make it ', h('b', null, 'one-time'), ' and short-lived (an hour is enough). Reins uses it once, to join.'))),
        h('li.step', { 'data-now': 'true' }, h('span.step-n', null, 2), h('div.step-body', null, h('h3', null, 'Give it to Reins'),
          h('div.field', null, h('label.label', { for: 'r-tn-key' }, 'One-time auth key'),
            h('input.input.mono', { id: 'r-tn-key', type: 'password', autocomplete: 'off', spellcheck: 'false', disabled: net.busy, 'aria-describedby': 'r-tn-key-hint', 'aria-invalid': net.fieldError === null ? null : 'true' }),
            net.fieldError === null ? null : h('span.field-error', { role: 'alert' }, net.fieldError),
            h('span.hint', { id: 'r-tn-key-hint' }, "The key is sent once and is not kept in this page. The node's name is assigned for you.")),
          h('div.composer-actions', null, h('button.btn.btn-primary', { 'data-act': 'tn-join', disabled: net.busy, type: 'button' }, net.busy ? spinner() : null, 'Join the tailnet'), h('button.btn.btn-ghost', { 'data-act': 'tn-form', 'data-v': '0', disabled: net.busy, type: 'button' }, 'Cancel')))));
    } else if (state === 'off') {
      body = [h('p.muted', null, 'Reins can join your own tailnet, so that you and your hosts reach it without the public web. The tailnet only carries the connection: signing in there is the same as here.'),
        h('div', null, h('button.btn.btn-primary', { 'data-act': 'tn-form', 'data-v': '1', type: 'button' }, icon('plus'), 'Add your tailnet'))];
    } else if (state === 'connecting') {
      body = h('div.notice.notice-info', null, spinner(), h('div.notice-body', null, h('span.notice-title', null, 'Joining your tailnet…'), h('span', null, 'Setup can take up to two minutes.')));
    } else if (state === 'failed') {
      const failure = net.status?.failure ?? null, detail = net.status?.detail ?? null;
      const words = failure === null ? UNEXPLAINED : FAILURES[failure];
      const lead = failure !== 'refused' ? h('span', null, words.lead) : detail === null ? null : h('span', null, words.lead, h('code.wrap-any', null, detail));
      body = h('div.notice.notice-danger', { role: 'alert' }, icon('alert'), h('div.notice-body', null, h('span.notice-title', null, words.title), lead,
        h('ul.small', null, words.steps.map((line) => h('li', null, `· ${line}`))),
        h('div.notice-actions', null, h('button.btn.btn-sm', { 'data-act': 'tn-disconnect', disabled: net.busy, type: 'button' }, 'Remove failed enrollment…'))));
    } else {
      const url = net.status?.url ?? '';
      body = [h('dl.facts', null,
        h('dt', null, 'Address'), h('dd', null, h('span.mono', null, url), ' ', url === '' ? null : h('button.btn.btn-ghost.btn-sm.btn-icon', { 'data-act': 'copy', 'data-text': url, 'aria-label': 'Copy address', type: 'button' }, icon('copy'))),
        h('dt', null, 'Signing in'), h('dd', null, 'the same as on the web: your password, and your two-factor code where your account asks for one')),
        h('p.hint', null, 'The tailnet decides who can reach this address; Reins still asks everyone to sign in. “Online” means Reins is listening there; it does not test the address from your side.'),
        h('div', null, h('button.btn.btn-danger-quiet', { 'data-act': 'tn-disconnect', disabled: net.busy, type: 'button' }, 'Disconnect…'))];
    }
    const badge: Record<Network['state'], readonly ['ok' | 'run' | 'off' | 'bad', string]> = { off: ['off', 'off'], connecting: ['run', 'connecting'], online: ['ok', 'online'], failed: ['bad', 'failed'] };
    return h('section.card', { 'aria-label': 'Tailnet' },
      h('div.card-head', null, icon('globe'), h('h2.card-title', null, 'Your tailnet'), state === null ? null : h('span.state.push.small', null, dot(badge[state][0]), badge[state][1])),
      h('div.card-body', null, problem, body));
  }
  private hostsView(): HTMLElement {
    const sessions = this.snapshot.sessions, rows = hostRows(sessions), live = this.snapshot.connection === 'live';
    const shared = new Set(sessions.filter((session) => session.inbox).map((session) => session.project)).size;
    return h('div.page', null, h('div.page-in', null,
      h('header', null, h('h1.page-title', null, 'Hosts'), h('p.page-sub', null, 'Reins relays between this browser and the Pi sessions that are connected right now. It keeps no inbox items or prompts, and of a session only its recent messages, in memory, while it is connected: when the last Pi of a project disconnects, the project leaves this app.')),
      h('section.path', { 'aria-label': 'Access path' },
        h('div.path-node', null, h('h3', null, icon('user'), 'This browser'), h('p', null, `Signed in as ${this.user.login || this.user.displayName}.`), h('p.mono', null, this.env.origin.replace(/^https?:\/\//, ''))),
        h('div.path-link', { 'data-live': String(live) }, h('span', null, live ? 'live' : 'retrying')),
        h('div.path-node', null, h('h3', null, icon('reins'), 'Reins server'), h('p', null, 'Relays what is live.'), h('p', null, 'Stores account and tailnet settings, not session history.')),
        h('div.path-link', { 'data-live': String(live && sessions.length > 0) }, h('span', null, sessions.length > 0 ? 'live' : 'none')),
        h('div.path-node', null, h('h3', null, icon('sessions'), 'Pi'), h('p', null, `${sessions.length} ${sessions.length === 1 ? 'session' : 'sessions'} on ${rows.length} ${rows.length === 1 ? 'host' : 'hosts'}.`), h('p', null, `${shared} project ${shared === 1 ? 'inbox' : 'inboxes'} shared.`))),
      h('section.card', { 'aria-label': 'Pi hosts' },
        h('div.card-head', null, h('h2.card-title', null, 'Connected hosts'), h('button.btn.btn-primary.push', { 'data-act': 'pair', 'data-v': '1', disabled: this.pairing, type: 'button' }, icon('plus'), 'Pair a host')),
        h('table.table', null,
          h('thead', null, h('tr', null, h('th', null, 'Host'), h('th', null, 'Sessions'), h('th', null, 'Inboxes shared'))),
          h('tbody', null, rows.length === 0 ? h('tr', null, h('td.muted', { colspan: 3 }, 'No host is connected. A host is listed while one of its Pi sessions is connected.'))
            : rows.map((row) => h('tr', { 'data-key': row.host },
              h('td', null, h('div.t-name.state', null, dot(live ? 'ok' : 'off'), row.host)),
              h('td', { 'data-th': 'Sessions' }, row.sessions.map((session, index) => [index === 0 ? null : ', ', h('button.link-button', { 'data-act': 'open-session', 'data-key': routeOf(session), type: 'button' }, sessionName(session))])),
              h('td', { 'data-th': 'Inboxes shared' }, row.shared.length > 0 ? row.shared.join(', ') : h('span.muted', null, 'none')))))),
        h('div.card-foot', null, h('span.grow', null, 'A host connects with one of your access tokens. To cut a host off, revoke its token: it can do nothing more through Reins, and it leaves this list within a few seconds.'),
          h('button.btn.btn-sm', { 'data-account-settings': 'tokens', type: 'button' }, icon('key'), 'Open Access tokens'))),
      this.pairCard(),
      this.tailnetCard()));
  }
}
