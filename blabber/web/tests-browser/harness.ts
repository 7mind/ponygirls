/**
 * The browser cases' world: the built page (`BLABBER_WEB_DIST`) served from a loopback origin with the server's own
 * page headers (`WebRoot` of blabber/server), `/api/` passed to the contract suite's in-memory service behind its HTTP
 * bridge (the live socket included), and `/api/account/v1/` answered by a small account plane over the same service's
 * browser sessions (sign-in, sign-out, the account read; everything else of the protocol is absent, which the shared
 * module answers with its degraded mode: sign-in and Access tokens). Pinned Chromium (`PLAYWRIGHT_BROWSERS_PATH`).
 *
 * Time: the service runs on its manual clock (`world.scheduler`), the page on Playwright's clock (`page.clock`), paused
 * at install; a case moves them, never waits on real time. Credentials and passwords are invented.
 */
import { createServer, request as httpRequest, type IncomingMessage, type Server, type ServerResponse } from "node:http";
import { connect, type AddressInfo, type Socket } from "node:net";
import { readFile, stat } from "node:fs/promises";
import { extname, resolve, sep } from "node:path";
import type { Duplex } from "node:stream";
import { chromium, type Browser, type BrowserContext, type Page } from "playwright-core";
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import type { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { ArchiveRequest } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { PRODUCTION_LIMITS } from "../../contract-suite/src/limits.ts";
import { openHttpBridge, type HttpBridge } from "../../contract-suite/src/memory/bridge.ts";
import { ManualScheduler, TEST_EPOCH_MS } from "../../contract-suite/src/memory/clock.ts";
import { actorOf, type MemoryBlabber } from "../../contract-suite/src/memory/service.ts";
import { contractService, memoryProfile } from "../../contract-suite/src/memory/world.ts";
import { FrameReader, OPCODE } from "../../contract-suite/src/websocket.ts";

/** The page's policy and headers, as `blabber.http.WebRoot` sends them (asserted against the server in its own suite). */
export const PAGE_POLICY = "default-src 'self'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self'; font-src 'self'; " +
  "object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'";
const PAGE_HEADERS: Readonly<Record<string, string>> = {
  "Content-Security-Policy": PAGE_POLICY, "X-Content-Type-Options": "nosniff", "X-Frame-Options": "DENY", "Referrer-Policy": "no-referrer", "Cache-Control": "no-store",
};
const TYPES: Readonly<Record<string, string>> = {
  ".html": "text/html; charset=utf-8", ".js": "text/javascript", ".css": "text/css", ".svg": "image/svg+xml", ".woff2": "font/woff2", ".txt": "text/plain",
};
const COOKIE = "blabber-dev";
const MINUTE_MS = 60_000;
/** Event-loop turns a heartbeat's answer may take to cross the loopback before a case fails. */
const TURN_LIMIT = 100_000;
/** The invented password of every person of the world. */
export const PASSWORD = "synthetic password, not a secret";
export const EPOCH = TEST_EPOCH_MS;
const DISPLAY: Readonly<Record<string, string>> = { alice: "Alice", bob: "Bob", carol: "Carol", operator: "Operator" };

export interface Agent {
  handle: string;
  post(body: string, to?: string[]): Promise<number>;
  /** A pull that reports `activity` (R24) and returns at once. */
  report(activity: Activity): Promise<void>;
  detach(): Promise<void>;
}

export interface World {
  scheduler: ManualScheduler;
  service: MemoryBlabber;
  bridge: HttpBridge;
  origin: string;
  /** While set, the live socket's upgrades are refused at the page's origin (the connection fails). */
  liveDown: boolean;
  /** While set, the live socket's upgrades wait at the page's origin; `releaseLive` lets the waiting ones through. */
  liveHeld: boolean;
  releaseLive(): void;
  /** Every request the page sent to `/api/`, by path. */
  requests: string[];
  browser: Browser;
  /** A browser context (one browser profile) with the page clock installed and paused at `EPOCH`. */
  context(options?: { width?: number; height?: number; colorScheme?: "light" | "dark" }): Promise<{ context: BrowserContext; page: Page; errors: string[] }>;
  /** Signs `account` in the context as the account plane would: its cookie is the new session. */
  signIn(context: BrowserContext, account: string): Promise<string>;
  /** The person of `account` joins (`topic` sets the room's topic, `about` is shown in the roster). */
  join(account: string, room: string, options?: { topic?: string; about?: string }): Promise<void>;
  say(account: string, room: string, body: string, to?: string[], replyTo?: number): Promise<number>;
  /** The administrator archives or reopens the room. */
  archive(room: string, archived: boolean): Promise<void>;
  agent(account: string, nick: string, room: string, options?: { accept?: Accept; about?: string; harness?: string }): Promise<Agent>;
  /** Moves the service's clock and the page's together, in steps no longer than the server's heartbeat. */
  advance(page: Page, ms: number): Promise<void>;
  close(): Promise<void>;
}

function cookieOf(request: IncomingMessage): string | undefined {
  const header = request.headers.cookie;
  if (header === undefined) return undefined;
  for (const part of header.split(";")) {
    const [name, ...value] = part.trim().split("=");
    if (name === COOKIE) return value.join("=");
  }
  return undefined;
}

function json(response: ServerResponse, status: number, body: unknown, headers: Record<string, string> = {}): void {
  response.writeHead(status, { "Content-Type": "application/json", "Cache-Control": "no-store", ...headers }).end(JSON.stringify(body));
}

async function body(request: IncomingMessage): Promise<string> {
  const chunks: Buffer[] = [];
  for await (const chunk of request) chunks.push(chunk as Buffer);
  return Buffer.concat(chunks).toString("utf8");
}

/** The account plane of the shared protocol, as far as the shared module's degraded mode uses it. */
async function account(service: MemoryBlabber, sessions: Map<string, string>, request: IncomingMessage, response: ServerResponse, path: string): Promise<void> {
  const notFound = () => json(response, 404, { error: { code: "not-found", message: "not found" } });
  const user = (id: string) => ({ id, login: id, displayName: DISPLAY[id] ?? id, actor: actorOf(id) });
  const session = cookieOf(request);
  const owner = session === undefined ? undefined : sessions.get(session);
  if (request.method === "POST" && path === "/login") {
    const { login, password } = JSON.parse(await body(request)) as { login: string; password: string };
    if (!(login in DISPLAY) || password !== PASSWORD) { json(response, 401, { error: { code: "unauthorized", message: "invalid credentials" } }); return; }
    const fresh = service.signIn(login, session !== undefined && sessions.has(session) ? session : undefined);
    sessions.set(fresh, login);
    json(response, 200, { user: user(login) }, { "Set-Cookie": `${COOKIE}=${fresh}; Path=/; HttpOnly; SameSite=Strict` });
    return;
  }
  if (request.method === "GET" && path === "") {
    if (owner === undefined || !isLive(service, session!)) { json(response, 401, { error: { code: "unauthorized", message: "sign in" } }); return; }
    json(response, 200, { user: user(owner), tokens: [], scopes: ["api"] });
    return;
  }
  if (request.method === "POST" && path === "/logout") {
    if (session !== undefined) { service.signOut(session); sessions.delete(session); }
    json(response, 200, { ok: true }, { "Set-Cookie": `${COOKIE}=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0` });
    return;
  }
  notFound();
}

/** Whether a session still authenticates (the service's own answer, through whoami). */
function isLive(service: MemoryBlabber, session: string): boolean {
  return service.liveCaller({ kind: "cookie", session, actor: undefined }) !== null;
}

async function file(root: string, response: ServerResponse, path: string): Promise<void> {
  const target = resolve(root, `.${path === "/" ? "/index.html" : decodeURIComponent(path)}`);
  const found = target.startsWith(`${root}${sep}`) ? await stat(target).catch(() => null) : null;
  if (found === null || !found.isFile()) { json(response, 404, { code: "not-found", message: "no such file", reason: null }, PAGE_HEADERS); return; }
  response.writeHead(200, { ...PAGE_HEADERS, "Content-Type": TYPES[extname(target)] ?? "application/octet-stream" }).end(await readFile(target));
}

function forward(bridge: HttpBridge, request: IncomingMessage, response: ServerResponse): void {
  const target = new URL(bridge.origin);
  const outgoing = httpRequest({ host: target.hostname, port: target.port, method: request.method, path: request.url, headers: request.headers }, (answer) => {
    response.writeHead(answer.statusCode ?? 502, answer.headers);
    answer.pipe(response);
  });
  outgoing.on("error", () => response.destroy());
  request.pipe(outgoing);
}

/** The server's control pings on one socket and the browser's pongs to them, counted as they pass the page's origin. */
interface Heartbeats { pings: number; pongs: number; ended: boolean }

/** The socket's upgrade, passed byte for byte to the bridge (Host and Origin as the browser sent them); the control
 * frames are counted on the way, so that a case can let every heartbeat be answered before the service's clock moves on. */
function forwardUpgrade(bridge: HttpBridge, request: IncomingMessage, socket: Duplex, head: Buffer, beats: Heartbeats): void {
  const target = new URL(bridge.origin);
  const fromServer = new FrameReader(Number.MAX_SAFE_INTEGER), fromBrowser = new FrameReader(Number.MAX_SAFE_INTEGER);
  let response = Buffer.alloc(0), switched = false;
  const upstream: Socket = connect(Number(target.port), target.hostname, () => {
    const lines = [`${request.method} ${request.url} HTTP/1.1`];
    for (let index = 0; index < request.rawHeaders.length; index += 2) lines.push(`${request.rawHeaders[index]}: ${request.rawHeaders[index + 1]}`);
    upstream.write(lines.join("\r\n") + "\r\n\r\n");
    if (head.length > 0) { fromBrowser.push(head).forEach(count); upstream.write(head); }
    upstream.on("data", (chunk: Buffer) => {
      socket.write(chunk);
      if (switched) { fromServer.push(chunk).forEach(count); return; }
      response = Buffer.concat([response, chunk]);
      const end = response.indexOf("\r\n\r\n");
      if (end >= 0) { switched = true; fromServer.push(response.subarray(end + 4)).forEach(count); }
    });
    socket.on("data", (chunk: Buffer) => { fromBrowser.push(chunk).forEach(count); upstream.write(chunk); });
  });
  function count(read: ReturnType<FrameReader["push"]>[number]): void {
    if (read.kind !== "frame") return;
    if (read.frame.opcode === OPCODE.ping) beats.pings++;
    if (read.frame.opcode === OPCODE.pong) beats.pongs++;
  }
  const end = () => { beats.ended = true; upstream.destroy(); socket.destroy(); };
  upstream.on("error", end); upstream.on("close", end);
  socket.on("error", end); socket.on("close", end);
}

export async function openWorld(): Promise<World> {
  const dist = process.env.BLABBER_WEB_DIST;
  if (dist === undefined || !dist.startsWith("/")) throw new Error("BLABBER_WEB_DIST must name the built page (an absolute path)");
  if (process.env.PLAYWRIGHT_BROWSERS_PATH === undefined) throw new Error("provisioned browsers required (PLAYWRIGHT_BROWSERS_PATH); no downloads");
  const root = resolve(dist);
  const scheduler = new ManualScheduler(TEST_EPOCH_MS);
  /** The browser sessions the account plane knows, by secret: their account. */
  const sessions = new Map<string, string>();
  const service = contractService(scheduler, memoryProfile("allowed"));
  let bridge: HttpBridge | null = null;
  const requests: string[] = [];
  const state = { liveDown: false, liveHeld: false };
  const held: Array<() => void> = [];
  const beats: Heartbeats[] = [];
  const server: Server = createServer((request, response) => {
    const path = (request.url ?? "/").split("?")[0]!;
    if (path.startsWith("/api/account/v1")) { account(service, sessions, request, response, path.slice("/api/account/v1".length)).catch(() => response.destroy()); return; }
    if (path.startsWith("/api/")) { requests.push(path); forward(bridge!, request, response); return; }
    if (request.method !== "GET") { json(response, 404, { code: "not-found", message: "unknown operation", reason: null }); return; }
    file(root, response, path).catch(() => response.destroy());
  });
  server.on("upgrade", (request, socket, head) => {
    if (state.liveDown) { socket.destroy(); return; }
    if (state.liveHeld) { held.push(() => server.emit("upgrade", request, socket, head)); return; }
    requests.push((request.url ?? "").split("?")[0]!);
    const counted: Heartbeats = { pings: 0, pongs: 0, ended: false };
    beats.push(counted);
    forwardUpgrade(bridge!, request, socket, head, counted);
  });
  await new Promise<void>((done) => server.listen(0, "127.0.0.1", done));
  const origin = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  bridge = await openHttpBridge(service, PRODUCTION_LIMITS, 0, [origin]);
  const browser = await chromium.launch({ headless: true });
  const tokens = new Map<string, string>();
  const token = (accountId: string) => { if (!tokens.has(accountId)) tokens.set(accountId, service.issueToken(accountId)); return tokens.get(accountId)!; };
  const people = new Map<string, string>();
  const person = (accountId: string) => { if (!people.has(accountId)) { const session = service.signIn(accountId, undefined); sessions.set(session, accountId); people.set(accountId, session); } return people.get(accountId)!; };
  let requestIds = 0;
  const signal = () => new AbortController().signal;
  /** Moves the service's clock in steps of half its heartbeat; after each, every open socket answers the pings it got
   * before the clock moves on (the browser answers them itself; this waits for the bytes, never for time). */
  const serviceAdvance = async (ms: number): Promise<void> => {
    const step = PRODUCTION_LIMITS.live.heartbeatMs / 2;
    for (let left = ms; left > 0; left -= step) {
      await scheduler.advance(Math.min(step, left));
      for (let turn = 0; beats.some((socket) => !socket.ended && socket.pongs < socket.pings); turn++) {
        if (turn > TURN_LIMIT) throw new Error("a heartbeat of the server was not answered");
        await new Promise((resolve) => setImmediate(resolve));
      }
    }
  };
  const world: World = {
    scheduler, service, bridge, origin, requests, browser,
    get liveDown() { return state.liveDown; },
    set liveDown(value: boolean) { state.liveDown = value; },
    get liveHeld() { return state.liveHeld; },
    set liveHeld(value: boolean) { state.liveHeld = value; },
    releaseLive() { state.liveHeld = false; for (const next of held.splice(0)) next(); },
    async context(options = {}) {
      const context = await browser.newContext({ viewport: { width: options.width ?? 1440, height: options.height ?? 900 }, locale: "en-GB", timezoneId: "UTC",
        colorScheme: options.colorScheme ?? "light", serviceWorkers: "block" });
      const page = await context.newPage();
      const errors: string[] = [];
      page.on("pageerror", (error) => errors.push(error.message));
      // The browser's own lines for an answer that is not 2xx (the account module's 404s, a 401) and for a socket that
      // could not connect are no page error.
      page.on("console", (message) => {
        const line = message.text();
        if (message.type() === "error" && !line.startsWith("Failed to load resource:") && !/^WebSocket connection to '.*' failed/.test(line)) errors.push(line);
      });
      await page.clock.install({ time: TEST_EPOCH_MS });
      await page.clock.pauseAt(TEST_EPOCH_MS);
      page.setDefaultTimeout(15_000);
      return { context, page, errors };
    },
    async signIn(context, accountId) {
      const session = service.signIn(accountId, undefined);
      sessions.set(session, accountId);
      await context.addCookies([{ name: COOKIE, value: session, domain: "127.0.0.1", path: "/", httpOnly: true, sameSite: "Strict" }]);
      return session;
    },
    async join(accountId, room, options = {}) {
      const cookie = person(accountId);
      await service.personClient(() => cookie, actorOf(accountId)).join(new JoinRequest(room, options.about ?? "", options.topic), signal());
    },
    async say(accountId, room, text, to = [], replyTo) {
      const cookie = person(accountId);
      return (await service.personClient(() => cookie, actorOf(accountId)).say(new SayRequest(room, to, text, replyTo, `r${++requestIds}`), signal())).seq;
    },
    async archive(room, archived) {
      const cookie = person("operator");
      await service.personClient(() => cookie, actorOf("operator")).archive(new ArchiveRequest(room, archived), signal());
    },
    async agent(accountId, nick, room, options = {}) {
      const client = service.sessionClient(token(accountId));
      const harness = options.harness ?? "pi";
      const sessionKey = `${harness}:${accountId}-${nick}-0123456789abcdef`;
      await client.attach(new AttachRequest(room, sessionKey, new AgentInfo(accountId, "devbox-7", harness, `${accountId}-${nick}-0123456789abcdef`, "model-x", "high"),
        nick, options.about ?? "", options.accept ?? Accept.Room, undefined), signal());
      let posted = 0;
      return {
        handle: `${accountId}/${nick}`,
        async post(text, to = []) {
          if (posted > 0 && posted % PRODUCTION_LIMITS.postsPerMinute === 0) await serviceAdvance(MINUTE_MS);
          posted++;
          return (await client.post(new PostRequest(room, sessionKey, to, text, undefined, `r${++requestIds}`), signal())).seq;
        },
        async report(activity) { await client.pull(new PullRequest(room, sessionKey, 0, 1, 0, activity), signal()); },
        async detach() { await client.detach(new DetachRequest(room, sessionKey, undefined), signal()); },
      };
    },
    async advance(page, ms) {
      const step = PRODUCTION_LIMITS.live.heartbeatMs / 2;
      for (let left = ms; left > 0; left -= step) {
        const now = Math.min(step, left);
        await serviceAdvance(now);
        await page.clock.runFor(now);
      }
    },
    async close() {
      await browser.close();
      service.close();
      await bridge!.close();
      server.closeAllConnections();
      await new Promise<void>((done) => server.close(() => done()));
    },
  };
  return world;
}

