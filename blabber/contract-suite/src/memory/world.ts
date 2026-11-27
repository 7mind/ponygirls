/**
 * Worlds of the contract suite over the in-memory service: called directly, and through the HTTP clients behind the
 * loopback bridge. Both run on a manual clock, so no case waits for real time.
 */
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import type { OthersDirectPolicy, PersonClient } from "../client.ts";
import { HttpPersonClient, HttpSessionClient, PLAIN_HTTP_COOKIE } from "../http.ts";
import type { ContractAccount, ContractWorld } from "../suite/world.ts";
import { openHttpBridge } from "./bridge.ts";
import { ManualScheduler, settle, TEST_EPOCH_MS } from "./clock.ts";
import { type MemoryAccount, MemoryBlabber } from "./service.ts";

const ACCOUNTS: Readonly<Record<ContractAccount, MemoryAccount>> = {
  first: { id: "alice", type: "human", displayName: "Alice", admin: false },
  second: { id: "bob", type: "human", displayName: "Bob", admin: false },
  third: { id: "carol", type: "agent", displayName: "Carol's automation", admin: false },
  administrator: { id: "operator", type: "human", displayName: "Operator", admin: true },
};
const CONTRACT_ACCOUNTS: readonly ContractAccount[] = ["first", "second", "third", "administrator"];
/** Event-loop turns `waiting` lets pass before it declares that the long polls never arrived. */
const WAITING_TURNS = 10_000;

/** The service of a contract world: four accounts, no embedding endpoint, direct messages indexed by words. */
export function contractService(scheduler: ManualScheduler, othersDirect: OthersDirectPolicy): MemoryBlabber {
  return new MemoryBlabber(scheduler, {
    accounts: CONTRACT_ACCOUNTS.map((account) => ACCOUNTS[account]),
    othersDirect,
    modes: [SearchMode.Lexical],
    directModes: [SearchMode.Lexical],
  });
}

async function untilWaiting(service: MemoryBlabber, count: number): Promise<void> {
  for (let turn = 0; turn < WAITING_TURNS; turn++) {
    if (service.waiting() >= count) return;
    await settle();
  }
  throw new Error(`${count} long polls were expected to wait; ${service.waiting()} do`);
}

function tokens(service: MemoryBlabber): Record<ContractAccount, string> {
  return {
    first: service.issueToken(ACCOUNTS.first.id),
    second: service.issueToken(ACCOUNTS.second.id),
    third: service.issueToken(ACCOUNTS.third.id),
    administrator: service.issueToken(ACCOUNTS.administrator.id),
  };
}

const never = new AbortController().signal;

export async function openMemoryWorld(othersDirect: OthersDirectPolicy): Promise<ContractWorld> {
  const scheduler = new ManualScheduler(TEST_EPOCH_MS);
  const service = contractService(scheduler, othersDirect);
  const secrets = tokens(service);
  return {
    othersDirect,
    token: (account) => service.sessionClient(secrets[account]),
    browser: () => {
      let cookie: string | undefined;
      return {
        signIn: async (account): Promise<PersonClient> => {
          cookie = service.signIn(ACCOUNTS[account].id, cookie);
          const identity = await service.personClient(() => cookie, undefined).whoami(never);
          return service.personClient(() => cookie, identity.actor);
        },
      };
    },
    advance: (ms) => scheduler.advance(ms),
    waiting: (count) => untilWaiting(service, count),
    close: async () => {},
  };
}

export async function openBridgeWorld(othersDirect: OthersDirectPolicy): Promise<ContractWorld> {
  const scheduler = new ManualScheduler(TEST_EPOCH_MS);
  const service = contractService(scheduler, othersDirect);
  const secrets = tokens(service);
  const bridge = await openHttpBridge(service, 0);
  const fetcher: typeof fetch = (input, init) => fetch(input, init);
  return {
    othersDirect,
    token: (account) => new HttpSessionClient({ origin: bridge.origin, token: secrets[account], fetch: fetcher }),
    browser: () => {
      let session: string | undefined;
      const cookie = (): string => (session === undefined ? "" : `${PLAIN_HTTP_COOKIE}=${session}`);
      return {
        signIn: async (account): Promise<PersonClient> => {
          session = service.signIn(ACCOUNTS[account].id, session);
          const identity = await new HttpPersonClient({ origin: bridge.origin, cookie, actor: "", fetch: fetcher }).whoami(never);
          return new HttpPersonClient({ origin: bridge.origin, cookie, actor: identity.actor, fetch: fetcher });
        },
      };
    },
    advance: (ms) => scheduler.advance(ms),
    waiting: (count) => untilWaiting(service, count),
    close: () => bridge.close(),
  };
}
