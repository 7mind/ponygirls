/**
 * The block's "And:" list and table of decisions, the scenarios that need no Pi session. Where one needs a participant
 * that is an agent session, it attaches one through the HTTP API with a token issued in the run on the account plane.
 * Each criterion below is the reading of the block's words that README "Readings of the block" lists.
 */
import assert from "node:assert/strict";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { randomBytes } from "node:crypto";
import type { Page, Route, WebSocket } from "playwright-core";
import { BlabberFailure, type SessionClient } from "../../contract-suite/src/client.ts";
import { audit } from "../../web/tests-browser/scenes.ts";
import { closeCode, OPCODE } from "../lib/capture.ts";
import { loginCard, pageHolds, redacted, signInThroughPage, storageHolds, UI_BOUND_MS, userButton } from "../lib/browser.ts";
import { header, raw, requestId, type Device } from "../lib/http.ts";
import type { Journal } from "../lib/journal.ts";
import { invite, setEnabled } from "../lib/people.ts";
import { RETENTION_SWEEP_MS } from "../lib/environment.ts";
import type { Scenario, World } from "../lib/world.ts";

const never = new AbortController().signal;
const CLOSE_BOUND_MS = 15_000;
const POLL_MS = 250;
/** The sweeps the retention scenario waits for at most before it fails. */
const SWEEPS = 10;
/** The page's reconnection after a restart: its back-off reaches 16 s per attempt (`LIVE_TIMING`). */
const RECONNECT_BOUND_MS = 90_000;

const timeline = (page: Page) => page.getByRole("log");
const message = (page: Page, seq: number) => timeline(page).locator(`[data-seq="${seq}"]`);
const roster = (page: Page) => page.getByRole("complementary", { name: "Roster", exact: true });
const handleIs = (page: Page, handle: string) => page.locator(".h-handle", { hasText: new RegExp(`^${handle.replace("/", "\\/")}$`) });
const rosterRow = (page: Page, handle: string) => roster(page).locator(".roster-row").filter({ has: handleIs(page, handle) });
/** A participant in the roster's section of those who left (`details.roster-left`), not among the active. */
async function left(page: Page, handle: string): Promise<void> {
  await roster(page).locator("details.roster-left").locator(".roster-row").filter({ has: handleIs(page, handle) }).waitFor({ state: "attached" });
  const all = await rosterRow(page, handle).count();
  const gone = await roster(page).locator("details.roster-left .roster-row").filter({ has: handleIs(page, handle) }).count();
  assert.equal(all, gone, `${handle} is not among the active`);
}
const composer = (page: Page) => page.locator("form[data-composer]");
const textArea = (page: Page) => composer(page).getByRole("textbox", { name: "Message" });
const indicator = (page: Page) => page.locator("button.conn");

async function failureOf(work: Promise<unknown>): Promise<BlabberFailure> {
  const outcome = await work.then(() => null, (error: unknown) => error);
  if (!(outcome instanceof BlabberFailure)) throw new assert.AssertionError({ message: `expected a refusal, got ${outcome === null ? "success" : String(outcome)}` });
  return outcome;
}

/** An agent session of `device`'s account, through the HTTP API with a token issued in the run. */
async function agent(world: World, device: Device, room: string, nick: string): Promise<{ client: SessionClient; key: string; handle: string }> {
  const token = await device.issueToken(`${nick} session`);
  const client = world.session(token.secret);
  const key = `integration:${nick}-${randomBytes(4).toString("hex")}`;
  const info = new AgentInfo("integration", "driver", "integration", key.split(":")[1]!, "none", "none");
  const attached = await client.attach(new AttachRequest(room, key, info, nick, `${nick} of the run`, Accept.Room, undefined), never);
  return { client, key, handle: attached.participant.handle };
}

// ---------------------------------------------------------------------------------------------------------------------

async function disabledAccount(world: World, journal: Journal): Promise<void> {
  const operator = await world.signedIn("operator");
  const hana = await invite(world, operator, "hana");
  const room = world.unique("disabled");
  await hana.device.person().join(new JoinRequest(room, "", undefined), never);
  const session = await agent(world, hana.device, room, "worker");
  await session.client.pull(new PullRequest(room, session.key, 0, 10, 0, Activity.Idle), never);

  journal.step("hana's tab is open in a room; the operator disables hana in Users");
  const tab = await world.tab();
  const sockets: WebSocket[] = [], closed: WebSocket[] = [];
  tab.page.on("websocket", (socket) => { sockets.push(socket); socket.on("close", () => closed.push(socket)); });
  await world.browsers.adopt(tab.context, hana.device);
  await world.open(tab.page, `#/room/${room}`);
  await userButton(tab.page, "hana").waitFor();
  await indicator(tab.page).and(tab.page.locator('[data-state="connected"]')).waitFor();
  const admin = await world.tab();
  const adminClosed: WebSocket[] = [];
  admin.page.on("websocket", (socket) => socket.on("close", () => adminClosed.push(socket)));
  await world.browsers.adopt(admin.context, operator);
  await world.open(admin.page, "#account/users");
  await indicator(admin.page).and(admin.page.locator('[data-state="connected"]')).waitFor();
  const row = admin.page.locator('[data-account-outlet] section[data-view="users"] tr[data-row-id="hana"]');
  const disabledAt = Date.now();
  await row.getByRole("button", { name: "Actions for hana" }).click();
  await row.getByRole("menuitem", { name: "Disable account…", exact: true }).click();
  await admin.page.getByRole("dialog", { name: "Disable “hana”?" }).getByRole("button", { name: "Disable account", exact: true }).click();
  await row.getByText("Disabled", { exact: true }).waitFor();

  journal.step("hana's socket is closed by the server with 4401; the tab shows sign-in");
  const deadline = Date.now() + CLOSE_BOUND_MS;
  for (;;) {
    // The server's frames as the proxy passes them on to a browser (unmasked; the proxy relays a socket's bytes).
    const received = world.capture.frames().filter((frame) => frame.at >= disabledAt && !frame.masked
      && frame.opcode === OPCODE.close && frame.sourcePort === world.env.ports.listener);
    if (received.length >= sockets.length && closed.length === sockets.length) {
      assert.deepEqual(received.map(closeCode), sockets.map(() => 4401), "every close the server sent to a browser is 4401, one per socket of hana's tab");
      assert.equal(adminClosed.length, 0, "the operator's socket stays open");
      break;
    }
    if (Date.now() > deadline) throw new assert.AssertionError({ message: `expected hana's socket closed by the server (${received.length} close frames received, ${closed.length} of ${sockets.length} sockets closed)` });
    await new Promise((resolve) => setTimeout(resolve, POLL_MS));
  }
  await loginCard(tab.page).waitFor();
  journal.check("the open tab's socket closed with 4401 and the tab shows sign-in");

  journal.step("hana's session, sign-in and token are refused");
  assert.equal((await failureOf(hana.device.person().whoami(never))).status, 401, "the browser session is refused");
  assert.equal((await failureOf(session.client.pull(new PullRequest(room, session.key, 0, 10, 0, Activity.Idle), never))).status, 401, "the token's pull is refused");
  await signInThroughPage(tab.page, "hana", hana.password);
  await loginCard(tab.page).getByRole("alert").filter({ hasText: "Invalid username or password." }).waitFor();
  assert.equal(await userButton(tab.page, "hana").count(), 0, "the sign-in is refused");
  journal.check("session 401, token 401, sign-in refused");

  journal.step("enabled again: hana signs in");
  await setEnabled(operator, "hana", true);
  await signInThroughPage(tab.page, "hana", hana.password);
  await userButton(tab.page, "hana").waitFor();
  journal.check("after enabling, the sign-in succeeds");
}

// ---------------------------------------------------------------------------------------------------------------------

async function removal(world: World, journal: Journal): Promise<void> {
  const room = world.unique("removal");
  const alice = await world.signedIn("alice"), bob = await world.signedIn("bob"), operator = await world.signedIn("operator");
  for (const device of [alice, bob, operator]) await device.person().join(new JoinRequest(room, "", undefined), never);
  const session = await agent(world, alice, room, "builder");
  await session.client.pull(new PullRequest(room, session.key, 0, 10, 0, Activity.Idle), never);

  journal.step("the operator removes alice's agent session and bob from the roster; bob's tab is open");
  const bobTab = await world.signedInTab(bob, `#/room/${room}`);
  await rosterRow(bobTab.page, session.handle).waitFor();
  const { page } = await world.signedInTab(operator, `#/room/${room}`);
  for (const handle of [session.handle, "bob/human"]) {
    await rosterRow(page, handle).waitFor();
    await rosterRow(page, handle).getByRole("button", { name: `Actions for ${handle}` }).click();
    await page.getByRole("menu", { name: `Actions for ${handle}` }).getByRole("menuitem", { name: "Remove…" }).click();
    const dialog = page.getByRole("dialog", { name: `Remove ${handle}?` });
    await dialog.getByRole("button", { name: "Remove", exact: true }).click();
    await dialog.waitFor({ state: "detached" });
    await left(page, handle);
    await left(bobTab.page, handle);
  }
  journal.check("both left the active roster on the operator's page and on bob's");

  journal.step("the removed session's pull and bob's post are refused; bob still reads the room");
  assert.equal((await failureOf(session.client.pull(new PullRequest(room, session.key, 0, 10, 0, Activity.Idle), never))).code, "forbidden", "the removed session's pull");
  assert.equal((await failureOf(bob.person().say(new SayRequest(room, [], world.body("after removal"), undefined, requestId()), never))).code, "forbidden", "bob's say");
  await bob.person().history(new HistoryRequest(room, undefined, undefined, 10, false), never);
  journal.check("pull forbidden, say forbidden, history readable");
}

// ---------------------------------------------------------------------------------------------------------------------

async function restart(world: World, journal: Journal): Promise<void> {
  const room = world.unique("restart");
  const alice = await world.signedIn("alice"), bob = await world.signedIn("bob");
  for (const device of [alice, bob]) await device.person().join(new JoinRequest(room, "", undefined), never);
  journal.step("alice's and bob's tabs (two profiles) are connected in the room");
  const pages: Array<{ account: string; page: Page }> = [];
  for (const [account, device] of [["alice", alice], ["bob", bob]] as const) pages.push({ account, page: (await world.signedInTab(device, `#/room/${room}`)).page });
  for (const { page } of pages) await indicator(page).and(page.locator('[data-state="connected"]')).waitFor();
  const before = await bob.person().say(new SayRequest(room, [], world.body("before the restart"), undefined, requestId()), never);
  for (const { account, page } of pages) {
    await message(page, before.seq).waitFor();
    // A mark of this document: a reload would lose it.
    await page.evaluate((mark) => { document.documentElement.dataset.integrationMark = mark; }, `${account} before the restart`);
  }

  journal.step("the server is stopped (TERM to its recorded process)");
  const code = await world.env.stopServer();
  journal.observation(`serve exited with ${code}`);
  const down = await raw(world.env.ports.listener, "GET", "/api/v1/whoami", { Host: new URL(world.origin).host }, null);
  assert.equal(down.status, 503, "the proxy answers 503 while the backend is down");
  assert.deepEqual(JSON.parse(down.body), { code: "unavailable", message: "service unavailable", reason: null }, "the fixed Failure");
  assert.deepEqual(header(down, "Retry-After"), ["5"], "with Retry-After");
  for (const { account, page } of pages) {
    await indicator(page).and(page.locator(':not([data-state="connected"])')).waitFor();
    journal.observation(`${account}'s indicator while the server is down: ${await indicator(page).getAttribute("data-state")}`);
  }

  journal.step("the server is started again with the unit's commands; each tab reconnects by itself");
  await world.env.startServer();
  for (const { account, page } of pages) {
    await indicator(page).and(page.locator('[data-state="connected"]')).waitFor({ timeout: RECONNECT_BOUND_MS });
    assert.equal(await loginCard(page).count(), 0, `${account}'s tab is still signed in`);
    assert.equal(await userButton(page, account).count(), 1, `${account}'s tab shows ${account}'s account`);
    assert.equal(await page.evaluate(() => document.documentElement.dataset.integrationMark ?? null), `${account} before the restart`, `${account}'s tab is the same document: no reload`);
  }
  const after = await alice.person().say(new SayRequest(room, [], world.body("after the restart"), undefined, requestId()), never);
  for (const { page } of pages) {
    await message(page, after.seq).waitFor();
    await message(page, before.seq).waitFor();
  }
  journal.check("both tabs reconnected without a reload, signed in, and show the message posted after the restart");
}

// ---------------------------------------------------------------------------------------------------------------------

/** Nothing of alice's at the change of identity, before the driver navigates: neither the room only alice may read (its
 * id) nor its message, the unconfirmed message or the draft, on the page or in browser storage. Names counts only. */
async function nothingOfAlice(page: Page, which: string, aliceOnly: { room: string; body: string }, texts: string[]): Promise<void> {
  assert.equal(await pageHolds(page, aliceOnly.room), false, `the room only alice may read is not on ${which}`);
  for (const [index, text] of [aliceOnly.body, ...texts].entries()) {
    assert.equal(await pageHolds(page, text), false, `text ${index + 1} of alice's is not on ${which}`);
    assert.equal((await storageHolds(page, text)).inStorage, false, `text ${index + 1} of alice's is not in browser storage of ${which}`);
  }
  await audit(page, `on ${which} at the change of identity`);
}

async function secondAccount(world: World, journal: Journal): Promise<void> {
  const room = world.unique("second");
  const own = world.unique("alice-only");
  const alice = await world.signedIn("alice"), bob = await world.signedIn("bob");
  for (const device of [alice, bob]) await device.person().join(new JoinRequest(room, "", undefined), never);
  await alice.person().join(new JoinRequest(own, "", undefined), never);
  const ownBody = world.body("in alice's own room");
  const ownMessage = await alice.person().say(new SayRequest(own, [], ownBody, undefined, requestId()), never);

  journal.step("alice's tab reads a room only alice may read, then the shared room");
  const tab = await world.signedInTab(alice, `#/room/${own}`);
  const { page, context } = tab;
  await message(page, ownMessage.seq).waitFor();
  await page.evaluate((id) => { location.hash = `#/room/${id}`; }, room);

  journal.step("alice's message is Not confirmed: the server stores it, the answer is lost");
  await composer(page).waitFor();
  await page.route("**/api/v1/say", async (route: Route) => { await route.fetch(); await route.abort("connectionreset"); });
  const unconfirmed = world.body("alice's unconfirmed words");
  await redacted(() => textArea(page).fill(unconfirmed), "type alice's message");
  await redacted(() => textArea(page).press("Enter"), "send alice's message");
  const uncertain = timeline(page).locator('article[data-state="uncertain"]');
  await uncertain.waitFor();
  await page.unroute("**/api/v1/say");
  const draft = world.body("alice's draft");
  await redacted(() => textArea(page).fill(draft), "type alice's draft");

  journal.step("another tab of the same browser shows alice's rooms, the room only alice may read among them");
  const other = await world.browsers.tab(context, tab.errors);
  await world.open(other, "");
  await userButton(other, "alice").waitFor();
  await other.waitForFunction((id) => document.documentElement.outerHTML.includes(id), own);

  journal.step("bob signs in in that tab (the account plane's sign-in from it)");
  const sent: string[] = [];
  page.on("request", (request) => { if (new URL(request.url()).pathname === "/api/v1/say") sent.push(request.method()); });
  let status = 0;
  await redacted(async () => { status = await other.evaluate(async ({ login, password }) => (await fetch("/api/account/v1/login", { method: "POST", credentials: "same-origin",
    headers: { Accept: "application/json", "Content-Type": "application/json", "X-Account-Request": "1" }, body: JSON.stringify({ login, password }) })).status,
    { login: "bob", password: world.password("bob") }); }, "sign bob in from the other tab");
  assert.equal(status, 200, "bob's sign-in in the other tab");

  journal.step("alice's tab leaves alice's workspace by itself (view 3e); a Retry, if still offered, is refused");
  const notice = page.getByText("You are now signed in as bob. What was shown for alice has been cleared, with alice's drafts and unconfirmed messages.");
  const retry = uncertain.getByRole("button", { name: "Retry" });
  // The other tab's page announces the new identity (rule 9.13.10); without that notice, the Retry meets actor-mismatch.
  const first = await Promise.race([notice.waitFor().then(() => "notice", () => "none"), retry.waitFor().then(() => "retry", () => "none")]);
  if (first === "retry" && await notice.count() === 0) {
    const retried = sent.length;
    const answered = page.waitForResponse((response) => new URL(response.url()).pathname === "/api/v1/say", { timeout: UI_BOUND_MS });
    const clicked = await retry.click({ timeout: UI_BOUND_MS }).then(() => true, () => false);
    if (!clicked) {
      // Only the product's removal of Retry (view 3e replacing the card) excuses a click that did not happen.
      assert.ok(await notice.count() > 0, "the Retry click failed while the page did not show view 3e");
      answered.catch(() => undefined);
      journal.observation("Retry was offered, then removed by view 3e before the click");
    } else if (sent.length > retried) {
      const answer = await answered;
      const failure = await answer.json().then((json: { code?: string; reason?: string | null }) => json, () => ({ code: undefined, reason: undefined }));
      assert.ok(answer.status() === 401 || (answer.status() === 409 && failure.reason === "actor-mismatch"),
        `the Retry was refused (status ${answer.status()}, ${failure.code ?? "no code"}, ${failure.reason ?? "no reason"})`);
      journal.check(`alice's tab offered Retry after bob's sign-in; it was sent and refused (status ${answer.status()}, ${failure.reason ?? "no reason"})`);
    } else {
      answered.catch(() => undefined);
      journal.observation("alice's tab offered Retry after bob's sign-in; the click sent no request");
    }
  } else journal.observation("alice's tab showed view 3e by itself after bob's sign-in in the other tab (no Retry offered)");
  await notice.waitFor();
  await userButton(page, "bob").waitFor();
  assert.equal(await userButton(page, "alice").count(), 0, "alice's tab no longer shows alice's account");
  await userButton(other, "bob").waitFor();

  journal.step("at the change of identity, before any navigation: nothing of alice's in either tab");
  await nothingOfAlice(page, "alice's tab", { room: own, body: ownBody }, [unconfirmed, draft]);
  await nothingOfAlice(other, "the other tab", { room: own, body: ownBody }, [unconfirmed, draft]);
  journal.check("both tabs show bob, and neither holds alice's room, its message, the unconfirmed message or the draft");

  journal.step("alice's tab opens the shared room as bob");
  await page.evaluate((id) => { location.hash = `#/room/${id}`; }, room);
  await composer(page).waitFor();
  assert.equal(await textArea(page).inputValue(), "", "bob's composer holds nothing of alice's");
  assert.equal(await timeline(page).locator('article[data-state="uncertain"]').count(), 0, "no message of alice's offered to bob");
  assert.equal(await pageHolds(page, draft), false, "alice's draft is gone");
  await audit(page, "after another account signed in");
  const history = await bob.person().history(new HistoryRequest(room, undefined, undefined, 50, false), never);
  const stored = history.messages.filter((entry) => entry.body === unconfirmed);
  assert.deepEqual(stored.map((entry) => entry.sender ?? entry.actor), ["alice/human"], "the server stored alice's message once, as alice's; nothing under bob");
  assert.equal(history.messages.filter((entry) => entry.sender === "bob/human").length, 0, "no message of bob");
  journal.check("3e shown; nothing of alice's offered to bob; one message stored, alice's");
}

// ---------------------------------------------------------------------------------------------------------------------

async function ownDirectSearch(world: World, journal: Journal): Promise<void> {
  const room = world.unique("q207");
  const alice = await world.signedIn("alice"), bob = await world.signedIn("bob");
  const operator = await world.signedIn("operator");
  const ivan = await invite(world, operator, "ivan");
  for (const device of [alice, bob, ivan.device]) await device.person().join(new JoinRequest(room, "", undefined), never);
  const word = world.secrets.add(`zircon${randomBytes(4).toString("hex")}`);
  const sent = await alice.person().say(new SayRequest(room, ["bob/human"], world.body(`a direct note on ${word}`), undefined, requestId()), never);

  journal.step("alice searches for her direct message in the dashboard's search");
  const { page } = await world.signedInTab(alice, `#/room/${room}`);
  await message(page, sent.seq).waitFor();
  const field = page.getByRole("searchbox", { name: "Search messages in all your rooms" });
  await redacted(() => field.fill(word), "type alice's query");
  await redacted(() => field.press("Enter"), "submit alice's query");
  await page.locator(`li[data-hit="${room}#${sent.seq}"]`).waitFor();
  journal.check("alice, its sender, finds it in the browser");

  const search = (device: Device) => device.person().search(new SearchRequest(word, SearchMode.Lexical, undefined, undefined, undefined, false, false, 0, 10), never);
  assert.deepEqual((await search(bob)).hits.map((hit) => [hit.message.room, hit.message.seq]), [[room, sent.seq]], "bob, its recipient, finds it");
  assert.deepEqual((await search(ivan.device)).hits.length, 0, "ivan, a member who is no party, does not");
  journal.check("bob finds it through the API; ivan (no party) does not");
}

// ---------------------------------------------------------------------------------------------------------------------

/** `SearchSource.id` of blabber/server (storage/ChatStore.scala): the room's digits, padded, then the sequence's. The
 * index stores it as given or as the shared library's key (base64url of its UTF-8 bytes, no padding); the scenario
 * takes the form it finds. */
function sourceId(room: string, seq: number): string {
  const digits = "!$%&()*,012@ABDEFHIJLPQRTUVXYZabdefhijlpqr", roomChars = "-.0123456789_abcdefghijklmnopqrstuvwxyz";
  const roomWidth = 63, seqWidth = 6, base = digits.length;
  let out = "";
  for (const char of room) out += digits[roomChars.indexOf(char) + 1];
  out += digits[0]!.repeat(roomWidth - room.length);
  let rest = seq, seqDigits = "";
  for (let i = 0; i < seqWidth; i++) { seqDigits = digits[rest % base] + seqDigits; rest = Math.floor(rest / base); }
  return out + seqDigits;
}

async function retention(world: World, journal: Journal): Promise<void> {
  const room = world.unique("q206");
  const alice = await world.signedIn("alice");
  await alice.person().join(new JoinRequest(room, "", undefined), never);
  const word = world.secrets.add(`basalt${randomBytes(4).toString("hex")}`);
  const body = world.body(`a message to expire, ${word}`);
  const sent = await alice.person().say(new SayRequest(room, [], body, undefined, requestId()), never);
  const kept = await alice.person().say(new SayRequest(room, [], world.body("a message that stays"), undefined, requestId()), never);
  const raw = sourceId(room, sent.seq), encoded = Buffer.from(raw, "utf8").toString("base64url");
  // The library stores its namespace and a source's id as keys (base64url of their UTF-8 bytes); either form is taken.
  const namespaces = ["blabber", Buffer.from("blabber", "utf8").toString("base64url")];
  const sources = await world.sql.rows("SELECT id FROM pony_retrieval_sources WHERE namespace IN (:'n0', :'n1') AND id IN (:'raw', :'encoded')", { raw, encoded, n0: namespaces[0]!, n1: namespaces[1]! });
  if (sources.length !== 1) {
    journal.failure(`index sources by namespace and id length: ${JSON.stringify(await world.sql.rows("SELECT namespace, length(id), count(*) FROM pony_retrieval_sources GROUP BY 1, 2"))}; expected id lengths ${raw.length} or ${encoded.length}`);
    throw new assert.AssertionError({ message: `expected the message's source in the index (${sources.length} rows)` });
  }
  const sid = sources[0]![0]!;
  journal.check(`the index keys a message by ${sid === raw ? "the server's id as given" : "the base64url form of the server's id"}`);
  const keptKey = (seq: number) => sid === raw ? sourceId(room, seq) : Buffer.from(sourceId(room, seq), "utf8").toString("base64url");
  const tables = (await world.sql.rows("SELECT table_name FROM information_schema.tables WHERE table_schema = current_schema() AND table_name LIKE 'pony\\_retrieval\\_%' ORDER BY 1")).map(([name]) => name!);
  const bodyHex = Buffer.from(body, "utf8").toString("hex");
  /** Rows of every index table whose text holds the source id, one of its job or generation ids, or the body's bytes. */
  const related = async (keys: string[]): Promise<Record<string, number>> => {
    const counts: Record<string, number> = {};
    for (const table of tables) {
      const conditions = [...keys, bodyHex].map((_, index) => `position(:'k${index}' in t::text) > 0`).join(" OR ");
      const variables = Object.fromEntries([...keys, bodyHex].map((key, index) => [`k${index}`, key]));
      counts[table] = Number((await world.sql.rows(`SELECT count(*) FROM ${table} t WHERE ${conditions}`, variables))[0]![0]);
    }
    return counts;
  };
  const keys = [sid, ...(await world.sql.rows(`SELECT id FROM pony_retrieval_jobs WHERE source_id = :'sid' UNION SELECT id FROM pony_retrieval_generations WHERE source_id = :'sid'`, { sid })).map(([id]) => id!)];
  const before = await related(keys);
  const total = Object.values(before).reduce((sum, count) => sum + count, 0);
  assert.ok(total > 0, "index rows of the message exist before its retention passes");
  journal.check(`index rows of the message before: ${JSON.stringify(before)}`);
  const searched = () => alice.person().search(new SearchRequest(word, SearchMode.Lexical, room, undefined, undefined, false, false, 0, 10), never);
  assert.equal((await searched()).hits.length, 1, "found before its retention passes");

  journal.step("the message is made older than its room's retention (its creation time moved back); the sweep runs");
  const days = Number((await world.sql.rows("SELECT retention_days FROM rooms WHERE id = :'room'", { room }))[0]![0]);
  await world.sql.rows(`UPDATE messages SET created_at = created_at - make_interval(days => ${days + 1}) WHERE room_id = :'room' AND seq = ${sent.seq} RETURNING seq`, { room });
  const deadline = Date.now() + SWEEPS * RETENTION_SWEEP_MS;
  for (;;) {
    const left = (await world.sql.rows(`SELECT count(*) FROM messages WHERE room_id = :'room' AND seq = ${sent.seq}`, { room }))[0]![0];
    if (left === "0") break;
    if (Date.now() > deadline) throw new assert.AssertionError({ message: `expected the sweep to delete the message within ${SWEEPS} sweeps` });
    await new Promise((resolve) => setTimeout(resolve, POLL_MS));
  }
  const after = await related(keys);
  journal.check(`index rows of the message after the sweep: ${JSON.stringify(after)}`);
  for (const [table, count] of Object.entries(after)) assert.equal(count, 0, `no row of the message in ${table}`);
  assert.equal((await searched()).hits.length, 0, "not found after its retention passed");
  const keptRows = await world.sql.rows("SELECT count(*) FROM pony_retrieval_sources WHERE namespace IN (:'n0', :'n1') AND id = :'sid'", { sid: keptKey(kept.seq), n0: namespaces[0]!, n1: namespaces[1]! });
  assert.equal(keptRows[0]![0], "1", "the message within its retention keeps its source");
  journal.check("no row of the expired message in any index table; the other message's source stays");
}

export const disabledAccountScenario: Scenario = { name: "disabled-account", part: "A",
  criterion: "A disabled account: disabling by an administrator in Users ends the account's open tab (its socket closed by the server with 4401, the tab at sign-in), refuses its browser session, its agent session's token and its sign-in; enabled again, it signs in.", run: disabledAccount };
export const removalScenario: Scenario = { name: "removal-by-administrator", part: "A",
  criterion: "Removal by an administrator: the operator removes another account's agent session (attached through the HTTP API with a token issued in the run) and another account's person from the roster behind the dialog; both leave the active roster on the operator's page and on the removed person's open page; the session's pull and the person's post are refused (forbidden); the person still reads the room.", run: removal };
export const restartScenario: Scenario = { name: "server-restart-with-tabs", part: "A",
  criterion: "A server restart with tabs connected: while the server is down the proxy answers the fixed 503; after the unit's commands start it again each open tab (two profiles, alice's and bob's) reconnects by itself in its original document, still signed in, and shows a message posted after the restart.", run: restart };
export const secondAccountScenario: Scenario = { name: "second-account-while-not-confirmed", part: "A",
  criterion: "A second account signing in in another tab while a message is Not confirmed: the tab shows view 3e (alice's drafts and unconfirmed messages cleared); at the change of identity, before the driver navigates, neither tab shows or stores anything of alice's (a room only alice may read, its message, the draft, the unconfirmed message); nothing of alice's is offered to bob; the server holds alice's message once and nothing under bob.", run: secondAccount };
export const ownDirectSearchScenario: Scenario = { name: "own-direct-message-search", part: "A",
  criterion: "A party searches for its own direct message: found (Q207). The sender in the dashboard's search, the recipient through the API; a member that is no party does not find it.", run: ownDirectSearch };
export const retentionScenario: Scenario = { name: "retention-leaves-no-index-row", part: "A",
  criterion: "A message passes its retention: the driver finds no row of it in the index tables (Q206).", run: retention };
export {
  disabledAccountScenario as disabledAccount, removalScenario as removal, restartScenario as restart,
  secondAccountScenario as secondAccount, ownDirectSearchScenario as ownDirectSearch, retentionScenario as retention,
};
