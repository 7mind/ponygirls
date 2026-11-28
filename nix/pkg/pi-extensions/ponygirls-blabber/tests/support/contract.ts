/**
 * The extension's tests over the shared client contract (`blabber/contract-suite`): its in-memory service, its HTTP
 * bridge and its suite. The suite and the service have a failure class of their own; these adapters carry a failure
 * across unchanged in code, message, status and `Retry-After`, so that each side sees its own class.
 */
import type { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import type { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import type { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import type { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import type { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import type { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import type { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { VersionInfo } from "@ponygirls/blabber-api/blabber/api/VersionInfo.js";
import { BlabberFailure as SuiteFailure, type PersonClient, type SessionClient, type TokenSearchClient } from "../../../../../../blabber/contract-suite/src/client.ts";
import { PRODUCTION_LIMITS } from "../../../../../../blabber/contract-suite/src/limits.ts";
import { type MemoryAccount, MemoryBlabber } from "../../../../../../blabber/contract-suite/src/memory/service.ts";
import { BlabberFailure, type BlabberClient } from "../../src/client.ts";
import type { Scheduler } from "../../src/timing.ts";

function toExtension(error: unknown): unknown {
  return error instanceof SuiteFailure ? new BlabberFailure(error.code, error.detail, error.status, error.retryAfterMs, error.reason) : error;
}

function toSuite(error: unknown): unknown {
  return error instanceof BlabberFailure ? new SuiteFailure(error.code, error.detail, error.status, error.retryAfterMs, error.reason) : error;
}

function carried<A extends unknown[], R>(call: (...args: A) => Promise<R>, translate: (error: unknown) => unknown): (...args: A) => Promise<R> {
  return async (...args) => {
    try {
      return await call(...args);
    } catch (error) {
      throw translate(error);
    }
  };
}

/** A session client of the in-memory service, with its token's search, as the extension's client: the routes the extension calls. */
export function extensionClient(client: SessionClient, search: TokenSearchClient): BlabberClient {
  return {
    versions: carried((signal) => client.versions(signal), toExtension),
    whoami: carried((signal) => client.whoami(signal), toExtension),
    attach: carried((request, signal) => client.attach(request, signal), toExtension),
    detach: carried((request, signal) => client.detach(request, signal), toExtension),
    post: carried((request, signal) => client.post(request, signal), toExtension),
    pull: carried((request, signal) => client.pull(request, signal), toExtension),
    history: carried((request, signal) => client.history(request, signal), toExtension),
    roster: carried((request, signal) => client.roster(request, signal), toExtension),
    search: carried((request, signal) => search.search(request, signal), toExtension),
    capabilities: carried((signal) => search.capabilities(signal), toExtension),
  };
}

/**
 * The extension's client as the suite's session client. `rooms` is a route the extension does not call and its client
 * does not have; `others` serves it with the same credential.
 */
export function suiteSessionClient(client: BlabberClient, others: Pick<SessionClient, "rooms">): SessionClient {
  return {
    versions: carried((signal) => client.versions(signal), toSuite),
    whoami: carried((signal) => client.whoami(signal), toSuite),
    rooms: (signal) => others.rooms(signal),
    attach: carried((request, signal) => client.attach(request, signal), toSuite),
    detach: carried((request, signal) => client.detach(request, signal), toSuite),
    post: carried((request, signal) => client.post(request, signal), toSuite),
    pull: carried((request, signal) => client.pull(request, signal), toSuite),
    history: carried((request, signal) => client.history(request, signal), toSuite),
    roster: carried((request, signal) => client.roster(request, signal), toSuite),
  };
}

/** The display name of each account of a test service: the account id with a capital. */
function displayName(id: string): string {
  return `${id.charAt(0).toUpperCase()}${id.slice(1)}`;
}

/** The in-memory service of the contract suite with the given person accounts, and their credentials. */
export class ContractService {
  readonly service: MemoryBlabber;
  private readonly tokens = new Map<string, string>();

  /** `modes`, `directModes`: the search modes the service serves for room and for direct messages. */
  constructor(scheduler: Scheduler, accounts: readonly string[], modes: readonly SearchMode[], directModes: readonly SearchMode[]) {
    const configured: MemoryAccount[] = accounts.map((id) => ({ id, type: "human", displayName: displayName(id), admin: false }));
    this.service = new MemoryBlabber(scheduler, {
      accounts: configured, othersDirect: "refused", modes, directModes, limits: PRODUCTION_LIMITS,
    });
    for (const id of accounts) this.tokens.set(id, this.service.issueToken(id));
  }

  /** A configured bearer token of the account. */
  token(account: string): string {
    const token = this.tokens.get(account);
    if (token === undefined) throw new Error(`no account ${account} in the test service`);
    return token;
  }

  /** The extension's client for a bearer token of the account. */
  client(account: string): BlabberClient {
    const token = this.token(account);
    const credential = { kind: "bearer", token } as const;
    // The suite's session client predates search; a token's search goes to the service directly (Q208).
    const search: TokenSearchClient = {
      search: (request: SearchRequest, signal: AbortSignal) => this.service.invoke("search", credential, () => request, signal),
      capabilities: (signal: AbortSignal) => this.service.invoke("capabilities", credential, () => undefined, signal),
    };
    return extensionClient(this.service.sessionClient(token), search);
  }

  /** A tab of the account's person in a browser of its own: signed in, with the actor it read from whoami. */
  async person(account: string): Promise<PersonClient> {
    const cookie = this.service.signIn(account, undefined);
    const identity = await this.service.personClient(() => cookie, "").whoami(new AbortController().signal);
    return this.service.personClient(() => cookie, identity.actor);
  }
}

export type Operation = "versions" | "whoami" | "attach" | "detach" | "post" | "pull" | "history" | "roster" | "search" | "capabilities";

export interface LoggedCall {
  operation: Operation;
  /** The account of the token the request was made with. */
  owner: string;
  request: unknown;
}

/**
 * The contract service as the extension's own tests drive it: every request of a client made here is logged with the
 * account of its token, a failure can be injected before it reaches the service, and the versions the service lists
 * can be replaced.
 */
export class ScriptedService {
  readonly contract: ContractService;
  /** Every request of the clients made here, in order. */
  readonly log: LoggedCall[] = [];
  /** Consulted before every request; a returned failure is thrown instead of sending it. */
  fault: (operation: Operation, owner: string) => BlabberFailure | null = () => null;
  /** The versions `GET /api/versions` lists; null: what the service lists. */
  supported: string[] | null = null;

  /** `modes`: the search modes the service serves, for room and direct messages alike. */
  constructor(scheduler: Scheduler, accounts: readonly string[], modes: readonly SearchMode[]) {
    this.contract = new ContractService(scheduler, accounts, modes, modes);
    // The extension's cases assert which timers the extension arms on the clock they share with the service; retention
    // and the absence sweep are not their subject, so the sweep timer is stopped. Long polls keep their timers.
    this.contract.service.close();
  }

  /** Long polls that wait at the service now. */
  waiting(): number {
    return this.contract.service.waiting();
  }

  person(account: string): Promise<PersonClient> {
    return this.contract.person(account);
  }

  client(owner: string): BlabberClient {
    const client = this.contract.client(owner);
    const enter = <Q, R>(operation: Operation, work: (request: Q, signal: AbortSignal) => Promise<R>) => async (request: Q, signal: AbortSignal): Promise<R> => {
      this.log.push({ operation, owner, request });
      const injected = this.fault(operation, owner);
      if (injected !== null) throw injected;
      return work(request, signal);
    };
    return {
      versions: (signal) => enter("versions", async (_request: undefined, inner: AbortSignal) => {
        const info = await client.versions(inner);
        return this.supported === null ? info : new VersionInfo(info.current, info.minimum, [...this.supported]);
      })(undefined, signal),
      whoami: (signal) => enter("whoami", (_request: undefined, inner: AbortSignal) => client.whoami(inner))(undefined, signal),
      attach: enter("attach", (request: AttachRequest, signal) => client.attach(request, signal)),
      detach: enter("detach", (request: DetachRequest, signal) => client.detach(request, signal)),
      post: enter("post", (request: PostRequest, signal) => client.post(request, signal)),
      pull: enter("pull", (request: PullRequest, signal) => client.pull(request, signal)),
      history: enter("history", (request: HistoryRequest, signal) => client.history(request, signal)),
      roster: enter("roster", (request: RosterRequest, signal) => client.roster(request, signal)),
      search: enter("search", (request: SearchRequest, signal) => client.search(request, signal)),
      capabilities: (signal) => enter("capabilities", (_request: undefined, inner: AbortSignal) => client.capabilities(inner))(undefined, signal),
    };
  }
}
