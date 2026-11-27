/**
 * The contract suite with its own HTTP clients against a real blabber server: on demand only, through
 * `tests/run-real.sh`, which creates a throwaway instance and its accounts and sets the variables read here.
 *
 * The server's people sign in with their passwords on the account plane (`POST /api/account/v1/login`), as a browser
 * does, and get browser sessions (cookie `blabber-dev` on the instance's plain-HTTP origin). The world cannot move the
 * server's clock, watch its waiting pulls or set a room's head: the profile declares raw HTTP access, search, the live
 * socket and browsers, so the suite registers every case that needs nothing else.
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
import { requestLive, upgradeHeaders, websocketKey } from "../src/websocket.ts";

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
  controlsTime: false, observesPulls: false, othersDirect: "refused", searchBuilt: true, liveSocket: true, rawHttp: true, setsHeads: false, browsers: true,
  limits: PRODUCTION_LIMITS,
};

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
  if (response.status !== 200) throw new Error(`the sign-in of ${account} was refused: ${response.status} ${body}`);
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
  return {
    token: (account) => httpSessionClient({ origin, token: TOKEN[account], fetch: fetcher }),
    browser: (): ContractBrowser => {
      let cookie: string | undefined;
      return {
        signIn: async (account: PersonAccount): Promise<PersonClient> => {
          cookie = await signedIn(account, cookie, address);
          const held = cookie;
          return httpPersonClient({ origin, cookie: () => cookie ?? held, actor: await actorOf(held), fetch: fetcher });
        },
        live: async (): Promise<LiveClient> => {
          const credentials: Array<[string, string]> = cookie === undefined ? [] : [["Cookie", cookie]];
          const answer = await requestLive(origin, "GET", LIVE_PATH, [["Origin", origin], ...upgradeHeaders(websocketKey()), ...credentials], null);
          if (answer.kind === "refused") throw new Error(`the server refused a browser's live socket: ${answer.status} ${answer.body}`);
          sockets.push(answer.socket.connection);
          return answer.socket.connection;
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
