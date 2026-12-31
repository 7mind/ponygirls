// Behavioural checks of the shared Models view on its harness (dev/index.html): real Chromium, DOM, focus, layout and
// clipboard; /api/models/v1 is the in-page fake of dev/fake-server.js, the page's policy is Manure's (dev/serve.mjs).
// Time is the page's clock, which a case holds and moves (page.clock): no case waits for an interval to pass.
// Run: nix develop .#chronicle --command node shared/models-web/tests/browser.mjs
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { EXAMPLES_FILE, startDevServer } from '../dev/serve.mjs';
import { MOCK_PAGES, SCENARIOS } from '../dev/scenarios.js';
import { FAKE_ENROLLMENT_CODE } from '../../account-web/dev/fake-server.js';
import { extractView, measureDistances } from '../dev/mock/extract.js';
import { differencesFromMockups, distanceDifferences } from '../dev/mock/compare.mjs';
import { auditView } from './audit.js';
import { modelsViewFlow } from './e2e/view.mjs';
import { HISTORY_REFRESH_MS, MODELS_REQUEST_TIMEOUT_MS, SUMMARY_REFRESH_MS, formatRate } from '../models-client.js';
import { LAYOUT_SCALES, launchWithScrollbars, layoutContext, resizeWindow, assertQuiescentAroundThreshold } from '../../ui-web/tests/layout-quiescence.mjs';

const require = createRequire(new URL('../../../chronicle/web/package.json', import.meta.url));
const { chromium } = require('playwright-core');
if (!process.env.PLAYWRIGHT_BROWSERS_PATH) throw new Error('Use the pinned Chromium environment (nix develop .#chronicle); no browser downloads.');

const STEP_TIMEOUT_MS = 5000;
const WIDE = { width: 1440, height: 900 }, MIDDLE = { width: 1024, height: 700 }, PHONE = { width: 390, height: 844 };
// The mockups' "now"; the view itself reads no wall clock (an age is counted against an answer's `at`).
const START = new Date('2026-12-05T14:00:00Z');
const MINUTE_MS = 60_000, HOUR_MS = 60 * MINUTE_MS;
// Longer than the longest interval at which the view reads anything.
const PAST_EVERY_INTERVAL_MS = 2 * HOUR_MS;
const TOAST_MS = 3500;
const HOLD_PREFIX = 'A request on this page is still running';
const OUTLET = '[data-models-outlet]';
const PERFORMANCE = '[aria-labelledby="models-performance"]';
const UNAUTHORIZED = 'Your session is no longer authorized. Sign in again.';
const VERSION_2 = 'This page does not know version 2 of the server’s answer. Reload the page.';
// The line under Chronicle's figures while its third figure is above 0. It names the model at two places, by the words
// of the first figure: "this model", and during a hold "the model the index was built with".
const wordsOnlyLine = model => `Found by words only: these conversations' published pieces are not embedded with ${model}, and the refusal after a model change does not wait for them, `
  + `for example because their indexing failed, or because they changed or were retried and are queued or running again. Search here does not find them by meaning until they are published with ${model}. For your own failed jobs, see Activity.`;
const WORDS_ONLY_LINE = wordsOnlyLine('this model');

const examples = JSON.parse(readFileSync(EXAMPLES_FILE, 'utf8'));
const mock = name => JSON.parse(readFileSync(new URL(`../dev/mock/${name}.json`, import.meta.url), 'utf8'));
const expectedOf = name => JSON.parse(readFileSync(new URL(`../dev/mock/${name}.expected.json`, import.meta.url), 'utf8'));
const server = await startDevServer({ port: 0 });
const browser = await chromium.launch({ headless: true });
let cases = 0;

// Runs before every document: what the page reports of itself while a case runs.
function record() {
  window.__violations = []; window.__routes = []; window.__invalidations = 0;
  document.addEventListener('securitypolicyviolation', event => window.__violations.push(`${event.violatedDirective}: ${event.blockedURI}`));
  document.addEventListener('models:route', event => window.__routes.push(event.detail.open));
  document.addEventListener('account:invalidate', () => { window.__invalidations++; });
  // What resize observers report can be held back by a case, as a browser holds it until its next rendering: while
  // `__heldResizes` is a list, a report waits in it.
  const Native = window.ResizeObserver;
  window.__heldResizes = null;
  window.ResizeObserver = class extends Native {
    constructor(callback) { super((entries, observer) => { if (window.__heldResizes === null) callback(entries, observer); else window.__heldResizes.push(() => callback(entries, observer)); }); }
  };
}
// One request a resource: no request was made while another of the same resource was in flight.
async function assertOneRequestAResource(page, what) {
  const beside = await page.evaluate(() => (window.__modelsFake === undefined ? [] : window.__modelsFake.calls.filter(call => call.beside !== 0).map(call => call.resource)));
  assert.deepEqual(beside, [], `${what}: a request beside another of the same resource`);
}
// No inline style reaches the page: no attribute, no element, and nothing the page's policy had to refuse.
async function assertNoInlineStyle(page, what) {
  const found = await page.evaluate(() => ({ violations: window.__violations, attributes: document.querySelectorAll('[style]').length, elements: document.querySelectorAll('style').length }));
  assert.deepEqual(found, { violations: [], attributes: 0, elements: 0 }, `${what}: no inline style`);
}
// Every case gets a fresh context. `calls` (the requests of the plane, reported when they are made) survives a reload.
async function run(name, body) {
  const context = await browser.newContext({ viewport: WIDE, deviceScaleFactor: 1, permissions: ['clipboard-read', 'clipboard-write'] });
  await context.addInitScript(record);
  const page = await context.newPage(), calls = [], errors = [];
  page.setDefaultTimeout(STEP_TIMEOUT_MS);
  page.on('pageerror', error => errors.push(error.message));
  page.on('console', message => { if (message.type() === 'error') errors.push(`console: ${message.text()}`); });
  page.on('dialog', native => { errors.push(`native ${native.type()} dialog: ${native.message()}`); void native.dismiss(); });
  await page.exposeFunction('__modelsCall', call => { calls.push(call.resource); });
  // `steps: false` leaves the view as it opens (the default range, nothing driven); `hash` is the fragment to load with.
  const open = async (scenario, { steps, hash }) => {
    if (!SCENARIOS.has(scenario)) throw new Error(`No such scenario: ${scenario}`);
    await page.goto(`${server.origin}/?scenario=${scenario}${steps ? '' : '&steps=0'}${hash}`);
    await page.waitForFunction(() => document.documentElement.dataset.harnessReady === 'true');
  };
  try { await body({ page, open, calls, errors }); assert.deepEqual(errors, []); await assertNoInlineStyle(page, name); await assertOneRequestAResource(page, name); cases++; console.log(`PASS models view: ${name}`); }
  finally { await context.close(); }
}
const AS_DRAWN = { steps: true, hash: '' }, AS_OPENED = { steps: false, hash: '' };
// A routed dashboard (Haystack) whose server has an embedding model and answers every resource.
const ROUTED = 'state-unverified', ROUTED_MODEL = examples['summary/unverified'].embedding.manifest.details.name;
const view = page => page.locator(OUTLET);
const button = (scope, name) => scope.getByRole('button', { name, exact: true });
const group = (page, name) => view(page).getByRole('group', { name, exact: true });
const pressed = (page, name) => group(page, name).locator('button[aria-pressed="true"]').allTextContents();
const notice = (page, kind) => view(page).locator(`[data-notice="${kind}"]`);
const texts = locator => locator.allTextContents();
const tiles = page => view(page).locator('.models-tiles > .tile').evaluateAll(nodes => nodes.map(node => [node.querySelector('.tile-label').textContent, node.querySelector('.tile-value').textContent, node.querySelector('.tile-note').textContent]));
const fact = (page, role, term) => view(page).locator(`[data-role="${role}"] dt`).getByText(term, { exact: true }).locator('xpath=following-sibling::dd[1]');
const hasFact = async (page, role, term) => (await view(page).locator(`[data-role="${role}"] dt`).getByText(term, { exact: true }).count()) === 1;
const parts = page => texts(view(page).locator('h2'));
// Of the index card: its blocks in the page's order, by their classes, and each figure's class with its text.
const indexBlocks = page => view(page).locator('.models-index > .card-body > *').evaluateAll(nodes => nodes.map(node => node.getAttribute('class')));
const indexFigures = page => view(page).locator('.index-figures > span').evaluateAll(nodes => nodes.map(node => [node.getAttribute('class'), node.textContent]));
// Of each figure of the index, the colour that its dot is drawn with: the computed background colour of the `::before`
// of the element that carries the status classes (shared/ui-web/components.css, `.status::before`), beside what the
// tokens `--warn-fg` and `--neutral-fg` compute to as a background colour at that element. A token is read from a probe
// that is in the page for the reading alone, its property set through the CSSOM: no colour is written into a case,
// whichever theme the page has, and a class name is not taken for a colour.
const indexDots = page => view(page).locator('.index-figures > span').evaluateAll(figures => figures.map(figure => {
  const computed = token => { const probe = document.createElement('span'); probe.style.backgroundColor = `var(${token})`; figure.append(probe); const colour = getComputedStyle(probe).backgroundColor; probe.remove(); return colour; };
  return { dot: getComputedStyle(figure, '::before').backgroundColor, warn: computed('--warn-fg'), neutral: computed('--neutral-fg') };
}));
// What the fake has been asked, with what became of each request.
const asked = page => page.evaluate(() => window.__modelsFake.calls.map(call => ({ resource: call.resource, aborted: call.aborted, answered: call.answered })));
const made = async (page, resource) => (await asked(page)).filter(call => call.resource === resource).length;
const inFlight = async page => (await asked(page)).filter(call => !call.answered && !call.aborted).map(call => call.resource);
const answer = (page, resource, behaviour) => page.evaluate(([name, value]) => { window.__modelsFake.behaviours[name] = value; }, [resource, behaviour]);
const hold = (page, resource) => page.evaluate(name => { window.__modelsFake.hold(name); }, resource);
// The charts are drawn for the width they have: a unit of a chart is a pixel.
const drawn = page => page.waitForFunction(() => { const charts = [...document.querySelectorAll('svg.chart')]; return charts.length === 4 && charts.every(chart => chart.viewBox.baseVal.width > 0 && Math.abs(chart.viewBox.baseVal.width - chart.getBoundingClientRect().width) < 0.01); });
const audit = page => page.evaluate(auditView);
// With every "Data" open the whole audit is made of the two pages whose tables have the most columns (failures of
// every kind: nine; the annotation model's throughput: five); of every other scenario, the measure of its tables.
const ALL_COLUMNS = 'state-largest', FIVE_COLUMNS = 'chronicle-models-annotation';
// Opens or closes the table "Data" of every chart of the view, and waits until the tables are there or gone.
const setData = async (page, open) => {
  await page.evaluate(([selector, value]) => { for (const details of document.querySelectorAll(`${selector} details.chart-data`)) details.open = value; }, [OUTLET, open]);
  await page.waitForFunction(([selector, value]) => [...document.querySelectorAll(`${selector} details.chart-data`)].every(details => (details.querySelector('table') !== null) === value), [OUTLET, open]);
};

// ---- The page's clock ----------------------------------------------------------------------------------------------
// A routed scenario with the clock held before the view opens: the first read of each resource is made at a known time
// and, since the clock stands while the page works, is over at that time too.
async function openHeld(page, open, scenario) {
  await page.clock.install({ time: START });
  await open(scenario, { steps: false, hash: '#/' });
  await page.clock.pauseAt(new Date(START.getTime() + MINUTE_MS));
  await watchRenders(page);
  await page.evaluate(() => { window.location.hash = '#models'; });
}
// Counts what the view changes in its outlet. A read is over for the view when it has shown the read's outcome; the
// next read is timed from then, in the same turn of the page.
const watchRenders = page => page.evaluate(selector => {
  window.__renders = 0;
  new MutationObserver(records => { window.__renders += records.length; }).observe(document.querySelector(selector), { subtree: true, childList: true, characterData: true });
}, OUTLET);
// One interval of a resource that is the only one read meanwhile: nothing is asked before the interval has passed, one
// read is made when it has, and the case goes on once the view has shown its outcome.
async function oneInterval(page, resource, intervalMs) {
  const before = await made(page, resource);
  await page.clock.runFor(intervalMs - 1);
  assert.equal(await made(page, resource), before, `${resource}: nothing is asked before its interval has passed`);
  const renders = await page.evaluate(() => window.__renders);
  await page.clock.runFor(1);
  assert.equal(await made(page, resource), before + 1, `${resource}: one read when it has`);
  await page.waitForFunction(count => window.__renders > count, renders);
}
// Makes the page hidden or visible as a browser does for a tab in the background: the state and its event.
const setVisibility = (page, state) => page.evaluate(value => {
  Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => value });
  document.dispatchEvent(new Event('visibilitychange'));
}, state);

try {
  // ---- The mockups' pages -------------------------------------------------------------------------------------------
  // What the mockups' audit measured of each page (dev/mock/export.mjs names the pages; README, "The comparison").
  // A tile is 101 px high with notes of one line and 118 px where a note has two. The mockups' tiles are 118 px (the
  // last note has the number in flight); the module's are too, where the note of Texts or Tokens names its divisor
  // ("per completed call on average", export.mjs) and so has two lines. A range without calls has short notes.
  // A fact is one line (28 px) but for the two prompts, which are two by design, and for the hold's "Identity", whose
  // text in version 1 ("another model since <time>", export.mjs, "hold-identity") is longer than the mockups' and wraps.
  const FACT_ROW_PX = 28, TWO_LINES_PX = 45, PROMPTS_PX = 51, LEGEND_PX = 20, TILE_PX = 118, SHORT_TILE_PX = 101, TALL_TILE_PX = 136, CARD = '568×331';
  const LAYOUT = {
    'chronicle-models': { cards: [568, 568], tiles: [TILE_PX], charts: [CARD, CARD, CARD, CARD], twoLines: [] },
    'chronicle-models-change': { cards: [568, 568], tiles: [TILE_PX], charts: [CARD, CARD, CARD, CARD], twoLines: [] },
    'haystack-models': { cards: [1152], tiles: [TILE_PX], charts: [CARD, CARD, CARD, CARD], twoLines: [] },
    'haystack-models-held': { cards: [1152], tiles: [SHORT_TILE_PX], charts: [CARD, CARD, CARD, CARD], twoLines: ['Identity'] },
    // The first chart's "Data" is open: its card is as high as its rows, and the mockups draw fewer of them.
    'manure-models': { cards: [1152], tiles: [TILE_PX], charts: [null, CARD, CARD, CARD], twoLines: [] },
    'blabber-models-empty': { cards: [1152], tiles: [], charts: [], twoLines: [] },
    // The note of the tile "Tokens" has three lines where the mockups' has two: it names its divisor ("input and output ·
    // 8,945 per completed call on average"), so this row of tiles is a line higher than drawn.
    'chronicle-models-annotation': { cards: [568, 568], tiles: [TALL_TILE_PX], charts: [CARD, CARD, CARD, CARD], twoLines: [] }
  };
  for (const name of MOCK_PAGES) {
    await run(`the mockups' page ${name}: its texts, kinds and geometry, and the layout the mockups' audit measured`, async ({ page, open }) => {
      await open(name, AS_DRAWN);
      if (LAYOUT[name].charts.length > 0) await drawn(page);
      await page.evaluate(() => document.fonts.ready);
      const expected = expectedOf(name);
      assert.deepEqual(expected.viewport, WIDE);
      assert.deepEqual(differencesFromMockups(expected, await page.evaluate(extractView)), []);
      // Each block of the view is as far under the one before it as the mockups draw it.
      assert.ok(expected.distances.length > 0, 'the mockups\' distances were read');
      assert.deepEqual(distanceDifferences(expected, await page.evaluate(measureDistances)), []);
      const { findings, facts } = await audit(page);
      assert.deepEqual(findings, []);
      assert.deepEqual(facts.modelCardWidths, LAYOUT[name].cards);
      assert.deepEqual(facts.tileHeights, LAYOUT[name].tiles);
      assert.deepEqual(facts.chartCards.map((card, index) => (LAYOUT[name].charts[index] === null ? null : card)), LAYOUT[name].charts);
      if (LAYOUT[name].charts.length === 0) return;
      assert.deepEqual([facts.chartScale, facts.legendHeights, facts.tileTops, facts.chartLefts], [['1.000'], [LEGEND_PX], 1, 2], 'a unit of a chart is a pixel; one line of legend; six tiles in a row; charts in two columns');
      assert.deepEqual(facts.factRows, facts.factRows.map(row => { const term = row.split(':')[0]; return `${term}:${term === 'Prompts' ? PROMPTS_PX : LAYOUT[name].twoLines.includes(term) ? TWO_LINES_PX : FACT_ROW_PX}`; }), 'no other fact wraps');
      assert.deepEqual([facts.controlHeights, facts.copyHeights], [[32], [28]]);
    });
  }

  // ---- Every state of the answers (README, "States") ---------------------------------------------------------------
  await run('no embedding service: one card says so; no index, no performance, and the history is never asked', async ({ page, open }) => {
    await open('state-no-embedding', AS_DRAWN);
    const card = view(page).locator('article.model-card');
    assert.deepEqual([await card.count(), await card.getAttribute('data-state'), await texts(card.locator('.chip')), await texts(card.locator('.model-name'))], [1, 'not-configured', ['Not configured'], ['Not configured: word search only']]);
    assert.match(await card.locator('.model-none').textContent(), /^This server has no embedding service in its configuration\. Search finds records by their words;/);
    assert.deepEqual(await parts(page), ['In use']);
    assert.deepEqual((await asked(page)).map(call => call.resource), ['summary']);
  });
  await run('an annotation model without an embedding service: its card beside "Not configured"; no index, no performance, no control, and the history is never asked', async ({ page, open }) => {
    await open('state-no-embedding-annotation', AS_DRAWN);
    const summary = examples['summary/no-embedding-annotation'];
    assert.deepEqual([summary.embedding, summary.index], [null, null], 'the example');
    const cards = await view(page).locator('article.model-card').evaluateAll(nodes => nodes.map(node => [node.dataset.role, node.dataset.state, node.querySelector('.chip').textContent, node.querySelector('.model-name').textContent]));
    assert.deepEqual(cards, [['embedding', 'not-configured', 'Not configured', 'Not configured: word search only'], ['annotation', 'in-use', 'In use', summary.annotation.model.slice(summary.annotation.model.lastIndexOf('/') + 1)]]);
    assert.deepEqual([await fact(page, 'annotation', 'Revision').textContent(), await fact(page, 'annotation', 'Request policy').textContent(), await texts(fact(page, 'annotation', 'Identity').locator('.chip'))], [summary.annotation.revision, summary.annotation.policy, ['Declared in configuration']]);
    assert.deepEqual([await parts(page), await view(page).locator('[role="group"]').count(), (await asked(page)).map(call => call.resource)], [['In use'], 0, ['summary']]);
  });
  await run('no adoption on record: the model in use without "In use since" and without a notice; no earlier model', async ({ page, open }) => {
    await open('state-adopted-none', AS_DRAWN);
    const summary = examples['summary/adopted-none'];
    assert.deepEqual([summary.embedding.adopted, summary.embedding.earlier], [null, []], 'the example');
    const card = view(page).locator('[data-role="embedding"]');
    assert.deepEqual([await card.getAttribute('data-state'), await texts(card.locator('.card-head .chip')), await texts(card.locator('.model-name'))], ['in-use', ['In use'], [summary.embedding.manifest.details.name]]);
    assert.deepEqual([await hasFact(page, 'embedding', 'In use since'), await hasFact(page, 'embedding', 'Manifest'), await view(page).locator('.notice').count()], [false, true, 0]);
    assert.deepEqual(await texts(view(page).locator('.earlier-none')), ['No earlier model: this index has been built with one model since the first was recorded.']);
    assert.deepEqual([await parts(page), await view(page).locator('.models-tiles > .tile').count()], [['In use', 'Index', 'Performance'], 6]);
  });
  await run('a declared identity: the model\'s id names it, no runtime, the outline chip', async ({ page, open }) => {
    await open('state-declared', AS_DRAWN);
    const model = examples['summary/declared'].embedding.manifest.model;
    assert.deepEqual([await view(page).locator('[data-role="embedding"]').getAttribute('data-state'), await texts(view(page).locator('[data-role="embedding"] .model-name')), await texts(view(page).locator('[data-role="embedding"] .model-id'))], ['in-use', [model.slice(model.lastIndexOf('/') + 1)], [model]]);
    assert.equal(await fact(page, 'embedding', 'Runtime').textContent(), 'Not stated: a declared identity has no runtime details');
    assert.deepEqual([await texts(fact(page, 'embedding', 'Identity').locator('.chip')), await fact(page, 'embedding', 'Identity').locator('.chip-outline').count()], [['Declared in configuration'], 1]);
    assert.doesNotMatch(await fact(page, 'embedding', 'Vector').textContent(), / of /);
    assert.deepEqual(await parts(page), ['In use', 'Index', 'Performance']);
  });
  await run('reported and verified: the service\'s name for the model, when it was checked; an annotation model beside it adds the control "Model"', async ({ page, open }) => {
    await open('state-verified', AS_DRAWN);
    const summary = examples['summary/verified'];
    assert.deepEqual(await texts(view(page).locator('[data-role="embedding"] .model-name')), [summary.embedding.manifest.details.name]);
    assert.deepEqual(await texts(fact(page, 'embedding', 'Identity').locator('.chip-info')), ['Reported by the service']);
    assert.match(await fact(page, 'embedding', 'Identity').textContent(), /checked \d+ (s|min) ago$/);
    assert.notEqual(summary.annotation, undefined, 'the example has an annotation model');
    assert.deepEqual(await texts(view(page).locator('[data-role="annotation"] .model-id')), [summary.annotation.model]);
    assert.equal(await hasFact(page, 'annotation', 'In use since'), false, 'version 1 has no such time');
    const choices = await group(page, 'Model').locator('button').evaluateAll(nodes => nodes.map(node => [node.textContent, node.getAttribute('aria-pressed'), node.disabled, node.title]));
    assert.deepEqual(choices, [['Embedding', 'true', false, ''], ['Annotation', 'false', false, '']]);
    assert.deepEqual(await texts(group(page, 'Calls').locator('button')), ['All', 'Documents', 'Queries']);
  });
  await run('unverified: "Not reachable" and since when; the model stays, and there is no notice', async ({ page, open }) => {
    await open('state-unverified', AS_DRAWN);
    const card = view(page).locator('[data-role="embedding"]');
    assert.deepEqual([await card.getAttribute('data-state'), await texts(card.locator('.card-head .chip-warn'))], ['unreachable', ['Not reachable']]);
    assert.match(await fact(page, 'embedding', 'Identity').textContent(), /^Reported by the serviceno answer since \d{4}-\d\d-\d\d \d\d:\d\d UTC \(.+\)$/);
    assert.equal(await view(page).locator('.notice').count(), 0);
    assert.equal(await group(page, 'Model').count() === 1, examples['summary/unverified'].annotation !== undefined);
  });
  await run('the hold: an alert with both manifests above the parts; the card keeps the model the index was built with', async ({ page, open }) => {
    await open('state-hold', AS_DRAWN);
    const alert = notice(page, 'hold');
    assert.deepEqual([await alert.getAttribute('role'), await alert.getAttribute('class'), await texts(alert.locator('.notice-title')), await texts(alert.locator('dt'))],
      ['alert', 'notice notice-warn', ['The embedding service reports another model than this index was built with'], ['Reported now', 'Index built with']]);
    assert.match(await alert.textContent(), /Nothing is embedded, and semantic and hybrid search are paused, until the server is restarted\. Word search continues\./);
    assert.equal(await page.evaluate(() => { const alert = document.querySelector('[data-notice="hold"]'), first = document.querySelector('[aria-labelledby="models-in-use"]'); return Boolean(alert.compareDocumentPosition(first) & Node.DOCUMENT_POSITION_FOLLOWING); }), true, 'above the parts');
    const card = view(page).locator('[data-role="embedding"]');
    assert.deepEqual([await card.getAttribute('data-state'), await texts(card.locator('.card-head .chip-warn'))], ['other', ['Service reports another model']]);
    assert.match(await fact(page, 'embedding', 'Identity').textContent(), /another model since \d{4}-\d\d-\d\d \d\d:\d\d UTC$/);
    assert.match(await view(page).locator('.index-figures').textContent(), /embedded with the model the index was built with/);
    // The example counts 12 pieces in the third figure: the line under the figures names the model as the first figure does.
    assert.deepEqual([(await indexFigures(page))[2], await texts(view(page).locator('.models-index .index-hint'))], [['status status-warn', '12 found by words only'], [wordsOnlyLine('the model the index was built with')]]);
  });
  await run('a model change being worked off: the notice in "Index" with its one bar; the hour\'s history is asked for the rate while another range is shown', async ({ page, open }) => {
    await open('state-rebuilding', AS_DRAWN);
    const status = notice(page, 'change');
    assert.deepEqual([await status.getAttribute('role'), await status.getAttribute('class'), await texts(status.locator('.notice-title'))], ['status', 'notice', ['The embedding model changed: every piece is being embedded again']]);
    assert.equal(await view(page).locator('.models-index [data-notice="change"]').count(), 1, 'inside the index card');
    assert.match(await status.locator('.models-progress-line > span').first().textContent(), /^[\d,]+ of [\d,]+ pieces embedded again · \d+ %$/);
    assert.match(await status.locator('.models-progress-line > .muted').textContent(), /^[\d,.]+ pieces? per minute over the last (hour|\d+ minutes)( · about .+ left at this rate)?$/);
    assert.deepEqual(await view(page).locator('.models-index svg.models-bar rect').evaluateAll(nodes => nodes.map(node => node.getAttribute('class'))), ['bar-track', 'bar-again']);
    assert.match(await status.textContent(), /A semantic or hybrid search for a text is refused while a session that you can read is waiting to be embedded again; word search is not affected\. A piece counted as found by words only is not waited for: no search finds it by its meaning, and word search finds it, until it is embedded again\.$/);
    // Under the notice the figures, and under them the line of the third figure, which is above 0 in the example.
    assert.deepEqual(await indexBlocks(page), ['notice', 'index-figures', 'index-hint']);
    assert.deepEqual([(await indexFigures(page))[2], await texts(view(page).locator('.models-index .index-hint'))], [['status status-warn', '3 found by words only'], [WORDS_ONLY_LINE]]);
    // Both counts are above 0 here. What the classes draw: the second figure's dot has the colour of the plain status (`--neutral-fg`), the third's is amber (`--warn-fg`), and the two differ.
    const [, waiting, apart] = await indexDots(page);
    assert.deepEqual([(await indexFigures(page))[1], waiting.dot, apart.dot], [['status', '4,010,583 waiting'], waiting.neutral, apart.warn]);
    assert.notEqual(apart.dot, waiting.dot, 'the dot of "found by words only" is not drawn as the dot of "waiting"');
    assert.deepEqual([await pressed(page, 'Range'), await made(page, 'history/24h'), await made(page, 'history/1h')], [['24 h'], 1, 1]);
  });
  await run('Chronicle\'s third figure is "found by words only" with the amber dot, and a line under the figures says what it counts while it is above 0; at 0 the figure is idle and the line is not in the page; another dashboard\'s figure is "failed" in red, without a line', async ({ page, open }) => {
    await page.clock.install({ time: START });
    await open('chronicle-models', AS_DRAWN);
    const line = view(page).locator('.models-index .index-hint');
    assert.deepEqual([(await indexFigures(page))[2], await texts(line), await texts(line.locator('strong'))], [['status status-warn', '3 found by words only'], [WORDS_ONLY_LINE], ['Found by words only:']]);
    assert.deepEqual(await indexBlocks(page), ['index-figures', 'index-hint', 'models-bar'], 'the line stands under the figures, above their bar');
    // What the classes draw: the dot has the colour of the token `--warn-fg` (amber), not that of the plain status (`--neutral-fg`), and is not the empty dot of the second figure, which is idle here.
    const [, idle, apart] = await indexDots(page);
    assert.equal(apart.dot, apart.warn, 'the dot of "found by words only" is drawn with --warn-fg');
    assert.notEqual(apart.dot, apart.neutral, 'and not with --neutral-fg, the plain status\'s');
    assert.notEqual(apart.dot, idle.dot, 'nor as the dot of an idle figure');
    // The next answer counts nothing there.
    const summary = mock('chronicle-models').summary;
    await answer(page, 'summary', { answer: { ...summary, index: { ...summary.index, embedded: summary.index.sources, failed: 0 } } });
    await page.clock.runFor(SUMMARY_REFRESH_MS);
    await page.waitForFunction(selector => document.querySelectorAll(`${selector} .index-figures > span`)[2].textContent === '0 found by words only', OUTLET);
    assert.deepEqual([(await indexFigures(page))[2], await indexBlocks(page)], [['status status-idle', '0 found by words only'], ['index-figures', 'models-bar']]);
    // Manure's page counts two failed artifacts: the red figure, and no line.
    await open('manure-models', AS_OPENED);
    await view(page).locator('.index-figures').waitFor();
    assert.deepEqual([(await indexFigures(page))[2], await indexBlocks(page)], [['status status-danger', '2 failed'], ['index-figures', 'models-bar']]);
    assert.deepEqual(await view(page).locator('svg.models-bar').evaluateAll(nodes => nodes.map(node => node.getAttribute('aria-label'))), ['18,262 of 18,264 artifacts embedded, 0 waiting, 2 failed']);
  });
  await run('another process took another manifest into use: a neutral notice, and no "In use since" that is not this model\'s', async ({ page, open }) => {
    await open('state-elsewhere', AS_DRAWN);
    const status = notice(page, 'elsewhere');
    assert.deepEqual([await status.getAttribute('role'), await status.getAttribute('class')], ['status', 'notice notice-neutral']);
    assert.deepEqual(await texts(status.locator('.notice-title')), ['Another process of this service took another model into use']);
    assert.match(await status.locator('p:not(.notice-title)').textContent(), /^Manifest [0-9a-f]{8}…[0-9a-f]{4} is in use since \d{4}-\d\d-\d\d \d\d:\d\d UTC; this process serves [0-9a-f]{8}…[0-9a-f]{4} until it is restarted\.$/);
    assert.equal(await hasFact(page, 'embedding', 'In use since'), false);
    assert.equal(await hasFact(page, 'embedding', 'Manifest'), true);
  });
  await run('an index that was not read yet says so and has no bar; earlier models without a count; more than the answer lists', async ({ page, open }) => {
    await open('state-index-not-read', AS_DRAWN);
    assert.deepEqual([await texts(view(page).locator('.models-index .index-missing')), await view(page).locator('.models-index svg').count(), await view(page).locator('.index-figures').count()], [['The index has not been read yet.'], 0, 0]);
    assert.deepEqual(await parts(page), ['In use', 'Index', 'Performance']);
    await open('state-earlier-counts', AS_DRAWN);
    const earlier = examples['summary/earlier-counts'].embedding.earlier;
    const cells = await view(page).locator('.earlier-table tbody tr td:last-child').evaluateAll(nodes => nodes.map(node => [node.textContent, node.title]));
    assert.deepEqual(cells, earlier.map(entry => (entry.embedded === undefined ? ['–', 'not recorded'] : [entry.embedded.toLocaleString('en-US'), ''])));
    assert.ok(cells.some(cell => cell[0] === '–') && cells.some(cell => cell[0] !== '–'), 'the example has both');
    await open('state-earlier-truncated', AS_DRAWN);
    assert.deepEqual([await view(page).locator('.earlier-table tbody tr').count(), await texts(view(page).locator('.earlier-more'))], [20, ['The 20 most recent are shown; the index has had more.']]);
  });
  await run('the history not answered yet: the controls, and "Reading the history…" in place of tiles and charts', async ({ page, open }) => {
    await open('state-loading', AS_DRAWN);
    const status = view(page).locator(`${PERFORMANCE} [role="status"]`);
    assert.deepEqual([await texts(status), await pressed(page, 'Range'), await view(page).locator('.tile, .chart-card').count()], [['Reading the history…'], ['24 h'], 0]);
    assert.deepEqual(await inFlight(page), ['history/24h']);
  });
  await run('a range without calls: tiles of nothing, three charts that say so over their grid, what waits still drawn', async ({ page, open }) => {
    await open('state-no-calls', AS_DRAWN);
    await drawn(page);
    assert.deepEqual(await tiles(page), [['Calls', '0', 'documents and queries'], ['Texts', '0', 'nothing was sent'], ['Median', '–', 'no calls'], ['95th percentile', '–', 'no calls'], ['Failed', '–', 'no calls'], ['Busiest minute', '–', 'no calls']]);
    const charts = await view(page).locator('.chart-card').evaluateAll(cards => cards.map(card => [card.dataset.chart, card.querySelector('.chart-empty')?.textContent ?? null, card.querySelectorAll('svg.chart .chart-grid, svg.chart .chart-base').length > 4, card.querySelector('svg.chart').getAttribute('aria-label')]));
    assert.deepEqual(charts.slice(0, 3), [['latency', 'No calls in this range.', true, 'Latency: no calls in this range'], ['throughput', 'No calls in this range.', true, 'Throughput: no calls in this range'], ['failures', 'No calls in this range.', true, 'Failures: no calls in this range']]);
    assert.deepEqual([charts[3][0], charts[3][1]], ['backlog', null]);
    assert.equal(await view(page).locator('[data-chart="backlog"] svg.chart path.series-line').count(), 1);
  });
  await run('a gap: a band over its points in all four charts, the legend\'s note, and "not recorded" in the table', async ({ page, open }) => {
    await open('state-gap', AS_DRAWN);
    await drawn(page);
    const history = examples['history/1h-gap'], last = history.covered.findLastIndex(minutes => minutes > 0);
    const gaps = history.covered.slice(0, last).filter(minutes => minutes === 0).length, ahead = history.covered.length - 1 - last;
    assert.ok(gaps > 0, 'the example has a gap');
    const charts = await view(page).locator('.chart-card').evaluateAll(cards => cards.map(card => [card.querySelectorAll('svg.chart rect.chart-gap').length > 0, card.querySelector('.chart-legend-note')?.textContent ?? null]));
    assert.deepEqual(charts, Array.from({ length: 4 }, () => [true, 'not recorded']));
    // A band covers its points exactly: a point is a sixtieth of the plot.
    const widths = await view(page).locator('[data-chart="latency"] svg.chart rect.chart-gap').evaluateAll(nodes => nodes.map(node => Number(node.getAttribute('width'))));
    const plot = await view(page).locator('[data-chart="latency"] svg.chart').evaluate(chart => chart.viewBox.baseVal.width - 48 - 6);
    assert.ok(Math.abs(widths.reduce((sum, width) => sum + width, 0) - gaps * plot / history.covered.length) < 0.1 * widths.length, 'the bands are as wide as the gap\'s points');
    await view(page).locator('[data-chart-data="latency"] > summary').click();
    await view(page).locator('[data-chart-data="latency"] table').waitFor();
    const notes = await view(page).locator('[data-chart-data="latency"] tbody tr[data-recorded="false"] .data-note').allTextContents();
    assert.deepEqual([notes.filter(note => note === 'not recorded').length, notes.filter(note => note === 'not yet recorded').length], [gaps, ahead]);
  });
  await run('one recorded minute between two gaps is drawn in every chart: a marker where a line or an area has no neighbour to join', async ({ page, open }) => {
    await open('state-gap', AS_OPENED);
    // The hour of the example with one more gap: of its first recorded stretch only the eleventh minute is left.
    const lone = 10, tail = 40, history = examples['history/1h-gap'];
    assert.ok(history.covered[lone] > 0 && history.covered.slice(tail, 59).every(minutes => minutes > 0), 'the example has these minutes');
    const kept = index => index === lone || index >= tail;
    const blank = value => (Array.isArray(value) ? (value.length === 60 && value.every(item => item === null || typeof item === 'number') ? value.map((item, index) => (kept(index) ? item : null)) : value.map(blank))
      : value !== null && typeof value === 'object' ? Object.fromEntries(Object.entries(value).map(([key, item]) => [key, blank(item)])) : value);
    const edited = { ...blank(history), covered: history.covered.map((minutes, index) => (kept(index) ? minutes : 0)) };
    await answer(page, 'history/1h', { answer: edited });
    await button(group(page, 'Range'), '1 h').click();
    await drawn(page);
    await view(page).locator('.models-tiles > .tile').first().waitFor();
    const markers = await view(page).locator('.chart-card').evaluateAll(cards => Object.fromEntries(cards.map(card => [card.dataset.chart, [...card.querySelectorAll('svg.chart [class^="marker-"]')].filter(node => node.getAttribute('cx') !== null).map(node => [node.getAttribute('class'), node.getAttribute('cx')])])));
    const x = String(Math.round((48 + (lone + 0.5) / 60 * (534 - 48 - 6)) * 10) / 10);
    assert.deepEqual(markers.throughput, [['marker-main', x]], 'Throughput');
    assert.deepEqual(markers.backlog, [['marker-main', x]], 'Waiting to be embedded');
    assert.ok(markers.latency.some(marker => marker[0] === 'marker-p50' && marker[1] === x), 'Latency, as before');
    assert.equal(await view(page).locator('[data-chart="throughput"] svg.chart .marker-main').evaluate(node => getComputedStyle(node).fill !== 'rgb(0, 0, 0)' && node.getBoundingClientRect().width > 4), true, 'the marker is drawn in the series\' colour');
  });
  await run('nothing recorded in the whole range: every chart says so over its grid, and no tile has a number', async ({ page, open }) => {
    await open('state-nothing-recorded', AS_DRAWN);
    await drawn(page);
    assert.deepEqual(await texts(view(page).locator('svg.chart .chart-empty')), Array.from({ length: 4 }, () => 'Nothing was recorded in this range.'));
    assert.deepEqual((await tiles(page)).map(tile => tile[1]), Array.from({ length: 6 }, () => '–'));
    assert.equal(await view(page).locator('svg.chart .series-line, svg.chart .series-area, svg.chart [class^="fail-"]').count(), 0);
  });
  await run('a model change in the range: its line in every chart, named once a chart; 30 days are labelled by their days', async ({ page, open }) => {
    await open('state-mark', AS_DRAWN);
    await drawn(page);
    assert.equal(examples['history/7d-mark'].marks.length, 1, 'the example has one mark');
    const marks = await view(page).locator('.chart-card').evaluateAll(cards => cards.map(card => [card.querySelectorAll('svg.chart path.chart-mark').length, [...card.querySelectorAll('svg.chart .chart-mark-label')].map(node => node.textContent), card.querySelector('svg.chart path.chart-mark').getAttribute('d')]));
    assert.deepEqual(marks.map(mark => [mark[0], mark[1]]), Array.from({ length: 4 }, () => [1, ['model changed']]));
    assert.equal(new Set(marks.map(mark => mark[2])).size, 1, 'at the same place in every chart');
    await open('state-30d', AS_DRAWN);
    await drawn(page);
    assert.deepEqual(await pressed(page, 'Range'), ['30 d']);
    const labels = await texts(view(page).locator('[data-chart="latency"] svg.chart .chart-x, [data-chart="latency"] svg.chart .chart-x-start, [data-chart="latency"] svg.chart .chart-x-end'));
    assert.ok(labels.length >= 5 && labels.every(label => /^[A-Z][a-z]{2} \d{1,2}$/.test(label)), `days: ${labels.join(', ')}`);
    assert.match(await view(page).locator('.models-foot').last().textContent(), /One point is 4 hours\.$/);
    assert.deepEqual((await tiles(page))[5].slice(0, 1).concat(/^in the hour from [A-Z][a-z]{2} \d{1,2} \d\d:00 UTC/.test((await tiles(page))[5][2])), ['Busiest minute', true]);
  });

  // ---- Failures -------------------------------------------------------------------------------------------------------
  await run('the history unavailable or unreadable: an alert with "Retry" under the controls; the parts above are untouched', async ({ page, open }) => {
    for (const [scenario, kind, text] of [['state-history-unavailable', 'history-unavailable', 'The history is unavailable right now.'], ['state-history-failed', 'history-failed', 'The history could not be read.']]) {
      await open(scenario, AS_DRAWN);
      const alert = notice(page, kind);
      assert.deepEqual([await alert.getAttribute('role'), await alert.getAttribute('class'), await texts(alert.locator('p')), await texts(alert.locator('button'))], ['alert', 'notice notice-danger', [text], ['Retry']]);
      assert.equal(await view(page).locator(`${PERFORMANCE} [data-notice="${kind}"]`).count(), 1, 'in "Performance"');
      assert.deepEqual([await parts(page), await view(page).locator('article.model-card').count() > 0, await view(page).locator('.models-index').count(), await pressed(page, 'Range'), await view(page).locator('.tile, .chart-card').count()], [['In use', 'Index', 'Performance'], true, 1, ['24 h'], 0]);
    }
  });
  await run('the summary unavailable or unreadable before any answer: the alert alone', async ({ page, open }) => {
    for (const [scenario, kind, text] of [['state-summary-unavailable', 'summary-unavailable', 'The models’ state is unavailable right now.'], ['state-summary-failed', 'summary-failed', 'The models’ state could not be read.']]) {
      await open(scenario, AS_DRAWN);
      const alert = notice(page, kind);
      assert.deepEqual([await alert.getAttribute('role'), await alert.getAttribute('class'), await texts(alert.locator('p')), await texts(alert.locator('button'))], ['alert', 'notice notice-danger', [text], ['Retry']]);
      assert.deepEqual([await parts(page), await view(page).locator('[data-view="models"] > *').count()], [[], 1]);
      assert.deepEqual((await asked(page)).map(call => call.resource), ['summary'], 'no history without a summary');
    }
  });
  await run('an answer of another version: nothing of it is shown, the resource is not asked again; "Reload" loads the page again', async ({ page, open, calls }) => {
    await page.clock.install({ time: START });
    await open('state-summary-version', AS_DRAWN);
    const alert = notice(page, 'summary-version');
    assert.deepEqual([await alert.getAttribute('role'), await alert.getAttribute('class'), await texts(alert.locator('p')), await texts(alert.locator('button'))], ['alert', 'notice notice-warn', [VERSION_2], ['Reload']]);
    assert.deepEqual(await parts(page), []);
    await page.clock.fastForward(PAST_EVERY_INTERVAL_MS);
    assert.deepEqual((await asked(page)).map(call => call.resource), ['summary']);
    await button(alert, 'Reload').click();
    await page.waitForFunction(() => document.documentElement.dataset.harnessReady === 'true' && window.__modelsFake.calls.length === 1);
    assert.deepEqual(calls, ['summary', 'summary'], 'one read a load');

    await open('state-history-version', AS_DRAWN);
    const inPerformance = view(page).locator(`${PERFORMANCE} [data-notice="history-version"]`);
    assert.deepEqual([await texts(inPerformance.locator('p')), await texts(inPerformance.locator('button')), await parts(page), await view(page).locator('.tile, .chart-card').count()], [[VERSION_2], ['Reload'], ['In use', 'Index', 'Performance'], 0]);
    await page.clock.fastForward(PAST_EVERY_INTERVAL_MS);
    assert.equal(await made(page, 'history/24h'), 1, 'the history is not asked again');
    assert.ok(await made(page, 'summary') > 1, 'the summary, whose version is known, still is');
  });
  await run('a session that is no longer authorized: the notice, one account:invalidate, and no further request', async ({ page, open }) => {
    await page.clock.install({ time: START });
    await open('state-unauthorized', AS_DRAWN);
    const alert = notice(page, 'summary-unauthorized');
    assert.deepEqual([await alert.getAttribute('role'), await alert.getAttribute('class'), await texts(alert.locator('p')), await parts(page)], ['alert', 'notice notice-warn', [UNAUTHORIZED], []]);
    await page.clock.fastForward(PAST_EVERY_INTERVAL_MS);
    assert.deepEqual([await page.evaluate(() => window.__invalidations), (await asked(page)).map(call => call.resource)], [1, ['summary']]);
    // Signed in again, "Retry" reads once more.
    await answer(page, 'summary', { answer: examples['summary/declared'] });
    await answer(page, 'history/24h', { answer: examples['history/24h'] });
    await button(alert, 'Retry').click();
    await view(page).locator('article.model-card').waitFor();
    assert.deepEqual([await notice(page, 'summary-unauthorized').count(), await made(page, 'summary')], [0, 2]);

    await open('state-history-unauthorized', AS_DRAWN);
    assert.deepEqual([await texts(view(page).locator(`${PERFORMANCE} [data-notice="history-unauthorized"] p`)), await parts(page)], [[UNAUTHORIZED], ['In use', 'Index', 'Performance']]);
    await page.clock.fastForward(PAST_EVERY_INTERVAL_MS);
    assert.deepEqual([await page.evaluate(() => window.__invalidations), await made(page, 'history/24h')], [1, 1]);
  });

  await run('a refusal ends the automatic refresh of its resource; a reader\'s own act asks once more, and when that meets the same refusal no timer asks again', async ({ page, open }) => {
    await page.clock.install({ time: START });
    for (const [scenario, kind, refusal] of [['state-history-unauthorized', 'history-unauthorized', { status: 403 }], ['state-history-version', 'history-version', { answer: { ...examples['history/24h'], version: 2 } }]]) {
      await open(scenario, AS_DRAWN);
      await answer(page, 'history/24h', refusal);
      await answer(page, 'history/7d', { answer: examples['history/7d'] });
      await page.clock.fastForward(PAST_EVERY_INTERVAL_MS);
      assert.equal(await made(page, 'history/24h'), 1, `${kind}: not asked again by itself`);
      // Another range and back: the reader asked for it.
      await button(group(page, 'Range'), '7 d').click();
      await view(page).locator('.models-tiles > .tile').first().waitFor();
      await button(group(page, 'Range'), '24 h').click();
      await notice(page, kind).waitFor();
      assert.equal(await made(page, 'history/24h'), 2, `${kind}: asked once for the reader`);
      await page.clock.fastForward(PAST_EVERY_INTERVAL_MS);
      await page.clock.fastForward(PAST_EVERY_INTERVAL_MS);
      assert.equal(await made(page, 'history/24h'), 2, `${kind}: and by no timer after the same refusal`);
    }
    // "Retry" is such an act too.
    await open('state-unauthorized', AS_DRAWN);
    await button(notice(page, 'summary-unauthorized'), 'Retry').click();
    await page.waitForFunction(() => window.__modelsFake.calls.length === 2 && window.__modelsFake.calls.every(call => call.answered));
    await notice(page, 'summary-unauthorized').waitFor();
    await page.clock.fastForward(PAST_EVERY_INTERVAL_MS);
    assert.deepEqual((await asked(page)).map(call => call.resource), ['summary', 'summary']);
  });

  // ---- The reads and their times ---------------------------------------------------------------------------------------
  await run('the summary is read 30 s after each answer and not before; an answer that only aged changes the ages and nothing else', async ({ page, open }) => {
    // The default range's history is held by the scenario: the summary is the one resource that is read meanwhile.
    await openHeld(page, open, 'haystack-models');
    await view(page).locator('article.model-card').waitFor();
    assert.deepEqual([await made(page, 'summary'), await inFlight(page)], [1, ['history/24h']]);
    const copy = button(view(page), 'Copy the manifest id');
    await copy.focus();
    await copy.evaluate(node => { node.dataset.sameNode = 'yes'; });
    assert.match(await fact(page, 'embedding', 'Identity').textContent(), /checked 12 s ago$/);
    for (let read = 0; read < 3; read++) await oneInterval(page, 'summary', SUMMARY_REFRESH_MS);
    assert.equal(await made(page, 'summary'), 4);
    assert.match(await fact(page, 'embedding', 'Identity').textContent(), /checked 12 s ago$/, 'a minute and a half of the page\'s clock later: an age is the answer\'s, no timer ages it');
    // The next answer was made 30 s later: only the ages say so. The focused button is the node it was.
    const summary = mock('haystack-models').summary;
    await answer(page, 'summary', { answer: { ...summary, at: new Date(Date.parse(summary.at) + 30_000).toISOString().replace('.000Z', 'Z') } });
    await oneInterval(page, 'summary', SUMMARY_REFRESH_MS);
    assert.match(await fact(page, 'embedding', 'Identity').textContent(), /checked 42 s ago$/);
    assert.deepEqual(await page.evaluate(() => [document.activeElement.getAttribute('aria-label'), document.activeElement.dataset.sameNode]), ['Copy the manifest id', 'yes']);
    // An answer whose index moved replaces the parts; the focus stays on the control of the same name.
    await answer(page, 'summary', { answer: { ...summary, index: { ...summary.index, embedded: summary.index.embedded - 2, pending: 2 } } });
    await oneInterval(page, 'summary', SUMMARY_REFRESH_MS);
    assert.match(await view(page).locator('.index-figures').textContent(), /2 waiting/);
    assert.deepEqual(await page.evaluate(() => [document.activeElement.getAttribute('aria-label'), document.activeElement.dataset.sameNode ?? null]), ['Copy the manifest id', null]);
  });
  await run('a summary that fails for ever is asked once an interval and no faster; "Retry" asks at once; a later answer is shown', async ({ page, open }) => {
    await openHeld(page, open, 'state-summary-unavailable');
    await notice(page, 'summary-unavailable').waitFor();
    assert.equal(await made(page, 'summary'), 1);
    for (let read = 0; read < 10; read++) await oneInterval(page, 'summary', SUMMARY_REFRESH_MS);
    assert.deepEqual((await asked(page)).map(call => call.resource), Array.from({ length: 11 }, () => 'summary'), 'ten intervals, ten more requests');
    const renders = await page.evaluate(() => window.__renders);
    await button(notice(page, 'summary-unavailable'), 'Retry').click();
    assert.equal(await made(page, 'summary'), 12, '"Retry" reads at once');
    await page.waitForFunction(count => window.__renders > count && document.querySelector('[data-notice="summary-unavailable"]') !== null, renders);
    await answer(page, 'summary', { answer: examples['summary/declared'] });
    await answer(page, 'history/24h', { answer: examples['history/24h'] });
    await page.clock.runFor(SUMMARY_REFRESH_MS);
    await view(page).locator('article.model-card').waitFor();
    assert.deepEqual([await notice(page, 'summary-unavailable').count(), await parts(page)], [0, ['In use', 'Index', 'Performance']]);
  });
  await run('a summary that fails after an answer: the parts stay and the alert says from when they are; the next answer removes it', async ({ page, open }) => {
    await openHeld(page, open, 'haystack-models');
    await view(page).locator('article.model-card').waitFor();
    await answer(page, 'summary', { status: 503 });
    await oneInterval(page, 'summary', SUMMARY_REFRESH_MS);
    assert.deepEqual(await texts(notice(page, 'summary-unavailable').locator('p')), ['The models’ state is unavailable right now. What is shown was read at 2026-12-05 14:00 UTC.']);
    assert.deepEqual([await parts(page), await view(page).locator('article.model-card').count()], [['In use', 'Index', 'Performance'], 1]);
    await answer(page, 'summary', { answer: mock('haystack-models').summary });
    await oneInterval(page, 'summary', SUMMARY_REFRESH_MS);
    assert.deepEqual([await notice(page, 'summary-unavailable').count(), await view(page).locator('article.model-card').count()], [0, 1]);
  });
  await run('a history that fails for ever is asked once an interval of its range; "Retry" asks at once; an answer brings tiles and charts', async ({ page, open }) => {
    await openHeld(page, open, 'state-history-unavailable');
    await notice(page, 'history-unavailable').waitFor();
    // From here the summary's requests wait: the history is the one resource whose reads end.
    await hold(page, 'summary');
    assert.equal(await made(page, 'history/24h'), 1);
    for (let read = 0; read < 5; read++) await oneInterval(page, 'history/24h', HISTORY_REFRESH_MS['24h']);
    assert.equal(await made(page, 'history/24h'), 6, 'five intervals, five more requests');
    await answer(page, 'history/24h', { answer: examples['history/24h'] });
    await button(notice(page, 'history-unavailable'), 'Retry').click();
    assert.equal(await made(page, 'history/24h'), 7, '"Retry" reads at once');
    await view(page).locator('.models-tiles > .tile').first().waitFor();
    assert.deepEqual([await notice(page, 'history-unavailable').count(), await view(page).locator('.tile').count(), await view(page).locator('.chart-card').count()], [0, 6, 4]);
  });
  await run('each range is read again at its own interval', async ({ page, open }) => {
    assert.deepEqual(HISTORY_REFRESH_MS, { '1h': MINUTE_MS, '24h': 5 * MINUTE_MS, '7d': HOUR_MS, '30d': HOUR_MS });
    await openHeld(page, open, ROUTED);
    await view(page).locator('.models-tiles > .tile').first().waitFor();
    await hold(page, 'summary');
    for (const [label, range] of [['24 h', '24h'], ['1 h', '1h'], ['7 d', '7d'], ['30 d', '30d']]) {
      if (range !== '24h') {
        await answer(page, `history/${range}`, { answer: examples[`history/${range}`] });
        const renders = await page.evaluate(() => window.__renders);
        await button(group(page, 'Range'), label).click();
        await page.waitForFunction(([count, name]) => window.__renders > count && document.querySelector('[data-models-span]').textContent !== '' && window.__modelsFake.calls.some(call => call.resource === name && call.answered), [renders, `history/${range}`]);
      }
      assert.equal(await made(page, `history/${range}`), 1);
      await oneInterval(page, `history/${range}`, HISTORY_REFRESH_MS[range]);
      await oneInterval(page, `history/${range}`, HISTORY_REFRESH_MS[range]);
    }
  });

  // ---- Leaving and hiding ------------------------------------------------------------------------------------------------
  await run('leaving the routed view ends everything: the request in flight is aborted, nothing is asked later, the outlet is empty', async ({ page, open }) => {
    await page.clock.install({ time: START });
    await open('haystack-models', AS_OPENED);
    await view(page).locator('article.model-card').waitFor();
    assert.deepEqual([await inFlight(page), await page.evaluate(() => window.__routes)], [['history/24h'], [true]]);
    assert.equal(await page.evaluate(() => document.querySelector('.app-shell').hasAttribute('data-models-open')), true);
    await page.evaluate(() => { window.location.hash = '#/browse'; });
    await page.waitForFunction(selector => document.querySelector(selector).hidden, OUTLET);
    const before = await asked(page);
    assert.deepEqual(before.filter(call => call.resource === 'history/24h'), [{ resource: 'history/24h', aborted: true, answered: false }]);
    assert.deepEqual(await page.evaluate(selector => [document.querySelector(selector).childElementCount, document.querySelector('.app-shell').hasAttribute('data-models-open'), window.__routes, document.querySelector('.toasts[data-models-toasts]')], OUTLET), [0, false, [true, false], null]);
    await page.clock.fastForward(PAST_EVERY_INTERVAL_MS);
    await page.clock.fastForward(PAST_EVERY_INTERVAL_MS);
    assert.deepEqual(await asked(page), before, 'no request after leaving');
  });
  await run('an embedded view whose outlet is removed ends the same way', async ({ page, open }) => {
    await page.clock.install({ time: START });
    await open('chronicle-models', AS_DRAWN);
    await hold(page, 'summary');
    await page.clock.runFor(SUMMARY_REFRESH_MS);
    assert.deepEqual(await inFlight(page), ['summary']);
    assert.deepEqual(await page.evaluate(() => window.__routes), [], 'an embedded view is no route');
    await page.evaluate(selector => { document.querySelector(selector).remove(); }, OUTLET);
    await page.waitForFunction(() => window.__modelsFake.calls.at(-1).aborted);
    const before = await asked(page);
    await page.clock.fastForward(PAST_EVERY_INTERVAL_MS);
    await page.clock.fastForward(PAST_EVERY_INTERVAL_MS);
    assert.deepEqual(await asked(page), before, 'no request after the outlet is gone');
  });
  await run('a hidden page asks nothing; on return what is due is read at once', async ({ page, open }) => {
    await page.clock.install({ time: START });
    await open('state-verified', AS_DRAWN);
    await hold(page, 'summary');
    await page.clock.runFor(SUMMARY_REFRESH_MS);
    assert.deepEqual(await inFlight(page), ['summary']);
    await setVisibility(page, 'hidden');
    await page.waitForFunction(() => window.__modelsFake.calls.at(-1).aborted);
    const before = await asked(page);
    await page.clock.fastForward(PAST_EVERY_INTERVAL_MS);
    await page.clock.fastForward(PAST_EVERY_INTERVAL_MS);
    assert.deepEqual(await asked(page), before, 'nothing while hidden');
    assert.equal(await view(page).locator('article.model-card').count() > 0, true, 'what was shown stays');
    await setVisibility(page, 'visible');
    assert.deepEqual((await asked(page)).slice(before.length).map(call => call.resource).sort(), ['history/24h', 'summary'], 'both are older than their intervals: one read each, at once');
  });
  await run('an embedded view under a hidden ancestor asks nothing; shown again it reads at once', async ({ page, open }) => {
    await page.clock.install({ time: START });
    await open('chronicle-models', AS_DRAWN);
    await hold(page, 'summary');
    await page.clock.runFor(SUMMARY_REFRESH_MS);
    assert.deepEqual(await inFlight(page), ['summary']);
    await page.evaluate(() => { document.querySelector('[data-host-view]').hidden = true; });
    await page.waitForFunction(() => window.__modelsFake.calls.at(-1).aborted);
    const before = await asked(page);
    await page.clock.fastForward(PAST_EVERY_INTERVAL_MS);
    assert.deepEqual(await asked(page), before, 'nothing while it has no box');
    await page.evaluate(() => { document.querySelector('[data-host-view]').hidden = false; });
    await page.waitForFunction(count => window.__modelsFake.calls.length === count + 2, before.length);
    assert.deepEqual((await asked(page)).slice(before.length).map(call => call.resource).sort(), ['history/24h', 'summary']);
  });

  await run('an embedded view whose ancestor was hidden just before a read is due makes no request, though no observer has told it yet', async ({ page, open }) => {
    await page.clock.install({ time: START });
    await open('chronicle-models', AS_DRAWN);
    const before = await asked(page);
    // The host hides the view. What the observer has to report of it is held back, as it is until the next rendering.
    await page.evaluate(() => { window.__heldResizes = []; document.querySelector('[data-host-view]').hidden = true; });
    await page.clock.runFor(HISTORY_REFRESH_MS['24h']);
    assert.deepEqual(await asked(page), before, 'the summary was due ten times and the history once: nothing was asked without a box');
    // The report arrives: the view is paused as it is by any hiding. Shown again, both are read at once.
    await page.waitForFunction(() => window.__heldResizes.length > 0);
    await page.evaluate(() => { const held = window.__heldResizes; window.__heldResizes = null; for (const deliver of held) deliver(); });
    await page.clock.fastForward(PAST_EVERY_INTERVAL_MS);
    assert.deepEqual(await asked(page), before);
    await page.evaluate(() => { document.querySelector('[data-host-view]').hidden = false; });
    await page.waitForFunction(count => window.__modelsFake.calls.length === count + 2, before.length);
    assert.deepEqual((await asked(page)).slice(before.length).map(call => call.resource).sort(), ['history/24h', 'summary']);
  });

  // ---- The controls ---------------------------------------------------------------------------------------------------------
  await run('a range switch by the keyboard: one request for the new range, the former aborted, the pressed state, the announced line, the focus kept', async ({ page, open }) => {
    // The page's clock stands from before the view opens: no refresh adds a request to the lists this case reads.
    await openHeld(page, open, 'haystack-models');
    await view(page).locator(`${PERFORMANCE} [role="status"]`).waitFor();
    const span = view(page).locator('[data-models-span]');
    assert.deepEqual([await span.getAttribute('aria-live'), await span.textContent(), await pressed(page, 'Range')], ['polite', '', ['24 h']]);
    await button(group(page, 'Range'), '1 h').focus();
    await page.keyboard.press('Enter');
    await view(page).locator('.models-tiles > .tile').first().waitFor();
    assert.deepEqual((await asked(page)).filter(call => call.resource.startsWith('history/')), [{ resource: 'history/24h', aborted: true, answered: false }, { resource: 'history/1h', aborted: false, answered: true }]);
    assert.deepEqual([await pressed(page, 'Range'), await span.textContent()], [['1 h'], 'From 2026-12-05 13:00 to 14:00 UTC.']);
    assert.equal(await page.evaluate(() => window.location.hash), '#models', 'the selected range is not in the address');
    // Every request is a GET of its path with the session and one header, and nothing of the selection.
    assert.deepEqual(await page.evaluate(() => window.__modelsFake.calls.map(call => [call.resource, call.method, call.query, call.headers, call.credentials])),
      [['summary', 'GET', '', 'Accept', 'same-origin'], ['history/24h', 'GET', '', 'Accept', 'same-origin'], ['history/1h', 'GET', '', 'Accept', 'same-origin']]);
    assert.deepEqual(await page.evaluate(() => [document.activeElement.textContent, document.activeElement.getAttribute('aria-pressed')]), ['1 h', 'true']);
    // "Calls" narrows what is shown of the same answer: no request.
    await button(group(page, 'Calls'), 'Queries').focus();
    await page.keyboard.press('Space');
    assert.deepEqual([await pressed(page, 'Calls'), (await tiles(page))[0], await made(page, 'history/1h')], [['Queries'], ['Calls', '194', 'queries'], 1]);
    assert.deepEqual(await page.evaluate(() => [document.activeElement.textContent, document.activeElement.getAttribute('aria-pressed')]), ['Queries', 'true']);
    // Through two more ranges while their answers wait: never more than one request in flight.
    await hold(page, 'history/7d'); await hold(page, 'history/30d');
    await answer(page, 'history/7d', { answer: examples['history/7d'] }); await answer(page, 'history/30d', { answer: examples['history/30d'] });
    await button(group(page, 'Range'), '7 d').click();
    await button(group(page, 'Range'), '30 d').click();
    assert.deepEqual([await inFlight(page), (await asked(page)).filter(call => call.resource === 'history/7d'), await pressed(page, 'Range'), await pressed(page, 'Calls')], [['history/30d'], [{ resource: 'history/7d', aborted: true, answered: false }], ['30 d'], ['Queries']]);
    assert.deepEqual(await texts(view(page).locator(`${PERFORMANCE} [role="status"]`)), ['Reading the history…']);
  });
  await run('while a model change is shown and the hour\'s history is asked for its rate, choosing 1 h ends that request before the hour is asked as the range', async ({ page, open }) => {
    await page.clock.install({ time: START });
    await open('chronicle-models-change', AS_DRAWN);
    await hold(page, 'history/1h');
    // Past the rate's next read, and not as far as that read's own time, after which the client gives it up.
    const AFTER_THE_READ_MS = 5_000;
    assert.ok(AFTER_THE_READ_MS < MODELS_REQUEST_TIMEOUT_MS);
    await page.clock.runFor(HISTORY_REFRESH_MS['1h'] + AFTER_THE_READ_MS);
    assert.deepEqual((await inFlight(page)).filter(resource => resource === 'history/1h'), ['history/1h'], 'the rate\'s history waits for its answer');
    await button(group(page, 'Range'), '1 h').click();
    const hour = await page.evaluate(() => window.__modelsFake.calls.filter(call => call.resource === 'history/1h').map(call => ({ beside: call.beside, aborted: call.aborted, answered: call.answered })));
    assert.deepEqual(hour.slice(-2), [{ beside: 0, aborted: true, answered: false }, { beside: 0, aborted: false, answered: false }], 'the first was ended before the second was made');
    // And back while the hour, now the selected range, waits: the rate's request starts after that one is ended.
    await button(group(page, 'Range'), '24 h').click();
    assert.deepEqual((await page.evaluate(() => window.__modelsFake.calls.filter(call => call.resource === 'history/1h').map(call => [call.beside, call.aborted]))).slice(-2), [[0, true], [0, false]]);
  });
  // ---- "Model": the calls to the annotation model (the mockups' page 7) -----------------------------------------------
  const chartFacts = page => view(page).locator('.chart-card').evaluateAll(cards => Object.fromEntries(cards.map(card => [card.dataset.chart, {
    unit: card.querySelector('.card-head > span').textContent, legend: [...card.querySelectorAll('.chart-legend li')].map(item => item.textContent), label: card.querySelector('svg.chart').getAttribute('aria-label'),
    empty: card.querySelector('svg.chart .chart-empty')?.textContent ?? null, drawing: [...card.querySelectorAll('svg.chart path[class^="series-"], svg.chart rect[class^="fail-"]')].map(node => node.getAttribute('d') ?? `${node.getAttribute('x')} ${node.getAttribute('y')} ${node.getAttribute('height')}`).join('|')
  }])));
  const choicesOf = (page, name) => texts(group(page, name).locator('button'));
  await run('"Model": "Annotation" changes the choices of "Calls", the tiles and three charts and asks nothing; "Embedding" returns; the choice survives a refresh and another range', async ({ page, open }) => {
    await page.clock.install({ time: START });
    await open('chronicle-models-annotation', AS_OPENED);
    await drawn(page);
    const embeddingTiles = await tiles(page), embeddingCharts = await chartFacts(page);
    assert.deepEqual([await pressed(page, 'Model'), await choicesOf(page, 'Calls'), embeddingTiles[1].slice(0, 2), embeddingCharts.throughput.unit], [['Embedding'], ['All', 'Documents', 'Queries'], ['Texts', '408,786'], 'texts per second']);
    // A choice asks nothing: the requests are counted before and after it in one turn of the page, in which no timer runs.
    assert.deepEqual(await page.evaluate(() => {
      const count = () => window.__modelsFake.calls.length, choice = label => [...document.querySelectorAll('[role="group"] button')].find(node => node.textContent === label);
      const before = count();
      choice('Annotation').click(); choice('MCP test').click(); choice('Embedding').click();
      return count() - before;
    }), 0);
    // By the keyboard; the focus stays on the pressed choice.
    await button(group(page, 'Model'), 'Annotation').focus();
    await page.keyboard.press('Enter');
    assert.deepEqual([await pressed(page, 'Model'), await choicesOf(page, 'Calls'), await pressed(page, 'Calls')], [['Annotation'], ['All', 'Annotation', 'MCP test'], ['All']]);
    assert.deepEqual(await page.evaluate(() => [document.activeElement.textContent, document.activeElement.getAttribute('aria-pressed')]), ['Annotation', 'true']);
    assert.deepEqual(await tiles(page), [['Calls', '15,368', 'annotation and MCP test'], ['Tokens', '136.1 M', 'input and output · 8,945 per completed call on average'], ['Median', '3,402 ms', 'per call, over the range'],
      ['95th percentile', '8,940 ms', 'per call, over the range'], ['Failed', '1.03 %', '158 of 15,368 calls'], ['Busiest minute', '21 calls', 'Dec 4 14:22 UTC']]);
    const annotationCharts = await chartFacts(page);
    assert.deepEqual([annotationCharts.throughput.unit, annotationCharts.throughput.legend, annotationCharts.throughput.label], ['tokens per second', ['Input and output tokens'], 'Throughput in tokens per second, input and output together. The same figures are in the table Data below.']);
    for (const chart of ['latency', 'throughput', 'failures']) assert.notEqual(annotationCharts[chart].drawing, embeddingCharts[chart].drawing, `${chart} is of the annotation calls`);
    assert.deepEqual(annotationCharts.backlog, embeddingCharts.backlog, 'what waits to be embedded is the index\'s: not narrowed');
    // The second purpose.
    await button(group(page, 'Calls'), 'MCP test').click();
    const mcpTiles = await tiles(page);
    assert.deepEqual([await pressed(page, 'Calls'), mcpTiles[0], mcpTiles[1], mcpTiles[5]], [['MCP test'], ['Calls', '883', 'MCP test'], ['Tokens', '8.2 M', 'input and output · 9,245 per completed call on average'], ['Busiest minute', '1 call', 'Dec 4 14:22 UTC · at most 1 in flight']]);
    // A refresh that brings another history keeps the choice and shows the new figures of the chosen entry.
    const later = mock('chronicle-models-annotation').history['24h'], test = later.calls.find(entry => entry.role === 'annotation' && entry.purpose === 'mcp-test');
    test.range.completed += 100; test.range.usageCalls += 100; test.range.inputTokens += 2_000_000; test.completed[287] += 100; test.usageCalls[287] += 100; test.inputTokens[287] += 2_000_000;
    await answer(page, 'history/24h', { answer: later });
    await page.clock.runFor(HISTORY_REFRESH_MS['24h']);
    await page.waitForFunction(() => document.querySelector('.models-tiles .tile-value').textContent === '983');
    assert.deepEqual([await pressed(page, 'Model'), await pressed(page, 'Calls'), (await tiles(page)).slice(0, 2)], [['Annotation'], ['MCP test'], [['Calls', '983', 'MCP test'], ['Tokens', '10.2 M', 'input and output · 10,339 per completed call on average']]]);
    await answer(page, 'history/24h', { answer: mock('chronicle-models-annotation').history['24h'] });
    // Another range keeps it too. That range's answer has no annotation call: the role's range is one without calls.
    await answer(page, 'history/7d', { answer: examples['history/7d'] });
    await button(group(page, 'Range'), '7 d').click();
    await view(page).locator('.models-tiles > .tile').first().waitFor();
    assert.deepEqual([await pressed(page, 'Range'), await pressed(page, 'Model'), await pressed(page, 'Calls'), (await tiles(page)).map(tile => tile[1])], [['7 d'], ['Annotation'], ['MCP test'], ['0', '0', '–', '–', '–', '–']]);
    await button(group(page, 'Range'), '24 h').click();
    await view(page).locator('.models-tiles > .tile').first().waitFor();
    assert.deepEqual([await pressed(page, 'Model'), await pressed(page, 'Calls'), await tiles(page)], [['Annotation'], ['MCP test'], mcpTiles]);
    // "Embedding" returns to what was shown, with all its purposes.
    await button(group(page, 'Model'), 'Embedding').click();
    await drawn(page);
    assert.deepEqual([await pressed(page, 'Model'), await choicesOf(page, 'Calls'), await pressed(page, 'Calls'), await tiles(page), await chartFacts(page)], [['Embedding'], ['All', 'Documents', 'Queries'], ['All'], embeddingTiles, embeddingCharts]);
  });
  await run('"Model" on the plane\'s own answers: the annotation calls of its largest example; and an annotation model whose range has no annotation call', async ({ page, open }) => {
    await open('state-largest', AS_DRAWN);
    await drawn(page);
    const all = examples['history/24h-largest'].calls.find(entry => entry.role === 'annotation' && entry.purpose === 'all').range;
    assert.deepEqual([all.completed, all.cancelled, all.inputTokens, all.outputTokens, all.usageCalls], [2874, 32, 3_618_222, 401_022, 2874], 'the example');
    await button(group(page, 'Model'), 'Annotation').click();
    // 2,874 completed, 32 cancelled and 22 failed calls; 4,019,244 tokens of 2,874 reports.
    assert.deepEqual(await tiles(page), [['Calls', '2,928', 'annotation and MCP test'], ['Tokens', '4.0 M', 'input and output · 1,398 per completed call on average'], ['Median', '1,297 ms', 'per call, over the range'],
      ['95th percentile', '1,927 ms', 'per call, over the range'], ['Failed', '0.75 %', '22 of 2,928 calls'], ['Busiest minute', '4 calls', 'Dec 5 13:31 UTC']]);
    const largest = await chartFacts(page);
    assert.deepEqual([largest.throughput.unit, largest.latency.empty, largest.throughput.empty, largest.failures.empty, largest.failures.legend], ['tokens per second', null, null, null, ['Timeout', 'Transport', 'HTTP error', 'Invalid output', 'Busy', 'Other']]);
    // The same summary with a day in which no annotation call was made: the choice is there, and shows a range without calls.
    await open('state-verified', AS_DRAWN);
    await drawn(page);
    assert.equal(examples['history/24h'].calls.some(entry => entry.role === 'annotation'), false, 'the example has no annotation entry');
    await button(group(page, 'Model'), 'Annotation').click();
    assert.deepEqual(await tiles(page), [['Calls', '0', 'annotation and MCP test'], ['Tokens', '0', 'nothing was sent'], ['Median', '–', 'no calls'], ['95th percentile', '–', 'no calls'], ['Failed', '–', 'no calls'], ['Busiest minute', '–', 'no calls']]);
    const none = await chartFacts(page);
    assert.deepEqual([none.latency.empty, none.throughput.empty, none.failures.empty, none.backlog.empty, none.throughput.unit, await choicesOf(page, 'Calls')], ['No calls in this range.', 'No calls in this range.', 'No calls in this range.', null, 'tokens per second', ['All', 'Annotation', 'MCP test']]);
  });
  await run('the plane\'s own answer of calls that did not all report their tokens, under "Annotation": the average is per reporting call, the chart says whose tokens it draws and breaks where nothing is known, and "Data" has the calls that reported', async ({ page, open }) => {
    const history = examples['history/24h-annotation-usage-partial'], all = history.calls.find(entry => entry.role === 'annotation' && entry.purpose === 'all'), range = all.range;
    const whole = number => Math.round(number).toLocaleString('en-US'), points = all.completed.map((_, index) => index);
    const ended = index => all.completed[index] + all.cancelled[index] + Object.values(all.failed).reduce((sum, values) => sum + values[index], 0);
    const tokensOf = index => all.inputTokens[index] + all.outputTokens[index];
    // A point's tokens are not known where calls completed, none of them reported and no token is there.
    const unknown = index => all.completed[index] > 0 && all.usageCalls[index] === 0 && tokensOf(index) === 0;
    // What the example is for: fewer calls reported than completed, over the range and in some points none of them.
    assert.equal(range.usageCalls > 0 && range.usageCalls < range.completed && points.some(unknown) && points.some(index => all.usageCalls[index] > 0 && all.usageCalls[index] < all.completed[index]) && history.covered.every(minutes => minutes > 0), true, 'the example');
    await open('state-annotation-usage-partial', AS_DRAWN);
    await drawn(page);
    assert.deepEqual([await pressed(page, 'Model'), await pressed(page, 'Calls')], [['Annotation'], ['All']]);
    // The tiles: every call of the range; the tokens reported, and their average over the calls that reported them.
    const tokens = range.inputTokens + range.outputTokens, calls = range.completed + range.cancelled + Object.values(range.failed).reduce((sum, count) => sum + count, 0);
    assert.equal(tokens >= 1_000_000, true, 'the example\'s tokens are shown in millions');
    assert.deepEqual((await tiles(page)).slice(0, 2), [['Calls', whole(calls), 'annotation and MCP test'], ['Tokens', `${(tokens / 1_000_000).toFixed(1)} M`, `input and output · ${whole(tokens / range.usageCalls)} per reporting call on average`]]);
    // The chart says whose tokens it draws, and breaks where nothing is known: a piece of the area for each run of
    // known points, and a marker for a run of one point.
    const runs = points.filter(index => !unknown(index) && (index === 0 || unknown(index - 1))).map(first => { let end = first; while (end < points.length && !unknown(end)) end++; return end - first; });
    assert.equal(runs.length > 1, true, 'the example breaks the chart');
    const throughput = view(page).locator('[data-chart="throughput"]');
    assert.deepEqual((await chartFacts(page)).throughput.legend, ['Input and output tokens of the calls that reported their tokens']);
    assert.deepEqual(await throughput.locator('svg.chart').evaluate(chart => [(chart.querySelector('path.series-area').getAttribute('d').match(/M/g) ?? []).length, (chart.querySelector('path.series-line').getAttribute('d').match(/M/g) ?? []).length, chart.querySelectorAll('circle.marker-main').length]),
      [runs.length, runs.length, runs.filter(length => length === 1).length]);
    // "Data": beside the calls of a point, those that reported; the tokens, and a dash where nothing is known.
    await throughput.locator('[data-chart-data="throughput"] > summary').click();
    await throughput.locator('[data-chart-data="throughput"] table').waitFor();
    assert.deepEqual(await throughput.locator('thead th').allTextContents(), ['5 minutes from', 'Calls', 'Reported', 'Tokens', 'Per second']);
    const rows = await throughput.locator('tbody tr').evaluateAll(list => list.map(row => [...row.children].slice(1).map(cell => cell.textContent)));
    assert.deepEqual(rows, points.toReversed().map(index => [whole(ended(index)), whole(all.usageCalls[index]), ...(unknown(index) ? ['–', '–'] : [whole(tokensOf(index)), formatRate(tokensOf(index) / (history.covered[index] * 60))])]));
    assert.equal(rows.filter(cells => cells[2] === '–').length, points.filter(unknown).length);
  });
  await run('a service without an annotation model has no control "Model"; one that loses it while "Annotation" is chosen returns to the embedding model', async ({ page, open }) => {
    await page.clock.install({ time: START });
    await open('haystack-models', AS_DRAWN);
    assert.deepEqual([await group(page, 'Model').count(), await view(page).locator('[role="group"]').count()], [0, 2]);
    await openHeld(page, open, 'state-earlier-counts');
    await view(page).locator('.models-tiles > .tile').first().waitFor();
    assert.equal(await group(page, 'Model').count(), 0);
    // The next summary has an annotation model: the control comes. The one after has none again.
    await answer(page, 'summary', { answer: examples['summary/verified'] });
    await answer(page, 'history/24h', { answer: examples['history/24h-largest'] });
    await page.clock.runFor(SUMMARY_REFRESH_MS);
    await group(page, 'Model').waitFor();
    await button(group(page, 'Model'), 'Annotation').click();
    assert.deepEqual([await pressed(page, 'Model'), await choicesOf(page, 'Calls')], [['Annotation'], ['All', 'Annotation', 'MCP test']]);
    await answer(page, 'summary', { answer: examples['summary/earlier-counts'] });
    await page.clock.runFor(SUMMARY_REFRESH_MS);
    await page.waitForFunction(() => document.querySelector('[role="group"][aria-label="Model"]') === null);
    assert.deepEqual([await choicesOf(page, 'Calls'), await pressed(page, 'Calls'), (await tiles(page))[1][0]], [['All', 'Documents', 'Queries'], ['All'], 'Texts']);
  });
  await run('"Data": as many rows as points, newest first; closed, the rows are gone; it stays open over a refresh', async ({ page, open }) => {
    await page.clock.install({ time: START });
    await open('haystack-models', AS_DRAWN);
    await drawn(page);
    const data = view(page).locator('[data-chart-data="throughput"]');
    assert.deepEqual([await data.locator('table').count(), await data.locator('summary').textContent()], [0, 'Data']);
    await data.locator('summary').focus();
    await page.keyboard.press('Enter');
    await data.locator('table').waitFor();
    const rows = () => data.locator('tbody tr').evaluateAll(nodes => nodes.map(node => [...node.children].map(cell => cell.textContent)));
    const first = await rows();
    assert.deepEqual([first.length, first[0], first[59][0]], [60, ['Dec 5 13:59', '4', '4', '0.0667'], 'Dec 5 13:00'], 'four texts in the last minute: a fifteenth of a text a second');
    assert.deepEqual(first.map(row => row[0]), [...first.map(row => row[0])].sort().reverse(), 'newest first');
    // The numbers are the answer's: a minute's calls and texts.
    const entry = mock('haystack-models').history['1h'].calls.find(item => item.purpose === 'queries');
    assert.deepEqual(first.map(row => [row[1], row[2]]), entry.completed.map((completed, index) => [String(completed), String(entry.texts[index])]).reverse());
    assert.deepEqual([await data.locator('summary').textContent(), await data.locator('table').getAttribute('aria-label'), await texts(data.locator('thead th'))], ['Data60 rows · newest first · times in UTC', 'Throughput, the data of the chart', ['Minute from', 'Calls', 'Texts', 'Texts per second']]);
    assert.equal(await data.locator('table').evaluate(table => table.tabIndex), -1, 'a table is no tab stop');
    // A refresh of the history: the table is still open and shows what the new answer has.
    const later = mock('haystack-models').history['1h'];
    later.calls.find(item => item.purpose === 'queries').texts[59] = 7; later.calls.find(item => item.purpose === 'queries').completed[59] = 7;
    await answer(page, 'history/1h', { answer: later });
    const before = await made(page, 'history/1h');
    await page.clock.runFor(HISTORY_REFRESH_MS['1h']);
    await page.waitForFunction(() => document.querySelector('[data-chart-data="throughput"] tbody tr td:nth-child(2)').textContent === '7');
    assert.deepEqual([await made(page, 'history/1h'), await data.evaluate(node => node.open), (await rows()).length], [before + 1, true, 60]);
    await data.locator('summary').click();
    await data.locator('table').waitFor({ state: 'detached' });
    assert.deepEqual([await data.evaluate(node => node.open), await data.locator('summary').textContent()], [false, 'Data']);
  });
  await run('"Copy" puts the whole value on the clipboard and says so; the toast goes by itself', async ({ page, open }) => {
    await page.clock.install({ time: START });
    await open('haystack-models', AS_DRAWN);
    const manifest = mock('haystack-models').summary.embedding.manifest;
    await button(view(page), 'Copy the manifest id').click();
    const toast = page.locator('.toasts[data-models-toasts] .toast');
    await toast.getByText('Copied the manifest id.', { exact: true }).waitFor();
    assert.equal(await page.evaluate(() => navigator.clipboard.readText()), manifest.id);
    assert.equal(await page.locator('.toasts[data-models-toasts]').getAttribute('role'), 'status');
    await button(view(page), 'Copy the checkpoint').click();
    await toast.getByText('Copied the checkpoint.', { exact: true }).waitFor();
    assert.equal(await page.evaluate(() => navigator.clipboard.readText()), manifest.revision);
    await page.clock.runFor(TOAST_MS);
    assert.equal(await toast.count(), 0);
    // A page without a clipboard (no secure context): the button says that nothing was copied.
    await page.evaluate(() => { Object.defineProperty(navigator, 'clipboard', { configurable: true, value: undefined }); });
    await button(view(page), 'Copy the manifest id').click();
    await toast.getByText('The manifest id could not be copied: the clipboard is not available.', { exact: true }).waitFor();
  });
  await run('headings, names and the order of the keyboard: copy buttons, the three controls, each "Data"; nothing inside a chart or a table', async ({ page, open }) => {
    await open('chronicle-models', AS_DRAWN);
    await drawn(page);
    const outline = await view(page).locator('h1, h2, h3').evaluateAll(nodes => nodes.map(node => `${node.tagName.toLowerCase()} ${node.textContent}`));
    assert.deepEqual(outline, ['h1 Models', 'h2 In use', 'h3 Embedding', 'h3 Annotation', 'h2 Index', 'h3 Earlier models', 'h2 Performance', 'h3 Latency', 'h3 Throughput', 'h3 Failures', 'h3 Waiting to be embedded']);
    // Every section and card is named by its heading; every chart is one image with a sentence; samples are no content.
    const unnamed = await view(page).locator('section, article').evaluateAll(nodes => nodes.filter(node => { const id = node.getAttribute('aria-labelledby'); return id === null ? node.getAttribute('aria-label') === null : document.getElementById(id) === null; }).length);
    assert.equal(unnamed, 0);
    const charts = await view(page).locator('svg.chart').evaluateAll(nodes => nodes.map(node => [node.getAttribute('role'), node.getAttribute('aria-label').endsWith('The same figures are in the table Data below.'), node.querySelectorAll('[tabindex], a, button').length]));
    assert.deepEqual(charts, Array.from({ length: 4 }, () => ['img', true, 0]));
    assert.equal(await view(page).locator('.chart-legend svg:not([aria-hidden="true"]), svg.icon:not([aria-hidden="true"])').count(), 0);
    assert.deepEqual(await view(page).locator('svg.models-bar').evaluateAll(nodes => nodes.map(node => [node.getAttribute('role'), node.getAttribute('aria-label')])), [['img', '5,812,440 of 5,812,443 pieces embedded, 0 waiting, 3 found by words only']]);
    assert.deepEqual(await view(page).locator('[role="group"]').evaluateAll(nodes => nodes.map(node => [node.getAttribute('aria-label'), node.previousElementSibling.textContent, node.previousElementSibling.getAttribute('aria-hidden')])), [['Range', 'Range', 'true'], ['Calls', 'Calls', 'true'], ['Model', 'Model', 'true']]);
    // Opening the view moved no focus; Tab then walks the view in the document's order.
    assert.equal(await page.evaluate(() => document.activeElement === document.body), true);
    const stops = [];
    await page.evaluate(selector => { const first = document.querySelector(selector); first.tabIndex = -1; first.focus(); first.removeAttribute('tabindex'); }, OUTLET);
    for (let presses = 0; presses < 40; presses++) {
      await page.keyboard.press('Tab');
      const stop = await page.evaluate(selector => { const node = document.activeElement; return document.querySelector(selector).contains(node) ? `${node.tagName.toLowerCase()} ${node.getAttribute('aria-label') ?? node.textContent}` : null; }, OUTLET);
      if (stop === null) break;
      stops.push(stop);
    }
    assert.deepEqual(stops, ['button Copy the checkpoint', 'button Copy the manifest id', 'button Copy the revision', 'button 1 h', 'button 24 h', 'button 7 d', 'button 30 d', 'button All', 'button Documents', 'button Queries', 'button Embedding', 'button Annotation',
      'summary Data', 'summary Data', 'summary Data', 'summary Data']);
  });

  // ---- The largest answer ----------------------------------------------------------------------------------------------------
  await run('the largest answer: the drawing is bounded by the points, whatever the answer holds', async ({ page, open }) => {
    await open('state-largest', AS_DRAWN);
    await drawn(page);
    const history = examples['history/24h-largest'], points = history.covered.length;
    assert.deepEqual([points, history.calls.length], [288, 6], 'the example is a day of five-minute points with six entries');
    const FRAME = 4 * 2 + 7 * 2, KINDS = 6, MARKS = 2 * history.marks.length;
    const count = () => view(page).locator('.chart-card').evaluateAll(cards => Object.fromEntries(cards.map(card => { const chart = card.querySelector('svg.chart'); return [card.dataset.chart, { nodes: chart.querySelectorAll('*').length, lines: chart.querySelectorAll('path.series-line').length, areas: chart.querySelectorAll('path.series-area').length, bars: chart.querySelectorAll('rect[class^="fail-"]').length, markers: chart.querySelectorAll('[class^="marker-"]').length, rows: card.querySelectorAll('tbody tr').length }]; })));
    const counts = await count();
    assert.deepEqual([counts.latency.lines, counts.latency.areas, counts.latency.bars], [3, 0, 0]);
    assert.ok(counts.latency.markers <= 3 * points && counts.latency.nodes <= FRAME + MARKS + 3 + 3 * points, `latency: ${JSON.stringify(counts.latency)}`);
    assert.deepEqual([counts.throughput.lines, counts.throughput.areas, counts.throughput.nodes <= FRAME + MARKS + 2], [1, 1, true]);
    assert.deepEqual([counts.backlog.lines, counts.backlog.areas, counts.backlog.nodes <= FRAME + MARKS + 2], [1, 1, true]);
    assert.ok(counts.failures.bars > 0 && counts.failures.bars <= KINDS * points && counts.failures.nodes <= FRAME + MARKS + KINDS * points, `failures: ${JSON.stringify(counts.failures)}`);
    assert.deepEqual(Object.values(counts).map(chart => chart.rows), [0, 0, 0, 0], 'a table only while its "Data" is open');
    await view(page).locator('[data-chart-data="failures"] > summary').click();
    await view(page).locator('[data-chart-data="failures"] table').waitFor();
    assert.equal((await count()).failures.rows, points);
    // The time the page takes to draw the whole part again from the answer it has, measured in the page: printed, not asserted.
    const DRAWS = 9;
    const times = [];
    for (let draw = 0; draw < DRAWS; draw++) {
      times.push(await page.evaluate(async label => {
        const target = [...document.querySelectorAll('[role="group"][aria-label="Calls"] button')].find(node => node.textContent === label);
        const start = performance.now();
        target.click();
        void document.body.offsetHeight;
        return performance.now() - start;
      }, draw % 2 === 0 ? 'Documents' : 'All'));
    }
    times.sort((a, b) => a - b);
    const total = Object.values(await count()).reduce((sum, chart) => sum + chart.nodes, 0);
    console.log(`INFO models view: the largest answer (${JSON.stringify(history).length} bytes, ${points} points, ${history.calls.length} entries) is drawn as ${total} chart nodes and ${points} table rows; one draw with layout takes ${times[Math.floor(DRAWS / 2)].toFixed(1)} ms median, ${times[DRAWS - 1].toFixed(1)} ms worst of ${DRAWS}`);
  });

  // ---- The two modules on one page ---------------------------------------------------------------------------------------
  const HOST_SCROLL = 400;
  const hostState = page => page.evaluate(selector => {
    const main = document.querySelector('[data-host-main]'), outlet = document.querySelector(selector), account = document.querySelector('[data-account-outlet]');
    return { hash: window.location.hash, main: getComputedStyle(main).display !== 'none', mainHidden: main.hidden, models: !outlet.hidden && outlet.childElementCount > 0, account: !account.hidden, scrollY: window.scrollY };
  }, OUTLET);
  const menuItem = async (page, name) => { await page.locator('.user-button').click(); await page.getByRole('menuitem', { name, exact: true }).click(); };
  await run('host → Models → Back: the host\'s main is hidden without its `hidden` being written; its place returns (here also by the browser\'s own restoration of a history entry: the two cases after this one hold the module\'s)', async ({ page, open }) => {
    await open(ROUTED, { steps: false, hash: '#/browse' });
    await page.evaluate(top => window.scrollTo(0, top), HOST_SCROLL);
    assert.deepEqual(await hostState(page), { hash: '#/browse', main: true, mainHidden: false, models: false, account: false, scrollY: HOST_SCROLL });
    await menuItem(page, 'Models');
    await view(page).locator('article.model-card').first().waitFor();
    assert.deepEqual(await hostState(page), { hash: '#models', main: false, mainHidden: false, models: true, account: false, scrollY: 0 });
    assert.deepEqual(await view(page).locator(':scope > .page.page-narrow > .page-head h1').allTextContents(), ['Models'], 'the routed view brings its page');
    await page.goBack();
    await page.waitForFunction(selector => document.querySelector(selector).hidden, OUTLET);
    assert.deepEqual(await hostState(page), { hash: '#/browse', main: true, mainHidden: false, models: false, account: false, scrollY: HOST_SCROLL });
    assert.deepEqual(await page.evaluate(() => window.__routes), [true, false]);
  });
  await run('the host\'s place returns by the module itself: after Back in a host that restores scroll positions itself (history.scrollRestoration manual)', async ({ page, open }) => {
    await open(ROUTED, { steps: false, hash: '#/browse' });
    await page.evaluate(top => { window.history.scrollRestoration = 'manual'; window.scrollTo(0, top); }, HOST_SCROLL);
    assert.equal((await hostState(page)).scrollY, HOST_SCROLL);
    await menuItem(page, 'Models');
    await view(page).locator('article.model-card').first().waitFor();
    assert.equal((await hostState(page)).scrollY, 0);
    await page.goBack();
    await page.waitForFunction(selector => document.querySelector(selector).hidden, OUTLET);
    assert.deepEqual(await hostState(page), { hash: '#/browse', main: true, mainHidden: false, models: false, account: false, scrollY: HOST_SCROLL });
  });
  await run('the host\'s place returns by the module itself: after leaving by a link of the host\'s navigation, which no browser restores', async ({ page, open }) => {
    await open(ROUTED, { steps: false, hash: '#/browse' });
    await page.evaluate(top => window.scrollTo(0, top), HOST_SCROLL);
    await menuItem(page, 'Models');
    await view(page).locator('article.model-card').first().waitFor();
    assert.equal((await hostState(page)).scrollY, 0);
    await page.locator('.nav a').nth(1).click();
    await page.waitForFunction(selector => document.querySelector(selector).hidden, OUTLET);
    assert.deepEqual(await hostState(page), { hash: '#/search', main: true, mainHidden: false, models: false, account: false, scrollY: HOST_SCROLL });
  });
  await run('Models → an account page → Back → Back: the right page each time, and the host\'s place at the end', async ({ page, open }) => {
    await open(ROUTED, { steps: false, hash: '#/browse' });
    await page.evaluate(top => window.scrollTo(0, top), HOST_SCROLL);
    await menuItem(page, 'Models');
    await view(page).locator('article.model-card').first().waitFor();
    await menuItem(page, 'Access tokens');
    await page.locator('[data-account-outlet] h1').first().waitFor();
    assert.deepEqual(await hostState(page), { hash: '#account/tokens', main: false, mainHidden: true, models: false, account: true, scrollY: 0 });
    await page.goBack();
    await view(page).locator('article.model-card').first().waitFor();
    assert.deepEqual(await hostState(page), { hash: '#models', main: false, mainHidden: false, models: true, account: false, scrollY: 0 });
    await page.goBack();
    await page.waitForFunction(selector => document.querySelector(selector).hidden, OUTLET);
    assert.deepEqual(await hostState(page), { hash: '#/browse', main: true, mainHidden: false, models: false, account: false, scrollY: HOST_SCROLL });
    // And forward again through both: each module shows its own page only.
    await page.goForward();
    await view(page).locator('article.model-card').first().waitFor();
    await page.goForward();
    await page.waitForFunction(selector => document.querySelector(selector).hidden && !document.querySelector('[data-account-outlet]').hidden, OUTLET);
    assert.deepEqual(await hostState(page), { hash: '#account/tokens', main: false, mainHidden: true, models: false, account: true, scrollY: 0 });
  });
  await run('an account request in flight holds the link to Models, as it holds every link', async ({ page, open }) => {
    await open(ROUTED, { steps: false, hash: '#account/tokens' });
    await button(page, 'New token').click();
    await page.getByLabel('Name', { exact: true }).fill('laptop-cli');
    await page.evaluate(() => { window.__accountFake.state.hold = 'POST /tokens'; });
    await button(page, 'Create token').click();
    await page.waitForFunction(() => window.__accountFake.state.pending.length === 1);
    await menuItem(page, 'Models');
    await page.getByText(HOLD_PREFIX, { exact: false }).first().waitFor();
    assert.deepEqual(await hostState(page), { hash: '#account/tokens', main: false, mainHidden: true, models: false, account: true, scrollY: 0 });
    assert.deepEqual([await asked(page), await page.evaluate(() => window.__routes)], [[], []], 'the view was not opened');
    await page.evaluate(() => window.__accountFake.state.release());
    await page.waitForFunction(() => window.__accountFake.state.pending.length === 0);
  });
  await run('an enrollment link opened while signed in: the account module keeps its landing shown whatever the fragment, and the view does not open beside it; it opens when the landing has ended', async ({ page, open }) => {
    await open(ROUTED, { steps: false, hash: `#account-enroll=${FAKE_ENROLLMENT_CODE}` });
    await page.locator('[data-account-outlet] form[data-view="enrollment"]').waitFor();
    assert.deepEqual(await hostState(page), { hash: '', main: false, mainHidden: true, models: false, account: true, scrollY: 0 });
    // The fragment becomes the view's; the case goes on when the page has handled the change.
    const goTo = hash => page.evaluate(target => new Promise(resolve => { window.addEventListener('hashchange', () => resolve(null), { once: true }); window.location.hash = target; }), hash);
    await goTo('#models');
    assert.deepEqual(await hostState(page), { hash: '#models', main: false, mainHidden: true, models: false, account: true, scrollY: 0 }, 'one panel: the landing');
    assert.deepEqual([await asked(page), await page.evaluate(() => window.__routes), await page.evaluate(() => document.querySelector('.app-shell').hasAttribute('data-models-open'))], [[], [], false]);
    // The account module hides its outlet when the landing ends. With the fragment still the view's, the view opens:
    // the module's own way out empties the fragment, so the case hides the outlet as that module does.
    await page.evaluate(() => { document.querySelector('[data-account-outlet]').hidden = true; });
    await view(page).locator('article.model-card').first().waitFor();
    assert.deepEqual([(await hostState(page)).models, await made(page, 'summary'), await page.evaluate(() => window.__routes)], [true, 1, [true]]);
    // And shown again, the view gives way.
    await page.evaluate(() => { document.querySelector('[data-account-outlet]').hidden = false; });
    await page.waitForFunction(selector => document.querySelector(selector).hidden, OUTLET);
    assert.deepEqual([(await hostState(page)).models, await page.evaluate(() => window.__routes)], [false, [true, false]]);
  });
  await run('the landing ended by redeeming the link, the fragment still #models: the page loads again as the account module has it, and shows the view', async ({ page, open, calls }) => {
    await open(ROUTED, { steps: false, hash: `#account-enroll=${FAKE_ENROLLMENT_CODE}` });
    await page.locator('[data-account-outlet] form[data-view="enrollment"]').waitFor();
    await page.evaluate(target => new Promise(resolve => { window.addEventListener('hashchange', () => resolve(null), { once: true }); window.location.hash = target; }), '#models');
    assert.deepEqual([(await hostState(page)).models, calls], [false, []]);
    await page.getByLabel('E-mail', { exact: true }).fill('carol@example.org');
    await page.getByLabel('Password', { exact: true }).fill('hunter2hunter2');
    await page.getByLabel('Enter the 6-digit code the app shows', { exact: true }).fill('731905');
    await button(page, 'Create account and sign in').click();
    await view(page).locator('article.model-card').first().waitFor();
    assert.deepEqual(await hostState(page), { hash: '#models', main: false, mainHidden: false, models: true, account: false, scrollY: 0 });
    assert.equal(calls[0], 'summary');
  });
  await run('a host that shows and hides elements of its own causes no request and no rendering of the view', async ({ page, open }) => {
    await page.clock.install({ time: START });
    await open(ROUTED, AS_DRAWN);
    await drawn(page);
    await watchRenders(page);
    // The requests are counted around the toggling in one turn of the page: its observers run in it, no timer does.
    const toggled = await page.evaluate(async () => {
      const filler = [...document.querySelectorAll('.host-filler > div')], menu = document.querySelector('.menu'), before = window.__modelsFake.calls.length;
      for (let turn = 0; turn < 50; turn++) { for (const node of filler) node.hidden = !node.hidden; menu.hidden = !menu.hidden; await Promise.resolve(); }
      return [filler.length > 0, window.__modelsFake.calls.length - before, window.__renders];
    });
    assert.deepEqual([toggled, (await hostState(page)).models], [[true, 0, 0], true]);
  });
  await run('signed out there is no outlet: nothing is asked or shown; when the host adds it, the view opens', async ({ page, open }) => {
    await page.clock.install({ time: START });
    await open('state-signed-out', { steps: false, hash: '#models' });
    assert.deepEqual([await page.locator(OUTLET).count(), await page.locator('[data-view="models"]').count()], [0, 0]);
    await page.clock.fastForward(PAST_EVERY_INTERVAL_MS);
    assert.deepEqual(await asked(page), []);
    await page.evaluate(() => { const outlet = document.createElement('div'); outlet.setAttribute('data-models-outlet', 'routed'); outlet.hidden = true; document.querySelector('[data-host-main]').after(outlet); });
    await view(page).locator('article.model-card').first().waitFor();
    assert.deepEqual([await made(page, 'summary'), await page.evaluate(() => window.__routes)], [1, [true]]);
  });
  await run('a host\'s mistakes are refused with their reason: two outlets, another kind of outlet, no data-app', async ({ page, open, errors }) => {
    await open('state-signed-out', { steps: false, hash: '#/browse' });
    const add = kind => page.evaluate(value => { const outlet = document.createElement('div'); outlet.setAttribute('data-models-outlet', value); outlet.hidden = true; document.querySelector('[data-host-main]').after(outlet); }, kind);
    // An error thrown in the page reaches the case a turn later: a bounded number of frames is waited for it.
    const REPORT_FRAMES = 60;
    const reported = async pattern => {
      for (let frame = 0; frame < REPORT_FRAMES && !errors.some(error => pattern.test(error)); frame++) await page.evaluate(() => new Promise(resolve => window.requestAnimationFrame(() => resolve(null))));
      assert.ok(errors.some(error => pattern.test(error)), `${pattern}: ${errors.join(' | ')}`);
      errors.length = 0;
    };
    await add('sideways');
    await reported(/\[data-models-outlet\] is "routed" or "embedded", not "sideways"/);
    await page.evaluate(selector => { document.querySelector(selector).remove(); }, OUTLET);
    await add('routed'); await add('routed');
    await reported(/A document has one \[data-models-outlet\], not 2/);
    await page.evaluate(selector => { for (const outlet of document.querySelectorAll(selector)) outlet.remove(); document.documentElement.removeAttribute('data-app'); }, OUTLET);
    errors.length = 0;
    await add('routed');
    await page.evaluate(() => { window.location.hash = '#models'; });
    await reported(/The Models view needs <html data-app>/);
    assert.deepEqual(await asked(page), []);
    await page.evaluate(selector => { document.querySelector(selector).remove(); document.documentElement.dataset.app = 'haystack'; }, OUTLET);
    errors.length = 0;
  });

  await run('an installation uses the document, window and fetch it is given and nothing else; dispose() ends it', async ({ page, open }) => {
    // A second installation in a frame of its own, beside the page's own, which stays idle on another fragment.
    await open(ROUTED, { steps: false, hash: '#/browse' });
    await page.evaluate(async summary => {
      const { installModelsUI } = await import('/models.js');
      const frame = document.createElement('iframe');
      frame.setAttribute('width', '900'); frame.setAttribute('height', '600'); frame.setAttribute('title', 'A second host');
      document.body.append(frame);
      const inner = frame.contentDocument;
      inner.documentElement.dataset.app = 'manure';
      const outlet = inner.createElement('div');
      outlet.setAttribute('data-models-outlet', 'embedded');
      inner.body.append(outlet);
      const calls = [];
      const { UEBA_MEDIA_TYPE, encodeModelsResponse } = await import('/models-ueba.js');
      const fetch = async input => {
        const path = String(input), status = path === '/api/models/v1' ? 200 : 503;
        calls.push(path);
        const value = status === 200 ? summary : { code: 'unavailable', message: 'outage' };
        return new Response(encodeModelsResponse(path, status, value), { status, headers: { 'Content-Type': UEBA_MEDIA_TYPE } });
      };
      window.__second = { handle: installModelsUI({ document: inner, window: frame.contentWindow, fetch }), calls, inner, outlet };
    }, examples['summary/declared']);
    await page.waitForFunction(() => window.__second.outlet.querySelector('[data-notice="history-unavailable"]') !== null);
    const shown = await page.evaluate(() => { const { inner, outlet, calls } = window.__second; return { calls, ownDocument: [...outlet.querySelectorAll('*')].every(node => node.ownerDocument === inner), cards: outlet.querySelectorAll('article.model-card').length, unit: outlet.querySelector('.index-figures').textContent.includes('artifacts'), outer: document.querySelectorAll('[data-view="models"]').length }; });
    assert.deepEqual(shown, { calls: ['/api/models/v1', '/api/models/v1/history/24h'], ownDocument: true, cards: 1, unit: true, outer: 0 });
    assert.deepEqual(await asked(page), [], 'the page\'s own installation asked nothing: the second used its own fetch');
    // Disposed, it has left its outlet and no longer follows its document.
    const after = await page.evaluate(async () => {
      const { handle, inner, outlet, calls } = window.__second;
      handle.dispose();
      const emptied = outlet.childElementCount;
      outlet.remove();
      const again = inner.createElement('div');
      again.setAttribute('data-models-outlet', 'embedded');
      inner.body.append(again);
      inner.dispatchEvent(new Event('visibilitychange'));
      // Two turns of the frame's rendering: an observer still connected would have opened the view by now.
      await new Promise(resolve => { const observer = new ResizeObserver(() => { observer.disconnect(); resolve(null); }); observer.observe(again); });
      return [emptied, again.childElementCount, calls.length];
    });
    assert.deepEqual(after, [0, 0, 2]);
  });

  // ---- One scenario as a dashboard's suite runs it against its server (tests/e2e/view.mjs) --------------------------
  await run('the scenario of the real dashboards, routed: open from the menu, the model, a range, an account page and back, leave', async ({ page, open, calls }) => {
    await page.clock.install({ time: START });
    await open(ROUTED, { steps: false, hash: '#/browse' });
    await answer(page, 'history/7d', { answer: examples['history/7d'] });
    await modelsViewFlow({ page, mode: 'routed', model: ROUTED_MODEL, requests: () => calls,
      open: () => menuItem(page, 'Models'), account: () => menuItem(page, 'Access tokens'), leave: () => page.locator('.nav a').first().click() });
  });
  await run('the scenario of the real dashboards, embedded: the model, a range, leave', async ({ page, open, calls }) => {
    await page.clock.install({ time: START });
    await page.goto(`${server.origin}/?scenario=chronicle-models&steps=0`);
    await page.waitForFunction(() => document.documentElement.dataset.harnessReady === 'true');
    await answer(page, 'history/7d', { answer: examples['history/7d'] });
    await modelsViewFlow({ page, mode: 'embedded', model: mock('chronicle-models').summary.embedding.manifest.details.name, requests: () => calls, account: null,
      open: async () => {}, leave: () => page.evaluate(() => { document.querySelector('[data-view="activity-models"]').remove(); }) });
  });

  // ---- Every scenario at every width, light and dark ------------------------------------------------------------------
  // The measures of tests/audit.js over what each scenario shows. The dark theme changes colours only; it is audited
  // for the same measures, since a colour that hides a box changes none of them and is for a person to see (README).
  // The mockups' vertical distances, read from their pages' measures (dev/mock/<page>.expected.json): between two blocks
  // of a part, between a part and the head of the next, and under the page head of a routed and of an embedded view.
  // Every scenario keeps them at every width, also where it shows a block that no page of the mockups draws.
  const drawnDistance = (name, upper, lower) => { const found = expectedOf(name).distances.filter(entry => entry[0] === upper && entry[1] === lower); assert.equal(found.length, 1, `${name}: ${upper} → ${lower}`); return found[0][2]; };
  const IN_A_PART = drawnDistance('haystack-models', 'head of In use', 'cards'), BETWEEN_PARTS = drawnDistance('haystack-models', 'cards', 'head of Index');
  const UNDER_PAGE_HEAD = { routed: drawnDistance('haystack-models', 'page head', 'head of In use'), embedded: drawnDistance('chronicle-models', 'page head', 'head of In use') };
  assert.ok(IN_A_PART > 0 && BETWEEN_PARTS > IN_A_PART, 'the mockups\' distances were read');
  for (const name of [...SCENARIOS.keys()].filter(key => SCENARIOS.get(key).outlet)) {
    await run(`scenario ${name}: nothing below 12 px, cut off, overlapping or outside its box, and no sideways scrolling, at 1440, 1024 and 390 px, light and dark; and with every "Data" open, no header and no cell of a table is wider than its box`, async ({ page, open }) => {
      await open(name, AS_DRAWN);
      const charts = await view(page).locator('svg.chart').count();
      const cutInData = [];
      for (const size of [WIDE, MIDDLE, PHONE]) {
        await page.setViewportSize(size);
        if (charts > 0) await drawn(page);
        for (const theme of ['light', 'dark']) {
          await page.evaluate(value => { document.documentElement.dataset.theme = value; }, theme);
          const { findings, facts } = await audit(page);
          assert.deepEqual(findings, [], `${name} at ${size.width} px, ${theme}`);
          assert.deepEqual(await page.evaluate(() => [document.documentElement.scrollWidth <= window.innerWidth, getComputedStyle(document.documentElement).colorScheme]), [true, theme], `${name} at ${size.width} px`);
          if (charts > 0) assert.deepEqual(facts.chartScale, ['1.000'], `${name} at ${size.width} px: a unit of a chart is a pixel`);
        }
        const mode = await view(page).getAttribute('data-models-outlet');
        const distances = await page.evaluate(measureDistances);
        assert.deepEqual(distances.map(entry => `${entry[0]} → ${entry[1]}: ${entry[2]}`),
          distances.map(entry => `${entry[0]} → ${entry[1]}: ${entry[0] === 'page head' ? UNDER_PAGE_HEAD[mode] : entry[1].startsWith('head of ') ? BETWEEN_PARTS : IN_A_PART}`), `${name} at ${size.width} px: the distances between the view's blocks`);
        await assertNoInlineStyle(page, `${name} at ${size.width} px`);
        // The tables "Data" are there only while their disclosures are open: the audit above does not see them.
        await setData(page, true);
        cutInData.push(...(await page.evaluate(auditView, name === ALL_COLUMNS || name === FIVE_COLUMNS ? undefined : 'tables')).findings.map(finding => `${size.width} px: ${finding}`));
        await setData(page, false);
      }
      assert.deepEqual(cutInData, [], `${name}, with every "Data" open`);
    });
  }
  await run('narrow: charts in one column, tiles three and then two a row, tables stacked under their captions', async ({ page, open }) => {
    await open('manure-models', AS_DRAWN);
    await drawn(page);
    const shape = async () => { const { facts } = await audit(page); return [facts.chartLefts, facts.tileTops]; };
    assert.deepEqual(await shape(), [2, 1]);
    await page.setViewportSize(MIDDLE); await drawn(page);
    assert.deepEqual(await shape(), [1, 2], 'from 1100 px down: one column of charts, tiles three a row');
    await page.setViewportSize(PHONE); await drawn(page);
    assert.deepEqual(await shape(), [1, 3], 'from 720 px down: tiles two a row');
    const stacked = await view(page).locator('.earlier-table tbody td, [data-chart-data="latency"] tbody tr[data-recorded="true"] td').evaluateAll(cells => cells.every(cell => getComputedStyle(cell).display !== 'table-cell' && getComputedStyle(cell, '::before').content === `"${cell.dataset.label}" / ""`));
    assert.equal(stacked, true, 'each cell under its caption, which is no content of its own for assistive technology');
    assert.equal(await view(page).locator('.earlier-table thead').evaluate(head => getComputedStyle(head).display === 'none' || head.getBoundingClientRect().height <= 1), true, 'the header row is not drawn twice');
  });

  // ---- UX-JIT (shared/ui-web/tests/layout-quiescence.mjs) -------------------------------------------------------------
  // With scrollbars that take space, at 100 % and 125 % display scaling, the view settles around the window height
  // where the document starts to scroll: a chart is drawn for its measured width, and that width must not depend on
  // the scrollbar its own height brings.
  const LAYOUT_WIDTH = 1440, LAYOUT_LOAD_HEIGHT = 900, LAYOUT_VIEWS = ['haystack-models', 'chronicle-models', 'blabber-models-empty'];
  const layoutBrowsers = await Promise.all(LAYOUT_SCALES.map(scale => launchWithScrollbars(chromium, scale, { executablePath: undefined, args: [] })));
  try {
    const outcomes = await Promise.allSettled(LAYOUT_SCALES.flatMap((scale, index) => LAYOUT_VIEWS.map(async name => {
      const context = await layoutContext(layoutBrowsers[index], {}), page = await context.newPage(), errors = [];
      page.on('pageerror', error => errors.push(error.message));
      try {
        await resizeWindow(page, LAYOUT_WIDTH, LAYOUT_LOAD_HEIGHT);
        await page.goto(`${server.origin}/?scenario=${name}`);
        await page.waitForFunction(() => document.documentElement.dataset.harnessReady === 'true');
        await assertQuiescentAroundThreshold(page, `${name} at ${scale * 100} %`, { width: LAYOUT_WIDTH, scroller: null });
        assert.deepEqual(errors, []);
      } finally { await context.close(); }
    })));
    assert.deepEqual(outcomes.filter(outcome => outcome.status === 'rejected').map(outcome => outcome.reason.message), [], 'the view settles at every size');
    cases++; console.log('PASS models view: the view settles with space-taking scrollbars at 100 % and 125 % around its scroll threshold');
  } finally { await Promise.all(layoutBrowsers.map(item => item.close())); }

  if (cases === 0) throw new Error('No browser case ran');
  console.log(`PASS ${cases} models view browser cases`);
} finally { await browser.close(); await server.close(); }
