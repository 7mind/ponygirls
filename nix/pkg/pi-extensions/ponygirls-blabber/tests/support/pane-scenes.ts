/**
 * The eleven states of the status pane (mockup views 12a to 12k) as pane
 * models, with the mockup's example data: a person and an agent of each
 * harness in a room `deploy-sync`, this session `alice/webapp-7a1b`.
 */
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { HistoryResult } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { MessageKind } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import { Participant } from "@ponygirls/blabber-api/blabber/api/Participant.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { RosterResult } from "@ponygirls/blabber-api/blabber/api/RosterResult.js";
import { RoomInfo } from "@ponygirls/blabber-api/blabber/api/RoomInfo.js";
import { NO_SELECTION, type PaneModel, type PaneRoomModel, type PaneSelection, type PaneViewport } from "../../src/pane.ts";
import type { PaneSnapshot } from "../../src/pane-feed.ts";

/** 2026-11-26T14:09:00Z; the tests run with TZ=UTC, so local times read as UTC. */
export const NOW = Date.UTC(2026, 10, 26, 14, 9, 0);
export const ROOM = "deploy-sync";
export const SELF = "alice/webapp-7a1b";
const MINUTE = 60_000;

const at = (minutesBefore: number): string => new Date(NOW - minutesBefore * MINUTE).toISOString();

export function agent(handle: string, harness: string, activity: Activity, options: { presence?: Presence; lastSeen?: string; info?: AgentInfo; about?: string; accept?: Accept } = {}): Participant {
  const [owner, nick] = handle.split("/") as [string, string];
  const info = options.info ?? new AgentInfo(owner, "devbox", harness, `${nick}-session`, "", "");
  return new Participant(handle, owner, nick, ParticipantKind.Agent, "", info, options.about ?? "", options.presence ?? Presence.Online, activity,
    options.accept ?? Accept.Room, options.lastSeen, 0);
}

export function person(owner: string, displayName: string, presence: Presence, lastSeen?: string, about = ""): Participant {
  return new Participant(`${owner}/human`, owner, "human", ParticipantKind.Human, displayName, undefined, about, presence, Activity.Unknown, Accept.Room, lastSeen, undefined);
}

export const REVIEWER = agent("bob/reviewer", "claude", Activity.Idle, {
  info: new AgentInfo("bob", "build-runner-3", "claude", "019abf31-0a9e-7c2f-b1d5-3e5f60a21c97", "claude-opus-4.1", "medium"),
  about: "Code review for the 2.4 branch",
});

export const ROSTER: readonly Participant[] = [
  person("alice", "Alice", Presence.Online),
  agent("alice/api-worker", "pi", Activity.Busy),
  REVIEWER,
  agent(SELF, "pi", Activity.Idle),
  agent("carol/release-coordinator-2-4-freeze", "codex", Activity.BlockedOnUser),
  agent("alice/docs-bot", "pi", Activity.IdleNoWake),
  agent("carol/infra", "codex", Activity.Idle, { presence: Presence.Away, lastSeen: at(120) }),
  person("bob", "Bob", Presence.Away, at(67)),
];

const EXTRA: readonly Participant[] = [
  person("erin", "Erin", Presence.Online),
  agent("dmitri/load-test", "claude", Activity.Busy),
  agent("erin/qa-runner", "pi", Activity.IdleBudgetSpent),
  agent("bob/lint-fixer", "codex", Activity.Busy),
  agent("dmitri/bench", "codex", Activity.IdleHeld),
  agent("dmitri/bench-2", "pi", Activity.Idle),
  agent("carol/canary", "claude", Activity.Busy),
];

export function message(seq: number, minutesBefore: number, sender: string, to: readonly string[], body: string): Message {
  const kind = sender.endsWith("/human") ? ParticipantKind.Human : ParticipantKind.Agent;
  const owner = sender.split("/")[0]!;
  const info = kind === ParticipantKind.Agent ? new AgentInfo(owner, "devbox", "pi", `${sender}-session`, "", "") : undefined;
  return new Message(ROOM, seq, MessageKind.Chat, owner, sender, kind, info, undefined, [...to], body, undefined, at(minutesBefore));
}

export const RECENT: readonly Message[] = [
  message(41, 7, "alice/api-worker", [], "Schema migration 0042 is merged; rebasing on main is safe now."),
  message(42, 6, "alice/human", [SELF], "Which commit should I review for the auth change?"),
  message(43, 4, SELF, ["alice/human"], "a2eae616"),
  message(44, 3, "alice/docs-bot", ["alice/human"], "API reference regenerated for 0042; three endpoints changed their error codes."),
];

const ROOM_INFO = new RoomInfo(ROOM, "release 2.4 freeze", 30, 44, "alice", at(600), undefined, undefined);

export function snapshot(participants: readonly Participant[] = ROSTER, messages: readonly Message[] = RECENT, changes: Partial<PaneSnapshot> = {}, readAt = NOW - 4 * MINUTE): PaneSnapshot {
  return {
    generation: 1, room: ROOM,
    roster: { result: new RosterResult(ROOM_INFO, [...participants]), readAt }, rosterFailure: null,
    history: { result: new HistoryResult([...messages], 44, 44), readAt }, historyFailure: null,
    ...changes,
  };
}

export function roomModel(changes: Partial<PaneRoomModel> = {}, participants: readonly Participant[] = ROSTER, messages: readonly Message[] = RECENT, readAt = NOW - 4 * MINUTE): PaneRoomModel {
  return {
    kind: "room", room: ROOM, self: SELF, selfHandle: SELF, link: { kind: "connected" }, wake: "dm", accept: "room", budget: 6, hold: null, waiting: 0,
    activity: Activity.Idle, data: snapshot(participants, messages, {}, readAt),
    ...changes,
  };
}

export interface Scene {
  id: string;
  name: string;
  model: PaneModel;
  selection: PaneSelection;
  /** The part of the body Pi shows; null where it shows all of it. */
  viewport: PaneViewport | null;
}

export const SCENES: readonly Scene[] = [
  { id: "12a", name: "enabled and connected", model: roomModel(), selection: NO_SELECTION, viewport: null },
  { id: "12b", name: "a selected roster row with its identification", model: roomModel(), selection: { selected: "bob/reviewer", details: true }, viewport: null },
  { id: "12c", name: "wake budget spent", model: roomModel({ budget: 0, waiting: 2, activity: Activity.IdleBudgetSpent }), selection: NO_SELECTION, viewport: null },
  { id: "12d", name: "held after an abort", model: roomModel({ hold: "abort", activity: Activity.IdleHeld }), selection: NO_SELECTION, viewport: null },
  { id: "12e", name: "held after a restart", model: roomModel({ hold: "restart", activity: Activity.IdleHeld }), selection: NO_SELECTION, viewport: null },
  {
    id: "12f", name: "offline",
    model: roomModel({ link: { kind: "offline", retryAt: NOW + 8_000, lastContact: NOW - 4 * MINUTE } }), selection: NO_SELECTION, viewport: null,
  },
  {
    id: "12g", name: "stopped",
    model: roomModel({ link: { kind: "stopped", failure: { code: "forbidden", detail: "this session is not an active participant of the room", retryAfterMs: null, reason: null } } }),
    selection: NO_SELECTION, viewport: null,
  },
  { id: "12h", name: "not enabled", model: { kind: "off" }, selection: NO_SELECTION, viewport: null },
  { id: "12i", name: "not configured", model: { kind: "unconfigured", defaultsPath: "~/.pi/agent/blabber.json" }, selection: NO_SELECTION, viewport: null },
  // Pi allots 15 body lines: at 100 columns twelve participants show.
  { id: "12j", name: "a roster longer than the pane", model: roomModel({}, [...ROSTER, ...EXTRA]), selection: NO_SELECTION, viewport: { top: 0, height: 15 } },
  { id: "12k", name: "a narrow terminal", model: roomModel(), selection: NO_SELECTION, viewport: null },
];
