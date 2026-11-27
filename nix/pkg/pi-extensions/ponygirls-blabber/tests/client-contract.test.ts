import { MemoryBlabber } from "./support/memory-blabber.ts";
import { openHttpBridge } from "./support/http-bridge.ts";
import { blabberClientContract, type ContractAccount } from "./client-contract.ts";
import { HttpBlabberClient } from "../src/http-client.ts";
import { PRODUCTION_TIMING, systemScheduler } from "../src/timing.ts";

const OWNER: Readonly<Record<ContractAccount, string>> = { first: "alice", second: "bob" };
const TOKEN: Readonly<Record<ContractAccount, string>> = {
  first: "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
  second: "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB",
};

// The long polls of these cases end by a post or an abort; no case waits for a timer to fire.
blabberClientContract("in-memory service", async () => {
  const service = new MemoryBlabber(systemScheduler);
  return { client: (account) => service.client(OWNER[account]), close: async () => {} };
});

blabberClientContract("HTTP client against the in-memory service", async () => {
  const service = new MemoryBlabber(systemScheduler);
  const bridge = await openHttpBridge(service, new Map([[TOKEN.first, OWNER.first], [TOKEN.second, OWNER.second]]), 0);
  return {
    client: (account) => new HttpBlabberClient({
      endpoint: bridge.origin, readToken: () => TOKEN[account], fetch: (input, init) => fetch(input, init), timing: PRODUCTION_TIMING, scheduler: systemScheduler,
    }),
    close: () => bridge.close(),
  };
});
