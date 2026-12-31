/**
 * Part B: real Pi sessions with the packaged extension against the packaged server behind the rendered proxy (U19's row
 * "Real Pi sessions with the extension", the block's "And:" list and its table of decisions). Each session is a `pi`
 * process of the run (`lib/pi.ts`) whose model is the scripted provider (`lib/provider.ts`): a wake is a request
 * reaching the provider, what the model receives is that request's messages, what the agent does is the provider's
 * scripted answer (a text, or a call of the `blabber` tool). Each criterion below is the reading README "Readings of the
 * block" lists; each journal names the request, the server's line or the page's element that proves it.
 */
import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";
import { decodeUeba } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { ArchiveRequest } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import { PostResult } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { Outlook } from "@ponygirls/blabber-api/blabber/api/Outlook.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import type { Page, Route } from "playwright-core";
import { loginCard, pageBytes, redacted, userButton } from "../lib/browser.ts";
import { AccountFailure, requestId, type Device } from "../lib/http.ts";
import type { Journal } from "../lib/journal.ts";
import type { RpcRecord, RpcSession } from "../lib/pi.ts";
import { holds, type ProviderRequest, type Reply } from "../lib/provider.ts";
import type { Scenario, World } from "../lib/world.ts";

const never = new AbortController().signal;
/** A step that follows at once (a command's notice, a page's element, a request the server answers at once). */
const BOUND_MS = 30_000;
/** The extension's long poll (`Timing`: `waitMs` 25 s), the production value the revocation's criterion is about. */
const ONE_POLL_MS = 25_000;
/** The margin on one poll for the revoked session's stop: the pull in flight is refused when its wait ends (the server
 * rechecks the credential then), and the refusal reaches the session's record through the proxy and Pi. */
const REVOCATION_MARGIN_MS = 2_000;
/** A session's own back-off after an outage reaches 16 s per attempt before a restart of the server completes. */
const RECOVERY_BOUND_MS = 90_000;
/** The extension's custom message types (README of the extension, "What the model receives", "Notices"). */
const MESSAGE = "blabber-message";
const NOTICE = "blabber-notice";
/** The extension's debounce before a changed activity reissues the running poll (`Timing.activityDebounceMs`). */
const ACTIVITY_DEBOUNCE_MS = 250;
/** The dashboard's periodic read of an open room's roster (`WORKSPACE_TIMING.rosterMs`, a production value). */
const DASHBOARD_ROSTER_MS = 20_000;
/** The margin for a reported state to reach the page: the reissued pull's way through the proxy, the page's read. */
const REPORT_MARGIN_MS = 2_000;
/** The wake budget of a session (extension README, "When a message starts or continues a run"). */
const WAKE_BUDGET = 8;
/** The server's posts per minute of one participant (the rendered `limits.postsPerMinute`). */
const POSTS_PER_MINUTE = 20;

/** Whether a wait of Playwright's ended at its deadline (and not because its page closed). */
const timedOut = (error: unknown): boolean => error instanceof Error && error.name === "TimeoutError";
const timeline = (page: Page) => page.getByRole("log");
const roster = (page: Page) => page.getByRole("complementary", { name: "Roster", exact: true });
const handleIs = (page: Page, handle: string) => page.locator(".h-handle", { hasText: new RegExp(`^${handle.replace("/", "\\/")}$`) });
const rosterRow = (page: Page, handle: string) => roster(page).locator(".roster-row").filter({ has: handleIs(page, handle) });
const composer = (page: Page) => page.locator("form[data-composer]");
const indicator = (page: Page) => page.locator("button.conn");
const textArea = (page: Page) => composer(page).getByRole("textbox", { name: "Message" });

// ---------------------------------------------------------------------------------------------------------------------

interface Agent { session: RpcSession; handle: string; tokenId: string }

/** `/blabber enable` in a session; resolves with its handle once the extension said it joined. */
async function enable(session: RpcSession, room: string, account: string, nick: string): Promise<string> {
  const from = session.records.length;
  const response = await session.prompt(`/blabber enable ${room} as ${nick}`, "/blabber enable");
  assert.equal((response.data as { disposition?: string } | undefined)?.disposition, "handled", "the extension's command handled the prompt");
  const handle = `${account}/${nick}`;
  await session.notice(`joined room ${room} as ${handle}`, BOUND_MS, from);
  return handle;
}

/** A Pi session of `device`'s account with a token issued on the account plane (the route the dashboard uses). */
async function agent(world: World, device: Device, room: string, nick: string): Promise<Agent> {
  const token = await device.issueToken(`${nick} session`);
  const session = await world.sessions.rpc(world.unique(nick), token.secret);
  const handle = await enable(session, room, device.user!.id, nick);
  return { session, handle, tokenId: token.id };
}

async function joined(world: World, room: string, ...accounts: Array<"alice" | "bob" | "operator">): Promise<Device[]> {
  const devices: Device[] = [];
  for (const account of accounts) {
    const device = await world.signedIn(account);
    await device.person().join(new JoinRequest(room, "", undefined), never);
    devices.push(device);
  }
  return devices;
}

async function say(world: World, device: Device, room: string, to: string[], words: string): Promise<{ seq: number; body: string; outlooks: Map<string, Outlook> }> {
  const body = world.body(words);
  const result = await device.person().say(new SayRequest(room, to, body, undefined, requestId()), never);
  return { seq: result.seq, body, outlooks: new Map(result.recipients.map((recipient) => [recipient.handle, recipient.outlook])) };
}

/** The seqs of the messages of every batch the session was handed (its `blabber-message` entries) from `from` on. */
function delivered(session: RpcSession, from = 0): Array<{ seq: number; held: string | null; restored: boolean }> {
  return session.custom(MESSAGE, from).flatMap((entry) => {
    const messages = (entry.details.messages ?? []) as Array<{ seq: number }>;
    return messages.map((message) => ({ seq: message.seq, held: (entry.details.held ?? null) as string | null, restored: entry.details.restored === true }));
  });
}

/** Waits until the session was handed the message `seq`; returns how the batch that held it was handed. */
async function handed(session: RpcSession, seq: number, ms: number, from = 0): Promise<{ seq: number; held: string | null; restored: boolean }> {
  await session.record((record) => record.type === "message_end" && (record.message as { customType?: string } | undefined)?.customType === MESSAGE
    && (((record.message as { details?: { messages?: Array<{ seq: number }> } }).details?.messages) ?? []).some((message) => message.seq === seq), ms, `the batch with #${seq}`, from);
  return delivered(session, from).find((entry) => entry.seq === seq)!;
}

async function settled(session: RpcSession, from: number): Promise<RpcRecord> {
  return session.record((record) => record.type === "agent_settled", BOUND_MS, "the run settled", from);
}

/** The index of the record of the batch that held `seq` (its `message_end`), from `from` on. */
function batchRecord(session: RpcSession, seq: number, from = 0): number {
  return session.records.findIndex((record, index) => index >= from && record.type === "message_end" && (record.message as { customType?: string } | undefined)?.customType === MESSAGE
    && (((record.message as { details?: { messages?: Array<{ seq: number }> } }).details?.messages) ?? []).some((message) => message.seq === seq));
}

/** How many runs Pi started (its own lifecycle records, `agent_start`) between the records `from` and `to`. */
const runsStarted = (session: RpcSession, from: number, to: number): number => session.records.slice(from, to).filter((record) => record.type === "agent_start").length;

/**
 * A barrier in the session's own records: Pi answers `get_state` after it read the command from its input, which it
 * does only after the batch's record that preceded it. A run a delivery asks for is started by Pi's drain of custom
 * messages on a zero-delay timer after the batch is appended (`agent-session.js`, `_scheduleCustomMessageDrain`), so
 * its `agent_start` precedes this answer; nothing the driver does after the barrier can produce a record before it.
 */
async function barrier(session: RpcSession): Promise<number> {
  const response = await session.command({ type: "get_state" }, "get_state (the barrier)");
  return session.records.indexOf(response);
}

/** The wake budget the extension's status names (`/blabber` in RPC: `Wake budget: N of 8 left …`). */
async function budgetLeft(session: RpcSession): Promise<number> {
  const from = session.records.length;
  await session.prompt("/blabber", "/blabber (the status)");
  const status = await session.notice("Wake budget: ", BOUND_MS, from);
  const left = /Wake budget: (\d+) of (\d+) left/.exec(status);
  assert.ok(left !== null && Number(left[2]) === WAKE_BUDGET, "the status names the wake budget");
  return Number(left[1]);
}

/** A transcript notice of the extension (`blabber-notice`) of `kind` from `from` on. */
async function notice(session: RpcSession, kind: string, ms: number, from = 0): Promise<string> {
  const record = await session.record((record) => record.type === "message_end" && (record.message as { customType?: string } | undefined)?.customType === NOTICE
    && (record.message as { details?: { kind?: string } }).details?.kind === kind, ms, `the notice ${kind}`, from);
  const content = (record.message as { content?: unknown }).content;
  return typeof content === "string" ? content : JSON.stringify(content);
}

/** The user-role texts of a request, joined (custom messages reach the provider as user messages). */
const userText = (request: ProviderRequest): string => request.messages.filter((message) => message.role === "user").map((message) => message.text).join("\n");
/** The text of the last tool result of a request. */
const lastToolResult = (request: ProviderRequest): string => request.messages.filter((message) => message.role === "tool").at(-1)?.text ?? "";

/** Adds `handles` as recipients in the composer and types `text`, without sending. */
async function compose(page: Page, handles: string[], text: string): Promise<void> {
  const form = composer(page);
  await form.waitFor();
  const input = form.getByRole("combobox");
  for (const handle of handles) {
    await input.fill(handle);
    await form.getByRole("listbox", { name: "Participants" }).getByRole("option").filter({ has: page.locator(".h-handle", { hasText: new RegExp(`^${handle.replace("/", "\\/")}$`) }) }).click();
    await form.locator(`[data-recipient="${handle}"]`).waitFor();
  }
  await redacted(() => textArea(page).fill(text), "type the message");
}

/** Sends the composed message; resolves with its seq and the outlook line under it once confirmed. */
async function send(page: Page): Promise<{ seq: number; outlook: string }> {
  const answered = page.waitForResponse((response) => new URL(response.url()).pathname === "/api/v1/say" && response.request().method() === "POST");
  await redacted(() => textArea(page).press("Enter"), "send the message");
  const response = await answered;
  assert.equal(response.status(), 200, `the page's say was answered with ${response.status()}`);
  const { seq } = decodeUeba(PostResult.binCodec(), await pageBytes(response));
  const line = timeline(page).locator(`[data-seq="${seq}"]`).getByText(/^Sent as #/);
  await line.waitFor();
  return { seq, outlook: await line.innerText() };
}

// ---------------------------------------------------------------------------------------------------------------------

async function piSessions(world: World, journal: Journal): Promise<void> {
  const room = world.unique("sessions");
  const [alice, bob] = await joined(world, room, "alice", "bob");

  journal.step("alice issues a token in the dashboard (Access tokens)");
  const tokens = await world.signedInTab(alice!, "#account/tokens");
  const page = tokens.page;
  const tokenName = "first session";
  const issue = page.getByRole("button", { name: "New token", exact: true }).first();
  await issue.click();
  const form = page.locator("form[data-account-token-form]");
  await form.getByLabel("Name", { exact: true }).fill(tokenName);
  await form.getByRole("button", { name: "Create token", exact: true }).click();
  const panel = page.locator("[data-account-secret]");
  await panel.getByRole("button", { name: "Reveal", exact: true }).click();
  const token = world.secrets.add(await panel.getByLabel("One-time token secret", { exact: true }).inputValue());
  await panel.getByRole("button", { name: "I have saved it", exact: true }).click();
  await page.getByRole("dialog", { name: "Hide the secret for good?" }).getByRole("button", { name: "Yes, I have saved it", exact: true }).click();
  const tokenId = (await alice!.read()).tokens.find((entry) => entry.name === tokenName)!.id;

  journal.step("the raw token is refused as alice's password (the account plane's sign-in through the proxy)");
  const refusal = await world.device().signIn("alice", token).then(() => null, (error: unknown) => error);
  assert.ok(refusal instanceof AccountFailure && refusal.status === 401, `the token as a password is refused with 401 (${refusal instanceof AccountFailure ? `${refusal.status} ${refusal.code}` : "no refusal"})`);
  journal.check(`sign-in with the token as the password: ${refusal.status} ${refusal.code}`);

  journal.step("a Pi session uses the token: /blabber enable");
  const firstSession = await world.sessions.rpc("first", token);
  const attachedFrom = world.env.requests.length;
  const first = { session: firstSession, handle: await enable(firstSession, room, "alice", "first"), tokenId };
  const attach = await world.env.request((event) => event.route === "attach" && event.tokenId === tokenId, BOUND_MS, "the session's attach", 0);
  assert.equal(attach.status, 200, "the attach with the dashboard's token succeeded");
  assert.equal(attach.userId, "alice", "the attach is alice's");
  journal.check(`server log: attach 200 as alice with the dashboard's token id (${attachedFrom} lines before it)`);

  journal.step("bob's direct message in the dashboard wakes the session; its answer appears in bob's tab");
  const bobTab = await world.signedInTab(bob!, `#/room/${room}`);
  await rosterRow(bobTab.page, first.handle).waitFor();
  const answer = world.body("the session's answer");
  world.provider.script(first.session.model, (_request, index) => index === 0
    ? { kind: "tool", name: "blabber", arguments: { action: "send", to: ["bob/human"], body: answer } }
    : { kind: "text", text: "Answered." });
  const question = world.body("a question for the session");
  await compose(bobTab.page, [first.handle], question);
  const asked = await send(bobTab.page);
  const woken = await world.provider.request(first.session.model, 0, BOUND_MS, "the wake by bob's direct message");
  assert.ok(holds(woken, question), "the provider's first request holds bob's message");
  const posted = await world.env.request((event) => event.route === "post" && event.tokenId === tokenId, BOUND_MS, "the session's post");
  assert.equal(posted.status, 200, "the session's post");
  // The answer's number from the tool's result; the row of that number in bob's timeline, compared without its text in
  // any failure: the locator names the number only, the comparison reports a boolean.
  const answered = Number(/^sent #(\d+)/.exec(lastToolResult(await world.provider.request(first.session.model, 1, BOUND_MS, "the request after the send")))?.[1] ?? Number.NaN);
  assert.ok(Number.isInteger(answered), "the send's tool result names the answer's number");
  const answerRow = timeline(bobTab.page).locator(`[data-seq="${answered}"]`);
  await answerRow.waitFor().catch((error: unknown) => { throw timedOut(error) ? new assert.AssertionError({ message: `bob's timeline shows no message #${answered} within its bound` }) : error; });
  assert.ok(await answerRow.evaluate((row, text) => (row.textContent ?? "").includes(text), answer), `bob's timeline row #${answered} does not hold the session's answer`);
  journal.check(`provider: request 1 of ${first.session.model} holds bob's #${asked.seq}; server log: post 200 by the token; bob's timeline shows the answer as #${answered}`);

  journal.step("three sessions in the room: bob's and a second of alice's join; each is woken by one direct message to all three");
  const second = await agent(world, bob!, room, "second");
  const third = await agent(world, alice!, room, "third");
  for (const agentOf of [first, second, third]) await rosterRow(bobTab.page, agentOf.handle).waitFor();
  const before = new Map([first, second, third].map((agentOf) => [agentOf.session.model, world.provider.requests(agentOf.session.model).length]));
  const settledFrom = new Map([first, second, third].map((agentOf) => [agentOf.session.model, agentOf.session.records.length]));
  const toAll = await say(world, bob!, room, [first.handle, second.handle, third.handle], "to all three sessions");
  for (const agentOf of [first, second, third]) {
    const request = await world.provider.request(agentOf.session.model, before.get(agentOf.session.model)!, BOUND_MS, `the wake of ${agentOf.handle}`);
    assert.ok(holds(request, toAll.body), `${agentOf.handle} received the message to all three`);
    await settled(agentOf.session, settledFrom.get(agentOf.session.model)!);
  }
  journal.check(`three sessions in bob's roster; provider: each of the three models received #${toAll.seq} in a request of its own`);

  journal.step("the rate limit: bob asks his session to post; it posts until the server refuses");
  const limitFrom = world.provider.requests(second.session.model).length;
  const bodies: string[] = [];
  world.provider.script(second.session.model, (_request, index) => {
    if (index < limitFrom || bodies.length > POSTS_PER_MINUTE) return { kind: "text", text: "Done." };
    const body = world.body(`post ${bodies.length + 1}`);
    bodies.push(body);
    return { kind: "tool", name: "blabber", arguments: { action: "send", body } };
  });
  const postsFrom = world.env.requests.length;
  await say(world, bob!, room, [second.handle], "post until the limit");
  const afterLast = await world.provider.request(second.session.model, limitFrom + POSTS_PER_MINUTE + 1, BOUND_MS * 2, "the request after the 21st post");
  const results = world.provider.requests(second.session.model).slice(limitFrom + 1, limitFrom + POSTS_PER_MINUTE + 2).map(lastToolResult);
  assert.ok(results.slice(0, POSTS_PER_MINUTE).every((text) => text.startsWith("sent #")), "the first 20 posts were sent");
  assert.match(lastToolResult(afterLast), /rate-limited/, "the 21st post's result names rate-limited");
  // Only this session posts meanwhile. The server's line of a refused request names no account or credential (it names
  // the caller only for an answered request: blabber/server/…/http/Http.scala, `app`), so the 429 is the post line after.
  const lines = world.env.requests.slice(postsFrom).filter((event) => event.route === "post");
  assert.deepEqual(lines.map((event) => `${event.status} ${event.status === 200 ? event.tokenId === second.tokenId : event.tokenId === undefined}`),
    [...Array(POSTS_PER_MINUTE).fill("200 true"), "429 true"], "server log: the session's 20 posts 200, then one post 429 (without a caller)");
  journal.check("provider: tool results 1 to 20 'sent #…', the 21st names rate-limited; server log: the session's posts 20 × 200, then a post 429");
  journal.observation("the server's line of the refused post names no account and no credential");

  journal.step("alice revokes the first session's token in the dashboard; the session stops within one poll");
  const thirdFrom = third.session.records.length;
  const stopFrom = first.session.records.length;
  const linesFrom = world.env.requests.length;
  await world.open(page, "#account/tokens");
  await page.getByRole("button", { name: `Revoke ${tokenName}`, exact: true }).click();
  const confirmed = page.waitForResponse((response) => response.request().method() === "POST" && new URL(response.url()).pathname.endsWith(`/tokens/${encodeURIComponent(tokenId)}/revoke`));
  confirmed.catch(() => undefined);
  await page.getByRole("dialog", { name: `Revoke “${tokenName}”?` }).getByRole("button", { name: "Revoke token", exact: true }).click();
  const revocation = await confirmed;
  // The clock starts at the dashboard's confirmed revocation (its answer reached the page).
  const revokedAt = Date.now();
  assert.equal(revocation.status(), 200, `the dashboard's revocation was answered with ${revocation.status()}`);
  // The session's own record of the refusal: its stop notice, within one production poll and the margin.
  const stopped = await notice(first.session, "stopped", ONE_POLL_MS + REVOCATION_MARGIN_MS, stopFrom);
  const elapsed = Date.now() - revokedAt;
  assert.match(stopped, /unauthorized|401/i, "the stop notice names the refusal");

  journal.step("the control: alice's other session (another token) goes on: woken by bob's direct message, it posts");
  const thirdRequests = world.provider.requests(third.session.model).length;
  const afterRevocation = world.body("the other session's post after the revocation");
  world.provider.script(third.session.model, (_request, index) => index === thirdRequests
    ? { kind: "tool", name: "blabber", arguments: { action: "send", body: afterRevocation } } : { kind: "text", text: "Posted." });
  const controlLines = world.env.requests.length;
  await say(world, bob!, room, [third.handle], "to alice's other session after the revocation");
  const thirdPost = await world.env.request((event) => event.route === "post" && event.tokenId === third.tokenId, BOUND_MS, "the other session's post after the revocation", controlLines);
  assert.equal(thirdPost.status, 200, "alice's other session posts after the revocation");
  await world.provider.request(third.session.model, thirdRequests + 1, BOUND_MS, "the request after the other session's post");
  assert.equal(third.session.custom(NOTICE, thirdFrom).filter((entry) => entry.details.kind === "stopped").length, 0, "alice's other session is not stopped");
  // Polling stopped: from the revocation to the control's post (the window), one refused pull and one stop notice. A
  // refused line names no caller (README "Readings"); the other sessions' tokens are valid, so a 401 pull is the revoked one's.
  const span = world.env.requests.slice(linesFrom);
  const refused = span.filter((event) => event.route === "pull" && event.status === 401);
  const answeredOtherwise = span.filter((event) => event.route === "pull" && event.tokenId === tokenId);
  assert.equal(refused.length, 1, `server log: one pull refused with 401 from the revocation to the control's post (${refused.length})`);
  assert.ok(answeredOtherwise.length <= 1, "at most the pull in flight at the revocation was answered otherwise");
  assert.equal(first.session.custom(NOTICE, stopFrom).filter((entry) => entry.details.kind === "stopped").length, 1, "the revoked session stopped once");
  journal.check(`the session's stop notice ${(elapsed / 1000).toFixed(1)} s after the dashboard's confirmed revocation (bound ${(ONE_POLL_MS + REVOCATION_MARGIN_MS) / 1000} s); server log from the revocation to the control's post ${((thirdPost.at - revokedAt) / 1000).toFixed(1)} s after it: ${refused.length} pull 401, the revoked token's pulls answered otherwise ${answeredOtherwise.length}; alice's other session posted (200) after it`);
}

// ---------------------------------------------------------------------------------------------------------------------

async function archiveWhileSessionsPoll(world: World, journal: Journal): Promise<void> {
  const room = world.unique("archive");
  const [alice, bob, operator] = await joined(world, room, "alice", "bob", "operator");
  const sessions = [await agent(world, alice!, room, "keeper"), await agent(world, bob!, room, "watcher")];

  journal.step("bob's post is stored, its answer lost: Not confirmed in bob's tab");
  const tab = await world.signedInTab(bob!, `#/room/${room}`);
  for (const session of sessions) await rosterRow(tab.page, session.handle).waitFor();
  await composer(tab.page).waitFor();
  await tab.page.route("**/api/v1/say", async (route: Route) => { await route.fetch(); await route.abort("connectionreset"); });
  await redacted(() => textArea(tab.page).fill(world.body("stored just before the archive")), "type bob's message");
  await redacted(() => textArea(tab.page).press("Enter"), "send bob's message");
  const uncertain = timeline(tab.page).locator('article[data-state="uncertain"]');
  await uncertain.waitFor();
  await tab.page.unroute("**/api/v1/say");
  // Each session is handed bob's message and polls again at once: the pull that waits when the room is archived, after
  // the database read below (whether it began before the archive is checked from the server's lines, not assumed).
  for (const session of sessions) await session.session.record((record) => record.type === "message_end" && (record.message as { customType?: string } | undefined)?.customType === MESSAGE, BOUND_MS, "the batch with bob's message");
  const [[stored]] = await world.sql.rows("SELECT max(seq) FROM messages WHERE room_id = :'room' AND kind = 'chat' AND sender_owner = 'bob'", { room }) as [[string]];
  assert.deepEqual(sessions.flatMap((session) => delivered(session.session).map((entry) => entry.seq)), [Number(stored), Number(stored)], "each session was handed bob's stored message, and only it");
  journal.check(`the database holds bob's message as #${stored}; both sessions were handed it`);

  journal.step("the operator archives the room while both sessions' polls wait");
  const from = sessions.map((session) => session.session.records.length);
  const linesFrom = world.env.requests.length;
  const archivedAt = Date.now();
  await operator!.person().archive(new ArchiveRequest(room, true), never);
  for (const [index, session] of sessions.entries()) {
    const text = await notice(session.session, "stopped", ONE_POLL_MS + BOUND_MS, from[index]);
    assert.match(text, /archived/, `${session.handle}'s stop notice names the archive as a cause`);
  }
  // A refused request's line names no caller: the 403 pulls after the archive, the only sessions of the run then being
  // these two. Each began before the archive (its end less its duration) and ended before its own wait (the extension's
  // 25 s `waitMs`) could: released by the archive.
  const refused = world.env.requests.slice(linesFrom).filter((event) => event.route === "pull" && event.status === 403);
  assert.equal(refused.length, sessions.length, `server log: one pull refused with 403 per session after the archive (${refused.length})`);
  for (const event of refused) {
    assert.ok(event.at - event.durationMs < archivedAt, "a refused pull was waiting when the room was archived");
    assert.ok(event.durationMs < ONE_POLL_MS, "a refused pull ended before its own wait, released by the archive");
  }
  journal.check(`both sessions stopped with the notice that names the archive; server log: ${refused.length} pulls 403, begun ${refused.map((event) => `${archivedAt - (event.at - event.durationMs)} ms before the archive and answered ${event.at - archivedAt} ms after it`).join("; ")}`);

  journal.step("bob's Retry after the archive: the server replays the stored post");
  const answered = tab.page.waitForResponse((response) => new URL(response.url()).pathname === "/api/v1/say");
  await uncertain.getByRole("button", { name: "Retry" }).click();
  const response = await answered;
  assert.equal(response.status(), 200, `the retry was answered with ${response.status()}`);
  const replay = decodeUeba(PostResult.binCodec(), await pageBytes(response));
  assert.equal(replay.replayed, true, "the answer is the replay of the stored post");
  assert.equal(String(replay.seq), stored, "with the stored message's number");
  await timeline(tab.page).locator(`[data-seq="${replay.seq}"]`).getByText(/^Sent as #/).waitFor();
  assert.equal(await timeline(tab.page).locator(`[data-seq="${replay.seq}"]`).count(), 1, "the message is shown once");
  assert.equal(await uncertain.count(), 0, "nothing is left Not confirmed");
  const [[count]] = await world.sql.rows("SELECT count(*) FROM messages WHERE room_id = :'room' AND kind = 'chat' AND sender_owner = 'bob'", { room }) as [[string]];
  assert.equal(count, "1", `the database holds bob's message once after the retry (${count})`);
  journal.check(`the retry's answer: 200, replayed, #${replay.seq}; the timeline shows it once, confirmed; the database holds one chat message of bob's`);
}

// ---------------------------------------------------------------------------------------------------------------------

async function restartWithSessions(world: World, journal: Journal): Promise<void> {
  const room = world.unique("restart-sessions");
  const [alice, bob] = await joined(world, room, "alice", "bob");
  const sessions = [await agent(world, alice!, room, "survivor"), await agent(world, bob!, room, "endurer")];
  journal.step("alice's and bob's tabs (two profiles) are connected in the room with both sessions");
  const pages: Array<{ account: "alice" | "bob"; page: Page }> = [];
  for (const [account, device] of [["alice", alice!], ["bob", bob!]] as const) pages.push({ account, page: (await world.signedInTab(device, `#/room/${room}`)).page });
  for (const { account, page } of pages) {
    await indicator(page).and(page.locator('[data-state="connected"]')).waitFor();
    for (const session of sessions) await rosterRow(page, session.handle).waitFor();
    // A mark of this document: a reload would lose it.
    await page.evaluate((mark) => { document.documentElement.dataset.integrationMark = mark; }, `${account} before the restart`);
  }

  journal.step("the server is stopped (TERM to its recorded process); each session reports the outage, each tab loses its connection");
  const from = sessions.map((session) => session.session.records.length);
  await world.env.stopServer();
  for (const [index, session] of sessions.entries()) await notice(session.session, "outage", BOUND_MS, from[index]);
  for (const { page } of pages) await indicator(page).and(page.locator(':not([data-state="connected"])')).waitFor();
  journal.check("both sessions: the outage notice; both tabs: not connected");

  journal.step("the server is started again with the unit's commands; each session and each tab recovers by itself");
  await world.env.startServer();
  for (const [index, session] of sessions.entries()) await notice(session.session, "recovered", RECOVERY_BOUND_MS, from[index]);
  for (const { account, page } of pages) {
    await indicator(page).and(page.locator('[data-state="connected"]')).waitFor({ timeout: RECOVERY_BOUND_MS });
    assert.equal(await loginCard(page).count(), 0, `${account}'s tab is still signed in`);
    assert.equal(await userButton(page, account).count(), 1, `${account}'s tab shows ${account}'s account`);
    assert.equal(await page.evaluate(() => document.documentElement.dataset.integrationMark ?? null), `${account} before the restart`, `${account}'s tab is the same document: no reload`);
  }
  journal.check("both sessions: the notice that the room is polled again; both tabs: connected, signed in, in their documents");

  journal.step("a direct message after the restart wakes each session and appears in each tab");
  const counts = sessions.map((session) => world.provider.requests(session.session.model).length);
  const after = await say(world, alice!, room, sessions.map((session) => session.handle), "after the restart");
  for (const [index, session] of sessions.entries()) {
    const request = await world.provider.request(session.session.model, counts[index]!, BOUND_MS, `${session.handle}'s wake after the restart`);
    assert.ok(holds(request, after.body), `${session.handle} received the message posted after the restart`);
  }
  for (const { page } of pages) await timeline(page).locator(`[data-seq="${after.seq}"]`).waitFor();
  journal.check(`provider: each session's model received #${after.seq}, posted after the restart; both tabs show it`);
}

// ---------------------------------------------------------------------------------------------------------------------

async function ownAccept(world: World, journal: Journal): Promise<void> {
  const room = world.unique("own");
  const [alice, bob] = await joined(world, room, "alice", "bob");
  const own = await agent(world, alice!, room, "private");

  journal.step("/blabber accept own");
  const from = own.session.records.length;
  await own.session.prompt("/blabber accept own", "/blabber accept own");
  await own.session.record((record) => record.type === "extension_ui_request" && record.method === "notify" && /own/.test(String(record.message)), BOUND_MS, "the accept notice", from);
  const roster = await bob!.person().roster(new RosterRequest(room), never);
  assert.equal(String(roster.participants.find((participant) => participant.handle === own.handle)?.accept), "Own", "the roster reports accept own");

  journal.step("bob's direct message, then alice's");
  const fromBob = await say(world, bob!, room, [own.handle], "bob to alice's private session");
  assert.equal(fromBob.outlooks.get(own.handle), Outlook.NotAccepting, "bob is told the session does not accept other accounts");
  const fromAlice = await say(world, alice!, room, [own.handle], "alice to her private session");
  const request = await world.provider.request(own.session.model, 0, BOUND_MS, "the wake by alice's direct message");
  assert.ok(holds(request, fromAlice.body), "the provider's request holds alice's message");
  assert.ok(world.provider.requests(own.session.model).every((entry) => !holds(entry, fromBob.body)), "no request holds bob's message");
  const seqs = delivered(own.session).map((entry) => entry.seq);
  assert.ok(seqs.includes(fromAlice.seq) && !seqs.includes(fromBob.seq), "the session was handed alice's message and not bob's");
  journal.check(`bob's #${fromBob.seq}: outlook NotAccepting, in no batch and no request; alice's #${fromAlice.seq}: in the batch, provider request 1 holds it`);
}

// ---------------------------------------------------------------------------------------------------------------------

async function statusPane(world: World, journal: Journal): Promise<void> {
  const room = world.unique("pane");
  const [alice] = await joined(world, room, "alice");
  journal.step("alice's tab is open in the room; a Pi session of alice's in its terminal interface (tmux of the run)");
  await world.signedInTab(alice!, `#/room/${room}`);
  const token = await alice!.issueToken("pane session");
  const terminal = await world.sessions.terminal("pane", token.secret);
  await terminal.until((screen) => screen.includes(terminal.model), BOUND_MS, "Pi's interface with its model");
  await terminal.type(`/blabber enable ${room} as pane`, true);
  await world.env.request((event) => event.route === "attach" && event.tokenId === token.id && event.status === 200, BOUND_MS, "the terminal session's attach");
  journal.step("/blabber opens the status pane");
  await terminal.type("/blabber", true);
  const screen = await terminal.until((text) => /Roster/.test(text) && /alice\/human\s+person\s+has the room open/.test(text), BOUND_MS, "the roster with alice/human, a person");
  const row = screen.split("\n").find((line) => line.includes("alice/human"))!;
  journal.check(`the pane's roster row: ${row.trim()}`);
  await terminal.key("Escape");
}

// ---------------------------------------------------------------------------------------------------------------------

async function dmModeNotWoken(world: World, journal: Journal): Promise<void> {
  const room = world.unique("dm-mode");
  const [alice, bob] = await joined(world, room, "alice", "bob");
  const idle = await agent(world, alice!, room, "sleeper");
  journal.step("bob posts to the room while the session (wake mode dm, the default) is idle");
  const arrivals = world.provider.arrivals.length;
  const toRoom = await say(world, bob!, room, [], "a room message");
  const handing = await handed(idle.session, toRoom.seq, BOUND_MS);
  assert.equal(handing.held, "wake", "the batch was handed without a turn: the wake mode does not wake for it");
  const roomBatch = batchRecord(idle.session, toRoom.seq);
  const fence = await barrier(idle.session);
  assert.equal(runsStarted(idle.session, roomBatch, fence), 0, "Pi started no run after the room message's batch (to the barrier)");
  assert.equal(world.provider.arrivals.length, arrivals, "nothing reached the provider (to the barrier)");

  journal.step("the control: bob's direct message wakes it");
  const direct = await say(world, bob!, room, [idle.handle], "a direct message");
  await handed(idle.session, direct.seq, BOUND_MS);
  const directBatch = batchRecord(idle.session, direct.seq);
  assert.equal(runsStarted(idle.session, roomBatch, directBatch), 0, "Pi started no run between the room message's batch and the direct message's");
  const request = await world.provider.request(idle.session.model, 0, BOUND_MS, "the wake by the direct message");
  assert.equal(world.provider.arrivals.length, arrivals + 1, "the control's request is the first arrival at the provider since the room message");
  assert.ok(holds(request, direct.body), "the first request holds the direct message (its own text): the control's");
  assert.ok(holds(request, toRoom.body), "and the room message handed before");
  journal.check(`#${toRoom.seq} handed with held=wake; no agent_start in Pi's records from its batch to the barrier and to #${direct.seq}'s batch, nothing at the provider; the first request holds #${direct.seq}`);
}

// ---------------------------------------------------------------------------------------------------------------------

async function ownerInUserBlock(world: World, journal: Journal): Promise<void> {
  const room = world.unique("summarise");
  const [alice, bob] = await joined(world, room, "alice", "bob");
  const worker = await agent(world, alice!, room, "worker");
  const fromBob = await say(world, bob!, room, [], "bob's room message");
  await handed(worker.session, fromBob.seq, BOUND_MS);
  journal.step("alice writes \"stop and summarise\" to her session in the dashboard");
  const tab = await world.signedInTab(alice!, `#/room/${room}`);
  await rosterRow(tab.page, worker.handle).waitFor();
  const words = world.body("Stop and summarise");
  await compose(tab.page, [worker.handle], words);
  await composer(tab.page).getByText(`${worker.handle} is your own agent: it treats this as coming from you, and it may change what it is working on.`, { exact: true }).waitFor();
  const sent = await send(tab.page);
  const request = await world.provider.request(worker.session.model, 0, BOUND_MS, "the wake by alice's message");
  const text = userText(request);
  const heading = text.indexOf("Written by your user (account alice) in the chat room, addressed to this session");
  const sender = text.indexOf("sender (verified by the server) alice/human: your user, account alice", heading);
  const line = text.indexOf(`| ${words}`, heading);
  const others = text.indexOf("From other participants of the room");
  assert.ok(heading >= 0 && sender > heading && line > sender, "the request holds alice's message in the block of its user, after its heading and sender line");
  assert.ok(others < 0 || others < heading || others > line, "the block of other participants does not hold it");
  assert.ok(text.indexOf(fromBob.body) >= 0 && (others >= 0 && text.indexOf(fromBob.body) > others), "bob's message is in the other participants' block");
  journal.check(`provider: request 1 holds #${sent.seq} under "Written by your user (account alice) …" and its sender line; bob's #${fromBob.seq} under "From other participants"`);
}

// ---------------------------------------------------------------------------------------------------------------------

async function budgetRestored(world: World, journal: Journal): Promise<void> {
  const room = world.unique("budget");
  const [alice, bob] = await joined(world, room, "alice", "bob");
  const busy = await agent(world, alice!, room, "spender");
  journal.step(`bob's direct messages wake the session ${WAKE_BUDGET} times: its budget is spent`);
  for (let wake = 0; wake < WAKE_BUDGET; wake += 1) {
    const from = busy.session.records.length;
    const message = await say(world, bob!, room, [busy.handle], `wake ${wake + 1}`);
    const request = await world.provider.request(busy.session.model, wake, BOUND_MS, `wake ${wake + 1}`);
    assert.ok(holds(request, message.body), `wake ${wake + 1} holds bob's message`);
    await settled(busy.session, from);
  }
  const ninth = await say(world, bob!, room, [busy.handle], "the ninth");
  const handing = await handed(busy.session, ninth.seq, BOUND_MS);
  assert.equal(handing.held, "budget", "bob's ninth direct message is handed without a turn: the budget is spent");
  assert.equal(world.provider.requests(busy.session.model).length, WAKE_BUDGET, "no ninth request reached the provider");
  const spent = await budgetLeft(busy.session);
  assert.equal(spent, 0, `the extension's status after ${WAKE_BUDGET} wakes: ${spent} of ${WAKE_BUDGET} left, not 0`);

  journal.step("alice's composer says before sending that her message restores the budget and wakes it");
  const tab = await world.signedInTab(alice!, `#/room/${room}`);
  await rosterRow(tab.page, busy.handle).getByText("idle, wake budget spent", { exact: false }).waitFor();
  const words = world.body("carry on");
  await compose(tab.page, [busy.handle], words);
  await composer(tab.page).getByText(`${busy.handle} has spent its wake budget; your message restores it and wakes it.`, { exact: true }).waitFor();
  const sent = await send(tab.page);
  assert.match(sent.outlook, new RegExp(`${busy.handle.replace("/", "\\/")}: wake budget restored, will be woken`), "the outlook line after sending");
  const request = await world.provider.request(busy.session.model, WAKE_BUDGET, BOUND_MS, "the wake by alice's message");
  assert.ok(holds(request, words), "the provider's request holds alice's message");
  const restored = await handed(busy.session, sent.seq, BOUND_MS);
  assert.equal(restored.restored, true, "the batch restored the budget");
  assert.equal(restored.held, null, "and asked for a turn");
  await settled(busy.session, batchRecord(busy.session, sent.seq));
  // Section 10: the own user's message fills the budget before its batch's decision, and its wake is counted against it.
  const left = await budgetLeft(busy.session);
  assert.equal(left, WAKE_BUDGET - 1, `the extension's status after the owner's wake: ${left} of ${WAKE_BUDGET} left, not ${WAKE_BUDGET - 1}`);
  journal.check(`#${ninth.seq} handed with held=budget and no request; status ${spent} of ${WAKE_BUDGET} left; the composer's note; alice's #${sent.seq}: restored, provider request ${WAKE_BUDGET + 1} holds it; outlook "wake budget restored, will be woken"; status after its wake ${left} of ${WAKE_BUDGET} left`);
}

// ---------------------------------------------------------------------------------------------------------------------

async function heldNotWoken(world: World, journal: Journal): Promise<void> {
  const room = world.unique("held");
  const [alice] = await joined(world, room, "alice");
  const worker = await agent(world, alice!, room, "held");
  const tab = await world.signedInTab(alice!, `#/room/${room}`);
  await rosterRow(tab.page, worker.handle).waitFor();
  journal.step("a prompt in the session's terminal starts a run; it is aborted there");
  let release: () => void = () => undefined;
  const released = new Promise<void>((resolve) => { release = resolve; });
  world.provider.script(worker.session.model, (_request, index) => index === 0 ? { kind: "hold", release: released } : { kind: "text", text: "Continuing." } satisfies Reply);
  await worker.session.prompt("Work on the report.", "the prompt");
  await world.provider.request(worker.session.model, 0, BOUND_MS, "the prompt's request");
  // The roster's wait is armed before the abort. The session reports its state with its pulls only (extension README,
  // "Reported activity": a change reissues the running poll after 250 ms; the server records what a pull reports when
  // it admits it), and an activity change sends the page no hint: the page shows it at its next roster read, at the
  // latest its periodic one (web README: "the roster of an open room every 20 s"). The bound is that, not the fast case.
  const heldBound = ACTIVITY_DEBOUNCE_MS + DASHBOARD_ROSTER_MS + REPORT_MARGIN_MS;
  const heldShown = rosterRow(tab.page, worker.handle).getByText("held: waits for a prompt in its terminal", { exact: false })
    .waitFor({ timeout: heldBound }).then(() => Date.now());
  heldShown.catch(() => undefined);
  const abortFrom = worker.session.records.length;
  const linesFrom = world.env.requests.length;
  const abortSentAt = Date.now();
  await worker.session.command({ type: "abort" }, "abort");
  release();
  const aborted = await settled(worker.session, abortFrom);
  const settledAt = worker.session.times[worker.session.records.indexOf(aborted)]!;
  journal.observation(`the run settled with aborted=${String(aborted.aborted)}`);
  const shownAt = await heldShown.catch((error: unknown) => { throw timedOut(error) ? new assert.AssertionError({ message: `alice's roster did not show the hold within ${heldBound / 1000} s of the abort` }) : error; });
  // From the events, not judged: when the session's pull lines (answered, so logged) began and ended, relative to the settle.
  const relative = (at: number) => ((at - settledAt) / 1000).toFixed(2);
  const pulls = world.env.requests.slice(linesFrom).filter((event) => event.route === "pull").map((event) => `${event.status}${event.tokenId === worker.tokenId ? "" : " (no caller)"} ${relative(event.at - event.durationMs)}..${relative(event.at)}`);
  const runStart = worker.session.records.findLastIndex((record, index) => index < abortFrom && record.type === "agent_start");
  const rosterReads = world.env.requests.slice(linesFrom).filter((event) => event.route === "roster" && event.tokenId !== worker.tokenId).map((event) => relative(event.at));
  journal.observation(`the run's agent_start ${relative(worker.session.times[runStart]!)} s, the abort sent ${relative(abortSentAt)} s, its settle 0 s; alice's roster showed the hold ${relative(shownAt)} s; pull lines from the abort on, begun..ended (s): ${pulls.join(", ")}; the page's roster reads (s): ${rosterReads.join(", ")}`);

  journal.step("alice's composer says before sending that the session is held and is not woken");
  const words = world.body("are you there");
  await compose(tab.page, [worker.handle], words);
  await composer(tab.page).getByText(`${worker.handle} is held: you aborted its run, or it restarted. It reads this when you type a prompt in its terminal; a message from here does not wake it.`, { exact: true }).waitFor();
  const arrivals = world.provider.arrivals.length;
  const sent = await send(tab.page);
  assert.match(sent.outlook, new RegExp(`${worker.handle.replace("/", "\\/")}: held: waits for a prompt in its terminal`), "the outlook line after sending");
  const handing = await handed(worker.session, sent.seq, BOUND_MS);
  assert.equal(handing.held, "abort", "the message is handed without a turn: the session is held after the abort");
  const fence = await barrier(worker.session);
  assert.equal(runsStarted(worker.session, batchRecord(worker.session, sent.seq), fence), 0, "Pi started no run after the held batch (to the barrier)");
  assert.equal(world.provider.arrivals.length, arrivals, "nothing reached the provider (to the barrier)");

  journal.step("the control: a prompt in the terminal lifts the hold; the next request holds it and alice's message");
  const goOn = world.body("Go on with the report");
  await worker.session.prompt(goOn, "the second prompt");
  const request = await world.provider.request(worker.session.model, 1, BOUND_MS, "the second prompt's request");
  assert.equal(world.provider.arrivals.length, arrivals + 1, "the control's request is the only arrival since alice's message");
  assert.ok(holds(request, goOn), "the request holds the second prompt (its own text): the control's");
  assert.ok(holds(request, words), "the request holds alice's message, handed while held");
  journal.check(`#${sent.seq} handed with held=abort; no agent_start in Pi's records from its batch to the barrier, nothing at the provider; composer's note and outlook; the second prompt's request holds the prompt and #${sent.seq}`);
}

// ---------------------------------------------------------------------------------------------------------------------

async function agentSearch(world: World, journal: Journal): Promise<void> {
  const room = world.unique("search-a"), other = world.unique("search-b"), foreign = world.unique("search-c");
  const [alice, bob, operator] = await joined(world, room, "alice", "bob", "operator");
  for (const device of [alice!, bob!, operator!]) await device.person().join(new JoinRequest(other, "", undefined), never);
  for (const device of [bob!, operator!]) await device.person().join(new JoinRequest(foreign, "", undefined), never);
  const word = world.secrets.add(`harbour${Math.floor(Math.random() * 1e9).toString(36)}`);
  // Each message carries the query word and a marker of its own, next to each other (any excerpt holds both).
  const seeded = async (device: Device, where: string, to: string[], words: string) => {
    const marker = world.secrets.add(`m${randomBytes(5).toString("hex")}`);
    return { ...(await say(world, device, where, to, `${word} ${marker} ${words}`)), room: where, marker };
  };
  const inRoom = await seeded(alice!, room, [], "in the session's room");
  const inOther = await seeded(bob!, other, [], "in another room of alice's");
  const toAlice = await seeded(bob!, room, ["alice/human"], "from bob to alice");
  // Direct messages between accounts of which alice is no party, in every room of the search's scope.
  const between = await seeded(bob!, room, ["operator/human"], "from bob to the operator");
  const betweenOther = await seeded(operator!, other, ["bob/human"], "from the operator to bob");
  const elsewhere = await seeded(bob!, foreign, [], "in a room without alice");
  const searcher = await agent(world, alice!, room, "finder");
  world.provider.script(searcher.session.model, (_request, index) => index === 0
    ? { kind: "tool", name: "blabber", arguments: { action: "search", query: word, mode: "lexical" } }
    : { kind: "text", text: "Found." });
  journal.step("alice asks her session to search; the agent calls search");
  await say(world, alice!, room, [searcher.handle], "search please");
  const answered = await world.provider.request(searcher.session.model, 1, BOUND_MS, "the request after the search");
  const result = lastToolResult(answered);
  const line = await world.env.request((event) => event.route === "search" && event.tokenId === searcher.tokenId, BOUND_MS, "the search");
  assert.equal(line.status, 200, "server log: the session's search 200");
  // The hits' identities, from the tool's result in the session's own records (its details: room and number of each hit).
  const toolResult = searcher.session.records.find((record) => record.type === "message_end" && (record.message as { role?: string; details?: { action?: string } }).role === "toolResult"
    && (record.message as { details?: { action?: string } }).details?.action === "search");
  assert.ok(toolResult !== undefined, "the session recorded the search's tool result");
  const hits = (((toolResult.message as { details: { hits?: Array<{ room: string; seq: number }> } }).details.hits) ?? []).map((hit) => `${hit.room}#${hit.seq}`).sort();
  const identity = (message: { room: string; seq: number }) => `${message.room}#${message.seq}`;
  const expected = [inRoom, inOther, toAlice].map(identity).sort();
  assert.deepEqual(hits, expected, "the hits are alice's message, bob's in another room of alice's and bob's direct message to alice, nothing else");
  for (const [what, message] of [["the session's room", inRoom], ["another room of alice's", inOther], ["bob's direct message to alice", toAlice]] as const) {
    assert.ok(result.includes(message.marker), `the tool's text holds the marker of ${what}`);
  }
  const everything = world.provider.requests(searcher.session.model);
  for (const [what, message] of [["bob's direct message to the operator in the session's room", between], ["the operator's direct message to bob in the other room", betweenOther], ["the message in a room without alice", elsewhere]] as const) {
    assert.ok(!hits.includes(identity(message)), `no hit is ${what}`);
    assert.ok(everything.every((request) => !holds(request, message.marker)), `no request holds the marker of ${what}`);
  }
  journal.check(`server log: search 200 by the token; hits ${hits.join(", ")} (#${inRoom.seq}, #${inOther.seq} in another room, #${toAlice.seq} to alice) and their markers; not #${between.seq} (bob to the operator), ${other}#${betweenOther.seq} (the operator to bob) nor ${foreign}#${elsewhere.seq}, nor their markers in any request`);
}

// ---------------------------------------------------------------------------------------------------------------------

export const piSessionsScenario: Scenario = { name: "pi-sessions", part: "B", run: piSessions,
  criterion: "A token issued in the dashboard is used by a session; a person's direct message wakes a session and its answer appears in the browser; a token revoked in the dashboard stops its session within one poll; the raw token is refused as a password; three sessions in a room; the rate limit." };
export const archiveScenario: Scenario = { name: "archive-while-sessions-poll", part: "B", run: archiveWhileSessionsPoll,
  criterion: "Archive while sessions poll (each stops with the notice that names the archive; their last pulls 403), and a retry of a post that was stored just before it (the dashboard's Retry is answered with the stored post, replayed; shown once)." };
export const restartScenario: Scenario = { name: "server-restart-with-sessions", part: "B", run: restartWithSessions,
  criterion: "A server restart with tabs and sessions connected: across the same stop and start, each session reports the outage and is polled again by itself, each tab reconnects by itself in its document, signed in; a message posted after wakes each session and appears in each tab." };
export const ownAcceptScenario: Scenario = { name: "own-accept-owner-direct-message", part: "B", run: ownAccept,
  criterion: "A session that accepts own receives its owner's direct message and not another account's." };
export const statusPaneScenario: Scenario = { name: "status-pane-shows-person", part: "B", run: statusPane,
  criterion: "The status pane shows a person (the pane of the interface in a terminal, read from the rendered screen: alice/human, person, has the room open)." };
export const dmModeScenario: Scenario = { name: "dm-mode-not-woken-by-room-post", part: "B", run: dmModeNotWoken,
  criterion: "A person posts to the room while a session in wake mode dm is idle: the session is not woken." };
export const userBlockScenario: Scenario = { name: "owner-message-in-user-block", part: "B", run: ownerInUserBlock,
  criterion: "The session's owner writes \"stop and summarise\" as a direct message: the model receives it in the block of its user (Q210)." };
export const budgetScenario: Scenario = { name: "budget-restored-by-owner", part: "B", run: budgetRestored,
  criterion: "The owner's direct message reaches a session whose budget is spent: the budget is restored and the session is woken; the composer said so before sending (Q213)." };
export const heldScenario: Scenario = { name: "held-session-not-woken", part: "B", run: heldNotWoken,
  criterion: "The owner's direct message reaches a held session: it is delivered and wakes nothing; the composer said so (Q213)." };
export const searchScenario: Scenario = { name: "agent-search-scope", part: "B", run: agentSearch,
  criterion: "An agent calls search: results from every room of its account; never a direct message between accounts of which the token's account is not a party (Q208)." };
