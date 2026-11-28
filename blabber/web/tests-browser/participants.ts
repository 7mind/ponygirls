/**
 * What the participation cases (U16) read on the service's side and in the page, beside the harness: the service's own
 * record of a room and its log of `say` requests (each with its recipients, reply link and `requestId`), an agent session
 * that pulls, browser storage by keys only, and the composer's locators. Nothing here prints a message's text, a cookie
 * or a secret.
 */
import assert from "node:assert/strict";
import type { Locator, Page } from "playwright-core";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import type { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { PRODUCTION_LIMITS } from "../../contract-suite/src/limits.ts";
import { actorOf } from "../../contract-suite/src/memory/service.ts";
import type { World } from "./harness.ts";

const signal = () => new AbortController().signal;

/** The service's own record of `room`, as `account` may read it (a session of its own). */
export async function stored(world: World, account: string, room: string): Promise<Message[]> {
  const session = world.service.signIn(account, undefined);
  return (await world.service.personClient(() => session, actorOf(account)).history(new HistoryRequest(room, undefined, undefined, PRODUCTION_LIMITS.historyMaxLimit, false), signal())).messages;
}
/** The Chat messages of `sender` in the service's record. */
export async function storedBy(world: World, reader: string, room: string, sender: string): Promise<Message[]> {
  return (await stored(world, reader, room)).filter((message) => message.kind === "Chat" && message.sender === sender);
}

/** What the service received of the `say` requests of `account` in `room`: recipients, reply link, request id, and
 * whether the body is `body` (the text itself is never compared in a failure). */
export function says(world: World, account: string, room: string): Array<{ to: string[]; replyTo: number | null; requestId: string; body: string }> {
  return world.service.log.filter((call) => call.operation === "say" && call.account === account).map((call) => call.request as SayRequest)
    .filter((request) => request.room === room).map((request) => ({ to: [...request.to], replyTo: request.replyTo ?? null, requestId: request.requestId, body: request.body }));
}
/** The operations of `account` the service received, by name. */
export function operations(world: World, account: string, operation: string): number {
  return world.service.log.filter((call) => call.operation === operation && call.account === account).length;
}

let sessions = 0;
/** An agent session that attaches, posts and pulls. */
export async function puller(world: World, account: string, nick: string, room: string, options: { accept?: Accept; activity?: Activity } = {}) {
  const client = world.service.sessionClient(world.service.issueToken(account));
  const sessionKey = `pi:${account}-${nick}-${++sessions}`;
  await client.attach(new AttachRequest(room, sessionKey, new AgentInfo(account, "devbox-7", "pi", sessionKey.slice(3), "model-x", "high"), nick, "", options.accept ?? Accept.Room, undefined), signal());
  let cursor = 0, posted = 0;
  const pull = async (activity: Activity): Promise<Message[]> => {
    const result = await client.pull(new PullRequest(room, sessionKey, cursor, PRODUCTION_LIMITS.pullMaxLimit, 0, activity), signal());
    cursor = result.next;
    return result.messages;
  };
  if (options.activity !== undefined) await pull(options.activity);
  return {
    handle: `${account}/${nick}`,
    pull,
    async post(body: string, to: string[] = []): Promise<number> { return (await client.post(new PostRequest(room, sessionKey, to, body, undefined, `${sessionKey}-${++posted}`), signal())).seq; },
    async detach(): Promise<void> { await client.detach(new DetachRequest(room, sessionKey, undefined), signal()); },
  };
}

export const composer = (page: Page): Locator => page.locator("form[data-composer]");
export const textArea = (page: Page): Locator => composer(page).getByRole("textbox", { name: "Message" });
export const picker = (page: Page): Locator => composer(page).getByRole("combobox");
export const send = (page: Page): Locator => composer(page).getByRole("button", { name: "Send", exact: true });
export const composerError = (page: Page): Locator => composer(page).locator(".composer-error");
export const chips = async (page: Page): Promise<string[]> => composer(page).locator(".to-chip").evaluateAll((elements) => elements.map((element) => element.getAttribute("data-recipient") ?? ""));
export const pendingIn = (page: Page, state: "pending" | "uncertain" | "refused"): Locator => page.getByRole("log").locator(`article[data-state="${state}"]`);

/** What the four stores of browser storage hold, as keys and names only (as shell.browser.ts's audit). */
async function storage(page: Page) {
  return page.evaluate(async () => ({
    local: Object.keys(localStorage).sort(),
    session: Object.keys(sessionStorage).sort(),
    databases: (await indexedDB.databases()).map((database) => database.name ?? "").sort(),
    caches: (await caches.keys()).sort(),
  }));
}
/** The only key the brief allows: the theme's choice. A failure names keys, never values. */
export async function audit(page: Page, when: string): Promise<void> {
  const stored_ = await storage(page);
  assert.ok(stored_.local.every((key) => key === "blabber.theme.preference"), `localStorage holds only the theme's choice ${when}: ${stored_.local.join(", ")}`);
  assert.deepEqual([stored_.session, stored_.databases, stored_.caches], [[], [], []], `sessionStorage, IndexedDB and Cache Storage empty ${when}`);
}
