// Browser fixture for the view's tests: the production App over DummyLive and an invented world. Served only by
// tests/browser.mjs; not part of the build.
import { App, type Environment } from '../src/app.js';
import type { Note, Permission } from '../src/notify.js';
import type { Detail, Entry, Session, Snapshot, User } from '../src/live.js';
import { DummyLive, type World } from './dummy-live.js';

const T0 = Date.UTC(2026, 0, 15, 14, 0, 0);
const MIN = 60_000;
const session = (key: string, name: string, project: string, projectName: string, host: string, id: string, busy: boolean, inbox: boolean, prompts: boolean, rest: Partial<Session> = {}): Session =>
  ({ key, id, host, user: 'mira', cwd: `~/src/${projectName}`, name, firstMessage: '', project, projectName, started: T0 - 95 * MIN, busy, since: T0 - (busy ? 4 : 42) * MIN, inbox, prompts, ...rest });
let keys = 0;
const entry = (minutes: number, kind: Entry['kind'], label: string, text: string, rest: Partial<Entry> = {}): Entry =>
  ({ key: ++keys, at: T0 - minutes * MIN, kind, label, text, cut: false, failed: false, ...rest });
const item = (project: string, projectName: string, host: string, id: string, kind: Detail['kind'], status: Detail['status'], sessionId: string, minutes: number, title: string, rest: Partial<Detail>): Detail =>
  ({ key: `${project}/${id}`, project, projectName, host, id, kind, status, session: sessionId, rev: 2, title, created: T0 - minutes * MIN, updated: T0 - minutes * MIN,
    context: '', options: [], recommended: [], recommendation: '', instructions: '', answer: null, blocker: null, activity: [{ kind: 'created', text: '', at: T0 - minutes * MIN }], ...rest });

export function world(): World {
  return {
    connection: 'live',
    network: { state: 'off', url: '', failure: null, detail: null },
    sessions: [
      session('route-1', 'csv-import', 'p-tide', 'tidepool', 'kestrel', 's-csv', true, true, true, { started: T0 - 36 * MIN, firstMessage: 'Add duplicate-SKU validation to the CSV importer. Reject a file in which a SKU appears twice, unless you find a reason not to.' }),
      session('route-2', 'release-notes', 'p-tide', 'tidepool', 'kestrel', 's-rel', false, true, true, { started: T0 - 26 * 60 * MIN, since: T0 - 9 * MIN }),
      session('route-3', 'flaky-tests', 'p-lantern', 'lanternfish', 'kestrel', 's-flaky', true, true, false, { cwd: '~/src/lanternfish/.worktrees/wt-lanternfish-scheduler-resume' }),
      // Never named: listed by the beginning of its first prompt, which is text like any other remote text.
      session('route-4', '', 'p-sand', 'sandbox', 'wren', 's-scratch', false, false, true, { user: 'ops', cwd: '/srv/scratch', started: T0 - 9 * 24 * 60 * MIN, since: T0 - 3 * 60 * MIN, firstMessage: 'Compare the two parsers on the scratch data <img src=x onerror="window.__xss=1">' }),
    ],
    // route-2 has sent the server nothing (a Pi that was not restarted since its upgrade); of route-4 the server
    // has said nothing yet.
    transcripts: {
      'route-2': [],
      'route-1': [
        entry(34, 'user', '', 'Add duplicate-SKU validation to the CSV importer. Reject a file in which a SKU appears twice, unless you find a reason not to.'),
        entry(34, 'thinking', '', 'The importer reads rows in batches of 500, so a duplicate can straddle two batches. The check needs a set that lives for the whole file.'),
        entry(33, 'assistant', '', 'I will read how the importer reports validation errors before I change the validation step.'),
        entry(33, 'call', 'read', 'path: src/import/csv.ts'),
        entry(33, 'output', 'read', Array.from({ length: 14 }, (_, line) => `${String(line + 1).padStart(2)}  const row${line} = parse(file, ${line});`).join('\n'), { cut: true }),
        entry(31, 'call', 'bash', 'command: npm test -- import\ntimeout: 120'),
        entry(30, 'output', 'bash', 'FAIL src/import/csv.test.ts\n  ✕ rejects a file with a duplicate SKU (41 ms)\n\nTests: 1 failed, 41 passed, 42 total', { failed: true }),
        entry(30, 'assistant', '', 'The sample file has 12,480 rows, and 37 SKUs appear more than once.\n\nRejecting the whole file and keeping one row each change what gets imported, so this is your decision: Q41 is in your inbox.'),
        entry(12, 'note', 'compaction', 'Context compacted. The summary keeps the importer structure, the failing test and the open question Q41.'),
      ],
      'route-3': [
        entry(3, 'user', '', '<img src=x onerror="window.__xss=1"> why is scheduler_resume_test flaky?'),
        entry(3, 'output', '<b>bash</b>', '<script>window.__xss=1</script> 6 of the last 40 runs failed'),
      ],
    },
    items: [
      item('p-tide', 'tidepool', 'kestrel', 'Q41', 'q', 'pending', 's-csv', 34, 'Duplicate SKUs in an import file: reject the file or keep one row?', {
        context: 'The sample file has 12,480 rows. 37 SKUs appear more than once.\n\nI am paused on the validation step.',
        options: ['Reject the whole file and list every duplicate in the error report', 'Keep the last row of each SKU and add one warning per duplicate', 'Keep the first row (current behaviour) and log the duplicates'],
        recommended: [0], recommendation: 'Option 1. Picking a row silently changes prices without anyone seeing it.' }),
      item('p-tide', 'tidepool', 'kestrel', 'OA12', 'oa', 'pending', 's-csv', 19, 'Apply migration 0042 (unique SKU index) on staging', {
        instructions: 'My role on staging is read-only.\n\n1. Merge the branch sku-unique-index.\n2. Run: make migrate ENV=staging', context: 'This blocks only the end-to-end test.' }),
      item('p-tide', 'tidepool', 'kestrel', 'A19', 'a', 'unread', 's-rel', 9, 'Did the pagination change in 2.8 alter any public endpoint?', { answer: 'Yes, two.\n\n• GET /v1/orders no longer returns total_pages.\n• GET /v1/products/search: default page size went from 50 to 25.', context: 'I have grouped the merged changes by area.' }),
      item('p-tide', 'tidepool', 'kestrel', 'Q39', 'q', 'blocked', 's-closed', 3000, 'Keep accepting legacy session cookies after the key rotation?', { blocker: 'Waiting for the security review on Thursday.', options: ['Accept old cookies for 14 days, then reject', 'Reject them at once'], recommended: [0], recommendation: 'Option 1.' }),
      item('p-lantern', 'lanternfish', 'kestrel', 'Q7', 'q', 'pending', 's-flaky', 3, '<img src=x onerror="window.__xss=1"> Quarantine scheduler_resume_test?', { context: '<script>window.__xss=1</script> It failed in 6 of the last 40 runs.', options: ['Quarantine it now <b>bold</b>', 'Keep 2 retries'], recommended: [0], recommendation: 'Option 1.' }),
      item('p-tide', 'tidepool', 'kestrel', 'Q38', 'q', 'answered', 's-closed', 180, 'Which branch should the importer work target?', { options: ['release/2.8', 'trunk'], recommended: [0], answer: 'release/2.8' }),
    ],
  };
}

const user: User = { id: 'u-1', actor: 'a-1', displayName: 'Mira', login: 'mira' };
const environment: Environment = {
  now: () => T0,
  zone: () => 60,
  origin: 'https://reins.example.test',
  phone: () => window.matchMedia('(max-width: 720px)').matches,
  copy: async (text) => { copied.push(text); },
  reload: () => {},
  permission: () => desk.permission,
  askPermission: () => { desk.asked++; return new Promise((resolve) => { desk.answer = resolve; }); },
  notify: (note, clicked) => {
    if (desk.refuses) { desk.permission = 'unavailable'; return null; }
    // As a browser: one with the tag of another takes its place.
    for (const other of desk.shown) if (other.tag === note.tag) other.open = false;
    const shown = { ...note, open: true, clicked };
    desk.shown.push(shown);
    return { close: () => { shown.open = false; } };
  },
  inFront: () => desk.front,
  toFront: () => { desk.front = true; desk.raised++; },
  notifying: () => desk.chosen,
  setNotifying: (on) => { desk.chosen = on; },
};
/** What the page put on the clipboard, in order. */
const copied: string[] = [];
interface DummyNote extends Note { open: boolean; readonly clicked: () => void }
/** The browser's side of notifications, by hand. A test sets what the browser permits, whether the page is in
 * front and whether a notification can be made at all; it answers the browser's prompt and clicks what is shown.
 * `shown` is every notification the page made, in order, `open` until it is closed or replaced; `asked` and
 * `raised` count the prompts and the times the page brought itself to the front; `chosen` is what the browser
 * keeps of the person's choice. */
const desk = {
  permission: 'default' as Permission, front: true, chosen: false, refuses: false, asked: 0, raised: 0,
  shown: [] as DummyNote[],
  answer: null as ((permission: Permission) => void) | null,
  /** The person answers the browser's prompt, or leaves it (`default`). */
  decide(permission: Permission): void { const answer = desk.answer; if (answer === null) throw new Error('no prompt is open'); desk.answer = null; desk.permission = permission; answer(permission); },
  /** The person clicks the open notification of a tag. */
  click(tag: string): void { const note = desk.shown.find((shown) => shown.open && shown.tag === tag); if (note === undefined) throw new Error(`no open notification ${tag}`); note.clicked(); },
};
declare global { interface Window { fixture: { live: DummyLive; app: App; world: World; copied: string[]; desk: typeof desk; remount(): void; lists: { loading: boolean }; made: string } } }
const root = document.getElementById('root');
if (root === null) throw new Error('fixture.html has no #root');
const state = world();
// With `?late` in its address the fixture begins as a page does that was just opened: not connected yet, and once
// it is (`world.connection`), with its lists still being read until a scenario says they are (`lists.loading`).
const lists = { loading: new URLSearchParams(window.location.search).has('late') };
if (lists.loading) state.connection = 'connecting';
let live: DummyLive | null = null;
/** A live client over the world whose lists are still being read while a scenario says so (`lists.loading`). */
const connect = (assign: (made: DummyLive) => void) => (who: typeof user, receive: (snapshot: Snapshot) => void): DummyLive => {
  const made = new DummyLive(state, who, (snapshot) => receive({ ...snapshot, loading: lists.loading && snapshot.connection === 'live' }));
  assign(made);
  return made;
};
const app = new App(root, user, connect((made) => { live = made; }), environment);
// `made`: the fragment of the address when the page was made, before anything arrived.
window.fixture = { live: live!, app, world: state, copied, desk, lists, made: window.location.hash,
  /** The page is torn down and mounted again in the same browser, over the same world. */
  remount: () => { window.fixture.app.dispose(); window.fixture.app = new App(root, user, connect((made) => { window.fixture.live = made; }), environment); } };
document.body.classList.add('r-shell');
