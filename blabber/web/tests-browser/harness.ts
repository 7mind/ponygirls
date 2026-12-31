/**
 * The browser cases' world: the built page (`BLABBER_WEB_DIST`) served from a loopback origin with the server's own
 * page headers (`WebRoot` of blabber/server), `/api/` passed to the contract suite's in-memory service behind its HTTP
 * bridge (the live socket included), and `/api/account/v1/` answered by a small account plane over the same service's
 * browser sessions (sign-in, sign-out, the account read; everything else of the protocol is absent, which the shared
 * module answers with its degraded mode: sign-in and Access tokens). The in-memory service has no Models view
 * (`/api/models/v1` is no operation of it, as of a server whose store keeps no readings); where a case says so
 * (`World.models`) the page's origin answers that path with example answers of the shared plane. Pinned Chromium
 * (`PLAYWRIGHT_BROWSERS_PATH`).
 *
 * Time: the service runs on its manual clock (`world.scheduler`), every page on Playwright's clock (`page.clock`), paused
 * at install; a case moves them, never waits on real time. The service's heartbeat is the production one: a case moves
 * time by `advance`, in steps of a second, and after each step waits until every live connection is quiet (`quiet`): each
 * control ping of the server has the browser's pong, received by the service, and each ping of a page that reached the
 * harness has its pong delivered. Credentials and passwords are invented.
 */
import { createServer, request as httpRequest, type IncomingMessage, type Server, type ServerResponse } from "node:http";
import { connect, type AddressInfo, type Socket } from "node:net";
import { readFile, stat } from "node:fs/promises";
import { extname, resolve, sep } from "node:path";
import { fileURLToPath } from "node:url";
import type { Duplex } from "node:stream";
import { chromium, type Browser, type BrowserContext, type Page } from "playwright-core";
import { decodeUeba, UEBA_MEDIA_TYPE } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { LiveFrame } from "@ponygirls/blabber-api/blabber/api/LiveFrame.js";
import { decodeAccountRequest, encodeAccountResponse } from "../../../shared/account-web/account-ueba.js";
import { encodeModelsResponse } from "../../../shared/models-web/models-ueba.js";
import { failure } from "./wire.ts";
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
import type { OthersDirectPolicy } from "../../contract-suite/src/client.ts";
import { encodeFrame, FrameReader, OPCODE, type WireFrame } from "../../contract-suite/src/websocket.ts";
import { serviceServing, type SearchModes } from "../tests/search-world.ts";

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
/** The resource of the dashboard's Models view (`blabber/web/src/models-view.ts`), and the example answers of the
 * shared plane by name: local values held against the plane by its own contract suite. */
export const MODELS_PATH = "/api/models/v1";
const MODELS_EXAMPLES = fileURLToPath(new URL("../../../shared/model-http/src/test/resources/models-answer-examples.json", import.meta.url));
const MINUTE_MS = 60_000;
/** The step in which `advance` moves time: no longer than the pong time-out of a page nor the service's heartbeat, so
 * that no deadline passes before the harness has waited for the answer it is about. */
const STEP_MS = 1_000;
/** A bound on a wait that never comes: the case fails instead of hanging (never a wait for an outcome). */
const FAILURE_BOUND_MS = 15_000;
/** The payload of the harness's own control pings, which the bridge answers after every frame sent before them. */
const FLUSH = "harness-flush:";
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

/**
 * What a server with the Models view answers a signed-in page under `/api/models/v1`, by resource (`summary`,
 * `history/1h`, `history/24h`, ...): an example answer of the plane by its name, a status with a refusal's body, or
 * `null`, no answer at all (the connection ends). A resource the case does not name is answered 501.
 */
export type ModelsAnswers = Readonly<Record<string, { example: string } | { status: number } | null>>;

export interface World {
  scheduler: ManualScheduler;
  service: MemoryBlabber;
  bridge: HttpBridge;
  origin: string;
  /** The same page at a plain-HTTP name that is no loopback name (`INSECURE_HOST`): not a secure context. */
  insecureOrigin: string;
  /** While set, the live socket's upgrades are refused at the page's origin (the connection fails). */
  liveDown: boolean;
  /** While set, the account plane answers the full protocol a Users view and a reset link need (see `account`). */
  fullAccounts: boolean;
  /** Requests of the account plane's `path` (`/login`, `/enrollments/redeem`, `/admin/users`, …) wait after the service
   * acted until `releaseAccount`; `accountWaiting` resolves once one waits; `releaseAccounts` lets every one through. */
  holdAccount(path: string): void;
  releaseAccount(path: string): void;
  releaseAccounts(): void;
  accountWaiting(path: string): Promise<void>;
  /** While set, an answer of the account plane that replaces the caller's session (a sign-in, a redeemed link, a password
   * change) leaves that session alive: the case ends it afterwards (`service.signOut`), and the page learns the answer
   * before the session's end. */
  answerFirst: boolean;
  /** While set, the live socket's upgrades wait at the page's origin; `releaseLive` lets the waiting ones through. */
  liveHeld: boolean;
  releaseLive(): void;
  /** `null`: the page's origin answers nothing of the Models view itself, and the in-memory service answers its path
   * 404, as a server without the view. Otherwise the page's origin is a server with the view and answers these. */
  models: ModelsAnswers | null;
  /** Every request the page sent to `/api/`, by path, in order. */
  requests: string[];
  /** Every data frame the server sent to a page, in order (dropped pongs included). */
  frames: Frame[];
  /** Every ping a page sent, in order. */
  pings: Ping[];
  /** While set, the server's pongs to the pages' pings are dropped on the way (a pong that does not come). */
  dropPongs: boolean;
  /** While set, the server's `rooms` frames are dropped on the way: a change of role that reaches the page only by an
   * answer (a refusal, an identity read), not by the socket. */
  dropRooms: boolean;
  /**
   * A probe of `page`'s heartbeat on its socket open now: `answered(at)` resolves with the first ping the page sent on
   * that socket after the probe was taken, at `at` on its clock or later (the ping of the step under test), once the
   * page's socket received its pong (the page's own record of its frames); it fails when that socket ends first.
   * Another tab, another socket or an earlier ping never satisfies it.
   */
  probe(page: Page): { answered(at: number): Promise<Ping> };
  browser: Browser;
  /** A browser context (one browser profile) with a page whose clock is installed and paused at `EPOCH`. */
  context(options?: { width?: number; height?: number; colorScheme?: "light" | "dark" }): Promise<{ context: BrowserContext; page: Page; errors: string[] }>;
  /** Another tab of `context`; the context's clock is installed and paused at `time` with its first tab and shared by
   * the later ones (Playwright's clock is the context's); `errors` collects its page errors. */
  tab(context: BrowserContext, errors: string[], time: number): Promise<Page>;
  /** Signs `account` in the context as the account plane would: its cookie is the new session. */
  signIn(context: BrowserContext, account: string): Promise<string>;
  /** The person of `account` joins (`topic` sets the room's topic, `about` is shown in the roster). */
  join(account: string, room: string, options?: { topic?: string; about?: string }): Promise<void>;
  say(account: string, room: string, body: string, to?: string[], replyTo?: number): Promise<number>;
  /** The administrator archives or reopens the room. */
  archive(room: string, archived: boolean): Promise<void>;
  /** `account` (an administrator, or refused as the service decides) archives or reopens the room. */
  archiveAs(account: string, room: string, archived: boolean): Promise<void>;
  agent(account: string, nick: string, room: string, options?: { accept?: Accept; about?: string; harness?: string }): Promise<Agent>;
  /** Moves the service's clock and the clock of every open page by `ms`, in steps, each followed by `quiet`. */
  advance(ms: number): Promise<void>;
  /** Moves the service's clock alone by `ms`, in steps, each followed by `quiet`. */
  advanceService(ms: number): Promise<void>;
  /** Every live connection is quiet: nothing awaits an answer that the harness has seen asked. */
  quiet(): Promise<void>;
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

function reply(response: ServerResponse, status: number, bytes: Uint8Array, headers: Record<string, string> = {}): void {
  response.writeHead(status, { "Content-Type": UEBA_MEDIA_TYPE, "Cache-Control": "no-store", ...headers }).end(bytes);
}

async function accountBody(request: IncomingMessage, path: string): Promise<Record<string, unknown>> {
  const chunks: Buffer[] = [];
  for await (const chunk of request) chunks.push(chunk as Buffer);
  return decodeAccountRequest("POST", path, Buffer.concat(chunks));
}

/** The account plane of the shared protocol, as far as the shared module's degraded mode uses it. */
/** The invented reset link of `RESET_FOR` that the full account plane redeems (an administrator issued it). */
export const RESET_CODE = "synthetic-reset-code";
const RESET_FOR = "bob";
/** The invented invitation link of `INVITE_FOR`. */
export const INVITE_CODE = "synthetic-invite-code";
const INVITE_FOR = "carol";
const POLICY = {
  signup: false, approval: false, enrollment: true, reset: true, issuer: "Blabber", username: { pattern: "^[a-z]{1,32}$" },
  password: { minLength: 12, maxLength: 128 }, totp: { algorithm: "SHA1", digits: 6, period: 30, secretBytes: 20 },
};

/** `full`: besides sign-in, sign-out and the account read, the policy, the profile, the administrator's users and
 * enrollments, and the redemption of `RESET_CODE`; otherwise those answer 404 (the module's degraded mode). `held`: a
 * request of `path` waits there (after the service acted, before the answer) while the case holds it. */
async function account(service: MemoryBlabber, sessions: Map<string, string>, request: IncomingMessage, response: ServerResponse, path: string,
  held: (path: string) => Promise<void>, full: boolean, answerFirst: boolean): Promise<void> {
  const resource = `/api/account/v1${path}`;
  const send = (status: number, value: unknown, headers?: Record<string, string>) => {
    const bytes = encodeAccountResponse(request.method!, resource, status, value);
    if (!bytes) throw new Error("could not encode an account response");
    reply(response, status, bytes, headers);
  };
  const notFound = () => send(404, { error: { code: "not-found", message: "not found" } });
  const user = (id: string) => ({ id, login: id, displayName: DISPLAY[id] ?? id, actor: actorOf(id) });
  const session = cookieOf(request);
  const owner = session === undefined ? undefined : sessions.get(session);
  const signIn = async (login: string, answer: object) => {
    const fresh = service.signIn(login, session !== undefined && sessions.has(session) && !answerFirst ? session : undefined);
    sessions.set(fresh, login);
    // As the server: the session it replaced has ended before this answer delivers the new cookie.
    await held(path);
    send(200, answer, { "Set-Cookie": `${COOKIE}=${fresh}; Path=/; HttpOnly; SameSite=Strict` });
  };
  if (request.method === "POST" && path === "/login") {
    const { login, password } = await accountBody(request, resource);
    if (typeof login !== "string" || !(login in DISPLAY) || password !== PASSWORD) { send(401, { error: { code: "unauthorized", message: "invalid credentials" } }); return; }
    await signIn(login, { user: user(login) });
    return;
  }
  if (full && request.method === "GET" && path === "/policy") { send(200, POLICY); return; }
  if (full && request.method === "POST" && path === "/enrollments/inspect") {
    const { code } = await accountBody(request, resource);
    if (code !== RESET_CODE && code !== INVITE_CODE) { notFound(); return; }
    send(200, { username: code === RESET_CODE ? RESET_FOR : INVITE_FOR, kind: code === RESET_CODE ? "reset" : "invite", expiresAt: new Date(TEST_EPOCH_MS + 86_400_000).toISOString() });
    return;
  }
  if (full && request.method === "POST" && path === "/enrollments/redeem") {
    const { code } = await accountBody(request, resource);
    if (code !== RESET_CODE && code !== INVITE_CODE) { notFound(); return; }
    const redeemed = code === RESET_CODE ? RESET_FOR : INVITE_FOR;
    await signIn(redeemed, { user: user(redeemed) });
    return;
  }
  if (full && request.method === "POST" && path === "/profile/password") {
    // As the server: every session of the account ends, and the answer carries a fresh one for the caller.
    if (owner === undefined) { send(401, { error: { code: "unauthorized", message: "sign in" } }); return; }
    // A wrong current password is refused and changes nothing.
    const { currentPassword } = await accountBody(request, resource);
    if (currentPassword !== PASSWORD) { send(403, { error: { code: "proof-rejected", message: "the current password was not accepted" } }); return; }
    await signIn(owner, { ok: true });
    return;
  }
  const standing = session === undefined ? null : service.liveCaller({ kind: "cookie", session, actor: undefined });
  if (full && request.method === "GET" && (path === "/profile" || path.startsWith("/admin/"))) {
    if (owner === undefined || standing === null) { send(401, { error: { code: "unauthorized", message: "sign in" } }); return; }
    if (path === "/profile") {
      send(200, { user: user(owner), source: "imperative", admin: standing.administrator, email: null, totp: { required: false, state: "none" },
        manage: { email: false, password: true, totp: false, users: standing.administrator, enrollment: false, reset: false } });
      return;
    }
    // The service answers the administrator's reads as it is asked; the case may hold the answer.
    const administrator = standing.administrator;
    await held(path);
    if (!administrator) { send(403, { error: { code: "forbidden", message: "administrators only" } }); return; }
    if (path === "/admin/users") {
      send(200, { users: Object.keys(DISPLAY).map((id) => ({ id, login: id, displayName: DISPLAY[id], type: "human", source: "imperative", status: "active", admin: id === "operator",
        email: null, createdAt: null, createdVia: null, createdBy: null, approvedBy: null, totpRequired: null, totpState: "none", locked: false, pendingEnrollment: null })) });
      return;
    }
    if (path === "/admin/enrollments") { send(200, { enrollments: [] }); return; }
  }
  if (request.method === "GET" && path === "") {
    if (owner === undefined || !isLive(service, session!)) { send(401, { error: { code: "unauthorized", message: "sign in" } }); return; }
    send(200, { user: user(owner), tokens: [], scopes: ["api"] });
    return;
  }
  if (request.method === "POST" && path === "/logout") {
    await accountBody(request, resource);
    if (session !== undefined) { service.signOut(session); sessions.delete(session); }
    send(200, { ok: true }, { "Set-Cookie": `${COOKIE}=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0` });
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
  if (found === null || !found.isFile()) { reply(response, 404, failure("not-found", "no such file"), PAGE_HEADERS); return; }
  response.writeHead(200, { ...PAGE_HEADERS, "Content-Type": TYPES[extname(target)] ?? "application/octet-stream" }).end(await readFile(target));
}

/** The Models view of a server that has one, as far as the page reads it: a browser session that still authenticates
 * is answered what the case names for the resource, nobody else anything. */
async function modelsView(service: MemoryBlabber, answers: ModelsAnswers, request: IncomingMessage, response: ServerResponse, path: string): Promise<void> {
  const session = cookieOf(request);
  const send = (status: number, value: unknown) => reply(response, status, encodeModelsResponse(path, status, value));
  if (session === undefined || !isLive(service, session)) { send(401, { code: "unauthorized", message: "invalid credentials", reason: null }); return; }
  const resource = path === MODELS_PATH ? "summary" : path.slice(MODELS_PATH.length + 1);
  if (!Object.hasOwn(answers, resource)) { send(501, { code: "unavailable", message: `the case names no answer for ${resource}`, reason: null }); return; }
  const answer = answers[resource]!;
  if (answer === null) { response.destroy(); return; }
  if ("status" in answer) { send(answer.status, { code: "unavailable", message: "refused by the case", reason: null }); return; }
  const examples = JSON.parse(await readFile(MODELS_EXAMPLES, "utf8")) as Record<string, unknown>;
  if (!Object.hasOwn(examples, answer.example)) throw new Error(`the plane has no example answer ${answer.example}`);
  send(200, examples[answer.example]);
}

/** An API request, passed to the bridge under its own host name (the page's origin may use another name for it). */
function forward(bridge: HttpBridge, request: IncomingMessage, response: ServerResponse): void {
  const target = new URL(bridge.origin);
  const outgoing = httpRequest({ host: target.hostname, port: target.port, method: request.method, path: request.url, headers: { ...request.headers, host: "127.0.0.1" } }, (answer) => {
    response.writeHead(answer.statusCode ?? 502, answer.headers);
    answer.pipe(response);
  });
  outgoing.on("error", () => response.destroy());
  request.pipe(outgoing);
}

/** A data frame the server sent to a page: its kind and room (a hint carries nothing else); a pong's nonce and clientTs. */
export interface Frame { kind: string; room: string | null; nonce: string | null; clientTs: number | null; dropped: boolean }
/** A ping a page sent: its nonce, clientTs and room. */
export interface Ping { nonce: string; clientTs: number; room: string | null }
/** A page's own record of one of its sockets (Playwright's view of the page's WebSocket). */
interface PageSocket { sent: Buffer[]; received: Buffer[]; closed: boolean }

function binary(payload: string | Buffer): Buffer {
  if (typeof payload === "string") throw new Error("a live message was sent as text");
  return payload;
}

function liveFrame(payload: Buffer): LiveFrame {
  if (payload.byteLength > PRODUCTION_LIMITS.live.frameBytes) throw new Error("oversized live message");
  return decodeUeba(LiveFrame.binCodec(), payload);
}

function asPing(frame: LiveFrame): Ping {
  if (frame.kind !== "ping" || frame.nonce === undefined || frame.clientTs === undefined) throw new Error("expected a ping");
  return { nonce: frame.nonce, clientTs: frame.clientTs, room: frame.room ?? null };
}

/**
 * One live connection through the page's origin, frame by frame both ways. It counts what awaits an answer: the
 * server's control pings (the browser answers them itself) and the pages' pings that reached it. `flush` sends a control
 * ping of the harness's own to the bridge, which answers it after it has read every frame sent before; its pong is not
 * passed to the page. Once it is back, the bridge has processed every frame of the browser that passed before it, and
 * the harness has seen every frame the bridge wrote before.
 */
class Connection {
  ended = false;
  private serverPings = 0;
  private browserPongs = 0;
  private readonly unanswered = new Set<string>();
  /** The data frames that passed, each way, in order (the page's own record of its socket is matched against them). */
  readonly fromBrowserMessages: Buffer[] = [];
  readonly toBrowserMessages: Buffer[] = [];
  private flushes = 0;
  private readonly flushing = new Map<string, () => void>();
  private readonly listeners = new Set<() => void>();
  private readonly upstream: Socket;
  private readonly notify: () => void;

  /** `notify`: told of every frame and of the end. */
  constructor(upstream: Socket, notify: () => void) { this.upstream = upstream; this.notify = notify; }

  /** A frame of the browser, on its way to the server. */
  fromBrowser(frame: WireFrame, pings: Ping[]): void {
    if (frame.opcode === OPCODE.pong) this.browserPongs++;
    if (frame.opcode === OPCODE.binary) {
      this.fromBrowserMessages.push(frame.payload);
      const ping = asPing(liveFrame(frame.payload));
      pings.push(ping);
      this.unanswered.add(ping.nonce);
    }
    this.upstream.write(encodeFrame(frame, true));
    this.changed();
  }

  /** A frame of the server; `false`: not passed to the page. */
  fromServer(frame: WireFrame, frames: Frame[], dropPongs: boolean, dropRooms: boolean): boolean {
    let pass = true;
    if (frame.opcode === OPCODE.ping) this.serverPings++;
    if (frame.opcode === OPCODE.pong) {
      const payload = frame.payload.toString("utf8");
      const done = this.flushing.get(payload);
      if (done !== undefined) { this.flushing.delete(payload); done(); pass = false; }
    }
    if (frame.opcode === OPCODE.binary) {
      const message = liveFrame(frame.payload);
      if (message.kind === "pong" && message.nonce !== undefined) { this.unanswered.delete(message.nonce); pass = !dropPongs; }
      if (message.kind === "rooms") pass = !dropRooms;
      frames.push({ kind: message.kind, room: message.room ?? null, nonce: message.nonce ?? null, clientTs: message.clientTs ?? null, dropped: !pass });
      if (pass) this.toBrowserMessages.push(frame.payload);
    }
    this.changed();
    return pass;
  }

  end(): void {
    this.ended = true;
    for (const done of this.flushing.values()) done();
    this.flushing.clear();
    this.changed();
  }

  /** Waits until nothing awaits an answer, confirmed by a flush after the last answer. */
  async settle(): Promise<void> {
    for (;;) {
      if (this.ended) return;
      await this.flush();
      if (this.ended || (this.serverPings === this.browserPongs && this.unanswered.size === 0)) return;
      await new Promise<void>((resolve) => { const once = () => { this.listeners.delete(once); resolve(); }; this.listeners.add(once); });
    }
  }

  private flush(): Promise<void> {
    const payload = `${FLUSH}${++this.flushes}`;
    return new Promise<void>((resolve) => {
      this.flushing.set(payload, resolve);
      this.upstream.write(encodeFrame({ final: true, opcode: OPCODE.ping, payload: Buffer.from(payload, "utf8") }, true));
    });
  }

  private changed(): void { for (const listener of [...this.listeners]) listener(); this.notify(); }
}

/** The socket's upgrade, passed to the bridge: the request and the bridge's answer byte for byte, then frame by frame
 * through a `Connection`. `host`: the `Host` the bridge is to see (the page's origin may use another name for the
 * loopback). */
function forwardUpgrade(bridge: HttpBridge, request: IncomingMessage, socket: Duplex, head: Buffer, host: string,
  world: { frames: Frame[]; pings: Ping[]; dropPongs: boolean; dropRooms: boolean; notify(): void }, connections: Set<Connection>, ended: Set<Connection>): void {
  const target = new URL(bridge.origin);
  const fromServer = new FrameReader(Number.MAX_SAFE_INTEGER);
  const fromBrowser = new FrameReader(Number.MAX_SAFE_INTEGER);
  let response = Buffer.alloc(0), switched = false;
  const upstream: Socket = connect(Number(target.port), target.hostname, () => {
    const lines = [`${request.method} ${request.url} HTTP/1.1`];
    for (let index = 0; index < request.rawHeaders.length; index += 2) {
      const name = request.rawHeaders[index]!;
      lines.push(`${name}: ${name.toLowerCase() === "host" ? host : request.rawHeaders[index + 1]}`);
    }
    upstream.write(lines.join("\r\n") + "\r\n\r\n");
    const toServer = (chunk: Buffer) => { for (const read of fromBrowser.push(chunk)) if (read.kind === "frame") connection.fromBrowser(read.frame, world.pings); };
    const toBrowser = (chunk: Buffer) => {
      for (const read of fromServer.push(chunk)) if (read.kind === "frame" && connection.fromServer(read.frame, world.frames, world.dropPongs, world.dropRooms)) socket.write(encodeFrame(read.frame, false));
    };
    upstream.on("data", (chunk: Buffer) => {
      if (switched) { toBrowser(chunk); return; }
      response = Buffer.concat([response, chunk]);
      const end = response.indexOf("\r\n\r\n");
      if (end < 0) return;
      switched = true;
      if (!response.subarray(0, end).toString("latin1").startsWith("HTTP/1.1 101")) { socket.end(response); return; }
      socket.write(response.subarray(0, end + 4));
      connections.add(connection);
      toBrowser(response.subarray(end + 4));
    });
    if (head.length > 0) toServer(head);
    socket.on("data", toServer);
  });
  const connection = new Connection(upstream, world.notify);
  const end = () => { connection.end(); if (connections.delete(connection)) ended.add(connection); upstream.destroy(); socket.destroy(); };
  upstream.on("error", end); upstream.on("close", end);
  socket.on("error", end); socket.on("close", end);
}

/** A plain-HTTP name for the loopback that is no loopback name: a page served there is not a secure context. */
export const INSECURE_HOST = "blabber.test";

export function openWorld(): Promise<World> { return openWorldWith("allowed"); }

/** A world whose service allows an administrator's `othersDirect` or refuses it (`administrators.othersDirect`, P10). */
export function openWorldWith(othersDirect: OthersDirectPolicy): Promise<World> {
  return openWorldOf((scheduler) => contractService(scheduler, { ...memoryProfile(othersDirect), limits: PRODUCTION_LIMITS }));
}

/** A world whose service lists the search modes `served` (which a case may change while it runs). */
export function openWorldServing(served: SearchModes): Promise<World> {
  return openWorldOf((scheduler) => serviceServing(scheduler, PRODUCTION_LIMITS, "allowed", served));
}

async function openWorldOf(make: (scheduler: ManualScheduler) => MemoryBlabber): Promise<World> {
  const dist = process.env.BLABBER_WEB_DIST;
  if (dist === undefined || !dist.startsWith("/")) throw new Error("BLABBER_WEB_DIST must name the built page (an absolute path)");
  if (process.env.PLAYWRIGHT_BROWSERS_PATH === undefined) throw new Error("provisioned browsers required (PLAYWRIGHT_BROWSERS_PATH); no downloads");
  const root = resolve(dist);
  const scheduler = new ManualScheduler(TEST_EPOCH_MS);
  /** The browser sessions the account plane knows, by secret: their account. */
  const sessions = new Map<string, string>();
  const limits = PRODUCTION_LIMITS;
  const service = make(scheduler);
  let bridge: HttpBridge | null = null;
  const requests: string[] = [];
  const state: { liveDown: boolean; liveHeld: boolean; models: ModelsAnswers | null } = { liveDown: false, liveHeld: false, models: null };
  const held: Array<() => void> = [];
  /** The account plane's held paths, the requests waiting at each, and who waits for an arrival. */
  const accountHolds = { holding: new Set<string>(), waiting: new Map<string, Array<() => void>>(), arrived: new Set<() => void>(), full: false, answerFirst: false };
  const holdingAccount = async (path: string): Promise<void> => {
    if (!accountHolds.holding.has(path)) return;
    await new Promise<void>((resolve) => {
      accountHolds.waiting.set(path, [...(accountHolds.waiting.get(path) ?? []), resolve]);
      for (const arrived of [...accountHolds.arrived]) arrived();
    });
  };
  const heard = new Set<() => void>();
  const traffic = { frames: [] as Frame[], pings: [] as Ping[], dropPongs: false, dropRooms: false, notify: () => { for (const listener of [...heard]) listener(); } };
  const connections = new Set<Connection>();
  /** Connections that ended, kept so that a page's socket can still be matched to its end. */
  const ended = new Set<Connection>();
  /** The open pages, whose clocks `advance` moves, and the contexts whose clock is installed. */
  const pages = new Set<Page>();
  const clocked = new WeakSet<BrowserContext>();
  const pageSockets = new Map<Page, PageSocket[]>();
  const server: Server = createServer((request, response) => {
    const path = (request.url ?? "/").split("?")[0]!;
    if (path.startsWith("/api/account/") || path.startsWith("/api/models/")) {
      if (request.headers.accept !== UEBA_MEDIA_TYPE) { response.writeHead(406, { "Cache-Control": "no-store" }).end(); return; }
      if (request.method === "POST" && request.headers["content-type"] !== UEBA_MEDIA_TYPE) { response.writeHead(415, { "Cache-Control": "no-store" }).end(); return; }
    }
    if (path.startsWith("/api/account/v1")) { account(service, sessions, request, response, path.slice("/api/account/v1".length), holdingAccount, accountHolds.full, accountHolds.answerFirst).catch(() => response.destroy()); return; }
    if (state.models !== null && (path === MODELS_PATH || path.startsWith(`${MODELS_PATH}/`))) {
      requests.push(path);
      modelsView(service, state.models, request, response, path).catch(() => response.destroy());
      return;
    }
    if (path.startsWith("/api/")) { requests.push(path); forward(bridge!, request, response); return; }
    if (request.method !== "GET") { reply(response, 404, failure("not-found", "unknown operation")); return; }
    file(root, response, path).catch(() => response.destroy());
  });
  server.on("upgrade", (request, socket, head) => {
    if (state.liveDown) { socket.destroy(); return; }
    if (state.liveHeld) { held.push(() => server.emit("upgrade", request, socket, head)); return; }
    requests.push((request.url ?? "").split("?")[0]!);
    forwardUpgrade(bridge!, request, socket, head, "127.0.0.1", traffic, connections, ended);
  });
  // Until the caller owns the world, startup must unwind even a partially opened fixture.
  const close = async (browser?: Browser): Promise<void> => {
    const failures: unknown[] = [];
    try { await browser?.close(); } catch (error) { failures.push(error); }
    try { service.close(); } catch (error) { failures.push(error); }
    try { await bridge?.close(); } catch (error) { failures.push(error); }
    if (server.listening) {
      try {
        await new Promise<void>((done, reject) => {
          server.close((error) => error ? reject(error) : done());
          server.closeAllConnections();
        });
      } catch (error) { failures.push(error); }
    }
    if (failures.length) throw new AggregateError(failures, "browser world cleanup failed");
  };
  let origin: string, insecureOrigin: string, browser: Browser;
  try {
    await new Promise<void>((done, reject) => {
      server.once("error", reject);
      server.listen(0, "127.0.0.1", () => {
        server.off("error", reject);
        done();
      });
    });
    const port = (server.address() as AddressInfo).port;
    origin = `http://127.0.0.1:${port}`;
    insecureOrigin = `http://${INSECURE_HOST}:${port}`;
    bridge = await openHttpBridge(service, limits, 0, [origin, insecureOrigin]);
    // The insecure name resolves to the loopback in this browser only.
    browser = await chromium.launch({ headless: true, args: [`--host-resolver-rules=MAP ${INSECURE_HOST} 127.0.0.1`] });
  } catch (error) {
    try { await close(); } catch (cleanup) {
      throw new AggregateError([error, cleanup], "browser world startup and cleanup failed", { cause: error });
    }
    throw error;
  }
  const tokens = new Map<string, string>();
  const token = (accountId: string) => { if (!tokens.has(accountId)) tokens.set(accountId, service.issueToken(accountId)); return tokens.get(accountId)!; };
  const people = new Map<string, string>();
  const person = (accountId: string) => { if (!people.has(accountId)) { const session = service.signIn(accountId, undefined); sessions.set(session, accountId); people.set(accountId, session); } return people.get(accountId)!; };
  let requestIds = 0;
  const signal = () => new AbortController().signal;
  /**
   * Nothing in transit between a page's socket and the harness: every data frame an open page socket sent has reached
   * the harness's connection for it (matched by its first frame), every data frame the harness passed has been received
   * by the page's socket, and a socket whose connection ended has ended in the page too.
   */
  const delivered = (): boolean => [...pages].every((page) => (pageSockets.get(page) ?? []).every((socket) => {
    if (socket.closed || socket.sent.length === 0) return true;
    const connection = [...connections, ...ended].find((candidate) => candidate.fromBrowserMessages[0]?.equals(socket.sent[0]!));
    if (connection === undefined) return false;
    if (connection.ended) return false;
    return connection.fromBrowserMessages.length === socket.sent.length && socket.received.length === connection.toBrowserMessages.length;
  }));
  const quiet = async (): Promise<void> => {
    let bound: ReturnType<typeof setTimeout> | undefined;
    const failure = new Promise<never>((_, reject) => { bound = setTimeout(() => reject(new Error("the live connections did not become quiet")), FAILURE_BOUND_MS); });
    const settle = async (): Promise<void> => {
      for (;;) {
        await Promise.all([...connections].map((connection) => connection.settle()));
        if (delivered()) return;
        await new Promise<void>((resolve) => { const once = () => { if (!delivered()) return; heard.delete(once); resolve(); }; heard.add(once); });
      }
    };
    try { await Promise.race([settle(), failure]); } finally { clearTimeout(bound); }
  };
  const stepped = async (ms: number, clocks: () => readonly Page[]): Promise<void> => {
    for (let done = 0; done < ms;) {
      const step = Math.min(STEP_MS, ms - done);
      await scheduler.advance(step);
      // Playwright's clock belongs to the browser context: every tab of a context moves with it, once.
      for (const context of new Set(clocks().map((page) => page.context()))) await context.clock.runFor(step);
      await quiet();
      done += step;
    }
  };
  const watch = (page: Page, errors: string[]) => {
    pages.add(page);
    // The page's own record of its sockets: the binary frames it sent and received, and whether the socket ended.
    page.on("websocket", (socket) => {
      const entry: PageSocket = { sent: [], received: [], closed: false };
      pageSockets.set(page, [...(pageSockets.get(page) ?? []), entry]);
      socket.on("framesent", (frame) => { entry.sent.push(binary(frame.payload)); traffic.notify(); });
      socket.on("framereceived", (frame) => { entry.received.push(binary(frame.payload)); traffic.notify(); });
      socket.on("close", () => { entry.closed = true; traffic.notify(); });
    });
    page.on("close", () => pages.delete(page));
    page.on("pageerror", (error) => errors.push(error.message));
    // The browser's own lines for an answer that is not 2xx (the account module's 404s, a 401) and for a socket that
    // could not connect are no page error.
    page.on("console", (message) => {
      const line = message.text();
      if (message.type() === "error" && !line.startsWith("Failed to load resource:") && !/^WebSocket connection to '.*' failed/.test(line)) errors.push(line);
    });
  };
  const world: World = {
    scheduler, service, bridge, origin, insecureOrigin, requests, frames: traffic.frames, pings: traffic.pings, browser,
    probe(page) {
      const socket = (pageSockets.get(page) ?? []).filter((entry) => !entry.closed).at(-1);
      if (socket === undefined) throw new Error("the page has no open socket to probe");
      const from = socket.sent.length;
      return {
        answered: (at) => new Promise<Ping>((resolve, reject) => {
          const find = (): Ping | undefined => {
            const pongs = new Set(socket.received.map(liveFrame).filter((frame) => frame.kind === "pong").map((frame) => frame.nonce));
            return socket.sent.slice(from).map(liveFrame).map(asPing).find((ping) => ping.clientTs >= at && pongs.has(ping.nonce));
          };
          const stop = (error: Error | null, ping: Ping | null) => { heard.delete(check); clearTimeout(bound); if (error !== null) reject(error); else resolve(ping!); };
          const check = () => {
            const ping = find();
            if (ping !== undefined) stop(null, { nonce: ping.nonce, clientTs: ping.clientTs, room: ping.room });
            else if (socket.closed) stop(new Error("the probed socket ended before a later ping was answered"), null);
          };
          const bound = setTimeout(() => stop(new Error("expected a later ping answered on the probed socket"), null), FAILURE_BOUND_MS);
          heard.add(check);
          check();
        }),
      };
    },
    get dropPongs() { return traffic.dropPongs; },
    set dropPongs(value: boolean) { traffic.dropPongs = value; },
    get dropRooms() { return traffic.dropRooms; },
    set dropRooms(value: boolean) { traffic.dropRooms = value; },
    get fullAccounts() { return accountHolds.full; },
    set fullAccounts(value: boolean) { accountHolds.full = value; },
    get answerFirst() { return accountHolds.answerFirst; },
    set answerFirst(value: boolean) { accountHolds.answerFirst = value; },
    holdAccount(path) { accountHolds.holding.add(path); },
    releaseAccount(path) { accountHolds.holding.delete(path); for (const go of accountHolds.waiting.get(path) ?? []) go(); accountHolds.waiting.delete(path); },
    releaseAccounts() { for (const path of [...accountHolds.holding, ...accountHolds.waiting.keys()]) world.releaseAccount(path); },
    accountWaiting(path) {
      if ((accountHolds.waiting.get(path) ?? []).length > 0) return Promise.resolve();
      return new Promise<void>((resolve) => { const once = () => { if ((accountHolds.waiting.get(path) ?? []).length === 0) return; accountHolds.arrived.delete(once); resolve(); }; accountHolds.arrived.add(once); });
    },
    get liveDown() { return state.liveDown; },
    set liveDown(value: boolean) { state.liveDown = value; },
    get models() { return state.models; },
    set models(value: ModelsAnswers | null) { state.models = value; },
    get liveHeld() { return state.liveHeld; },
    set liveHeld(value: boolean) { state.liveHeld = value; },
    releaseLive() { state.liveHeld = false; for (const next of held.splice(0)) next(); },
    async context(options = {}) {
      const context = await browser.newContext({ viewport: { width: options.width ?? 1440, height: options.height ?? 900 }, locale: "en-GB", timezoneId: "UTC",
        colorScheme: options.colorScheme ?? "light", serviceWorkers: "block" });
      const errors: string[] = [];
      const page = await world.tab(context, errors, TEST_EPOCH_MS);
      return { context, page, errors };
    },
    async tab(context, errors, time) {
      const page = await context.newPage();
      watch(page, errors);
      // The clock is the context's: installed and paused once, for the first tab; a later tab shares it.
      if (!clocked.has(context)) {
        clocked.add(context);
        await page.clock.install({ time });
        await page.clock.pauseAt(time);
      }
      page.setDefaultTimeout(FAILURE_BOUND_MS);
      return page;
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
    async archive(room, archived) { await world.archiveAs("operator", room, archived); },
    async archiveAs(accountId, room, archived) {
      const cookie = person(accountId);
      await service.personClient(() => cookie, actorOf(accountId)).archive(new ArchiveRequest(room, archived), signal());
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
          if (posted > 0 && posted % PRODUCTION_LIMITS.postsPerMinute === 0) await world.advanceService(MINUTE_MS);
          posted++;
          return (await client.post(new PostRequest(room, sessionKey, to, text, undefined, `r${++requestIds}`), signal())).seq;
        },
        async report(activity) { await client.pull(new PullRequest(room, sessionKey, 0, 1, 0, activity), signal()); },
        async detach() { await client.detach(new DetachRequest(room, sessionKey, undefined), signal()); },
      };
    },
    advance: (ms) => stepped(ms, () => [...pages]),
    advanceService: (ms) => stepped(ms, () => []),
    quiet,
    close: () => close(browser),
  };
  return world;
}

