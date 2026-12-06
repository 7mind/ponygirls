/**
 * The dashboard's Models view against the real server: the one place where the packaged executable's own loop (it
 * writes the models' readings at the minute boundaries of its clock), its plane behind the server's admission and the
 * rendered proxy, and the page meet. The dashboard's own Chromium cases answer `/api/models/v1` from example answers
 * of the shared plane, and the server's suites have no page. It is the check of the view's mounting and runs alone
 * (`run.sh models-view`); in the order of a whole run it is the last of part C.
 *
 * The scenario switches `serve` to the module's second rendering, which names the run's scripted embedding endpoint as
 * `retrieval.embedding` (a declared model), with the units a changed configuration restarts. Through the proxy
 * without a page, the view's resource refuses a request without a credential (`unauthorized`) and a bearer token
 * (`forbidden`), as the server's suites hold of the server alone. Then, in alice's tab:
 *
 * - the user menu offers "Models" in a group of its own, and the view shows the card of the declared model with
 *   "Declared in configuration";
 * - the scenario reads from the view, as it is, what the hour's data lists for the minute the clock is in: the calls
 *   of the documents' client and of the queries' client (none while the minute is not recorded);
 * - alice posts in a room of her own and searches it by meaning: calls of the scenario's own through the server, of
 *   both of its embedding clients, in that same minute;
 * - once the server's loop has written that minute, at the boundary that ends it, the view lists it with the queries'
 *   calls grown by the scenario's search and the documents' by at least alice's messages, with a latency and a point
 *   drawn in the Latency chart; the index line counts in messages, its four figures add up, and at least alice's
 *   messages are embedded with the model;
 * - nothing in the view is styled inline (the page's content security policy, as the server sends it through the
 *   proxy: a violation is a console error, which fails a scenario).
 *
 * **Why the growth of one minute.** Nothing that a server recorded before the scenario's own calls can satisfy it. A
 * run's store is one, and in a whole run an earlier scenario's server has written its own minutes under the same
 * adoption, the minute in which it stopped among them. A server that has stopped writes nothing more, and a running one
 * writes a minute only at the boundary that ends it. So what the page lists for the current minute before alice posts
 * is what earlier servers left of it, and stays so; a growth of that minute's calls is this server's loop having
 * written it, the scenario's own calls among them. The reading before, alice's posts, their embedding and her search
 * are therefore placed within one minute of the clock (the host's, which is the server's): where a boundary passed
 * meanwhile, the scenario does them once more in the minute that began (`ROUNDS`).
 *
 * **One bound** (`RECORDED_POINT_MS`). A server has no clock to move, so the scenario waits in real time for one minute
 * boundary of the server, reopening the view as a reader would. Everything it awaits from its first step to its last
 * check is under the one bound: each wait of the page is given what is left of it, each read of the page and each
 * request is raced against what is left of it, and its failure is told from what was read before, by no further read.
 * Indexing is waited for through the endpoint's own events, as search-by-meaning waits (a barrier message in
 * `<room>.index`); the room's id begins with `00-`, so that it sorts before the other rooms of a run.
 */
import assert from "node:assert/strict";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import type { Locator, Page } from "playwright-core";
import { CONCEPT, SCRIPTED_MODEL } from "../../contract-suite/src/embedding/scripted.ts";
import { userButton } from "../lib/browser.ts";
import { raw, requestId } from "../lib/http.ts";
import type { Journal } from "../lib/journal.ts";
import type { Scenario, World } from "../lib/world.ts";

const never = new AbortController().signal;
const MODELS_API = "/api/models/v1";
const OUTLET = "[data-models-outlet]";
/** alice's room messages of one round. */
const MESSAGES = 3;
/** How often the scenario places its reading, its posts and its search in a minute: once more where a boundary passed
 * during the first round. A round that begins at a boundary has the minute before it; the bound ends a third. */
const ROUNDS = 2;
const SEARCH_LIMIT = 10;
/** The pause between two readings of the page while the scenario waits for the loop's write. */
const POLL_MS = 2_000;
const MINUTE_MS = 60_000;
/**
 * The one bound of the scenario, in real time: from its first step (the switch of `serve`) to its last check. What it
 * is for: one minute boundary of the server's clock (the loop writes there the minute that ended and the index as it
 * is then), the loop's write, and a read by the page; the rest of the scenario takes seconds. It is no product
 * deadline. What it bounds: every wait of the page, which is given what is left of it; every read of the page and
 * every request of the scenario, which is raced against what is left of it; and a minute that shows late, which is a
 * failure as one that never shows is. Its failure names the step and what the page listed at the readings before:
 * it reads nothing more. What is lost to it goes on until the driver closes the scenario's profile. Two things are the
 * environment's and not ended by it: the switch of `serve` at the start, whose time counts against the bound, and the
 * switch back after the last check; one that hangs is ended by the scenario's stated limit (`scenarios/index.ts`),
 * with the driver's abandonment.
 */
const RECORDED_POINT_MS = 90_000;
/** The index line's four figures: embedded, waiting, failed, and what the index is to hold; in messages. */
const FIGURES = [/^([0-9,]+) messages? embedded with this model$/, /^([0-9,]+) waiting$/, /^([0-9,]+) failed$/, /^of ([0-9,]+) messages?$/];
const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
type Purpose = "Documents" | "Queries";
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
/** The bound has passed. */
class Late extends Error {}
/** One thing the scenario awaits, under the bound: `work` is given what is left of it, for a wait of the page that
 * takes a timeout, and is raced against it. */
type Bounded = <T>(work: (timeout: number) => Promise<T>) => Promise<T>;

/** Leaves the view by the brand's link and opens it from the user menu: both of its resources are asked at an opening.
 * Then the hour, with its tiles on the page: the hour's history has been read. */
async function reopened(page: Page, bounded: Bounded): Promise<void> {
  await bounded((timeout) => page.locator("a.brand").click({ timeout }));
  await bounded((timeout) => page.waitForFunction((selector) => { const found = document.querySelector<HTMLElement>(selector); return found !== null && found.hidden && found.childElementCount === 0; }, OUTLET, { timeout }));
  await bounded((timeout) => userButton(page, "alice").click({ timeout }));
  await bounded((timeout) => page.getByRole("menu", { name: "Account" }).getByRole("menuitem", { name: "Models", exact: true }).click({ timeout }));
  await bounded((timeout) => heading(page).waitFor({ timeout }));
  const range = outlet(page).getByRole("group", { name: "Range", exact: true });
  await bounded((timeout) => range.getByRole("button", { name: "1 h", exact: true }).click({ timeout }));
  await bounded((timeout) => range.locator('button[aria-pressed="true"]').getByText("1 h", { exact: true }).waitFor({ timeout }));
  await bounded((timeout) => outlet(page).locator(".models-tiles > .tile").first().waitFor({ timeout }));
}

/** The row of the minute `label` in the Latency chart's data, for the calls chosen (`choice`: All, or a client's): its
 * cells after the time, or null while the minute is not recorded. The table is built when the disclosure opens, and
 * again, at once, when the calls are chosen. */
async function rowOf(page: Page, bounded: Bounded, choice: "All" | Purpose, label: string): Promise<string[] | null> {
  const calls = outlet(page).getByRole("group", { name: "Calls", exact: true });
  await bounded((timeout) => calls.getByRole("button", { name: choice, exact: true }).click({ timeout }));
  await bounded((timeout) => calls.locator('button[aria-pressed="true"]').getByText(choice, { exact: true }).waitFor({ timeout }));
  const data = outlet(page).locator('[data-chart="latency"] details.chart-data');
  if (!(await bounded((timeout) => data.evaluate((node) => (node as HTMLDetailsElement).open, undefined, { timeout })))) await bounded((timeout) => data.locator("summary").click({ timeout }));
  await bounded((timeout) => data.locator("tbody tr").first().waitFor({ timeout }));
  const rows = await bounded(() => data.locator("tbody tr").evaluateAll((found) => found.map((row) => ({ recorded: row.getAttribute("data-recorded"), cells: Array.from(row.querySelectorAll("td"), (cell) => cell.textContent ?? "") }))));
  const named = rows.filter((row) => row.cells[0] === label);
  assert.equal(named.length, 1, "the hour's data lists the minute, once");
  return named[0]!.recorded === "true" ? named[0]!.cells.slice(1) : null;
}
/** The calls of each client that the page lists for the minute `label`: none while the minute is not recorded. */
async function callsOf(page: Page, bounded: Bounded, label: string): Promise<Calls> {
  const read = async (purpose: Purpose): Promise<number> => { const row = await rowOf(page, bounded, purpose, label); return row === null ? 0 : count(row[0]!); };
  return { Documents: await read("Documents"), Queries: await read("Queries") };
}
/** The index line as numbers, or null while it is not the four figures (no reading of the index). */
async function figures(page: Page, bounded: Bounded): Promise<number[] | null> {
  const texts = await bounded(() => outlet(page).locator(".models-index .index-figures > span").allInnerTexts());
  if (texts.length !== FIGURES.length) return null;
  const numbers = texts.map((text, index) => FIGURES[index]!.exec(text.trim())?.[1] ?? null);
  assert.ok(numbers.every((number) => number !== null), "the index line has its four figures in Blabber's unit, messages");
  return numbers.map((number) => count(number!));
}

async function run(world: World, journal: Journal): Promise<void> {
  const began = Date.now();
  const deadline = began + RECORDED_POINT_MS;
  /** What the failure of the bound tells: the step it passed at, and what the page listed at the readings before. */
  const told: { step: string; before: Calls | null; last: Calls | null } = { step: "the start", before: null, last: null };
  const step = (text: string): void => { told.step = text; journal.step(text); };
  const listed = (calls: Calls | null): string => calls === null ? "nothing read yet" : `${calls.Documents} calls of documents and ${calls.Queries} of queries`;
  // The readings first: the driver's line shows the beginning of a failure, its journal all of it.
  const late = (): never => assert.fail(`the scenario's one bound of ${RECORDED_POINT_MS / 1000} s passed: alice's minute listed ${listed(told.before)} before her posts, ${listed(told.last)} at the last reading; ` +
    `${Math.round((Date.now() - began) / 1000)} s after the start, at the step "${told.step}" (the bound is for one minute boundary, the loop's write and a read)`);
  const bounded: Bounded = async (work) => {
    const left = deadline - Date.now();
    if (left <= 0) late();
    let timer: ReturnType<typeof setTimeout> | undefined;
    const expired = new Promise<never>((_resolve, reject) => { timer = setTimeout(() => reject(new Late()), left); });
    const working = work(left);
    // Lost to the bound, the work goes on until the scenario's profile is closed: what it comes to then is nobody's.
    working.catch(() => undefined);
    try { return await Promise.race([working, expired]); } catch (error) {
      if (error instanceof Late || (error instanceof Error && error.name === "TimeoutError")) late();
      throw error;
    } finally { clearTimeout(timer); }
  };
  const room = world.unique("00-models");
  const barrier = `${room}.index`;
  const embedding = world.embedding;

  step("serve switched to the rendering with the scripted embedding endpoint (setup, migrate, port check, serve)");
  await world.env.switchServer(world.env.semantic);
  const alice = await bounded(() => world.signedIn("alice")), operator = await bounded(() => world.signedIn("operator"));
  await bounded(() => alice.person().join(new JoinRequest(room, "", undefined), never));
  await bounded(() => operator.person().join(new JoinRequest(barrier, "", undefined), never));

  step("the view's resource through the proxy, without a page: nobody, and a bearer token");
  const host = { Host: new URL(world.origin).host, Accept: "application/json" };
  const refusal = async (headers: Record<string, string>): Promise<[number, string]> => {
    const answer = await bounded(() => raw(world.env.ports.listener, "GET", MODELS_API, headers, null));
    return [answer.status, (JSON.parse(answer.body) as { code: string }).code];
  };
  const token = await bounded(() => alice.issueToken("models"));
  assert.deepEqual([await refusal(host), await refusal({ ...host, Authorization: `Bearer ${token.secret}` })], [[401, "unauthorized"], [403, "forbidden"]],
    "the view's resource refuses nobody as unauthorized and a bearer token as forbidden");
  await bounded(() => alice.revokeToken(token.id));
  journal.check("nobody is answered 401 unauthorized and a bearer token 403 forbidden at /api/models/v1");

  step("alice opens Models from the user menu of her tab");
  const { page } = await bounded(() => world.signedInTab(alice, "#/rooms"));
  await bounded((timeout) => userButton(page, "alice").waitFor({ timeout }));
  await bounded((timeout) => outlet(page).waitFor({ state: "attached", timeout }));
  await bounded((timeout) => userButton(page, "alice").click({ timeout }));
  const menu = page.getByRole("menu", { name: "Account" });
  await bounded((timeout) => menu.getByRole("menuitem", { name: "Models", exact: true }).waitFor({ timeout }));
  assert.deepEqual(await bounded(() => menu.getByRole("menuitem").allInnerTexts()), ["Account", "Access tokens", "Models", "Sign out"], "the user menu offers Models before Sign out");
  await bounded((timeout) => menu.getByRole("menuitem", { name: "Models", exact: true }).click({ timeout }));
  await bounded((timeout) => heading(page).waitFor({ timeout }));
  const card = outlet(page).locator('[data-role="embedding"]');
  await bounded((timeout) => card.locator(".model-name").getByText(SCRIPTED_MODEL, { exact: true }).waitFor({ timeout }));
  assert.equal(await bounded((timeout) => card.getAttribute("data-state", { timeout })), "in-use");
  assert.match(await bounded((timeout) => card.innerText({ timeout })), /Declared in configuration/);
  journal.check("the card of the declared model, in use, declared in configuration");

  step(`the view's reading of the current minute, then the scenario's own calls in that minute: alice posts ${MESSAGES} room messages, the barrier message reaches the endpoint, alice searches the room by meaning`);
  let posted = 0, searches = 0, answered = 0;
  for (let round = 1; told.before === null; round++) {
    assert.ok(round <= ROUNDS, `the reading, alice's posts, their embedding and her search were within one minute of the clock in one of ${ROUNDS} rounds`);
    const begun = Date.now();
    await reopened(page, bounded);
    const before = await callsOf(page, bounded, minuteLabel(begun));
    for (let index = 0; index < MESSAGES; index++) {
      const body = world.body(`${CONCEPT.harbour[1]} at the quay`);
      await bounded(() => alice.person().say(new SayRequest(room, [], body, undefined, requestId()), never));
    }
    posted += MESSAGES;
    const marker = world.body("barrier");
    await bounded(() => operator.person().say(new SayRequest(barrier, [], marker, undefined, requestId()), never));
    await bounded(() => embedding.seen(marker));
    const found = await bounded(() => alice.person().search(new SearchRequest(CONCEPT.harbour[0], SearchMode.Semantic, room, undefined, undefined, false, false, 0, SEARCH_LIMIT), never));
    assert.deepEqual([found.hits.length, found.pending], [posted, 0n], "alice's messages are embedded and found by meaning, nothing of the room pending");
    searches += 1;
    answered = Date.now();
    if (minuteOf(begun) === minuteOf(answered)) told.before = before;
    else journal.check(`round ${round}: a minute boundary passed during it; once more in the minute that began`);
  }
  const before: Calls = told.before;
  const minute = minuteLabel(answered);
  journal.check(`${MESSAGES} messages embedded and found by meaning by one search, within one minute (round ${searches}); before, the page listed for that minute ${listed(before)}`);

  step("the wait for the server's loop: the boundary that ends the minute, in real time");
  let last: Calls = before;
  told.last = last;
  // The reader reads again by leaving the view and opening it.
  while (!(last.Documents > before.Documents && last.Queries > before.Queries)) {
    await bounded((timeout) => new Promise<void>((resolve) => setTimeout(resolve, Math.min(POLL_MS, timeout))));
    await reopened(page, bounded);
    last = await callsOf(page, bounded, minute);
    told.last = last;
  }
  const waited = Math.round((Date.now() - answered) / 1000);
  // Only a search by meaning calls the queries' client, and only the scenario searches: the minute's one search, and
  // beside it at most the search of a round that a boundary ended, whose call the loop may have taken in this minute.
  const grown = last.Queries - before.Queries;
  assert.deepEqual([grown >= 1 && grown <= searches, last.Documents >= before.Documents + MESSAGES], [true, true],
    `the minute's calls grew by the scenario's own: the queries' by its search (1, at most the ${searches} it made), the documents' by at least alice's ${MESSAGES} messages of the minute (now ${listed(last)}, before ${listed(before)})`);
  journal.check(`${waited} s after the search's answer the view lists for the minute ${listed(last)}: the loop's write at its boundary`);

  step("the view opened again, after the write: the index line, the Latency chart and its data, the tile of the calls");
  await reopened(page, bounded);
  const all = await rowOf(page, bounded, "All", minute);
  assert.ok(all !== null && count(all[0]!) >= last.Documents + last.Queries && /^[0-9]/.test(all[1]!), "the minute is listed for all calls with at least the two clients' calls and a median latency");
  const latency = outlet(page).locator('[data-chart="latency"]');
  // A view just opened draws its plots a frame after its tiles (it measures each chart's width first). Drawn, the
  // plot holds the line of an empty hour or a series: a point alone is a marker, which has no box to be seen by.
  await bounded((timeout) => latency.locator('svg.chart .chart-empty, svg.chart [class^="marker-"], svg.chart path.series-line').first().waitFor({ state: "attached", timeout }));
  assert.deepEqual([await bounded(() => latency.locator("svg.chart .chart-empty").count()), await bounded(() => latency.locator('svg.chart [class^="marker-"], svg.chart path.series-line').count()) > 0], [0, true],
    "the Latency chart draws the hour's points");
  const tile = outlet(page).locator(".models-tiles > .tile").filter({ has: page.locator(".tile-label", { hasText: /^Calls$/ }) }).locator(".tile-value");
  assert.ok(count(await bounded((timeout) => tile.innerText({ timeout }))) >= last.Documents + last.Queries, "the tile of the calls counts at least the minute's");
  const read = await figures(page, bounded);
  assert.ok(read !== null, "the index line has its four figures: the loop read the index at the boundary");
  const [embedded, waiting, failed, sources] = read as [number, number, number, number];
  assert.equal(embedded + waiting + failed, sources, "the index line's figures add up: embedded, waiting and failed are the messages the index is to hold");
  assert.ok(embedded >= posted, "at least alice's messages are embedded with the model");
  assert.deepEqual(await bounded(() => page.evaluate((selector) => [document.querySelectorAll(`${selector} [style]`).length, document.querySelectorAll(`${selector} style`).length], OUTLET)), [0, 0],
    "nothing in the view is styled inline");
  const whole = Math.round((Date.now() - began) / 1000);
  world.report(`its last check ${whole} s after its start, of them ${waited} s the wait for the minute's write (the one bound: ${RECORDED_POINT_MS / 1000} s)`);
  journal.check(`the index line reads ${embedded} embedded, ${waiting} waiting, ${failed} failed of ${sources} messages; the minute is listed with a latency and drawn; nothing is styled inline; ${whole} s of the bound's ${RECORDED_POINT_MS / 1000}`);

  journal.step("serve switched back to the rendered unit");
  await world.env.switchServer(world.env.rendered);
}

export const modelsScenario: Scenario = {
  name: "models-view", part: "C", run,
  criterion: "The dashboard's Models view against the real server with the scripted embedding endpoint, through the proxy, under one bound of 90 s of real time from its first step to its last check: without a page the view's resource refuses nobody as unauthorized and a bearer token as forbidden; the user menu offers Models; the view shows the card of the declared model; the view's reading of the current minute, alice's posts, their embedding and her one search by meaning fall within one minute of the clock, and after the boundary that ends it the view lists that minute with the queries' calls grown by the scenario's search and the documents' by at least alice's messages, with a latency, drawn in the Latency chart; the index line counts in messages, its figures add up and at least alice's messages are embedded; nothing in the view is styled inline.",
};
