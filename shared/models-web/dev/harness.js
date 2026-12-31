// Controlled-route harness of the Models view: builds a host-like page, installs the fakes as window.fetch and then
// loads the production /account.js and /models.js, in that order, as a host does.
//   /?scenario=<name>&theme=light|dark&steps=0
// A routed host (Haystack, Manure, Blabber) has its main, the account outlet and the routed models outlet side by side
// and a user menu with the entry "Models"; Chronicle has an Activity-like page with the embedded outlet and a stand-in
// for its live table. Sets <html data-harness-ready> once the scenario's state is on screen. Scaffolding only.
import { baseFixture, createFakeAccountServer } from '/account-dev/fake-server.js';
import { createFakeModelsServer } from './fake-server.js';
import { SCENARIOS } from './scenarios.js';

const APPS = { chronicle: ['Chronicle', ['Archive', 'Search', 'Activity', 'Access', 'MCP']], haystack: ['Haystack', ['Browse', 'Search', 'Inbox', 'Upstream', 'Skill drafts', 'Archive']], manure: ['Manure', ['Artifacts', 'Search', 'Upload', 'CLI']], blabber: ['Blabber', ['Rooms', 'Search']] };
const ACTIVITY_TABS = ['Overview', 'Collectors', 'Jobs', 'Models', 'Maintenance'];
const MAX_FRAMES = 600;
const FILLER_ROWS = 40;
const MODELS_API = '/api/models/v1';

const params = new URLSearchParams(window.location.search);
const scenarioName = params.get('scenario') ?? 'chronicle-models';
const scenario = SCENARIOS.get(scenarioName);
if (scenario === undefined) throw new Error(`Unknown harness scenario: ${scenarioName}`);
const app = scenario.app, embedded = app === 'chronicle';
const theme = params.get('theme') ?? 'light';
document.documentElement.dataset.app = app;
document.documentElement.dataset.theme = theme;
document.documentElement.dataset.themeChoice = theme;

function element(tag, attributes, ...children) {
  const node = document.createElement(tag);
  for (const [key, value] of Object.entries(attributes)) node.setAttribute(key, value);
  node.append(...children);
  return node;
}

// The answers the scenario names, read with the page's own fetch before the fakes take its place.
async function json(path) {
  const response = await window.fetch(path);
  if (!response.ok) throw new Error(`The harness could not read ${path}: ${response.status}`);
  return response.json();
}
const names = [scenario.summary, ...Object.values(scenario.history)];
const examples = names.some(item => Object.hasOwn(item, 'example')) ? await json('/examples.json') : null;
const mocks = new Map();
for (const item of names) if (Object.hasOwn(item, 'mock') && !mocks.has(item.mock)) mocks.set(item.mock, await json(`/dev/mock/${item.mock}.json`));
function behaviour(item, pick) {
  if (Object.hasOwn(item, 'mock')) return { answer: pick(mocks.get(item.mock)) };
  if (Object.hasOwn(item, 'example')) {
    if (!Object.hasOwn(examples, item.example)) throw new Error(`No example answer is named ${item.example}`);
    const answer = examples[item.example];
    return { answer: item.version === undefined ? answer : { ...answer, version: item.version } };
  }
  return item;
}
const behaviours = { summary: behaviour(scenario.summary, page => page.summary) };
for (const [range, item] of Object.entries(scenario.history)) behaviours[`history/${range}`] = behaviour(item, page => page.history[range]);
for (const resource of scenario.held) if (!Object.hasOwn(behaviours, resource)) behaviours[resource] = { status: 503 };

const report = call => { if (typeof window.__modelsCall === 'function') window.__modelsCall(call); };
const models = createFakeModelsServer(behaviours, report);
for (const resource of scenario.held) models.hold(resource);
const accountFixture = baseFixture(app);
const account = createFakeAccountServer(accountFixture, () => {});
window.__modelsFake = models;
window.__accountFake = account;
const ofModels = input => { const path = new URL(String(input), window.location.origin).pathname; return path === MODELS_API || path.startsWith(`${MODELS_API}/`); };
window.fetch = (input, options) => (ofModels(input) ? models.fetch(input, options) : account.fetch(input, options));

function userMenu() {
  const item = (label, attributes) => element('button', { type: 'button', class: 'menu-item', role: 'menuitem', ...attributes }, label);
  const menu = element('div', { class: 'menu', role: 'menu', 'aria-label': 'Account' },
    element('div', { class: 'menu-label' }, 'Signed in as alice'),
    item('Account settings', { 'data-account-settings': '' }), item('Access tokens', { 'data-account-settings': 'tokens' }),
    element('div', { class: 'menu-sep', role: 'separator' }),
    element('a', { class: 'menu-item', role: 'menuitem', href: '#models' }, 'Models'),
    element('div', { class: 'menu-sep', role: 'separator' }),
    item('Sign out', { 'data-account-logout': '' }));
  menu.hidden = !scenario.menu;
  const button = element('button', { type: 'button', class: 'user-button', 'aria-haspopup': 'menu', 'aria-expanded': String(scenario.menu) }, element('span', { class: 'avatar', 'aria-hidden': 'true' }, 'a'), 'alice');
  const toggle = open => { menu.hidden = !open; button.setAttribute('aria-expanded', String(open)); };
  button.addEventListener('click', () => toggle(menu.hidden));
  menu.addEventListener('click', event => { if (event.target.closest('.menu-item') !== null) toggle(false); });
  return element('div', { class: 'anchor' }, button, menu);
}
function masthead() {
  const [name, nav] = APPS[app];
  return element('header', { class: 'masthead' },
    element('a', { class: 'brand', href: '#/' }, element('span', { class: 'brand-mark', 'aria-hidden': 'true' }, name.charAt(0)), name.toLowerCase()),
    element('nav', { class: 'nav', 'aria-label': 'Main navigation' }, ...nav.map(label => element('a', { href: `#/${label.toLowerCase().replace(/\s+/g, '-')}` }, label))),
    element('div', { class: 'masthead-end' }, userMenu()));
}
const accountOutlet = () => element('div', { 'data-account-outlet': '', 'data-account-user-id': accountFixture.user.id, hidden: '' });
const filler = () => element('div', { class: 'host-filler' }, ...Array.from({ length: FILLER_ROWS }, () => element('div', {})));

const shell = element('div', { class: 'app-shell' }, masthead());
if (embedded) {
  // Chronicle: the outlet stands in the Activity section; what the host keeps (its live table) follows it. The account
  // page covers the view, which the host hides itself on `account:route` (chronicle/web/src/App.tsx).
  const route = element('div', { class: 'app-route', 'data-view': 'activity' },
    element('main', { class: 'activity-view has-subnav', 'aria-label': 'Activity', 'data-section': 'models' },
      element('div', { class: 'subnav activity-subnav' }, element('nav', { class: 'tabs', 'aria-label': 'Activity sections' }, ...ACTIVITY_TABS.map(label => element('a', label === 'Models' ? { class: 'tab', 'aria-current': 'page', href: '#/activity/models' } : { class: 'tab' }, label)))),
      element('section', { class: 'page page-narrow', 'aria-label': 'Models', 'data-view': 'activity-models' }, element('div', { class: 'stack-lg' },
        element('div', { 'data-models-outlet': 'embedded', class: 'stack-lg' }),
        element('div', { class: 'page-head models-now-head', 'data-host-now': '' }, element('div', {}, element('h2', { class: 'section-title' }, 'Right now'), element('p', { class: 'page-sub' }, 'The host keeps its live table here.'))),
        element('section', { class: 'card' }, element('div', { class: 'card-body' }, filler()))))));
  const appView = element('div', { class: 'app-view', 'data-host-view': '' }, route);
  document.addEventListener('account:route', event => { appView.hidden = event.detail.section !== null; });
  shell.append(element('div', { class: 'app-views' }, appView, accountOutlet()));
} else {
  shell.append(
    element('main', { id: 'main', class: 'page', 'data-host-main': '' }, element('h1', { class: 'page-title' }, 'Host view'), element('p', { class: 'muted' }, 'The dashboard renders its own views here.'), filler()),
    ...(scenario.outlet ? [accountOutlet(), element('div', { 'data-models-outlet': 'routed', hidden: '' })] : []));
  if (window.location.hash === '') window.history.replaceState(null, '', '#models');
}
document.body.append(shell);

// Tiny DOM driver for scenario steps: waits a bounded number of animation frames, never a fixed time.
async function until(find, what) {
  for (let frame = 0; frame < MAX_FRAMES; frame++) {
    const found = find();
    if (found !== null && found !== undefined) return found;
    await new Promise(resolve => window.requestAnimationFrame(resolve));
  }
  throw new Error(`Harness step timed out waiting for ${what}`);
}
const driver = {
  models, account,
  wait: selector => until(() => document.querySelector(selector), selector),
  async choose(control, label) {
    const button = await until(() => [...document.querySelectorAll(`[role="group"][aria-label="${control}"] button`)].find(node => node.textContent === label && !node.disabled), `${control}: ${label}`);
    button.click();
    await until(() => [...document.querySelectorAll(`[role="group"][aria-label="${control}"] button[aria-pressed="true"]`)].find(node => node.textContent === label), `${control}: ${label} pressed`);
  },
  async openData(chart) {
    const summary = await until(() => document.querySelector(`[data-chart-data="${chart}"] > summary`), `the Data of ${chart}`);
    summary.click();
  }
};

await import('/account.js');
await import('/models.js');
if (params.get('steps') !== '0') {
  await scenario.steps(driver);
  await driver.wait(scenario.ready);
}
document.documentElement.dataset.harnessReady = 'true';
