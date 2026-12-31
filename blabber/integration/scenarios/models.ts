/**
 * The dashboard's Models view against the real server: the one place where the packaged executable's own loop (it
 * writes the models' readings at the minute boundaries of its clock), its plane behind the server's admission and the
 * rendered proxy, and the page meet. The dashboard's own Chromium cases answer `/api/models/v1` from example answers
 * of the shared plane, and the server's suites have no page. It is the check of the view's mounting and runs alone
 * (`run.sh models-view`); in the order of a whole run it is the last of part C.
 *
 * **Setup**, under the environment's own bounds and the page's: the scenario switches `serve` to the module's second
 * rendering, which names the run's scripted embedding endpoint as `retrieval.embedding` (a declared model), with the
 * units a changed configuration restarts; through the proxy without a page, the view's resource refuses a request
 * without a credential (`unauthorized`) and a bearer token that authenticates (`forbidden`), as the server's suites
 * hold of the server alone; alice's tab is opened.
 *
 * **Then, under one bound** (`RECORDED_POINT_MS`, from the server ready and the page open to the last check):
 *
 * - the user menu offers "Models" in a group of its own, and the view shows the card of the declared model with
 *   "Declared in configuration";
 * - **one round, wholly within one minute of the clock** (the host's, which is the server's). Where fewer seconds
 *   than a round is allowed (`ROUND_ALLOWANCE_MS`) are left of the current minute, the scenario first waits for the
 *   next minute's start. The round: the view's reading of the minute the clock is in, as the page lists it; alice's
 *   three messages in a room of her own; a barrier message that reaches the endpoint; her one search of the room by
 *   meaning. A round that has not ended before the minute's boundary fails the scenario, with that as its message
 *   and the host's load: there is no second round;
 * - **the witness is the point of exactly that minute.** A server writes a minute at the boundary that ends it, so
 *   the server the scenario started has not recorded the point while the round runs; a server of an earlier scenario
 *   of a whole run may have written its part of that minute when it stopped ("Why the reading before", below). Once
 *   the page lists the point, its calls of the queries' client are exactly the round's one search more than the
 *   reading before the round, and its calls of the documents' client at least alice's three messages more (a server
 *   just started may embed other messages of the run in that minute), and its row has a median latency. Beside
 *   that row the scenario reads that the Latency chart draws points of the hour (it does not tell which drawn
 *   point is that minute's), that the tile of the calls counts at least the minute's, and that the index line
 *   counts in messages, its four figures add up and at least alice's messages are embedded with the model;
 * - nothing in the view is styled inline (the page's content security policy, as the server sends it through the
 *   proxy: a violation is a console error, which fails a scenario).
 *
 * **Where the page shows a minute's figures.** At the range "1 h" a point of the charts is a minute. The Latency
 * chart's data (its disclosure "Data") is a table of a row a point, newest first: the first cell names the minute by
 * its start in UTC ("Dec 5 13:00"); a row of a recorded minute has `data-recorded="true"`, and its next cells are the
 * minute's calls (completed, cancelled and failed together) and its median, 95th and 99th percentile latency. The
 * group "Calls" narrows every figure to one client: "Queries", "Documents", or "All". So the minute's query calls are
 * the second cell of the minute's row with "Queries" chosen, its document calls the same cell with "Documents", and
 * its median latency the third cell with "All".
 *
 * **Why the reading before.** With the scenario alone the minute is not recorded before its boundary, and the reading
 * is none. In a whole run an earlier scenario's server with the endpoint may have stopped in this very minute and
 * written it then; a stopped server writes nothing more, so what the page lists of the minute before the round stays
 * what earlier servers left of it, and the count is exact beside it. Nothing but a search by meaning calls the
 * queries' client, and nothing but this round searches on the server the scenario started.
 *
 * Indexing is waited for through the endpoint's own events, as search-by-meaning waits (a barrier message in
 * `<room>.index`); the room's id begins with `00-`, so that it sorts before the other rooms of a run.
 */
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { decodeModelsResponse, UEBA_MEDIA_TYPE } from "../../../shared/models-web/models-ueba.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import type { Locator, Page } from "playwright-core";
import { CONCEPT, SCRIPTED_MODEL } from "../../contract-suite/src/embedding/scripted.ts";
import { userButton } from "../lib/browser.ts";
import { raw, requestId, uebaBody } from "../lib/http.ts";
import type { Journal } from "../lib/journal.ts";
import type { Scenario, World } from "../lib/world.ts";

const never = new AbortController().signal;
const MODELS_API = "/api/models/v1";
const OUTLET = "[data-models-outlet]";
/** The round: alice's room messages, and her searches by meaning. */
const MESSAGES = 3;
const SEARCHES = 1;
const SEARCH_LIMIT = 10;
const MINUTE_MS = 60_000;
/**
 * What a round is allowed: with fewer milliseconds left of the current minute, the scenario waits for the next
 * minute's start before it begins the round. A round (the view opened and its reading of the minute, three posts, the
 * barrier at the endpoint, one search) took 0.6 to 1.0 s in the runs of 2026-12-06 at loads of 32 to 58, below the
 * driver's own gate of 60: eight times the longest. A round that ends after its minute's boundary all the same is a
 * failure of the scenario by the host's load.
 */
const ROUND_ALLOWANCE_MS = 8_000;
/** The pause between two readings of the page while the scenario waits for the loop's write. */
const POLL_MS = 2_000;
/** The server loop's own wait for its probe of the index, which precedes its write (`ModelReadingsWriter.ProbeDeadline`). */
const PROBE_DEADLINE_MS = 5_000;
/** What the scenario allows the loop beside its probe: to wake at the boundary and to write the minute. The server
 * gives no bound for it: a pass writes what waits before it writes the minute, and the loop's first cycle runs its
 * upkeep before it reads the clock for its first sleep. */
const WRITE_ALLOWANCE_MS = 3_000;
/** What the scenario allows one reading of the page: the view left and opened, the hour chosen, the rows read (0.3 to
 * 0.4 s in the same runs). No bound of the server's or of the page's. */
const READING_ALLOWANCE_MS = 2_500;
/**
 * The one bound of the scenario's check, in real time: it begins when the server is ready and the page is open, and
 * ends with the last check. Setup is before it and keeps its own bounds (the environment's for the switch of `serve`
 * and its ready line, the page's for its opening, the scenario's limit in `scenarios/index.ts` around all). A server
 * has no clock to move, so the scenario waits for one minute boundary of the server. `BUDGET` is what the scenario
 * allows each part of that, term by term, and their sum is below the bound. The terms are allowances, not a
 * server's guarantees: only the minute, the round's allowance (kept by construction) and the loop's own deadline
 * for its probe are fixed; the loop's wake and write and a reading of the page are the scenario's own figures, set
 * above what was measured (from the boundary to a reading that listed the point: 0.4 to 2.4 s in four runs of
 * 2026-12-06 at loads of 15 to 26, where the terms allow 15 s). A part that takes longer than its allowance on a
 * loaded host makes the scenario fail at the bound, or on the count where the loop's pass at a boundary is so late
 * that calls of the round fall to another minute (after the wait the round begins at a minute's start, which is when
 * the loop takes the minute before). Both are failures by the host's load and say nothing of the view. It is no
 * product deadline.
 *
 * What it bounds: every wait of the page, which is given what is left of it; every read of the page and every request
 * of the scenario, which is raced against what is left of it; the wait for the minute's start; and a point that shows
 * late, which is a failure as one that never shows is. Its failure names the step and what the page listed at the
 * readings before: it reads nothing more. What is lost to it goes on until the driver closes the scenario's profile.
 */
const RECORDED_POINT_MS = 90_000;
/** The bound's arithmetic: what the scenario allows each part, in the order they follow one another. */
const BUDGET = {
  /** The entry in the user menu and the card of the model: one reading of the page. */
  entryAndCard: READING_ALLOWANCE_MS,
  /** The wait for the next minute's start: taken with less than a round's allowance left, so shorter than it. */
  nextMinute: ROUND_ALLOWANCE_MS,
  /** From the round's start to the boundary that ends its minute: the round itself lies in it. */
  toBoundary: MINUTE_MS,
  /** The loop at the boundary: its probe of the index, then its wake and its write of the minute. */
  probe: PROBE_DEADLINE_MS,
  write: WRITE_ALLOWANCE_MS,
  /** Until a reading shows the point: the reading under way when the write lands, the pause, the next reading. */
  shown: READING_ALLOWANCE_MS + POLL_MS + READING_ALLOWANCE_MS,
  /** The view opened once more and read: the last checks. */
  lastReading: READING_ALLOWANCE_MS,
};
const BUDGET_MS = Object.values(BUDGET).reduce((sum, term) => sum + term, 0);
assert.ok(BUDGET_MS < RECORDED_POINT_MS, `the bound's terms (${BUDGET_MS} ms) are below the bound (${RECORDED_POINT_MS} ms)`);
/** The index line's four figures: embedded, waiting, failed, and what the index is to hold; in messages. */
const FIGURES = [/^([0-9,]+) messages? embedded with this model$/, /^([0-9,]+) waiting$/, /^([0-9,]+) failed$/, /^of ([0-9,]+) messages?$/];
const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
type Purpose = "Documents" | "Queries";
/** What the page lists of one minute: whether its point is recorded, and its calls of each client (none while it is not). */
interface Listed { recorded: boolean; Documents: number; Queries: number }

const two = (value: number): string => String(value).padStart(2, "0");
const minuteOf = (ms: number): number => Math.floor(ms / MINUTE_MS);
/** The minute that holds `ms` as the view's data tables name a point of the hour: its start, in UTC ("Dec 5 13:00"). */
const minuteLabel = (ms: number): string => {
  const start = new Date(minuteOf(ms) * MINUTE_MS);
  return `${MONTHS[start.getUTCMonth()]!} ${start.getUTCDate()} ${two(start.getUTCHours())}:${two(start.getUTCMinutes())}`;
};
const seconds = (ms: number): string => (ms / 1000).toFixed(1);
const loadAverage = (): string => readFileSync("/proc/loadavg", "utf8").split(" ")[0]!;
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
 * cells after the time (the minute's calls, then its median, 95th and 99th percentile latency), or null while the
 * minute is not recorded. The table is built when the disclosure opens, and again, at once, when the calls are chosen. */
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
/** What the page lists of the minute `label`: its point recorded or not, and the calls of each client. The two
 * figures are of one answer of the history where the view was opened for this reading (it reads the hour again a
 * minute later); a reading that has the point for one client and not for the other met such a second answer, and
 * counts as not recorded. */
async function listedOf(page: Page, bounded: Bounded, label: string): Promise<Listed> {
  const documents = await rowOf(page, bounded, "Documents", label), queries = await rowOf(page, bounded, "Queries", label);
  return documents === null || queries === null ? { recorded: false, Documents: 0, Queries: 0 } : { recorded: true, Documents: count(documents[0]!), Queries: count(queries[0]!) };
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
  const room = world.unique("00-models");
  const barrier = `${room}.index`;
  const embedding = world.embedding;

  // Setup, before the bound: each part under the bound it has (the environment's, a request's, the page's).
  journal.step("serve switched to the rendering with the scripted embedding endpoint (setup, migrate, port check, serve)");
  await world.env.switchServer(world.env.semantic);
  const alice = await world.signedIn("alice"), operator = await world.signedIn("operator");
  await alice.person().join(new JoinRequest(room, "", undefined), never);
  await operator.person().join(new JoinRequest(barrier, "", undefined), never);

  journal.step("the view's resource through the proxy, without a page: nobody, and a bearer token");
  const host = { Host: new URL(world.origin).host, Accept: UEBA_MEDIA_TYPE };
  const refusal = async (headers: Record<string, string>): Promise<[number, string]> => {
    const answer = await raw(world.env.ports.listener, "GET", MODELS_API, headers, null);
    return [answer.status, (decodeModelsResponse(MODELS_API, answer.status, uebaBody(answer)) as { code: string }).code];
  };
  const token = await alice.issueToken("models");
  assert.deepEqual([await refusal(host), await refusal({ ...host, Authorization: `Bearer ${token.secret}` })], [[401, "unauthorized"], [403, "forbidden"]],
    "the view's resource refuses nobody as unauthorized and a bearer token that authenticates as forbidden");
  await alice.revokeToken(token.id);
  journal.check("nobody is answered 401 unauthorized and an issued bearer token 403 forbidden at /api/models/v1");

  journal.step("alice's tab is opened");
  const { page } = await world.signedInTab(alice, "#/rooms");
  await userButton(page, "alice").waitFor();
  await outlet(page).waitFor({ state: "attached" });

  // The bound begins: the server is ready and the page is open.
  const began = Date.now();
  const deadline = began + RECORDED_POINT_MS;
  /** What the failure of the bound tells: the step it passed at, and what the page listed at the readings before. */
  const told: { step: string; before: Listed | null; last: Listed | null } = { step: "the opening of the page", before: null, last: null };
  const step = (text: string): void => { told.step = text; journal.step(text); };
  const listed = (reading: Listed | null): string => reading === null ? "nothing read yet"
    : `${reading.recorded ? "a recorded point with" : "no recorded point,"} ${reading.Documents} calls of documents and ${reading.Queries} of queries`;
  // The readings first: the driver's line shows the beginning of a failure, its journal all of it.
  const late = (): never => assert.fail(`the bound of ${RECORDED_POINT_MS / 1000} s passed: the round's minute listed ${listed(told.before)} before the round, ${listed(told.last)} at the last reading; ` +
    `${Math.round((Date.now() - began) / 1000)} s after the page was open, at the step "${told.step}" (the bound's terms come to ${BUDGET_MS / 1000} s)`);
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
  const pause = (ms: number): Promise<void> => bounded((timeout) => new Promise<void>((resolve) => setTimeout(resolve, Math.min(ms, timeout))));

  step("alice opens Models from the user menu of her tab");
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

  // The round lies within one minute by construction: with less than its allowance left, it begins with the next.
  // One reading of the clock gives both whether to wait and until when: with a second reading for the start, a
  // boundary between the two would make it the start of the minute after the next, and the wait a minute long.
  const clock = Date.now();
  const left = MINUTE_MS - clock % MINUTE_MS;
  const start = clock + left;
  const waitedForMinute = left < ROUND_ALLOWANCE_MS;
  if (waitedForMinute) {
    step(`${seconds(left)} s are left of the minute, fewer than a round is allowed (${ROUND_ALLOWANCE_MS / 1000} s): the wait for the next minute's start`);
    // A timer may fire a moment early: the clock decides.
    while (Date.now() < start) await pause(start - Date.now());
  }
  step(`the round, within one minute: the view's reading of the minute, alice's ${MESSAGES} room messages, the barrier message at the endpoint, her ${SEARCHES} search of the room by meaning`);
  const begun = Date.now();
  await reopened(page, bounded);
  const before = await listedOf(page, bounded, minuteLabel(begun));
  told.before = before;
  told.last = before;
  for (let index = 0; index < MESSAGES; index++) {
    const body = world.body(`${CONCEPT.harbour[1]} at the quay`);
    await bounded(() => alice.person().say(new SayRequest(room, [], body, undefined, requestId()), never));
  }
  const marker = world.body("barrier");
  await bounded(() => operator.person().say(new SayRequest(barrier, [], marker, undefined, requestId()), never));
  await bounded(() => embedding.seen(marker));
  for (let index = 0; index < SEARCHES; index++) {
    const found = await bounded(() => alice.person().search(new SearchRequest(CONCEPT.harbour[0], SearchMode.Semantic, room, undefined, undefined, false, false, 0, SEARCH_LIMIT), never));
    assert.deepEqual([found.hits.length, found.pending], [MESSAGES, 0n], "alice's messages are embedded and found by meaning, nothing of the room pending");
  }
  const ended = Date.now();
  const boundary = (minuteOf(begun) + 1) * MINUTE_MS;
  const beganAt = seconds(begun % MINUTE_MS);
  // No second round: one that a boundary cut cannot say which minute its calls are in.
  if (ended >= boundary) assert.fail(`the round did not end within the minute it began in: it began at second ${beganAt} of the minute${waitedForMinute ? ", after the wait for the minute's start," : ""} and ended ` +
    `${seconds(ended - boundary)} s after the boundary, having taken ${seconds(ended - begun)} s where ${ROUND_ALLOWANCE_MS / 1000} s are allowed; the host's 1-minute load is ${loadAverage()}: a failure by the host's load; the minute's point was not checked`);
  const minute = minuteLabel(begun);
  journal.check(`the round began at second ${beganAt} of its minute${waitedForMinute ? " (after the wait for the minute's start)" : ""} and took ${seconds(ended - begun)} s, ${seconds(boundary - ended)} s before the boundary; ` +
    `before it the page listed for the minute ${listed(before)}`);

  step("the wait for the server's loop: the boundary that ends the round's minute, in real time, and its write");
  // The point of the round's minute is listed once the loop has written the minute: recorded where it was not, or
  // grown where an earlier server had written its part of the minute. The reader reads again by leaving the view and
  // opening it.
  const written = (reading: Listed): boolean => reading.recorded && (!before.recorded || reading.Documents > before.Documents || reading.Queries > before.Queries);
  let seen = before;
  while (!written(seen)) {
    await pause(POLL_MS);
    await reopened(page, bounded);
    seen = await listedOf(page, bounded, minute);
    told.last = seen;
  }
  const waited = Date.now() - ended;
  journal.check(`${seconds(waited)} s after the round the view lists the minute's point`);

  step("the view opened again, after the write: the minute's point, its latency, the Latency chart, the tile of the calls, the index line");
  await reopened(page, bounded);
  // The witness, read from an opening that began after the point was seen: both figures are of one answer.
  const last = await listedOf(page, bounded, minute);
  told.last = last;
  assert.deepEqual([last.recorded, last.Queries, last.Documents >= before.Documents + MESSAGES], [true, before.Queries + SEARCHES, true],
    `the point of the round's minute lists ${last.Queries} calls of queries where exactly ${before.Queries + SEARCHES} are the round's (${before.Queries} before it and its ${SEARCHES} search), ` +
    `and ${last.Documents} of documents where at least ${before.Documents + MESSAGES} are (${before.Documents} before it and alice's ${MESSAGES} messages)${last.recorded ? "" : "; the point is not recorded"}`);
  const all = await rowOf(page, bounded, "All", minute);
  assert.ok(all !== null && count(all[0]!) >= last.Documents + last.Queries && /^[0-9]/.test(all[1]!), "the minute is listed for all calls with at least the two clients' calls and a median latency");
  const latency = outlet(page).locator('[data-chart="latency"]');
  // A view just opened draws its plots a frame after its tiles (it measures each chart's width first). Drawn, the
  // plot holds the line of an empty hour or a series: a point alone is a marker, which has no box to be seen by.
  await bounded((timeout) => latency.locator('svg.chart .chart-empty, svg.chart [class^="marker-"], svg.chart path.series-line').first().waitFor({ state: "attached", timeout }));
  assert.deepEqual([await bounded(() => latency.locator("svg.chart .chart-empty").count()), await bounded(() => latency.locator('svg.chart [class^="marker-"], svg.chart path.series-line').count()) > 0], [0, true],
    "the Latency chart draws points of the hour");
  const tile = outlet(page).locator(".models-tiles > .tile").filter({ has: page.locator(".tile-label", { hasText: /^Calls$/ }) }).locator(".tile-value");
  assert.ok(count(await bounded((timeout) => tile.innerText({ timeout }))) >= last.Documents + last.Queries, "the tile of the calls counts at least the minute's");
  const read = await figures(page, bounded);
  assert.ok(read !== null, "the index line has its four figures: the loop read the index at the boundary");
  const [embedded, waiting, failed, sources] = read as [number, number, number, number];
  assert.equal(embedded + waiting + failed, sources, "the index line's figures add up: embedded, waiting and failed are the messages the index is to hold");
  assert.ok(embedded >= MESSAGES, "at least alice's messages are embedded with the model");
  assert.deepEqual(await bounded(() => page.evaluate((selector) => [document.querySelectorAll(`${selector} [style]`).length, document.querySelectorAll(`${selector} style`).length], OUTLET)), [0, 0],
    "nothing in the view is styled inline");
  const whole = Date.now() - began;
  world.report(`the round began at second ${beganAt} of its minute (${waitedForMinute ? `after a wait of ${seconds(left)} s for the minute's start` : "no wait for the minute's start"}) and took ${seconds(ended - begun)} s; ` +
    `its point was listed ${seconds(waited)} s after the round; the last check ${seconds(whole)} s into the bound of ${RECORDED_POINT_MS / 1000} s`);
  journal.check(`the index line reads ${embedded} embedded, ${waiting} waiting, ${failed} failed of ${sources} messages; the minute's row has a median latency; the Latency chart draws points of the hour; nothing is styled inline; ${seconds(whole)} s of the bound's ${RECORDED_POINT_MS / 1000}`);

  journal.step("serve switched back to the rendered unit");
  await world.env.switchServer(world.env.rendered);
}

export const modelsScenario: Scenario = {
  name: "models-view", part: "C", run,
  criterion: "The dashboard's Models view against the real server with the scripted embedding endpoint, through the proxy. Setup (the server switched and ready; without a page the view's resource refuses nobody as unauthorized and a bearer token as forbidden; alice's tab open), then under one bound of 90 s of real time to the last check: the user menu offers Models; the view shows the card of the declared model; one round (the view's reading of the current minute, alice's three messages, their embedding, her one search by meaning) lies wholly within one minute of the clock, begun at the next minute's start where fewer seconds than a round is allowed are left, and fails the scenario if it does not; after the boundary the view lists the point of exactly that minute (its row in the Latency chart's data) with exactly one call of the queries' client more than before the round, at least three of the documents', and a median latency; the Latency chart draws points of the hour; the index line counts in messages, its figures add up and at least alice's messages are embedded; nothing in the view is styled inline.",
};
