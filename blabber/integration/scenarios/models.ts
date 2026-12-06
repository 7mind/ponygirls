/**
 * Part C, the dashboard's Models view against the real server: the one place where the packaged executable's own loop
 * (it writes the models' readings at the minute boundaries of its clock), its plane behind the server's admission and
 * the rendered proxy, and the page meet. The dashboard's own Chromium cases answer `/api/models/v1` from example
 * answers of the shared plane, and the server's suites have no page.
 *
 * The scenario switches `serve` to the module's second rendering, which names the run's scripted embedding endpoint as
 * `retrieval.embedding` (a declared model), with the units a changed configuration restarts; at its end it switches
 * back to the rendered unit (else the driver's restoration does). Through the proxy without a page, the view's
 * resource refuses a request without a credential (`unauthorized`) and a bearer token (`forbidden`), as the server's
 * suites hold of the server alone. Then, in alice's tab:
 *
 * - the user menu offers "Models" in a group of its own, and the view shows the card of the declared model with
 *   "Declared in configuration";
 * - alice posts in a room of her own and searches it by meaning, so that the server's two embedding clients, of
 *   documents and of queries, each call the endpoint, all within one minute of the clock;
 * - once the server's loop has written that minute, at the boundary that ends it, the hour's history lists it with
 *   more calls of each client than the page listed for it before alice posted, with a latency and a point drawn in
 *   the Latency chart; the index line counts in messages, its four figures add up, and at least alice's messages are
 *   embedded with the model;
 * - nothing in the view is styled inline (the page's content security policy, as the server sends it through the
 *   proxy: a violation is a console error, which fails a scenario).
 *
 * **Why "more than before", and for one minute.** The run's store is one, and an earlier scenario's server (search by
 * meaning) has written its own minutes under the same adoption, the minute in which it stopped among them. A server
 * that has stopped writes nothing more, and a running one writes a minute only at the boundary that ends it. So what
 * the page lists for the current minute before alice posts is what earlier servers left of it, and stays so; an
 * increase of that minute's calls is this server's loop having written it. alice's posts, their embedding and her
 * search are therefore placed within one minute of the clock (the host's, which is the server's): where a boundary
 * passed meanwhile, the scenario does them once more in the minute that began, at most `ROUNDS` times.
 *
 * A server has no clock to move, so the scenario waits in real time for one minute boundary of the server, reopening
 * the view as a reader would, under one deadline of its own (`RECORDED_POINT_MS`). Indexing is waited for through the
 * endpoint's own events, as search-by-meaning waits (a barrier message in `<room>.index`); the room's id begins with
 * `00-`, so that it sorts before the other rooms of the run.
 */
import assert from "node:assert/strict";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import type { Locator, Page } from "playwright-core";
import { CONCEPT, SCRIPTED_MODEL } from "../../contract-suite/src/embedding/scripted.ts";
import { UI_BOUND_MS, userButton } from "../lib/browser.ts";
import { within } from "../lib/deadline.ts";
import { raw, requestId } from "../lib/http.ts";
import type { Journal } from "../lib/journal.ts";
import type { Scenario, World } from "../lib/world.ts";

const never = new AbortController().signal;
const MODELS_API = "/api/models/v1";
const OUTLET = "[data-models-outlet]";
/** alice's room messages of one round. */
const MESSAGES = 3;
/** How often the scenario places its posts and its search in a minute, a boundary having passed during the round
 * before: the search asks for at most 10 hits, which three rounds' messages stay under. */
const ROUNDS = 3;
const SEARCH_LIMIT = 10;
/** How long the endpoint may take to receive a message's document once it is claimable (a deadline on that event). */
const INDEXED_BOUND_MS = 60_000;
/** The pause between two readings of the page while the scenario waits for the loop's write. */
const POLL_MS = 2_000;
const MINUTE_MS = 60_000;
/**
 * The longest the scenario waits for what the server's loop writes: one minute boundary of the server's clock (the
 * loop writes there the minute that ended and the index as it is then), the loop's write, and a read by the page. It
 * is a bound of this wait alone: no product deadline, and nothing else of the scenario waits for it. It is one
 * deadline, from the answer of alice's search to the reading that lists her minute's calls. What it bounds: the waits
 * for the page, each of which is given what is left of it, and a minute that shows late, which is a failure as one
 * that never shows is. What it does not bound: a read of the page that takes no timeout (the rows of a table as they
 * are). A page that stops answering such a read is ended by the scenario's stated limit (`scenarios/index.ts`), as a
 * failure of that limit and not in this wait's words.
 */
const RECORDED_POINT_MS = 90_000;
/** The index line's four figures: embedded, waiting, failed, and what the index is to hold; in messages. */
const FIGURES = [/^([0-9,]+) messages? embedded with this model$/, /^([0-9,]+) waiting$/, /^([0-9,]+) failed$/, /^of ([0-9,]+) messages?$/];
const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
const PURPOSES = ["Documents", "Queries"] as const;
type Purpose = (typeof PURPOSES)[number];
type Calls = Record<Purpose, number>;

const two = (value: number): string => String(value).padStart(2, "0");
const minuteOf = (ms: number): number => Math.floor(ms / MINUTE_MS);
/** The minute that holds `ms` as the view's data tables name a point of the hour: its start, in UTC ("Dec 5 13:00"). */
const minuteLabel = (ms: number): string => {
  const start = new Date(minuteOf(ms) * MINUTE_MS);
  return `${MONTHS[start.getUTCMonth()]!} ${start.getUTCDate()} ${two(start.getUTCHours())}:${two(start.getUTCMinutes())}`;
};
const count = (text: string): number => {
  assert.match(text, /^[0-9][0-9,]*$/, "a count of the view is digits");
  return Number(text.replaceAll(",", ""));
};
const outlet = (page: Page): Locator => page.locator(OUTLET);
const heading = (page: Page): Locator => outlet(page).getByRole("heading", { level: 1, name: "Models", exact: true });
/** One wait of the page, given how long it may take. */
type Waiting = (wait: (timeout: number) => Promise<unknown>) => Promise<void>;

/** Leaves the view by the brand's link and opens it from the user menu: both of its resources are asked at an opening.
 * Then the hour, with its tiles on the page: the hour's history has been read. */
async function reopened(page: Page, waiting: Waiting): Promise<void> {
  await waiting((timeout) => page.locator("a.brand").click({ timeout }));
  await waiting((timeout) => page.waitForFunction((selector) => { const found = document.querySelector<HTMLElement>(selector); return found !== null && found.hidden && found.childElementCount === 0; }, OUTLET, { timeout }));
  await waiting((timeout) => userButton(page, "alice").click({ timeout }));
  await waiting((timeout) => page.getByRole("menu", { name: "Account" }).getByRole("menuitem", { name: "Models", exact: true }).click({ timeout }));
  await waiting((timeout) => heading(page).waitFor({ timeout }));
  const range = outlet(page).getByRole("group", { name: "Range", exact: true });
  await waiting((timeout) => range.getByRole("button", { name: "1 h", exact: true }).click({ timeout }));
  await waiting((timeout) => range.locator('button[aria-pressed="true"]').getByText("1 h", { exact: true }).waitFor({ timeout }));
  await waiting((timeout) => outlet(page).locator(".models-tiles > .tile").first().waitFor({ timeout }));
}

/** The row of the minute `label` in the Latency chart's data, for the calls chosen (`choice`: All, or a client's): its
 * cells after the time, or null while the minute is not recorded. The table is built when the disclosure opens, and
 * again, at once, when the calls are chosen. */
async function rowOf(page: Page, waiting: Waiting, choice: "All" | Purpose, label: string): Promise<string[] | null> {
  const calls = outlet(page).getByRole("group", { name: "Calls", exact: true });
  await waiting((timeout) => calls.getByRole("button", { name: choice, exact: true }).click({ timeout }));
  await waiting((timeout) => calls.locator('button[aria-pressed="true"]').getByText(choice, { exact: true }).waitFor({ timeout }));
  const data = outlet(page).locator('[data-chart="latency"] details.chart-data');
  let open = false;
  await waiting(async (timeout) => { open = await data.evaluate((node) => (node as HTMLDetailsElement).open, undefined, { timeout }); });
  if (!open) await waiting((timeout) => data.locator("summary").click({ timeout }));
  await waiting((timeout) => data.locator("tbody tr").first().waitFor({ timeout }));
  const rows = await data.locator("tbody tr").evaluateAll((found) => found.map((row) => ({ recorded: row.getAttribute("data-recorded"), cells: Array.from(row.querySelectorAll("td"), (cell) => cell.textContent ?? "") })));
  const named = rows.filter((row) => row.cells[0] === label);
  assert.equal(named.length, 1, "the hour's data lists the minute, once");
  return named[0]!.recorded === "true" ? named[0]!.cells.slice(1) : null;
}
/** The calls of each client that the page lists for the minute `label`: none while the minute is not recorded. */
async function callsOf(page: Page, waiting: Waiting, label: string): Promise<Calls> {
  const read = async (purpose: Purpose): Promise<number> => { const row = await rowOf(page, waiting, purpose, label); return row === null ? 0 : count(row[0]!); };
  return { Documents: await read("Documents"), Queries: await read("Queries") };
}
/** The index line as numbers, or null while it is not the four figures (no reading of the index). */
async function figures(page: Page): Promise<number[] | null> {
  const texts = await outlet(page).locator(".models-index .index-figures > span").allInnerTexts();
  if (texts.length !== FIGURES.length) return null;
  const numbers = texts.map((text, index) => FIGURES[index]!.exec(text.trim())?.[1] ?? null);
  assert.ok(numbers.every((number) => number !== null), "the index line has its four figures in Blabber's unit, messages");
  return numbers.map((number) => count(number!));
}

async function run(world: World, journal: Journal): Promise<void> {
  const room = world.unique("00-models");
  const barrier = `${room}.index`;
  const embedding = world.embedding;

  journal.step("serve switched to the rendering with the scripted embedding endpoint (setup, migrate, port check, serve)");
  await world.env.switchServer(world.env.semantic);
  const alice = await world.signedIn("alice"), operator = await world.signedIn("operator");
  await alice.person().join(new JoinRequest(room, "", undefined), never);
  await operator.person().join(new JoinRequest(barrier, "", undefined), never);

  journal.step("the view's resource through the proxy, without a page: nobody, and a bearer token");
  const host = { Host: new URL(world.origin).host, Accept: "application/json" };
  const refusal = async (headers: Record<string, string>): Promise<[number, string]> => {
    const answer = await raw(world.env.ports.listener, "GET", MODELS_API, headers, null);
    return [answer.status, (JSON.parse(answer.body) as { code: string }).code];
  };
  const token = await alice.issueToken("models");
  assert.deepEqual([await refusal(host), await refusal({ ...host, Authorization: `Bearer ${token.secret}` })], [[401, "unauthorized"], [403, "forbidden"]],
    "the view's resource refuses nobody as unauthorized and a bearer token as forbidden");
  await alice.revokeToken(token.id);
  journal.check("nobody is answered 401 unauthorized and a bearer token 403 forbidden at /api/models/v1");

  journal.step("alice opens Models from the user menu of her tab");
  const { page } = await world.signedInTab(alice, "#/rooms");
  await userButton(page, "alice").waitFor();
  await outlet(page).waitFor({ state: "attached" });
  await userButton(page, "alice").click();
  const menu = page.getByRole("menu", { name: "Account" });
  assert.deepEqual(await menu.getByRole("menuitem").allInnerTexts(), ["Account", "Access tokens", "Models", "Sign out"], "the user menu offers Models before Sign out");
  await menu.getByRole("menuitem", { name: "Models", exact: true }).click();
  await heading(page).waitFor();
  const card = outlet(page).locator('[data-role="embedding"]');
  await card.locator(".model-name").getByText(SCRIPTED_MODEL, { exact: true }).waitFor();
  assert.equal(await card.getAttribute("data-state"), "in-use");
  assert.match(await card.innerText(), /Declared in configuration/);
  journal.check("the card of the declared model, in use, declared in configuration");

  /** A wait of the page under the bound every wait of a page has in a run. */
  const ui: Waiting = async (wait) => { await wait(UI_BOUND_MS); };
  journal.step(`alice posts ${MESSAGES} room messages, the barrier message reaches the endpoint and alice searches the room by meaning, within one minute of the clock`);
  let posted = 0, listedBefore: Calls | null = null, answered = 0;
  for (let round = 1; listedBefore === null; round++) {
    assert.ok(round <= ROUNDS, `alice's posts, their embedding and her search were within one minute of the clock in one of ${ROUNDS} rounds`);
    const begun = Date.now();
    await reopened(page, ui);
    const listed = await callsOf(page, ui, minuteLabel(begun));
    for (let index = 0; index < MESSAGES; index++) await alice.person().say(new SayRequest(room, [], world.body(`${CONCEPT.harbour[1]} at the quay`), undefined, requestId()), never);
    posted += MESSAGES;
    const marker = world.body("barrier");
    await operator.person().say(new SayRequest(barrier, [], marker, undefined, requestId()), never);
    await within(embedding.seen(marker), INDEXED_BOUND_MS, `the barrier message did not reach the embedding endpoint within ${INDEXED_BOUND_MS / 1000} s`);
    const found = await alice.person().search(new SearchRequest(CONCEPT.harbour[0], SearchMode.Semantic, room, undefined, undefined, false, false, 0, SEARCH_LIMIT), never);
    assert.deepEqual([found.hits.length, found.pending], [posted, 0n], "alice's messages are embedded and found by meaning, nothing of the room pending");
    answered = Date.now();
    if (minuteOf(begun) === minuteOf(answered)) listedBefore = listed;
    else journal.check(`round ${round}: a minute boundary passed during it; once more in the minute that began`);
  }
  const before: Calls = listedBefore;
  const minute = minuteLabel(answered);
  journal.check(`${posted} messages embedded and found by meaning within one minute; the page listed ${before.Documents} calls of documents and ${before.Queries} of queries for that minute before`);

  journal.step(`the wait for the server's loop: the boundary that ends the minute, in real time, at most ${RECORDED_POINT_MS / 1000} s`);
  const deadline = answered + RECORDED_POINT_MS;
  let last: Calls = before;
  /** The failure of this wait, in its own words, with what the page listed last (counts: no text of a message is in the view). */
  const late = (): never => assert.fail(`within ${RECORDED_POINT_MS / 1000} s (one minute boundary, the loop's write and a read) the hour lists for alice's minute more calls of documents and of queries ` +
    `than before her posts (${before.Documents} and ${before.Queries}); after ${Math.round((Date.now() - answered) / 1000)} s it lists ${last.Documents} and ${last.Queries}`);
  /** One wait of the page that takes a timeout, given what is left of the bound: that it ran out is this wait's failure. */
  const bounded: Waiting = async (wait) => {
    const left = deadline - Date.now();
    if (left <= 0) late();
    try { await wait(left); } catch (error) {
      if (error instanceof Error && error.name === "TimeoutError") late();
      throw error;
    }
  };
  const written = (): boolean => last.Documents > before.Documents && last.Queries > before.Queries;
  // The reader reads again by leaving the view and opening it.
  while (!written()) {
    await bounded((timeout) => new Promise((resolve) => setTimeout(resolve, Math.min(POLL_MS, timeout))));
    await reopened(page, bounded);
    last = await callsOf(page, bounded, minute);
  }
  // The minute is listed: in time, or this wait has failed like one that never listed it.
  if (Date.now() > deadline) late();
  const waited = Math.round((Date.now() - answered) / 1000);
  world.report(`alice's minute was listed with her calls ${waited} s after her search was answered (bound ${RECORDED_POINT_MS / 1000} s)`);
  journal.check(`after ${waited} s the hour lists ${last.Documents} calls of documents and ${last.Queries} of queries for the minute: the loop's write at its boundary`);

  journal.step("the view opened again, after the write: the index line, the Latency chart and its data, the tile of the calls");
  await reopened(page, ui);
  const all = await rowOf(page, ui, "All", minute);
  assert.ok(all !== null && count(all[0]!) >= last.Documents + last.Queries && /^[0-9]/.test(all[1]!), "the minute is listed for all calls with at least the two clients' calls and a median latency");
  const latency = outlet(page).locator('[data-chart="latency"]');
  // A view just opened draws its plots a frame after its tiles (it measures each chart's width first). Drawn, the
  // plot holds the line of an empty hour or a series: a point alone is a marker, which has no box to be seen by.
  await latency.locator('svg.chart .chart-empty, svg.chart [class^="marker-"], svg.chart path.series-line').first().waitFor({ state: "attached" });
  assert.deepEqual([await latency.locator("svg.chart .chart-empty").count(), await latency.locator('svg.chart [class^="marker-"], svg.chart path.series-line').count() > 0], [0, true],
    "the Latency chart draws the hour's points");
  const tile = outlet(page).locator(".models-tiles > .tile").filter({ has: page.locator(".tile-label", { hasText: /^Calls$/ }) }).locator(".tile-value");
  assert.ok(count(await tile.innerText()) >= last.Documents + last.Queries, "the tile of the calls counts at least the minute's");
  const read = await figures(page);
  assert.ok(read !== null, "the index line has its four figures: the loop read the index at the boundary");
  const [embedded, waiting, failed, sources] = read as [number, number, number, number];
  assert.equal(embedded + waiting + failed, sources, "the index line's figures add up: embedded, waiting and failed are the messages the index is to hold");
  assert.ok(embedded >= posted, "at least alice's messages are embedded with the model");
  assert.deepEqual(await page.evaluate((selector) => [document.querySelectorAll(`${selector} [style]`).length, document.querySelectorAll(`${selector} style`).length], OUTLET), [0, 0],
    "nothing in the view is styled inline");
  journal.check(`the index line reads ${embedded} embedded, ${waiting} waiting, ${failed} failed of ${sources} messages; the minute is listed with a latency and drawn; nothing is styled inline`);

  journal.step("serve switched back to the rendered unit");
  await world.env.switchServer(world.env.rendered);
}

export const modelsScenario: Scenario = {
  name: "models-view", part: "C", run,
  criterion: "The dashboard's Models view against the real server with the scripted embedding endpoint, through the proxy: without a page the view's resource refuses nobody as unauthorized and a bearer token as forbidden; the user menu offers Models; the view shows the card of the declared model; alice's posts, their embedding and her search by meaning fall within one minute of the clock, and after the boundary that ends it (at most 90 s of real time) the hour's history lists that minute with more calls of documents and of queries than the page listed before she posted, with a latency, drawn in the Latency chart; the index line counts in messages, its figures add up and at least alice's messages are embedded; nothing in the view is styled inline.",
};
