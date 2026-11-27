/** The status pane: its eleven states as strings at three widths, hostile content, the keys, and its feed. */
process.env.TZ = "UTC";

import assert from "node:assert/strict";
import test from "node:test";
import { visibleWidth } from "@earendil-works/pi-tui";
import { PLAIN_THEME, type UiTheme } from "@ponygirls/pi-ui";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { HistoryResult } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { MessageKind } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import type { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { RoomInfo } from "@ponygirls/blabber-api/blabber/api/RoomInfo.js";
import { RosterResult } from "@ponygirls/blabber-api/blabber/api/RosterResult.js";
import { SystemEvent } from "@ponygirls/blabber-api/blabber/api/SystemEvent.js";
import type { BlabberClient } from "../src/client.ts";
import { BlabberPane, formatDuration, NO_SELECTION, PANE_ROSTER_ROWS, RECENT_MESSAGES, renderPane, type PaneAction, type PaneModel, type PaneSelection } from "../src/pane.ts";
import { PaneFeed } from "../src/pane-feed.ts";
import { ManualScheduler, settle } from "./support/manual-scheduler.ts";
import { agent, message, NOW, person, REVIEWER, ROOM, roomModel, ROSTER, SCENES, SELF, type Scene } from "./support/pane-scenes.ts";

const WIDTHS = [60, 100, 160] as const;
/** What `truncateToWidth` puts around its ellipsis, whatever the theme. */
const RESET = "\x1b[0m";

/** The lines as they read on screen: the kit's resets around an ellipsis removed, trailing blanks dropped. */
function lines(model: PaneModel, width: number, selection: PaneSelection = NO_SELECTION, theme: UiTheme = PLAIN_THEME): string[] {
  const rendered = renderPane(theme, width, NOW, model, selection);
  return [...rendered.header, ...rendered.body, ...rendered.footer].map((line) => line.split(RESET).join("").trimEnd());
}

function scene(id: string): Scene {
  const found = SCENES.find((candidate) => candidate.id === id);
  if (found === undefined) throw new Error(`no scene ${id}`);
  return found;
}

function includesLine(shown: readonly string[], expected: string): void {
  if (!shown.includes(expected)) assert.fail(`missing line ${JSON.stringify(expected)} in\n${shown.join("\n")}`);
}

test("enabled and connected at 100 columns, line by line", () => {
  assert.deepEqual(lines(scene("12a").model, 100), [
    "── Blabber · deploy-sync · release 2.4 freeze ───────────────────────────────────────── connected ──",
    "  you are alice/webapp-7a1b · wake: direct messages · 6 of 8 wake-ups left · accepts: room",
    "",
    "  Roster                                  kind      state",
    "  ● alice/human                           person    has the room open",
    "  ● alice/api-worker                      pi        busy",
    "  ● bob/reviewer                          claude    idle, wakes on direct",
    "  ● alice/webapp-7a1b                     pi        idle, wakes on direct   (this session)",
    "  ● carol/release-coordinator-2-4-freeze  codex     waiting for its user",
    "  ● alice/docs-bot                        pi        idle, waking by chat is off",
    "  ○ carol/infra                           codex     away 2h",
    "  ○ bob/human                             person    away 1h 7m",
    "",
    "  Recent",
    "  14:02  alice/api-worker → room       Schema migration 0042 is merged; rebasing on main is safe no…",
    "  14:03  alice/human → you             Which commit should I review for the auth change?",
    "  14:05  you → alice/human             a2eae616",
    "  14:06  alice/docs-bot → alice/human  API reference regenerated for 0042; three endpoints changed …",
    "",
    "esc close  w wake mode  a accept mode  d disable  ↑↓ select  ⏎ details",
  ]);
});

test("a narrow terminal keeps the handle and the state, drops the kind and says so, and puts each fact of the session on a line", () => {
  assert.deepEqual(lines(scene("12k").model, 60), [
    "── Blabber · deploy-sync ────────────────────── connected ──",
    "  you are alice/webapp-7a1b",
    "  wake: direct messages · 6 of 8 wake-ups left",
    "  accepts: room",
    "",
    "  Roster                                  state",
    "  ● alice/human                           has the room open",
    "  ● alice/api-worker                      busy",
    "  ● bob/reviewer                          idle, wakes on",
    "                                          direct",
    "  ● alice/webapp-7a1b                     idle, wakes on",
    "                                          direct (you)",
    "  ● carol/release-coordinator-2-4-freeze  waiting for its",
    "                                          user",
    "  ● alice/docs-bot                        idle, waking by",
    "                                          chat is off",
    "  ○ carol/infra                           away 2h",
    "  ○ bob/human                             away 1h 7m",
    "  hidden at this width: kind",
    "",
    "  Recent",
    "  14:02  alice/api-worker → room",
    "         Schema migration 0042 is merged; rebasing on main …",
    "  14:03  alice/human → you",
    "         Which commit should I review for the auth change?",
    "  14:05  you → alice/human",
    "         a2eae616",
    "  14:06  alice/docs-bot → alice/human",
    "         API reference regenerated for 0042; three endpoint…",
    "",
    "esc close  w wake  a accept  d disable",
  ]);
});

test("every state fits 60, 100 and 160 columns and keeps its title state, its wording and its key hints", () => {
  const expected: Record<string, { right: string; wording: readonly string[]; hints: string }> = {
    "12a": { right: "connected", wording: ["  ● alice/webapp-7a1b                     pi        idle, wakes on direct   (this session)"], hints: "esc close  w wake mode  a accept mode  d disable  ↑↓ select  ⏎ details" },
    "12b": {
      right: "connected",
      wording: ["      self-reported, not verified by the server", "      host    bob@build-runner-3", "      model   claude-opus-4.1 · effort medium",
        "      session 019abf31-0a9e-7c2f-b1d5-3e5f60a21c97", "      about   Code review for the 2.4 branch · accepts: room"],
      hints: "esc close  ↑↓ select  ⏎ hide details  w wake mode  a accept mode",
    },
    "12c": {
      right: "connected",
      wording: ["  you are alice/webapp-7a1b · wake: direct messages · accepts: room", "  wake budget spent: 2 messages wait for a wake-up",
        "    restored by your next prompt here or by your message in the chat room",
        "  ● alice/webapp-7a1b                     pi        idle, wake budget spent   (this session)"],
      hints: "esc close  w wake mode  a accept mode  d disable  ↑↓ select  ⏎ details",
    },
    "12d": {
      right: "connected",
      wording: ["  held after an abort: nothing wakes this session", "    only a prompt here lifts it; messages from the chat room wait",
        "  ● alice/webapp-7a1b                     pi        held: waits for a prompt in its terminal   (this session)"],
      hints: "esc close  w wake mode  a accept mode  d disable  ↑↓ select  ⏎ details",
    },
    "12e": {
      right: "connected",
      wording: ["  held after a restart (no proof of a clean stop): nothing wakes this session", "    only a prompt here lifts it; messages from the chat room wait"],
      hints: "esc close  w wake mode  a accept mode  d disable  ↑↓ select  ⏎ details",
    },
    "12f": { right: "offline", wording: ["  server unreachable · retrying in 8s · last contact 14:05 (4m ago)", "  as of 14:05"], hints: "esc close  w wake mode  a accept mode  d disable  ↑↓ select  ⏎ details" },
    "12g": {
      right: "stopped",
      wording: ["  Polling stopped: this session was removed from deploy-sync, or the room was archived; the server does not say which. /blabber enable deploy-sync tries again.",
        "  × alice/webapp-7a1b                     pi        stopped polling   (this session)", "  as of 14:05"],
      hints: "esc close  ↑↓ select",
    },
    "12h": { right: "off", wording: ["  Blabber is off in this session. /blabber enable <room> joins a room."], hints: "esc close" },
    "12i": { right: "not configured", wording: ["  A token is issued in the dashboard: Account → Access tokens."], hints: "esc close" },
    "12j": { right: "connected", wording: ["  ↓ 3 more below · 1–12 of 15"], hints: "esc close  ↑↓ select  PgUp/PgDn scroll  w wake mode  a accept mode  d disable" },
    "12k": { right: "connected", wording: [], hints: "esc close  w wake mode  a accept mode  d disable  ↑↓ select  ⏎ details" },
  };
  for (const { id, model, selection } of SCENES) {
    const want = expected[id]!;
    for (const width of WIDTHS) {
      const shown = lines(model, width, selection);
      for (const line of shown) assert.ok(visibleWidth(line) <= width, `${id} at ${width}: ${JSON.stringify(line)} is wider than the pane`);
      assert.match(shown[0]!, new RegExp(`^── Blabber.* ${want.right} ──$`), `${id} at ${width}`);
      assert.equal(visibleWidth(shown[0]!), width, `${id}: the title rule spans the pane`);
      if (width === 160) {
        for (const line of want.wording) includesLine(shown, line);
        includesLine(shown, want.hints);
      }
    }
  }
  // At 100 columns the stop explains itself over two lines, as drawn.
  const stopped = lines(scene("12g").model, 100);
  includesLine(stopped, "  Polling stopped: this session was removed from deploy-sync, or the room was archived; the server");
  includesLine(stopped, "  does not say which. /blabber enable deploy-sync tries again.");
  // The narrow forms of the hints.
  includesLine(lines(scene("12a").model, 60), "esc close  w wake  a accept  d disable");
  includesLine(lines(scene("12b").model, 60, scene("12b").selection), "esc close  ↑↓ select  ⏎ hide details  w wake  a accept");
  // The topic is in the title only where there is room for it.
  assert.equal(lines(scene("12a").model, 60)[0]!.includes("release 2.4 freeze"), false);
  assert.equal(lines(scene("12a").model, 160)[0]!.startsWith("── Blabber · deploy-sync · release 2.4 freeze ─"), true);
  // The selection is a band with the kit's marker; the identification is under it.
  const selected = lines(scene("12b").model, 100, scene("12b").selection);
  const row = selected.findIndex((line) => line.startsWith("▌ ● bob/reviewer"));
  assert.ok(row > 0, "the selected row has the kit's marker");
  assert.equal(selected[row + 1], "      self-reported, not verified by the server");
});

test("states the drawings do not show have words of their own: waking off, connecting, another stop, invalid settings, no data yet", () => {
  includesLine(lines(roomModel({ wake: "off", activity: Activity.IdleNoWake }), 100), "  you are alice/webapp-7a1b · waking by chat is off · accepts: room");
  includesLine(lines(roomModel({ wake: "all", accept: "own" }), 160), "  you are alice/webapp-7a1b · wake: room and direct messages · 6 of 8 wake-ups left · accepts: own account only");
  assert.match(lines(roomModel({ link: { kind: "connecting" } }), 100)[0]!, / connecting ──$/);
  const unauthorized = lines(roomModel({ link: { kind: "stopped", failure: { code: "unauthorized", detail: "the token was not accepted", retryAfterMs: null, reason: null } } }), 100);
  includesLine(unauthorized, "  Polling stopped (unauthorized: the token was not accepted)");
  includesLine(unauthorized, "  /blabber enable deploy-sync tries again.");
  const invalid = lines({ kind: "invalid-settings", code: "invalid-defaults", detail: "the defaults file cannot be read", defaultsPath: "~/.pi/agent/blabber.json" }, 100);
  assert.match(invalid[0]!, / settings invalid ──$/);
  includesLine(invalid, "  The connection settings are invalid (invalid-defaults: the defaults file cannot be read). Fix");
  includesLine(invalid, "  ~/.pi/agent/blabber.json or the BLABBER_* variables.");
  // Before the first read: the session's own lines only, and no hint for a roster that is not there.
  const empty = lines(roomModel({ data: null }), 100);
  assert.deepEqual(empty.slice(1), ["  you are alice/webapp-7a1b · wake: direct messages · 6 of 8 wake-ups left · accepts: room", "", "esc close  w wake mode  a accept mode  d disable"]);
  // A failed read keeps what was read, dated.
  includesLine(lines(roomModel({ stale: true }), 100), "  as of 14:05");
  // A snapshot of another room is not shown.
  assert.equal(lines(roomModel({ room: "other-room" }), 100).some((line) => line.includes("Roster")), false);
  // An empty room.
  includesLine(lines(roomModel({}, ROSTER, []), 100), "  No messages yet.");
  // A system message, a direct message to several, the session's own one to several.
  const system = new Message(ROOM, 45, MessageKind.System, "carol", "carol/infra", undefined, undefined, SystemEvent.Topic, [], "release 2.5", undefined, "2026-11-26T14:08:00Z");
  const recent = lines(roomModel({}, ROSTER, [system, message(46, 1, "bob/reviewer", [SELF, "carol/infra"], "both of you"), message(47, 0, SELF, ["bob/reviewer", "carol/infra"], "ok")]), 100);
  includesLine(recent, "  14:08  system                 carol/infra set the topic: release 2.5");
  includesLine(recent, "  14:08  bob/reviewer → you +1  both of you");
  includesLine(recent, "  14:09  you → bob/reviewer +1  ok");
  assert.equal(formatDuration(8_000), "8s");
  assert.equal(formatDuration(134_000), "2m14s");
  assert.equal(formatDuration(3_900_000), "1h05m");
  assert.equal(formatDuration(-5), "0s");
});

test("content of other participants cannot carry terminal sequences, reorder text or break the layout", () => {
  const evil = "\x1b]8;;https://evil.example\x07click\x1b]8;;\x07 \x1b[2J\x1b[31mred\u202e\u2066gnp.exe\nsecond line\r\n\tthird\u2028fourth \u0007";
  const wide = "表示名前".repeat(30);
  const longHandle = `${"o".repeat(120)}/${"n".repeat(60)}`;
  const participants = [
    person("alice", `Alice${evil}`, Presence.Online, undefined, evil),
    agent("bob/reviewer", "claude", Activity.Idle, {
      info: new AgentInfo("bob\x1b[2J", "host\nname", "claude\u202e", "019abf31\x07", `model${evil}`, "high"), about: `${wide}${evil}`,
    }),
    agent(longHandle, "pi", Activity.Busy),
    // A handle the server could not have sent: shown as "?".
    agent("bob/x\x1b[31m", "pi", Activity.Busy),
  ];
  const messages = [
    message(50, 2, "bob/reviewer", [], `${evil}${wide}`),
    message(51, 1, longHandle, [SELF], "from the long handle"),
  ];
  const room = new RoomInfo(ROOM, `topic${evil}`, 30, 51, "alice", "2026-11-26T10:00:00Z", undefined, undefined);
  const base = roomModel({}, participants, messages);
  const model: PaneModel = { ...base, data: { ...base.data!, roster: new RosterResult(room, participants), history: new HistoryResult(messages, 51, 51) } };
  for (const width of WIDTHS) {
    for (const selected of ["alice/human", "bob/reviewer", null]) {
      const shown = lines(model, width, { selected, details: true, top: 0 });
      const text = shown.join("\n");
      for (const line of shown) assert.ok(visibleWidth(line) <= width, `at ${width}: ${JSON.stringify(line)}`);
      assert.equal(/[\x00-\x09\x0b-\x1f\x7f-\x9f\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069\u2028\u2029]/.test(text), false, `at ${width}: a control reached the terminal`);
      assert.equal(text.includes("second line\n"), false, "a line break of a sender stays inside its line");
      // The identity column survives: the long handle is whole on a line of its own.
      assert.ok(shown.some((line) => line.includes(longHandle)) || width < visibleWidth(longHandle) + 4, `at ${width}: the long handle is cut`);
      assert.ok(shown.some((line) => line.startsWith("  ● ?")), "an invalid handle is shown as ?");
    }
  }
  const details = lines(model, 160, { selected: "bob/reviewer", details: true, top: 0 });
  // The self-report is shown only as far as it matches its pattern.
  includesLine(details, "      host    ?@?");
  assert.ok(details.some((line) => line.startsWith("      model   ? · effort high")), details.join("\n"));
  includesLine(details, "      session ?");
  const personDetails = lines(model, 160, { selected: "alice/human", details: true, top: 0 });
  assert.ok(personDetails.some((line) => line.startsWith("      name    Alice]8;;https://evil.exampleclick]8;; [2J[31mredgnp.exe second")), personDetails.join("\n"));
  assert.equal(personDetails.some((line) => line.includes("self-reported")), false, "a person is not self-reported");
});

/** A pane whose host is recorded; `model` may be replaced between keys. */
function paneWith(model: PaneModel) {
  const acts: PaneAction[] = [];
  let closed = 0;
  let renders = 0;
  const host = {
    model,
    pane: null as BlabberPane | null,
  };
  const pane = new BlabberPane({
    theme: PLAIN_THEME,
    keys: { matches: (data, action) => action === "tui.select.cancel" && data === "\x1b" },
    model: () => host.model, now: () => NOW, act: (action) => acts.push(action), close: () => { closed++; }, requestRender: () => { renders++; },
  });
  host.pane = pane;
  const screen = (width = 100): string[] => pane.render(width).map((line) => line.split(RESET).join("").trimEnd());
  return { pane, host, acts, screen, closed: () => closed, renders: () => renders };
}

const DOWN = "\x1b[B";
const UP = "\x1b[A";
const ENTER = "\r";
const PAGE_DOWN = "\x1b[6~";
const PAGE_UP = "\x1b[5~";

test("keys: ↑↓ select, ⏎ opens and hides the identification, w a d run their commands, esc and q close", () => {
  const p = paneWith(roomModel());
  p.pane.handleInput(DOWN);
  assert.deepEqual(p.pane.state, { selected: "alice/human", details: false, top: 0 });
  p.pane.handleInput(DOWN);
  p.pane.handleInput(DOWN);
  assert.equal(p.pane.state.selected, "bob/reviewer");
  p.pane.handleInput(ENTER);
  assert.equal(p.pane.state.details, true);
  p.screen();
  assert.ok(p.screen().includes("      host    bob@build-runner-3"));
  // With a row selected, d is not offered and does nothing; w and a are.
  p.pane.handleInput("d");
  p.pane.handleInput("w");
  p.pane.handleInput("a");
  assert.deepEqual(p.acts, ["wake", "accept"]);
  p.pane.handleInput(ENTER);
  assert.equal(p.pane.state.details, false);
  assert.ok(p.screen().includes("esc close  ↑↓ select  ⏎ details  w wake mode  a accept mode"));
  // The selection stays in the roster: ↑ at the top stays there; ↓ at the bottom too.
  for (let i = 0; i < 20; i++) p.pane.handleInput(UP);
  assert.equal(p.pane.state.selected, "alice/human");
  for (let i = 0; i < 20; i++) p.pane.handleInput(DOWN);
  assert.equal(p.pane.state.selected, "bob/human");
  p.pane.handleInput("x");
  assert.ok(p.renders() > 0);
  p.pane.handleInput("\x1b");
  p.pane.handleInput("q");
  assert.equal(p.closed(), 2);

  // Without a selection: ⏎ selects the first participant with its identification; ↑ selects the last; d runs disable.
  const q = paneWith(roomModel());
  q.pane.handleInput("d");
  assert.deepEqual(q.acts, ["disable"]);
  q.pane.handleInput(ENTER);
  assert.deepEqual(q.pane.state, { selected: "alice/human", details: true, top: 0 });
  assert.ok(q.screen().includes("      name    Alice"));
  const r = paneWith(roomModel());
  r.pane.handleInput(UP);
  assert.equal(r.pane.state.selected, "bob/human");
});

test("keys: a stopped session offers only selection; off and not configured only esc", () => {
  const stopped = paneWith(scene("12g").model);
  for (const key of ["w", "a", "d"]) stopped.pane.handleInput(key);
  assert.deepEqual(stopped.acts, []);
  stopped.pane.handleInput(DOWN);
  assert.equal(stopped.pane.state.selected, "alice/human");
  for (const id of ["12h", "12i"]) {
    const p = paneWith(scene(id).model);
    for (const key of ["w", "a", "d", DOWN, ENTER]) p.pane.handleInput(key);
    assert.deepEqual([p.acts, p.pane.state], [[], NO_SELECTION]);
    p.pane.handleInput("\x1b");
    assert.equal(p.closed(), 1);
  }
});

test("keys: PgUp/PgDn move a long roster, the selection keeps the window, a participant that left the roster is no longer selected", () => {
  const p = paneWith(scene("12j").model);
  assert.ok(p.screen().includes("  ↓ 3 more below · 1–12 of 15"));
  p.pane.handleInput(PAGE_DOWN);
  assert.equal(p.pane.state.top, 3);
  assert.ok(p.screen().includes("  ↑ 3 more above · 4–15 of 15"));
  p.pane.handleInput(PAGE_UP);
  assert.equal(p.pane.state.top, 0);
  for (let i = 0; i < 14; i++) p.pane.handleInput(DOWN);
  assert.equal(p.pane.state.selected, "dmitri/bench-2");
  assert.equal(p.pane.state.top, 2, "the window follows the selection");
  assert.ok(p.screen().includes("  ↑ 2 more above · ↓ 1 more below · 3–14 of 15"));
  assert.equal(PANE_ROSTER_ROWS, 12);
  // The roster is read again without the selected participant.
  const q = paneWith(roomModel());
  q.pane.handleInput(DOWN);
  q.pane.handleInput(DOWN);
  q.pane.handleInput(DOWN);
  q.host.model = roomModel({}, ROSTER.filter((participant) => participant.handle !== REVIEWER.handle));
  q.screen();
  assert.deepEqual(q.pane.state, { selected: null, details: false, top: 0 });
});

// ---- the feed ---------------------------------------------------------------------------------

const TIMING = { paneRefreshMs: 20_000, paneClockMs: 1_000 };
const ROSTER_RESULT = new RosterResult(new RoomInfo(ROOM, "", 30, 0, "alice", "2026-11-26T10:00:00Z", undefined, undefined), [...ROSTER]);

interface Read {
  operation: "roster" | "history";
  request: unknown;
  signal: AbortSignal;
  resolve(): void;
  reject(error: Error): void;
}

/** A client whose roster and history calls wait until the test settles them. */
function gatedClient(reads: Read[]): BlabberClient {
  const unused = (): never => {
    throw new Error("the pane calls only roster and history");
  };
  const gated = <T>(operation: Read["operation"], request: unknown, signal: AbortSignal, value: T): Promise<T> => new Promise((resolve, reject) => {
    reads.push({ operation, request, signal, resolve: () => resolve(value), reject });
  });
  return {
    versions: unused, whoami: unused, attach: unused, detach: unused, post: unused, pull: unused,
    roster: (request, signal) => gated("roster", request, signal, ROSTER_RESULT),
    history: (request, signal) => gated("history", request, signal, new HistoryResult([], 0, 0)),
  };
}

function feedWith(options: { source?: boolean; countdown?: boolean } = {}) {
  const scheduler = new ManualScheduler(NOW);
  const reads: Read[] = [];
  const client = gatedClient(reads);
  const state = { source: options.source ?? true, countdown: options.countdown ?? false, changes: 0 };
  const feed = new PaneFeed({
    scheduler, timing: TIMING, source: () => (state.source ? { client, room: ROOM } : null), countdown: () => state.countdown, changed: () => { state.changes++; },
  });
  const answer = async (): Promise<void> => {
    for (const read of reads.splice(0)) read.resolve();
    await settle();
  };
  return { scheduler, reads, feed, state, answer };
}

test("the feed reads the roster and the newest messages when it starts, again one interval later, and redraws", async () => {
  const f = feedWith();
  f.feed.start();
  assert.deepEqual(f.reads.map((read) => read.operation), ["roster", "history"]);
  const history = f.reads[1]!.request as HistoryRequest;
  assert.deepEqual([history.room, history.before, history.after, history.limit, history.othersDirect], [ROOM, undefined, undefined, RECENT_MESSAGES, false]);
  assert.equal(f.feed.data, null);
  await f.answer();
  assert.equal(f.feed.data!.roster, ROSTER_RESULT);
  assert.equal(f.feed.data!.readAt, NOW);
  assert.equal(f.state.changes, 1);
  assert.deepEqual(f.scheduler.pending(), [20_000]);
  await f.scheduler.advance(19_999);
  assert.equal(f.reads.length, 0);
  await f.scheduler.advance(1);
  assert.equal(f.reads.length, 2, "one interval after the last read");
  await f.answer();
  assert.deepEqual(f.scheduler.pending(), [20_000]);
});

test("the feed: a refresh during a read is one more read after it; a failed read keeps the data, marked stale", async () => {
  const f = feedWith();
  f.feed.start();
  f.feed.refresh();
  f.feed.refresh();
  assert.equal(f.reads.length, 2, "one read at a time");
  await f.answer();
  assert.equal(f.reads.length, 2, "the refreshes asked during it are one read");
  assert.deepEqual(f.scheduler.pending(), [], "no timer while a read is under way");
  for (const read of f.reads.splice(0)) read.reject(new Error("network"));
  await settle();
  assert.equal(f.feed.stale, true);
  assert.equal(f.feed.data!.roster, ROSTER_RESULT, "what was read stays");
  assert.deepEqual(f.scheduler.pending(), [20_000]);
  await f.scheduler.advance(20_000);
  await f.answer();
  assert.equal(f.feed.stale, false);
});

test("the feed counts down on the clock during an outage, reading only once an interval", async () => {
  const f = feedWith({ countdown: true });
  f.feed.start();
  await f.answer();
  assert.deepEqual(f.scheduler.pending(), [1_000]);
  const before = f.state.changes;
  await f.scheduler.advance(5_000);
  assert.equal(f.state.changes - before, 5, "one redraw a second");
  assert.equal(f.reads.length, 0, "and no read");
  f.state.countdown = false;
  f.feed.reschedule();
  assert.deepEqual(f.scheduler.pending(), [15_000]);
});

test("the feed: stopped, a read in flight is abandoned and no timer stays; without a room it makes no request and holds no timer", async () => {
  const f = feedWith();
  f.feed.start();
  const [roster] = f.reads;
  f.feed.stop();
  assert.equal(roster!.signal.aborted, true, "the read is abandoned");
  await f.answer();
  assert.equal(f.feed.data, null, "what it still returns is not taken");
  assert.equal(f.state.changes, 0);
  assert.deepEqual(f.scheduler.pending(), []);
  f.feed.refresh();
  f.feed.reschedule();
  assert.deepEqual([f.reads.length, f.scheduler.pending()], [0, []]);

  const g = feedWith({ source: false });
  g.feed.start();
  g.feed.refresh();
  g.feed.reschedule();
  assert.deepEqual([g.reads.length, g.scheduler.pending()], [0, []]);
  // The session leaves the room while the pane is open: the read is abandoned, the timer cleared.
  const h = feedWith();
  h.feed.start();
  await h.answer();
  h.feed.refresh();
  const [pending] = h.reads;
  h.state.source = false;
  h.feed.refresh();
  assert.equal(pending!.signal.aborted, true);
  assert.deepEqual(h.scheduler.pending(), []);
});

test("an answer for another room is not taken", async () => {
  const f = feedWith();
  f.feed.start();
  await f.answer();
  const scheduler = new ManualScheduler(NOW);
  const reads: Read[] = [];
  const client = gatedClient(reads);
  const feed = new PaneFeed({ scheduler, timing: TIMING, source: () => ({ client, room: "other-room" }), countdown: () => false, changed: () => {} });
  feed.start();
  for (const read of reads.splice(0)) read.resolve();
  await settle();
  assert.deepEqual([feed.data, feed.stale], [null, true]);
});

test("the accept policy and the waking of other participants are named as the dashboard names them", () => {
  const own = agent("bob/own-only", "pi", Activity.Idle, { accept: Accept.Own, about: "" });
  const shown = lines(roomModel({}, [own]), 100, { selected: own.handle, details: true, top: 0 });
  includesLine(shown, "      accepts own account only");
  const spent = lines(roomModel({}, [agent("bob/spent", "pi", Activity.IdleBudgetSpent), agent("bob/unknown", "pi", Activity.Unknown)]), 100);
  includesLine(spent, "  ● bob/spent    pi        idle, wake budget spent");
  includesLine(spent, "  ● bob/unknown  pi        activity not reported");
  includesLine(lines(roomModel({}, [agent("bob/gone", "pi", Activity.Idle, { presence: Presence.Left })]), 100), "  ○ bob/gone  pi        left");
});
