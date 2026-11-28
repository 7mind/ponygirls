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
 * Settled sockets. Each world has a barrier room of its own whose id sorts after every room a case names, and the account
 * of each socket a browser opens has an agent session there, attached before the socket opens. A socket that is open has
 * settled once the hint of a commit in the barrier room (an attach of that session with a new topic, a System message)
 * has arrived: the server sends what a socket owes in the order close, control frames, rooms, then pending rooms by room
 * id, and offers commits in their order, so a hint owed for any commit before the barrier comes before the barrier's
 * hint. The barrier's frames are the world's: the socket the case sees never returns them. A socket that has closed has
 * settled once the server has closed its TCP connection, which it does after releasing the socket (its report withdrawn,
 * its place freed).
 *
 * The server limits password sign-ins per client address (ten a minute). The loopback client stands where the
 * deployment's reverse proxy stands, which the server trusts for `X-Forwarded-For`: each world signs in as a client
 * address of its own (from 198.18.0.0/15, the benchmarking range), so that the suite's many worlds are as many clients.
 */
import { randomBytes } from "node:crypto";
import { readFileSync } from "node:fs";
import type { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import type { PersonClient } from "../src/client.ts";
import { httpPersonClient, httpSessionClient, PLAIN_HTTP_COOKIE } from "../src/http.ts";
import { PRODUCTION_LIMITS } from "../src/limits.ts";
import { LIVE_PATH, type LiveClient } from "../src/live.ts";
import { blabberClientContract, type ContractAccount, type ContractBrowser, type ContractWorld, type PersonAccount, type WorldProfile } from "../src/suite/index.ts";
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

const origin = required("BLABBER_REAL_URL");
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

/** The configuration `blabber/scripts/pilot-server.sh` writes: the example's limits, no `othersDirect`, lexical search. */
const profile: WorldProfile = {
  controlsTime: false, observesPulls: false, settlesLive: true, othersDirect: "refused", searchBuilt: true, liveSocket: true, rawHttp: true, setsHeads: false,
  browsers: true, limits: PRODUCTION_LIMITS,
};

/** The barrier room of a world and an account's agent session in it. */
interface Barrier {
  room: string;
  /** Commits in the barrier room as the account's session (an attach with a new topic); the head after the commit. */
  commit(): Promise<number>;
}

/** A browser's socket as the case sees it, with the world's barrier frames taken out (see "Settled sockets" above). */
class BarrierSocket implements LiveClient {
  private readonly raw: RawLiveSocket;
  private readonly inner: LiveClient;
  private readonly barrier: Barrier;
  /** Events that arrived while the world waited for a barrier, in order, for the case. */
  private readonly held: LiveEvent[] = [];
  private closed = false;

  constructor(raw: RawLiveSocket, barrier: Barrier) {
    this.raw = raw;
    this.inner = raw.connection;
    this.barrier = barrier;
  }

  private ours(event: LiveEvent): boolean {
    return event.kind === "frame" && event.frame.room === this.barrier.room;
  }
  private note(event: LiveEvent): LiveEvent {
    if (event.kind === "closed") this.closed = true;
    return event;
  }

  ping(nonce: string, clientTs: number, room: string | undefined): void { this.inner.ping(nonce, clientTs, room); }
  sendText(text: string, final: boolean): void { this.inner.sendText(text, final); }
  sendBurst(texts: readonly string[]): void { this.inner.sendBurst(texts); }
  sendBinary(): void { this.inner.sendBinary(); }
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

  async settled(): Promise<void> {
    if (this.closed || this.raw.gone || this.held.some((event) => event.kind === "closed")) {
      await this.raw.finished;
      return;
    }
    const head = await this.barrier.commit();
    for (;;) {
      const event = await this.inner.next();
      if (event.kind === "closed") {
        // The socket closed meanwhile: it has settled once the server has released it.
        this.held.push(event);
        await this.raw.finished;
        return;
      }
      if (this.ours(event)) {
        if (event.kind === "frame" && (event.frame.head ?? -1) >= head) return;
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
  const headers: Record<string, string> = { "Content-Type": "application/json", Origin: origin, "X-Forwarded-For": address };
  if (previous !== undefined) headers["Cookie"] = previous;
  const response = await fetcher(`${origin}/api/account/v1/login`, { method: "POST", headers, body: JSON.stringify(LOGIN[account]), redirect: "manual" });
  const body = await response.text();
  if (response.status !== 200 || body.length === 0) throw new Error(`the sign-in of ${account} was refused: ${response.status}`);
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
  const barrierRoom = `zzzz-${unique("barrier")}`;
  /** Each account's barrier session, attached once, before the first socket of the account opens. */
  const barriers = new Map<PersonAccount, Barrier>();
  const barrierOf = async (account: PersonAccount): Promise<Barrier> => {
    const known = barriers.get(account);
    if (known !== undefined) return known;
    const client = httpSessionClient({ origin, token: TOKEN[account], fetch: fetcher });
    const key = `pi:${unique("barrier")}`;
    await client.attach(attachRequest(barrierRoom, key, "barrier", Accept.Room, undefined), never);
    const barrier: Barrier = {
      room: barrierRoom,
      commit: async () => (await client.attach(attachRequest(barrierRoom, key, "barrier", Accept.Room, unique("barrier")), never)).room.lastSeq,
    };
    barriers.set(account, barrier);
    return barrier;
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
          const barrier = current === undefined ? undefined : await barrierOf(current);
          const answer = await requestLive(origin, "GET", LIVE_PATH, [["Origin", origin], ...upgradeHeaders(websocketKey()), ...credentials], null);
          if (answer.kind === "refused") throw new Error(`the server refused a browser's live socket: ${answer.status}`);
          sockets.push(answer.socket.connection);
          return barrier === undefined ? answer.socket.connection : new BarrierSocket(answer.socket, barrier);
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
    close: async () => {
      for (const socket of sockets) socket.abort();
    },
  };
}

blabberClientContract("the suite's HTTP clients against the real server", profile, open);
