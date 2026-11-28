/**
 * Part B: real Pi sessions with the packaged extension against the packaged server behind the rendered proxy (U19's row
 * "Real Pi sessions with the extension", the block's "And:" list and its table of decisions). Each session is a `pi`
 * process of the run (`lib/pi.ts`) whose model is the scripted provider (`lib/provider.ts`): a wake is a request
 * reaching the provider, what the model receives is that request's messages, what the agent does is the provider's
 * scripted answer (a text, or a call of the `blabber` tool). Each criterion below is the reading README "Readings of the
 * block" lists; each journal names the request, the server's line or the page's element that proves it.
 */
import assert from "node:assert/strict";
import { ArchiveRequest } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { Outlook } from "@ponygirls/blabber-api/blabber/api/Outlook.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import type { Page, Route } from "playwright-core";
import { redacted } from "../lib/browser.ts";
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
/** A session's own back-off after an outage reaches 16 s per attempt before a restart of the server completes. */
const RECOVERY_BOUND_MS = 90_000;
/** The extension's custom message types (README of the extension, "What the model receives", "Notices"). */
const MESSAGE = "blabber-message";
const NOTICE = "blabber-notice";
/** The wake budget of a session (extension README, "When a message starts or continues a run"). */
const WAKE_BUDGET = 8;
/** The server's posts per minute of one participant (the rendered `limits.postsPerMinute`). */
const POSTS_PER_MINUTE = 20;

const timeline = (page: Page) => page.getByRole("log");
const roster = (page: Page) => page.getByRole("complementary", { name: "Roster", exact: true });
const handleIs = (page: Page, handle: string) => page.locator(".h-handle", { hasText: new RegExp(`^${handle.replace("/", "\\/")}$`) });
const rosterRow = (page: Page, handle: string) => roster(page).locator(".roster-row").filter({ has: handleIs(page, handle) });
const composer = (page: Page) => page.locator("form[data-composer]");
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
  const seq = (await response.json() as { seq: number }).seq;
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
  await timeline(bobTab.page).getByText(answer, { exact: true }).waitFor();
  const posted = await world.env.request((event) => event.route === "post" && event.tokenId === tokenId, BOUND_MS, "the session's post");
  assert.equal(posted.status, 200, "the session's post");
  journal.check(`provider: request 1 of ${first.session.model} holds bob's #${asked.seq}; server log: post 200 by the token; bob's timeline shows the answer`);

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
  await world.open(page, "#account/tokens");
  await page.getByRole("button", { name: `Revoke ${tokenName}`, exact: true }).click();
  await page.getByRole("dialog", { name: `Revoke “${tokenName}”?` }).getByRole("button", { name: "Revoke token", exact: true }).click();
  const revokedAt = Date.now();
  const stopped = await notice(first.session, "stopped", ONE_POLL_MS + BOUND_MS / 6, stopFrom);
  const elapsed = Date.now() - revokedAt;
  // A refused request's line names no caller: the 401 pulls after the revocation are the only ones of the run then.
  const pulls = world.env.requests.filter((event) => event.route === "pull" && event.at >= revokedAt && (event.tokenId === tokenId || event.status === 401));
  assert.ok(pulls.length >= 1 && pulls.at(-1)!.status === 401, "server log: a pull after the revocation is refused with 401");
  assert.ok(pulls.filter((event) => event.status !== 401).length <= 1, "at most the pull in flight at the revocation was answered otherwise");
  assert.match(stopped, /unauthorized|401/i, "the stop notice names the refusal");
  assert.equal(third.session.custom(NOTICE, thirdFrom).filter((entry) => entry.details.kind === "stopped").length, 0, "alice's other session (another token) is not stopped");
  journal.check(`the session's stop notice ${(elapsed / 1000).toFixed(1)} s after the revocation; server log: its pulls after it ${pulls.map((event) => event.status).join(", ")}`);
}

// ---------------------------------------------------------------------------------------------------------------------

export const piSessionsScenario: Scenario = { name: "pi-sessions", part: "B", run: piSessions,
  criterion: "A token issued in the dashboard is used by a session; a person's direct message wakes a session and its answer appears in the browser; a token revoked in the dashboard stops its session within one poll; the raw token is refused as a password; three sessions in a room; the rate limit." };
