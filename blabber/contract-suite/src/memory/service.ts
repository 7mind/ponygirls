/**
 * A hand-written in-memory Blabber service for contract 0.2.0: a second implementation of the rules of
 * `blabber/models/current.baboon`, of sections 5 and 7 of the design, of the pilot's behaviour (`blabber/README.md`)
 * where 0.2.0 keeps it, and of the contract rulings of sets 1 to 4. The contract suite (`suite/`) keeps it and the server
 * equivalent.
 *
 * Every operation enters through `invoke`: the credential is checked first, then the request, which is copied
 * through its codec; the result is copied through its codec too, so nothing a client receives shares state with the
 * service. Time and timers come from the injected scheduler: presence, the post limits, long polls, retention, the
 * absence sweep and the live socket's heartbeat. The live socket is `memory/live.ts`; every commit that changes a room
 * (a message, the roster, a person's presence report, the topic, an archive, the sweep) is announced to it. A person is
 * seen only by its live sockets' reports (ruling R31): `Online` while one of them names the room, `Away` at once when the
 * last of them ends. There is no index: Lexical search matches words by substring and ranks newest first, which the
 * suite does not assert (the server matches stemmed words and ranks by its index). Semantic and Hybrid search count as
 * the shared retrieval library does, over the scripted vectors of `embedding/scripted.ts`: Semantic the nearest embedded
 * messages the caller may see in scope, up to the window of a leg; Hybrid the distinct union of that window with the
 * lexical leg (the substring matches among the embedded messages, up to a window); `pending` the messages in scope not
 * embedded. A Chat message is embedded when it is posted, unless a hold (`holdEmbedding`) keeps it until released. The
 * ranking within the window follows the library's scores (1 minus the distance; reciprocal ranks for Hybrid), not its
 * exact order of ties.
 */
import { createHash, randomBytes, randomUUID } from "node:crypto";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Ack } from "@ponygirls/blabber-api/blabber/api/Ack.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import type { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import type { ArchiveRequest } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import { ArchiveResult } from "@ponygirls/blabber-api/blabber/api/ArchiveResult.js";
import type { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { AttachResult } from "@ponygirls/blabber-api/blabber/api/AttachResult.js";
import type { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import type { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { HistoryResult } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import { Limits } from "@ponygirls/blabber-api/blabber/api/Limits.js";
import type { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { JoinResult } from "@ponygirls/blabber-api/blabber/api/JoinResult.js";
import type { LeaveRequest } from "@ponygirls/blabber-api/blabber/api/LeaveRequest.js";
import type { MarkReadRequest } from "@ponygirls/blabber-api/blabber/api/MarkReadRequest.js";
import { MarkReadResult } from "@ponygirls/blabber-api/blabber/api/MarkReadResult.js";
import { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { MessageKind } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import { Outlook } from "@ponygirls/blabber-api/blabber/api/Outlook.js";
import { Participant } from "@ponygirls/blabber-api/blabber/api/Participant.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import type { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { PostResult } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import type { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { PullResult } from "@ponygirls/blabber-api/blabber/api/PullResult.js";
import { RecipientOutlook } from "@ponygirls/blabber-api/blabber/api/RecipientOutlook.js";
import { RoomEntry } from "@ponygirls/blabber-api/blabber/api/RoomEntry.js";
import { RoomInfo } from "@ponygirls/blabber-api/blabber/api/RoomInfo.js";
import { RoomsResult } from "@ponygirls/blabber-api/blabber/api/RoomsResult.js";
import type { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { RosterResult } from "@ponygirls/blabber-api/blabber/api/RosterResult.js";
import type { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { SearchCapabilities } from "@ponygirls/blabber-api/blabber/api/SearchCapabilities.js";
import { SearchHit } from "@ponygirls/blabber-api/blabber/api/SearchHit.js";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import type { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import { SearchResult } from "@ponygirls/blabber-api/blabber/api/SearchResult.js";
import { SystemEvent } from "@ponygirls/blabber-api/blabber/api/SystemEvent.js";
import { VersionInfo } from "@ponygirls/blabber-api/blabber/api/VersionInfo.js";
import { BlabberFailure, CLIENT_CODE, FAILURE_CODE, FAILURE_REASON, type FailureReason, type OthersDirectPolicy, type PersonClient, PROTOCOL_VERSION, type SessionClient } from "../client.ts";
import { decodeUeba } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { detached, encodeRequest, type Operation, OPERATIONS, type RequestOf, type ResultOf } from "../operations.ts";
import type { ServiceLimits } from "../limits.ts";
import type { Scheduler } from "./clock.ts";
import { cosineDistance, scriptedVector } from "../embedding/scripted.ts";
import { type LiveCaller, type LiveEndpoint, type LivePeer, MemoryLive } from "./live.ts";

/** The fixed text of a mode that cannot be served without an embedding endpoint (design, section 8.5). */
export const SEMANTIC_NOT_CONFIGURED = "semantic retrieval is not configured; lexical-only capability";
/** The text of a reply to a direct message that would reach another account (ruling R14). */
export const REPLY_TO_DIRECT = "a reply to a direct message can only be addressed to its participants";
/** The text of a refusal by an archived room (design, section 5.5). */
export const ROOM_ARCHIVED = "room is archived";

const ROOM_ID = /^[a-z0-9][a-z0-9._-]{0,62}$/;
const USER_ID = /^[a-z0-9][a-z0-9._-]{0,31}$/;
const NICK = /^[a-z0-9][a-z0-9._-]{0,31}$/;
const SESSION_KEY = /^[a-z]{1,16}:[A-Za-z0-9._-]{1,128}$/;
const REQUEST_ID = /^[\x20-\x7E]{1,128}$/;
const ACTOR = /^[0-9a-f]{64}$/;
const AGENT_HARNESS = /^[a-z0-9-]{1,16}$/;
const AGENT_SESSION_ID = /^[A-Za-z0-9._-]{1,128}$/;
/** The patterns of the self-reported identification; these four may be empty. */
const AGENT_OPTIONAL: ReadonlyArray<["username" | "hostname" | "model" | "effort", RegExp]> = [
  ["username", /^[A-Za-z0-9._@-]{0,64}$/], ["hostname", /^[A-Za-z0-9.-]{0,253}$/], ["model", /^[A-Za-z0-9._:/@+-]{0,200}$/], ["effort", /^[a-z0-9-]{0,16}$/],
];
const CONTROL = /\p{Cc}/u;
const HUMAN_NICK = "human";
const I32_MAX = 2 ** 31 - 1;
const RATE_WINDOW_MS = 60_000;
const MS_PER_SECOND = 1_000;
const MS_PER_DAY = 86_400_000;
/** How many active handles the refusal of an unknown recipient lists (`ChatService.RosterHint`). */
const ROSTER_HINT = 16;
const UNREAD_CAP = 1_000;
const SEARCH_LIMIT = 50;
const QUERY_UNITS = 2_048;
const SEARCH_ROOMS = 512;
/** The shared library's count scopes and the ranking window of each mode that ranks by meaning. */
const EXACT_MATCHES = "ExactMatches";
const CANDIDATE_WINDOW = "CandidateWindow";
/** The ranking window of one leg (the library's `CandidatePolicy.candidatesPerLeg`). */
const CANDIDATES_PER_LEG = 1_000;
const RANKING_LIMIT: Readonly<Record<SearchMode, number | undefined>> = { Lexical: undefined, Semantic: CANDIDATES_PER_LEG, Hybrid: 2 * CANDIDATES_PER_LEG };
/** The library's reciprocal rank fusion constant of Hybrid (`CandidatePolicy.reciprocalRankConstant`). */
const RECIPROCAL_RANK_CONSTANT = 60;
const TOKEN_BYTES = 32;
/** A person's sight is written at most once per this fraction of the presence window while a report stands (the
 * server's `ChatService.PresenceRefreshDivisor`). */
const PRESENCE_REFRESH_DIVISOR = 3;

export interface MemoryAccount {
  id: string;
  /** `human`: a person, who can sign in in a browser. `agent`: a service account with bearer tokens only. */
  type: "human" | "agent";
  displayName: string;
  /** An administrator of this service; the authority exists on a browser session only. */
  admin: boolean;
}

export interface MemoryConfig {
  accounts: readonly MemoryAccount[];
  othersDirect: OthersDirectPolicy;
  /** `modes` and `directModes` of `capabilities`. */
  modes: readonly SearchMode[];
  directModes: readonly SearchMode[];
  limits: ServiceLimits;
}

/** A change of an account that the accounts unit will make: its role, or its being disabled. */
export type AccountChange = "promote" | "demote" | "disable";

/** What a request presents. `both`: a bearer token and a session cookie together. */
export type Credential =
  | { kind: "none" }
  | { kind: "both" }
  | { kind: "bearer"; token: string }
  | { kind: "cookie"; session: string; actor: string | undefined };

export interface LoggedCall {
  operation: Operation;
  /** The account of the request; empty for `versions` and `health`. */
  account: string;
  request: unknown;
}

interface Caller {
  account: MemoryAccount;
  browser: boolean;
  credentialId: string;
}

interface Member {
  id: number;
  kind: ParticipantKind;
  owner: string;
  nick: string;
  /** Agents only. */
  sessionKey: string | undefined;
  agent: AgentInfo | undefined;
  about: string;
  accept: Accept;
  active: boolean;
  activity: Activity;
  /** Epoch milliseconds. An agent is seen at its attach and each pull; a person only by its live sockets' reports. */
  lastSeenAt: number | undefined;
  /** A person's latest written report while one stands (ruling R31); undefined once the last report ended. Agents: undefined. */
  reportedAt: number | undefined;
  /** The time of the participant's latest attach or join, one while it was active included: with `lastSeenAt` the
   * absence sweep's reference (ruling R22). */
  activeSince: number;
  leftAt: number | undefined;
  /** The acknowledged sequence of an agent; the read mark of a person. */
  mark: number;
}

interface Stored {
  message: Message;
  at: number;
  /** The participant that posted the message or caused the event. */
  causedBy: Member | undefined;
  /** The account that posted the message or caused the event (`Message.actor`). */
  owner: string;
  recipients: Member[];
  requestId: string | undefined;
  outcome: PostResult | undefined;
  /** A Chat message embedded for semantic search; false until then, and always for any other kind. */
  embedded: boolean;
}

/** A hold of `holdEmbedding`: its marker, and what tells that a message it holds was posted. */
interface EmbeddingHold {
  marker: string;
  arrive(): void;
}

/** A candidate of a search by meaning: the message and its distance to the query. */
interface Candidate {
  stored: Stored;
  distance: number;
}

interface Counted {
  at: number;
  body: string;
}

interface Waiter {
  member: Member;
  after: number;
  limit: number;
  settle(result: PullResult): void;
  fail(error: BlabberFailure): void;
  timer: unknown;
}

interface Room {
  id: string;
  topic: string;
  retentionDays: number;
  createdBy: string;
  createdAt: string;
  lastSeq: number;
  archivedAt: string | undefined;
  archivedBy: string | undefined;
  members: Member[];
  messages: Stored[];
  waiters: Set<Waiter>;
}

type Handler<K extends Operation> = (caller: Caller, request: RequestOf<K>, signal: AbortSignal) => ResultOf<K> | Promise<ResultOf<K>>;

/** Routes a bearer token may not use, and routes a browser session may not use (ruling R9). */
/** `search` and `capabilities` admit both kinds (owner decision Q208). */
const COOKIE_ONLY: ReadonlySet<Operation> = new Set(["join", "leave", "say", "readMark", "archive"]);
const BEARER_ONLY: ReadonlySet<Operation> = new Set(["attach", "post", "pull"]);
const PUBLIC: ReadonlySet<Operation> = new Set(["versions", "health"]);

/** The wait an outage's or an unserved mode's `unavailable` names (R51: every 503 carries Retry-After), as the server's. */
export const UNAVAILABLE_RETRY_AFTER_MS = 5_000;

function failure(code: string, message: string): BlabberFailure {
  return new BlabberFailure(code, message, null, code === FAILURE_CODE.unavailable ? UNAVAILABLE_RETRY_AFTER_MS : null, null);
}

/** A refusal that a client must tell apart (ruling R27). */
function because(code: string, reason: FailureReason, message: string): BlabberFailure {
  return new BlabberFailure(code, message, null, null, reason);
}

function check(condition: boolean, message: string): void {
  if (!condition) throw failure(FAILURE_CODE.invalid, message);
}

function plainText(text: string, maxChars: number): boolean {
  return [...text].length <= maxChars && !CONTROL.test(text);
}

function integerIn(value: number, minimum: number, maximum: number): boolean {
  return Number.isInteger(value) && value >= minimum && value <= maximum;
}

function handleOf(member: Member): string {
  return `${member.owner}/${member.nick}`;
}

function byCodePoint(a: string, b: string): number {
  return a < b ? -1 : a > b ? 1 : 0;
}

/**
 * The order of the server's search sources (`SearchSource.id`): ascending room id (its characters in byte order, a
 * shorter id before a longer one it starts), then ascending sequence.
 */
function bySource(a: Stored, b: Stored): number {
  return byCodePoint(a.message.room, b.message.room) || a.message.seq - b.message.seq;
}

function validHandle(text: string): boolean {
  const parts = text.split("/");
  return parts.length === 2 && USER_ID.test(parts[0]!) && NICK.test(parts[1]!);
}

/** The public actor value of an account (`shared/service-auth`, `AccountJson.actor`). */
export function actorOf(accountId: string): string {
  return createHash("sha256").update(`account-actor-v1:${accountId}`, "utf8").digest("hex");
}

export class MemoryBlabber {
  private readonly scheduler: Scheduler;
  private readonly config: MemoryConfig;
  private readonly limits: ServiceLimits;
  private readonly accounts: Map<string, MemoryAccount>;
  /** Accounts that are disabled: none of their credentials authenticates. */
  private readonly disabled = new Set<string>();
  private readonly rooms = new Map<string, Room>();
  private readonly tokens = new Map<string, { account: MemoryAccount; id: string }>();
  private readonly sessions = new Map<string, { account: MemoryAccount; id: string }>();
  private readonly counted = new Map<Member, Counted[]>();
  private readonly handlers: { readonly [K in Operation]: Handler<K> };
  private nextMember = 1;
  private sweepTimer: unknown;
  /** The holds of `holdEmbedding`. */
  private readonly embeddingHolds: EmbeddingHold[] = [];
  /** Consulted before every operation; a returned failure is thrown instead of running it. */
  fault: (operation: Operation, account: string) => BlabberFailure | null = () => null;
  /** Every operation that reached the service, in order. */
  readonly log: LoggedCall[] = [];
  /** The live sockets. */
  readonly live: MemoryLive;

  constructor(scheduler: Scheduler, config: MemoryConfig) {
    this.scheduler = scheduler;
    this.config = config;
    this.limits = config.limits;
    // Copies: a change of an account (`changeAccount`) stays within this service.
    this.accounts = new Map(config.accounts.map((account) => [account.id, { ...account }]));
    this.handlers = {
      versions: () => this.versionInfo(),
      health: () => new Ack(true),
      whoami: (caller) => this.whoami(caller),
      rooms: (caller) => this.roomList(caller),
      capabilities: () => new SearchCapabilities([...this.config.modes], [...this.config.directModes]),
      attach: (caller, request) => this.attach(caller, request),
      detach: (caller, request) => this.detach(caller, request),
      post: (caller, request) => this.post(caller, request),
      pull: (caller, request, signal) => this.pull(caller, request, signal),
      join: (caller, request) => this.join(caller, request),
      leave: (caller, request) => this.leave(caller, request),
      say: (caller, request) => this.say(caller, request),
      readMark: (caller, request) => this.readMark(caller, request),
      history: (caller, request) => this.history(caller, request),
      roster: (caller, request) => this.roster(caller, request),
      archive: (caller, request) => this.archive(caller, request),
      search: (caller, request) => this.search(caller, request),
    };
    this.live = new MemoryLive(scheduler, config.limits.live, {
      standing: (caller) => this.standing(caller),
      readable: (account, administrator) => this.readableRooms(account, administrator),
      members: (room) => this.memberAccounts(room),
      shows: (account, room) => this.shows(account, room),
      withdrawn: (account, room) => this.withdrawn(account, room),
    });
    this.armSweep();
  }

  /** Stops the sweep timer and ends every live socket, and its report with it. Waiting pulls stay as they are. */
  close(): void {
    this.scheduler.clearTimeout(this.sweepTimer);
    this.live.shutdown();
  }

  /** A configured bearer token of the account; returns its secret. */
  issueToken(accountId: string): string {
    const account = this.account(accountId);
    const secret = randomBytes(TOKEN_BYTES).toString("base64url");
    this.tokens.set(secret, { account, id: `token-${this.tokens.size + 1}` });
    return secret;
  }

  /**
   * A password login in a browser: ends the session the browser held (`replacing`) and returns the new one's secret.
   * Only a person's account (type `human`) has a login.
   */
  signIn(accountId: string, replacing: string | undefined): string {
    const account = this.account(accountId);
    if (account.type !== "human") throw new Error(`account ${accountId} is of type ${account.type} and has no login`);
    if (replacing !== undefined) this.signOut(replacing);
    const secret = randomBytes(TOKEN_BYTES).toString("base64url");
    this.sessions.set(secret, { account, id: `session-${randomUUID()}` });
    return secret;
  }

  /** A logout: the session ends, and its live sockets close with 4401 now. An unknown session changes nothing. */
  signOut(session: string): void {
    const ended = this.sessions.get(session);
    if (ended === undefined) return;
    this.sessions.delete(session);
    this.live.endSession(ended.id);
  }

  /**
   * The caller of a live socket's upgrade, after the version header and before the origin (`blabber/README.md`, "The
   * live socket"): a bearer token is refused with `forbidden` and not upgraded; a missing or unknown credential is null,
   * upgraded and closed with 4401. A browser session needs no actor header.
   */
  liveCaller(credential: Credential): LiveCaller | null {
    switch (credential.kind) {
      case "none":
      case "both":
        return null;
      case "bearer": {
        const found = this.tokens.get(credential.token);
        if (found !== undefined && !this.disabled.has(found.account.id)) throw failure(FAILURE_CODE.forbidden, "this operation needs a browser session");
        return null;
      }
      case "cookie": {
        const found = this.sessions.get(credential.session);
        return found === undefined || this.disabled.has(found.account.id) ? null : { account: found.account.id, credentialId: found.id, administrator: found.account.admin };
      }
    }
  }

  /** A socket switched protocols for `caller` (`liveCaller`), written to through `peer`. */
  openLive(caller: LiveCaller | null, peer: LivePeer): LiveEndpoint {
    return this.live.open(caller, peer);
  }

  private memberAccounts(roomId: string): Set<string> {
    const room = this.rooms.get(roomId);
    if (room === undefined) throw new Error(`a commit in ${roomId}, which does not exist`);
    return new Set(room.members.map((member) => member.owner));
  }

  /**
   * Test fixture, as the accounts unit will change an account: promoted to or demoted from administrator, or disabled
   * (none of its credentials authenticates any more). Its live sockets are told at once (`MemoryLive.accountChanged`).
   */
  changeAccount(accountId: string, change: AccountChange): void {
    const account = this.account(accountId);
    switch (change) {
      case "promote": account.admin = true; break;
      case "demote": account.admin = false; break;
      case "disable": this.disabled.add(accountId); break;
    }
    this.live.accountChanged(accountId);
  }

  private standing(caller: LiveCaller): { administrator: boolean } | null {
    const session = [...this.sessions.values()].find((candidate) => candidate.id === caller.credentialId);
    return session === undefined || this.disabled.has(session.account.id) ? null : { administrator: session.account.admin };
  }

  private readableRooms(account: string, administrator: boolean): Map<string, number> {
    return new Map([...this.rooms.values()].filter((room) => administrator || this.isMember(room, account)).map((room) => [room.id, room.lastSeq]));
  }

  /**
   * A visible tab of the account's person shows the room: the report stands and the person is seen now. Written at most
   * once per `PRESENCE_REFRESH_DIVISOR`-th of the presence window while a report stands, at once after a withdrawal; a
   * report for a room without an active person of the account changes nothing.
   */
  private shows(account: string, roomId: string): void {
    const room = this.rooms.get(roomId);
    const person = room === undefined ? undefined : this.person(room, account);
    if (room === undefined || person === undefined || !person.active) return;
    const now = this.scheduler.now();
    if (person.reportedAt !== undefined && person.reportedAt > now - Math.floor(this.limits.presenceWindowMs / PRESENCE_REFRESH_DIVISOR)) return;
    person.reportedAt = now;
    person.lastSeenAt = now;
    this.live.committed(room.id);
  }

  /** The account's last report of the room ended: the person is Away there at once; its last sight is kept. */
  private withdrawn(account: string, roomId: string): void {
    const room = this.rooms.get(roomId);
    const person = room === undefined ? undefined : this.person(room, account);
    if (room === undefined || person === undefined || person.reportedAt === undefined) return;
    person.reportedAt = undefined;
    this.live.committed(room.id);
  }

  /** Long polls that are waiting now. */
  waiting(): number {
    let count = 0;
    for (const room of this.rooms.values()) count += room.waiters.size;
    return count;
  }

  /**
   * Test fixture: every Chat message posted from now on whose body contains `marker` stays unembedded (counted by
   * `pending`, not found by meaning) until the hold is released and no other hold matches it. `arrived` resolves once
   * such a message is posted (and so held).
   */
  holdEmbedding(marker: string): { arrived(): Promise<void>; release(): void } {
    let arrive = (): void => {};
    const arrival = new Promise<void>((resolve) => { arrive = resolve; });
    const hold: EmbeddingHold = { marker, arrive };
    this.embeddingHolds.push(hold);
    let released = false;
    return {
      arrived: () => arrival,
      release: () => {
        if (released) return;
        released = true;
        this.embeddingHolds.splice(this.embeddingHolds.indexOf(hold), 1);
        for (const room of this.rooms.values()) {
          for (const stored of room.messages) {
            const body = stored.message.body;
            if (stored.message.kind === MessageKind.Chat && !stored.embedded && !this.embeddingHolds.some((held) => body.includes(held.marker))) stored.embedded = true;
          }
        }
      },
    };
  }

  /** Test fixture: sets the head of an existing room, as if that many messages had been posted. */
  setHead(roomId: string, head: number): void {
    const room = this.rooms.get(roomId);
    if (room === undefined || !integerIn(head, room.lastSeq, I32_MAX)) throw new Error(`cannot set the head of ${roomId} to ${head}`);
    room.lastSeq = head;
  }

  /**
   * One operation. The credential is checked first; then `supply` gives the request, which may refuse with
   * `invalid`; then the rules run. Request and result are copied through their codecs.
   */
  async invoke<K extends Operation>(operation: K, credential: Credential, supply: () => RequestOf<K>, signal: AbortSignal): Promise<ResultOf<K>> {
    if (signal.aborted) throw failure(CLIENT_CODE.aborted, "the request was cancelled");
    const route = OPERATIONS[operation];
    const caller = this.authenticate(operation, credential);
    const request = route.request === null ? supply() : decodeUeba(route.request, encodeRequest(route.request, supply()));
    const account = caller === null ? "" : caller.account.id;
    this.log.push({ operation, account, request });
    const injected = this.fault(operation, account);
    if (injected !== null) throw injected;
    const handler: Handler<K> = this.handlers[operation];
    const result = await handler(caller ?? this.anonymous(), request, signal);
    return detached(route.result, result);
  }

  sessionClient(token: string): SessionClient {
    const credential: Credential = { kind: "bearer", token };
    const call = <K extends Operation>(operation: K) => (request: RequestOf<K>, signal: AbortSignal) =>
      this.invoke(operation, credential, () => request, signal);
    return {
      versions: (signal) => call("versions")(undefined, signal),
      whoami: (signal) => call("whoami")(undefined, signal),
      rooms: (signal) => call("rooms")(undefined, signal),
      attach: call("attach"),
      detach: call("detach"),
      post: call("post"),
      pull: call("pull"),
      history: call("history"),
      roster: call("roster"),
    };
  }

  /** The routes of a browser session. `cookie` is the session the browser holds at each request; `actor` the tab's. */
  personClient(cookie: () => string, actor: string): PersonClient {
    const call = <K extends Operation>(operation: K) => (request: RequestOf<K>, signal: AbortSignal) =>
      this.invoke(operation, { kind: "cookie", session: cookie(), actor }, () => request, signal);
    return {
      versions: (signal) => call("versions")(undefined, signal),
      whoami: (signal) => call("whoami")(undefined, signal),
      rooms: (signal) => call("rooms")(undefined, signal),
      join: call("join"),
      leave: call("leave"),
      say: call("say"),
      readMark: call("readMark"),
      history: call("history"),
      roster: call("roster"),
      detach: call("detach"),
      archive: call("archive"),
      search: call("search"),
      capabilities: (signal) => call("capabilities")(undefined, signal),
    };
  }

  private anonymous(): Caller {
    return { account: { id: "", type: "human", displayName: "", admin: false }, browser: false, credentialId: "" };
  }

  private authenticate(operation: Operation, credential: Credential): Caller | null {
    if (PUBLIC.has(operation)) return null;
    switch (credential.kind) {
      case "none":
        throw failure(FAILURE_CODE.unauthorized, "unauthorized");
      case "both":
        throw failure(FAILURE_CODE.unauthorized, "a bearer token and a session cookie together");
      case "bearer": {
        const found = this.tokens.get(credential.token);
        if (found === undefined || this.disabled.has(found.account.id)) throw failure(FAILURE_CODE.unauthorized, "unauthorized");
        if (COOKIE_ONLY.has(operation)) throw failure(FAILURE_CODE.forbidden, "this route needs a browser session");
        return { account: found.account, browser: false, credentialId: found.id };
      }
      case "cookie": {
        const found = this.sessions.get(credential.session);
        if (found === undefined || this.disabled.has(found.account.id)) throw failure(FAILURE_CODE.unauthorized, "unauthorized");
        // The kind of credential the route serves, then the actor (the shared module's order of admission).
        if (BEARER_ONLY.has(operation)) throw failure(FAILURE_CODE.forbidden, "this route needs a bearer token");
        if (operation !== "whoami") {
          if (credential.actor === undefined || !ACTOR.test(credential.actor)) throw failure(FAILURE_CODE.invalid, "X-Account-Actor is missing or malformed");
          if (credential.actor !== actorOf(found.account.id)) throw because(FAILURE_CODE.conflict, FAILURE_REASON.actorMismatch, "the actor is not the signed-in account");
        }
        return { account: found.account, browser: true, credentialId: found.id };
      }
    }
  }

  private versionInfo(): VersionInfo {
    return new VersionInfo(PROTOCOL_VERSION, PROTOCOL_VERSION, [PROTOCOL_VERSION]);
  }

  private account(id: string): MemoryAccount {
    const account = this.accounts.get(id);
    if (account === undefined) throw new Error(`no account ${id} is configured`);
    return account;
  }

  private isAdministrator(caller: Caller): boolean {
    return caller.browser && caller.account.admin;
  }

  private iso(at: number): string {
    return new Date(at).toISOString();
  }

  /** An agent: seen within the presence window. A person: while a report of its live sockets stands (ruling R31); a
   * report never withdrawn would hold for the window after its last written sight. */
  private presence(member: Member): Presence {
    if (!member.active) return Presence.Left;
    const seen = member.kind === ParticipantKind.Human ? member.reportedAt : member.lastSeenAt;
    return seen !== undefined && this.scheduler.now() - seen <= this.limits.presenceWindowMs ? Presence.Online : Presence.Away;
  }

  private info(room: Room): RoomInfo {
    return new RoomInfo(room.id, room.topic, room.retentionDays, room.lastSeq, room.createdBy, room.createdAt, room.archivedAt, room.archivedBy);
  }

  private view(member: Member): Participant {
    const agent = member.kind === ParticipantKind.Agent;
    const displayName = agent ? "" : this.account(member.owner).displayName;
    const lastSeenAt = member.lastSeenAt === undefined ? undefined : this.iso(member.lastSeenAt);
    return new Participant(handleOf(member), member.owner, member.nick, member.kind, displayName, member.agent, member.about,
      this.presence(member), member.activity, member.accept, lastSeenAt, agent ? member.mark : undefined);
  }

  /** Active participants first, then by handle; participants that left by the same order (as the pilot). */
  private roster_(room: Room): Participant[] {
    return [...room.members]
      .sort((a, b) => Number(!a.active) - Number(!b.active) || byCodePoint(a.owner, b.owner) || byCodePoint(a.nick, b.nick) || a.id - b.id)
      .map((member) => this.view(member));
  }

  private isMember(room: Room, account: string): boolean {
    return room.members.some((member) => member.owner === account);
  }

  /** The room, when the caller may read it; otherwise `not-found`, as if it did not exist (ruling R8). */
  private readable(caller: Caller, id: string): Room {
    const room = this.rooms.get(id);
    if (room === undefined || !(this.isMember(room, caller.account.id) || this.isAdministrator(caller))) throw failure(FAILURE_CODE.notFound, "no such room");
    return room;
  }

  private person(room: Room, account: string): Member | undefined {
    return room.members.find((member) => member.kind === ParticipantKind.Human && member.owner === account);
  }

  /** Section 5.6 for an account that may read the room: room messages, direct ones it is a party to, and others' when asked. */
  private visible(stored: Stored, account: string, othersDirect: boolean): boolean {
    if (stored.recipients.length === 0) return true;
    if (stored.owner === account || stored.recipients.some((recipient) => recipient.owner === account)) return true;
    return othersDirect;
  }

  private deliverable(stored: Stored, member: Member): boolean {
    if (stored.causedBy === member) return false;
    if (stored.recipients.length > 0 && !stored.recipients.includes(member)) return false;
    return member.accept === Accept.Room || stored.owner === member.owner;
  }

  private othersDirect(caller: Caller, requested: boolean): boolean {
    if (!requested) return false;
    if (!this.isAdministrator(caller) || this.config.othersDirect !== "allowed") {
      throw failure(FAILURE_CODE.forbidden, "direct messages between other accounts are not readable");
    }
    return true;
  }

  private openRoom(id: string, creator: string): Room {
    let room = this.rooms.get(id);
    if (room === undefined) {
      room = {
        id, topic: "", retentionDays: this.limits.retentionDays, createdBy: creator, createdAt: this.iso(this.scheduler.now()), lastSeq: 0,
        archivedAt: undefined, archivedBy: undefined, members: [], messages: [], waiters: new Set(),
      };
      this.rooms.set(id, room);
    }
    return room;
  }

  private requireCapacity(room: Room): void {
    if (room.lastSeq >= I32_MAX) throw because(FAILURE_CODE.conflict, FAILURE_REASON.sequenceExhausted, "room sequence is exhausted");
  }

  private requireOpen(room: Room): void {
    if (room.archivedAt !== undefined) throw because(FAILURE_CODE.conflict, FAILURE_REASON.roomArchived, ROOM_ARCHIVED);
  }

  /** Room for `member` unless it is active already. */
  private requireSpace(room: Room, member: Member | undefined): void {
    if ((member === undefined || !member.active) && room.members.filter((candidate) => candidate.active).length >= this.limits.participantsPerRoom) {
      throw because(FAILURE_CODE.conflict, FAILURE_REASON.roomFull, `room has ${this.limits.participantsPerRoom} active participants`);
    }
  }

  /** Appends a message at the head; the caller checked the capacity before it changed anything. */
  private append(room: Room, kind: MessageKind, causedBy: Member | undefined, owner: string, event: SystemEvent | undefined,
    recipients: Member[], body: string, replyTo: number | undefined): Stored {
    if (room.lastSeq >= I32_MAX) throw new Error("append beyond the sequence bound: the capacity was not checked");
    room.lastSeq += 1;
    const at = this.scheduler.now();
    // The sender's identification as it is now; a later attach does not change messages already posted.
    const message = new Message(room.id, room.lastSeq, kind, owner, causedBy === undefined ? undefined : handleOf(causedBy), causedBy?.kind,
      causedBy?.agent, event, recipients.map(handleOf), body, replyTo, this.iso(at));
    const holding = kind === MessageKind.Chat ? this.embeddingHolds.filter((hold) => body.includes(hold.marker)) : [];
    const embedded = kind === MessageKind.Chat && holding.length === 0;
    const stored: Stored = { message, at, causedBy, owner, recipients, requestId: undefined, outcome: undefined, embedded };
    room.messages.push(stored);
    for (const hold of holding) hold.arrive();
    this.wake(room);
    this.live.committed(room.id);
    return stored;
  }

  /** Every waiting pull of the room reads again; one whose participant left ends with `forbidden`. */
  private wake(room: Room): void {
    for (const waiter of [...room.waiters]) {
      if (!waiter.member.active) {
        this.end(room, waiter);
        waiter.fail(failure(FAILURE_CODE.forbidden, "no active participant of this account and session in the room"));
        continue;
      }
      const answer = this.read(room, waiter.member, waiter.after, waiter.limit, null);
      if (answer.messages.length > 0) {
        this.end(room, waiter);
        waiter.settle(answer);
      }
    }
  }

  private end(room: Room, waiter: Waiter): void {
    room.waiters.delete(waiter);
    this.scheduler.clearTimeout(waiter.timer);
  }

  private setTopic(room: Room, member: Member, topic: string): void {
    room.topic = topic;
    this.append(room, MessageKind.System, member, member.owner, SystemEvent.Topic, [], topic, undefined);
  }

  /** The participant becomes Left; its post counts are dropped; the room's waiting pulls read again. */
  private depart(room: Room, member: Member): void {
    member.active = false;
    member.leftAt = this.scheduler.now();
    this.counted.delete(member);
    this.wake(room);
    this.live.committed(room.id);
  }

  private whoami(caller: Caller): Identity {
    const account = caller.account;
    const limits = this.limits;
    return new Identity(account.id, account.type, account.displayName, caller.credentialId, caller.browser, actorOf(account.id),
      this.isAdministrator(caller), this.versionInfo(),
      new Limits(limits.bodyBytes, limits.recipients, limits.postsPerMinute, limits.duplicateWindowMs, limits.participantsPerRoom, limits.aboutChars,
        limits.topicChars, limits.pullMaxLimit, limits.pullMaxWaitMs, limits.historyMaxLimit));
  }

  private roomList(caller: Caller): RoomsResult {
    const account = caller.account.id;
    const entries = [...this.rooms.values()]
      .filter((room) => this.isMember(room, account) || this.isAdministrator(caller))
      .sort((a, b) => byCodePoint(a.id, b.id))
      .map((room) => {
        const active = room.members.filter((member) => member.active);
        const people = active.filter((member) => member.kind === ParticipantKind.Human);
        const agents = active.filter((member) => member.kind === ParticipantKind.Agent);
        const online = (members: Member[]): number => members.filter((member) => this.presence(member) === Presence.Online).length;
        const visible = room.messages.filter((stored) => this.visible(stored, account, false));
        const person = this.person(room, account);
        let readSeq: number | undefined;
        let unread: number | undefined;
        let unreadDirect: number | undefined;
        if (person !== undefined && person.active) {
          const pending = visible.filter((stored) => stored.message.kind === MessageKind.Chat && stored.message.seq > person.mark && stored.causedBy !== person);
          readSeq = person.mark;
          unread = Math.min(pending.length, UNREAD_CAP);
          unreadDirect = Math.min(pending.filter((stored) => stored.recipients.includes(person)).length, UNREAD_CAP);
        }
        return new RoomEntry(this.info(room), this.isMember(room, account), readSeq !== undefined, people.length, agents.length, online(people), online(agents),
          visible.at(-1)?.message.createdAt, readSeq, unread, unreadDirect);
      });
    return new RoomsResult(entries);
  }

  private attach(caller: Caller, request: AttachRequest): AttachResult {
    const agent = request.agent;
    check(ROOM_ID.test(request.room), "invalid room id");
    check(AGENT_HARNESS.test(agent.harness), "invalid agent harness");
    check(AGENT_SESSION_ID.test(agent.sessionId), "invalid agent sessionId");
    for (const [field, pattern] of AGENT_OPTIONAL) check(pattern.test(agent[field]), `invalid agent ${field}`);
    check(SESSION_KEY.test(request.sessionKey), "invalid session key");
    check(request.sessionKey === `${agent.harness}:${agent.sessionId}`, "sessionKey must be agent.harness, a colon and agent.sessionId");
    check(NICK.test(request.nick), "invalid nick");
    check(request.nick !== HUMAN_NICK, "the nick human is reserved for people");
    check(plainText(request.about, this.limits.aboutChars), `about must be at most ${this.limits.aboutChars} characters without control characters`);
    check(request.topic === undefined || plainText(request.topic, this.limits.topicChars),
      `topic must be at most ${this.limits.topicChars} characters without control characters`);
    const owner = caller.account.id;
    const now = this.scheduler.now();
    const room = this.openRoom(request.room, owner);
    const own = room.members.find((member) => member.kind === ParticipantKind.Agent && member.owner === owner && member.sessionKey === request.sessionKey);
    // The order of the refusals is the server's (ruling R35): archived, the nick, the capacity, then the sequence.
    this.requireOpen(room);
    if (room.members.some((member) => member.active && member !== own && member.owner === owner && member.nick === request.nick)) {
      throw because(FAILURE_CODE.conflict, FAILURE_REASON.nickTaken, "nick is held by another active session of this account");
    }
    this.requireSpace(room, own);
    const topic = request.topic !== undefined && request.topic !== room.topic ? request.topic : undefined;
    if (topic !== undefined) this.requireCapacity(room);
    // The cursor of a new participant is the head after its own topic message (ruling R3).
    const head = room.lastSeq + (topic === undefined ? 0 : 1);
    let member: Member;
    if (own === undefined) {
      member = {
        id: this.nextMember++, kind: ParticipantKind.Agent, owner, nick: request.nick, sessionKey: request.sessionKey, agent, about: request.about,
        accept: request.accept, active: true, activity: Activity.Unknown, lastSeenAt: now, reportedAt: undefined, activeSince: now, leftAt: undefined, mark: head,
      };
      room.members.push(member);
    } else {
      member = own;
      if (!member.active) {
        // A participant that left starts without a reported activity; an active one keeps what its pulls report.
        member.activity = Activity.Unknown;
        member.leftAt = undefined;
      }
      // Every attach starts the current participation anew, also one of an active participant (ruling R22).
      member.activeSince = now;
      member.nick = request.nick;
      member.agent = agent;
      member.about = request.about;
      member.accept = request.accept;
      member.active = true;
      member.lastSeenAt = now;
    }
    if (topic !== undefined) this.setTopic(room, member, topic);
    this.live.committed(room.id);
    return new AttachResult(this.info(room), this.view(member), own === undefined ? head : member.mark, this.roster_(room));
  }

  private detach(caller: Caller, request: DetachRequest): Ack {
    check(ROOM_ID.test(request.room), "invalid room id");
    const owner = caller.account.id;
    let target: (member: Member) => boolean;
    if (request.sessionKey !== undefined && request.handle === undefined) {
      const key = request.sessionKey;
      check(SESSION_KEY.test(key), "invalid session key");
      if (caller.browser) throw failure(FAILURE_CODE.forbidden, "detach by session key needs a bearer token");
      target = (member) => member.kind === ParticipantKind.Agent && member.owner === owner && member.sessionKey === key;
    } else if (request.sessionKey === undefined && request.handle !== undefined) {
      const handle = request.handle;
      check(validHandle(handle), "invalid handle");
      if (handle.split("/")[0] !== owner && !this.isAdministrator(caller)) throw failure(FAILURE_CODE.forbidden, "handle of another account");
      target = (member) => handleOf(member) === handle;
    } else {
      throw failure(FAILURE_CODE.invalid, "exactly one of sessionKey and handle is required");
    }
    const room = this.rooms.get(request.room);
    const matching = room === undefined ? [] : room.members.filter(target);
    if (room === undefined || matching.length === 0) throw failure(FAILURE_CODE.notFound, "no such participant");
    const leaving = matching.find((member) => member.active);
    if (leaving !== undefined) this.depart(room, leaving);
    return new Ack(true);
  }

  /**
   * Ruling R25: what `sender` can expect of `recipient`; `addressee`: the message is direct, so it names the recipient.
   * A person: Present while it is Online by its live sockets' report (ruling R31). An agent session, the first that applies: NotAccepting,
   * Away, then by its last reported activity; a spent budget is restored only by a direct message of its own account's
   * person.
   */
  private outlook(recipient: Member, sender: Member, addressee: boolean): Outlook {
    const online = this.presence(recipient) === Presence.Online;
    if (recipient.kind === ParticipantKind.Human) return online ? Outlook.Present : Outlook.Away;
    if (recipient.accept === Accept.Own && recipient.owner !== sender.owner) return Outlook.NotAccepting;
    if (!online) return Outlook.Away;
    switch (recipient.activity) {
      case Activity.Busy: return Outlook.Busy;
      case Activity.BlockedOnUser: return Outlook.BlockedOnUser;
      case Activity.IdleHeld: return Outlook.Held;
      case Activity.IdleNoWake: return Outlook.IdleNoWake;
      case Activity.Idle: return Outlook.Idle;
      case Activity.Unknown: return Outlook.Unknown;
      case Activity.IdleBudgetSpent:
        return addressee && sender.kind === ParticipantKind.Human && sender.owner === recipient.owner ? Outlook.BudgetRestored : Outlook.BudgetSpent;
    }
  }

  /** The checks of `post` and `say` that need no state; returns the recipients without repetitions, in their order. */
  private outgoing(room: string, to: string[], body: string, replyTo: number | undefined, requestId: string): string[] {
    check(ROOM_ID.test(room), "invalid room id");
    check(REQUEST_ID.test(requestId), "requestId must be 1 to 128 printable ASCII characters");
    const bytes = Buffer.byteLength(body, "utf8");
    check(bytes >= 1 && !body.includes("\u0000"), "body must not be empty or contain NUL");
    if (bytes > this.limits.bodyBytes) throw failure(FAILURE_CODE.tooLarge, `body exceeds ${this.limits.bodyBytes} bytes`);
    for (const handle of to) check(validHandle(handle), "invalid recipient handle");
    const addressed = [...new Set(to)];
    check(addressed.length <= this.limits.recipients, `at most ${this.limits.recipients} recipients`);
    check(replyTo === undefined || integerIn(replyTo, 1, I32_MAX), "invalid replyTo");
    return addressed;
  }

  /** `post` and `say` after the stateless checks: the stored result first, then a new message (design, section 5.5). */
  private store(room: Room, sender: Member, to: string[], body: string, replyTo: number | undefined, requestId: string): PostResult {
    const earlier = room.messages.find((stored) => stored.causedBy === sender && stored.requestId === requestId);
    if (earlier !== undefined && earlier.outcome !== undefined) return earlier.outcome.with({ replayed: true });
    if (room.archivedAt !== undefined) throw because(FAILURE_CODE.conflict, FAILURE_REASON.roomArchived, ROOM_ARCHIVED);
    if (!sender.active) throw failure(FAILURE_CODE.forbidden, "no active participant of this account and session in the room");
    const active = room.members.filter((member) => member.active);
    const others = active.filter((member) => member !== sender);
    if (to.includes(handleOf(sender))) throw failure(FAILURE_CODE.invalid, "a participant cannot address itself");
    const recipients = to.map((handle) => {
      const found = others.find((member) => handleOf(member) === handle);
      if (found === undefined) {
        const handles = active.map(handleOf).sort(byCodePoint);
        const more = handles.length > ROSTER_HINT ? ` and ${handles.length - ROSTER_HINT} more` : "";
        throw because(FAILURE_CODE.invalid, FAILURE_REASON.recipientNotActive, `no active participant ${handle}; active: ${handles.slice(0, ROSTER_HINT).join(", ")}${more}`);
      }
      return found;
    });
    if (replyTo !== undefined) {
      const target = room.messages.find((stored) => stored.message.seq === replyTo);
      if (target === undefined || !this.visible(target, sender.owner, false)) throw failure(FAILURE_CODE.invalid, "replyTo names no message visible to the sender");
      // A reply to a direct message reaches no account that did not take part in it (ruling R14).
      if (target.recipients.length > 0) {
        const parties = new Set([target.owner, ...target.recipients.map((recipient) => recipient.owner)]);
        if (recipients.length === 0 || recipients.some((recipient) => !parties.has(recipient.owner))) throw because(FAILURE_CODE.invalid, FAILURE_REASON.replyAudience, REPLY_TO_DIRECT);
      }
    }
    this.requireCapacity(room);
    const now = this.scheduler.now();
    const kept = (this.counted.get(sender) ?? []).filter((entry) => now - entry.at < Math.max(RATE_WINDOW_MS, this.limits.duplicateWindowMs));
    const recent = kept.filter((entry) => now - entry.at < RATE_WINDOW_MS);
    if (recent.length >= this.limits.postsPerMinute) {
      const oldest = Math.min(...recent.map((entry) => entry.at));
      const seconds = Math.max(1, Math.ceil((oldest + RATE_WINDOW_MS - now) / MS_PER_SECOND));
      throw new BlabberFailure(FAILURE_CODE.rateLimited, "too many posts", null, seconds * MS_PER_SECOND, null);
    }
    if (kept.some((entry) => now - entry.at < this.limits.duplicateWindowMs && entry.body === body)) {
      throw because(FAILURE_CODE.conflict, FAILURE_REASON.duplicateBody, "identical message sent within the duplicate window");
    }
    const addressed = to.length > 0 ? recipients : [...others].sort((a, b) => byCodePoint(handleOf(a), handleOf(b)));
    const outlooks = addressed.map((recipient) => new RecipientOutlook(handleOf(recipient), this.outlook(recipient, sender, to.length > 0)));
    const stored = this.append(room, MessageKind.Chat, sender, sender.owner, undefined, recipients, body, replyTo);
    const outcome = new PostResult(stored.message.seq, stored.message.createdAt, outlooks, false);
    stored.requestId = requestId;
    stored.outcome = outcome;
    this.counted.set(sender, [...kept, { at: now, body }]);
    return outcome;
  }

  private post(caller: Caller, request: PostRequest): PostResult {
    check(SESSION_KEY.test(request.sessionKey), "invalid session key");
    const to = this.outgoing(request.room, request.to, request.body, request.replyTo, request.requestId);
    const room = this.rooms.get(request.room);
    const sender = room?.members.find((member) => member.kind === ParticipantKind.Agent && member.owner === caller.account.id && member.sessionKey === request.sessionKey);
    if (room === undefined || sender === undefined) throw failure(FAILURE_CODE.forbidden, "no active participant of this account and session in the room");
    return this.store(room, sender, to, request.body, request.replyTo, request.requestId);
  }

  private say(caller: Caller, request: SayRequest): PostResult {
    const to = this.outgoing(request.room, request.to, request.body, request.replyTo, request.requestId);
    const room = this.rooms.get(request.room);
    const sender = room === undefined ? undefined : this.person(room, caller.account.id);
    if (room === undefined || sender === undefined) throw failure(FAILURE_CODE.forbidden, "the person has not joined the room");
    return this.store(room, sender, to, request.body, request.replyTo, request.requestId);
  }

  /**
   * Steps 1 and 2 of the cursor rule of `pull` (design, section 7.3); every read records the participant as seen. Only
   * the first read of a pull records the activity it reports (`report`; ruling R34): a later read of a waiting pull
   * passes null, so that it cannot replace what a newer pull of the session reported meanwhile.
   */
  private read(room: Room, member: Member, after: number, limit: number, report: Activity | null): PullResult {
    const head = room.lastSeq;
    member.lastSeenAt = this.scheduler.now();
    if (report !== null) member.activity = report;
    member.mark = Math.max(member.mark, Math.min(after, head));
    const deliverable = room.messages.filter((stored) => stored.message.seq > after && this.deliverable(stored, member));
    const kept = deliverable.slice(Math.max(0, deliverable.length - limit));
    return new PullResult(kept.map((stored) => stored.message), deliverable.length - kept.length, head);
  }

  private pull(caller: Caller, request: PullRequest, signal: AbortSignal): PullResult | Promise<PullResult> {
    check(ROOM_ID.test(request.room), "invalid room id");
    check(SESSION_KEY.test(request.sessionKey), "invalid session key");
    check(integerIn(request.after, 0, I32_MAX), "invalid after");
    check(integerIn(request.limit, 1, this.limits.pullMaxLimit), `limit must be 1 to ${this.limits.pullMaxLimit}`);
    check(integerIn(request.waitMs, 0, this.limits.pullMaxWaitMs), `waitMs must be 0 to ${this.limits.pullMaxWaitMs}`);
    const room = this.rooms.get(request.room);
    const member = room?.members.find((candidate) => candidate.active && candidate.kind === ParticipantKind.Agent && candidate.owner === caller.account.id && candidate.sessionKey === request.sessionKey);
    if (room === undefined || member === undefined) throw failure(FAILURE_CODE.forbidden, "no active participant of this account and session in the room");
    const answer = this.read(room, member, request.after, request.limit, request.activity);
    if (answer.messages.length > 0 || request.waitMs === 0) return answer;
    return new Promise<PullResult>((settle, fail) => {
      const withdraw = (): void => {
        if (!room.waiters.has(waiter)) return;
        this.end(room, waiter);
        fail(failure(CLIENT_CODE.aborted, "the request was cancelled"));
      };
      const waiter: Waiter = {
        member, after: request.after, limit: request.limit, timer: null,
        settle: (result) => { signal.removeEventListener("abort", withdraw); settle(result); },
        fail: (error) => { signal.removeEventListener("abort", withdraw); fail(error); },
      };
      // At the deadline the store is read once more, and that answer is returned, empty or not.
      waiter.timer = this.scheduler.setTimeout(() => {
        if (!room.waiters.has(waiter)) return;
        this.end(room, waiter);
        if (!member.active) waiter.fail(failure(FAILURE_CODE.forbidden, "no active participant of this account and session in the room"));
        else waiter.settle(this.read(room, member, request.after, request.limit, null));
      }, request.waitMs);
      room.waiters.add(waiter);
      signal.addEventListener("abort", withdraw, { once: true });
    });
  }

  /** After the room id's syntax, the room's readability first (an absent and an unreadable room alike not-found), then the
   * page's members and othersDirect. */
  private history(caller: Caller, request: HistoryRequest): HistoryResult {
    check(ROOM_ID.test(request.room), "invalid room id");
    const room = this.readable(caller, request.room);
    check(request.before === undefined || integerIn(request.before, 1, I32_MAX), "invalid before");
    check(request.after === undefined || integerIn(request.after, 0, I32_MAX), "invalid after");
    check(request.before === undefined || request.after === undefined, "at most one of before and after");
    check(integerIn(request.limit, 1, this.limits.historyMaxLimit), `limit must be 1 to ${this.limits.historyMaxLimit}`);
    const othersDirect = this.othersDirect(caller, request.othersDirect);
    const head = room.lastSeq;
    const visible = room.messages.filter((stored) => this.visible(stored, caller.account.id, othersDirect)).map((stored) => stored.message);
    if (request.after !== undefined) {
      const after = request.after;
      const above = visible.filter((message) => message.seq > after);
      if (above.length > request.limit) {
        const page = above.slice(0, request.limit);
        return new HistoryResult(page, head, page[page.length - 1]!.seq);
      }
      return new HistoryResult(above, head, head);
    }
    const before = request.before;
    const below = before === undefined ? visible : visible.filter((message) => message.seq < before);
    return new HistoryResult(below.slice(Math.max(0, below.length - request.limit)), head, head);
  }

  private roster(caller: Caller, request: RosterRequest): RosterResult {
    check(ROOM_ID.test(request.room), "invalid room id");
    const room = this.readable(caller, request.room);
    return new RosterResult(this.info(room), this.roster_(room));
  }

  private join(caller: Caller, request: JoinRequest): JoinResult {
    check(ROOM_ID.test(request.room), "invalid room id");
    check(plainText(request.about, this.limits.aboutChars), `about must be at most ${this.limits.aboutChars} characters without control characters`);
    check(request.topic === undefined || plainText(request.topic, this.limits.topicChars),
      `topic must be at most ${this.limits.topicChars} characters without control characters`);
    const owner = caller.account.id;
    const now = this.scheduler.now();
    const room = this.openRoom(request.room, owner);
    const found = this.person(room, owner);
    this.requireOpen(room);
    this.requireSpace(room, found);
    const topic = request.topic !== undefined && request.topic !== room.topic ? request.topic : undefined;
    if (topic !== undefined) this.requireCapacity(room);
    const head = room.lastSeq + (topic === undefined ? 0 : 1);
    let person: Member;
    if (found === undefined) {
      person = {
        id: this.nextMember++, kind: ParticipantKind.Human, owner, nick: HUMAN_NICK, sessionKey: undefined, agent: undefined, about: request.about,
        accept: Accept.Room, active: true, activity: Activity.Unknown, lastSeenAt: undefined, reportedAt: undefined, activeSince: now, leftAt: undefined, mark: head,
      };
      room.members.push(person);
    } else {
      person = found;
      if (!person.active) person.leftAt = undefined;
      // Every join starts the current participation anew, also one of a person who is already joined (ruling R22).
      person.activeSince = now;
      person.about = request.about;
      person.active = true;
    }
    if (topic !== undefined) this.setTopic(room, person, topic);
    this.live.committed(room.id);
    return new JoinResult(this.info(room), this.view(person), person.mark, this.roster_(room));
  }

  private leave(caller: Caller, request: LeaveRequest): Ack {
    check(ROOM_ID.test(request.room), "invalid room id");
    const room = this.rooms.get(request.room);
    const person = room === undefined ? undefined : this.person(room, caller.account.id);
    if (room === undefined || person === undefined) throw failure(FAILURE_CODE.notFound, "no such participant");
    if (person.active) this.depart(room, person);
    return new Ack(true);
  }

  private readMark(caller: Caller, request: MarkReadRequest): MarkReadResult {
    check(ROOM_ID.test(request.room), "invalid room id");
    check(integerIn(request.seq, 0, I32_MAX), "invalid seq");
    const room = this.rooms.get(request.room);
    const person = room === undefined ? undefined : this.person(room, caller.account.id);
    if (room === undefined || person === undefined || !person.active) throw failure(FAILURE_CODE.forbidden, "the person has not joined the room");
    person.mark = Math.max(person.mark, Math.min(request.seq, room.lastSeq));
    return new MarkReadResult(room.id, person.mark);
  }

  private archive(caller: Caller, request: ArchiveRequest): ArchiveResult {
    if (!this.isAdministrator(caller)) throw failure(FAILURE_CODE.forbidden, "only an administrator archives a room");
    check(ROOM_ID.test(request.room), "invalid room id");
    const room = this.rooms.get(request.room);
    if (room === undefined) throw failure(FAILURE_CODE.notFound, "no such room");
    // The value the room already has: nothing changes and nothing is recorded (ruling R11).
    if (request.archived === (room.archivedAt !== undefined)) return new ArchiveResult(this.info(room));
    this.requireCapacity(room);
    const administrator = caller.account.id;
    if (request.archived) {
      room.archivedAt = this.iso(this.scheduler.now());
      room.archivedBy = administrator;
      for (const member of room.members) if (member.active) this.depart(room, member);
      this.append(room, MessageKind.System, undefined, administrator, SystemEvent.Archived, [], "", undefined);
    } else {
      room.archivedAt = undefined;
      room.archivedBy = undefined;
      this.append(room, MessageKind.System, undefined, administrator, SystemEvent.Unarchived, [], "", undefined);
    }
    return new ArchiveResult(this.info(room));
  }

  /** The order of refusals of ruling R38: the room's syntax, its readability, the other members, othersDirect, the mode, the scope. */
  private search(caller: Caller, request: SearchRequest): SearchResult {
    check(request.room === undefined || ROOM_ID.test(request.room), "invalid room id");
    const named = request.room === undefined ? undefined : this.readable(caller, request.room);
    check(request.query.trim() !== "" && request.query.length <= QUERY_UNITS, "the query must have 1 to 2048 UTF-16 units");
    check(!request.query.includes("\u0000"), "the query must not contain NUL");
    check(integerIn(request.limit, 1, SEARCH_LIMIT) && integerIn(request.offset, 0, I32_MAX), "limit must be 1 to 50 and offset not negative");
    const rankingLimit = RANKING_LIMIT[request.mode];
    check(rankingLimit === undefined || request.offset < rankingLimit, "offset beyond the ranking limit of the mode");
    check(request.sender === undefined || USER_ID.test(request.sender), "invalid sender");
    const account = caller.account.id;
    const othersDirect = this.othersDirect(caller, request.othersDirect);
    const modes = request.direct === true ? this.config.directModes : this.config.modes;
    if (!modes.includes(request.mode)) throw failure(FAILURE_CODE.unavailable, SEMANTIC_NOT_CONFIGURED);
    const scope = (named === undefined ? [...this.rooms.values()].filter((room) => this.isMember(room, account)) : [named])
      .filter((room) => request.includeArchived || room.archivedAt === undefined);
    check(scope.length <= SEARCH_ROOMS, "more than 512 rooms in scope; name a room");
    // A message is not found from the end of its room's retention, before the sweep deletes it.
    const now = this.scheduler.now();
    const terms = request.query.toLowerCase().split(/\s+/).filter((term) => term !== "");
    const matching = (stored: Stored): boolean => terms.every((term) => stored.message.body.toLowerCase().includes(term));
    // Newest first: the order of Lexical, and of ties by meaning.
    const inScope = scope.flatMap((room) => room.messages.filter((stored) => stored.at + room.retentionDays * MS_PER_DAY > now))
      .filter((stored) => stored.message.kind === MessageKind.Chat && this.visible(stored, account, othersDirect))
      .filter((stored) => request.direct === undefined || request.direct === (stored.recipients.length > 0))
      .filter((stored) => request.sender === undefined || stored.owner === request.sender)
      .reverse();
    const page = (ranked: Array<{ stored: Stored; score: number }>): SearchHit[] => ranked.slice(request.offset, request.offset + request.limit)
      .map(({ stored, score }) => new SearchHit(stored.message, 0, stored.message.body.length, score));
    if (rankingLimit === undefined) {
      const matches = inScope.filter(matching).map((stored) => ({ stored, score: 1 }));
      return new SearchResult(page(matches), request.mode, EXACT_MATCHES, BigInt(matches.length), rankingLimit, 0n);
    }
    const embedded = inScope.filter((stored) => stored.embedded);
    const ranked = this.byMeaning(request.mode, request.query, embedded, matching);
    return new SearchResult(page(ranked), request.mode, CANDIDATE_WINDOW, BigInt(ranked.length), rankingLimit, BigInt(inScope.length - embedded.length));
  }

  /**
   * The candidate window of the library, ranked: the semantic leg (the nearest embedded messages, at most a leg's
   * window), and for Hybrid the distinct union with the lexical leg (the embedded matches, at most a leg's window),
   * scored by reciprocal ranks. Equal distances are ordered as the server orders its sources (`bySource`) before the
   * window is taken; `embedded` is newest first, which orders the lexical leg.
   */
  private byMeaning(mode: SearchMode, query: string, embedded: Stored[], matching: (stored: Stored) => boolean): Array<{ stored: Stored; score: number }> {
    const target = scriptedVector(query);
    const nearest: Candidate[] = embedded.map((stored) => ({ stored, distance: cosineDistance(scriptedVector(stored.message.body), target) }))
      .sort((a, b) => a.distance - b.distance || bySource(a.stored, b.stored))
      .slice(0, CANDIDATES_PER_LEG);
    if (mode === SearchMode.Semantic) return nearest.map(({ stored, distance }) => ({ stored, score: 1 - distance }));
    const lexicalLeg = new Set(embedded.filter(matching).slice(0, CANDIDATES_PER_LEG));
    const candidates: Candidate[] = [...nearest];
    const inWindow = new Set(nearest.map(({ stored }) => stored));
    for (const stored of lexicalLeg) {
      if (!inWindow.has(stored)) candidates.push({ stored, distance: cosineDistance(scriptedVector(stored.message.body), target) });
    }
    const lexicalRank = new Map([...lexicalLeg].map((stored, index) => [stored, index + 1]));
    const vectorRank = new Map([...candidates].sort((a, b) => a.distance - b.distance).map((candidate, index) => [candidate.stored, index + 1]));
    const reciprocal = (rank: number): number => 1 / (RECIPROCAL_RANK_CONSTANT + rank);
    return candidates.map((candidate) => {
      const lexical = lexicalRank.get(candidate.stored);
      const vector = vectorRank.get(candidate.stored);
      if (vector === undefined) throw new Error("search invariant: a candidate without a vector rank");
      return { stored: candidate.stored, score: (lexical === undefined ? 0 : reciprocal(lexical)) + reciprocal(vector) };
    }).sort((a, b) => b.score - a.score);
  }

  private armSweep(): void {
    this.sweepTimer = this.scheduler.setTimeout(() => {
      this.sweep();
      this.armSweep();
    }, this.limits.sweepIntervalMs);
  }

  /**
   * One retention pass (`blabber/README.md`, "Retention"; design section 7.6): an active participant becomes Left when
   * the later of its last sight and its latest attach or join is longer than its room's retention ago; messages older
   * than the retention and participants that left before it are deleted. Rooms and their heads are kept.
   */
  private sweep(): void {
    const now = this.scheduler.now();
    for (const room of this.rooms.values()) {
      const cutoff = now - room.retentionDays * MS_PER_DAY;
      for (const member of room.members) {
        if (member.active && Math.max(member.lastSeenAt ?? member.activeSince, member.activeSince) < cutoff) this.depart(room, member);
      }
      const messages = room.messages.length;
      const members = room.members.length;
      room.messages = room.messages.filter((stored) => stored.at >= cutoff);
      room.members = room.members.filter((member) => member.leftAt === undefined || member.leftAt >= cutoff);
      if (room.messages.length !== messages || room.members.length !== members) this.live.committed(room.id);
    }
    for (const [member, entries] of this.counted) {
      const kept = entries.filter((entry) => now - entry.at < Math.max(RATE_WINDOW_MS, this.limits.duplicateWindowMs));
      if (kept.length === 0) this.counted.delete(member);
      else this.counted.set(member, kept);
    }
  }
}
