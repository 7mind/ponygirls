/**
 * Part C, search by meaning against the real server (the brief's addition to the block: no other check runs the real
 * server's Semantic and Hybrid modes through the dashboard), and the block's conditional scenario of a real embedding
 * endpoint.
 *
 * The scenario switches `serve` to the module's second rendering, which names the run's scripted embedding endpoint as
 * `retrieval.embedding` (the contract suite's endpoint and vectors behind the driver's recorder, `lib/embedding.ts`),
 * with the units a changed configuration restarts; at its end it switches back to the rendered unit (else the driver's
 * restoration does). Every criterion is judged through the dashboard in Chromium (alice's tab, the room's search):
 *
 * - a message that shares no word with the query (bob's "anchorage …" for the query "harbour") is a hit in Semantic mode
 *   and not in Lexical, where nothing of the room matches;
 * - the summary's words for a candidate window: `Mode Semantic (chosen) · N messages in the candidate window of 1,000 ·
 *   in ROOM`, N the number of hits on the page;
 * - a direct message between two other accounts (bob to the operator) is neither shown nor counted for alice, a third
 *   member: her hits and N are exactly the room messages; the control, bob's search (API), counts and returns it;
 * - with bob's indexing preference turned off (in bob's tab, the account page), no input holding the text of bob's later
 *   message reaches the endpoint by the time a barrier message posted after it has (the recorder's inputs, compared by
 *   the message's text, never printed), and neither of bob's messages is found by meaning; turned on again, the later
 *   message reaches the endpoint (its own event) and both are found.
 *
 * Indexing is waited for through the endpoint's own events, as the suite does: the server's one indexing worker claims
 * its due jobs in the order of their source ids (room id, then sequence) and publishes each before the next claim, so
 * once the endpoint has received a barrier message posted in `<room>.index` (whose id sorts right after the room's),
 * every claimable message of the room was claimed before it; a search then checks that nothing visible is pending.
 * The room's id begins with `00-`, so that it sorts before every other room of the run.
 */
import assert from "node:assert/strict";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import type { Locator, Page } from "playwright-core";
import { CONCEPT } from "../../contract-suite/src/embedding/scripted.ts";
import { accountMenu, redacted, userButton } from "../lib/browser.ts";
import { within } from "../lib/deadline.ts";
import { requestId, type Device } from "../lib/http.ts";
import type { Journal } from "../lib/journal.ts";
import type { Conditional, Scenario, World } from "../lib/world.ts";

const never = new AbortController().signal;
/** The query: a word of the harbour concept. */
const QUERY = CONCEPT.harbour[0];
/** Shares no word with the query and is nearest to it by the scripted vectors. */
const NEAR = CONCEPT.harbour[1];
/** Of the other concept: the farthest. */
const FAR = CONCEPT.meadow[1];
/** Semantic's ranking window (the summary's "candidate window of 1,000"). */
const SEMANTIC_WINDOW = "1,000";
/** How long the endpoint may take to receive a message's document once it is claimable (a deadline on that event). */
const INDEXED_BOUND_MS = 60_000;

const button = (scope: Page | Locator, name: string) => scope.getByRole("button", { name, exact: true });
const dialog = (page: Page, name: string) => page.getByRole("dialog", { name, exact: true });

interface Posted { seq: number; body: string }

async function say(device: Device, room: string, to: string[], body: string): Promise<Posted> {
  const sent = await device.person().say(new SayRequest(room, to, body, undefined, requestId()), never);
  return { seq: sent.seq, body };
}

/** The hits of the page's last search, as `room#seq` (no text). */
const shownHits = (page: Page): Promise<string[]> => page.locator("li[data-hit]").evaluateAll((items) => items.map((item) => item.getAttribute("data-hit") ?? ""));

/**
 * Runs `act` (a submission of the page's search form) and waits for its answer (status 200) and the summary of `mode`;
 * returns the hits and the summary's text (fixed words, counts and the room id: no message text).
 */
async function searched(page: Page, mode: "Semantic" | "Lexical", act: () => Promise<void>): Promise<{ hits: string[]; summary: string }> {
  const answered = page.waitForResponse((response) => new URL(response.url()).pathname === "/api/v1/search" && response.request().method() === "POST" && response.status() === 200);
  await act();
  await answered;
  const summary = page.locator("[data-search-summary]").filter({ hasText: `Mode ${mode}` });
  await summary.waitFor();
  return { hits: await shownHits(page), summary: await summary.innerText() };
}

async function run(world: World, journal: Journal): Promise<void> {
  const room = world.unique("00-meaning");
  const barrier = `${room}.index`;
  const embedding = world.embedding;
  const alice = await world.signedIn("alice"), bob = await world.signedIn("bob"), operator = await world.signedIn("operator");
  for (const device of [alice, bob, operator]) await device.person().join(new JoinRequest(room, "", undefined), never);
  await operator.person().join(new JoinRequest(barrier, "", undefined), never);

  /** Posts a barrier message after everything of the room and waits for the endpoint to receive it; then nothing alice
   * may see in the room is pending. */
  const settled = async (what: string): Promise<void> => {
    const marker = await say(operator, barrier, [], world.body("barrier"));
    await within(embedding.seen(marker.body), INDEXED_BOUND_MS, `the barrier message ${what} did not reach the embedding endpoint within ${INDEXED_BOUND_MS / 1000} s`);
    const result = await alice.person().search(new SearchRequest(QUERY, SearchMode.Semantic, room, undefined, undefined, false, false, 0, 1), never);
    assert.equal(result.pending, 0n, `nothing of the room alice may see is pending ${what}`);
  };

  journal.step("serve switched to the rendering with the scripted embedding endpoint (setup, migrate, port check, serve)");
  await world.env.switchServer(world.env.semantic);

  journal.step("bob's room message near the query without its word, bob's direct message to the operator, the operator's far message");
  const near = await say(bob, room, [], world.body(`${NEAR} by the quay`));
  const direct = await say(bob, room, ["operator/human"], world.body(`${NEAR} for your eyes`));
  const far = await say(operator, room, [], world.body(`${FAR} and hay`));
  await settled("after the first messages");
  const key = (posted: Posted) => `${room}#${posted.seq}`;

  journal.step("alice searches the room in the dashboard: Semantic, then Lexical");
  const { page } = await world.signedInTab(alice, `#/room/${room}`);
  await userButton(page, "alice").waitFor();
  await page.getByRole("button", { name: "Room menu" }).click();
  await page.getByRole("menu", { name: "Room" }).getByRole("menuitem", { name: "Search this room" }).click();
  const modes = page.getByRole("group", { name: "Search mode" });
  const mode = (name: "Semantic" | "Lexical") => modes.locator("button:not([aria-disabled])").filter({ hasText: name });
  await mode("Semantic").click();
  const field = page.getByRole("searchbox", { name: "Search text" });
  await redacted(() => field.fill(QUERY), "type the query into the room's search");
  const window = new RegExp(`^Mode Semantic \\(chosen\\) · (\\d+) messages? in the candidate window of ${SEMANTIC_WINDOW} · in ${room.replace(/[.]/g, "\\.")}$`);
  const counted = (summary: string): number => {
    const match = window.exec(summary.trim());
    assert.ok(match !== null, "the summary has the words of a candidate window (mode, count, window, room)");
    return Number(match[1]);
  };

  const first = await searched(page, "Semantic", () => field.press("Enter"));
  assert.ok(first.hits.includes(key(near)), "Semantic: bob's message without the query's word is a hit");
  assert.equal(first.hits.includes(key(direct)), false, "Semantic: the direct message between bob and the operator is not shown to alice");
  assert.deepEqual([...first.hits].sort(), [key(near), key(far)].sort(), "Semantic: alice's hits are exactly the room messages");
  assert.equal(counted(first.summary), first.hits.length, "Semantic: the candidate window counts exactly what alice is shown (the direct message between others is not counted)");
  journal.check(`Semantic: ${first.hits.length} hits, the near message among them, the direct message neither shown nor counted; summary of a candidate window of ${SEMANTIC_WINDOW}`);
  const bobs = await bob.person().search(new SearchRequest(QUERY, SearchMode.Semantic, room, undefined, undefined, false, false, 0, 10), never);
  assert.equal(bobs.total, BigInt(first.hits.length + 1), "the control: bob, a party, counts the direct message too");
  assert.ok(bobs.hits.some((hit) => hit.message.seq === direct.seq), "the control: bob, a party, finds the direct message");
  journal.check("the control: bob's Semantic search counts and returns the direct message");

  const lexical = await searched(page, "Lexical", () => mode("Lexical").click());
  assert.deepEqual(lexical.hits, [], "Lexical: nothing of the room has the query's word");
  await page.locator("[data-search-empty]").waitFor();
  journal.check("Lexical: no hit (the near message shares no word with the query)");

  journal.step("bob turns indexing off in his tab; bob posts again near the query; a barrier after it");
  const bobTab = (await world.signedInTab(bob, "")).page;
  await userButton(bobTab, "bob").waitFor();
  await accountMenu(bobTab, "bob", "Account");
  const card = bobTab.locator('[data-account-outlet] section[data-view="profile"]').getByRole("region", { name: "Indexing", exact: true });
  const toggle = card.getByRole("checkbox", { name: "Index my data", exact: true });
  await card.getByText("On", { exact: true }).waitFor();
  await toggle.click();
  await button(dialog(bobTab, "Turn indexing off?"), "Turn indexing off").click();
  await card.getByText("Off", { exact: true }).waitFor();
  const later = await say(bob, room, [], world.body(`${NEAR} after the change`));
  await settled("after bob's message while his indexing is off");
  assert.equal(embedding.count(later.body), 0, "no input holding the text of bob's message posted while his indexing is off reached the endpoint");
  const off = await searched(page, "Semantic", () => mode("Semantic").click());
  assert.deepEqual(off.hits, [key(far)], "Semantic while bob's indexing is off: neither of bob's messages is found");
  assert.equal(counted(off.summary), 1, "Semantic while bob's indexing is off: bob's messages are not counted");
  journal.check("indexing off: bob's later message did not reach the endpoint by the barrier; neither of bob's messages is found or counted by meaning");

  journal.step("bob turns indexing on again; his later message reaches the endpoint; both are found");
  await toggle.click();
  await button(dialog(bobTab, "Turn indexing on?"), "Turn indexing on").click();
  await card.getByText("On", { exact: true }).waitFor();
  await within(embedding.seen(later.body), INDEXED_BOUND_MS, `bob's later message did not reach the embedding endpoint within ${INDEXED_BOUND_MS / 1000} s of indexing on`);
  await settled("after bob's indexing is on again");
  const on = await searched(page, "Semantic", () => button(page.getByRole("search", { name: "Search messages", exact: true }), "Search").click());
  assert.deepEqual([...on.hits].sort(), [key(near), key(far), key(later)].sort(), "Semantic after indexing is on again: bob's messages are found");
  assert.equal(counted(on.summary), 3, "Semantic after indexing is on again: three messages counted");
  journal.observation(`inputs holding the text of bob's first message sent to the endpoint over the scenario: ${embedding.count(near.body)} (R48: unchanged text is not sent again)`);
  assert.equal(embedding.relayFailures, 0, "the recorder passed every request on");
  journal.check("indexing on again: the later message reached the endpoint; bob's messages are found by meaning");

  journal.step("serve switched back to the rendered unit");
  await world.env.switchServer(world.env.rendered);
}

export const meaningScenario: Scenario = {
  name: "search-by-meaning", part: "C", run,
  criterion: "Search by meaning against the real server with the scripted embedding endpoint, through the dashboard: a message that shares no word with the query is found in Semantic mode and not in Lexical; the summary's words for a candidate window are shown; a direct message between two other accounts is neither shown nor counted for a third member; with an account's indexing preference turned off no text of its later messages reaches the endpoint and its messages are not found by meaning; turned on again, they are.",
};

export const realEmbeddingScenario: Conditional = {
  name: "embedding-endpoint", part: "C",
  criterion: "A real embedding endpoint (run only if one is configured for the run): on a small invented corpus a paraphrase of a message is found by meaning; no text of an account whose indexing is off is sent to the endpoint.",
  notRun: "no embedding endpoint is configured for this run",
};
