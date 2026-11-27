/**
 * A hand-written in-memory Blabber service for contract 0.2.0: a second implementation of the rules of
 * `blabber/models/current.baboon` and of sections 5 and 7 of the design, kept equivalent to the server by the
 * contract suite (`suite/`). It has no index: `search` matches words by substring, which the suite does not assert,
 * and no live socket, so a person is never seen by a heartbeat and is always away.
 *
 * Where the contract names no failure code for a refusal, the code here is this model's choice.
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
import type { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import type { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import { SearchResult } from "@ponygirls/blabber-api/blabber/api/SearchResult.js";
import { SystemEvent } from "@ponygirls/blabber-api/blabber/api/SystemEvent.js";
import { VersionInfo } from "@ponygirls/blabber-api/blabber/api/VersionInfo.js";
import { BlabberFailure, CLIENT_CODE, FAILURE_CODE, type OthersDirectPolicy, PROTOCOL_VERSION, type PersonClient, type SessionClient } from "../client.ts";
import type { Scheduler } from "./clock.ts";

/** The pilot's limits and the new ones of section 7.6 of the design. */
export const LIMITS = Object.freeze({
  bodyBytes: 8 * 1024,
  recipients: 16,
  activeParticipants: 64,
  postsPerWindow: 20,
  postWindowMs: 60_000,
  pullLimit: 50,
  pullWaitMs: 25_000,
  historyLimit: 100,
  searchLimit: 50,
  queryUnits: 2_048,
  searchRooms: 512,
  unreadCap: 1_000,
  presenceWindowMs: 60_000,
  retentionDays: 30,
});

/** The fixed text of a mode that cannot be served without an embedding endpoint (design, section 8.5). */
export const SEMANTIC_NOT_CONFIGURED = "semantic retrieval is not configured; lexical-only capability";

const ROOM_ID = /^[a-z0-9][a-z0-9._-]{0,62}$/;
const NICK = /^[a-z0-9][a-z0-9._-]{0,63}$/;
const HUMAN_NICK = "human";
const ACTOR = /^[0-9a-f]{64}$/;
/** The server's patterns for the self-reported identification; the first four may also be empty. */
const AGENT_OPTIONAL: ReadonlyArray<["username" | "hostname" | "model" | "effort", RegExp]> = [
  ["username", /^[A-Za-z0-9._@-]{1,64}$/], ["hostname", /^[A-Za-z0-9.-]{1,253}$/], ["model", /^[A-Za-z0-9._:/@+-]{1,200}$/], ["effort", /^[a-z0-9-]{1,16}$/],
];
const AGENT_HARNESS = /^[a-z0-9-]{1,16}$/;
const AGENT_SESSION_ID = /^[A-Za-z0-9._-]{1,128}$/;
const I32_MAX = 2 ** 31 - 1;
const TOKEN_BYTES = 32;
const COUNT_SCOPE = "ExactMatches";
const ROOM_ARCHIVED = "room is archived";

export interface MemoryAccount {
  id: string;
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
}

export type Operation = "versions" | "whoami" | "rooms" | "attach" | "detach" | "post" | "pull" | "join" | "leave" | "say"
  | "readMark" | "history" | "roster" | "archive" | "search" | "capabilities";

export interface LoggedCall {
  operation: Operation;
  /** The account of the request; empty for `versions`. */
  account: string;
  request: unknown;
}

interface Caller {
  account: MemoryAccount;
  browser: boolean;
  credentialId: string;
}

interface Member {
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
  /** Epoch milliseconds; a person is seen only by a heartbeat of the live socket, which this service has not. */
  lastSeenAt: number | undefined;
  /** The acknowledged sequence of an agent; the read mark of a person. */
  mark: number;
  outcomes: Map<string, PostResult>;
  sent: { at: number; body: string }[];
}

interface Stored {
  message: Message;
  /** The participant that posted the message or caused the event. */
  causedBy: Member | undefined;
  /** The account that posted the message or caused the event. */
  owner: string;
  recipients: Member[];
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
  createdBy: string;
  createdAt: string;
  lastSeq: number;
  archivedAt: string | undefined;
  archivedBy: string | undefined;
  members: Member[];
  messages: Stored[];
  waiters: Set<Waiter>;
}

function failure(code: string, message: string): BlabberFailure {
  return new BlabberFailure(code, message, null);
}

function handleOf(member: Member): string {
  return `${member.owner}/${member.nick}`;
}

/** The public actor value of an account (`shared/service-auth`, `AccountJson.actor`). */
export function actorOf(accountId: string): string {
  return createHash("sha256").update(`account-actor-v1:${accountId}`, "utf8").digest("hex");
}

function integerIn(value: number, minimum: number, maximum: number): boolean {
  return Number.isInteger(value) && value >= minimum && value <= maximum;
}

export class MemoryBlabber {
  private readonly scheduler: Scheduler;
  private readonly config: MemoryConfig;
  private readonly accounts: Map<string, MemoryAccount>;
  private readonly rooms = new Map<string, Room>();
  private readonly tokens = new Map<string, { account: MemoryAccount; id: string }>();
  private readonly sessions = new Map<string, { account: MemoryAccount; id: string }>();
  /** Consulted before every operation; a returned failure is thrown instead of running it. */
  fault: (operation: Operation, account: string) => BlabberFailure | null = () => null;
  /** Every operation that reached the service, in order. */
  readonly log: LoggedCall[] = [];

  constructor(scheduler: Scheduler, config: MemoryConfig) {
    this.scheduler = scheduler;
    this.config = config;
    this.accounts = new Map(config.accounts.map((account) => [account.id, account]));
  }

  /** A configured bearer token of the account; returns its secret. */
  issueToken(accountId: string): string {
    const account = this.account(accountId);
    const secret = randomBytes(TOKEN_BYTES).toString("base64url");
    this.tokens.set(secret, { account, id: `token-${this.tokens.size + 1}` });
    return secret;
  }

  /** A password login in a browser: ends the session the browser held (`replacing`) and returns the new one's secret. */
  signIn(accountId: string, replacing: string | undefined): string {
    const account = this.account(accountId);
    if (replacing !== undefined) this.sessions.delete(replacing);
    const secret = randomBytes(TOKEN_BYTES).toString("base64url");
    this.sessions.set(secret, { account, id: `session-${randomUUID()}` });
    return secret;
  }

  /** Long polls that are waiting now. */
  waiting(): number {
    let count = 0;
    for (const room of this.rooms.values()) count += room.waiters.size;
    return count;
  }

  sessionClient(token: string): SessionClient {
    const as = <Q, R>(operation: Operation, work: (caller: Caller, request: Q, signal: AbortSignal) => R | Promise<R>) =>
      this.entry(operation, () => this.bearer(token), work);
    return {
      versions: (signal) => this.versionsCall(signal),
      whoami: (signal) => as("whoami", (caller) => this.whoami(caller))(undefined, signal),
      rooms: (signal) => as("rooms", (caller) => this.roomList(caller))(undefined, signal),
      attach: as("attach", (caller, request: AttachRequest) => this.attach(caller, request)),
      detach: as("detach", (caller, request: DetachRequest) => this.detach(caller, request)),
      post: as("post", (caller, request: PostRequest) => this.post(caller, request)),
      pull: as("pull", (caller, request: PullRequest, signal) => this.pull(caller, request, signal)),
      history: as("history", (caller, request: HistoryRequest) => this.history(caller, request)),
      roster: as("roster", (caller, request: RosterRequest) => this.roster(caller, request)),
    };
  }

  /**
   * The routes of a browser session. `cookie` is the session the browser holds at the time of each request;
   * `actor` is the `X-Account-Actor` the tab sends (`undefined`: none).
   */
  personClient(cookie: () => string | undefined, actor: string | undefined): PersonClient {
    const as = <Q, R>(operation: Operation, work: (caller: Caller, request: Q, signal: AbortSignal) => R | Promise<R>) =>
      this.entry(operation, () => this.browserSession(cookie(), actor, true), work);
    return {
      versions: (signal) => this.versionsCall(signal),
      whoami: (signal) => this.entry("whoami", () => this.browserSession(cookie(), actor, false), (caller) => this.whoami(caller))(undefined, signal),
      rooms: (signal) => as("rooms", (caller) => this.roomList(caller))(undefined, signal),
      join: as("join", (caller, request: JoinRequest) => this.join(caller, request)),
      leave: as("leave", (caller, request: LeaveRequest) => this.leave(caller, request)),
      say: as("say", (caller, request: SayRequest) => this.say(caller, request)),
      readMark: as("readMark", (caller, request: MarkReadRequest) => this.readMark(caller, request)),
      history: as("history", (caller, request: HistoryRequest) => this.history(caller, request)),
      roster: as("roster", (caller, request: RosterRequest) => this.roster(caller, request)),
      detach: as("detach", (caller, request: DetachRequest) => this.detach(caller, request)),
      archive: as("archive", (caller, request: ArchiveRequest) => this.archive(caller, request)),
      search: as("search", (caller, request: SearchRequest) => this.search(caller, request)),
      capabilities: (signal) => as("capabilities", () => new SearchCapabilities([...this.config.modes], [...this.config.directModes]))(undefined, signal),
    };
  }

  private entry<Q, R>(operation: Operation, authenticate: () => Caller, work: (caller: Caller, request: Q, signal: AbortSignal) => R | Promise<R>) {
    return async (request: Q, signal: AbortSignal): Promise<R> => {
      if (signal.aborted) throw failure(CLIENT_CODE.aborted, "the request was cancelled");
      const caller = authenticate();
      this.log.push({ operation, account: caller.account.id, request });
      const injected = this.fault(operation, caller.account.id);
      if (injected !== null) throw injected;
      return work(caller, request, signal);
    };
  }

  private async versionsCall(signal: AbortSignal): Promise<VersionInfo> {
    if (signal.aborted) throw failure(CLIENT_CODE.aborted, "the request was cancelled");
    this.log.push({ operation: "versions", account: "", request: undefined });
    const injected = this.fault("versions", "");
    if (injected !== null) throw injected;
    return this.versionInfo();
  }

  private versionInfo(): VersionInfo {
    return new VersionInfo(PROTOCOL_VERSION, PROTOCOL_VERSION, [PROTOCOL_VERSION]);
  }

  private account(id: string): MemoryAccount {
    const account = this.accounts.get(id);
    if (account === undefined) throw new Error(`no account ${id} is configured`);
    return account;
  }

  private bearer(token: string): Caller {
    const found = this.tokens.get(token);
    if (found === undefined) throw failure(FAILURE_CODE.unauthorized, "unauthorized");
    return { account: found.account, browser: false, credentialId: found.id };
  }

  private browserSession(cookie: string | undefined, actor: string | undefined, acting: boolean): Caller {
    const found = cookie === undefined ? undefined : this.sessions.get(cookie);
    if (found === undefined) throw failure(FAILURE_CODE.unauthorized, "unauthorized");
    if (acting) {
      if (actor === undefined || !ACTOR.test(actor)) throw failure(FAILURE_CODE.invalid, "X-Account-Actor is missing or malformed");
      if (actor !== actorOf(found.account.id)) throw failure(FAILURE_CODE.conflict, "the actor is not the signed-in account");
    }
    return { account: found.account, browser: true, credentialId: found.id };
  }

  private isAdministrator(caller: Caller): boolean {
    return caller.browser && caller.account.admin;
  }

  private now(): string {
    return new Date(this.scheduler.now()).toISOString();
  }

  private presence(member: Member): Presence {
    if (!member.active) return Presence.Left;
    const seen = member.lastSeenAt;
    return seen !== undefined && this.scheduler.now() - seen <= LIMITS.presenceWindowMs ? Presence.Online : Presence.Away;
  }

  private info(room: Room): RoomInfo {
    return new RoomInfo(room.id, room.topic, LIMITS.retentionDays, room.lastSeq, room.createdBy, room.createdAt, room.archivedAt, room.archivedBy);
  }

  private view(member: Member): Participant {
    const agent = member.kind === ParticipantKind.Agent;
    const displayName = agent ? "" : this.account(member.owner).displayName;
    const lastSeenAt = member.lastSeenAt === undefined ? undefined : new Date(member.lastSeenAt).toISOString();
    return new Participant(handleOf(member), member.owner, member.nick, member.kind, displayName, member.agent, member.about,
      this.presence(member), member.activity, member.accept, lastSeenAt, agent ? member.mark : undefined);
  }

  private activeRoster(room: Room): Participant[] {
    return room.members.filter((member) => member.active).map((member) => this.view(member));
  }

  private isMember(room: Room, account: string): boolean {
    return room.members.some((member) => member.owner === account);
  }

  /** The room, when the caller may read it; otherwise `not-found`, as if it did not exist. */
  private readable(caller: Caller, id: string): Room {
    const room = this.rooms.get(id);
    if (room === undefined || !(this.isMember(room, caller.account.id) || this.isAdministrator(caller))) throw failure(FAILURE_CODE.notFound, "no such room");
    return room;
  }

  /** The room, when the caller's account is a member. */
  private memberRoom(caller: Caller, id: string): Room {
    const room = this.rooms.get(id);
    if (room === undefined || !this.isMember(room, caller.account.id)) throw failure(FAILURE_CODE.notFound, "no such room");
    return room;
  }

  private person(room: Room, account: string): Member | undefined {
    return room.members.find((member) => member.kind === ParticipantKind.Human && member.owner === account);
  }

  /** Section 5.6 for an account that may read the room: room messages, direct ones it is a party to, and others' when asked. */
  private visible(stored: Stored, account: string, othersDirect: boolean): boolean {
    if (stored.message.to.length === 0) return true;
    if (stored.owner === account || stored.recipients.some((recipient) => recipient.owner === account)) return true;
    return othersDirect;
  }

  private deliverable(stored: Stored, member: Member): boolean {
    if (stored.causedBy === member) return false;
    if (stored.message.to.length > 0 && !stored.recipients.includes(member)) return false;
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
    if (!ROOM_ID.test(id)) throw failure(FAILURE_CODE.invalid, "the room id is malformed");
    let room = this.rooms.get(id);
    if (room === undefined) {
      room = { id, topic: "", createdBy: creator, createdAt: this.now(), lastSeq: 0, archivedAt: undefined, archivedBy: undefined, members: [], messages: [], waiters: new Set() };
      this.rooms.set(id, room);
    }
    return room;
  }

  private admit(room: Room, member: Member | undefined): void {
    if (room.archivedAt !== undefined) throw failure(FAILURE_CODE.conflict, ROOM_ARCHIVED);
    if ((member === undefined || !member.active) && room.members.filter((candidate) => candidate.active).length >= LIMITS.activeParticipants) {
      throw failure(FAILURE_CODE.conflict, "the room is full");
    }
  }

  private append(room: Room, kind: MessageKind, causedBy: Member | undefined, owner: string, event: SystemEvent | undefined,
    recipients: Member[], body: string, replyTo: number | undefined): Stored {
    if (room.lastSeq >= I32_MAX) throw failure(FAILURE_CODE.conflict, "the room's sequence is exhausted");
    room.lastSeq += 1;
    // The sender's identification as it is now; a later attach does not change messages already posted.
    const message = new Message(room.id, room.lastSeq, kind, owner, causedBy === undefined ? undefined : handleOf(causedBy), causedBy?.kind,
      causedBy?.agent, event, recipients.map(handleOf), body, replyTo, this.now());
    const stored: Stored = { message, causedBy, owner, recipients };
    room.messages.push(stored);
    for (const waiter of [...room.waiters]) {
      const answer = this.read(room, waiter.member, waiter.after, waiter.limit);
      if (answer.messages.length > 0) this.finish(room, waiter, answer);
    }
    return stored;
  }

  private setTopic(room: Room, member: Member, topic: string): void {
    room.topic = topic;
    this.append(room, MessageKind.System, member, member.owner, SystemEvent.Topic, [], topic, undefined);
  }

  /** The participant becomes Left; a long poll it is waiting in ends with `forbidden`. */
  private depart(room: Room, member: Member): void {
    member.active = false;
    for (const waiter of [...room.waiters]) {
      if (waiter.member !== member) continue;
      room.waiters.delete(waiter);
      this.scheduler.clearTimeout(waiter.timer);
      waiter.fail(failure(FAILURE_CODE.forbidden, "this session is not a participant of the room"));
    }
  }

  private whoami(caller: Caller): Identity {
    const account = caller.account;
    return new Identity(account.id, account.type, account.displayName, caller.credentialId, caller.browser, actorOf(account.id),
      this.isAdministrator(caller), this.versionInfo());
  }

  private roomList(caller: Caller): RoomsResult {
    const account = caller.account.id;
    const entries = [...this.rooms.values()]
      .filter((room) => this.isMember(room, account) || this.isAdministrator(caller))
      .sort((a, b) => a.id.localeCompare(b.id))
      .map((room) => {
        const active = room.members.filter((member) => member.active);
        const people = active.filter((member) => member.kind === ParticipantKind.Human);
        const agents = active.filter((member) => member.kind === ParticipantKind.Agent);
        const online = (members: Member[]): number => members.filter((member) => this.presence(member) === Presence.Online).length;
        const visible = room.messages.filter((stored) => this.visible(stored, account, false));
        const person = this.person(room, account);
        const joined = person !== undefined && person.active;
        let readSeq: number | undefined;
        let unread: number | undefined;
        let unreadDirect: number | undefined;
        if (joined) {
          const pending = visible.filter((stored) => stored.message.kind === MessageKind.Chat && stored.message.seq > person.mark && stored.causedBy !== person);
          readSeq = person.mark;
          unread = Math.min(pending.length, LIMITS.unreadCap);
          unreadDirect = Math.min(pending.filter((stored) => stored.recipients.includes(person)).length, LIMITS.unreadCap);
        }
        return new RoomEntry(this.info(room), this.isMember(room, account), joined, people.length, agents.length, online(people), online(agents),
          visible.at(-1)?.message.createdAt, readSeq, unread, unreadDirect);
      });
    return new RoomsResult(entries);
  }

  private attach(caller: Caller, request: AttachRequest): AttachResult {
    if (!NICK.test(request.nick)) throw failure(FAILURE_CODE.invalid, "the nick is malformed");
    if (request.nick === HUMAN_NICK) throw failure(FAILURE_CODE.invalid, "the nick human is reserved for people");
    const agent = request.agent;
    if (!AGENT_HARNESS.test(agent.harness) || !AGENT_SESSION_ID.test(agent.sessionId)) throw failure(FAILURE_CODE.invalid, "agent.harness or agent.sessionId is malformed");
    if (request.sessionKey !== `${agent.harness}:${agent.sessionId}`) throw failure(FAILURE_CODE.invalid, "sessionKey is not agent.harness, a colon and agent.sessionId");
    for (const [field, pattern] of AGENT_OPTIONAL) {
      if (agent[field] !== "" && !pattern.test(agent[field])) throw failure(FAILURE_CODE.invalid, `agent.${field} is malformed`);
    }
    const owner = caller.account.id;
    const room = this.openRoom(request.room, owner);
    let member = room.members.find((candidate) => candidate.kind === ParticipantKind.Agent && candidate.owner === owner && candidate.sessionKey === request.sessionKey);
    this.admit(room, member);
    if (room.members.some((candidate) => candidate !== member && candidate.owner === owner && candidate.nick === request.nick)) {
      throw failure(FAILURE_CODE.conflict, "another participant of this account uses the nick in this room");
    }
    if (member === undefined) {
      member = {
        kind: ParticipantKind.Agent, owner, nick: request.nick, sessionKey: request.sessionKey, agent, about: request.about, accept: request.accept,
        active: true, activity: Activity.Unknown, lastSeenAt: undefined, mark: room.lastSeq, outcomes: new Map(), sent: [],
      };
      room.members.push(member);
    } else {
      member.nick = request.nick;
      member.agent = agent;
      member.about = request.about;
      member.accept = request.accept;
      member.active = true;
    }
    member.lastSeenAt = this.scheduler.now();
    if (request.topic !== undefined) this.setTopic(room, member, request.topic);
    return new AttachResult(this.info(room), this.view(member), member.mark, this.activeRoster(room));
  }

  private detach(caller: Caller, request: DetachRequest): Ack {
    if ((request.sessionKey === undefined) === (request.handle === undefined)) throw failure(FAILURE_CODE.invalid, "exactly one of sessionKey and handle is required");
    if (request.sessionKey !== undefined && caller.browser) throw failure(FAILURE_CODE.invalid, "sessionKey needs a bearer token");
    const room = this.readable(caller, request.room);
    const owner = caller.account.id;
    let target: Member | undefined;
    if (request.sessionKey !== undefined) {
      target = room.members.find((member) => member.active && member.kind === ParticipantKind.Agent && member.owner === owner && member.sessionKey === request.sessionKey);
    } else {
      target = room.members.find((member) => member.active && handleOf(member) === request.handle);
      if (target !== undefined && target.owner !== owner && !this.isAdministrator(caller)) throw failure(FAILURE_CODE.forbidden, "the participant is not of this account");
    }
    if (target === undefined) throw failure(FAILURE_CODE.notFound, "no such active participant");
    this.depart(room, target);
    return new Ack(true);
  }

  private outlook(sender: Member, recipient: Member): Outlook {
    if (recipient.kind === ParticipantKind.Human) return this.presence(recipient) === Presence.Online ? Outlook.Present : Outlook.Away;
    if (recipient.accept === Accept.Own && recipient.owner !== sender.owner) return Outlook.NotAccepting;
    if (this.presence(recipient) === Presence.Away) return Outlook.Away;
    switch (recipient.activity) {
      case Activity.Busy: return Outlook.Busy;
      case Activity.Idle: return Outlook.Idle;
      case Activity.BlockedOnUser: return Outlook.BlockedOnUser;
      case Activity.IdleNoWake:
      case Activity.Unknown: return Outlook.IdleNoWake;
    }
  }

  /** `post` and `say`: the stored result first, then the checks of a new message (design, section 5.5). */
  private store(room: Room, sender: Member, to: string[], body: string, replyTo: number | undefined, requestId: string): PostResult {
    if (requestId === "") throw failure(FAILURE_CODE.invalid, "requestId is required");
    const earlier = sender.outcomes.get(requestId);
    if (earlier !== undefined) return earlier.with({ replayed: true });
    if (room.archivedAt !== undefined) throw failure(FAILURE_CODE.conflict, ROOM_ARCHIVED);
    if (!sender.active) throw failure(FAILURE_CODE.forbidden, "the sender is not an active participant of the room");
    if (body === "") throw failure(FAILURE_CODE.invalid, "the body is empty");
    if (Buffer.byteLength(body, "utf8") > LIMITS.bodyBytes) throw failure(FAILURE_CODE.tooLarge, "the body exceeds 8 KiB");
    if (to.length > LIMITS.recipients) throw failure(FAILURE_CODE.tooLarge, "more than 16 recipients");
    if (new Set(to).size !== to.length) throw failure(FAILURE_CODE.invalid, "a recipient is named twice");
    const recipients: Member[] = [];
    for (const handle of to) {
      const recipient = room.members.find((member) => member.active && handleOf(member) === handle);
      if (recipient === undefined) throw failure(FAILURE_CODE.notFound, `${handle} is not an active participant of the room`);
      if (recipient === sender) throw failure(FAILURE_CODE.invalid, "a participant cannot address itself");
      recipients.push(recipient);
    }
    if (replyTo !== undefined) {
      const target = room.messages.find((stored) => stored.message.seq === replyTo);
      if (target === undefined || !this.visible(target, sender.owner, false)) throw failure(FAILURE_CODE.invalid, "replyTo is not a message the sender's account may see");
    }
    const now = this.scheduler.now();
    sender.sent = sender.sent.filter((sent) => now - sent.at < LIMITS.postWindowMs);
    if (sender.sent.some((sent) => sent.body === body)) throw failure(FAILURE_CODE.rateLimited, "the same body was posted within 60 s");
    if (sender.sent.length >= LIMITS.postsPerWindow) throw failure(FAILURE_CODE.rateLimited, "more than 20 posts within 60 s");
    const addressed = to.length > 0 ? recipients : room.members.filter((member) => member.active && member !== sender);
    const outlooks = addressed.map((recipient) => new RecipientOutlook(handleOf(recipient), this.outlook(sender, recipient)));
    const stored = this.append(room, MessageKind.Chat, sender, sender.owner, undefined, recipients, body, replyTo);
    const result = new PostResult(stored.message.seq, stored.message.createdAt, outlooks, false);
    sender.outcomes.set(requestId, result);
    sender.sent.push({ at: now, body });
    return result;
  }

  private post(caller: Caller, request: PostRequest): PostResult {
    const room = this.memberRoom(caller, request.room);
    const sender = room.members.find((member) => member.kind === ParticipantKind.Agent && member.owner === caller.account.id && member.sessionKey === request.sessionKey);
    if (sender === undefined) throw failure(FAILURE_CODE.forbidden, "this session is not a participant of the room");
    return this.store(room, sender, request.to, request.body, request.replyTo, request.requestId);
  }

  private say(caller: Caller, request: SayRequest): PostResult {
    const room = this.memberRoom(caller, request.room);
    const sender = this.person(room, caller.account.id);
    if (sender === undefined) throw failure(FAILURE_CODE.forbidden, "the person has not joined the room");
    return this.store(room, sender, request.to, request.body, request.replyTo, request.requestId);
  }

  /** Steps 1 and 2 of the cursor rule of `pull` (design, section 7.3). */
  private read(room: Room, member: Member, after: number, limit: number): PullResult {
    const head = room.lastSeq;
    member.mark = Math.max(member.mark, Math.min(after, head));
    const deliverable = room.messages.filter((stored) => stored.message.seq > after && this.deliverable(stored, member));
    const kept = deliverable.slice(Math.max(0, deliverable.length - limit));
    return new PullResult(kept.map((stored) => stored.message), deliverable.length - kept.length, head);
  }

  private finish(room: Room, waiter: Waiter, answer: PullResult): void {
    room.waiters.delete(waiter);
    this.scheduler.clearTimeout(waiter.timer);
    waiter.settle(answer);
  }

  private pull(caller: Caller, request: PullRequest, signal: AbortSignal): PullResult | Promise<PullResult> {
    const room = this.memberRoom(caller, request.room);
    const member = room.members.find((candidate) => candidate.active && candidate.kind === ParticipantKind.Agent && candidate.owner === caller.account.id && candidate.sessionKey === request.sessionKey);
    if (member === undefined) throw failure(FAILURE_CODE.forbidden, "this session is not a participant of the room");
    if (!integerIn(request.limit, 1, LIMITS.pullLimit)) throw failure(FAILURE_CODE.invalid, "limit must be 1..50");
    if (!integerIn(request.waitMs, 0, LIMITS.pullWaitMs)) throw failure(FAILURE_CODE.invalid, "waitMs must be 0..25000");
    if (!integerIn(request.after, 0, I32_MAX)) throw failure(FAILURE_CODE.invalid, "after must not be negative");
    member.activity = request.activity;
    member.lastSeenAt = this.scheduler.now();
    const answer = this.read(room, member, request.after, request.limit);
    if (answer.messages.length > 0 || request.waitMs === 0) return answer;
    return new Promise<PullResult>((settle, fail) => {
      const withdraw = (): void => {
        if (!room.waiters.delete(waiter)) return;
        this.scheduler.clearTimeout(waiter.timer);
        fail(failure(CLIENT_CODE.aborted, "the request was cancelled"));
      };
      const waiter: Waiter = {
        member, after: request.after, limit: request.limit, timer: null,
        settle: (result) => { signal.removeEventListener("abort", withdraw); settle(result); },
        fail: (error) => { signal.removeEventListener("abort", withdraw); fail(error); },
      };
      waiter.timer = this.scheduler.setTimeout(() => {
        if (room.waiters.has(waiter)) this.finish(room, waiter, this.read(room, member, request.after, request.limit));
      }, request.waitMs);
      room.waiters.add(waiter);
      signal.addEventListener("abort", withdraw, { once: true });
    });
  }

  private history(caller: Caller, request: HistoryRequest): HistoryResult {
    const room = this.readable(caller, request.room);
    const othersDirect = this.othersDirect(caller, request.othersDirect);
    if (request.before !== undefined && request.after !== undefined) throw failure(FAILURE_CODE.invalid, "at most one of before and after");
    if (!integerIn(request.limit, 1, LIMITS.historyLimit)) throw failure(FAILURE_CODE.invalid, "limit must be 1..100");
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
    const room = this.readable(caller, request.room);
    return new RosterResult(this.info(room), room.members.map((member) => this.view(member)));
  }

  private join(caller: Caller, request: JoinRequest): JoinResult {
    const owner = caller.account.id;
    const room = this.openRoom(request.room, owner);
    let person = this.person(room, owner);
    this.admit(room, person);
    if (person === undefined) {
      person = {
        kind: ParticipantKind.Human, owner, nick: HUMAN_NICK, sessionKey: undefined, agent: undefined, about: request.about, accept: Accept.Room,
        active: true, activity: Activity.Unknown, lastSeenAt: undefined, mark: room.lastSeq, outcomes: new Map(), sent: [],
      };
      room.members.push(person);
    } else {
      person.about = request.about;
      person.active = true;
    }
    if (request.topic !== undefined) this.setTopic(room, person, request.topic);
    return new JoinResult(this.info(room), this.view(person), person.mark, this.activeRoster(room));
  }

  private leave(caller: Caller, request: LeaveRequest): Ack {
    const room = this.memberRoom(caller, request.room);
    const person = this.person(room, caller.account.id);
    if (person === undefined || !person.active) throw failure(FAILURE_CODE.notFound, "the person has not joined the room");
    this.depart(room, person);
    return new Ack(true);
  }

  private readMark(caller: Caller, request: MarkReadRequest): MarkReadResult {
    const room = this.memberRoom(caller, request.room);
    const person = this.person(room, caller.account.id);
    if (person === undefined || !person.active) throw failure(FAILURE_CODE.forbidden, "the person has not joined the room");
    if (!integerIn(request.seq, 0, I32_MAX)) throw failure(FAILURE_CODE.invalid, "seq must not be negative");
    person.mark = Math.max(person.mark, Math.min(request.seq, room.lastSeq));
    return new MarkReadResult(room.id, person.mark);
  }

  private archive(caller: Caller, request: ArchiveRequest): ArchiveResult {
    if (!this.isAdministrator(caller)) throw failure(FAILURE_CODE.forbidden, "only an administrator archives a room");
    const room = this.readable(caller, request.room);
    const administrator = caller.account.id;
    if (request.archived) {
      if (room.archivedAt !== undefined) throw failure(FAILURE_CODE.conflict, ROOM_ARCHIVED);
      room.archivedAt = this.now();
      room.archivedBy = administrator;
      for (const member of room.members) if (member.active) this.depart(room, member);
      this.append(room, MessageKind.System, undefined, administrator, SystemEvent.Archived, [], "", undefined);
    } else {
      if (room.archivedAt === undefined) throw failure(FAILURE_CODE.conflict, "room is not archived");
      room.archivedAt = undefined;
      room.archivedBy = undefined;
      this.append(room, MessageKind.System, undefined, administrator, SystemEvent.Unarchived, [], "", undefined);
    }
    return new ArchiveResult(this.info(room));
  }

  private search(caller: Caller, request: SearchRequest): SearchResult {
    if (request.query.trim() === "" || request.query.length > LIMITS.queryUnits) throw failure(FAILURE_CODE.invalid, "the query must have 1..2048 UTF-16 units");
    if (!integerIn(request.limit, 1, LIMITS.searchLimit) || !integerIn(request.offset, 0, I32_MAX)) throw failure(FAILURE_CODE.invalid, "limit must be 1..50 and offset not negative");
    const othersDirect = this.othersDirect(caller, request.othersDirect);
    const modes = request.direct === true ? this.config.directModes : this.config.modes;
    if (!modes.includes(request.mode)) throw failure(FAILURE_CODE.unavailable, SEMANTIC_NOT_CONFIGURED);
    const account = caller.account.id;
    const named = request.room === undefined ? undefined : this.readable(caller, request.room);
    const scope = (named === undefined ? [...this.rooms.values()].filter((room) => this.isMember(room, account)) : [named])
      .filter((room) => request.includeArchived || room.archivedAt === undefined);
    if (scope.length > LIMITS.searchRooms) throw failure(FAILURE_CODE.invalid, "more than 512 rooms in scope; name a room");
    const terms = request.query.toLowerCase().split(/\s+/).filter((term) => term !== "");
    const matches = scope.flatMap((room) => room.messages)
      .filter((stored) => stored.message.kind === MessageKind.Chat && this.visible(stored, account, othersDirect))
      .filter((stored) => request.direct === undefined || request.direct === (stored.message.to.length > 0))
      .filter((stored) => request.sender === undefined || stored.owner === request.sender)
      .filter((stored) => terms.every((term) => stored.message.body.toLowerCase().includes(term)))
      .reverse();
    const hits = matches.slice(request.offset, request.offset + request.limit)
      .map((stored) => new SearchHit(stored.message, 0, stored.message.body.length, 1));
    return new SearchResult(hits, request.mode, COUNT_SCOPE, BigInt(matches.length), undefined, 0n);
  }
}
