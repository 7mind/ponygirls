/**
 * Worlds of the contract suite over the in-memory service: called directly, and through the HTTP clients behind the
 * loopback bridge. Both run on a manual clock, observe the service's waiting pulls (and when a live socket has settled),
 * can move a room's head, and have search and the live socket; the bridge also gives raw HTTP access, and its sockets
 * are WebSockets over TCP.
 */
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import type { OthersDirectPolicy, PersonClient } from "../client.ts";
import { httpPersonClient, httpSessionClient, PLAIN_HTTP_COOKIE } from "../http.ts";
import { PRODUCTION_LIMITS, type ServiceLimits } from "../limits.ts";
import { LIVE_PATH, type LiveClient } from "../live.ts";
import { type RawLiveSocket, requestLive, upgradeHeaders, websocketKey } from "../websocket.ts";
import type { AccountChange, ContractAccount, ContractWorld, IndexControl, PersonAccount, PullObserver, WorldProfile } from "../suite/world.ts";
import { type HttpBridge, openHttpBridge } from "./bridge.ts";
import { ManualScheduler, settle, TEST_EPOCH_MS } from "./clock.ts";
import { directLive } from "./live.ts";
import { type MemoryAccount, MemoryBlabber } from "./service.ts";

const ACCOUNTS: Readonly<Record<ContractAccount, MemoryAccount>> = {
  first: { id: "alice", type: "human", displayName: "Alice", admin: false },
  second: { id: "bob", type: "human", displayName: "Bob", admin: false },
  third: { id: "carol", type: "human", displayName: "Carol", admin: false },
  administrator: { id: "operator", type: "human", displayName: "Operator", admin: true },
  service: { id: "ci", type: "agent", displayName: "CI service", admin: false },
};
const CONTRACT_ACCOUNTS: readonly ContractAccount[] = ["first", "second", "third", "administrator", "service"];
/** Event-loop turns `armed` and `drained` let pass before they declare that the expected long polls never came or went. */
const ARMING_TURNS = 10_000;

export function memoryProfile(othersDirect: OthersDirectPolicy): WorldProfile {
  return {
    controlsTime: true, observesPulls: true, othersDirect, searchBuilt: true, scriptedEmbedding: true, liveSocket: true, rawHttp: false, setsHeads: true,
    browsers: true, limits: PRODUCTION_LIMITS,
  };
}

/**
 * The limits of the bridge's service: every limit that `whoami` reports from configuration is distinct from the others
 * and from its production value, so that a service reporting defaults or one limit for another cannot pass (ruling
 * R26). The fixed rules (about, topic) and the presence, retention and sweep settings keep their production values. The
 * live socket's heartbeat and limits differ from production too, so that no live case assumes them.
 */
export const DISTINCT_LIMITS: ServiceLimits = Object.freeze({
  ...PRODUCTION_LIMITS,
  bodyBytes: 4_096,
  recipients: 12,
  participantsPerRoom: 48,
  postsPerMinute: 25,
  duplicateWindowMs: 45_000,
  pullMaxWaitMs: 20_000,
  pullMaxLimit: 40,
  historyMaxLimit: 80,
  live: Object.freeze({ heartbeatMs: 20_000, socketsPerAccount: 5, socketsPerSession: 3, frameBytes: 900, queuedFrames: 6, queuedBytes: 1_800 }),
});

/** The bridge serves lexical search only, so that the refusal of a mode the capabilities do not list has a world. */
export function bridgeProfile(othersDirect: OthersDirectPolicy): WorldProfile {
  return { ...memoryProfile(othersDirect), scriptedEmbedding: false, rawHttp: true, limits: DISTINCT_LIMITS };
}

/**
 * The service of a contract world: five accounts; with `scriptedEmbedding` every mode for room and direct messages
 * (the scripted vectors), otherwise lexical search only, as without an embedding endpoint.
 */
export function contractService(scheduler: ManualScheduler, profile: WorldProfile): MemoryBlabber {
  const modes = profile.scriptedEmbedding === true ? [SearchMode.Lexical, SearchMode.Semantic, SearchMode.Hybrid] : [SearchMode.Lexical];
  return new MemoryBlabber(scheduler, {
    accounts: CONTRACT_ACCOUNTS.map((account) => ACCOUNTS[account]),
    othersDirect: profile.othersDirect,
    modes,
    directModes: modes,
    limits: profile.limits,
  });
}

async function until(service: MemoryBlabber, holds: (waiting: number) => boolean, expected: string): Promise<void> {
  for (let turn = 0; turn < ARMING_TURNS; turn++) {
    if (holds(service.waiting())) return;
    await settle();
  }
  throw new Error(`${expected} long polls were expected to wait; ${service.waiting()} do`);
}

function observer(service: MemoryBlabber): PullObserver {
  return {
    waiting: () => service.waiting(),
    armed: (count) => until(service, (waiting) => waiting >= count, `at least ${count}`),
    drained: () => until(service, (waiting) => waiting === 0, "no"),
  };
}

function tokens(service: MemoryBlabber): Record<ContractAccount, string> {
  return {
    first: service.issueToken(ACCOUNTS.first.id),
    second: service.issueToken(ACCOUNTS.second.id),
    third: service.issueToken(ACCOUNTS.third.id),
    administrator: service.issueToken(ACCOUNTS.administrator.id),
    service: service.issueToken(ACCOUNTS.service.id),
  };
}

const never = new AbortController().signal;

export async function openMemoryWorld(profile: WorldProfile): Promise<ContractWorld> {
  const scheduler = new ManualScheduler(TEST_EPOCH_MS);
  const service = contractService(scheduler, profile);
  const secrets = tokens(service);
  return {
    token: (account) => service.sessionClient(secrets[account]),
    browser: () => {
      let cookie = "";
      let signedIn: PersonAccount | undefined;
      return {
        signIn: async (account: PersonAccount): Promise<PersonClient> => {
          signedIn = account;
          cookie = service.signIn(ACCOUNTS[account].id, cookie === "" ? undefined : cookie);
          const identity = await service.personClient(() => cookie, "").whoami(never);
          return service.personClient(() => cookie, identity.actor);
        },
        live: async (): Promise<LiveClient> =>
          directLive((peer) => service.openLive(service.liveCaller({ kind: "cookie", session: cookie, actor: undefined }), peer), () => service.live.idle()),
        changeAccount: async (change: AccountChange): Promise<void> => service.changeAccount(ACCOUNTS[requireSignedIn(signedIn)].id, change),
      };
    },
    clock: { advance: (ms) => scheduler.advance(ms) },
    pulls: observer(service),
    wire: undefined,
    heads: { setHead: (room, head) => service.setHead(room, head) },
    index: profile.scriptedEmbedding === true ? memoryIndex(service) : undefined,
    close: async () => service.close(),
  };
}

/** The service embeds a message when it is posted; it cannot hold one yet. */
function memoryIndex(_service: MemoryBlabber): IndexControl {
  return {
    settled: async () => {},
    hold: () => {
      throw new Error("the in-memory service cannot hold the embedding of a message");
    },
  };
}

function requireSignedIn(account: PersonAccount | undefined): PersonAccount {
  if (account === undefined) throw new Error("the browser has not signed in: no account to change");
  return account;
}

/** A socket of the bridge as a page of its origin opens it, with `credentials` (the cookie, or none). */
async function bridgeSocket(bridge: HttpBridge, service: MemoryBlabber, credentials: Array<[string, string]>): Promise<LiveClient> {
  const quiet = (raw: RawLiveSocket) => (): boolean => {
    const traffic = bridge.traffic(raw.localPort);
    // Once either side has ended the connection, nothing is settled until the client has seen it end.
    const ending = traffic !== undefined && (traffic.ended || raw.endedHere);
    return traffic !== undefined && traffic.sent === raw.received && traffic.received === raw.sent && (!ending || raw.gone) && service.live.idle();
  };
  const answer = await requestLive(bridge.origin, "GET", LIVE_PATH, [["Origin", bridge.origin], ...upgradeHeaders(websocketKey()), ...credentials], quiet);
  if (answer.kind === "refused") throw new Error(`the bridge refused a browser's live socket: ${answer.status} ${answer.body}`);
  return answer.socket.connection;
}

export async function openBridgeWorld(profile: WorldProfile): Promise<ContractWorld> {
  const scheduler = new ManualScheduler(TEST_EPOCH_MS);
  const service = contractService(scheduler, profile);
  const secrets = tokens(service);
  const bridge = await openHttpBridge(service, profile.limits, 0, []);
  const fetcher: typeof fetch = (input, init) => fetch(input, init);
  const origin = bridge.origin;
  const signedIn = async (account: PersonAccount, replacing: string | undefined): Promise<{ session: string; actor: string }> => {
    const session = service.signIn(ACCOUNTS[account].id, replacing);
    const identity = await httpPersonClient({ origin, cookie: () => `${PLAIN_HTTP_COOKIE}=${session}`, actor: "", fetch: fetcher }).whoami(never);
    return { session, actor: identity.actor };
  };
  return {
    token: (account) => httpSessionClient({ origin, token: secrets[account], fetch: fetcher }),
    browser: () => {
      let session: string | undefined;
      let current: PersonAccount | undefined;
      const cookie = (): string => (session === undefined ? "" : `${PLAIN_HTTP_COOKIE}=${session}`);
      return {
        signIn: async (account: PersonAccount): Promise<PersonClient> => {
          current = account;
          const fresh = await signedIn(account, session);
          session = fresh.session;
          return httpPersonClient({ origin, cookie, actor: fresh.actor, fetch: fetcher });
        },
        live: () => bridgeSocket(bridge, service, session === undefined ? [] : [["Cookie", cookie()]]),
        changeAccount: async (change: AccountChange): Promise<void> => service.changeAccount(ACCOUNTS[requireSignedIn(current)].id, change),
      };
    },
    clock: { advance: (ms) => scheduler.advance(ms) },
    pulls: observer(service),
    wire: {
      origin,
      token: (account) => secrets[account],
      session: async (account) => {
        const fresh = await signedIn(account, undefined);
        return { cookie: `${PLAIN_HTTP_COOKIE}=${fresh.session}`, actor: fresh.actor };
      },
    },
    heads: { setHead: (room, head) => service.setHead(room, head) },
    close: async () => {
      service.close();
      await bridge.close();
    },
  };
}
