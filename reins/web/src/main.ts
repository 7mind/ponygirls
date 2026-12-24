// Page entry: who is signed in decides what is mounted. Signed out, the shared account module renders its own pages
// into [data-account-auth]; signed in, one App per account, beside the module's [data-account-outlet].
import { connect } from './live.js';
import type { Snapshot, User } from './live.js';
import { App, type Environment } from './app.js';
import type { Permission } from './notify.js';

const ACCOUNT_API = '/api/account/v1';
const SHELL_CLASS = 'r-shell';

type Identity = { readonly state: 'in'; readonly user: User } | { readonly state: 'out' } | { readonly state: 'unknown' };

const text = (value: unknown): string => (typeof value === 'string' ? value : '');
async function identify(): Promise<Identity> {
  let response: Response;
  try { response = await fetch(ACCOUNT_API, { headers: { Accept: 'application/json', 'X-Account-Request': '1' }, credentials: 'same-origin', cache: 'no-store' }); }
  catch { return { state: 'unknown' }; }
  if (response.status === 401) return { state: 'out' };
  if (!response.ok) return { state: 'unknown' };
  let body: unknown;
  try { body = await response.json(); } catch { return { state: 'unknown' }; }
  const user = typeof body === 'object' && body !== null ? (body as { user?: unknown }).user : undefined;
  if (typeof user !== 'object' || user === null) return { state: 'out' };
  const fields = user as Record<string, unknown>, id = text(fields['id']), actor = text(fields['actor']);
  // No user id is a signed-out answer, whatever else the body holds.
  if (id === '' || actor === '') return { state: 'out' };
  return { state: 'in', user: { id, actor, displayName: text(fields['displayName']), login: text(fields['login']) } };
}

/** Where this browser keeps the person's choice to be notified, and what is kept for "on". */
const NOTIFY_KEY = 'reins.notify', NOTIFY_ON = '1';
/** Whether a page can make a notification here; `null` until that is known. Chrome on Android has the interface
 * and refuses its constructor to a page. */
let constructible: boolean | null = null;
function permission(): Permission {
  if (typeof Notification === 'undefined') return 'unavailable';
  // Without the permission, making one shows nothing: it works or throws. With it, the first one shown tells.
  if (constructible === null && Notification.permission !== 'granted') {
    try { new Notification('').close(); constructible = true; } catch { constructible = false; }
  }
  return constructible === false ? 'unavailable' : Notification.permission;
}

const environment: Environment = {
  now: () => Date.now(),
  zone: (at) => -new Date(at).getTimezoneOffset(),
  origin: window.location.origin,
  phone: () => window.matchMedia('(max-width: 720px)').matches,
  copy: (value) => navigator.clipboard.writeText(value),
  reload: () => window.location.reload(),
  permission,
  askPermission: () => Notification.requestPermission().then(() => permission(), () => permission()),
  notify: (note, clicked) => {
    let shown: Notification;
    try { shown = new Notification(note.title, { body: note.body, tag: note.tag, silent: true }); } catch { constructible = false; return null; }
    constructible = true;
    shown.addEventListener('click', clicked);
    return { close: () => shown.close() };
  },
  inFront: () => document.visibilityState === 'visible' && document.hasFocus(),
  toFront: () => window.focus(),
  // A browser that refuses its storage keeps no choice: notifications stay off there.
  notifying: () => { try { return window.localStorage.getItem(NOTIFY_KEY) === NOTIFY_ON; } catch { return false; } },
  setNotifying: (on) => { try { if (on) window.localStorage.setItem(NOTIFY_KEY, NOTIFY_ON); else window.localStorage.removeItem(NOTIFY_KEY); } catch { return; } },
};

function element<K extends keyof HTMLElementTagNameMap>(tag: K, attrs: Readonly<Record<string, string>>, ...children: (Node | string)[]): HTMLElementTagNameMap[K] {
  const node = document.createElement(tag);
  for (const [name, value] of Object.entries(attrs)) node.setAttribute(name, value);
  node.append(...children);
  return node;
}

class Page {
  private app: App | null = null;
  private owner: string | null = null;
  private checking = false;
  private again = false;
  private wasLive = false;

  constructor(private readonly root: HTMLElement) {
    document.addEventListener('account:changed', () => void this.revalidate());
    document.addEventListener('account:route', (event) => {
      const section = (event as CustomEvent<{ section: string | null } | null>).detail?.section ?? null;
      document.body.classList.toggle(SHELL_CLASS, this.app !== null && section === null);
    });
    void this.revalidate();
  }

  /** Asks who is signed in and shows that; one question at a time, the latest request wins. */
  private async revalidate(): Promise<void> {
    if (this.checking) { this.again = true; return; }
    this.checking = true;
    try {
      do {
        this.again = false;
        const identity = await identify();
        if (identity.state === 'in') this.signedIn(identity.user);
        else if (identity.state === 'out') this.signedOut();
        else if (this.app === null) this.unreachable();
      } while (this.again);
    } finally { this.checking = false; }
  }
  private unmount(): void {
    this.app?.dispose();
    this.app = null; this.owner = null; this.wasLive = false;
    document.body.classList.remove(SHELL_CLASS);
  }
  private signedIn(user: User): void {
    // The same account stays mounted with what it holds; another account gets a new App and none of the old drafts.
    if (this.app !== null && this.owner === `${user.id}\n${user.actor}`) return;
    this.unmount();
    const main = element('main', { id: 'main' });
    this.root.replaceChildren(main, element('div', { 'data-account-outlet': '', 'data-account-user-id': user.id, hidden: '' }));
    this.owner = `${user.id}\n${user.actor}`;
    this.app = new App(main, user, (who, receive) => connect(who, (snapshot) => this.observe(snapshot, receive)), environment);
    document.body.classList.toggle(SHELL_CLASS, !window.location.hash.startsWith('#account'));
  }
  private observe(snapshot: Snapshot, receive: (snapshot: Snapshot) => void): void {
    if (snapshot.connection === 'signed-out') {
      // The server no longer knows this session: the area is torn down at once, then the page asks who is signed in.
      this.unmount();
      document.dispatchEvent(new CustomEvent('account:invalidate', { detail: { reason: 'signed-out' } }));
      void this.revalidate();
      return;
    }
    if (snapshot.connection === 'live' && !this.wasLive && this.app !== null) document.dispatchEvent(new CustomEvent('account:invalidate'));
    this.wasLive = snapshot.connection === 'live';
    receive(snapshot);
  }
  private signedOut(): void {
    this.unmount();
    if (this.root.querySelector('[data-account-auth]') !== null) return;
    this.root.replaceChildren(element('main', { id: 'main', class: 'auth-page', 'data-account-auth': '' }));
  }
  private unreachable(): void {
    const retry = element('button', { class: 'btn btn-primary', type: 'button' }, 'Try again');
    retry.addEventListener('click', () => void this.revalidate());
    this.root.replaceChildren(element('main', { id: 'main', class: 'auth-page' },
      element('div', { class: 'auth-card' }, element('h1', { class: 'auth-title' }, 'Reins cannot be reached'), element('p', { class: 'muted' }, 'The server did not answer. Nothing was sent.'), retry)));
  }
}

const root = document.getElementById('reins-root');
if (root === null) throw new Error('index.html has no #reins-root');
new Page(root);
