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
import { renderLayoutFrame } from "@earendil-works/pi-tui/dist/layout.js";
import { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import { Limits } from "@ponygirls/blabber-api/blabber/api/Limits.js";
import { VersionInfo } from "@ponygirls/blabber-api/blabber/api/VersionInfo.js";
import { BlabberFailure } from "../src/client.ts";
import { BlabberPane, breakIdentifier, formatDuration, NO_SELECTION, renderPane, type PaneAction, type PaneModel, type PaneSelection, type PaneViewport } from "../src/pane.ts";
import { PaneFeed, RECENT_MESSAGES, type PaneSource } from "../src/pane-feed.ts";
import { ManualScheduler, settle } from "./support/manual-scheduler.ts";
import { agent, message, NOW, person, REVIEWER, ROOM, roomModel, ROSTER, SCENES, SELF, snapshot, type Scene } from "./support/pane-scenes.ts";

const WIDTHS = [60, 100, 160] as const;
/** What `truncateToWidth` puts around its ellipsis, whatever the theme. */
const RESET = "\x1b[0m";

/** The lines as they read on screen: the kit's resets around an ellipsis removed, trailing blanks dropped. */
function lines(model: PaneModel, width: number, selection: PaneSelection = NO_SELECTION, viewport: PaneViewport | null = null, theme: UiTheme = PLAIN_THEME): string[] {
  const rendered = renderPane(theme, width, NOW, model, selection, viewport);
  const body = viewport === null ? rendered.body : rendered.body.slice(viewport.top, viewport.top + viewport.height);
  return [...rendered.header, ...body, ...rendered.footer].map((line) => line.split(RESET).join("").trimEnd());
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
  assert.deepEqual(lines(scene("12a").model, 100).slice(0, -1), [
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
  ]);
});

test("a narrow terminal keeps the handle and the state, drops the kind and says so, and puts each fact of the session on a line", () => {
  assert.deepEqual(lines(scene("12k").model, 60).slice(0, -1), [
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
  for (const { id, model, selection, viewport } of SCENES) {
    const want = expected[id]!;
    for (const width of WIDTHS) {
      const shown = lines(model, width, selection, viewport);
      for (const line of shown) assert.ok(visibleWidth(line) <= width, `${id} at ${width}: ${JSON.stringify(line)} is wider than the pane`);
      assert.match(shown[0]!, new RegExp(`^── Blabber.* ${want.right} ──$`), `${id} at ${width}`);
      assert.equal(visibleWidth(shown[0]!), width, `${id}: the title rule spans the pane`);
      if (width === 160) {
        for (const line of want.wording) includesLine(shown, line);
        for (const hint of want.hints.split("  ")) assert.ok(shown.at(-1)!.includes(hint), `missing action ${hint}`);
        assert.match(shown.at(-1)!, /\bs settings\b/);
      }
    }
  }
  // At 100 columns the stop explains itself over two lines, as drawn.
  const stopped = lines(scene("12g").model, 100);
  includesLine(stopped, "  Polling stopped: this session was removed from deploy-sync, or the room was archived; the server");
  includesLine(stopped, "  does not say which. /blabber enable deploy-sync tries again.");
  // The narrow forms of the hints.
  assert.match(lines(scene("12a").model, 60).at(-1)!, /\bs settings\b.*\bw wake\b.*\bd disable\b/);
  const narrowDetails = lines(scene("12b").model, 60, scene("12b").selection).join("\n");
  assert.match(narrowDetails, /\bs settings\b.*hide details/);
  assert.match(narrowDetails, /\ba accept\b/);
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
  assert.deepEqual(empty.slice(1, -1), ["  you are alice/webapp-7a1b · wake: direct messages · 6 of 8 wake-ups left · accepts: room", ""]);
  assert.match(empty.at(-1)!, /\bs settings\b.*\bd disable\b/);
  // A failed read keeps what was read, dated.
  includesLine(lines(roomModel({ data: snapshot(ROSTER, [], { rosterFailure: "network" }) }), 100), "  as of 14:05");
  // A snapshot of another room is not shown.
  assert.equal(lines(roomModel({ room: "other-room" }), 100).some((line) => line.includes("Roster")), false);
  // An empty room.
  includesLine(lines(roomModel({}, ROSTER, []), 100), "  No messages yet.");
  // A system message, a direct message to several, the session's own one to several.
  const system = new Message(ROOM, 45, MessageKind.System, "carol", "carol/infra", undefined, undefined, SystemEvent.Topic, [], "release 2.5", undefined, "2026-11-26T14:08:00Z");
  const recent = lines(roomModel({}, ROSTER, [system, message(46, 1, "bob/reviewer", [SELF, "carol/infra"], "both of you"), message(47, 0, SELF, ["bob/reviewer", "carol/infra"], "ok")]), 100);
  includesLine(recent, "  14:08  system: carol/infra              set the topic: release 2.5");
  includesLine(recent, "  14:08  bob/reviewer → you, carol/infra  both of you");
  includesLine(recent, "  14:09  you → bob/reviewer, carol/infra  ok");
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
  const model: PaneModel = { ...base, data: { ...base.data!, roster: { result: new RosterResult(room, participants), readAt: NOW }, history: { result: new HistoryResult(messages, 51, 51), readAt: NOW } } };
  for (const width of WIDTHS) {
    for (const selected of ["alice/human", "bob/reviewer", null]) {
      const shown = lines(model, width, { selected, details: true });
      const text = shown.join("\n");
      for (const line of shown) assert.ok(visibleWidth(line) <= width, `at ${width}: ${JSON.stringify(line)}`);
      assert.equal(/[\x00-\x09\x0b-\x1f\x7f-\x9f\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069\u2028\u2029]/.test(text), false, `at ${width}: a control reached the terminal`);
      assert.equal(text.includes("second line\n"), false, "a line break of a sender stays inside its line");
      assert.ok(shown.join("").replace(/[ ●▌]/g, "").includes(longHandle), `at ${width}: the long handle is cut`);
      assert.ok(shown.some((line) => line.startsWith("  ● ?")), "an invalid handle is shown as ?");
    }
  }
  const details = lines(model, 160, { selected: "bob/reviewer", details: true });
  // The self-report is shown only as far as it matches its pattern.
  includesLine(details, "      host    ?@?");
  assert.ok(details.some((line) => line.startsWith("      model   ? · effort high")), details.join("\n"));
  includesLine(details, "      session ?");
  const personDetails = lines(model, 160, { selected: "alice/human", details: true });
  assert.ok(personDetails.some((line) => line.startsWith("      name    Alice]8;;https://evil.exampleclick]8;; [2J[31mredgnp.exe second")), personDetails.join("\n"));
  assert.equal(personDetails.some((line) => line.includes("self-reported")), false, "a person is not self-reported");
});

test("nothing that identifies somebody is cut: handles and harness names of the greatest valid length, a direct message between two sessions of one account", () => {
  // The patterns' longest: an account of 128 characters, a nick of 64, a harness of 16.
  const account = `a${"c".repeat(127)}`;
  const first = `${account}/${"n".repeat(63)}x`;
  const second = `${account}/${"n".repeat(63)}y`;
  const harness = `h${"a".repeat(15)}`;
  const info = (nick: string) => new AgentInfo("", "", harness, nick, "", "");
  const participants = [
    agent(first, harness, Activity.Busy, { info: info("first") }),
    agent(second, harness, Activity.Idle, { info: info("second") }),
    agent(SELF, "pi", Activity.Idle),
  ];
  const topic = new Message(ROOM, 59, MessageKind.System, account, second, undefined, undefined, SystemEvent.Topic, [], "a topic set by the long handle", undefined, "2026-11-26T14:07:00Z");
  const messages = [topic, message(60, 1, first, [second], "between two sessions of one account"), message(61, 0, second, [SELF, first], "to you and the other")];
  const model = roomModel({}, participants, messages);
  for (const width of WIDTHS) {
    for (const selection of [NO_SELECTION, { selected: first, details: true }]) {
      const shown = lines(model, width, selection);
      for (const line of shown) assert.ok(visibleWidth(line) <= width, `at ${width}: ${JSON.stringify(line)} is wider than the pane`);
      const joined = shown.join("").replace(/[ ▌]/g, "");
      // Each handle is there whole, in the roster and in Recent: on one line, or broken across lines with nothing left out.
      for (const [handle, times] of [[first, 3], [second, 4]] as const) {
        const occurrences = joined.split(handle).length - 1;
        assert.ok(occurrences >= times, `at ${width}: ${handle.slice(-4)} is shown ${occurrences} times whole; expected the roster row and both messages`);
      }
      assert.equal(shown.some((line) => /[cnxy]…/.test(line)), false, `at ${width}: an identifier was shortened`);
      // The text follows the addressing; it is what gets shortened.
      assert.ok(shown.some((line) => line.includes("between two sessions")), `at ${width}: the message text is missing`);
    }
    // The kind column is measured: the longest harness is whole beside the state wherever the kind column is shown.
    const shown = lines(model, width);
    if (width >= 80) assert.ok(shown.some((line) => line.includes(`${harness}  busy`)), shown.join("\n"));
    else includesLine(shown, "  hidden at this width: kind");
  }
  assert.deepEqual(breakIdentifier("alice/reviewer", 20), ["alice/reviewer"]);
  assert.deepEqual(breakIdentifier("alice/reviewer", 10), ["alice/", "reviewer"]);
  assert.deepEqual(breakIdentifier("abcdefghij", 4), ["abcd", "efgh", "ij"]);
});

test("stale data is marked in words and in the kit's muted colour", () => {
  const TAGGED: UiTheme = { fg: (color, text) => `<${color}>${text}</>`, bg: (_color, text) => text, bold: (text) => `<b>${text}</b>` };
  const fresh = renderPane(TAGGED, 100, NOW, roomModel(), NO_SELECTION, null).body.join("\n");
  assert.ok(fresh.includes("<accent>busy</>"), "fresh rows keep their state colour");
  for (const model of [scene("12f").model, roomModel({ data: snapshot(ROSTER, undefined, { rosterFailure: "network", historyFailure: "network" }) })]) {
    const body = renderPane(TAGGED, 100, NOW, model, NO_SELECTION, null).body.join("\n");
    assert.ok(body.includes("<muted>busy</>"), "a stale row is muted");
    assert.ok(body.includes("<muted>as of 14:05</>"), "and dated under the roster");
    assert.ok(body.includes("<b>Recent</b><muted>   as of 14:05</>"), "and in the heading of Recent");
    assert.ok(body.includes("<muted>Which commit should I review for the auth change?</>"), "a stale message is muted");
  }
  // History failed, the roster did not: the roster shows, Recent says in one line why it is not there.
  const shown = lines(roomModel({ data: snapshot(ROSTER, [], { history: null, historyFailure: "invalid" }) }), 100);
  includesLine(shown, "  ● alice/api-worker                      pi        busy");
  includesLine(shown, "  Recent   unavailable (invalid)");
  includesLine(lines(roomModel({ data: snapshot(ROSTER, RECENT_SHOWN, { roster: null, rosterFailure: "rate-limited" }) }), 100), "  Roster   unavailable (rate-limited)");
});

const RECENT_SHOWN = [message(41, 7, "alice/api-worker", [], "Schema migration 0042 is merged.")];

// ---- the component ----------------------------------------------------------------------------

/** A pane whose host is recorded; `model` may be replaced between keys. */
function paneWith(model: PaneModel) {
  const acts: PaneAction[] = [];
  let closed = 0;
  let renders = 0;
  const host = { model };
  const pane = new BlabberPane({
    theme: PLAIN_THEME,
    keys: { matches: (data, action) => action === "tui.select.cancel" && data === "\x1b" },
    model: () => host.model, now: () => NOW, act: (action) => acts.push(action), close: () => { closed++; }, requestRender: () => { renders++; },
  });
  const screen = (width = 100): string[] => pane.render(width).map((line) => line.split(RESET).join("").trimEnd());
  /** What Pi shows in `rows` terminal rows at `width` columns: the allotted layout, twice so that a revealed selection settles. */
  const frame = (width: number, rows: number): string[] => {
    renderLayoutFrame(pane, width, rows, () => {});
    return renderLayoutFrame(pane, width, rows, () => {}).lines.map((line: string) => line.split(RESET).join("").trimEnd());
  };
  return { pane, host, acts, screen, frame, closed: () => closed, renders: () => renders };
}

const DOWN = "\x1b[B";
const UP = "\x1b[A";
const ENTER = "\r";
const PAGE_DOWN = "\x1b[6~";
const PAGE_UP = "\x1b[5~";

test("keys: ↑↓ select, ⏎ opens and hides the identification, w a d run their commands, esc and q close", () => {
  const p = paneWith(roomModel());
  p.pane.handleInput(DOWN);
  assert.deepEqual(p.pane.state, { selected: "alice/human", details: false });
  p.pane.handleInput(DOWN);
  p.pane.handleInput(DOWN);
  assert.equal(p.pane.state.selected, "bob/reviewer");
  p.pane.handleInput(ENTER);
  assert.equal(p.pane.state.details, true);
  assert.ok(p.screen().includes("      host    bob@build-runner-3"));
  // With a row selected, d is not offered and does nothing; w and a are.
  p.pane.handleInput("d");
  p.pane.handleInput("w");
  p.pane.handleInput("a");
  assert.deepEqual(p.acts, ["wake", "accept"]);
  p.pane.handleInput(ENTER);
  assert.equal(p.pane.state.details, false);
  assert.match(p.screen().at(-1)!, /select.*details.*wake mode.*accept mode/);
  for (let i = 0; i < 20; i++) p.pane.handleInput(UP);
  assert.equal(p.pane.state.selected, "alice/human");
  for (let i = 0; i < 20; i++) p.pane.handleInput(DOWN);
  assert.equal(p.pane.state.selected, "bob/human");
  p.pane.handleInput("x");
  assert.ok(p.renders() > 0);
  p.pane.handleInput("\x1b");
  p.pane.handleInput("q");
  assert.equal(p.closed(), 2);
  const q = paneWith(roomModel());
  q.pane.handleInput("d");
  assert.deepEqual(q.acts, ["disable"]);
  q.pane.handleInput(ENTER);
  assert.deepEqual(q.pane.state, { selected: "alice/human", details: true });
  assert.ok(q.screen().includes("      name    Alice"));
  const r = paneWith(roomModel());
  r.pane.handleInput(UP);
  assert.equal(r.pane.state.selected, "bob/human");
});

test("settings still opens from stopped, off and not configured panes without a room action", () => {
  const stopped = paneWith(scene("12g").model);
  for (const key of ["w", "a", "d"]) stopped.pane.handleInput(key);
  assert.deepEqual(stopped.acts, []);
  stopped.pane.handleInput("s");
  assert.deepEqual(stopped.acts, ["settings"]);
  stopped.pane.handleInput(DOWN);
  assert.equal(stopped.pane.state.selected, "alice/human");
  for (const id of ["12h", "12i"]) {
    const p = paneWith(scene(id).model);
    for (const key of ["w", "a", "d", DOWN, ENTER, PAGE_DOWN]) p.pane.handleInput(key);
    assert.deepEqual([p.acts, p.pane.state], [[], NO_SELECTION]);
    p.pane.handleInput("s");
    assert.deepEqual(p.acts, ["settings"]);
    p.pane.handleInput("\x1b");
    assert.equal(p.closed(), 1);
  }
});

test("on a short terminal PgUp/PgDn page the body Pi allots, and a selection is kept in view with its identification", () => {
  const long = roomModel({}, [...ROSTER, ...Array.from({ length: 6 }, (_unused, index) => agent(`erin/runner-${index}`, "pi", Activity.Busy))]);
  const p = paneWith(long);
  // 14 rows: title, 11 body lines, the position line and the hints.
  let shown = p.frame(100, 14);
  assert.equal(shown.length, 14);
  assert.match(shown[0]!, /^── Blabber/);
  assert.equal(shown.at(-2), "  ↓ 6 more below · 1–8 of 14");
  assert.match(shown.at(-1)!, /PgUp\/PgDn scroll/);
  assert.equal(shown.some((line) => line.includes("Recent")), false);
  p.pane.handleInput(PAGE_DOWN);
  shown = p.frame(100, 14);
  assert.equal(shown.at(-2), "  ↑ 7 more above · 8–14 of 14");
  assert.ok(shown.includes("  Recent"), "a page down reaches Recent with twelve participants or fewer above it");
  p.pane.handleInput(PAGE_DOWN);
  shown = p.frame(100, 14);
  assert.ok(shown.some((line) => line.includes("API reference regenerated")), "the last message can be reached");
  p.pane.handleInput(PAGE_UP);
  p.pane.handleInput(PAGE_UP);
  p.pane.handleInput(PAGE_UP);
  assert.equal(p.frame(100, 14).at(-2), "  ↓ 6 more below · 1–8 of 14");
  // ↑ from no selection selects the last participant and brings it, then its opened identification, into view.
  p.pane.handleInput(UP);
  shown = p.frame(100, 14);
  assert.ok(shown.some((line) => line.startsWith("▌ ● erin/runner-5")), shown.join("\n"));
  p.pane.handleInput(ENTER);
  shown = p.frame(100, 14);
  for (const label of ["self-reported, not verified by the server", "host", "model", "session", "accepts"]) {
    assert.ok(shown.some((line) => line.trimStart().startsWith(label)), `${label} is in view:\n${shown.join("\n")}`);
  }
  // Up again, to the top: the window follows.
  for (let i = 0; i < 13; i++) p.pane.handleInput(UP);
  shown = p.frame(100, 14);
  assert.ok(shown.some((line) => line.startsWith("▌ ● alice/human")), shown.join("\n"));
  // The roster fits, the body does not: PgDn still pages, and the hint says so.
  const q = paneWith(roomModel());
  assert.match(q.frame(100, 12).at(-1)!, /PgUp\/PgDn scroll/);
  q.pane.handleInput(PAGE_DOWN);
  assert.ok(q.frame(100, 12).includes("  Recent"));
  // A tall terminal shows all of it: no position line, no paging.
  assert.doesNotMatch(q.frame(100, 40).at(-1)!, /PgUp\/PgDn scroll/);
});

test("the selection ends with its binding and with its participant", () => {
  const p = paneWith(roomModel());
  p.pane.handleInput(DOWN);
  p.pane.handleInput(DOWN);
  p.pane.handleInput(DOWN);
  p.host.model = roomModel({}, ROSTER.filter((participant) => participant.handle !== REVIEWER.handle));
  p.screen();
  assert.deepEqual(p.pane.state, NO_SELECTION);
  p.pane.handleInput(DOWN);
  assert.equal(p.pane.state.selected, "alice/human");
  // The same participants read under another membership: nothing selected carries over.
  p.host.model = roomModel({ data: snapshot(ROSTER, RECENT_SHOWN, { generation: 2 }) });
  p.screen();
  assert.deepEqual(p.pane.state, NO_SELECTION);
});

// ---- the feed ---------------------------------------------------------------------------------

const TIMING = { paneRefreshMs: 20_000, paneClockMs: 1_000, retryAfterMaxMs: 3_600_000 };
const ROSTER_RESULT = new RosterResult(new RoomInfo(ROOM, "", 30, 0, "alice", "2026-11-26T10:00:00Z", undefined, undefined), [...ROSTER]);

function identity(historyLimit: number): Identity {
  return new Identity("pavel", "human", "Pavel", "pilot", false, "pavel", false, new VersionInfo("0.2.0", "0.2.0", ["0.2.0"]),
    new Limits(8192, 16, 20, 60_000, 100, 200, 200, 20, 25_000, historyLimit));
}

interface Request {
  operation: "roster" | "history" | "whoami";
  request: unknown;
  signal: AbortSignal;
  /** Answered, refused or aborted. */
  settled: boolean;
  resolve(): void;
  reject(error: Error): void;
}

/** A client whose roster, history and whoami calls wait until the test settles them. */
function gatedClient(requests: Request[], options: { roster?: RosterResult; historyLimit?: number } = {}): BlabberClient {
  const unused = (): never => {
    throw new Error("the pane calls only roster, history and whoami");
  };
  const gated = <T>(operation: Request["operation"], request: unknown, signal: AbortSignal, value: T): Promise<T> => new Promise((resolve, reject) => {
    const entry: Request = {
      operation, request, signal, settled: false,
      resolve: () => { entry.settled = true; resolve(value); },
      reject: (error) => { entry.settled = true; reject(error); },
    };
    signal.addEventListener("abort", () => entry.reject(new BlabberFailure("aborted", "the request was aborted", null, null, null)), { once: true });
    requests.push(entry);
  });
  return {
    versions: unused, attach: unused, detach: unused, post: unused, pull: unused, search: unused, capabilities: unused,
    whoami: (signal) => gated("whoami", undefined, signal, identity(options.historyLimit ?? 50)),
    roster: (request, signal) => gated("roster", request, signal, options.roster ?? ROSTER_RESULT),
    history: (request, signal) => gated("history", request, signal, new HistoryResult([], 0, 0)),
  };
}

function feedWith(options: { countdown?: boolean; historyLimit?: number } = {}) {
  const scheduler = new ManualScheduler(NOW);
  const requests: Request[] = [];
  const client = gatedClient(requests, options);
  const membership = {};
  const state = {
    source: { key: membership, owner: "pavel", handle: "pavel/p-1", client, room: ROOM } as PaneSource | null,
    countdown: options.countdown ?? false, changes: 0,
  };
  const feed = new PaneFeed({ scheduler, timing: TIMING, source: () => state.source, countdown: () => state.countdown, changed: () => { state.changes++; } });
  /** Answers every waiting request, in turn, until none waits. */
  const answer = async (): Promise<void> => {
    for (let round = 0; round < 4; round++) {
      for (const request of requests.splice(0)) request.resolve();
      await settle();
    }
  };
  const open = () => requests.filter((request) => !request.settled).map((request) => request.operation);
  return { scheduler, requests, client, feed, state, answer, open, data: () => feed.dataFor(state.source) };
}

test("the feed asks the server's history limit once, reads the roster and the newest messages, again one interval later, and redraws", async () => {
  const f = feedWith();
  f.feed.start();
  assert.deepEqual(f.open(), ["roster", "whoami"]);
  await f.answer();
  const history = f.scheduler.pending().length;
  assert.equal(history, 1);
  assert.equal(f.data()!.roster!.result, ROSTER_RESULT);
  assert.equal(f.data()!.roster!.readAt, NOW);
  assert.equal(f.state.changes, 1);
  assert.deepEqual(f.scheduler.pending(), [20_000]);
  await f.scheduler.advance(19_999);
  assert.deepEqual(f.open(), []);
  await f.scheduler.advance(1);
  assert.deepEqual(f.open(), ["roster", "history"], "one interval after the last read; the limit is known");
  await f.answer();
  assert.deepEqual(f.scheduler.pending(), [20_000]);
  assert.equal(RECENT_MESSAGES, 5);
});

test("the history page asked for is the smaller of five and the server's limit", async () => {
  for (const [limit, asked] of [[3, 3], [50, 5]] as const) {
    const f = feedWith({ historyLimit: limit });
    f.feed.start();
    for (let round = 0; round < 3; round++) {
      const historyRequest = f.requests.find((request) => request.operation === "history");
      if (historyRequest !== undefined) {
        const request = historyRequest.request as HistoryRequest;
        assert.deepEqual([request.room, request.before, request.after, request.limit, request.othersDirect], [ROOM, undefined, undefined, asked, false]);
      }
      for (const request of f.requests.splice(0)) request.resolve();
      await settle();
    }
    assert.notEqual(f.data()!.history, null);
  }
});

test("one flight holds both requests: one fails at once, the other waits; a refresh and then a close leave no request and no timer", async () => {
  const f = feedWith();
  f.feed.start();
  await f.answer();
  await f.scheduler.advance(20_000);
  const [roster, history] = f.requests;
  assert.deepEqual([roster!.operation, history!.operation], ["roster", "history"]);
  history!.reject(new BlabberFailure("invalid", "limit above the server's", 400, null, null));
  await settle();
  f.feed.refresh();
  assert.deepEqual(f.open(), ["roster"], "the refresh waits for the roster still on its way: one flight at a time");
  assert.deepEqual(f.scheduler.pending(), []);
  f.feed.stop();
  assert.equal(roster!.signal.aborted, true, "the close aborts the request still on its way");
  await settle();
  assert.deepEqual([f.open(), f.scheduler.pending()], [[], []]);

  // The same, with the roster settling: the history failure is kept, the roster read is taken.
  const g = feedWith();
  g.feed.start();
  await g.answer();
  await g.scheduler.advance(20_000);
  g.requests[1]!.reject(new BlabberFailure("invalid", "limit above the server's", 400, null, null));
  await settle();
  g.feed.refresh();
  g.requests.splice(0)[0]!.resolve();
  await settle();
  assert.equal(g.data()!.historyFailure, "invalid");
  assert.notEqual(g.data()!.roster, null);
  assert.deepEqual(g.open(), ["roster", "history"], "the refresh asked meanwhile is one more flight");
});

test("a rate-limited answer's Retry-After holds back every trigger of a read", async () => {
  const f = feedWith();
  f.feed.start();
  await f.answer();
  f.feed.refresh();
  f.requests[0]!.reject(new BlabberFailure("rate-limited", "too many requests", 429, 30_000, null));
  f.requests[1]!.resolve();
  f.requests.splice(0);
  await settle();
  // A batch, a key: nothing is sent before the server allows it.
  f.feed.refresh();
  f.feed.refresh();
  assert.deepEqual(f.open(), []);
  assert.deepEqual(f.scheduler.pending(), [30_000]);
  await f.scheduler.advance(29_999);
  assert.deepEqual(f.open(), []);
  await f.scheduler.advance(1);
  assert.deepEqual(f.open(), ["roster", "history"]);
});

test("the outage countdown has its own clock: a read that hangs does not stop it", async () => {
  const f = feedWith({ countdown: true });
  f.feed.start();
  assert.deepEqual(f.open(), ["roster", "whoami"], "the first read hangs");
  const before = f.state.changes;
  await f.scheduler.advance(5_000);
  assert.equal(f.state.changes - before, 5, "one redraw a second all the same");
  assert.deepEqual(f.open(), ["roster", "whoami"], "and no second read meanwhile");
  f.state.countdown = false;
  f.feed.update();
  await f.scheduler.advance(5_000);
  assert.equal(f.state.changes - before, 5, "no clock without an outage");
});

test("the feed belongs to one confirmed membership: another one, or none, drops the read in flight, the snapshot and the timer at once", async () => {
  const f = feedWith();
  f.feed.start();
  await f.answer();
  const first = f.data()!;
  assert.notEqual(first, null);
  // A read under way when the session leaves the room.
  await f.scheduler.advance(20_000);
  const flight = f.requests.splice(0);
  f.state.source = null;
  f.feed.update();
  assert.ok(flight.every((request) => request.signal.aborted), "the read in flight is aborted");
  assert.deepEqual(f.scheduler.pending(), []);
  assert.equal(f.feed.dataFor(null), null);
  for (const request of flight) request.resolve();
  await settle();
  // Another account in the same room, then another room: each starts from nothing and reads at once.
  const other = { key: {}, owner: "carol", handle: "carol/p-1", client: f.client, room: ROOM };
  f.state.source = other;
  f.feed.update();
  assert.equal(f.data(), null, "nothing of the earlier membership is shown under this one");
  assert.deepEqual(f.open(), ["roster", "whoami"], "the history limit is asked again for the new account");
  const late = f.requests.splice(0);
  f.state.source = { ...other, key: {}, room: "other-room" };
  f.feed.update();
  for (const request of late) request.resolve();
  await settle();
  assert.equal(f.data(), null, "a late answer of the account before is never taken");
  await f.answer();
  assert.deepEqual([f.data()!.roster, f.data()!.rosterFailure], [null, "invalid-response"], "a roster of another room than the membership's is not taken");
  // The snapshot of a binding is not shown under another one.
  assert.equal(f.feed.dataFor({ ...other, key: {} }), null);
  assert.notEqual(first.generation, 0);
});

test("the feed: stopped, a read in flight is abandoned and no timer stays; without a membership it makes no request and holds no timer", async () => {
  const f = feedWith();
  f.feed.start();
  const [roster] = f.requests;
  f.feed.stop();
  assert.equal(roster!.signal.aborted, true);
  await f.answer();
  assert.equal(f.state.changes, 0);
  assert.deepEqual(f.scheduler.pending(), []);
  f.feed.refresh();
  f.feed.update();
  assert.deepEqual([f.open(), f.scheduler.pending()], [[], []]);
  const g = feedWith({ countdown: true });
  g.state.source = null;
  g.feed.start();
  g.feed.refresh();
  assert.deepEqual(g.open(), []);
  g.feed.stop();
  assert.deepEqual(g.scheduler.pending(), []);
});

test("the accept policy and the waking of other participants are named as the dashboard names them", () => {
  const own = agent("bob/own-only", "pi", Activity.Idle, { accept: Accept.Own, about: "" });
  const shown = lines(roomModel({}, [own]), 100, { selected: own.handle, details: true });
  includesLine(shown, "      accepts own account only");
  const spent = lines(roomModel({}, [agent("bob/spent", "pi", Activity.IdleBudgetSpent), agent("bob/unknown", "pi", Activity.Unknown)]), 100);
  includesLine(spent, "  ● bob/spent    pi        idle, wake budget spent");
  includesLine(spent, "  ● bob/unknown  pi        activity not reported");
  includesLine(lines(roomModel({}, [agent("bob/gone", "pi", Activity.Idle, { presence: Presence.Left })]), 100), "  ○ bob/gone  pi        left");
});

test("a handle twice in the roster (this session's nick, attached again after it left) is two rows: one is this session, both can be selected", () => {
  const participants = [agent(SELF, "pi", Activity.Idle), agent("bob/reviewer", "claude", Activity.Idle), agent(SELF, "pi", Activity.Idle, { presence: Presence.Left })];
  const model = roomModel({}, participants);
  const shown = lines(model, 100);
  includesLine(shown, "  ● alice/webapp-7a1b  pi        idle, wakes on direct   (this session)");
  includesLine(shown, "  ○ alice/webapp-7a1b  pi        left");
  const p = paneWith(model);
  for (const expected of [SELF, "bob/reviewer", `${SELF}#1`]) {
    p.pane.handleInput(DOWN);
    assert.equal(p.pane.state.selected, expected);
  }
  assert.ok(p.screen().includes("▌ ○ alice/webapp-7a1b  pi        left"));
});
