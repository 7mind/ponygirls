/**
 * The extension's tests over the shared client contract (`blabber/contract-suite`): its in-memory service, its HTTP
 * bridge and its suite. The suite and the service have a failure class of their own; these adapters carry a failure
 * across unchanged in code, message, status and `Retry-After`, so that each side sees its own class.
 */
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { BlabberFailure as SuiteFailure, type PersonClient, type SessionClient } from "../../../../../../blabber/contract-suite/src/client.ts";
import { PRODUCTION_LIMITS } from "../../../../../../blabber/contract-suite/src/limits.ts";
import { type MemoryAccount, MemoryBlabber } from "../../../../../../blabber/contract-suite/src/memory/service.ts";
import { BlabberFailure, type BlabberClient } from "../../src/client.ts";
import type { Scheduler } from "../../src/timing.ts";

function toExtension(error: unknown): unknown {
  return error instanceof SuiteFailure ? new BlabberFailure(error.code, error.detail, error.status, error.retryAfterMs) : error;
}

function toSuite(error: unknown): unknown {
  return error instanceof BlabberFailure ? new SuiteFailure(error.code, error.detail, error.status, error.retryAfterMs) : error;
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

/** A session client of the in-memory service as the extension's client: the routes the extension calls. */
export function extensionClient(client: SessionClient): BlabberClient {
  return {
    versions: carried((signal) => client.versions(signal), toExtension),
    attach: carried((request, signal) => client.attach(request, signal), toExtension),
    detach: carried((request, signal) => client.detach(request, signal), toExtension),
    post: carried((request, signal) => client.post(request, signal), toExtension),
    pull: carried((request, signal) => client.pull(request, signal), toExtension),
    history: carried((request, signal) => client.history(request, signal), toExtension),
    roster: carried((request, signal) => client.roster(request, signal), toExtension),
  };
}

/**
 * The extension's client as the suite's session client. `whoami` and `rooms` are routes the extension does not call
 * and its client does not have; `others` serves them with the same credential.
 */
export function suiteSessionClient(client: BlabberClient, others: Pick<SessionClient, "whoami" | "rooms">): SessionClient {
  return {
    versions: carried((signal) => client.versions(signal), toSuite),
    whoami: (signal) => others.whoami(signal),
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

  constructor(scheduler: Scheduler, accounts: readonly string[]) {
    const configured: MemoryAccount[] = accounts.map((id) => ({ id, type: "human", displayName: displayName(id), admin: false }));
    this.service = new MemoryBlabber(scheduler, {
      accounts: configured, othersDirect: "refused", modes: [SearchMode.Lexical], directModes: [SearchMode.Lexical], limits: PRODUCTION_LIMITS,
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
    return extensionClient(this.service.sessionClient(this.token(account)));
  }

  /** A tab of the account's person in a browser of its own: signed in, with the actor it read from whoami. */
  async person(account: string): Promise<PersonClient> {
    const cookie = this.service.signIn(account, undefined);
    const identity = await this.service.personClient(() => cookie, "").whoami(new AbortController().signal);
    return this.service.personClient(() => cookie, identity.actor);
  }
}
