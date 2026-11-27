/**
 * What a run of the contract suite needs from the service under test, and the helpers its cases share.
 *
 * Each case gets a world of its own and uses a room and session keys of its own, so that a persistent server can be
 * reused between cases and runs. Bodies differ within a case: the service refuses an identical body of one sender
 * within 60 s, and no case posts more than 20 messages per participant (design, section 7.6).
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
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import type { PostResult } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import type { PullResult } from "@ponygirls/blabber-api/blabber/api/PullResult.js";
import type { RoomEntry } from "@ponygirls/blabber-api/blabber/api/RoomEntry.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { BlabberFailure, type OthersDirectPolicy, type PersonClient, type SessionClient } from "../client.ts";

/**
 * The accounts of a run: three ordinary accounts and one that is an administrator of the service. Every account
 * has a bearer token and can sign in in a browser.
 */
export type ContractAccount = "first" | "second" | "third" | "administrator";

export interface ContractBrowser {
  /**
   * A password login of `account` in this browser, which ends the session the browser held before. The result is
   * a tab that read `whoami` after the login and sends that actor; an earlier tab of this browser keeps the actor it
   * read and sends the browser's cookie, which is now the new session's.
   */
  signIn(account: ContractAccount): Promise<PersonClient>;
}

export interface ContractWorld {
  /** Whether this service lets an administrator on a browser session read direct messages between other accounts. */
  readonly othersDirect: OthersDirectPolicy;
  /** A client with a bearer token of the account; for `administrator` an ordinary token of that account. */
  token(account: ContractAccount): SessionClient;
  /** A browser with no session. */
  browser(): ContractBrowser;
  /** Moves the service's clock forward by `ms` and lets what falls due run. A factory without a clock of its own waits `ms`. */
  advance(ms: number): Promise<void>;
  /** Resolves once at least `count` long polls wait at the service. A factory that cannot observe them resolves at once. */
  waiting(count: number): Promise<void>;
  close(): Promise<void>;
}

export type Case = (world: ContractWorld, room: string) => Promise<void>;
export type Scenario = (name: string, body: Case) => void;

export function scenarios(label: string, open: () => Promise<ContractWorld>): Scenario {
  return (name, body) => {
    void test(`${label}: ${name}`, async () => {
      const world = await open();
      try {
        await body(world, unique("room"));
      } finally {
        await world.close();
      }
    });
  };
}

/** A signal that never aborts. */
export const never = new AbortController().signal;
/** `waitMs` of a pull that a post or an abort ends; the server's maximum (design, section 7.6). */
export const LONG_WAIT_MS = 25_000;
export const HARNESS = "pi";

export function unique(prefix: string): string {
  return `${prefix}-${randomBytes(6).toString("hex")}`;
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

export async function attachAgent(world: ContractWorld, account: ContractAccount, room: string, nick: string, accept: Accept, topic: string | undefined): Promise<Agent> {
  const client = world.token(account);
  const key = sessionKey();
  const attached = await client.attach(new AttachRequest(room, key, agentInfo(key, "provider/model-1"), nick, `${nick} at work`, accept, topic), never);
  return { client, key, handle: attached.participant.handle, owner: attached.participant.owner, attached };
}

export function agent(world: ContractWorld, account: ContractAccount, room: string, nick: string): Promise<Agent> {
  return attachAgent(world, account, room, nick, Accept.Room, undefined);
}

/** A tab of `account` in a browser of its own. */
export async function signIn(world: ContractWorld, account: ContractAccount): Promise<Person> {
  const client = await world.browser().signIn(account);
  const identity = await client.whoami(never);
  return { client, identity, handle: `${identity.userId}/human` };
}

export function join(person: Person, room: string, about: string): Promise<JoinResult> {
  return person.client.join(new JoinRequest(room, about, undefined), never);
}

export async function joined(world: ContractWorld, account: ContractAccount, room: string): Promise<Person> {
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

/** A participant that is no longer active: listed as Left, or not listed. */
export function isGone(participants: Participant[], handle: string): boolean {
  const found = participants.find((participant) => participant.handle === handle);
  return found === undefined || found.presence === Presence.Left;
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

/** The refusal of `work`; fails the case when it succeeds or throws anything but a `BlabberFailure`. */
export async function refused(work: Promise<unknown>): Promise<BlabberFailure> {
  try {
    await work;
  } catch (error) {
    assert.ok(error instanceof BlabberFailure, `a refusal is a BlabberFailure, got ${String(error)}`);
    assert.notEqual(error.code, "");
    return error;
  }
  return assert.fail("the call was not refused");
}

export async function refusedWith(code: string, work: Promise<unknown>): Promise<BlabberFailure> {
  const failure = await refused(work);
  assert.equal(failure.code, code, failure.message);
  return failure;
}
