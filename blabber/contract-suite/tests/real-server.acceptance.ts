/**
 * The contract suite with its own HTTP clients against a real blabber server: on demand only, through
 * `tests/run-real.sh`, which creates a throwaway instance and its accounts and sets the variables read here.
 *
 * The server's people sign in with their passwords on the account plane (`POST /api/account/v1/login`), as a browser
 * does, and get browser sessions (cookie `blabber-dev` on the instance's plain-HTTP origin). The world cannot move the
 * server's clock, watch its waiting pulls or set a room's head; it tells when a live socket has settled through barriers
 * of its own (`settlesLive`, below). The profile declares raw HTTP access, search, the live socket, browsers and settled
 * sockets, so the suite registers every case that needs nothing else.
 *
 * Settled sockets. Before the first socket of a world opens, every person account gets barrier rooms of its own (an
 * agent session of the account attached in each; ids that sort after every room a case names), and one probe socket
 * proves that the server has offered those attaches: it sees the hint of a room created after it was registered. A
 * socket is registered after the server switched protocols, and a commit offered before that never reaches it, so every
 * socket of the world, the probe included, is registered before it is used: a ping naming no room is answered (its pong
 * is the world's). Each `settled`
 * then commits in an unused barrier room of the socket's account (an attach with a new topic, a System message) and
 * waits for that room's hint. Nothing else is ever committed in that room after the case's sockets opened, so its hint
 * can only come from the offer of this commit; the server offers commits in their order and sends what a socket owes as
 * close, control frames, rooms, then pending rooms by room id, so every hint owed for a commit before the barrier comes
 * first. The barrier rooms' frames are the world's: the socket the case sees never returns them. A socket that has
 * closed has settled once the server has closed its TCP connection, which it does after releasing the socket (its
 * report withdrawn, its place freed).
 *
 * The order of the start. This process starts before the throwaway server: it binds the scripted embedding endpoint
 * (`src/embedding/endpoint.ts`) to port zero and keeps it bound, writes the port it got to the FIFO
 * `BLABBER_REAL_PORT_FIFO`, from which `tests/run-real.sh` writes the server's configuration, and waits for the line
 * on the FIFO `BLABBER_REAL_READY_FIFO` that names the server's origin once it is ready; it reads the accounts' secret
 * files after that line, as the script creates them after this process has started.
 *
 * Semantic and Hybrid search. The server's one indexing worker claims its due jobs in the
 * order of their source ids (room id, then sequence) and publishes each before it claims the next. A case searches by
 * meaning in a room whose id sorts before every other room's (`meaningRoom`), so its messages are claimed before the
 * backlog of every other case's; `index.settled(room)` posts a marker, as the `service` account, in the room
 * `<room>.index`, whose id sorts right after the case's room and before any other, and waits until the endpoint has
 * received that marker's document: every message posted in the case's room before the marker was claimed by then. A
 * claimed document is published before the next claim, unless its attempt failed and waits for a retry: so `settled`
 * then searches the case's room once as the reader the case names and fails, saying that an earlier document is not
 * published, when anything of the room is still pending. `index.hold` is the endpoint's hold.
 *
 * The server limits password sign-ins per client address (ten a minute). The loopback client stands where the
 * deployment's reverse proxy stands, which the server trusts for `X-Forwarded-For`: each world signs in as a client
 * address of its own (from 198.18.0.0/15, the benchmarking range), so that the suite's many worlds are as many clients.
 */
import { randomBytes } from "node:crypto";
import { readFileSync } from "node:fs";
import { open as openFile, writeFile } from "node:fs/promises";
import { after } from "node:test";
import { UEBA_MEDIA_TYPE } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { decodeAccountResponse, encodeAccountRequest } from "../../../shared/account-web/account-ueba.js";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import { startScriptedEmbedding } from "../src/embedding/endpoint.ts";
import type { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import type { PersonClient } from "../src/client.ts";
import { httpPersonClient, httpSessionClient, httpTokenSearchClient, PLAIN_HTTP_COOKIE, responseBytes } from "../src/http.ts";
import { PRODUCTION_LIMITS } from "../src/limits.ts";
import { LIVE_KIND, LIVE_PATH, type LiveClient } from "../src/live.ts";
import { blabberClientContract, type ContractAccount, type ContractBrowser, type ContractWorld, type IndexControl, type PersonAccount, type WorldProfile } from "../src/suite/index.ts";
import { requestLive, upgradeHeaders, websocketKey, type RawLiveSocket } from "../src/websocket.ts";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import type { LiveEvent } from "../src/live.ts";
import { attachRequest, unique } from "../src/suite/world.ts";

function required(name: string): string {
  const value = process.env[name];
  if (value === undefined || value === "") throw new Error(`${name} is not set: run tests/run-real.sh`);
  return value;
}

/** A token or password file holds the secret and a line feed (`blabber/scripts/pilot-server.sh add-user`). */
function secret(path: string): string {
  return readFileSync(path, "utf8").trim();
}

/** Bytes of one read of the ready FIFO; the line is far shorter. */
const READY_LINE_BYTES = 256;
/**
 * Tells `tests/run-real.sh` the endpoint's port and waits for its line naming the ready server's origin. The script
 * holds both FIFOs open for reading and writing from before this process starts, so neither open waits, and the ready
 * FIFO is opened before the port is written, so the line written after it reaches this reader. Reads up to the line's
 * end (or the end of the file: no line).
 */
async function readyServer(port: number): Promise<string> {
  const ready = await openFile(required("BLABBER_REAL_READY_FIFO"), "r");
  try {
    await writeFile(required("BLABBER_REAL_PORT_FIFO"), `${port}\n`);
    const buffer = Buffer.alloc(READY_LINE_BYTES);
    let text = "";
    while (!text.includes("\n")) {
      const { bytesRead } = await ready.read(buffer, 0, buffer.length, null);
      if (bytesRead === 0) break;
      text += buffer.toString("utf8", 0, bytesRead);
    }
    const line = text.split("\n")[0] ?? "";
    if (!/^http:\/\/127\.0\.0\.1:\d+$/.test(line)) throw new Error("tests/run-real.sh did not name a ready server");
    return line;
  } finally {
    await ready.close();
  }
}

const embedding = await startScriptedEmbedding();
after(() => embedding.close());
const origin = await readyServer(embedding.port);
const TOKEN: Readonly<Record<ContractAccount, string>> = {
  first: secret(required("BLABBER_REAL_TOKEN_FILE_FIRST")),
  second: secret(required("BLABBER_REAL_TOKEN_FILE_SECOND")),
  third: secret(required("BLABBER_REAL_TOKEN_FILE_THIRD")),
  administrator: secret(required("BLABBER_REAL_TOKEN_FILE_ADMINISTRATOR")),
  service: secret(required("BLABBER_REAL_TOKEN_FILE_SERVICE")),
};
/** The login (the account id, as the pilot tool writes it) and the password of each person. */
const LOGIN: Readonly<Record<PersonAccount, { login: string; password: string }>> = {
  first: { login: required("BLABBER_REAL_LOGIN_FIRST"), password: secret(required("BLABBER_REAL_PASSWORD_FILE_FIRST")) },
  second: { login: required("BLABBER_REAL_LOGIN_SECOND"), password: secret(required("BLABBER_REAL_PASSWORD_FILE_SECOND")) },
  third: { login: required("BLABBER_REAL_LOGIN_THIRD"), password: secret(required("BLABBER_REAL_PASSWORD_FILE_THIRD")) },
  administrator: { login: required("BLABBER_REAL_LOGIN_ADMINISTRATOR"), password: secret(required("BLABBER_REAL_PASSWORD_FILE_ADMINISTRATOR")) },
};
const fetcher: typeof fetch = (input, init) => fetch(input, init);
const never = new AbortController().signal;

/**
 * The configuration `blabber/scripts/pilot-server.sh` writes, with the scripted embedding endpoint that
 * `tests/run-real.sh` adds: the example's limits, no `othersDirect`.
 */
const profile: WorldProfile = {
  controlsTime: false, observesPulls: false, settlesLive: true, othersDirect: "refused", searchBuilt: true, scriptedEmbedding: true, liveSocket: true,
  rawHttp: true, setsHeads: false, browsers: true, limits: PRODUCTION_LIMITS,
};

/** The session of the `service` account in each case room's index barrier room. */
const indexSessions = new Map<string, Promise<{ client: ReturnType<typeof httpSessionClient>; key: string }>>();
/** Any query: `pending` does not depend on it. */
const SETTLED_QUERY = "settled";
const index: IndexControl = {
  settled: async (room, reader) => {
    const barrier = `${room}.index`;
    let session = indexSessions.get(barrier);
    if (session === undefined) {
      session = (async () => {
        const client = httpSessionClient({ origin, token: TOKEN.service, fetch: fetcher });
        const key = `pi:${unique("index")}`;
        await client.attach(attachRequest(barrier, key, "index", Accept.Room, undefined), never);
        return { client, key };
      })();
      indexSessions.set(barrier, session);
    }
    const { client, key } = await session;
    const marker = `m${randomBytes(8).toString("hex")}`;
    await client.post(new PostRequest(barrier, key, [], marker, undefined, unique("request")), never);
    await embedding.seen(marker);
    const searcher = httpTokenSearchClient({ origin, token: TOKEN[reader], fetch: fetcher });
    const { pending } = await searcher.search(new SearchRequest(SETTLED_QUERY, SearchMode.Semantic, room, undefined, undefined, false, false, 0, 1), never);
    if (pending !== 0n) {
      throw new Error(`index.settled: the marker after room ${room} reached the endpoint while ${pending} earlier message(s) of the room are not published: an earlier document's indexing failed and waits for its retry`);
    }
  },
  hold: (marker) => embedding.hold(marker),
};

/** An account's unused barrier rooms in a world, each used once. */
interface Barriers {
  /** Commits in the next unused barrier room as the account's session (an attach with a new topic): that room. */
  commit(): Promise<string>;
}
/** How many times a socket of one account may settle in one world. */
const BARRIER_ROOMS = 12;

/** A browser's socket as the case sees it, with the world's barrier frames taken out (see "Settled sockets" above). */
class BarrierSocket implements LiveClient {
  private readonly raw: RawLiveSocket;
  private readonly inner: LiveClient;
  private readonly barriers: Barriers;
  /** The prefix of the world's barrier rooms. */
  private readonly prefix: string;
  /** Events that arrived while the world waited for a barrier, in order, for the case. */
  private readonly held: LiveEvent[] = [];
  private closed = false;

  constructor(raw: RawLiveSocket, barriers: Barriers, prefix: string) {
    this.raw = raw;
    this.inner = raw.connection;
    this.barriers = barriers;
    this.prefix = prefix;
  }

  private ours(event: LiveEvent): boolean {
    return event.kind === "frame" && event.frame.room !== undefined && event.frame.room.startsWith(this.prefix);
  }
  private note(event: LiveEvent): LiveEvent {
    if (event.kind === "closed") this.closed = true;
    return event;
  }

  ping(nonce: string, clientTs: number, room: string | undefined): void { this.inner.ping(nonce, clientTs, room); }
  sendText(text: string): void { this.inner.sendText(text); }
  sendBurst(frames: readonly Uint8Array[]): void { this.inner.sendBurst(frames); }
  sendBinary(bytes: Uint8Array, final: boolean): void { this.inner.sendBinary(bytes, final); }
  sendContinuation(): void { this.inner.sendContinuation(); }
  answerHeartbeats(answer: boolean): void { this.inner.answerHeartbeats(answer); }
  get heartbeats(): number { return this.inner.heartbeats; }
  close(): void { this.inner.close(); }
  abort(): void { this.inner.abort(); }

  async next(): Promise<LiveEvent> {
    const kept = this.held.shift();
    if (kept !== undefined) return this.note(kept);
    for (;;) {
      const event = await this.inner.next();
      if (!this.ours(event)) return this.note(event);
    }
  }

  drain(): LiveEvent[] {
    const taken = [...this.held.splice(0), ...this.inner.drain().filter((event) => !this.ours(event))];
    taken.forEach((event) => this.note(event));
    return taken;
  }

  /**
   * Until the server has registered the socket: the switch answers before the socket is registered, and a commit
   * offered before that never reaches it. A ping (naming no room, so no report) is answered only by a registered socket;
   * its pong is the world's, what else arrives meanwhile is the case's.
   */
  async registered(): Promise<void> {
    const nonce = unique("registered");
    this.inner.ping(nonce, Date.now(), undefined);
    for (;;) {
      const event = await this.inner.next();
      if (event.kind === "frame" && event.frame.kind === LIVE_KIND.pong && event.frame.nonce === nonce) return;
      this.held.push(event);
      if (event.kind === "closed") return;
    }
  }

  async settled(): Promise<void> {
    if (this.closed || this.raw.gone || this.held.some((event) => event.kind === "closed")) {
      await this.raw.finished;
      return;
    }
    const room = await this.barriers.commit();
    for (;;) {
      const event = await this.inner.next();
      if (event.kind === "closed") {
        // The socket closed meanwhile: it has settled once the server has released it.
        this.held.push(event);
        await this.raw.finished;
        return;
      }
      if (this.ours(event)) {
        if (event.kind === "frame" && event.frame.room === room) return;
        continue;
      }
      this.held.push(event);
    }
  }
}

/** A client address of the benchmarking range 198.18.0.0/15, one per world. */
function clientAddress(): string {
  const bytes = randomBytes(3);
  return `198.${18 + (bytes[0]! & 1)}.${bytes[1]}.${bytes[2]}`;
}

/** A password sign-in of `account` from `address`, replacing `previous` (the browser's cookie): the new cookie. */
async function signedIn(account: PersonAccount, previous: string | undefined, address: string): Promise<string> {
  const path = "/api/account/v1/login";
  const headers: Record<string, string> = { Accept: UEBA_MEDIA_TYPE, "Content-Type": UEBA_MEDIA_TYPE, Origin: origin, "X-Forwarded-For": address };
  if (previous !== undefined) headers["Cookie"] = previous;
  const response = await fetcher(origin + path, { method: "POST", headers, body: encodeAccountRequest("POST", path, LOGIN[account]), redirect: "manual" });
  decodeAccountResponse("POST", path, response.status, await responseBytes(response));
  if (response.status !== 200) throw new Error(`the sign-in of ${account} was refused: ${response.status}`);
  const cookie = response.headers.getSetCookie().map((line) => line.split(";")[0]!).find((pair) => pair.startsWith(`${PLAIN_HTTP_COOKIE}=`));
  if (cookie === undefined || cookie === `${PLAIN_HTTP_COOKIE}=`) throw new Error(`the sign-in of ${account} set no session cookie`);
  return cookie;
}

async function actorOf(cookie: string): Promise<string> {
  const identity: Identity = await httpPersonClient({ origin, cookie: () => cookie, actor: "", fetch: fetcher }).whoami(never);
  return identity.actor;
}

async function open(): Promise<ContractWorld> {
  const address = clientAddress();
  /** The sockets the world's browsers opened: its end ends them, as the server they belong to outlives the world. */
  const sockets: LiveClient[] = [];
  const prefix = `zzzz-${unique("barrier")}`;
  /** Every person account's barrier rooms, prepared once, before the world's first socket opens (see "Settled sockets"). */
  let prepared: Promise<ReadonlyMap<PersonAccount, Barriers>> | undefined;
  const prepare = async (cookie: string, account: PersonAccount): Promise<ReadonlyMap<PersonAccount, Barriers>> => {
    const accounts: PersonAccount[] = ["first", "second", "third", "administrator"];
    const pools = new Map<PersonAccount, Barriers>();
    for (const [index, each] of accounts.entries()) {
      const client = httpSessionClient({ origin, token: TOKEN[each], fetch: fetcher });
      const key = `pi:${unique("barrier")}`;
      const rooms = Array.from({ length: BARRIER_ROOMS }, (_, n) => `${prefix}-${index}-${String(n).padStart(2, "0")}`);
      for (const room of rooms) await client.attach(attachRequest(room, key, "barrier", Accept.Room, undefined), never);
      let used = 0;
      pools.set(each, {
        commit: async () => {
          const room = rooms[used++];
          if (room === undefined) throw new Error(`more than ${BARRIER_ROOMS} settled sockets of one account in one world`);
          await client.attach(attachRequest(room, key, "barrier", Accept.Room, unique("barrier")), never);
          return room;
        },
      });
    }
    // The probe: a room created after it opened has its hint once every commit before that room was offered.
    const answer = await requestLive(origin, "GET", LIVE_PATH, [["Origin", origin], ...upgradeHeaders(websocketKey()), ["Cookie", cookie]], null);
    if (answer.kind === "refused") throw new Error(`the server refused the probe socket: ${answer.status}`);
    const probe = answer.socket;
    try {
      // Registered first (a ping answered): what is committed before the socket is registered never reaches it.
      const nonce = unique("probe");
      probe.connection.ping(nonce, Date.now(), undefined);
      for (;;) {
        const event = await probe.connection.next();
        if (event.kind === "closed") throw new Error(`the probe socket closed with ${event.code}`);
        if (event.frame.kind === LIVE_KIND.pong && event.frame.nonce === nonce) break;
      }
      const probed = `${prefix}-probe`;
      await httpSessionClient({ origin, token: TOKEN[account], fetch: fetcher }).attach(attachRequest(probed, `pi:${unique("probe")}`, "probe", Accept.Room, undefined), never);
      for (;;) {
        const event = await probe.connection.next();
        if (event.kind === "closed") throw new Error(`the probe socket closed with ${event.code}`);
        if (event.frame.room === probed) break;
      }
    } finally {
      probe.connection.close();
      await probe.finished;
    }
    return pools;
  };
  return {
    token: (account) => httpSessionClient({ origin, token: TOKEN[account], fetch: fetcher }),
    browser: (): ContractBrowser => {
      let cookie: string | undefined;
      let current: PersonAccount | undefined;
      return {
        signIn: async (account: PersonAccount): Promise<PersonClient> => {
          current = account;
          cookie = await signedIn(account, cookie, address);
          const held = cookie;
          return httpPersonClient({ origin, cookie: () => cookie ?? held, actor: await actorOf(held), fetch: fetcher });
        },
        live: async (): Promise<LiveClient> => {
          const credentials: Array<[string, string]> = cookie === undefined ? [] : [["Cookie", cookie]];
          if (cookie !== undefined && current !== undefined) prepared ??= prepare(cookie, current);
          const pools = prepared === undefined ? undefined : await prepared;
          const barriers = current === undefined ? undefined : pools?.get(current);
          const answer = await requestLive(origin, "GET", LIVE_PATH, [["Origin", origin], ...upgradeHeaders(websocketKey()), ...credentials], null);
          if (answer.kind === "refused") throw new Error(`the server refused a browser's live socket: ${answer.status}`);
          sockets.push(answer.socket.connection);
          if (barriers === undefined) return answer.socket.connection;
          const socket = new BarrierSocket(answer.socket, barriers, prefix);
          await socket.registered();
          return socket;
        },
        changeAccount: async (): Promise<void> => {
          throw new Error("the real server's accounts change through its configuration; no case of this profile asks for it");
        },
      };
    },
    clock: undefined,
    pulls: undefined,
    wire: {
      origin,
      token: (account) => TOKEN[account],
      session: async (account) => {
        const cookie = await signedIn(account, undefined, address);
        return { cookie, actor: await actorOf(cookie) };
      },
    },
    heads: undefined,
    index,
    close: async () => {
      for (const socket of sockets) socket.abort();
    },
  };
}

blabberClientContract("the suite's HTTP clients against the real server", profile, open);
