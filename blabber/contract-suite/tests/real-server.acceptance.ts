/**
 * The contract suite with its own HTTP clients against a real blabber server: on demand only, through
 * `tests/run-real.sh`, which creates a throwaway instance and its accounts and sets the variables read here.
 *
 * The server has bearer tokens and no browser sessions yet (until the accounts unit), and the world cannot move its
 * clock, watch its waiting pulls or set a room's head: the profile declares raw HTTP access, search and the live socket,
 * so the suite registers the cases that need nothing else (the live route's refusals before a socket exists among them).
 */
import { httpSessionClient } from "../src/http.ts";
import { PRODUCTION_LIMITS } from "../src/limits.ts";
import { blabberClientContract, type ContractAccount, type ContractWorld, type WorldProfile } from "../src/suite/index.ts";
import { readFileSync } from "node:fs";

function required(name: string): string {
  const value = process.env[name];
  if (value === undefined || value === "") throw new Error(`${name} is not set: run tests/run-real.sh`);
  return value;
}

/** A token file holds the 43-character token and a line feed (`blabber/scripts/pilot-server.sh add-user`). */
function token(path: string): string {
  return readFileSync(path, "utf8").trim();
}

const origin = required("BLABBER_REAL_URL");
const TOKEN: Readonly<Record<ContractAccount, string>> = {
  first: token(required("BLABBER_REAL_TOKEN_FILE_FIRST")),
  second: token(required("BLABBER_REAL_TOKEN_FILE_SECOND")),
  third: token(required("BLABBER_REAL_TOKEN_FILE_THIRD")),
  administrator: token(required("BLABBER_REAL_TOKEN_FILE_ADMINISTRATOR")),
  service: token(required("BLABBER_REAL_TOKEN_FILE_SERVICE")),
};
const fetcher: typeof fetch = (input, init) => fetch(input, init);

/** The configuration `blabber/scripts/pilot-server.sh` writes: the example's limits, no `othersDirect`, lexical search. */
const profile: WorldProfile = {
  controlsTime: false, observesPulls: false, othersDirect: "refused", searchBuilt: true, liveSocket: true, rawHttp: true, setsHeads: false, browsers: false,
  limits: PRODUCTION_LIMITS,
};

function noBrowser(): never {
  throw new Error("the server has no browser sessions yet; no case of this profile asks for one");
}

async function open(): Promise<ContractWorld> {
  return {
    token: (account) => httpSessionClient({ origin, token: TOKEN[account], fetch: fetcher }),
    browser: noBrowser,
    clock: undefined,
    pulls: undefined,
    wire: { origin, token: (account) => TOKEN[account], session: async () => noBrowser() },
    heads: undefined,
    close: async () => {},
  };
}

blabberClientContract("the suite's HTTP clients against the real server", profile, open);
