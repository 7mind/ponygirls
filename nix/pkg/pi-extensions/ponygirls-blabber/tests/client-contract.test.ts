/**
 * The shared client contract suite (`blabber/contract-suite`) with the extension's HTTP client as the session client
 * of every account, against the suite's in-memory service behind its loopback HTTP bridge, on its manual clock.
 */
import { httpSessionClient } from "../../../../../blabber/contract-suite/src/http.ts";
import { bridgeProfile, openBridgeWorld } from "../../../../../blabber/contract-suite/src/memory/world.ts";
import { blabberClientContract, type ContractWorld } from "../../../../../blabber/contract-suite/src/suite/index.ts";
import { HttpBlabberClient } from "../src/http-client.ts";
import { PRODUCTION_TIMING, systemScheduler } from "../src/timing.ts";
import { suiteSessionClient } from "./support/contract.ts";

const fetcher: typeof fetch = (input, init) => fetch(input, init);
// The product's configuration lets an administrator ask for others' direct messages (Q209).
const profile = bridgeProfile("allowed");

async function open(): Promise<ContractWorld> {
  const world = await openBridgeWorld(profile);
  const wire = world.wire;
  if (wire === undefined) throw new Error("the bridge world has raw HTTP access");
  return {
    // The extension's deadlines are real time; the service's waits end on its manual clock, long before any deadline.
    token: (account) => suiteSessionClient(
      new HttpBlabberClient({ endpoint: wire.origin, readToken: () => wire.token(account), fetch: fetcher, timing: PRODUCTION_TIMING, scheduler: systemScheduler }),
      httpSessionClient({ origin: wire.origin, token: wire.token(account), fetch: fetcher }),
    ),
    browser: () => world.browser(),
    clock: world.clock,
    pulls: world.pulls,
    wire,
    heads: world.heads,
    close: () => world.close(),
  };
}

blabberClientContract("the extension's HTTP client against the in-memory service", profile, open);
