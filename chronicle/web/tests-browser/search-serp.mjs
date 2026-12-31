// Search view (redesign spec §3.1 Search, §8 checks 1–4, 7, 9): compact hits, expansion in place, infinite loading with an end
// marker, stale-while-editing, the authority fences of source reads and the session links. Behavioral-Active Blackbox / Good
// Communication: the real React app and production browser transport against a scripted Chronicle server (SearchFixture), not
// backend ranking or SQL. Every wait is for rendered state; page time moves only through the page clock.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { createServer } from 'vite';
import { chromium } from 'playwright-core';
import { SearchFixture, api } from './search-fixture.mjs';
import { SYNTAX_HELP, helpParagraphs, syntaxHelp } from './search-syntax-text.mjs';
import { bothHelp, legacyHelp, sharedHelp } from '../src/archive-reader-help.ts';
import { advanceClock, advanceClockUntil, retryBudgetMillis } from './fixture.mjs';
import { connectionConfig } from '../src/transport/types.ts';
if (!process.env.PLAYWRIGHT_BROWSERS_PATH) throw new Error('Provisioned browsers required; no downloads.');
const server = await createServer({ root: fileURLToPath(new URL('..', import.meta.url)), server: { host: '127.0.0.1', port: 0, watch: null }, logLevel: 'error' }); await server.listen();
const origin = `http://127.0.0.1:${server.httpServer.address().port}`, PAGE = 'tests-browser/goal50.html';
const browser = await chromium.launch({ headless: true }), results = [], errors = [], dialogs = [];
const SEARCH_TEXT = 'mode:semantic source', FIRST_BATCH = 10, TOTAL_ROWS = 23, MASTHEAD_HEIGHT = 48, SCROLL_TOLERANCE = 2, SCROLLED_TO = 1500, STICKY_SLACK = 40, HEAD_TAB_LIMIT = 40;
const TITLE = index => `Search conversation ${index}`;
// The bound of the candidates that a case's bounded result carries (the fixture's archiveSearchBound): a number of the
// case's own, which the page has from nowhere else, and the test of a text that shows it as a whole number.
const CANDIDATE_BOUND = 1373, SHOWS_BOUND = new RegExp(`(^|\\D)${CANDIDATE_BOUND}(\\D|$)`);
async function scene(configure, { width = 1440, height = 1000, theme = 'light', text = SEARCH_TEXT, probe = false } = {}) {
  const context = await browser.newContext({ viewport: { width, height }, colorScheme: theme }), page = await context.newPage(), fixture = new SearchFixture();
  page.setDefaultTimeout(10_000); page.on('pageerror', error => errors.push(error.message)); page.on('dialog', dialog => { dialogs.push(dialog.type()); void dialog.dismiss(); });
  if (configure) configure(fixture);
  await page.clock.install(); await fixture.install(page);
  // probe: counts the WebSocket messages the page received (installed after the fixture's routing, which replaces
  // WebSocket; its listener runs before the app's), so that a case can wait
  // until a released reply has been delivered.
  if (probe) await page.addInitScript(() => { const Native = window.WebSocket; window.__inbound = 0; window.WebSocket = class extends Native { constructor(...args) { super(...args); this.addEventListener('message', () => { window.__inbound++; }); } }; });
  await page.goto(`${origin}/${PAGE}`);
  await searchMain(page).waitFor();
  if (text !== null) await input(page).fill(text);
  return { context, page, fixture };
}
const calls = (fixture, Type) => fixture.calls.filter(call => call.operation instanceof Type).map(call => call.operation);
const searchMain = page => page.getByRole('main', { name: 'Search', exact: true });
const sessionMain = page => page.getByRole('main', { name: 'Session', exact: true });
const inbound = page => page.evaluate(() => window.__inbound);
// Lets the page run its queued tasks (the delivered reply's handlers, renders, effects) without advancing the page clock.
const quiesce = page => page.evaluate(rounds => new Promise(resolve => { const channel = new MessageChannel(); let left = rounds; channel.port1.onmessage = () => { if (--left === 0) resolve(); else channel.port2.postMessage(0); }; channel.port2.postMessage(0); }), 20);
// Transcript, outline and Find of the session page, anywhere in the document.
const SOURCE_CONTENT = '[data-message-id], [data-passage-id], [role="search"][aria-label="Find in selected history"], [aria-label="Matching messages"]';
const sourceText = session => session.evaluate(element => element.innerHTML.includes('Literal archived text') || element.innerHTML.includes('continued source'));
const input = page => searchMain(page).getByRole('combobox', { name: 'Search conversations', exact: true });
const submit = page => searchMain(page).getByRole('button', { name: 'Search', exact: true }).click();
// Scoped to the Search landmark: the retained Archive's table rows carry data-row-id too.
const rows = page => searchMain(page).locator('[data-row-id]');
const hits = scope => scope.locator('[data-hit="match"]');
const hitGroups = scope => scope.locator('[data-match-kind]');
const bar = page => page.locator('[data-view-bar]');
const presentation = page => bar(page).getByRole('group', { name: 'Presentation', exact: true });
const link = (scope, name) => scope.getByRole('link', { name, exact: true });
async function ready(page) { await hits(page).first().waitFor(); }
// The panel "How these results were found" of the result on the page, opened, read and closed: the entries of its list in
// their order, each as its value (`values`; the first says the order, the second the retrieval) and the term that stands
// before that value (`terms`), and its paragraph.
async function resultsInfo(page) {
  await bar(page).getByRole('button', { name: 'How these results were found', exact: true }).click();
  const panel = page.getByRole('dialog', { name: 'How these results were found', exact: true }); await panel.locator('dl').waitFor();
  const entries = await panel.locator('dl').evaluate(list => { let term = null; return [...list.children].flatMap(item => { if (item.tagName === 'DT') { term = item.textContent; return []; } return [{ term, value: item.textContent }]; }); });
  const shown = { terms: entries.map(entry => entry.term), values: entries.map(entry => entry.value), paragraph: await panel.locator('p').textContent() };
  await page.keyboard.press('Escape'); return shown;
}
async function barText(page, expected) {
  await page.waitForFunction(text => document.querySelector('[data-view-bar] [role="status"]')?.textContent === text, expected);
}
async function loadRows(page, count) {
  while (await rows(page).count() < count && await page.locator('[data-list-foot="end"]').count() === 0) {
    const before = await rows(page).count();
    await page.evaluate(() => window.scrollTo(0, document.documentElement.scrollHeight));
    await page.waitForFunction(n => document.querySelectorAll('[data-row-id]').length > n || document.querySelector('[data-list-foot="end"]') !== null, before);
  }
}
const loadAll = page => loadRows(page, Number.POSITIVE_INFINITY);
const expand = row => row.getByRole('button', { name: 'Context', exact: true }).click();
// What Tab reaches from the query field while the focus stays in the head of Search (its query bar, its bar and its shortcut
// row): each control's name, its part of the head and its box. The last entry is the first control beyond the head.
async function tabThroughHead(page) {
  const focused = () => page.evaluate(() => {
    const element = document.activeElement, box = element.getBoundingClientRect(), head = { 'query bar': '.querybar', bar: '[data-view-bar]', 'shortcut row': '.filterbar' };
    const part = Object.keys(head).find(name => element.closest(`main[aria-label="Search"] ${head[name]}`) !== null) ?? null;
    return { name: element.getAttribute('aria-label') ?? element.textContent.trim(), part, left: box.left, right: box.right, top: box.top, bottom: box.bottom };
  });
  await input(page).focus();
  const stops = [await focused()];
  while (stops.at(-1).part !== null && stops.length <= HEAD_TAB_LIMIT) { await page.keyboard.press('Tab'); stops.push(await focused()); }
  return stops;
}
const scrollers = page => page.evaluate(() => [...document.querySelectorAll('body *')].filter(element => {
  const style = getComputedStyle(element);
  return /(auto|scroll)/.test(style.overflowY) && element.scrollHeight > element.clientHeight + 1 && element.getBoundingClientRect().height > 0;
}).map(element => element.tagName));
const scrollAt = async (page, top) => { await page.evaluate(y => window.scrollTo(0, y), top); await page.waitForFunction(y => scrollY === y, top); };
function withSpan(result, span) {
  return result.with({ page: result.page.with({ rows: result.page.rows.slice(0, 1), total: 1n, nextCursor: undefined }), evidence: [result.evidence[0].with({ matches: [result.evidence[0].matches[0].with({ span })] })] });
}
function mixedPins(result) {
  return result.with({ evidence: result.evidence.map((evidence, index) => evidence.with({ matches: [evidence.matches[0], evidence.matches[1].with({ view: result.page.rows[index].head.view, kind: api.ArchiveMatchKind.Literal, operand: 'Separate', summary: undefined })] })) });
}
// A page as the server builds it for a hybrid word match (word-search specification R45, R59, R60): the row is matched
// in its published view, and the word's place comes first, of kind Literal and pinned to that view, before a semantic piece.
function wordPlace(result) {
  return result.with({ evidence: result.evidence.map((evidence, index) => evidence.with({ matches: [evidence.matches[1].with({ view: result.page.rows[index].publishedView, kind: api.ArchiveMatchKind.Literal, operand: 'Separate', summary: undefined }), evidence.matches[0]] })) });
}
// A page whose every place shows `operand`, as the server reports a term's text for each of the term's places.
const withOperand = (result, operand) => result.with({ evidence: result.evidence.map(evidence => evidence.with({ matches: evidence.matches.map(match => match.with({ operand })) })) });
// What a session link carries of its landing: the message, the Find text (null: Find does not start) and the matched bytes.
const landingOf = href => { const params = new URLSearchParams(href.slice(href.indexOf('?') + 1)); return { at: params.get('at'), find: params.get('find'), span: params.get('span') }; };
const denials = page => page.evaluate(() => window.__denials);
const watchDenials = page => page.evaluate(() => { window.__denials = []; document.addEventListener('chronicle:source-unavailable', event => window.__denials.push(event.detail)); });
const reportDenial = (page, detail) => page.evaluate(value => document.dispatchEvent(new CustomEvent('chronicle:source-unavailable', { detail: value })), detail);
const pinOf = view => ({ revision: view.revision, generationId: view.generationId ?? null });
const sessionPinOf = (page, href) => page.evaluate(async hash => {
  const { parseFragment, sessionPlaceOf } = await import('/src/router.ts'), fragment = parseFragment(hash);
  return sessionPlaceOf(fragment.route).pin;
}, href);
async function group(name, body) {
  if (process.env.CHRONICLE_SEARCH_CASE !== undefined && !name.includes(process.env.CHRONICLE_SEARCH_CASE)) return;
  await body(); results.push(name); console.log(`PASS search: ${name}`); }
try {
  await group('infinite loading appends cursor batches without duplicates, in server order, and ends with a marker; the query construction is explicit and unchanged', async () => {
    const { page, fixture, context } = await scene();
    assert.equal(await page.locator('[data-state="intro"]').count(), 1, 'first render explains Search');
    assert.equal(calls(fixture, api.Operation_ArchiveSearch).length, 0);
    await submit(page); await ready(page);
    assert.equal(await rows(page).count(), FIRST_BATCH); await barText(page, `${TOTAL_ROWS} conversations · ${FIRST_BATCH} loaded`);
    await loadAll(page);
    const ids = await rows(page).evaluateAll(elements => elements.map(element => element.dataset.rowId)), titles = await rows(page).evaluateAll(elements => elements.map(element => element.querySelector('h2').textContent));
    assert.equal(ids.length, TOTAL_ROWS); assert.equal(new Set(ids).size, TOTAL_ROWS, 'no duplicates across appended pages');
    assert.deepEqual(titles, Array.from({ length: TOTAL_ROWS }, (_, index) => TITLE(index + 1)), 'server order is kept');
    await barText(page, `${TOTAL_ROWS} conversations · ${TOTAL_ROWS} loaded`);
    assert.equal(await page.locator('[data-list-foot="end"]').textContent(), `End of results · ${TOTAL_ROWS} conversations`);
    const queries = calls(fixture, api.Operation_ArchiveSearch).map(operation => operation.query);
    assert.deepEqual(queries.map(query => query.cursor), [undefined, '10', '20']);
    for (const query of queries) { assert.equal(query.expression, SEARCH_TEXT); assert.equal(query.limit, 10); assert.equal(query.sort, api.ArchiveSort.LastTimestamp); assert.equal(query.direction, api.SortDirection.Desc); assert.equal(query.preferRelevance, true); }
    assert.equal(await page.getByRole('button', { name: /Result page|Source span|Load more/ }).count(), 0, 'no numbered pages, no numbered spans, no load-more button');
    assert.equal(await page.getByRole('navigation', { name: /Result pages|Source spans/ }).count(), 0);
    await context.close();
  });
  await group('a page that adds no new conversation does not stall loading: the next cursor is requested and the list ends with its marker', async () => {
    let first, answered = 0;
    const { page, fixture, context } = await scene(f => { f.archiveSearchTransform = result => {
      answered++; if (answered === 1) { first = result; return result; }
      return answered === 2 ? result.with({ page: result.page.with({ rows: first.page.rows }), evidence: first.evidence }) : result;
    }; });
    await submit(page); await ready(page);
    await page.evaluate(() => window.scrollTo(0, document.documentElement.scrollHeight));
    await page.locator('[data-list-foot="end"]').waitFor();
    assert.deepEqual(calls(fixture, api.Operation_ArchiveSearch).map(operation => operation.query.cursor), [undefined, '10', '20'], 'the duplicate-only page was followed by the next cursor without further scrolling');
    assert.equal(await rows(page).count(), TOTAL_ROWS - FIRST_BATCH, 'the first batch plus the third page; the repeated conversations are not listed twice');
    await context.close();
  });
  await group('a failed append keeps the loaded rows and offers Retry; Retry continues from the same cursor', async () => {
    const { page, fixture, context } = await scene();
    await submit(page); await ready(page); fixture.archiveSearchFailure = 'unavailable';
    await page.evaluate(() => window.scrollTo(0, document.documentElement.scrollHeight));
    const notice = searchMain(page).getByRole('alert').filter({ hasText: 'Could not load more results' }); await notice.waitFor();
    assert.equal(await rows(page).count(), FIRST_BATCH); await barText(page, `${TOTAL_ROWS} conversations · ${FIRST_BATCH} loaded`);
    assert.equal(await page.locator('[data-list-foot="end"]').count(), 0);
    const attempts = calls(fixture, api.Operation_ArchiveSearch).length; await advanceClock(page, 5000);
    assert.equal(calls(fixture, api.Operation_ArchiveSearch).length, attempts, 'a failed append is not retried automatically');
    fixture.archiveSearchFailure = null; await notice.getByRole('button', { name: 'Retry', exact: true }).click();
    await page.waitForFunction(count => document.querySelectorAll('[data-row-id]').length > count, FIRST_BATCH);
    assert.deepEqual(calls(fixture, api.Operation_ArchiveSearch).map(operation => operation.query.cursor).slice(0, 3), [undefined, '10', '10']);
    await loadAll(page); assert.equal(await rows(page).count(), TOTAL_ROWS); await context.close();
  });
  await group('the document is the only vertical scroller; the query bar and the counter stick together under the masthead', async () => {
    const { page, context } = await scene();
    await submit(page); await ready(page); await loadAll(page);
    assert.deepEqual(await scrollers(page), [], 'no nested scroller');
    assert.equal(await page.evaluate(() => document.scrollingElement.scrollHeight > innerHeight), true);
    await scrollAt(page, SCROLLED_TO);
    const masthead = await page.getByRole('banner').boundingBox(), field = await input(page).boundingBox(), counter = await bar(page).boundingBox();
    assert.equal(Math.round(masthead.height), MASTHEAD_HEIGHT);
    assert.ok(field.y >= MASTHEAD_HEIGHT && field.y < MASTHEAD_HEIGHT + STICKY_SLACK, `the query field stays under the masthead (${field.y})`);
    assert.ok(counter.y >= MASTHEAD_HEIGHT && counter.y < MASTHEAD_HEIGHT + STICKY_SLACK, 'the counter stays under the masthead');
    assert.ok(field.x + field.width <= counter.x, 'query bar and counter do not overlap'); assert.ok(Math.abs(field.y + field.height / 2 - (counter.y + counter.height / 2)) < STICKY_SLACK, 'one row');
    const group = await presentation(page).boundingBox(); assert.ok(group.x >= counter.x && group.x + group.width <= counter.x + counter.width && group.y >= counter.y && group.y + group.height <= counter.y + counter.height, 'the presentation switch lies inside the bar, in the same row');
    await barText(page, `${TOTAL_ROWS} conversations · ${TOTAL_ROWS} loaded`); await context.close();
  });
  await group('loaded rows, scroll and the opener survive a session round trip and a tab round trip; reload restores the query', async () => {
    const { page, fixture, context } = await scene();
    await submit(page); await ready(page); await loadRows(page, 2 * FIRST_BATCH); await scrollAt(page, SCROLLED_TO);
    const reads = calls(fixture, api.Operation_ArchiveSearch).length;
    const opener = await page.evaluate(() => {
      const links = [...document.querySelectorAll('[data-focus-key^="open:"]')].filter(element => { const rect = element.getBoundingClientRect(); return rect.top > 200 && rect.bottom < innerHeight; });
      return { key: links[0].dataset.focusKey, id: links[0].closest('[data-row-id]').dataset.rowId };
    });
    // The session page runs the Find text once and then drops it from its address: the link itself carries it.
    assert.match(await page.locator(`[data-focus-key="${opener.key}"]`).getAttribute('href'), /\?at=m65&find=source&gen=[^&]+&rev=\d+&span=\d+-\d+$/, 'Open at first match carries message, Find text, generation, revision and the matched bytes');
    await page.locator(`[data-focus-key="${opener.key}"]`).click();
    await page.waitForFunction(id => location.hash.startsWith(`#/session/${id}?`), opener.id);
    await page.goBack(); await searchMain(page).waitFor();
    assert.equal(await rows(page).count(), 2 * FIRST_BATCH, 'the loaded batches survive');
    await page.waitForFunction(([top, tolerance]) => Math.abs(scrollY - top) <= tolerance, [SCROLLED_TO, SCROLL_TOLERANCE]);
    await page.waitForFunction(key => document.activeElement?.dataset.focusKey === key, opener.key);
    assert.equal(calls(fixture, api.Operation_ArchiveSearch).length, reads, 'returning reads nothing again');
    await page.getByRole('navigation', { name: 'Main navigation', exact: true }).getByRole('link', { name: 'Archive', exact: true }).click(); await page.getByRole('main', { name: 'Archive', exact: true }).waitFor();
    await page.getByRole('navigation', { name: 'Main navigation', exact: true }).getByRole('link', { name: 'Search', exact: true }).click(); await searchMain(page).waitFor();
    assert.equal(await rows(page).count(), 2 * FIRST_BATCH); assert.equal(await input(page).inputValue(), SEARCH_TEXT);
    await page.waitForFunction(([top, tolerance]) => Math.abs(scrollY - top) <= tolerance, [SCROLLED_TO, SCROLL_TOLERANCE]);
    assert.equal(calls(fixture, api.Operation_ArchiveSearch).length, reads);
    await page.reload(); await searchMain(page).waitFor(); await ready(page);
    assert.equal(await input(page).inputValue(), SEARCH_TEXT); assert.equal(await rows(page).count(), FIRST_BATCH);
    assert.equal(calls(fixture, api.Operation_ArchiveSearch).length, reads + 1); assert.equal(calls(fixture, api.Operation_ArchiveSearch).at(-1).query.expression, SEARCH_TEXT);
    await context.close();
  });
  await group('shared full Archive expressions, mode directives and cursor batches remain explicitly submitted', async () => {
    const { page, fixture, context } = await scene();
    assert.equal(calls(fixture, api.Operation_ArchiveSearch).length, 0);
    await page.keyboard.press('Control+k'); assert.equal(await input(page).evaluate(element => element === document.activeElement), true);
    const expression = 'mode:lexical (project:"chronicle" OR project:"other") AND NOT tag:"archived" AND branch:"feature/x" AND user:"alice" AND producer:"pi" AND format:Pi AND model:"model" AND agent:subagent AND yolo-profile:"work" AND status:failed AND after:"2026-10-01" AND before:"2026-10-24" AND "source"';
    fixture.archiveSearchScope = api.ArchiveTextScope.ExactLexical;
    await input(page).fill(expression); await page.clock.runFor(1000);
    assert.equal(calls(fixture, api.Operation_ArchiveSearch).length, 0); await submit(page); await ready(page);
    const query = calls(fixture, api.Operation_ArchiveSearch).at(-1).query;
    assert.equal(query.expression, expression); assert.equal(query.limit, 10); assert.equal(query.cursor, undefined); assert.equal(query.preferRelevance, true);
    await barText(page, `${TOTAL_ROWS} conversations · ${FIRST_BATCH} loaded`);
    await bar(page).getByRole('button', { name: 'How these results were found', exact: true }).click();
    const info = page.getByRole('dialog', { name: 'How these results were found', exact: true }); await info.getByText('exact lexical and metadata').waitFor();
    assert.equal(await info.getByText('Candidates', { exact: true }).count(), 0, 'exact lexical retrieval has no candidate bound'); await page.keyboard.press('Escape');
    await loadRows(page, 2 * FIRST_BATCH); assert.equal(calls(fixture, api.Operation_ArchiveSearch).at(-1).query.cursor, '10');
    for (const value of ['mode:lexical changed', '(tag:"architecture" OR tag:"migration") AND NOT producer:"codex"', 'after:"2026-10-02" before:"2026-10-25"']) {
      const before = calls(fixture, api.Operation_ArchiveSearch).length;
      await input(page).fill(value); await page.clock.runFor(1000); assert.equal(calls(fixture, api.Operation_ArchiveSearch).length, before);
      await submit(page); await ready(page); await barText(page, `${TOTAL_ROWS} conversations · ${FIRST_BATCH} loaded`);
      const last = calls(fixture, api.Operation_ArchiveSearch).at(-1).query; assert.equal(last.expression, value); assert.equal(last.cursor, undefined);
    }
    for (const mode of ['semantic', 'hybrid']) {
      fixture.archiveSearchScope = api.ArchiveTextScope.BoundedCandidateSets; fixture.archiveSearchBound = CANDIDATE_BOUND; fixture.archiveSearchCount = mode === 'semantic' ? 12 : 1003;
      await input(page).fill(`mode:${mode} source`); await submit(page); await ready(page);
      await barText(page, `${fixture.archiveSearchCount} conversations · ${FIRST_BATCH} loaded`);
      const found = await resultsInfo(page);
      assert.equal(found.values.filter(value => SHOWS_BOUND.test(value)).length, 1, `mode ${mode}: after an exact result the panel of a bounded one has the entry of its bound again`);
      assert.match(found.paragraph, SHOWS_BOUND, `mode ${mode}: and its paragraph shows that bound`);
      if (mode === 'semantic') { await loadAll(page); assert.equal(await rows(page).count(), 12); assert.equal(await page.locator('[data-list-foot="end"]').textContent(), 'End of results · 12 conversations'); }
      else assert.equal(await page.locator('[data-list-foot="end"]').count(), 0, 'a long list is not at its end');
    }
    assert.equal(calls(fixture, api.Operation_Search).length, 0, 'The full DSL never falls back to the narrower MCP Search operation');
    await page.getByRole('navigation', { name: 'Main navigation', exact: true }).getByRole('link', { name: 'Archive', exact: true }).click(); await page.getByRole('main', { name: 'Archive', exact: true }).waitFor();
    assert.equal(await page.getByRole('main', { name: 'Archive', exact: true }).getByRole('combobox', { name: 'Search conversations', exact: true }).inputValue(), '');
    await context.close();
  });
  await group('editing keeps the previous results dimmed and labelled until the query is submitted', async () => {
    const { page, fixture, context } = await scene();
    await submit(page); await ready(page); const list = page.locator('[data-list="results"]');
    assert.equal(await list.getAttribute('data-state'), 'current');
    await input(page).fill(`${SEARCH_TEXT} more`);
    await barText(page, 'Query edited · Enter to update'); assert.equal(await list.getAttribute('data-state'), 'stale'); assert.equal(await rows(page).count(), FIRST_BATCH);
    await page.clock.runFor(1000); assert.equal(calls(fixture, api.Operation_ArchiveSearch).length, 1, 'typing alone submits nothing');
    await input(page).fill(SEARCH_TEXT); await barText(page, `${TOTAL_ROWS} conversations · ${FIRST_BATCH} loaded`); assert.equal(await list.getAttribute('data-state'), 'current');
    await input(page).fill(`${SEARCH_TEXT} more`); await input(page).press('Enter'); await page.waitForFunction(() => document.querySelector('[data-list="results"]')?.dataset.state === 'current');
    assert.equal(calls(fixture, api.Operation_ArchiveSearch).at(-1).query.expression, `${SEARCH_TEXT} more`); await context.close();
  });
  await group('first render offers example queries that run when chosen', async () => {
    const { page, fixture, context } = await scene(undefined, { text: null });
    const example = 'tag:flaky after:2026-11-01'; await searchMain(page).getByRole('button', { name: example, exact: true }).click(); await ready(page);
    assert.equal(await input(page).inputValue(), example); assert.equal(calls(fixture, api.Operation_ArchiveSearch)[0].query.expression, example);
    assert.equal(await page.locator('[data-state="intro"]').count(), 0); await context.close();
  });
  await group('shared authorized completion accepts a mode directive into the draft without executing Search', async () => {
    const { page, fixture, context } = await scene(f => { f.hintResult = query => new api.ExpressionHintsResult('synthetic-server-hash', new Date().toISOString(), 0, query.expression.length, query.expression === 'mode:' ? [new api.ExpressionHint(api.ExpressionHintKind.Value, 'mode:lexical', 'mode:lexical ', 13)] : [], false); });
    await input(page).fill('mode:'); await page.clock.runFor(251); await page.getByRole('option', { name: /mode:lexical/ }).waitFor(); await input(page).press('Enter');
    assert.equal(await input(page).inputValue(), 'mode:lexical '); await page.clock.runFor(1000); assert.equal(calls(fixture, api.Operation_ArchiveSearch).length, 0);
    assert.ok(calls(fixture, api.Operation_ExpressionHints).every(operation => operation.query.target instanceof api.ExpressionHintTarget_Archive));
    await submit(page); await ready(page); assert.equal(calls(fixture, api.Operation_ArchiveSearch)[0].query.expression, 'mode:lexical '); await context.close();
  });
  await group('shared field shortcuts preserve global mode and grouped Boolean body; clear is an edit, not an implicit Search', async () => {
    const { page, fixture, context } = await scene();
    await input(page).fill('mode:semantic (A OR B)'); await page.getByRole('button', { name: 'Add Tag filter', exact: true }).click();
    assert.equal(await input(page).inputValue(), 'mode:semantic ((A OR B)) AND tag:'); await input(page).press('End'); await input(page).pressSequentially('"architecture"'); await page.clock.runFor(1000);
    assert.equal(calls(fixture, api.Operation_ArchiveSearch).length, 0); await submit(page); await ready(page);
    assert.equal(calls(fixture, api.Operation_ArchiveSearch)[0].query.expression, 'mode:semantic ((A OR B)) AND tag:"architecture"');
    await page.getByRole('button', { name: 'Clear Search conversations', exact: true }).click(); await page.clock.runFor(1000);
    assert.equal(await input(page).inputValue(), ''); await barText(page, 'Query edited · Enter to update'); assert.equal(await rows(page).count(), FIRST_BATCH, 'the cleared query keeps its results, dimmed');
    assert.equal(calls(fixture, api.Operation_ArchiveSearch).length, 1); await context.close();
  });
  await group('a result card at the bound of 32 tags says "or more" after its count; a card below it shows the count as before', async () => {
    // The first card's row carries 32 tags (the bound: its conversation may have more), the second 31, the third 3.
    const numbered = count => Array.from({ length: count }, (_, index) => `tag-${String(index).padStart(2, '0')}`), counts = [32, 31, 3];
    const { page, context } = await scene(f => { f.archiveSearchTransform = result => result.with({ page: result.page.with({ rows: result.page.rows.map((row, index) => index < counts.length ? row.with({ tags: numbered(counts[index]) }) : row) }) }); });
    await submit(page); await ready(page);
    const crumb = index => rows(page).nth(index).locator('.result-crumb .chip').evaluateAll(items => items.map(item => [item.className, item.textContent]));
    const first = numbered(3).map(tag => ['chip chip-outline', tag]);
    assert.deepEqual(await crumb(0), [...first, ['chip chip-outline', '+29 or more']]);
    assert.deepEqual(await crumb(1), [...first, ['chip chip-outline', '+28']]);
    assert.deepEqual(await crumb(2), first);
    assert.equal(await rows(page).nth(1).locator('.result-crumb').evaluate(element => [...element.querySelectorAll('.chip')].map(item => item.outerHTML).join('')), `${numbered(3).map(tag => `<span class="chip chip-outline">${tag}</span>`).join('')}<span class="chip chip-outline">+28</span>`, 'below the bound: the markup of before');
    await context.close();
  });
  await group('metadata and negative criteria keep unindexed rows without fabricated snippets and link the explicit HEAD revision', async () => {
    const { page, fixture, context } = await scene(f => {
      f.archiveSearchScope = api.ArchiveTextScope.ExactLexical; f.archiveSearchRelevance = false;
      f.archiveSearchTransform = result => result.with({ page: result.page.with({ rows: result.page.rows.map(row => row.with({ head: row.head.with({ indexedRevision: undefined }), publishedView: undefined, matchedView: undefined })) }), evidence: result.evidence.map(evidence => evidence.with({ matches: [] })) });
    });
    await input(page).fill('project:"chronicle" AND NOT tag:"archived"'); await submit(page); await rows(page).first().waitFor();
    assert.equal(calls(fixture, api.Operation_ReadMessageContext).length, 0); assert.equal(await page.locator('[data-hit]').count(), 0);
    const first = rows(page).first(); assert.match(await first.textContent(), /not indexed.*No positive source spans/s);
    assert.equal(await first.getByRole('link', { name: 'Open at first match' }).count(), 0, 'nothing to open at without a match');
    assert.equal(await link(first, TITLE(1)).getAttribute('href'), `#/session/${fixture.session.id}?rev=${fixture.session.revision}`); await context.close();
  });
  await group('mixed HEAD literals and published semantic witnesses keep independent context reads and session links', async () => {
    const { page, fixture, context } = await scene(f => { f.archiveSearchTransform = mixedPins; }, { text: 'mode:semantic (source OR Separate)' });
    await submit(page); await ready(page);
    const first = rows(page).first();
    const literal = first.locator(`[data-match-kind="${api.ArchiveMatchKind.Literal}"]`), published = first.locator(`[data-match-kind="${api.ArchiveMatchKind.Semantic}"]`);
    await literal.locator('mark').first().waitFor(); assert.equal(await literal.locator('mark').first().textContent(), 'Separate ');
    const reads = calls(fixture, api.Operation_ReadMessageContext).filter(read => read.sessionId === fixture.session.id);
    assert.ok(reads.some(read => read.view.revision === fixture.session.revision && read.view.generationId === undefined), 'the literal witness is read at the HEAD pin');
    assert.ok(reads.some(read => read.view.revision === fixture.view.revision && read.view.generationId === fixture.view.generationId), 'the semantic witness is read at its published pin');
    assert.match(await hits(literal).getAttribute('href'), new RegExp(`\\?at=m66&find=Separate&rev=${fixture.session.revision}&span=0-9$`));
    assert.match(await hits(published).getAttribute('href'), new RegExp(`\\?at=m65&find=source&gen=${fixture.view.generationId}&rev=${fixture.view.revision}&span=0-21$`));
    assert.notEqual(fixture.session.revision, fixture.view.revision); await context.close();
  });
  await group('the place of a word in a published piece is a text match: its hint names it, its context is read at the published pin and its link lands on the span in the published view', async () => {
    const { page, fixture, context } = await scene(f => { f.archiveSearchTransform = wordPlace; }, { text: 'mode:semantic (source OR Separate)' });
    await submit(page); await ready(page);
    const first = rows(page).first(), word = first.locator(`[data-match-kind="${api.ArchiveMatchKind.Literal}"]`), piece = first.locator(`[data-match-kind="${api.ArchiveMatchKind.Semantic}"]`);
    await word.locator('mark').first().waitFor(); assert.equal(await word.locator('mark').first().textContent(), 'Separate ');
    assert.equal(await hits(word).getAttribute('title'), 'Text match for Separate'); assert.equal(await hits(piece).first().getAttribute('title'), 'Semantic match for source');
    const reads = calls(fixture, api.Operation_ReadMessageContext).filter(read => read.sessionId === fixture.session.id);
    assert.deepEqual(reads.map(read => [read.anchor.messageId, read.view.revision, read.view.generationId]).sort(), [['m65', fixture.view.revision, fixture.view.generationId], ['m66', fixture.view.revision, fixture.view.generationId]], 'both witnesses are read at the published pin, none at the HEAD');
    const landing = new RegExp(`\\?at=m66&find=Separate&gen=${fixture.view.generationId}&rev=${fixture.view.revision}&span=0-9$`);
    assert.match(await hits(word).getAttribute('href'), landing);
    assert.match(await link(first, TITLE(1)).getAttribute('href'), landing, 'the title lands on the first match of the matched view: the word');
    assert.match(await first.getByRole('link', { name: 'Open at first match' }).getAttribute('href'), landing);
    assert.deepEqual(await sessionPinOf(page, await hits(word).getAttribute('href')), pinOf(fixture.view));
    assert.notEqual(fixture.session.revision, fixture.view.revision); await context.close();
  });
  await group('session links keep the complete pin: published and archive-only views of one revision stay distinct and decode back', async () => {
    const { page, fixture, context } = await scene(f => { f.archiveSearchTransform = result => mixedPins(result.with({ page: result.page.with({ rows: result.page.rows.map(row => row.with({ head: row.head.with({ revision: 1, indexedRevision: 1, view: new api.ContentView(1, undefined) }) })) }) })); }, { text: 'mode:semantic (source OR Separate)' });
    await submit(page); await ready(page);
    const first = rows(page).first(), published = await hits(first.locator(`[data-match-kind="${api.ArchiveMatchKind.Semantic}"]`)).getAttribute('href'), archiveOnly = await hits(first.locator(`[data-match-kind="${api.ArchiveMatchKind.Literal}"]`)).getAttribute('href');
    assert.notEqual(published.replace(/at=[^&]*&find=[^&]*&/, ''), archiveOnly.replace(/at=[^&]*&find=[^&]*&/, ''), 'the same revision with and without a generation gives different links');
    assert.deepEqual(await sessionPinOf(page, published), pinOf(fixture.view)); assert.deepEqual(await sessionPinOf(page, archiveOnly), { revision: 1, generationId: null });
    assert.match(await link(first, TITLE(1)).getAttribute('href'), /\?at=m65&find=source&gen=[^&]+&rev=1&span=0-21$/, 'the title link keeps the published pin of its landing match'); await context.close();
  });
  await group('the Search syntax help\'s paragraphs read as the owner confirmed them, paragraph by paragraph and code span by code span; Search adds one paragraph of its own after them, the same before the first submit, with results and with a failure', async () => {
    const { page, fixture, context } = await scene();
    const help = searchMain(page).getByRole('button', { name: 'Search syntax', exact: true });
    // The open popover's paragraphs: the help's, and exactly one more, Search's note (Search.tsx, SYNTAX_NOTE), whose text is not compared.
    const paragraphs = async state => {
      await help.click(); const shown = await helpParagraphs(page); await page.keyboard.press('Escape');
      assert.equal(shown.length, SYNTAX_HELP.length + 1, `${state}: one paragraph after the help's`); assert.deepEqual(shown.slice(0, -1), SYNTAX_HELP, state);
      assert.notEqual(shown.at(-1).text.trim(), '', `${state}: the paragraph after the help's has text`);
      return shown;
    };
    assert.equal(await page.locator('[data-state="intro"]').count(), 1); const first = await paragraphs('before the first submit');
    await submit(page); await ready(page);
    assert.deepEqual(await paragraphs('with results'), first, 'with results the paragraphs are those of before the first submit');
    fixture.archiveSearchFailure = 'unavailable'; await submit(page); await searchMain(page).getByRole('alert').filter({ hasText: 'Search failed' }).waitFor();
    assert.deepEqual(await paragraphs('with a failure'), first, 'with a failure the paragraphs are those of before the first submit'); await context.close();
  });
  for (const [reader, definition] of [['legacy', legacyHelp], ['shared', sharedHelp], [undefined, bothHelp]]) await group(`the Search syntax help of Cards shows the rule of the reader the server named (${reader ?? 'none'}), before the first submit, both rules from a server that named none, and the replacement server's rule after a reconnect`, async () => {
    const { page, fixture, context } = await scene(f => { f.archiveReader = reader; });
    const help = searchMain(page).getByRole('button', { name: 'Search syntax', exact: true }), search = searchMain(page).getByRole('button', { name: 'Search', exact: true });
    const shows = async expected => {
      await help.click(); const shown = await helpParagraphs(page); await page.keyboard.press('Escape');
      assert.deepEqual(shown.slice(0, -1), syntaxHelp(expected));
      assert.equal(shown.length, syntaxHelp(expected).length + 1, 'one paragraph after the help\'s');
    };
    await search.and(page.locator(':enabled')).waitFor(); await shows(definition);
    const [replacement, replacementHelp] = reader === 'shared' ? ['legacy', legacyHelp] : ['shared', sharedHelp];
    // The shell shows no view while there is no live channel (it reads the session again): the reconnect to a server that serves the other reader is
    // the interval to observe, once the replacement socket is open and the view is back.
    const sockets = fixture.sockets.length; fixture.archiveReader = replacement; fixture.restart();
    await advanceClockUntil(page, async () => fixture.sockets.length > sockets && await search.count() === 1 && await search.isEnabled(), retryBudgetMillis(connectionConfig), 'Cards is live again after the reconnect');
    await shows(replacementHelp); await context.close();
  });
  await group('the panel of how results were found tells a bounded result ordered by relevance from an exact one ordered by last activity, and shows the bound that the bounded result carries, in its list and in its paragraph and nowhere for the exact one', async () => {
    const shownFor = async configure => { const { page, context } = await scene(configure); await submit(page); await ready(page); const shown = await resultsInfo(page); await context.close(); return shown; };
    const bounded = await shownFor(f => { f.archiveSearchBound = CANDIDATE_BOUND; });
    const exact = await shownFor(f => { f.archiveSearchScope = api.ArchiveTextScope.ExactLexical; f.archiveSearchRelevance = false; });
    // Which word the page chooses for which state. The two results differ in both members, so the two entries differ; and
    // each entry holds the one word that tells its state from the other: four copies of words of Search.tsx (ResultsInfo),
    // which gives an entry no attribute of its state.
    const [order, retrieval] = bounded.values, [exactOrder, exactRetrieval] = exact.values;
    assert.notEqual(order, exactOrder, 'the order'); assert.match(order, /relevance/); assert.match(exactOrder, /activity/);
    assert.notEqual(retrieval, exactRetrieval, 'the retrieval'); assert.match(retrieval, /semantic/); assert.match(exactRetrieval, /exact/);
    // The bounded result has one entry more, and exactly one of its entries shows the bound that the result carries. That
    // entry is one that the exact result has not: its term is not among the exact result's terms. No label is copied, and
    // the terms of the other entries are not compared. The bounded result's paragraph shows the bound too; nothing of
    // the exact result shows it.
    const showing = bounded.values.flatMap((value, index) => SHOWS_BOUND.test(value) ? [index] : []);
    assert.equal(bounded.values.length, exact.values.length + 1, 'the bounded result has one entry more');
    assert.equal(showing.length, 1, 'one entry of the bounded result shows its bound');
    assert.equal(exact.terms.includes(bounded.terms[showing[0]]), false, 'and that entry is one that the exact result has not: its term is not among the exact result\'s');
    assert.match(bounded.paragraph, SHOWS_BOUND, 'and so does its paragraph');
    assert.equal(exact.values.filter(value => SHOWS_BOUND.test(value)).length, 0, 'no entry of the exact result shows a bound'); assert.doesNotMatch(exact.paragraph, SHOWS_BOUND, 'nor does its paragraph');
  });
  await group('the tooltip of a match of a term of several words carries the term\'s whole text', async () => {
    const term = 'how the read budget of a search is charged';
    const { page, context } = await scene(f => { f.archiveSearchTransform = result => withOperand(wordPlace(result), term); }, { text: term });
    await submit(page); await ready(page);
    const first = rows(page).first(), word = first.locator(`[data-match-kind="${api.ArchiveMatchKind.Literal}"]`), piece = first.locator(`[data-match-kind="${api.ArchiveMatchKind.Semantic}"]`);
    await word.locator('mark').first().waitFor();
    assert.equal(await hits(word).getAttribute('title'), `Text match for ${term}`); assert.equal(await hits(piece).first().getAttribute('title'), `Semantic match for ${term}`);
    await context.close();
  });
  // The link of a match starts the conversation's Find only for an operand that is the text of a term of ONE item of
  // the submitted expression; otherwise it lands at the place (message and bytes) without Find. Each scene's server
  // reports `operand` for every place: the place of a word (m66, bytes 0 to 9) and a semantic piece (m65).
  for (const [name, expression, operand, find] of [
    ['one word', 'budget', 'budget', true],
    ['one quoted phrase', '"read budget"', 'read budget', true],
    ['two bare words', 'read budget', 'read budget', false],
    ['a AND b with the operand a', 'read AND budget', 'read', true],
    ['mode:lexical with two words', 'mode:lexical read budget', 'read', true],
    ['a term of one item beside a term of several items of the same text', '(read budget) OR "read budget"', 'read budget', true],
    ['an operand that the expression does not have at all', 'mode:semantic source', 'Separate', false],
    ['a word beside a field whose unquoted value is an Instant', 'budget after:2026-12-01T00:00:00Z', 'budget', true],
    ['a quoted phrase beside a field whose unquoted value has a colon', '"read budget" project:a:b', 'read budget', true],
    ['a word that holds an escaped quotation mark', String.raw`a\"b`, 'a"b', true],
    // Search by clauses reports a clause's text as the operand of its places: for `copper AND zinc` the operand `copper zinc`.
    ['texts joined by AND with the operand of their clause', 'copper AND zinc', 'copper zinc', false],
    ['texts joined by AND beside a quoted phrase of the joined text, with the operand of the clause', '"copper zinc" OR (copper AND zinc)', 'copper zinc', true],
    ['texts joined by AND with the operand of one of them', 'copper AND zinc', 'copper', true],
  ]) await group(`the link of a match, ${name}: ${find ? 'starts Find with the operand' : 'lands at the place without Find'}`, async () => {
    const { page, fixture, context } = await scene(f => { f.archiveSearchTransform = result => withOperand(wordPlace(result), operand); }, { text: expression });
    await submit(page); await ready(page);
    assert.equal(calls(fixture, api.Operation_ArchiveSearch)[0].query.expression, expression);
    const first = rows(page).first(), word = first.locator(`[data-match-kind="${api.ArchiveMatchKind.Literal}"]`), piece = first.locator(`[data-match-kind="${api.ArchiveMatchKind.Semantic}"]`);
    await word.locator('mark').first().waitFor();
    const expected = find ? operand : null, place = { at: 'm66', find: expected, span: '0-9' };
    assert.deepEqual(landingOf(await hits(word).getAttribute('href')), place, 'the place of the word');
    assert.deepEqual(landingOf(await link(first, TITLE(1)).getAttribute('href')), place, 'the title');
    assert.deepEqual(landingOf(await first.getByRole('link', { name: 'Open at first match' }).getAttribute('href')), place, 'Open at first match');
    const semantic = landingOf(await hits(piece).first().getAttribute('href'));
    assert.deepEqual([semantic.at, semantic.find], ['m65', expected], 'the semantic piece');
    // The pin of the view is carried whether or not Find starts.
    assert.deepEqual(await sessionPinOf(page, await hits(word).getAttribute('href')), pinOf(fixture.view));
    await context.close();
  });
  await group('a result card is rendered as it was before the texts of terms: its markup, byte for byte', async () => {
    const { page, context } = await scene(); await submit(page); await ready(page);
    const first = rows(page).first(); await first.locator('mark').first().waitFor();
    await page.waitForFunction(() => document.querySelector('[data-view="search"] [data-row-id]').querySelectorAll('[aria-busy="true"], .hit-loading').length === 0);
    assert.equal(`${await first.evaluate(element => element.outerHTML)}\n`, readFileSync(new URL('./golden/search-result-card.html', import.meta.url), 'utf8'));
    await context.close();
  });
  await group('expanded hits show the messages between non-adjacent matches', async () => {
    const { page, context } = await scene(f => { f.archiveSearchTransform = result => result.with({ evidence: result.evidence.map(evidence => evidence.with({ matches: [evidence.matches[0], evidence.matches[1].with({ span: new api.Span('m80', 0, 3) })] })) }); });
    await submit(page); await ready(page); const first = rows(page).first();
    assert.equal(await first.getByText(/messages between/).count(), 0, 'collapsed results show no gap'); await expand(first);
    await first.getByText('⋯ 14 messages between', { exact: true }).waitFor(); await context.close();
  });
  await group('large Archive totals retain exact decimal digits rather than legacy i32 or ANN-window caps', async () => {
    const { page, context } = await scene(f => { f.archiveSearchTransform = result => result.with({ page: result.page.with({ total: 9007199254740993n }) }); });
    await submit(page); await ready(page); await barText(page, `9007199254740993 conversations · ${FIRST_BATCH} loaded`); await context.close();
  });
  await group('malformed evidence identity fails at the result boundary before any source read', async () => {
    const { page, fixture, context } = await scene(f => { f.archiveSearchTransform = result => result.with({ evidence: [result.evidence[0].with({ sessionId: '00000000-0000-4000-8000-000000099999' }), ...result.evidence.slice(1)] }); });
    await submit(page); await searchMain(page).getByRole('alert').filter({ hasText: 'source identity' }).waitFor(); assert.equal(await rows(page).count(), 0);
    assert.equal(calls(fixture, api.Operation_ReadMessageContext).length, 0); assert.equal(calls(fixture, api.Operation_Search).length, 0); await context.close();
  });
  for (const failure of ['invalid', 'unavailable']) await group(`expression ${failure} is shown without client rewriting or legacy Search fallback; the query is kept and Retry resubmits it`, async () => {
    const { page, fixture, context } = await scene(f => { f.archiveSearchFailure = failure; }), expression = 'A OR B mode:lexical';
    await input(page).fill(expression); await submit(page); const notice = searchMain(page).getByRole('alert').filter({ hasText: 'Synthetic expression search unavailable' }); await notice.waitFor();
    assert.equal(calls(fixture, api.Operation_ArchiveSearch)[0].query.expression, expression); assert.equal(calls(fixture, api.Operation_Search).length, 0); assert.equal(await rows(page).count(), 0);
    assert.equal(await input(page).inputValue(), expression); await barText(page, 'Not loaded');
    fixture.archiveSearchFailure = null; await notice.getByRole('button', { name: 'Retry', exact: true }).click(); await ready(page);
    assert.equal(calls(fixture, api.Operation_ArchiveSearch).at(-1).query.expression, expression); await context.close();
  });
  await group('hits are the original exact spans with their roles; annotations are labelled generated; bounded same-pin continuation without whole-session reads', async () => {
    const { page, fixture, context } = await scene(); await submit(page); await ready(page);
    assert.equal(calls(fixture, api.Operation_GetSession).length, 0); assert.equal(calls(fixture, api.Operation_GetMessages).length, 0);
    const first = rows(page).first(), group1 = hitGroups(first).nth(0), group2 = hitGroups(first).nth(1), hit = hits(group1).first();
    assert.doesNotMatch(await searchMain(page).innerText(), /representative source is not proof|Highlighted bytes are the returned source span|generation 0000|UTF-8 bytes \[/, 'identifiers and byte ranges are not on the result');
    assert.equal(await hit.locator('[data-role]').textContent(), 'user'); assert.equal(await hit.locator('mark').textContent(), 'Exact 猫🦄 matched'); assert.equal(await hit.locator('[data-hit-text] + span').textContent(), 'message 65');
    assert.match(await first.textContent(), /Generated annotation · GENERATED summary not source/); assert.doesNotMatch(await first.textContent(), /POISON joined chunk text/);
    assert.equal(await first.locator('script').count(), 0); assert.match(await hit.locator('[data-hit-text]').textContent(), /<script>literal\(\)<\/script>/);
    let request = calls(fixture, api.Operation_ReadMessageContext)[0]; assert.deepEqual(request.anchor.toJSON(), fixture.hit.chunks[0].spans[0].toJSON()); assert.equal(request.afterBytes, 512); assert.equal(request.beforeBytes, 0);
    assert.equal(await hits(group2).locator('[data-role]').textContent(), 'assistant'); assert.equal(await hits(group2).locator('mark').textContent(), 'Separate ');
    const firstText = await hit.locator('[data-hit-text]').textContent(), end = Buffer.byteLength(firstText);
    await expand(first); await group1.getByRole('button', { name: 'Later context', exact: true }).click();
    await page.waitForFunction(text => document.querySelector('[data-match-kind] [data-hit-text]')?.textContent !== text, firstText);
    request = calls(fixture, api.Operation_ReadMessageContext).at(-1); assert.equal(request.anchor.start, end); assert.equal(request.anchor.end, end); assert.equal(request.afterBytes, 2048); assert.equal(request.beforeBytes, 0);
    assert.equal(await group1.locator('[data-hit-text]').first().textContent(), Buffer.from(fixture.messagesAt(1)[64].text).subarray(end, end + 2048).toString()); assert.equal(await group1.locator('mark').count(), 0, 'nearby continuation is not labelled matched source');
    assert.equal(await hits(group1).count(), 0, 'the moved window holds context only');
    assert.ok(calls(fixture, api.Operation_ReadMessageContext).every(operation => operation.view.revision === 1 && operation.view.generationId === fixture.view.generationId && operation.beforeBytes + operation.afterBytes <= 2048));
    await first.getByRole('button', { name: 'Collapse', exact: true }).click(); await hits(group1).first().waitFor(); assert.equal(await hits(group1).locator('mark').textContent(), 'Exact 猫🦄 matched', 'collapsing returns to the matched passage');
    assert.equal(calls(fixture, api.Operation_GetSession).length, 0); assert.equal(calls(fixture, api.Operation_GetMessages).length, 0); await context.close();
  });
  await group('keyboard reaches Open at first match; the session route carries the match and Back returns focus to the opener', async () => {
    const { page, fixture, context } = await scene(); await submit(page); await ready(page);
    const reads = calls(fixture, api.Operation_ArchiveSearch).length, open = rows(page).first().getByRole('link', { name: 'Open at first match' });
    assert.match(await open.getAttribute('href'), /\?at=m65&find=source&gen=[^&]+&rev=1&span=0-21$/);
    await open.focus(); await page.keyboard.press('Enter');
    await page.waitForFunction(id => location.hash.startsWith(`#/session/${id}?`), fixture.session.id);
    await page.goBack(); await searchMain(page).waitFor();
    await page.waitForFunction(() => document.activeElement?.textContent === 'Open at first match'); assert.equal(await rows(page).count(), FIRST_BATCH); assert.equal(calls(fixture, api.Operation_ArchiveSearch).length, reads);
    const hit = hits(rows(page).first()).first(); await hit.focus(); await page.keyboard.press('Enter');
    await page.waitForFunction(id => location.hash.startsWith(`#/session/${id}?`), fixture.session.id); await page.goBack(); await searchMain(page).waitFor();
    await page.waitForFunction(() => document.activeElement?.dataset.focusKey?.startsWith('hit:')); assert.equal(calls(fixture, api.Operation_ArchiveSearch).length, reads, 'a highlighted hit is remembered as the opener too');
    await context.close();
  });
  await group('IME Enter and Search withhold execution until composition ends', async () => {
    const { page, fixture, context } = await scene();
    await input(page).dispatchEvent('compositionstart'); await input(page).fill('猫'); await input(page).press('Enter'); assert.equal(await searchMain(page).getByRole('button', { name: 'Search', exact: true }).isDisabled(), true); assert.equal(calls(fixture, api.Operation_ArchiveSearch).length, 0);
    await input(page).dispatchEvent('compositionend'); await input(page).press('Enter'); await ready(page); assert.equal(calls(fixture, api.Operation_ArchiveSearch).length, 1); await context.close();
  });
  await group('stale search replies cannot replace the results of a newer submission', async () => {
    const { page, fixture, context } = await scene(f => { f.holdSearch = true; });
    await submit(page); await fixture.waitCall(api.Operation_ArchiveSearch, 1); fixture.archiveSearchCount = 5;
    await input(page).fill('new query'); await submit(page); await fixture.waitCall(api.Operation_ArchiveSearch, 2);
    const [older, newer] = fixture.pendingSearch.splice(0); fixture.holdSearch = false; newer(); await ready(page); await barText(page, '5 conversations · 5 loaded');
    older(); await expand(rows(page).first()); await hitGroups(rows(page).first()).first().getByRole('button', { name: 'Later context', exact: true }).click(); await page.waitForFunction(() => document.querySelector('[data-match-kind] [data-hit="context"]') !== null);
    await barText(page, '5 conversations · 5 loaded'); assert.equal(await rows(page).count(), 5); await context.close();
  });
  await group('stale context replies cannot resurrect a prior window of the same hit', async () => {
    const { page, fixture, context } = await scene(); await submit(page); await ready(page);
    const first = rows(page).first(), group1 = hitGroups(first).first(), reads = calls(fixture, api.Operation_ReadMessageContext).length; fixture.holdContext = true;
    await expand(first); await group1.getByRole('button', { name: 'Later context', exact: true }).click(); await fixture.waitCall(api.Operation_ReadMessageContext, reads + 1);
    await first.getByRole('button', { name: 'Collapse', exact: true }).click(); await fixture.waitCall(api.Operation_ReadMessageContext, reads + 2);
    const [later, matched] = fixture.pendingContext.splice(0, 2); fixture.holdContext = false; matched(); await hits(group1).first().waitFor(); later();
    await loadRows(page, 2 * FIRST_BATCH);
    assert.equal(await hits(group1).locator('mark').textContent(), 'Exact 猫🦄 matched', 'the late reply of the abandoned window was dropped'); await context.close();
  });
  for (const failure of ['forbidden', 'indexed-view-retired', 'wrong-pin', 'wrong-session', 'wrong-anchor']) await group(`source ${failure} clears the affected result without fallback and leaves others alone`, async () => {
    const { page, fixture, context } = await scene(); await submit(page); await ready(page);
    if (failure === 'wrong-pin') fixture.contextTransform = result => result.with({ view: fixture.viewAt(2) });
    else if (failure === 'wrong-session') fixture.contextTransform = result => result.with({ sessionId: '00000000-0000-4000-8000-000000099999' });
    else if (failure === 'wrong-anchor') fixture.contextTransform = result => result.with({ anchor: result.anchor.with({ start: 1 }) });
    else fixture.contextFailure = failure;
    await watchDenials(page);
    const first = rows(page).first(); await expand(first); await hitGroups(first).first().getByRole('button', { name: 'Later context', exact: true }).click(); await first.getByRole('alert').waitFor();
    const reported = await denials(page); assert.equal(reported.length, 1, 'the failure is reported once, to the views that retain the same source');
    assert.deepEqual([reported[0].origin, reported[0].sessionId, reported[0].view], ['search', fixture.session.id, pinOf(fixture.view)]);
    assert.equal(reported[0].code, ['forbidden', 'indexed-view-retired'].includes(failure) ? failure : null, 'a service code is passed on, a client-side validation failure carries none');
    assert.equal(await first.locator('[data-hit]').count(), 0); assert.equal(await link(first, TITLE(1)).count(), 0, 'an unavailable result cannot be opened from its title'); assert.equal(await first.locator('h2 [aria-disabled="true"]').count(), 1);
    assert.ok(await hits(rows(page).nth(1)).count() > 0, 'other results keep their hits'); assert.equal(await link(rows(page).nth(1), TITLE(2)).count(), 1);
    assert.equal(calls(fixture, api.Operation_GetSession).length, 0); assert.equal(calls(fixture, api.Operation_GetMessages).length, 0); await context.close();
  });
  await group('the pin of a reported denial is the failing hit\'s own view (HEAD literal versus published semantic)', async () => {
    const { page, fixture, context } = await scene(f => { f.archiveSearchTransform = mixedPins; }); await submit(page); await ready(page); await watchDenials(page);
    const first = rows(page).first(), literal = first.locator(`[data-match-kind="${api.ArchiveMatchKind.Literal}"]`);
    await literal.locator('mark').first().waitFor(); fixture.contextFailure = 'forbidden'; await expand(first); await literal.getByRole('button', { name: 'Later context', exact: true }).click(); await first.getByRole('alert').waitFor();
    assert.deepEqual((await denials(page)).map(item => item.view), [{ revision: fixture.session.revision, generationId: null }]); await context.close();
  });
  await group('an abandoned context window cannot report a late denial', async () => {
    const { page, fixture, context } = await scene(); await submit(page); await ready(page); await watchDenials(page);
    const first = rows(page).first(), group1 = hitGroups(first).first(), reads = calls(fixture, api.Operation_ReadMessageContext).length; fixture.holdContext = true; fixture.contextFailure = 'forbidden';
    await expand(first); await group1.getByRole('button', { name: 'Later context', exact: true }).click(); await fixture.waitCall(api.Operation_ReadMessageContext, reads + 1); fixture.contextFailure = null;
    await first.getByRole('button', { name: 'Collapse', exact: true }).click(); await fixture.waitCall(api.Operation_ReadMessageContext, reads + 2);
    const [denied, matched] = fixture.pendingContext.splice(0, 2); fixture.holdContext = false; matched(); await hits(group1).first().waitFor(); denied();
    await loadRows(page, 2 * FIRST_BATCH);
    assert.deepEqual(await denials(page), [], 'the late denial of the abandoned window is neither reported nor shown'); assert.equal(await first.getByRole('alert').count(), 0); await context.close();
  });
  for (const code of ['forbidden', 'not-found', 'authorization-changed', 'unauthorized']) await group(`a session-reported ${code} denial clears the retained results; Search is then re-run explicitly`, async () => {
    const { page, fixture, context } = await scene(); await submit(page); await ready(page);
    await reportDenial(page, { origin: 'session', sessionId: fixture.session.id, view: pinOf(fixture.view), code, message: 'Pinned conversation source access removed' });
    await page.locator('[data-state="intro"]').waitFor(); assert.equal(await rows(page).count(), 0);
    await searchMain(page).getByRole('alert').filter({ hasText: 'Search results cleared after a denied or unavailable pinned source' }).waitFor();
    assert.equal(await input(page).inputValue(), SEARCH_TEXT, 'the draft is kept'); assert.equal(calls(fixture, api.Operation_ArchiveSearch).length, 1, 'nothing is re-read behind the denial');
    await submit(page); await ready(page); assert.equal(await searchMain(page).getByRole('alert').count(), 0); await context.close();
  });
  for (const name of ['published', 'HEAD']) await group(`a session-reported view failure of the ${name} pin of a displayed result clears the results`, async () => {
    const { page, fixture, context } = await scene(); await submit(page); await ready(page);
    await reportDenial(page, { origin: 'session', sessionId: fixture.session.id, view: name === 'published' ? pinOf(fixture.view) : { revision: fixture.session.revision, generationId: null }, code: 'indexed-view-retired', message: 'Indexed view retired' });
    await page.locator('[data-state="intro"]').waitFor(); assert.equal(await rows(page).count(), 0); await context.close();
  });
  await group('a session-reported failure that concerns no displayed pin or session leaves the results; the same report for a displayed pin then clears them', async () => {
    const { page, fixture, context } = await scene(); await submit(page); await ready(page); await loadRows(page, 2 * FIRST_BATCH);
    const own = { origin: 'session', sessionId: fixture.session.id, view: pinOf(fixture.view), message: 'Source failure' };
    for (const detail of [
      { ...own, view: { revision: 7, generationId: null }, code: 'indexed-view-retired' }, { ...own, view: { revision: fixture.view.revision, generationId: 'another-generation' }, code: 'indexed-view-retired' },
      { ...own, sessionId: '00000000-0000-4000-8000-000000099999', code: 'forbidden' }, { ...own, sessionId: '00000000-0000-4000-8000-000000099999', code: 'indexed-view-retired' },
      { ...own, origin: 'search', code: 'forbidden' }, { ...own, view: { revision: 7, generationId: null }, code: null },
    ]) await reportDenial(page, detail);
    assert.equal(await rows(page).count(), 2 * FIRST_BATCH, 'view-local failures of other pins, other sessions and the view\'s own reports leave the results'); assert.equal(await page.locator('[data-state="intro"]').count(), 0);
    await reportDenial(page, { ...own, code: 'forbidden' }); await page.locator('[data-state="intro"]').waitFor(); await context.close();
  });
  await group('a session-reported denial fences pending source replies', async () => {
    const { page, fixture, context } = await scene(f => { f.holdContext = true; }); await submit(page); await rows(page).first().waitFor();
    await reportDenial(page, { origin: 'session', sessionId: fixture.session.id, view: pinOf(fixture.view), code: 'forbidden', message: 'Pinned conversation source access removed' }); await page.locator('[data-state="intro"]').waitFor();
    fixture.pendingContext.splice(0).forEach(reply => reply()); await page.clock.runFor(100);
    assert.equal(await page.locator('[data-hit]').count(), 0); assert.equal(await rows(page).count(), 0); await context.close();
  });
  // ── The fence with the real session page, both directions (one document: Search links to the routed page) ──
  await group('the session page publishes its denied reads: a denial of the pin a result shows clears Search; a retired pin Search does not show leaves it', async () => {
    const { page, fixture, context } = await scene(); await submit(page); await ready(page); await watchDenials(page);
    const reads = calls(fixture, api.Operation_ArchiveSearch).length, retired = { revision: fixture.view.revision, generationId: '00000000-0000-4000-8000-000000099998' };
    fixture.conversationFailure = operation => operation.view !== undefined && operation.view.generationId === retired.generationId ? 'indexed-view-retired' : null;
    await page.evaluate(target => { location.hash = target; }, `#/session/${fixture.session.id}?gen=${retired.generationId}&rev=${retired.revision}`);
    await sessionMain(page).getByRole('region', { name: 'Indexed view unavailable', exact: true }).waitFor();
    assert.deepEqual((await denials(page)).map(item => [item.origin, item.sessionId, item.view, item.code]), [['session', fixture.session.id, retired, 'indexed-view-retired']]);
    await page.goBack(); await searchMain(page).waitFor();
    assert.equal(await rows(page).count(), FIRST_BATCH, 'a view-local failure of a pin no result shows leaves the results'); assert.equal(await page.locator('[data-state="intro"]').count(), 0);
    fixture.conversationFailure = 'forbidden';
    await link(rows(page).first(), TITLE(1)).click(); await sessionMain(page).getByRole('alert').filter({ hasText: 'This session can no longer be read' }).waitFor();
    assert.equal(await page.locator('[data-message-id]').count(), 0);
    const reported = (await denials(page)).at(-1);
    assert.deepEqual([reported.origin, reported.sessionId, reported.view, reported.code], ['session', fixture.session.id, pinOf(fixture.view), 'forbidden'], 'the denial names the pin the link opened');
    await page.goBack(); await page.locator('[data-state="intro"]').waitFor(); assert.equal(await rows(page).count(), 0);
    await searchMain(page).getByRole('alert').filter({ hasText: 'Search results cleared after a denied or unavailable pinned source' }).waitFor();
    assert.equal(await input(page).inputValue(), SEARCH_TEXT, 'the draft is kept'); assert.equal(calls(fixture, api.Operation_ArchiveSearch).length, reads, 'nothing is re-read behind the denial');
    await context.close();
  });
  await group('a nested Find denial and a related session\'s denial in the session page clear the results that show that session; a related session no result shows leaves them', async () => {
    const shown = '00000000-0000-4000-8000-000000008001', unshown = '00000000-0000-4000-8000-000000099999';
    const { page, fixture, context } = await scene(f => { f.findFailure = 'forbidden'; f.relatedHits = [unshown, shown].map(id => f.hit.with({ session: f.hit.session.with({ id, metadata: f.metadata.with({ title: `Related ${id.slice(-5)}` }) }) })); });
    await submit(page); await ready(page); await watchDenials(page);
    await link(rows(page).first(), 'Open at first match').click();
    await page.waitForFunction(() => window.__denials.length === 1);
    assert.deepEqual((await denials(page)).map(item => [item.origin, item.sessionId, item.view, item.code]), [['session', fixture.session.id, pinOf(fixture.view), 'forbidden']], 'the nested Find denial is published with the pin it searched');
    await sessionMain(page).getByRole('alert').filter({ hasText: 'This session can no longer be read' }).waitFor();
    assert.equal(await page.locator(SOURCE_CONTENT).count(), 0, 'the page itself leaves its transcript, outline and Find'); assert.equal(await sourceText(sessionMain(page)), false);
    await page.goBack(); await page.locator('[data-state="intro"]').waitFor();
    fixture.findFailure = null; await submit(page); await ready(page);
    const related = async (title, sessionId) => {
      await link(rows(page).first(), TITLE(1)).click(); await sessionMain(page).locator('[data-message-id]').first().waitFor();
      await sessionMain(page).getByRole('tab', { name: /^Related/ }).click();
      fixture.conversationFailure = operation => operation.sessionId === sessionId ? 'forbidden' : null;
      await sessionMain(page).getByRole('list', { name: 'Related conversations', exact: true }).getByRole('link', { name: new RegExp(title) }).click();
      await page.waitForFunction(id => location.hash.startsWith(`#/session/${id}`), sessionId); await sessionMain(page).getByRole('alert').filter({ hasText: 'This session can no longer be read' }).waitFor();
      assert.equal((await denials(page)).at(-1).sessionId, sessionId, 'a related session reports its own id');
      fixture.conversationFailure = null; await page.getByRole('navigation', { name: 'Main navigation', exact: true }).getByRole('link', { name: 'Search', exact: true }).click(); await searchMain(page).waitFor();
    };
    await related('Related 99999', unshown);
    assert.equal(await rows(page).count(), FIRST_BATCH, 'the denial of a session no result shows leaves the results'); assert.equal(await page.locator('[data-state="intro"]').count(), 0);
    await related('Related 08001', shown);
    await page.locator('[data-state="intro"]').waitFor(); assert.equal(await rows(page).count(), 0);
    await context.close();
  });
  await group('a Search denial clears the open session of that pin while it is read, leaving no transcript in the document; a failure of another pin of that session leaves it; a retirement of its own pin retires its view', async () => {
    // Search's excerpt reads are held; the session is opened from the first result's title (its published pin, landing on m65).
    async function opened(failure) {
      const current = await scene(f => { f.archiveSearchTransform = mixedPins; f.holdContext = true; failure(f); });
      await submit(current.page); await rows(current.page).first().waitFor(); await watchDenials(current.page);
      await link(rows(current.page).first(), TITLE(1)).click(); await sessionMain(current.page).locator('#message-m65').waitFor();
      return { ...current, held: current.fixture.pendingContext.splice(0) };
    }
    const first = await opened(f => { f.contextTransform = result => result.view.generationId === undefined ? result.with({ anchor: result.anchor.with({ start: 1 }) }) : result; });
    first.held.filter(reply => reply.view.generationId === undefined).forEach(reply => reply());
    await first.page.waitForFunction(id => window.__denials.some(item => item.sessionId === id), first.fixture.session.id);
    assert.deepEqual((await denials(first.page)).filter(item => item.sessionId === first.fixture.session.id).map(item => [item.origin, item.view, item.code]), [['search', { revision: first.fixture.session.revision, generationId: null }, null]]);
    assert.equal(await sessionMain(first.page).getByRole('alert').count(), 0, 'a failure of the HEAD pin leaves the session open on its published pin');
    assert.ok(await sessionMain(first.page).locator('[data-message-id]').count() > 0); await first.context.close();
    const { page, fixture, context, held } = await opened(f => { f.contextFailure = operation => operation.view.generationId === undefined ? null : 'forbidden'; });
    const session = sessionMain(page); assert.ok(await session.locator('[data-message-id]').count() > 0);
    held.filter(reply => reply.view.generationId !== undefined).forEach(reply => reply());
    await session.getByRole('alert').filter({ hasText: 'This session can no longer be read' }).waitFor();
    assert.deepEqual((await denials(page)).find(item => item.sessionId === fixture.session.id), { origin: 'search', sessionId: fixture.session.id, view: pinOf(fixture.view), code: 'forbidden', message: 'Synthetic source unavailable' });
    assert.equal(await page.locator('[data-message-id], [data-passage-id], [data-pane="transcript"]').count(), 0, 'no transcript element stays in the document');
    assert.equal(await session.evaluate(element => element.innerHTML.includes('Literal archived text') || element.innerHTML.includes('continued source')), false, 'no transcript text stays in the document');
    await context.close();
    // View-local indexed failures of the page's own pin use the indexed recovery notice.
    for (const code of ['indexed-view-retired', 'indexed-view-disabled']) {
      const own = await opened(f => { f.contextFailure = operation => operation.view.generationId === undefined ? null : code; });
      own.held.filter(reply => reply.view.generationId !== undefined).forEach(reply => reply());
      const notice = sessionMain(own.page).getByRole('region', { name: 'Indexed view unavailable', exact: true }); await notice.waitFor();
      await notice.getByRole('button', { name: `View archived source r${own.fixture.view.revision}`, exact: true }).waitFor();
      assert.equal(await own.page.locator('[data-message-id], [data-passage-id]').count(), 0, 'the unavailable view leaves the document');
      await own.context.close();
    }
  });
  // Every authority code (source-authority.ts isAuthorityDenial), from nested Find, the locator and a message page (readSource).
  for (const [kind, code] of [['find', 'forbidden'], ['locator', 'forbidden'], ['append', 'forbidden'], ['find', 'authorization-changed'], ['append', 'authorization-changed']]) await group(`a ${code} ${kind} read clears the session page's transcript, outline and Find from the document, also against a late reply of an earlier read, and clears Search`, async () => {
    const { page, fixture, context } = await scene(f => { f.messageCount = 400; f.holdFind = kind === 'append'; }, { probe: true }); await submit(page); await ready(page);
    await link(rows(page).first(), TITLE(1)).click(); const session = sessionMain(page); await session.locator('#message-m65').waitFor();
    // The earlier read whose reply arrives after the denial: the arrival Find (held) for an appended page, else a later message page.
    if (kind !== 'append') { const pages = calls(fixture, api.Operation_GetMessages).length; fixture.holdMessages = true; await session.locator('[data-pane="transcript"]').evaluate(pane => pane.scrollTo({ top: pane.scrollHeight, behavior: 'instant' })); await fixture.waitCall(api.Operation_GetMessages, pages + 1); }
    else await fixture.waitCall(api.Operation_SearchSessionMessages, 1);
    if (kind === 'find') { fixture.findFailure = code; await session.getByRole('search', { name: 'Find in selected history', exact: true }).getByRole('button', { name: 'Find messages', exact: true }).click(); }
    else if (kind === 'locator') { fixture.locatorFailure = code; await session.getByRole('list', { name: 'Passages', exact: true }).getByRole('button', { name: /Keep original source independent/ }).click(); }
    else { fixture.messagesFailure = code; await session.locator('[data-pane="transcript"]').evaluate(pane => pane.scrollTo({ top: pane.scrollHeight, behavior: 'instant' })); }
    await session.getByRole('alert').filter({ hasText: 'This session can no longer be read' }).waitFor();
    assert.equal(await page.locator(SOURCE_CONTENT).count(), 0, 'no transcript, outline or Find element stays in the document'); assert.equal(await sourceText(session), false);
    const delivered = await inbound(page);
    if (kind === 'append') { fixture.holdFind = false; fixture.pendingFind.splice(0).forEach(reply => reply()); } else fixture.releaseMessages();
    await page.waitForFunction(count => window.__inbound > count, delivered); await quiesce(page);
    assert.equal(await page.locator(SOURCE_CONTENT).count(), 0, 'the late reply brings nothing back'); assert.equal(await sourceText(session), false);
    await page.goBack(); await page.locator('[data-state="intro"]').waitFor(); assert.equal(await rows(page).count(), 0, 'the denial is published to Search');
    await context.close();
  });
  await group('a denied Related read of the open session clears the page and the Search results that show the session', async () => {
    const { page, fixture, context } = await scene(); await submit(page); await ready(page); await watchDenials(page); fixture.relatedFailure = 'forbidden';
    await link(rows(page).first(), TITLE(1)).click(); const session = sessionMain(page);
    await session.getByRole('alert').filter({ hasText: 'This session can no longer be read' }).waitFor();
    assert.equal(await page.locator(SOURCE_CONTENT).count(), 0); assert.equal(await sourceText(session), false);
    assert.deepEqual((await denials(page)).map(item => [item.origin, item.sessionId, item.view, item.code]), [['session', fixture.session.id, null, 'forbidden']], 'the Related read is unpinned: it reports the session with no pin');
    await page.goBack(); await page.locator('[data-state="intro"]').waitFor(); assert.equal(await rows(page).count(), 0);
    await context.close();
  });
  await group('an abandoned session read changes nothing: a denial that arrives after leaving the page is neither published nor applied', async () => {
    const { page, fixture, context } = await scene(f => { f.holdSessions = true; f.conversationFailure = 'forbidden'; }); await submit(page); await ready(page); await watchDenials(page);
    await link(rows(page).first(), TITLE(1)).click(); await sessionMain(page).waitFor(); await fixture.waitCall(api.Operation_GetSession, 1);
    await page.goBack(); await searchMain(page).waitFor(); fixture.releaseSessions();
    // A later reply on the same connection: the released denial has been delivered once this context renders.
    const first = rows(page).first(); await expand(first); await hitGroups(first).first().getByRole('button', { name: 'Later context', exact: true }).click();
    await page.waitForFunction(() => document.querySelector('[data-match-kind] [data-hit="context"]') !== null);
    assert.deepEqual(await denials(page), [], 'the abandoned read publishes nothing'); assert.equal(await rows(page).count(), FIRST_BATCH); assert.equal(await page.locator('[data-state="intro"]').count(), 0);
    await context.close();
  });
  await group('BOM scalars remain literal in valid Search snippets', async () => {
    const failures = [];
    for (const [name, text, start, end] of [['leading BOM', '\uFEFFx', 0, 4], ['highlight segment BOM', 'a\uFEFFx', 1, 5], ['plain segment BOM', 'a\uFEFFx', 0, 1]]) {
      const { page, context } = await scene(fixture => {
        const messagesAt = fixture.messagesAt.bind(fixture);
        fixture.messagesAt = revision => messagesAt(revision).map(message => message.id === 'm65' ? message.with({ text }) : message);
        fixture.archiveSearchTransform = result => withSpan(result, new api.Span('m65', start, end));
      });
      await submit(page); const row = rows(page).first(); await row.locator('[data-hit], [role="alert"]').first().waitFor();
      const unavailable = await row.getByRole('alert').count(), snippet = unavailable === 0 ? await row.locator('[data-hit-text]').first().textContent() : null, mark = unavailable === 0 ? await row.locator('mark').first().textContent() : null;
      const expectedSnippet = Buffer.from(text).subarray(start).toString(), expectedMark = Buffer.from(text).subarray(start, end).toString();
      if (unavailable !== 0 || snippet !== expectedSnippet || mark !== expectedMark) failures.push({ name, unavailable, snippet, mark, expectedSnippet, expectedMark });
      await context.close();
    }
    assert.deepEqual(failures, [], 'Valid BOM scalars must neither be rejected nor stripped from highlighted or plain segments');
  });
  await group('invalid source scalar endpoints fail closed at the context reply boundary', async () => {
    const failures = [];
    for (const [name, span] of [['full anchor', new api.Span('m1', 1, 2)], ['full anchor end', new api.Span('m1', 0, 1)], ['partial preview', new api.Span('m1', 1, 2050)], ['excerpt length mismatch', new api.Span('m1', 0, 1)]]) {
      const known = errors.length;
      const { page, context } = await scene(fixture => {
        fixture.archiveSearchTransform = result => withSpan(result, span);
        fixture.contextTransform = result => result.with({ excerpts: [new api.ContextExcerpt(new api.PassageSourceSpan('m1', 0, 0, 4), 'user', name === 'excerpt length mismatch' ? 'abc' : '猫x')], previous: undefined, next: undefined });
      });
      await submit(page); await rows(page).first().getByRole('alert').waitFor();
      const pageErrors = errors.slice(known), unavailable = await rows(page).first().getByRole('alert').count();
      if (pageErrors.length !== 0 || unavailable !== 1) failures.push({ name, pageErrors, unavailable });
      assert.equal(await page.locator('[data-hit]').count(), 0); await context.close();
    }
    assert.deepEqual(failures, [], 'Invalid scalar boundaries must yield an explicit source-unavailable result, never an uncaught render exception');
  });
  await group('a non-scalar UTF-8 excerpt stops the protocol before any source is displayed', async () => {
    const { page, context } = await scene(fixture => {
      fixture.archiveSearchTransform = result => withSpan(result, new api.Span('m1', 0, 3));
      const handle = fixture.handle.bind(fixture);
      fixture.handle = (operation, envelope, send, entry) => {
        if (!(operation instanceof api.Operation_ReadMessageContext)) return handle(operation, envelope, send, entry);
        const source = new api.PassageSourceSpan('m1', 0, 0, 4);
        const excerpt = new api.ContextExcerpt(source, 'user', '猫x');
        const result = fixture.context(operation).with({ excerpts: [excerpt], previous: undefined, next: undefined });
        const message = new api.ServerEnvelope(envelope.requestId, new api.Result_MessageContext(result));
        const frame = Buffer.from(api.encodeUeba(api.ServerEnvelope.binCodec(), message));
        // A surrogate is not encodable. Replace only the three bytes of 猫 with the invalid UTF-8 for U+D800.
        const offset = frame.indexOf(excerpt.text);
        assert.ok(offset >= 0);
        frame.set([0xed, 0xa0, 0x80], offset);
        entry.socket.send(frame);
        return true;
      };
    });
    await submit(page);
    await page.locator('.connection-widget[data-state="protocol-error"]').waitFor();
    assert.equal(await page.locator('[data-hit]').count(), 0);
    await context.close();
  });
  for (const change of ['disconnect', 'identity']) await group(`${change} clears results and fences pending replies`, async () => {
    const { page, fixture, context } = await scene(); await submit(page); await ready(page); fixture.holdContext = true;
    const first = rows(page).first(); await expand(first); await hitGroups(first).first().getByRole('button', { name: 'Later context', exact: true }).click(); await fixture.waitCall(api.Operation_ReadMessageContext, 21);
    if (change === 'identity') fixture.user = new api.UserInfo('bob', 'bob', [api.Scope.Read]);
    fixture.restart(); await advanceClockUntil(page, async () => await page.locator('[data-state="intro"]').count() > 0, retryBudgetMillis(connectionConfig), 'Search shows its first render again after the reconnect');
    fixture.pendingContext.splice(0).forEach(reply => reply()); await page.clock.runFor(100);
    assert.equal(await page.locator('[data-hit]').count(), 0); assert.equal(await rows(page).count(), 0); assert.equal(await page.getByRole('dialog').count(), 0); await context.close();
  });
  await group('an oversized historical source span explicitly labels its partial bounded preview', async () => {
    const { page, fixture, context } = await scene(f => { f.archiveSearchTransform = result => withSpan(result, new api.Span('m65', 0, 22000)); });
    await submit(page); await ready(page); await rows(page).first().getByText('Partial preview · source span exceeds 2048 bytes.', { exact: true }).waitFor();
    const request = calls(fixture, api.Operation_ReadMessageContext)[0]; assert.equal(request.anchor.start, request.anchor.end); assert.equal(Buffer.byteLength(await rows(page).first().locator('[data-hit-text]').first().textContent()), 512); await context.close();
  });
  for (const [width, theme] of [[1024, 'light'], [1024, 'dark'], [390, 'light'], [390, 'dark']]) await group(`layout ${width}px ${theme}: no horizontal overflow and no clipped hits`, async () => {
    const { page, context } = await scene(undefined, { width, height: width === 390 ? 844 : 700, theme });
    const inside = box => box.x >= 0 && box.x + box.width <= width;
    assert.ok(inside(await presentation(page).boundingBox()), 'the presentation switch fits the viewport before a submission');
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true, 'No horizontal document overflow before a submission');
    await submit(page); await ready(page);
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true, 'No horizontal document overflow');
    assert.ok(inside(await bar(page).boundingBox()) && inside(await presentation(page).boundingBox()), 'the bar and its presentation switch fit the viewport');
    assert.equal(await page.evaluate(() => [...document.querySelectorAll('[data-hit]')].every(element => element.getBoundingClientRect().right <= innerWidth)), true, 'every hit fits the viewport');
    await scrollAt(page, 600); const field = await input(page).boundingBox(); assert.ok(field.y >= MASTHEAD_HEIGHT && field.y < MASTHEAD_HEIGHT + STICKY_SLACK && field.x >= 0 && field.x + field.width <= width, 'the query field stays visible after scrolling'); await context.close();
  });
  await group('layout 390px, a long counter: its whole text on a row of its own, the switch and the info button on the next row, nothing overlapping', async () => {
    const TOTAL = 9007199254740993n, width = 390;
    const { page, context } = await scene(f => { f.archiveSearchTransform = result => result.with({ page: result.page.with({ total: TOTAL }) }); }, { width, height: 844 });
    await submit(page); await ready(page); await barText(page, `${TOTAL} conversations · ${FIRST_BATCH} loaded`);
    const counter = bar(page).getByRole('status');
    assert.equal(await counter.evaluate(element => element.scrollWidth <= element.clientWidth), true, 'the counter loses no text');
    const parts = await bar(page).locator('> *').evaluateAll(items => items.map(item => { const box = item.getBoundingClientRect(); return { left: box.left, right: box.right, top: box.top, bottom: box.bottom }; }));
    assert.equal(parts.length, 3);
    assert.ok(parts.every((part, index) => part.left >= 0 && part.right <= width && parts.slice(index + 1).every(other => part.right <= other.left || other.right <= part.left || part.bottom <= other.top || other.bottom <= part.top)), `no part of the bar leaves the viewport or overlaps another: ${JSON.stringify(parts)}`);
    const [status, group, info] = parts;
    assert.ok(status.bottom <= group.top && group.top === info.top && group.right <= info.left, `the counter's row is above the row of the switch and the info button: ${JSON.stringify(parts)}`);
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true, 'No horizontal document overflow');
    await context.close();
  });
  for (const [width, height] of [[1440, 1000], [390, 844]]) await group(`focus order ${width}px: Tab goes through the query bar, the bar with the List / Cards switch and the shortcut row in the order in which their controls stand on the screen, before and after a submission`, async () => {
    const { page, context } = await scene(undefined, { width, height });
    // On the screen a control follows another when it stands to its right on the same row, or on a row below.
    const follows = (previous, next) => next.top < previous.bottom && previous.top < next.bottom ? next.left >= previous.right : next.top >= previous.bottom;
    for (const [state, reached] of [['before a submission', ['Search', 'List', 'Cards', 'Mine', 'Search syntax']], ['after a submission', ['Search', 'List', 'Cards', 'How these results were found', 'Mine', 'Search syntax']]]) {
      if (state === 'after a submission') { await submit(page); await ready(page); }
      const stops = await tabThroughHead(page), head = stops.slice(0, -1);
      assert.equal(stops.at(-1).part, null, `${state}, Tab leaves the head of Search: ${JSON.stringify(stops.map(stop => stop.name))}`);
      assert.deepEqual([...new Set(head.map(stop => stop.part))].sort(), ['bar', 'query bar', 'shortcut row'], `${state}, Tab goes through every part of the head`);
      for (const name of reached) assert.equal(head.filter(stop => stop.name === name).length, 1, `${state}, Tab reaches ${name} once: ${JSON.stringify(head.map(stop => stop.name))}`);
      assert.deepEqual(head.slice(1).flatMap((stop, index) => follows(head[index], stop) ? [] : [{ from: head[index], to: stop }]), [], `${state}, every control Tab reaches stands to the right of the one before it on its row, or on a row below`);
    }
    await context.close();
  });
  assert.deepEqual(errors, []); assert.deepEqual(dialogs, [], 'no native dialogs');
  console.log(`Search browser: ${results.length} groups passed`);
} finally { await browser.close(); await server.close(); }
