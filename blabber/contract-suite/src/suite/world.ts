/**
 * What a run of the contract suite needs from the service under test, and the helpers its cases share.
 *
 * A world declares its capabilities once, in a `WorldProfile`; a case that needs a capability is registered only for
 * a profile that has it, so no case passes without exercising what its name says. Each case opens a world of its own
 * and uses rooms and session keys of its own, so a persistent server can be reused between cases and runs. Bodies
 * differ within a case, and no case posts more than the declared posts per minute per participant except the cases
 * of that limit.
 */
import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";
import test from "node:test";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import type { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import type { AttachResult } from "@ponygirls/blabber-api/blabber/api/AttachResult.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import type { HistoryResult } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import type { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import type { JoinResult } from "@ponygirls/blabber-api/blabber/api/JoinResult.js";
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import type { Participant } from "@ponygirls/blabber-api/blabber/api/Participant.js";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import type { PostResult } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import type { PullResult } from "@ponygirls/blabber-api/blabber/api/PullResult.js";
import type { RoomEntry } from "@ponygirls/blabber-api/blabber/api/RoomEntry.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { BlabberFailure, CLIENT_CODE, FAILURE_STATUS, type FailureReason, isFailureCode, type OthersDirectPolicy, type PersonClient, type SessionClient } from "../client.ts";
import type { ServiceLimits } from "../limits.ts";
import type { LiveClient } from "../live.ts";

/** Accounts with a login: three ordinary people and an administrator of the service. All are of type `human`. */
export type PersonAccount = "first" | "second" | "third" | "administrator";
/** `service`: an account of type `agent`, with bearer tokens and no login. */
export type ContractAccount = PersonAccount | "service";

/** The capabilities of a world, declared once; README.md says what each registers. */
export interface WorldProfile {
  /** The service's clock is the world's (`ContractWorld.clock`). Without it time is real and no case waits for it. */
  controlsTime: boolean;
  /** The world can tell how many long polls wait at the service (`ContractWorld.pulls`), and when a live socket has
   * settled (`LiveClient.settled`). */
  observesPulls: boolean;
  /**
   * The world can tell when a live socket has settled (`LiveClient.settled`) without observing the service's waiting pulls:
   * a world over a real server, through barriers of its own. Absent: only as `observesPulls` says.
   */
  settlesLive?: boolean;
  /** Whether the service lets an administrator on a browser session read direct messages between other accounts. */
  othersDirect: OthersDirectPolicy;
  /** The search unit is built in the service. */
  searchBuilt: boolean;
  /**
   * The service serves Semantic and Hybrid search (for room and direct messages) through an embedding endpoint with the
   * scripted vectors of `embedding/scripted.ts`, which the world controls (`ContractWorld.index`). Absent: false.
   */
  scriptedEmbedding?: boolean;
  /** The service has the live socket: over `wire` its route, with `browsers` a browser's socket (`ContractBrowser.live`). */
  liveSocket: boolean;
  /** Raw HTTP access to the service (`ContractWorld.wire`). */
  rawHttp: boolean;
  /** The world can move a room's head (`ContractWorld.heads`). */
  setsHeads: boolean;
  /** The world can sign people in: browser sessions of a person and of an administrator (`ContractWorld.browser`, `WireAccess.session`). */
  browsers: boolean;
  /** The service's configured limits. */
  limits: ServiceLimits;
}

/** What a case may require of a profile. */
export type Capability = "clock" | "pulls" | "settles" | "search" | "embedding" | "wire" | "heads" | "browsers" | "live";

function provides(profile: WorldProfile, capability: Capability): boolean {
  switch (capability) {
    case "clock": return profile.controlsTime;
    case "pulls": return profile.observesPulls;
    case "settles": return profile.observesPulls || profile.settlesLive === true;
    case "search": return profile.searchBuilt;
    case "embedding": return profile.searchBuilt && profile.scriptedEmbedding === true;
    case "wire": return profile.rawHttp;
    case "heads": return profile.setsHeads;
    case "browsers": return profile.browsers;
    case "live": return profile.liveSocket;
  }
}

export interface ContractBrowser {
  /**
   * A password login of `account` in this browser, which ends the session the browser held before. The result is
   * a tab that read `whoami` after the login and sends that actor; an earlier tab of this browser keeps the actor it
   * read and sends the browser's cookie, which is now the new session's.
   */
  signIn(account: PersonAccount): Promise<PersonClient>;
  /**
   * A live socket of this browser as a page of the service opens it: the service's own origin and the browser's cookie
   * (no credential before a sign-in), no actor header. In a world that observes pulls its `settled` works. Only a world
   * whose profile declares `liveSocket` serves it.
   */
  live(): Promise<LiveClient>;
  /**
   * Fixture of the account system: the account signed in in this browser is promoted to administrator, demoted, or
   * disabled (none of its credentials authenticates any more), now, as the accounts unit will change an account and tell
   * its live sockets. Only a world whose profile declares `liveSocket` serves it.
   */
  changeAccount(change: AccountChange): Promise<void>;
}

/** A change of an account: its role, or its being disabled. */
export type AccountChange = "promote" | "demote" | "disable";

export interface ContractClock {
  /** Moves the service's clock forward by `ms` and lets everything that falls due run. */
  advance(ms: number): Promise<void>;
}

export interface PullObserver {
  /** Long polls that wait at the service now. */
  waiting(): number;
  /** Resolves once at least `count` long polls wait at the service; fails when they never arrive. */
  armed(count: number): Promise<void>;
  /** Resolves once no long poll waits at the service; fails when one stays. */
  drained(): Promise<void>;
}

export interface WireAccess {
  /** Scheme, host and port of the service. */
  origin: string;
  /** A bearer token of the account. */
  token(account: ContractAccount): string;
  /** A browser session of the account: the `Cookie` header and the account's actor. */
  session(account: PersonAccount): Promise<{ cookie: string; actor: string }>;
}

export interface HeadSetter {
  /** Moves the head of an existing room forward to `head`, as if that many messages had been posted. */
  setHead(room: string, head: number): void;
}

/** A hold of the embedding of every message whose body contains its marker. */
export interface IndexHold {
  /** Resolves once a held message has reached the indexer, which now waits for the release to embed it. */
  arrived(): Promise<void>;
  /** The held messages are embedded from now on, as any other. */
  release(): void;
}

/** The world's view of the service's indexing for semantic search, over the scripted vectors. */
export interface IndexControl {
  /**
   * Resolves once every message posted in `room` before the call and not held is embedded. `room` is a room of
   * `meaningRoom` (`suite/meaning.ts`), whose id sorts before every other case's room; `reader`, an account of a session
   * in it, for which nothing of the room may be pending then: a world that cannot tell otherwise fails here, naming the
   * cause.
   */
  settled(room: string, reader: ContractAccount): Promise<void>;
  /** Keeps every message whose body contains `marker` and that is not embedded yet unembedded until the hold is released. */
  hold(marker: string): IndexHold;
}

export interface ContractWorld {
  token(account: ContractAccount): SessionClient;
  /** A browser with no session. */
  browser(): ContractBrowser;
  /** Present exactly when the profile controls time. */
  readonly clock: ContractClock | undefined;
  /** Present exactly when the profile observes pulls. */
  readonly pulls: PullObserver | undefined;
  /** Present exactly when the profile has raw HTTP access. */
  readonly wire: WireAccess | undefined;
  /** Present exactly when the profile sets heads. */
  readonly heads: HeadSetter | undefined;
  /** Present exactly when the profile declares `scriptedEmbedding`. */
  readonly index?: IndexControl;
  close(): Promise<void>;
}

/** A case: its world, a room of its own, and the profile it was registered for. */
export type Case = (world: ContractWorld, room: string, profile: WorldProfile) => Promise<void>;
/** `timeoutMs`: a limit of the case's own instead of the run's limit per case, for a case whose cost is stated with it. */
export type Scenario = (name: string, requires: readonly Capability[], body: Case, timeoutMs?: number) => void;

export function scenarios(label: string, profile: WorldProfile, open: () => Promise<ContractWorld>): Scenario {
  return (name, requires, body, timeoutMs) => {
    if (!requires.every((capability) => provides(profile, capability))) return;
    void test(`${label}: ${name}`, timeoutMs === undefined ? {} : { timeout: timeoutMs }, async () => {
      const world = await open();
      try {
        await body(world, unique("room"), profile);
      } finally {
        await world.close();
      }
    });
  };
}

function present<T>(value: T | undefined, capability: string): T {
  assert.ok(value !== undefined, `the world declares ${capability} and does not provide it`);
  return value;
}

export function clockOf(world: ContractWorld): ContractClock {
  return present(world.clock, "a clock");
}

export function pullsOf(world: ContractWorld): PullObserver {
  return present(world.pulls, "pull observation");
}

export function wireOf(world: ContractWorld): WireAccess {
  return present(world.wire, "raw HTTP access");
}

export function headsOf(world: ContractWorld): HeadSetter {
  return present(world.heads, "head setting");
}

export function indexOf(world: ContractWorld): IndexControl {
  return present(world.index, "scripted embedding");
}

/** A signal that never aborts. */
export const never = new AbortController().signal;
export const HARNESS = "pi";
export const MS_PER_DAY = 86_400_000;
/** The minute of `postsPerMinute`. */
export const RATE_WINDOW_MS = 60_000;
/** ISO-8601 UTC with millisecond precision (the model's header comment). */
const TIMESTAMP = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z$/;

export function unique(prefix: string): string {
  return `${prefix}-${randomBytes(6).toString("hex")}`;
}

export function assertTimestamp(value: string | undefined): void {
  assert.ok(value !== undefined && TIMESTAMP.test(value), `a timestamp with millisecond precision, got ${value}`);
}

/** An agent session of a case: its token client, its session key and the participant attach made. */
export interface Agent {
  client: SessionClient;
  key: string;
  handle: string;
  owner: string;
  attached: AttachResult;
}

/** A tab of a person: its client, the identity it read, and the handle of the account's person. */
export interface Person {
  client: PersonClient;
  identity: Identity;
  handle: string;
}

export function agentInfo(key: string, model: string): AgentInfo {
  return new AgentInfo("tester", "contract-host", HARNESS, key.slice(HARNESS.length + 1), model, "high");
}

export function reported(agent: AgentInfo | undefined): string[] {
  assert.ok(agent !== undefined, "an agent's participant and message carry its identification");
  return [agent.username, agent.hostname, agent.harness, agent.sessionId, agent.model, agent.effort];
}

export function sessionKey(): string {
  return `${HARNESS}:${unique("session")}`;
}

export function attachRequest(room: string, key: string, nick: string, accept: Accept, topic: string | undefined): AttachRequest {
  return new AttachRequest(room, key, agentInfo(key, "provider/model-1"), nick, `${nick} at work`, accept, topic);
}

export async function attachAgent(world: ContractWorld, account: ContractAccount, room: string, nick: string, accept: Accept, topic: string | undefined): Promise<Agent> {
  const client = world.token(account);
  const key = sessionKey();
  const attached = await client.attach(attachRequest(room, key, nick, accept, topic), never);
  return { client, key, handle: attached.participant.handle, owner: attached.participant.owner, attached };
}

export function agent(world: ContractWorld, account: ContractAccount, room: string, nick: string): Promise<Agent> {
  return attachAgent(world, account, room, nick, Accept.Room, undefined);
}

/** Attaches the same session again, as it left or as it is, with the given nick. */
export function reattach(party: Agent, room: string, nick: string): Promise<AttachResult> {
  return party.client.attach(new AttachRequest(room, party.key, agentInfo(party.key, "provider/model-1"), nick, `${nick} again`, Accept.Room, undefined), never);
}

/** A tab of `account` in a browser of its own. */
export async function signIn(world: ContractWorld, account: PersonAccount): Promise<Person> {
  const client = await world.browser().signIn(account);
  const identity = await client.whoami(never);
  return { client, identity, handle: `${identity.userId}/human` };
}

export function join(person: Person, room: string, about: string): Promise<JoinResult> {
  return person.client.join(new JoinRequest(room, about, undefined), never);
}

export async function joined(world: ContractWorld, account: PersonAccount, room: string): Promise<Person> {
  const person = await signIn(world, account);
  await join(person, room, `${account} in the browser`);
  return person;
}

export function post(sender: Agent, room: string, to: string[], body: string, replyTo: number | undefined): Promise<PostResult> {
  return sender.client.post(new PostRequest(room, sender.key, to, body, replyTo, unique("request")), never);
}

export function say(sender: Person, room: string, to: string[], body: string, replyTo: number | undefined): Promise<PostResult> {
  return sender.client.say(new SayRequest(room, to, body, replyTo, unique("request")), never);
}

/** A pull that does not wait. */
export function pullNow(party: Agent, room: string, after: number, limit: number, activity: Activity): Promise<PullResult> {
  return party.client.pull(new PullRequest(room, party.key, after, limit, 0, activity), never);
}

/**
 * A pull that may wait. Its refusal is observed by the case later, after other calls: the promise is marked as
 * handled now, so that a refusal that comes first is not an unhandled rejection; awaiting it still rejects.
 */
export function pullWaiting(party: Agent, room: string, after: number, waitMs: number, activity: Activity, signal: AbortSignal): Promise<PullResult> {
  const pending = party.client.pull(new PullRequest(room, party.key, after, 20, waitMs, activity), signal);
  pending.catch(() => undefined);
  return pending;
}

export interface Reader {
  history(request: HistoryRequest, signal: AbortSignal): Promise<HistoryResult>;
}

/** The newest `limit` messages, without others' direct messages. */
export function newest(reader: Reader, room: string, limit: number): Promise<HistoryResult> {
  return reader.history(new HistoryRequest(room, undefined, undefined, limit, false), never);
}

export function forwards(reader: Reader, room: string, after: number, limit: number): Promise<HistoryResult> {
  return reader.history(new HistoryRequest(room, undefined, after, limit, false), never);
}

export async function head(reader: Reader, room: string): Promise<number> {
  return (await newest(reader, room, 1)).head;
}

export async function rosterOf(client: SessionClient | PersonClient, room: string): Promise<Participant[]> {
  return (await client.roster(new RosterRequest(room), never)).participants;
}

export function find(participants: Participant[], handle: string): Participant {
  const found = participants.find((participant) => participant.handle === handle);
  assert.ok(found !== undefined, `${handle} is in the roster`);
  return found;
}

export function presenceOf(participants: Participant[], handle: string): Presence {
  return find(participants, handle).presence;
}

export async function entryOf(client: SessionClient | PersonClient, room: string): Promise<RoomEntry | undefined> {
  return (await client.rooms(never)).rooms.find((entry) => entry.room.id === room);
}

export async function requireEntry(client: SessionClient | PersonClient, room: string): Promise<RoomEntry> {
  const entry = await entryOf(client, room);
  assert.ok(entry !== undefined, `${room} is in the room list`);
  return entry;
}

export function seqs(messages: Message[]): number[] {
  return messages.map((message) => message.seq);
}

export function bodies(messages: Message[]): string[] {
  return messages.map((message) => message.body);
}

export function byCodePoint(a: string, b: string): number {
  return a < b ? -1 : a > b ? 1 : 0;
}

export function isLeft(participants: Participant[], handle: string): boolean {
  return find(participants, handle).presence === Presence.Left;
}

/**
 * The refusal of `work` by the service: a `BlabberFailure` whose code is one of the contract's, with the status of
 * that code when a response was received. Fails the case on success, on a client-side code and on anything else.
 */
export async function refused(work: Promise<unknown>): Promise<BlabberFailure> {
  try {
    await work;
  } catch (error) {
    assert.ok(error instanceof BlabberFailure, `a refusal is a BlabberFailure, got ${String(error)}`);
    assert.ok(isFailureCode(error.code), `a refusal by the service has a code of the contract, got ${error.message}`);
    if (error.status !== null) assert.equal(error.status, FAILURE_STATUS[error.code], error.message);
    return error;
  }
  return assert.fail("the call was not refused");
}

/** A refusal with `code` and without a reason: ruling R27 sets one only where the contract lists it. */
export async function refusedWith(code: string, work: Promise<unknown>): Promise<BlabberFailure> {
  const failure = await refused(work);
  assert.deepEqual([failure.code, failure.reason], [code, null], failure.message);
  return failure;
}

/** A refusal with `code` and `reason` (ruling R27). */
export async function refusedBecause(code: string, reason: FailureReason, work: Promise<unknown>): Promise<BlabberFailure> {
  const failure = await refused(work);
  assert.deepEqual([failure.code, failure.reason], [code, reason], failure.message);
  return failure;
}

/** A request the client itself ended with `aborted`. */
export async function aborted(work: Promise<unknown>): Promise<void> {
  try {
    await work;
  } catch (error) {
    assert.ok(error instanceof BlabberFailure && error.code === CLIENT_CODE.aborted, `the client reports aborted, got ${String(error)}`);
    return;
  }
  assert.fail("the request was not aborted");
}
