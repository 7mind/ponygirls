/**
 * A hand-written in-memory Blabber service behind the client contract, for
 * tests. It follows `blabber/models/current.baboon` and sections 5.2 and 5.3
 * of the design draft; `tests/client-contract.ts` is what keeps it and the
 * HTTP client against the real server equivalent.
 *
 * The failure codes are this model's choice where the contract names none.
 */
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Ack } from "@ponygirls/blabber-api/blabber/api/Ack.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import type { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import type { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { AttachResult } from "@ponygirls/blabber-api/blabber/api/AttachResult.js";
import type { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import type { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { HistoryResult } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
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
import { RoomInfo } from "@ponygirls/blabber-api/blabber/api/RoomInfo.js";
import type { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { RosterResult } from "@ponygirls/blabber-api/blabber/api/RosterResult.js";
import { VersionInfo } from "@ponygirls/blabber-api/blabber/api/VersionInfo.js";
import { BlabberFailure, CLIENT_CODE, PROTOCOL_VERSION, type BlabberClient } from "../../src/client.ts";
import type { Scheduler } from "../../src/timing.ts";

const ROOM_ID = /^[a-z0-9][a-z0-9._-]{0,62}$/;
const NICK = /^[a-z0-9][a-z0-9._-]{0,63}$/;
/** The server's patterns for the self-reported identification; the first four may also be empty. */
const AGENT_OPTIONAL: ReadonlyArray<["username" | "hostname" | "model" | "effort", RegExp]> = [
  ["username", /^[A-Za-z0-9._@-]{1,64}$/], ["hostname", /^[A-Za-z0-9.-]{1,253}$/], ["model", /^[A-Za-z0-9._:/@+-]{1,200}$/], ["effort", /^[a-z0-9-]{1,16}$/],
];
const AGENT_HARNESS = /^[a-z0-9-]{1,16}$/;
const AGENT_SESSION_ID = /^[A-Za-z0-9._-]{1,128}$/;
const BODY_MAX_BYTES = 8 * 1024;
const RECIPIENTS_MAX = 16;
const PARTICIPANTS_MAX = 64;
const PULL_LIMIT_MAX = 50;
const PULL_WAIT_MAX_MS = 25_000;
const RETENTION_DAYS = 30;
const I32_MAX = 2 ** 31 - 1;

interface Member {
  owner: string;
  nick: string;
  sessionKey: string;
  agent: AgentInfo;
  about: string;
  accept: Accept;
  presence: Presence;
  activity: Activity;
  lastSeenAt: string | undefined;
  ackedSeq: number;
  outcomes: Map<string, PostResult>;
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
  members: Member[];
  messages: Message[];
  waiters: Set<Waiter>;
}

export type Operation = "versions" | "attach" | "detach" | "post" | "pull" | "history" | "roster";

export interface LoggedCall {
  operation: Operation;
  owner: string;
  request: unknown;
}

function failure(code: string, message: string): BlabberFailure {
  return new BlabberFailure(code, message, null, null);
}

function handleOf(member: Member): string {
  return `${member.owner}/${member.nick}`;
}

export class MemoryBlabber {
  private readonly scheduler: Scheduler;
  private readonly rooms = new Map<string, Room>();
  /** Versions `GET /api/versions` lists. */
  supported: string[] = [PROTOCOL_VERSION];
  /** Consulted before every operation; a returned failure is thrown instead of running it. */
  fault: (operation: Operation, owner: string) => BlabberFailure | null = () => null;
  /** Every operation that reached the service, in order. */
  readonly log: LoggedCall[] = [];

  constructor(scheduler: Scheduler) {
    this.scheduler = scheduler;
  }

  /** Long polls that are waiting now. */
  waiting(): number {
    let count = 0;
    for (const room of this.rooms.values()) count += room.waiters.size;
    return count;
  }

  /** Marks a participant as not seen within the presence window. */
  markAway(roomId: string, handle: string): void {
    const member = this.rooms.get(roomId)?.members.find((candidate) => handleOf(candidate) === handle);
    if (member === undefined) throw new Error(`no participant ${handle} in ${roomId}`);
    member.presence = Presence.Away;
  }

  client(owner: string): BlabberClient {
    const enter = <Q, R>(operation: Operation, work: (request: Q, signal: AbortSignal) => R | Promise<R>) =>
      async (request: Q, signal: AbortSignal): Promise<R> => {
        if (signal.aborted) throw failure(CLIENT_CODE.aborted, "the request was cancelled");
        this.log.push({ operation, owner, request });
        const injected = this.fault(operation, owner);
        if (injected !== null) throw injected;
        return work(request, signal);
      };
    return {
      versions: (signal) => enter<undefined, VersionInfo>("versions", () => new VersionInfo(PROTOCOL_VERSION, PROTOCOL_VERSION, [...this.supported]))(undefined, signal),
      attach: enter("attach", (request: AttachRequest) => this.attach(owner, request)),
      detach: enter("detach", (request: DetachRequest) => this.detach(owner, request)),
      post: enter("post", (request: PostRequest) => this.post(owner, request)),
      pull: enter("pull", (request: PullRequest, signal) => this.pull(owner, request, signal)),
      history: enter("history", (request: HistoryRequest) => this.history(owner, request)),
      roster: enter("roster", (request: RosterRequest) => this.roster(owner, request)),
    };
  }

  private now(): string {
    return new Date(this.scheduler.now()).toISOString();
  }

  private info(room: Room): RoomInfo {
    return new RoomInfo(room.id, room.topic, RETENTION_DAYS, room.lastSeq, room.createdBy, room.createdAt);
  }

  private view(member: Member): Participant {
    return new Participant(handleOf(member), member.owner, member.nick, ParticipantKind.Agent, member.agent, member.about,
      member.presence, member.activity, member.accept, member.lastSeenAt, member.ackedSeq);
  }

  private room(id: string): Room {
    const room = this.rooms.get(id);
    if (room === undefined) throw failure("not-found", "no such room");
    return room;
  }

  /** The caller's active participant for a session key. */
  private member(room: Room, owner: string, sessionKey: string): Member {
    const member = room.members.find((candidate) => candidate.owner === owner && candidate.sessionKey === sessionKey && candidate.presence !== Presence.Left);
    if (member === undefined) throw failure("forbidden", "this session is not a participant of the room");
    return member;
  }

  private requireAccount(room: Room, owner: string): void {
    if (!room.members.some((candidate) => candidate.owner === owner && candidate.presence !== Presence.Left)) {
      throw failure("forbidden", "this account has no participant in the room");
    }
  }

  private append(room: Room, kind: MessageKind, sender: Member, to: string[], body: string, replyTo: number | undefined): Message {
    if (room.lastSeq >= I32_MAX) throw failure("conflict", "the room's sequence is exhausted");
    room.lastSeq += 1;
    // The sender's identification as it is now; a later attach does not change messages already posted.
    const message = new Message(room.id, room.lastSeq, kind, handleOf(sender), sender.agent, to, body, replyTo, this.now());
    room.messages.push(message);
    for (const waiter of [...room.waiters]) {
      const visible = this.visible(room, waiter.member, waiter.after);
      if (visible.length > 0) this.finish(room, waiter, visible);
    }
    return message;
  }

  private attach(owner: string, request: AttachRequest): AttachResult {
    if (!ROOM_ID.test(request.room)) throw failure("invalid-id", "the room id is malformed");
    if (!NICK.test(request.nick)) throw failure("invalid-id", "the nick is malformed");
    const agent = request.agent;
    if (!AGENT_HARNESS.test(agent.harness) || !AGENT_SESSION_ID.test(agent.sessionId)) throw failure("bad-envelope", "agent.harness or agent.sessionId is malformed");
    if (request.sessionKey !== `${agent.harness}:${agent.sessionId}`) throw failure("bad-envelope", "sessionKey is not agent.harness, a colon and agent.sessionId");
    for (const [field, pattern] of AGENT_OPTIONAL) {
      if (agent[field] !== "" && !pattern.test(agent[field])) throw failure("bad-envelope", `agent.${field} is malformed`);
    }
    let room = this.rooms.get(request.room);
    if (room === undefined) {
      room = { id: request.room, topic: "", createdBy: owner, createdAt: this.now(), lastSeq: 0, members: [], messages: [], waiters: new Set() };
      this.rooms.set(room.id, room);
    }
    let member = room.members.find((candidate) => candidate.owner === owner && candidate.sessionKey === request.sessionKey);
    if (room.members.some((candidate) => candidate !== member && candidate.owner === owner && candidate.nick === request.nick)) {
      throw failure("conflict", "another session of this account uses the nick in this room");
    }
    if (member === undefined) {
      if (room.members.filter((candidate) => candidate.presence !== Presence.Left).length >= PARTICIPANTS_MAX) throw failure("conflict", "the room is full");
      member = {
        owner, nick: request.nick, sessionKey: request.sessionKey, agent, about: request.about, accept: request.accept,
        presence: Presence.Online, activity: Activity.Unknown, lastSeenAt: undefined, ackedSeq: room.lastSeq, outcomes: new Map(),
      };
      room.members.push(member);
    } else {
      member.nick = request.nick;
      member.agent = agent;
      member.about = request.about;
      member.accept = request.accept;
      member.presence = Presence.Online;
    }
    member.lastSeenAt = this.now();
    if (request.topic !== undefined) {
      room.topic = request.topic;
      this.append(room, MessageKind.System, member, [], `topic: ${request.topic}`, undefined);
    }
    const roster = room.members.filter((candidate) => candidate.presence !== Presence.Left).map((candidate) => this.view(candidate));
    return new AttachResult(this.info(room), this.view(member), member.ackedSeq, roster);
  }

  private detach(owner: string, request: DetachRequest): Ack {
    if ((request.sessionKey === undefined) === (request.handle === undefined)) throw failure("bad-envelope", "exactly one of sessionKey and handle is required");
    const room = this.room(request.room);
    const member = room.members.find((candidate) => candidate.owner === owner && candidate.presence !== Presence.Left &&
      (request.sessionKey !== undefined ? candidate.sessionKey === request.sessionKey : handleOf(candidate) === request.handle));
    if (member === undefined) throw failure("not-found", "no such participant of this account");
    member.presence = Presence.Left;
    for (const waiter of [...room.waiters]) {
      if (waiter.member !== member) continue;
      room.waiters.delete(waiter);
      this.scheduler.clearTimeout(waiter.timer);
      waiter.fail(failure("forbidden", "this session is not a participant of the room"));
    }
    return new Ack(true);
  }

  private outlook(sender: Member, recipient: Member): Outlook {
    if (recipient.accept === Accept.Own && recipient.owner !== sender.owner) return Outlook.NotAccepting;
    if (recipient.presence === Presence.Away) return Outlook.Away;
    switch (recipient.activity) {
      case Activity.Busy: return Outlook.Busy;
      case Activity.Idle: return Outlook.Idle;
      case Activity.BlockedOnUser: return Outlook.BlockedOnUser;
      case Activity.IdleNoWake:
      case Activity.Unknown: return Outlook.IdleNoWake;
    }
  }

  private post(owner: string, request: PostRequest): PostResult {
    const room = this.room(request.room);
    const sender = this.member(room, owner, request.sessionKey);
    if (request.requestId === "") throw failure("bad-envelope", "requestId is required");
    const earlier = sender.outcomes.get(request.requestId);
    if (earlier !== undefined) return earlier.with({ replayed: true });
    if (request.body === "") throw failure("bad-envelope", "the body is empty");
    if (Buffer.byteLength(request.body, "utf8") > BODY_MAX_BYTES) throw failure("too-large", "the body exceeds 8 KiB");
    if (request.to.length > RECIPIENTS_MAX) throw failure("too-large", "more than 16 recipients");
    const active = room.members.filter((candidate) => candidate.presence !== Presence.Left);
    const recipients = request.to.map((handle) => active.find((candidate) => handleOf(candidate) === handle));
    if (recipients.some((recipient) => recipient === undefined)) {
      throw failure("not-found", `unknown recipient; the room has ${active.map(handleOf).join(", ")}`);
    }
    const addressed = request.to.length > 0 ? recipients.filter((recipient) => recipient !== undefined) : active.filter((candidate) => candidate !== sender);
    const outlooks = addressed.map((recipient) => new RecipientOutlook(handleOf(recipient), this.outlook(sender, recipient)));
    const message = this.append(room, MessageKind.Chat, sender, [...request.to], request.body, request.replyTo);
    const result = new PostResult(message.seq, message.createdAt, outlooks, false);
    sender.outcomes.set(request.requestId, result);
    return result;
  }

  /** The messages `member` receives above `after`: room messages and direct ones to it, not its own, within its accept policy. */
  private visible(room: Room, member: Member, after: number): Message[] {
    const handle = handleOf(member);
    return room.messages.filter((message) => {
      if (message.seq <= after || message.sender === handle) return false;
      if (message.to.length > 0 && !message.to.includes(handle)) return false;
      return member.accept === Accept.Room || message.sender.startsWith(`${member.owner}/`);
    });
  }

  private finish(room: Room, waiter: Waiter, visible: Message[]): void {
    room.waiters.delete(waiter);
    this.scheduler.clearTimeout(waiter.timer);
    waiter.settle(this.result(room, visible, waiter.limit, waiter.after));
  }

  private result(room: Room, visible: Message[], limit: number, after: number): PullResult {
    const kept = visible.slice(Math.max(0, visible.length - limit));
    return new PullResult(kept, visible.length - kept.length, Math.max(after, room.lastSeq));
  }

  private pull(owner: string, request: PullRequest, signal: AbortSignal): PullResult | Promise<PullResult> {
    const room = this.room(request.room);
    const member = this.member(room, owner, request.sessionKey);
    if (!Number.isInteger(request.limit) || request.limit < 1 || request.limit > PULL_LIMIT_MAX) throw failure("bad-envelope", "limit must be 1..50");
    if (!Number.isInteger(request.waitMs) || request.waitMs < 0 || request.waitMs > PULL_WAIT_MAX_MS) throw failure("bad-envelope", "waitMs must be 0..25000");
    if (!Number.isInteger(request.after) || request.after < 0) throw failure("bad-envelope", "after must not be negative");
    member.ackedSeq = Math.max(member.ackedSeq, Math.min(request.after, room.lastSeq));
    member.activity = request.activity;
    member.presence = Presence.Online;
    member.lastSeenAt = this.now();
    const visible = this.visible(room, member, request.after);
    if (visible.length > 0 || request.waitMs === 0) return this.result(room, visible, request.limit, request.after);
    return new Promise<PullResult>((settle, fail) => {
      const waiter: Waiter = { member, after: request.after, limit: request.limit, settle, fail, timer: null };
      const withdraw = (): void => {
        if (!room.waiters.delete(waiter)) return;
        this.scheduler.clearTimeout(waiter.timer);
        fail(failure(CLIENT_CODE.aborted, "the request was cancelled"));
      };
      waiter.timer = this.scheduler.setTimeout(() => {
        if (!room.waiters.delete(waiter)) return;
        signal.removeEventListener("abort", withdraw);
        settle(this.result(room, [], request.limit, request.after));
      }, request.waitMs);
      room.waiters.add(waiter);
      signal.addEventListener("abort", withdraw, { once: true });
    });
  }

  private history(owner: string, request: HistoryRequest): HistoryResult {
    const room = this.room(request.room);
    this.requireAccount(room, owner);
    if (!Number.isInteger(request.limit) || request.limit < 1 || request.limit > PULL_LIMIT_MAX) throw failure("bad-envelope", "limit must be 1..50");
    const before = request.before === undefined ? room.lastSeq + 1 : request.before;
    const own = `${owner}/`;
    const visible = room.messages.filter((message) => message.seq < before &&
      (message.to.length === 0 || message.sender.startsWith(own) || message.to.some((handle) => handle.startsWith(own))));
    return new HistoryResult(visible.slice(Math.max(0, visible.length - request.limit)));
  }

  private roster(owner: string, request: RosterRequest): RosterResult {
    const room = this.room(request.room);
    this.requireAccount(room, owner);
    return new RosterResult(this.info(room), room.members.map((candidate) => this.view(candidate)));
  }
}
