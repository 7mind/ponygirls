// The section Models of Activity: the dashboards' shared Models view (shared/models-web) in its embedded outlet, above
// the live table of the model calls under "Right now". One scenario script, runnable alone. The plane /api/models/v1 is
// the fixture's (fixture.mjs, `models`), answered from the data of the view's confirmed mockup pages
// (shared/models-web/dev/mock/chronicle-models*.json); no server runs here. The same view against the packaged server
// is chronicle/scripts/models-e2e.mjs.
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import { createServer as httpServer } from 'node:http';
import { tmpdir } from 'node:os';
import { extname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { build } from 'vite';
import { advanceClock, advanceClockUntil, connectionConfig, retryBudgetMillis } from './fixture.mjs';
import { Goal50Fixture } from './goal50-fixture.mjs';
import { DESKTOP, PHONE, startRig, scene, region, sections, tab, button, horizontalOverflow, quiesce } from './activity-scenes.mjs';

// The shared view's files: beside the dashboard in a checkout, a directory of their own in a Nix build.
const MODELS_WEB = process.env.MODELS_WEB_ROOT === undefined ? new URL('../../../shared/models-web/', import.meta.url) : pathToFileURL(`${process.env.MODELS_WEB_ROOT}/`);
// The view module's own deadline of a request, which the page gives its one question.
const { MODELS_REQUEST_TIMEOUT_MS } = await import(new URL('models-client.js', MODELS_WEB).href);
/** The two answers of a mockup page: what the fixture's plane then answers. */
function mock(name) { const page = JSON.parse(readFileSync(new URL(`dev/mock/${name}.json`, MODELS_WEB), 'utf8')); return { summary: page.summary, history: page.history }; }
const WEB_ROOT = fileURLToPath(new URL('..', import.meta.url));
const MODELS_API = '/api/models/v1', OUTLET = '[data-models-outlet]';
const STEADY = 'chronicle-models', CHANGE = 'chronicle-models-change';
const SUB = 'The models this service calls, what its index holds of the embedding model and how the calls went. The figures cover the whole service, not only your conversations.';
const CHANGE_SENTENCE = 'A semantic or hybrid search for a text is refused while a session that you can read is waiting to be embedded again; word search is not affected. A piece counted as found by words only is not waited for: no search finds it by its meaning, and word search finds it, until it is embedded again.';
// The line under the index's figures while the third of them, the pieces found by words only, is above 0. It names the
// model at two places, by the words of the first figure: "this model", and during a hold "the model the index was built with".
const wordsOnlyLine = model => `Found by words only: these conversations' published pieces are not embedded with ${model}, and the refusal after a model change does not wait for them, `
  + `for example because their indexing failed, or because they changed or were retried and are queued or running again. Search here does not find them by meaning until they are published with ${model}. For your own failed jobs, see Activity.`;
const WORDS_ONLY_LINE = wordsOnlyLine('this model');
// The shared tokens of the distances the section keeps (tokens.css): the gap of a stack, and a page head's margin under it.
const STACK_GAP = 24, PAGE_HEAD_MARGIN = 24;
// Page time in which a drawn view must show: the view draws its plots in an animation frame, which a paused clock holds.
const DRAW_LIMIT_MS = 5_000;
// Longer than the view's shortest interval of a read (the summary's 30 s).
const PAST_A_SUMMARY_MS = 60_000;
const BEFORE_DEADLINE_MS = 1;
// The heading of the page that a signed-out browser is shown.
const SIGN_IN = /^Sign in/;
// How far down the section a case leaves it, in pixels: the section with the view is longer than a window and this.
const READING_PLACE = 400;

const rig = await startRig('Activity Models');
const outlet = page => page.locator(OUTLET);
const hash = page => page.evaluate(() => location.hash);
const tabLabels = page => sections(page).locator('a.tab').evaluateAll(tabs => tabs.map(item => item.firstChild.textContent));
const currentTab = page => sections(page).locator('a[aria-current="page"]').evaluateAll(tabs => tabs.map(item => item.firstChild.textContent));
const modelName = (page, role) => outlet(page).locator(`[data-role="${role}"] .model-name`);
const indexLine = page => outlet(page).locator('.models-index .index-figures > span').allInnerTexts();
const indexHint = page => outlet(page).locator('.models-index .index-figures + .index-hint').allInnerTexts();
// Of each figure of the index, the colour that its dot is drawn with: the computed background colour of the `::before`
// of the element that carries the status classes (shared/ui-web/components.css, `.status::before`), beside what the
// tokens `--warn-fg` and `--neutral-fg` compute to as a background colour at that element. A token is read from a probe
// that is in the page for the reading alone, its property set through the CSSOM: no colour is written into a case,
// whichever theme the page has, and a class name is not taken for a colour.
const indexDots = page => outlet(page).locator('.models-index .index-figures > span').evaluateAll(figures => figures.map(figure => {
  const computed = token => { const probe = document.createElement('span'); probe.style.backgroundColor = `var(${token})`; figure.append(probe); const colour = getComputedStyle(probe).backgroundColor; probe.remove(); return colour; };
  return { dot: getComputedStyle(figure, '::before').backgroundColor, warn: computed('--warn-fg'), neutral: computed('--neutral-fg') };
}));
const usageTable = scope => scope.getByRole('table', { name: 'Completed model call usage', exact: true });
/** The view has drawn: its plots are drawn in an animation frame of the page's clock, which the scene holds. */
async function drawn(page) {
  await advanceClockUntil(page, async () => await outlet(page).locator('[data-chart="latency"] svg.chart path.series-line').count() > 0, DRAW_LIMIT_MS, 'the view did not draw its charts');
}
/** Vertical distances of the section, in pixels to one decimal: from the bottom of one block to the top of the next. */
function distances(page) {
  return page.evaluate(selector => {
    const box = element => element.getBoundingClientRect(), between = (upper, lower) => Math.round((box(lower).top - box(upper).bottom) * 10) / 10;
    const found = document.querySelector(selector), now = document.querySelector('.models-now-head');
    return { underPageHead: between(found.querySelector(':scope > .page-head'), found.querySelector(':scope > .models')), aboveRightNow: between(found, now), underRightNow: between(now, now.nextElementSibling) };
  }, OUTLET);
}

try {
  await rig.run('the tab Models opens the shared view from the mockup page\'s data above the live table under "Right now", at desktop and phone widths, light and dark; left, the view asks nothing more', async () => {
    for (const [viewport, scheme] of [[DESKTOP, 'light'], [PHONE, 'dark']]) {
      const { context, page, fixture } = await scene(rig, { route: '/activity', viewport, scheme, configure: fixture => { fixture.models = mock(STEADY); } });
      await region(page, 'Overview').waitFor();
      assert.deepEqual(await tabLabels(page), ['Overview', 'Collectors', 'Jobs', 'Models', 'Maintenance']);
      // The page asks once whether the server has the view, when it knows who is signed in; nothing is shown of it here.
      await fixture.waitUntil(() => fixture.modelsRequests.length === 1, 'the page did not ask whether the server has the Models view');
      assert.equal(await outlet(page).count(), 0);
      await tab(page, 'Models').click();
      const models = region(page, 'Models'); await models.waitFor();
      assert.deepEqual([await hash(page), await currentTab(page), await models.getAttribute('data-view')], ['#/activity/models', ['Models'], 'activity-models']);
      assert.deepEqual([await outlet(page).count(), await outlet(page).getAttribute('data-models-outlet'), await outlet(page).getAttribute('class')], [1, 'embedded', 'stack-lg']);
      // The view, from the answers of the mockup page.
      await modelName(page, 'embedding').getByText('EmbeddingGemma 2', { exact: true }).waitFor();
      assert.equal(await modelName(page, 'annotation').innerText(), 'DeepSeek-V4.1-Flash-1017');
      assert.deepEqual(await models.getByRole('heading', { level: 1 }).allInnerTexts(), ['Models']);
      assert.equal(await outlet(page).locator(':scope > .page-head .page-sub').innerText(), SUB);
      assert.deepEqual(await indexLine(page), ['5,812,440 pieces embedded with this model', '0 waiting', '3 found by words only', 'of 5,812,443 pieces']);
      assert.deepEqual(await indexHint(page), [WORDS_ONLY_LINE]);
      // The third figure's dot is amber in either theme: it has the colour of the token `--warn-fg`, not that of the plain status (`--neutral-fg`), and is not the empty dot of the second figure, which is idle here.
      const [, idle, apart] = await indexDots(page);
      assert.equal(apart.dot, apart.warn, `${scheme}: the dot of "found by words only" is drawn with --warn-fg`);
      assert.notEqual(apart.dot, apart.neutral, `${scheme}: and not with --neutral-fg, the plain status's`);
      assert.notEqual(apart.dot, idle.dot, `${scheme}: nor as the dot of an idle figure`);
      assert.deepEqual(await outlet(page).getByRole('group', { name: 'Model', exact: true }).getByRole('button').allInnerTexts(), ['Embedding', 'Annotation']);
      await drawn(page);
      assert.equal(await outlet(page).locator('.models-tiles > .tile').count(), 6);
      assert.deepEqual(await outlet(page).locator('[data-chart]').evaluateAll(cards => cards.map(card => card.getAttribute('data-chart'))), ['latency', 'throughput', 'failures', 'backlog']);
      assert.equal(await outlet(page).locator('[data-chart="backlog"] .chart-legend').innerText(), 'Pieces waiting');
      // Under the view: today's live table, with the heading row "Right now" where the page's title was.
      const now = models.locator('.page-head.models-now-head');
      assert.deepEqual(await now.getByRole('heading').evaluateAll(headings => headings.map(heading => [heading.tagName, heading.className, heading.textContent])), [['H2', 'section-title', 'Right now']]);
      assert.match(await now.locator('.page-sub').innerText(), /^Observed .+ · covered 9990 ms · basis ProviderReportedCompletedCalls · process started /);
      assert.equal(await button(now, 'About usage measurements').count(), 1);
      await usageTable(models).waitFor(); assert.equal(await usageTable(models).locator('tbody tr').count(), 4);
      await models.getByRole('heading', { level: 2, name: 'Indexing settings', exact: true }).waitFor();
      assert.equal(await models.getByText('Model usage', { exact: true }).count(), 0, 'the title of today\'s section is not shown beside the view');
      assert.equal(await models.evaluate((section, selector) => { const first = section.querySelector(selector), later = section.querySelector('.models-now-head'); return first.parentElement === later.parentElement && first.nextElementSibling === later; }, OUTLET), true, 'the outlet and the heading row are neighbours in one stack');
      assert.equal(await horizontalOverflow(page), false, `${viewport.width}: no sideways overflow`);
      if (viewport === DESKTOP) assert.deepEqual(await distances(page), { underPageHead: PAGE_HEAD_MARGIN + STACK_GAP, aboveRightNow: STACK_GAP, underRightNow: STACK_GAP });
      // The page's question, then the view's two reads, and no other request of the plane.
      assert.deepEqual(fixture.modelsRequests, ['summary', 'summary', 'history/24h']);
      // Left, the outlet is gone and nothing is asked; shown again, the view reads again and the page does not ask again.
      await tab(page, 'Overview').click(); await region(page, 'Overview').waitFor();
      assert.equal(await outlet(page).count(), 0);
      await advanceClock(page, PAST_A_SUMMARY_MS);
      assert.deepEqual(fixture.modelsRequests, ['summary', 'summary', 'history/24h']);
      await tab(page, 'Models').click(); await modelName(page, 'embedding').getByText('EmbeddingGemma 2', { exact: true }).waitFor(); await drawn(page);
      assert.deepEqual(fixture.modelsRequests, ['summary', 'summary', 'history/24h', 'summary', 'history/24h']);
      await context.close();
    }
  });

  await rig.run('the section\'s earlier address #/activity/usage is rewritten in place to #/activity/models, at a first load and as a link, which arrives as a link to the section does, at the place the reader left the section; #models is no address of this dashboard', async () => {
    const { context, page } = await scene(rig, { route: '/activity/usage', configure: fixture => { fixture.models = mock(STEADY); } });
    await modelName(page, 'embedding').getByText('EmbeddingGemma 2', { exact: true }).waitFor();
    assert.deepEqual([await hash(page), await currentTab(page)], ['#/activity/models', ['Models']]);
    // The reader's place in the section, which the router keeps for the section's route and gives a new entry of it.
    await drawn(page);
    await page.evaluate(place => window.scrollTo(0, place), READING_PLACE); await page.waitForFunction(place => scrollY === place, READING_PLACE);
    await tab(page, 'Jobs').click(); await region(page, 'Jobs').waitFor();
    const entries = await page.evaluate(() => history.length);
    // As a link followed in the page: one new entry, rewritten where it stands, and read as the section's own address is.
    await page.evaluate(() => { location.hash = '#/activity/usage?x=1'; });
    await modelName(page, 'embedding').getByText('EmbeddingGemma 2', { exact: true }).waitFor();
    await page.waitForFunction(place => scrollY === place, READING_PLACE);
    assert.deepEqual(await page.evaluate(() => [location.hash, history.length]), ['#/activity/models?x=1', entries + 1]);
    await page.goBack(); await region(page, 'Jobs').waitFor();
    assert.equal(await hash(page), '#/activity/jobs');
    await page.goForward(); await region(page, 'Models').waitFor();
    assert.equal(await hash(page), '#/activity/models?x=1');
    // The shared view is mounted in a page of the dashboard and owns no fragment: #models is any unknown fragment.
    await page.evaluate(() => { location.hash = '#models'; });
    await page.waitForFunction(() => location.hash === '#/search');
    assert.equal(await outlet(page).count(), 0);
    assert.deepEqual(await page.getByRole('navigation', { name: 'Main navigation', exact: true }).locator('a[aria-current="page"]').allInnerTexts(), ['Search']);
    await context.close();
  });

  await rig.run('during a change of the embedding model the section shows the notice with its progress and rate in pieces and what the change means for search', async () => {
    const { context, page, fixture } = await scene(rig, { route: '/activity/models', configure: fixture => { fixture.models = mock(CHANGE); } });
    const notice = outlet(page).locator('[data-notice="change"]'); await notice.waitFor();
    assert.equal(await notice.locator('.notice-title').innerText(), 'The embedding model changed: every piece is being embedded again');
    assert.equal(await notice.locator('.models-progress-line > span').first().innerText(), '1,801,857 of 5,812,443 pieces embedded again · 31 %');
    // The rate is read from the hour's history, which the view asks beside the day's.
    await notice.locator('.models-progress-line > .muted').getByText('1,880 pieces per minute over the last hour · about 36 h left at this rate', { exact: true }).waitFor();
    assert.equal(await notice.locator('.models-notice-body > p').last().innerText(), CHANGE_SENTENCE);
    assert.deepEqual(await indexLine(page), ['1,801,857 pieces embedded with this model', '4,010,583 waiting', '3 found by words only', 'of 5,812,443 pieces']);
    assert.deepEqual(await indexHint(page), [WORDS_ONLY_LINE]);
    // Both counts are above 0 here: the second figure's dot has the colour of the plain status (`--neutral-fg`), the third's is amber (`--warn-fg`), and the two differ.
    const [, waiting, apart] = await indexDots(page);
    assert.deepEqual([waiting.dot, apart.dot], [waiting.neutral, apart.warn]);
    assert.notEqual(apart.dot, waiting.dot, 'the dot of "found by words only" is not drawn as the dot of "waiting"');
    assert.deepEqual([...fixture.modelsRequests].sort(), ['history/1h', 'history/24h', 'summary', 'summary']);
    await usageTable(region(page, 'Models')).waitFor();
    await context.close();
  });

  await rig.run('a summary that carries a hold and a change together, as one made while a hold begins or ends can: the section shows the alert of the hold above the parts and the notice of the change in the index, the card of the model the index was built with, and nothing breaks', async () => {
    const { context, page } = await scene(rig, { route: '/activity/models', configure: fixture => {
      // The mockup page of a change, whose service now reports another model than the bound one (an earlier model of the page).
      const answers = mock(CHANGE), embedding = answers.summary.embedding;
      embedding.identity = { state: 'changed', since: '2026-12-05T13:58:00Z', reported: embedding.earlier[1].manifest };
      fixture.models = answers;
    } });
    const hold = outlet(page).locator('[data-notice="hold"]'), change = outlet(page).locator('[data-notice="change"]');
    await hold.waitFor(); await change.waitFor();
    assert.deepEqual([await hold.getAttribute('role'), await hold.locator('.notice-title').innerText()], ['alert', 'The embedding service reports another model than this index was built with']);
    assert.deepEqual(await hold.locator('dl.models-compare dt').allInnerTexts(), ['Reported now', 'Index built with']);
    assert.deepEqual(await hold.locator('.models-notice-body > p:not(.notice-title)').allInnerTexts(), [
      'Nothing is embedded, and semantic and hybrid search are paused, until the server is restarted. Word search continues.',
      'A restart takes the reported model into use and embeds all 5,812,443 pieces again. If the change of the service was not intended, put the earlier model back: the index then continues as it is.']);
    // The alert stands above the parts; the notice of the change in the part Index, with its progress and its sentence.
    assert.equal(await page.evaluate(selector => { const found = document.querySelector(selector), alert = found.querySelector('[data-notice="hold"]'), notice = found.querySelector('[data-notice="change"]'); return alert.parentElement === found.querySelector('.models') && alert.nextElementSibling.matches('section.models-part') && notice.closest('.models-index') !== null; }, OUTLET), true);
    assert.equal(await change.locator('.notice-title').innerText(), 'The embedding model changed: every piece is being embedded again');
    assert.equal(await change.locator('.models-progress-line > span').first().innerText(), '1,801,857 of 5,812,443 pieces embedded again · 31 %');
    assert.equal(await change.locator('.models-notice-body > p').last().innerText(), CHANGE_SENTENCE);
    const card = outlet(page).locator('[data-role="embedding"]');
    assert.deepEqual([await card.getAttribute('data-state'), await card.locator('.card-head .chip').innerText(), await card.locator('.model-name').innerText()], ['other', 'Service reports another model', 'EmbeddingGemma 2']);
    assert.deepEqual(await indexLine(page), ['1,801,857 pieces embedded with the model the index was built with', '4,010,583 waiting', '3 found by words only', 'of 5,812,443 pieces']);
    assert.deepEqual(await indexHint(page), [wordsOnlyLine('the model the index was built with')]);
    await drawn(page);
    assert.equal(await outlet(page).locator('.models-tiles > .tile').count(), 6);
    await usageTable(region(page, 'Models')).waitFor();
    await context.close();
  });

  await rig.run('a server without the view: while it has not answered the page\'s question the section keeps the view\'s place; its 404 without a Failure takes the outlet away and leaves today\'s section, and nothing more is asked of the plane', async () => {
    const { context, page, fixture } = await scene(rig, { route: '/activity', configure: fixture => { fixture.modelsQuestion = 'held'; } });
    await fixture.waitUntil(() => fixture.modelsRequests.length === 1, 'the page did not ask whether the server has the Models view');
    await tab(page, 'Models').click();
    // The question is under way: the outlet is there, and the view says in its own words what it could not read.
    await outlet(page).locator('[data-notice="summary-failed"]').waitFor();
    assert.equal(await region(page, 'Models').getByRole('heading', { level: 2, name: 'Right now', exact: true }).count(), 1);
    fixture.releaseModelsQuestion();
    const usage = region(page, 'Model usage'); await usage.waitFor();
    assert.deepEqual([await outlet(page).count(), await region(page, 'Models').count(), await usage.getAttribute('data-view')], [0, 0, 'activity-usage']);
    assert.deepEqual(await usage.getByRole('heading').evaluateAll(headings => headings.map(heading => [heading.tagName, heading.textContent])), [['H1', 'Model usage'], ['H2', 'Indexing settings']]);
    await usageTable(usage).waitFor(); assert.equal(await usageTable(usage).locator('tbody tr').count(), 4);
    assert.equal(await usage.locator('.models, .models-now-head, [data-notice], [data-view="models"]').count(), 0, 'nothing of the view is left in today\'s section');
    assert.equal(await button(usage, 'About usage measurements').count(), 1);
    assert.deepEqual([await hash(page), await currentTab(page), await tabLabels(page)], ['#/activity/models', ['Models'], ['Overview', 'Collectors', 'Jobs', 'Models', 'Maintenance']]);
    // Asked: the page's question and the view's one read while its outlet stood. Nothing after the answer, also when the section is shown again.
    assert.deepEqual(fixture.modelsRequests, ['summary', 'summary']);
    await advanceClock(page, PAST_A_SUMMARY_MS);
    await tab(page, 'Overview').click(); await region(page, 'Overview').waitFor();
    await tab(page, 'Models').click(); await usageTable(usage).waitFor();
    assert.deepEqual([fixture.modelsRequests, await outlet(page).count()], [['summary', 'summary'], 0]);
    await context.close();
  });

  await rig.run('a server that never answers the page\'s question: the outlet stays and the view reads the server itself; the page ends its question at the view module\'s own deadline of a request, on the page\'s clock, and not a millisecond before', async () => {
    const failed = [];
    const { context, page, fixture } = await scene(rig, { route: '/activity', configure: (fixture, page) => {
      fixture.models = mock(STEADY); fixture.modelsQuestion = 'unanswered';
      page.on('requestfailed', request => { if (new URL(request.url()).pathname === MODELS_API) failed.push(request.failure().errorText); });
    } });
    // The clock stands still from before the page loaded: the question's deadline is counted from the moment it was sent.
    await fixture.waitUntil(() => fixture.modelsRequests.length === 1, 'the page did not ask whether the server has the Models view');
    await tab(page, 'Models').click();
    await modelName(page, 'embedding').getByText('EmbeddingGemma 2', { exact: true }).waitFor();
    await page.evaluate(selector => { window.modelsOutlet = document.querySelector(selector); }, OUTLET);
    await advanceClock(page, MODELS_REQUEST_TIMEOUT_MS - BEFORE_DEADLINE_MS); await quiesce(page);
    assert.deepEqual(failed, [], 'a millisecond before the deadline the page has not ended its question');
    const ended = page.waitForEvent('requestfailed', request => new URL(request.url()).pathname === MODELS_API);
    await advanceClock(page, BEFORE_DEADLINE_MS);
    await ended;
    assert.deepEqual(failed, ['net::ERR_ABORTED'], 'at the deadline the page ends its one question, and no other request of the plane');
    // Ended so, the question is no "no view": the outlet stays, the very node, with the view in it.
    await quiesce(page);
    assert.equal(await page.evaluate(selector => document.querySelector(selector) === window.modelsOutlet, OUTLET), true);
    assert.equal(await modelName(page, 'embedding').innerText(), 'EmbeddingGemma 2');
    assert.equal(await region(page, 'Model usage').count(), 0);
    await context.close();
  });

  await rig.run('an answer of the page\'s question stands for as long as the page shows that user: when its socket is connected again the section and the view come again and the view reads again, and the question is not asked a second time', async () => {
    const { context, page, fixture } = await scene(rig, { route: '/activity/models', configure: fixture => { fixture.models = mock(STEADY); } });
    await modelName(page, 'embedding').getByText('EmbeddingGemma 2', { exact: true }).waitFor(); await drawn(page);
    // The question and the view's two reads (at this address the view may read before the page has asked).
    assert.deepEqual([...fixture.modelsRequests].sort(), ['history/24h', 'summary', 'summary']);
    fixture.restart();
    // The page shows nothing of the signed-in user until it knows again who that is.
    await outlet(page).waitFor({ state: 'detached' });
    await advanceClockUntil(page, async () => await modelName(page, 'embedding').count() > 0, retryBudgetMillis(connectionConfig), 'the section did not come again after the reconnection');
    await drawn(page);
    assert.deepEqual([...fixture.modelsRequests].sort(), ['history/24h', 'history/24h', 'summary', 'summary', 'summary'], 'the view read again; the page did not ask again');
    await context.close();
  });

  await rig.run('a question that the socket\'s reconnection cuts short: the page gives it up and ends its request; when it shows the same user again it asks once more, and that answer stands: nothing is asked a third time, also after another reconnection', async () => {
    const failed = [], ofPlane = request => new URL(request.url()).pathname === MODELS_API;
    // A server without the view, which holds the page's first question: the section is not open, so the page's questions are the only requests of the plane.
    const { context, page, fixture } = await scene(rig, { route: '/activity', configure: (fixture, page) => {
      fixture.modelsQuestion = 'held';
      page.on('requestfailed', request => { if (ofPlane(request)) failed.push(request.failure().errorText); });
    } });
    await fixture.waitUntil(() => fixture.modelsRequests.length === 1, 'the page did not ask whether the server has the Models view');
    // Both waits begin before the restart; the second is asked for further down, and a failure of it is that step's.
    const ended = page.waitForEvent('requestfailed', ofPlane), answered = page.waitForEvent('requestfinished', ofPlane);
    answered.catch(() => {});
    fixture.restart();
    await ended;
    assert.deepEqual(failed, ['net::ERR_ABORTED'], 'the page ends the request of the question that it gave up');
    await advanceClockUntil(page, async () => fixture.modelsRequests.length === 2, retryBudgetMillis(connectionConfig), 'the page did not ask again when it showed the same user again');
    await answered; await quiesce(page);
    // The second answer stands: the section is today's, and its opening asks nothing.
    await tab(page, 'Models').click();
    const usage = region(page, 'Model usage'); await usageTable(usage).waitFor();
    assert.deepEqual([await outlet(page).count(), fixture.modelsRequests], [0, ['summary', 'summary']]);
    fixture.restart();
    await usage.waitFor({ state: 'detached' });
    await advanceClockUntil(page, async () => await usageTable(usage).count() > 0, retryBudgetMillis(connectionConfig), 'the section did not come again after the second reconnection');
    await quiesce(page);
    assert.deepEqual([await outlet(page).count(), fixture.modelsRequests, failed], [0, ['summary', 'summary'], ['net::ERR_ABORTED']], 'nothing is asked a third time, and no other request was ended');
    await context.close();
  });

  await rig.run('a question that a sign-out cuts short: the page gives it up and ends its request, and no question follows', async () => {
    const failed = [], ofPlane = request => new URL(request.url()).pathname === MODELS_API;
    const { context, page, fixture } = await scene(rig, { route: '/activity', configure: (fixture, page) => {
      fixture.modelsQuestion = 'held';
      page.on('requestfailed', request => { if (ofPlane(request)) failed.push(request.failure().errorText); });
    } });
    await fixture.waitUntil(() => fixture.modelsRequests.length === 1, 'the page did not ask whether the server has the Models view');
    const ended = page.waitForEvent('requestfailed', ofPlane);
    await page.getByRole('button', { name: fixture.user.login, exact: true }).click(); await page.getByRole('menuitem', { name: 'Sign out', exact: true }).click();
    await ended;
    assert.deepEqual(failed, ['net::ERR_ABORTED'], 'the page ends the request of the question that it gave up');
    await page.getByRole('heading', { name: SIGN_IN }).waitFor();
    assert.equal(fixture.accountRequests.filter(request => request.path.endsWith('/logout')).length, 1);
    // No user is shown: nothing is asked, however long the page stands.
    await advanceClock(page, PAST_A_SUMMARY_MS); await quiesce(page);
    assert.deepEqual([fixture.modelsRequests, failed], [['summary'], ['net::ERR_ABORTED']], 'no question follows a sign-out');
    await context.close();
  });

  await rig.run('the built dashboard under the server\'s content security policy: the shared view\'s three files stand beside each other at the root, the page loads them after the account module\'s, the view draws and the policy refuses nothing', async () => {
    const directory = await mkdtemp(join(tmpdir(), 'chronicle-models-bundle-'));
    const csp = "default-src 'self'; connect-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; object-src 'none'; base-uri 'none'; frame-ancestors 'none'";
    const types = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.woff2': 'font/woff2', '.txt': 'text/plain' };
    assert.ok((await readFile(resolve(WEB_ROOT, '../server/src/main/scala/chronicle/Http.scala'), 'utf8')).includes(`"${csp}"`), 'the policy is the server\'s');
    await build({ root: WEB_ROOT, logLevel: 'warn', build: { outDir: directory, emptyOutDir: true } });
    for (const name of ['models.js', 'models-client.js', 'models.css']) assert.ok(existsSync(join(directory, name)), `${name} is in the built dashboard`);
    const server = httpServer(async (request, response) => {
      const pathname = new URL(request.url, 'http://synthetic.invalid').pathname, file = resolve(directory, `.${pathname === '/' ? '/index.html' : pathname}`);
      if (!file.startsWith(`${directory}/`)) { response.writeHead(403); response.end(); return; }
      try { const body = await readFile(file); response.writeHead(200, { 'Content-Type': types[extname(file)] ?? 'application/octet-stream', 'Content-Security-Policy': csp, 'X-Content-Type-Options': 'nosniff' }); response.end(body); }
      catch { response.writeHead(404); response.end(); }
    });
    await new Promise(listening => server.listen(0, '127.0.0.1', listening));
    try {
      const context = await rig.browser.newContext({ viewport: DESKTOP }), page = await context.newPage(), fixture = new Goal50Fixture();
      await context.addInitScript(() => { window.modelsViolations = []; document.addEventListener('securitypolicyviolation', event => window.modelsViolations.push(`${event.effectiveDirective}: ${event.blockedURI}`)); });
      page.on('pageerror', error => rig.errors.push(error.message));
      fixture.holdHints = true; fixture.models = mock(STEADY);
      await fixture.install(page); await page.goto(`http://127.0.0.1:${server.address().port}/#/activity/models`);
      await modelName(page, 'embedding').getByText('EmbeddingGemma 2', { exact: true }).waitFor();
      await outlet(page).locator('[data-chart="latency"] svg.chart path.series-line').first().waitFor({ state: 'attached' });
      await usageTable(region(page, 'Models')).waitFor();
      // The page as built: the view's module after the account module's, its style sheet after the account's.
      assert.deepEqual(await page.evaluate(() => [...document.querySelectorAll('script[src="/account.js"], script[src="/models.js"]')].map(script => [script.getAttribute('src'), script.type])), [['/account.js', 'module'], ['/models.js', 'module']]);
      assert.deepEqual(await page.evaluate(() => [...document.querySelectorAll('link[rel="stylesheet"]')].map(link => link.getAttribute('href')).filter(href => !href.startsWith('/assets/')).slice(-2)), ['/account.css', '/models.css']);
      // Both style sheets rule: the view's own, and the dashboard's rule for the heading row under the view.
      assert.deepEqual(await page.evaluate(() => [getComputedStyle(document.querySelector('.models')).display, getComputedStyle(document.querySelector('.models-now-head')).marginBottom]), ['flex', '0px']);
      assert.deepEqual(await page.evaluate(selector => [document.querySelectorAll(`${selector} [style]`).length, document.querySelectorAll(`${selector} style`).length], OUTLET), [0, 0], 'nothing in the view is styled inline');
      assert.deepEqual(await page.evaluate(() => window.modelsViolations), [], 'the policy refused nothing of the page');
      await context.close();
    } finally {
      await new Promise((closed, failed) => server.close(error => error === undefined ? closed() : failed(error)));
      await rm(directory, { recursive: true, force: true });
    }
  });

  rig.finish();
} finally { await rig.close(); }
