// Browser fixture for the view's tests: the production App over DummyLive and an invented world. Served only by
// tests/browser.mjs; not part of the build.
import { App, type Environment } from '../src/app.js';
import type { Detail, Session, User } from '../src/live.js';
import { DummyLive, type World } from './dummy-live.js';

const T0 = Date.UTC(2026, 0, 15, 14, 0, 0);
const MIN = 60_000;
const session = (key: string, name: string, project: string, projectName: string, host: string, id: string, busy: boolean, inbox: boolean, prompts: boolean): Session =>
  ({ key, id, host, name, project, projectName, busy, busySince: busy ? T0 - 4 * MIN : null, inbox, prompts });
const item = (project: string, projectName: string, host: string, id: string, kind: Detail['kind'], status: Detail['status'], sessionId: string, minutes: number, title: string, rest: Partial<Detail>): Detail =>
  ({ key: `${project}/${id}`, project, projectName, host, id, kind, status, session: sessionId, rev: 2, title, created: T0 - minutes * MIN, updated: T0 - minutes * MIN,
    context: '', options: [], recommended: [], recommendation: '', instructions: '', answer: null, blocker: null, activity: [{ kind: 'created', text: '', at: T0 - minutes * MIN }], ...rest });

export function world(): World {
  return {
    connection: 'live',
    network: { state: 'off', url: '', failure: null, detail: null },
    sessions: [
      session('route-1', 'csv-import', 'p-tide', 'tidepool', 'kestrel', 's-csv', true, true, true),
      session('route-2', 'release-notes', 'p-tide', 'tidepool', 'kestrel', 's-rel', false, true, true),
      session('route-3', 'flaky-tests', 'p-lantern', 'lanternfish', 'kestrel', 's-flaky', true, true, false),
      session('route-4', '', 'p-sand', 'sandbox', 'wren', 's-scratch', false, false, true),
    ],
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
  origin: 'https://reins.example.test',
  phone: () => window.matchMedia('(max-width: 720px)').matches,
  copy: async () => {},
  reload: () => {},
};
declare global { interface Window { fixture: { live: DummyLive; app: App; world: World } } }
const root = document.getElementById('main');
if (root === null) throw new Error('fixture.html has no #main');
const state = world();
let live: DummyLive | null = null;
const app = new App(root, user, (who, receive) => (live = new DummyLive(state, who, receive)), environment);
window.fixture = { live: live!, app, world: state };
document.body.classList.add('r-shell');
