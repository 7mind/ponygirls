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
 *   and not in Lexical, where nothing of the room matches; the ranking follows the query: for "harbour" the near message
 *   precedes the far one, for "meadow" (the other concept) the order is reversed, as the page shows them;
 * - one Hybrid search (chosen; with an endpoint the automatic mode is Hybrid too) shows the two near-first, with its
 *   candidate window of 2,000 and no fallback;
 * - the summary's words for a candidate window: `Mode Semantic (chosen) · N messages in the candidate window of 1,000 ·
 *   in ROOM`, N the number of hits on the page;
 * - a direct message between two other accounts (bob to the operator) is neither shown nor counted for alice, a third
 *   member: her hits and N are exactly the room messages; the control, bob's search (API), counts and returns it;
 * - bob's long messages carry markers of their own in every chunk (`sayMarked`); with indexing on they reach the
 *   endpoint, chunked (the positive control); with bob's preference turned off (in bob's tab, the account page), no
 *   request the recorder receives from the confirmation to the last barrier before it is turned on again, alice's
 *   search included, holds any marker of his later message, anywhere in it, and neither of bob's messages is found by
 *   meaning; turned on again, a request received after that holds them and both are found.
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
import { randomBytes } from "node:crypto";
import type { Locator, Page, Response } from "playwright-core";
import { CONCEPT } from "../../contract-suite/src/embedding/scripted.ts";
import { accountMenu, redacted, userButton } from "../lib/browser.ts";
import { within } from "../lib/deadline.ts";
import { MAX_CHUNK_BYTES } from "../lib/environment.ts";
import { requestId, type Device } from "../lib/http.ts";
import type { Journal } from "../lib/journal.ts";
import type { Conditional, Scenario, World } from "../lib/world.ts";

const never = new AbortController().signal;
/** The query: a word of the harbour concept. */
const QUERY = CONCEPT.harbour[0];
/** The other concept's query: a word of the meadow concept, which reverses the ranking. */
const OTHER_QUERY = CONCEPT.meadow[0];
/** Shares no word with the query and is nearest to it by the scripted vectors. */
const NEAR = CONCEPT.harbour[1];
/** Of the other concept: the farthest. */
const FAR = CONCEPT.meadow[1];
/** The ranking windows of Semantic and Hybrid (the summary's "candidate window of …"; R42). */
const WINDOW = { Semantic: "1,000", Hybrid: "2,000" } as const;
/** How long the endpoint may take to receive a message's document once it is claimable (a deadline on that event). */
const INDEXED_BOUND_MS = 60_000;
/** How long the page's search may take to be answered once submitted (a deadline on that event). */
const ANSWER_BOUND_MS = 30_000;
/** A long body's markers: distinct, unique to it, each at the start of a segment of a quarter of a chunk, so that every
 * chunk holds four and none is cut (the server cuts an ASCII body every `MAX_CHUNK_BYTES` bytes, a segment start). */
const MARKERS_PER_BODY = 12;
const SEGMENT_BYTES = MAX_CHUNK_BYTES / 4;
const FILLER = "lorem ipsum dolor sit amet consectetur adipiscing elit sed do eiusmod tempor ".repeat(Math.ceil(SEGMENT_BYTES / 16));

const button = (scope: Page | Locator, name: string) => scope.getByRole("button", { name, exact: true });
const dialog = (page: Page, name: string) => page.getByRole("dialog", { name, exact: true });

interface Posted { seq: number; body: string }
/** A long message: its markers (secrets of the run) and the name by which a line refers to them (`name.position`). */
interface Marked extends Posted { name: string; markers: string[] }

async function say(device: Device, room: string, to: string[], body: string): Promise<Posted> {
  const sent = await device.person().say(new SayRequest(room, to, body, undefined, requestId()), never);
  return { seq: sent.seq, body };
}

/** Posts a body of several chunks (`MAX_CHUNK_BYTES` each at most) beginning with `words`, its markers spread through it. */
async function sayMarked(world: World, device: Device, room: string, name: string, words: string): Promise<Marked> {
  const markers = Array.from({ length: MARKERS_PER_BODY }, () => world.secrets.add(`mk${randomBytes(8).toString("hex")}`));
  const segments = markers.map((marker, position) => `${marker} ${position === 0 ? `${words} ` : ""}${FILLER}`.slice(0, SEGMENT_BYTES));
  // Unique by its markers; a secret of the run as `world.body` makes one, without its suffix, which would be a chunk
  // without a marker.
  const posted = await say(device, room, [], world.secrets.add(segments.join("")));
  return { ...posted, name, markers };
}

/** The names of the markers at `positions` (never their values). */
const named = (marked: Marked, positions: number[]): string => positions.map((position) => `${marked.name}.${position}`).join(", ") || "none";

/** The hits of the page's last search, as `room#seq` (no text). */
const shownHits = (page: Page): Promise<string[]> => page.locator("li[data-hit]").evaluateAll((items) => items.map((item) => item.getAttribute("data-hit") ?? ""));

/**
 * Runs `act` (a submission of the page's search form) and waits for its answer (status 200) and the summary of `mode`;
 * returns the hits and the summary's text (fixed words, counts and the room id: no message text). The action and the
 * wait for the answer are joined at once, each with a handler; the answer's listeners are removed whatever happens, so
 * that a failed action, a closed page or a passed deadline leaves no waiter behind and the failure is the scenario's.
 */
export async function searched(page: Page, mode: "Semantic" | "Lexical" | "Hybrid", act: () => Promise<void>): Promise<{ hits: string[]; summary: string }> {
  let remove = (): void => undefined;
  const answered = new Promise<void>((resolve, reject) => {
    const onResponse = (response: Response): void => {
      if (new URL(response.url()).pathname !== "/api/v1/search" || response.request().method() !== "POST") return;
      if (response.status() === 200) resolve(); else reject(new Error(`the page's search was answered ${response.status()}`));
    };
    const onClose = (): void => reject(new Error("the page closed before its search was answered"));
    page.on("response", onResponse);
    page.on("close", onClose);
    remove = () => { page.off("response", onResponse); page.off("close", onClose); };
  });
  try {
    await within(Promise.all([act(), answered]), ANSWER_BOUND_MS, `the page's search was not answered within ${ANSWER_BOUND_MS / 1000} s`);
  } finally {
    remove();
  }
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

  journal.step(`bob's long room message near the query without its word (${MARKERS_PER_BODY} markers through ${MAX_CHUNK_BYTES}-byte chunks), bob's direct message to the operator, the operator's far message`);
  const near = await sayMarked(world, bob, room, "first", `${NEAR} by the quay`);
  const direct = await say(bob, room, ["operator/human"], world.body(`${NEAR} for your eyes`));
  const far = await say(operator, room, [], world.body(`${FAR} and hay`));
  await settled("after the first messages");
  const key = (posted: Posted) => `${room}#${posted.seq}`;
  const before = embedding.holding(near.markers, 0);
  assert.deepEqual(before.markers.length, MARKERS_PER_BODY, `the positive control: markers of bob's first message that reached the endpoint: ${named(near, before.markers)}`);
  assert.ok(before.strings >= 2 && !before.oneHoldsAll, `the positive control: bob's first message reached the endpoint in chunks (${before.strings} strings hold its markers, one holds all: ${before.oneHoldsAll})`);
  journal.check(`the positive control: all ${MARKERS_PER_BODY} markers of bob's first message reached the endpoint, in ${before.strings} chunks over ${before.requests} requests`);

  journal.step("alice searches the room in the dashboard: Semantic for each concept, Hybrid (chosen), Lexical");
  const { page } = await world.signedInTab(alice, `#/room/${room}`);
  await userButton(page, "alice").waitFor();
  await page.getByRole("button", { name: "Room menu" }).click();
  await page.getByRole("menu", { name: "Room" }).getByRole("menuitem", { name: "Search this room" }).click();
  const modes = page.getByRole("group", { name: "Search mode" });
  const mode = (name: "Semantic" | "Lexical" | "Hybrid") => modes.locator("button:not([aria-disabled])").filter({ hasText: name });
  await mode("Semantic").click();
  const field = page.getByRole("searchbox", { name: "Search text" });
  await redacted(() => field.fill(QUERY), "type the query into the room's search");
  const counted = (summary: string, ranking: keyof typeof WINDOW): number => {
    const words = new RegExp(`^Mode ${ranking} \\(chosen\\) · (\\d+) messages? in the candidate window of ${WINDOW[ranking]} · in ${room.replace(/[.]/g, "\\.")}$`);
    const match = words.exec(summary.trim());
    assert.ok(match !== null, `the summary has the words of ${ranking}'s candidate window (mode, count, window, room)`);
    return Number(match[1]);
  };

  const first = await searched(page, "Semantic", () => field.press("Enter"));
  assert.deepEqual(first.hits, [key(near), key(far)], "Semantic, the harbour concept's query: bob's message without the query's word, then the far message, and nothing else (the direct message between bob and the operator is not shown to alice)");
  assert.equal(counted(first.summary, "Semantic"), first.hits.length, "Semantic: the candidate window counts exactly what alice is shown (the direct message between others is not counted)");
  journal.check(`Semantic: ${first.hits.length} hits, the near message first, the direct message neither shown nor counted; summary of a candidate window of ${WINDOW.Semantic}`);
  const bobs = await bob.person().search(new SearchRequest(QUERY, SearchMode.Semantic, room, undefined, undefined, false, false, 0, 10), never);
  assert.equal(bobs.total, BigInt(first.hits.length + 1), "the control: bob, a party, counts the direct message too");
  assert.ok(bobs.hits.some((hit) => hit.message.seq === direct.seq), "the control: bob, a party, finds the direct message");
  journal.check("the control: bob's Semantic search counts and returns the direct message");

  const hybrid = await searched(page, "Hybrid", () => mode("Hybrid").click());
  assert.deepEqual(hybrid.hits, [key(near), key(far)], "Hybrid (chosen), the harbour concept's query: the near message, then the far one, and nothing else");
  assert.equal(counted(hybrid.summary, "Hybrid"), hybrid.hits.length, "Hybrid: the candidate window counts exactly what alice is shown");
  assert.equal(await page.locator('[data-search-notice="fallback"]').count(), 0, "Hybrid: no notice of a fallback to lexical results");
  journal.check(`Hybrid (chosen, not automatic): ${hybrid.hits.length} hits, the near message first; summary of a candidate window of ${WINDOW.Hybrid}; no fallback`);

  await redacted(() => field.fill(OTHER_QUERY), "type the other concept's query into the room's search");
  const reversed = await searched(page, "Semantic", () => mode("Semantic").click());
  assert.deepEqual(reversed.hits, [key(far), key(near)], "Semantic, the meadow concept's query: the far message now precedes bob's (the ranking follows the query)");
  journal.check("Semantic, the other concept's query: the order of the two room messages is reversed");

  await redacted(() => field.fill(QUERY), "type the query into the room's search again");
  const lexical = await searched(page, "Lexical", () => mode("Lexical").click());
  assert.deepEqual(lexical.hits, [], "Lexical: nothing of the room has the query's word");
  await page.locator("[data-search-empty]").waitFor();
  journal.check("Lexical: no hit (the near message shares no word with the query)");

  journal.step("bob turns indexing off in his tab; from its confirmation on, every request to the endpoint is watched for the markers of bob's later message");
  const bobTab = (await world.signedInTab(bob, "")).page;
  await userButton(bobTab, "bob").waitFor();
  await accountMenu(bobTab, "bob", "Account");
  const card = bobTab.locator('[data-account-outlet] section[data-view="profile"]').getByRole("region", { name: "Indexing", exact: true });
  const toggle = card.getByRole("checkbox", { name: "Index my data", exact: true });
  await card.getByText("On", { exact: true }).waitFor();
  await toggle.click();
  await button(dialog(bobTab, "Turn indexing off?"), "Turn indexing off").click();
  await card.getByText("Off", { exact: true }).waitFor();
  const offFrom = embedding.arrivals;
  const later = await sayMarked(world, bob, room, "later", `${NEAR} after the change`);
  await settled("after bob's message while his indexing is off");
  const off = await searched(page, "Semantic", () => mode("Semantic").click());
  assert.deepEqual(off.hits, [key(far)], "Semantic while bob's indexing is off: neither of bob's messages is found");
  assert.equal(counted(off.summary, "Semantic"), 1, "Semantic while bob's indexing is off: bob's messages are not counted");
  await settled("after alice's search while bob's indexing is off");
  const offTo = embedding.arrivals;
  const leaked = embedding.holding(later.markers, offFrom, offTo);
  assert.equal(leaked.requests, 0, `while bob's indexing is off, ${leaked.requests} of ${offTo - offFrom} requests to the endpoint hold markers of his later message: ${named(later, leaked.markers)}`);
  assert.ok(offTo - offFrom >= 2, `while bob's indexing is off, the endpoint received both barriers (${offTo - offFrom} requests)`);
  journal.check(`indexing off: none of the ${offTo - offFrom} requests to the endpoint from the confirmation to the last barrier (alice's search among them) holds any of the ${MARKERS_PER_BODY} markers of bob's later message; neither of bob's messages is found or counted by meaning`);

  journal.step("bob turns indexing on again; a request after that holds his later message's markers; both are found");
  await toggle.click();
  await button(dialog(bobTab, "Turn indexing on?"), "Turn indexing on").click();
  await card.getByText("On", { exact: true }).waitFor();
  const arrived = await embedding.arrival(later.markers, offTo, INDEXED_BOUND_MS, `no request holding a marker of bob's later message reached the endpoint within ${INDEXED_BOUND_MS / 1000} s of indexing on`);
  await settled("after bob's indexing is on again");
  const after = embedding.holding(later.markers, offTo);
  assert.equal(after.markers.length, MARKERS_PER_BODY, `the positive control after indexing is on: markers of bob's later message that reached the endpoint: ${named(later, after.markers)}`);
  const on = await searched(page, "Semantic", () => button(page.getByRole("search", { name: "Search messages", exact: true }), "Search").click());
  assert.deepEqual([...on.hits].sort(), [key(near), key(far), key(later)].sort(), "Semantic after indexing is on again: bob's messages are found");
  assert.equal(counted(on.summary, "Semantic"), 3, "Semantic after indexing is on again: three messages counted");
  journal.observation(`requests holding markers of bob's first message over the scenario: ${embedding.holding(near.markers, 0).requests} (R48: unchanged text is not sent again)`);
  assert.equal(embedding.relayFailures, 0, "the recorder passed every request on");
  journal.check(`indexing on again: request ${arrived - offTo + 1} after the last watched one held the later message's markers, all ${MARKERS_PER_BODY} of them reached the endpoint; bob's messages are found by meaning`);

  journal.step("serve switched back to the rendered unit");
  await world.env.switchServer(world.env.rendered);
}

export const meaningScenario: Scenario = {
  name: "search-by-meaning", part: "C", run,
  criterion: "Search by meaning against the real server with the scripted embedding endpoint, through the dashboard: a message that shares no word with the query is found in Semantic mode and not in Lexical, ranked by the query (another concept reverses the order); a Hybrid search shows its hits and window; the summary's words for a candidate window are shown; a direct message between two other accounts is neither shown nor counted for a third member; with an account's indexing preference turned off no request to the endpoint holds any marker of its later messages and its messages are not found by meaning; turned on again, they are.",
};

export const realEmbeddingScenario: Conditional = {
  name: "embedding-endpoint", part: "C",
  criterion: "A real embedding endpoint (run only if one is configured for the run): on a small invented corpus a paraphrase of a message is found by meaning; no text of an account whose indexing is off is sent to the endpoint.",
  notRun: "no embedding endpoint is configured for this run",
};
