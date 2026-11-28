/**
 * What the participation cases share: a workspace over the person's browser against the in-memory service, the service's
 * own log of `say` requests and record of a room, an agent session that pulls, a transport that loses answers after the
 * service acted, and the administrator's archive.
 */
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { ArchiveRequest } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import type { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import type { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { Api } from "../src/api.ts";
import type { Outgoing, RoomParticipation } from "../src/participation.ts";
import { Workspace, WORKSPACE_TIMING, type WorkspaceEnd } from "../src/workspace.ts";
import { PRODUCTION_LIMITS } from "../../contract-suite/src/limits.ts";
import { actorOf } from "../../contract-suite/src/memory/service.ts";
import { browserFetch, until, type Changes, type Person, type World } from "./support.ts";

export const SAY = "/api/v1/say", JOIN = "/api/v1/join";
const signal = () => new AbortController().signal;

export interface Opened { workspace: Workspace; ends: WorkspaceEnd[]; changes: Changes; api: Api; identifies: number[] }

export async function open(world: World, person: Person, api: Api = person.api, live = false): Promise<Opened> {
  const identity: Identity = await person.api.call("whoami", null, undefined, signal());
  const ends: WorkspaceEnd[] = [];
  const identifies: number[] = [];
  const listeners = new Set<() => void>();
  const workspace = new Workspace(identity, {
    api, clock: world.page, live: live ? world.live(person) : null, timing: WORKSPACE_TIMING, reconnected: () => undefined, identify: () => { identifies.push(world.page.now()); },
    ended: (end) => { ends.push(end); for (const listener of [...listeners]) listener(); },
  });
  const changes: Changes = { subscribe(listener) { listeners.add(listener); const stop = workspace.subscribe(listener); return () => { listeners.delete(listener); stop(); }; } };
  return { workspace, ends, changes, api, identifies };
}

/** Opens `room` and waits for its timeline, roster and list entry. */
export async function enter(opened: Opened, room: string): Promise<void> {
  opened.workspace.openRoom(room, null);
  await until(opened.changes, () => {
    const snapshot = opened.workspace.snapshot();
    return snapshot.room?.timeline.loading === false && snapshot.room.roster.value !== null && (snapshot.rooms.value ?? []).some((entry) => entry.room.id === room);
  }, "the room, its roster and its list entry");
}

export const part = (opened: Opened, room: string): RoomParticipation | undefined => opened.workspace.snapshot().participation.rooms.get(room);
export const outgoing = (opened: Opened, room: string): readonly Outgoing[] => part(opened, room)?.outgoing ?? [];
export const states = (opened: Opened, room: string): string[] => outgoing(opened, room).map((entry) => entry.state.kind);

/** Every `say` the service received from `account`, in order. */
export function says(world: World, account: string): SayRequest[] {
  return world.service.log.filter((call) => call.operation === "say" && call.account === account).map((call) => call.request as SayRequest);
}
export const sent = (request: SayRequest) => ({ room: request.room, to: [...request.to], replyTo: request.replyTo ?? null, requestId: request.requestId });

/** The service's own record of the room, as `account` may read it. */
export async function stored(world: World, account: string, room: string): Promise<Message[]> {
  const session = world.service.signIn(account, undefined);
  return (await world.service.personClient(() => session, actorOf(account)).history(new HistoryRequest(room, undefined, undefined, PRODUCTION_LIMITS.historyMaxLimit, false), signal())).messages;
}

/** An agent session that attaches and pulls (reporting `activity`). */
export async function puller(world: World, account: string, nick: string, room: string, options: { accept?: Accept } = {}) {
  const client = world.service.sessionClient(world.service.issueToken(account));
  const sessionKey = `pi:${account}-${nick}`;
  await client.attach(new AttachRequest(room, sessionKey, new AgentInfo(account, "host-1.example", "pi", `${account}-${nick}`, "model-x", "high"), nick, "", options.accept ?? Accept.Room, undefined), signal());
  let cursor = 0;
  return {
    handle: `${account}/${nick}`,
    async pull(activity: Activity = Activity.Idle): Promise<Message[]> {
      const result = await client.pull(new PullRequest(room, sessionKey, cursor, PRODUCTION_LIMITS.pullMaxLimit, 0, activity), signal());
      cursor = result.next;
      return result.messages;
    },
    async detach(): Promise<void> { await client.detach(new DetachRequest(room, sessionKey, undefined), signal()); },
  };
}

/** A browser transport that loses the answer of requests to `path` matching `lose` after the server acted on them (the
 * connection failed after the request left): the page gets no answer; the service has acted. */
export function losing(person: Person, world: World, lose: { path: string; when: () => boolean }): Api {
  const inner = browserFetch(person.cookie, world.bridge.origin);
  return new Api(async (input, init) => {
    const response = await inner(input, init);
    if (new URL(String(input)).pathname === lose.path && lose.when()) throw new TypeError("the connection was reset");
    return response;
  }, world.bridge.origin);
}

export async function archive(world: World, room: string, archived: boolean): Promise<void> {
  const session = world.service.signIn("operator", undefined);
  await world.service.personClient(() => session, actorOf("operator")).archive(new ArchiveRequest(room, archived), signal());
}

