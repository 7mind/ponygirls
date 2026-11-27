/**
 * The shared client contract suite (`blabber/contract-suite`) with the extension's HTTP client as the session client,
 * against a real blabber server. On demand only, through `tests/run-real.sh`, which creates the server instance and its
 * accounts and sets the variables read here; not part of the flake check.
 *
 * The server has bearer tokens and no browser sessions yet, and the world cannot move its clock, watch its waiting
 * pulls or set a room's head: the profile declares exactly raw HTTP access, so the suite registers the cases that need
 * nothing else.
 */
import { type ContractAccount, type ContractWorld, type WorldProfile, blabberClientContract } from "../../../../../blabber/contract-suite/src/suite/index.ts";
import { httpSessionClient } from "../../../../../blabber/contract-suite/src/http.ts";
import { PRODUCTION_LIMITS } from "../../../../../blabber/contract-suite/src/limits.ts";
import { HttpBlabberClient } from "../src/http-client.ts";
import { readTokenFile } from "../src/settings.ts";
import { PRODUCTION_TIMING, systemScheduler } from "../src/timing.ts";
import { suiteSessionClient } from "./support/contract.ts";

function required(name: string): string {
  const value = process.env[name];
  if (value === undefined || value === "") throw new Error(`${name} is not set: run tests/run-real.sh`);
  return value;
}

const origin = required("BLABBER_REAL_URL");
const TOKEN_FILE: Readonly<Record<ContractAccount, string>> = {
  first: required("BLABBER_REAL_TOKEN_FILE_FIRST"),
  second: required("BLABBER_REAL_TOKEN_FILE_SECOND"),
  third: required("BLABBER_REAL_TOKEN_FILE_THIRD"),
  administrator: required("BLABBER_REAL_TOKEN_FILE_ADMINISTRATOR"),
  service: required("BLABBER_REAL_TOKEN_FILE_SERVICE"),
};
const fetcher: typeof fetch = (input, init) => fetch(input, init);

/** The configuration `blabber/scripts/pilot-server.sh` writes: the example's limits, and no `othersDirect` for administrators. */
const profile: WorldProfile = {
  controlsTime: false, observesPulls: false, othersDirect: "refused", searchBuilt: false, liveSocket: false, rawHttp: true, setsHeads: false, browsers: false,
  limits: PRODUCTION_LIMITS,
};

function noBrowser(): never {
  throw new Error("the server has no browser sessions yet; no case of this profile asks for one");
}

async function open(): Promise<ContractWorld> {
  return {
    token: (account) => suiteSessionClient(
      new HttpBlabberClient({ endpoint: origin, readToken: () => readTokenFile(TOKEN_FILE[account]), fetch: fetcher, timing: PRODUCTION_TIMING, scheduler: systemScheduler }),
      httpSessionClient({ origin, token: readTokenFile(TOKEN_FILE[account]), fetch: fetcher }),
    ),
    browser: noBrowser,
    clock: undefined,
    pulls: undefined,
    wire: { origin, token: (account) => readTokenFile(TOKEN_FILE[account]), session: async () => noBrowser() },
    heads: undefined,
    close: async () => {},
  };
}

blabberClientContract("the extension's HTTP client against the real server", profile, open);
