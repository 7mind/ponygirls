// The Models view through a dashboard as a person uses it: open it the way that dashboard opens it, see the model the
// server is configured with, switch the range, pass through an account page and back (a routed dashboard), leave, and
// see that nothing is asked any more. One scenario; the caller starts the dashboard and its server and says how the
// view is opened and left there (README, "Verification"). shared/models-web/tests/browser.mjs runs it against the
// harness; each dashboard's own browser suite runs it against its real server.
import assert from 'node:assert/strict';

const UI_TIMEOUT_MS = 30_000;
// Longer than the longest interval at which the view reads anything (models-client.js, HISTORY_REFRESH_MS).
const AFTER_LEAVING_MS = 2 * 3_600_000;
const SPAN = /^From \d{4}-\d{2}-\d{2} \d{2}:\d{2} to (\d{4}-\d{2}-\d{2} )?\d{2}:\d{2} UTC\.$/;
const OUTLET = '[data-models-outlet]';

/**
 * @param {object} flow
 * @param {import('playwright-core').Page} flow.page  a page whose clock was installed before the dashboard loaded
 *   (`page.clock.install`): the scenario moves it past the view's longest interval instead of waiting an hour
 * @param {'routed' | 'embedded'} flow.mode  how the dashboard mounts the view
 * @param {() => Promise<void>} flow.open   opens the view as a user of the dashboard does
 * @param {() => Promise<void>} flow.leave  leaves it as a user does
 * @param {string} flow.model  the title of the embedding card for the model the server is configured with
 * @param {() => string[]} flow.requests  the resources of /api/models/v1 asked so far ('summary', 'history/24h', …)
 * @param {null | (() => Promise<void>)} flow.account  routed: opens an account page from the view; embedded: null
 */
export async function modelsViewFlow({ page, mode, open, leave, model, requests, account }) {
  if (mode !== 'routed' && mode !== 'embedded') throw new Error(`No such mode of the Models view: ${mode}`);
  if ((mode === 'routed') !== (account !== null)) throw new Error('A routed dashboard names its account page; an embedded one has none to pass through');
  const outlet = page.locator(OUTLET);
  const step = async (name, body) => { try { await body(); } catch (cause) { throw new Error(`Models view, step "${name}": ${cause.message}`, { cause }); } };
  const shown = async () => {
    await outlet.getByRole('heading', { level: 1, name: 'Models', exact: true }).waitFor({ timeout: UI_TIMEOUT_MS });
    await outlet.locator('[data-role="embedding"] .model-name').getByText(model, { exact: true }).waitFor({ timeout: UI_TIMEOUT_MS });
  };

  await step('open the view and see the configured model', async () => {
    await open();
    await shown();
    assert.equal(await outlet.getAttribute('data-models-outlet'), mode);
    assert.ok(requests().includes('summary'), 'the summary was asked');
  });
  await step('switch the range', async () => {
    const range = outlet.getByRole('group', { name: 'Range', exact: true });
    await range.getByRole('button', { name: '7 d', exact: true }).click();
    await range.locator('button[aria-pressed="true"]').getByText('7 d', { exact: true }).waitFor({ timeout: UI_TIMEOUT_MS });
    await page.waitForFunction(pattern => new RegExp(pattern).test(document.querySelector('[data-models-span]').textContent), SPAN.source, { timeout: UI_TIMEOUT_MS });
    assert.ok(requests().includes('history/7d'), 'the history of the chosen range was asked');
    assert.equal(await outlet.locator('.models-tiles > .tile').count(), 6);
  });
  if (account !== null) {
    await step('an account page and back', async () => {
      await account();
      await page.waitForFunction(selector => window.location.hash.startsWith('#account') && document.querySelector(selector).hidden, OUTLET, { timeout: UI_TIMEOUT_MS });
      await page.goBack();
      await shown();
    });
  }
  await step('leave, and nothing is asked any more', async () => {
    await leave();
    await page.waitForFunction(selector => { const found = document.querySelector(selector); return found === null || found.childElementCount === 0; }, OUTLET, { timeout: UI_TIMEOUT_MS });
    const before = requests().length;
    await page.clock.fastForward(AFTER_LEAVING_MS);
    // A round trip to the page: a request made by a timer that fired has been reported by now.
    await page.evaluate(() => null);
    assert.equal(requests().length, before, 'no request of the view after it was left');
  });
}
