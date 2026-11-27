/**
 * The client contract suite with the HTTP client against a real blabber
 * server. On demand only (`npm run test:real`, through `tests/run-real.sh`,
 * which creates the server instance and its users and sets the variables
 * read here); not part of the flake check.
 */
import { blabberClientContract, type ContractAccount } from "./client-contract.ts";
import { HttpBlabberClient } from "../src/http-client.ts";
import { readTokenFile } from "../src/settings.ts";
import { PRODUCTION_TIMING, systemScheduler } from "../src/timing.ts";

function required(name: string): string {
  const value = process.env[name];
  if (value === undefined || value === "") throw new Error(`${name} is not set: run tests/run-real.sh`);
  return value;
}

const endpoint = required("BLABBER_REAL_URL");
const TOKEN_FILE: Readonly<Record<ContractAccount, string>> = {
  first: required("BLABBER_REAL_TOKEN_FILE_FIRST"),
  second: required("BLABBER_REAL_TOKEN_FILE_SECOND"),
};

blabberClientContract("HTTP client against the real server", async () => ({
  client: (account) => new HttpBlabberClient({
    endpoint, readToken: () => readTokenFile(TOKEN_FILE[account]), fetch: (input, init) => fetch(input, init), timing: PRODUCTION_TIMING, scheduler: systemScheduler,
  }),
  close: async () => {},
}));
