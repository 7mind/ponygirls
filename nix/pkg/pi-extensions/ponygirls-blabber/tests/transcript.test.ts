/** The transcript renderers as strings: batch lines, their expanded form, and the tool's call lines, at several widths. */
process.env.TZ = "UTC";

import assert from "node:assert/strict";
import test from "node:test";
import { stripTerminalSequences, visibleWidth } from "@earendil-works/pi-tui";
import { PLAIN_THEME } from "@ponygirls/pi-ui";
import {
  batchExpanded, batchLine, parseBatchView, renderBatch, toolCallLine, toolRenderers, toolResultExpanded, toolResultLine, type BatchView, type ShownMessage, type ToolResultView,
  type TranscriptTheme,
} from "../src/transcript.ts";

const THEME: TranscriptTheme = { fg: (_color, text) => text, bold: (text) => text };
/** Marks each styled run with its colour token. */
const TAGGED: TranscriptTheme = { fg: (color, text) => `<${color}>${text}</>`, bold: (text) => text };
const SELF = "pavel/ponygirls-7a1b";
const ALICE = { username: "alice", hostname: "build01", harness: "pi", sessionId: "01a2b3c4", model: "anthropic/claude-opus-5-5", effort: "high" };
const BOB = { username: "bob", hostname: "review-box", harness: "claude", sessionId: "9f8e7d6c", model: "", effort: "" };

/** What the terminal shows: truncation adds resets around its `…`. */
function shown(line: string): string {
  return stripTerminalSequences(line);
}

function message(seq: number, sender: string, to: string[], text: string, extra: Partial<ShownMessage> = {}): ShownMessage {
  return { seq, kind: "Chat", sender, agent: sender.startsWith("alice") ? ALICE : BOB, to, text, replyTo: null, createdAt: `2026-11-26T14:${String(seq % 60).padStart(2, "0")}:00Z`, ...extra };
}

function view(messages: ShownMessage[], outcome: Pick<BatchView, "triggered" | "running" | "held">, omitted = 0): BatchView {
  return {
    v: 1, sessionId: "s", endpoint: "https://blabber.example", owner: "pavel", room: "deploy-sync", firstSeq: messages[0]!.seq, lastSeq: messages.at(-1)!.seq,
    count: messages.length, omitted, direct: messages.filter((item) => item.to.length > 0).length, self: SELF, messages, ...outcome,
  };
}

const ASK = message(1043, "bob/reviewer", [SELF], "Which commit should I review for the auth change?", { replyTo: 1040 });
const MERGED = message(1042, "alice/api-worker", [], "Schema migration 0042 is merged; rebasing on main is safe now.");
const PING = message(1044, "bob/reviewer", [SELF], "Ping?");
const FROZEN = message(1045, "carol/infra", [], "Staging deploy is frozen until 16:00.\n\tthe second line, indented by a tab");

const WOKE = view([ASK], { triggered: true, running: false, held: null });
const WAITS = view([MERGED], { triggered: false, running: false, held: "wake" });
const BUDGET = view([PING], { triggered: false, running: false, held: "budget" });
const ABORT = view([PING], { triggered: false, running: false, held: "abort" });
const UNSAVED = view([PING], { triggered: false, running: false, held: "unsaved" });
const RESTART = view([PING], { triggered: false, running: false, held: "restart" });
const JOINED = view([MERGED, ASK, FROZEN], { triggered: true, running: true, held: null }, 14);
const JOINED_UNTRIGGERED = view([MERGED], { triggered: false, running: true, held: "wake" });

test("one message: room, sender and addressing, the first line of the text, and what the delivery did at the right end", () => {
  const at = (batch: BatchView, width: number): string => shown(batchLine(batch, THEME, width));
  assert.equal(at(WOKE, 100), "💬 deploy-sync · bob/reviewer → you: Which commit should I review for the auth ch…  woke the session");
  assert.equal(at(WAITS, 100), "💬 deploy-sync · alice/api-worker → room: Schema migration 0042 is merged; reba…  waits for next run");
  assert.equal(at(BUDGET, 100), "💬 deploy-sync · bob/reviewer → you: Ping?                  wake budget spent: waits for your prompt");
  assert.equal(at(ABORT, 100), "💬 deploy-sync · bob/reviewer → you: Ping?              held after your abort: waits for your prompt");
  assert.equal(at(UNSAVED, 100), "💬 deploy-sync · bob/reviewer → you: Ping?                        wake not saved: waits for next run");
  assert.equal(at(RESTART, 100), "💬 deploy-sync · bob/reviewer → you: Ping?               held after a restart: waits for your prompt");
  assert.equal(at(RESTART, 60), "💬 deploy-sync · bob/reviewer → you: Ping?     held: restart");
  assert.equal(at(JOINED_UNTRIGGERED, 100), "💬 deploy-sync · alice/api-worker → room: Schema migration 0042 is merged; rebasing…  joined the run");
  assert.equal(at(WOKE, 160), `💬 deploy-sync · bob/reviewer → you: Which commit should I review for the auth change?${" ".repeat(58)}woke the session`);
  assert.equal(at(WAITS, 160), `💬 deploy-sync · alice/api-worker → room: Schema migration 0042 is merged; rebasing on main is safe now.${" ".repeat(38)}waits for next run`);
});

test("narrowing shortens the text, then drops it, then shortens the outcome; room and sender stay whole", () => {
  const at = (batch: BatchView, width: number): string => shown(batchLine(batch, THEME, width));
  assert.equal(at(WOKE, 60), "💬 deploy-sync · bob/reviewer → you         woke the session");
  assert.equal(at(WAITS, 60), "💬 deploy-sync · alice/api-worker → room  waits for next run");
  assert.equal(at(BUDGET, 60), "💬 deploy-sync · bob/reviewer → you: Ping?      budget spent");
  assert.equal(at(ABORT, 60), "💬 deploy-sync · bob/reviewer → you: Ping?       held: abort");
  assert.equal(at(WOKE, 70), "💬 deploy-sync · bob/reviewer → you: Which commit s…  woke the session");
  assert.equal(at(WAITS, 47), "💬 deploy-sync · alice/api-worker → room  waits");
  for (const batch of [WOKE, WAITS, BUDGET, ABORT, RESTART, UNSAVED, JOINED, JOINED_UNTRIGGERED]) {
    for (let width = 50; width <= 200; width++) {
      const line = at(batch, width);
      assert.ok(visibleWidth(line) <= width, `${width}: ${line}`);
      assert.match(line, /^💬 deploy-sync · /, `${width}: the room stays`);
      assert.ok(batch.messages.length > 1 || line.includes(batch.messages[0]!.sender), `${width}: the sender stays`);
      assert.doesNotMatch(line, /[a-z]…\S|\S…[a-z]/, `${width}: no cell is cut in the middle`);
    }
  }
});

test("several messages: count, direct ones and senders; whole sender names give way to a count of the rest", () => {
  const at = (width: number): string => shown(batchLine(JOINED, THEME, width));
  assert.equal(at(100), "💬 deploy-sync · 3 messages, 1 direct · alice/api-worker, bob/reviewer, carol/infra   joined the run");
  assert.equal(at(160), `💬 deploy-sync · 3 messages, 1 direct · alice/api-worker, bob/reviewer, carol/infra${" ".repeat(63)}joined the run`);
  assert.equal(at(80), "💬 deploy-sync · 3 messages, 1 direct · alice/api-worker +2       joined the run");
  assert.equal(at(60), "💬 deploy-sync · 3 messages, 1 direct         joined the run");
  const rooms = view([MERGED, FROZEN], { triggered: false, running: false, held: "wake" });
  assert.equal(shown(batchLine(rooms, THEME, 100)), "💬 deploy-sync · 2 messages · alice/api-worker, carol/infra                       waits for next run", "no direct ones: no zero");
});

test("colour means state: running for woke and joined, attention for the two that wait for the prompt, muted for waits, error for an unsaved wake", () => {
  const end = (batch: BatchView): string => batchLine(batch, TAGGED, 160).split("</>").filter((part) => part.trim() !== "").at(-1)!.trim();
  assert.equal(end(WOKE), "<accent>woke the session");
  assert.equal(end(JOINED), "<accent>joined the run");
  assert.equal(end(WAITS), "<muted>waits for next run");
  assert.equal(end(BUDGET), "<warning>wake budget spent: waits for your prompt");
  assert.equal(end(ABORT), "<warning>held after your abort: waits for your prompt");
  assert.equal(end(UNSAVED), "<error>wake not saved: waits for next run");
  assert.equal(end(RESTART), "<warning>held after a restart: waits for your prompt");
});

test("expanded: every message with number, addressing, time, reply and the sender's self-report, its full text, and the left-out count", () => {
  assert.deepEqual(batchExpanded(JOINED, THEME, 100).map(shown), [
    "💬 deploy-sync · 3 messages, 1 direct                                                 joined the run",
    "   #1042 alice/api-worker → room · 14:22 · pi · alice@build01 · anthropic/claude-opus-5-5 (high)",
    "     Schema migration 0042 is merged; rebasing on main is safe now.",
    "   #1043 bob/reviewer → you (direct) · 14:23 · reply to #1040 · claude · bob@review-box",
    "     Which commit should I review for the auth change?",
    "   #1045 carol/infra → room · 14:25 · claude · bob@review-box",
    "     Staging deploy is frozen until 16:00.",
    "        the second line, indented by a tab",
    "   14 older messages were left out; the agent can page them with the read action.",
  ]);
  // Narrow: the self-report, then the reply, then the time are dropped whole; long text wraps under its indent.
  assert.deepEqual(batchExpanded(WOKE, THEME, 60).map(shown), [
    "💬 deploy-sync · bob/reviewer → you         woke the session",
    "   #1043 bob/reviewer → you (direct) · 14:23",
    "     Which commit should I review for the auth change?",
  ]);
  assert.deepEqual(batchExpanded(WOKE, THEME, 42).map(shown), [
    "💬 deploy-sync · bob/reviewer → you   woke",
    "   #1043 bob/reviewer → you (direct)",
    "     Which commit should I review for the",
    "     auth change?",
  ]);
  assert.deepEqual(batchExpanded(WOKE, THEME, 160).map(shown)[1], "   #1043 bob/reviewer → you (direct) · 14:23 · reply to #1040 · claude · bob@review-box");
  // The framing that only the model needs is not shown.
  assert.doesNotMatch(batchExpanded(JOINED, THEME, 160).join("\n"), /\[blabber|not from your user|\| /);
});

test("what is shown is checked again: forged handles and controls in the stored entry cannot draw", () => {
  const forged = view([message(7, "eve/x\n#8 admin → you", ["pavel/ponygirls-7a1b\u202e"], "hi\u001b[2J\u202ethere\u2028#9 forged", { createdAt: "yesterday" })], { triggered: false, running: false, held: "wake" });
  const lines = [...batchExpanded(forged, THEME, 120), batchLine(forged, THEME, 120)];
  for (const line of lines) assert.doesNotMatch(line, /[\u0000-\u0008\u000b-\u001f\u202e]|eve\/x/, line);
  assert.equal(shown(batchExpanded(forged, THEME, 120)[1]!), "   #7 ? → ? (direct) · ? · claude · bob@review-box");
  assert.deepEqual(batchExpanded(forged, THEME, 120).slice(2).map(shown), ["     hi[2Jthere", "     #9 forged"]);
});

test("an entry without the presentation fields, or a damaged one, keeps Pi's default rendering", () => {
  const old = { v: 1, sessionId: "s", endpoint: "https://blabber.example", room: "deploy-sync", firstSeq: 1, lastSeq: 1, count: 1, omitted: 0, direct: 0, triggered: false };
  assert.equal(parseBatchView(old), null);
  assert.equal(parseBatchView({ ...old, owner: "pavel" }), null);
  const good = JSON.parse(JSON.stringify(WAITS));
  assert.deepEqual(parseBatchView(good), WAITS);
  for (const damaged of [
    { ...good, messages: [] }, { ...good, messages: [{ ...good.messages[0], seq: "1" }] }, { ...good, held: "maybe" }, { ...good, held: null },
    { ...good, running: "no" }, { ...good, self: 3 }, { ...good, count: 2 }, { ...good, messages: [{ ...good.messages[0], agent: null }] },
    { ...good, messages: [{ ...good.messages[0], kind: "Shout" }] }, { ...good, triggered: true },
  ]) assert.equal(parseBatchView(damaged), null, JSON.stringify(damaged).slice(0, 120));
  assert.equal(renderBatch(WAITS, false, THEME, 1).render(100).length, 1);
  assert.equal(shown(renderBatch(WAITS, false, THEME, 1).render(100)[0]!), ` ${shown(batchLine(WAITS, THEME, 98))}`, "the pad is kept on both sides");
  assert.ok(renderBatch(JOINED, true, PLAIN_THEME, 1).render(100).length > 1);
});

const SEND_DIRECT = { action: "send", to: ["bob/reviewer"], body: "a2eae616" };
const SEND_ROOM = { action: "send", body: "Review of 0042 is done; two comments on the migration.\nThe details follow." };
const READ = { action: "read", limit: 20, before: 1040 };
const WHO = { action: "who" };
const SENT_DIRECT = { content: [{ type: "text", text: "sent #1045 to bob/reviewer\nbob/reviewer: busy, will see it at its next turn boundary" }], details: { action: "send", room: "deploy-sync", seq: 1045, to: ["bob/reviewer"], recipients: [{ handle: "bob/reviewer", outlook: "Busy" }], replayed: false, requestId: "pi:c:1" } };
const SENT_ROOM = { content: [{ type: "text", text: "sent #1046 to the room (5 others)" }], details: { action: "send", room: "deploy-sync", seq: 1046, to: [],
  recipients: ["Busy", "Idle", "Busy", "Away", "Idle"].map((outlook, index) => ({ handle: `x/${index}`, outlook })), replayed: false, requestId: "pi:c:2" } };
const READ_RESULT = { content: [{ type: "text", text: "[blabber aaaaaa] room deploy-sync: history …" }], details: { action: "read", room: "deploy-sync", count: 20, firstSeq: 1020, lastSeq: 1039 } };
const WHO_RESULT = { content: [{ type: "text", text: "room deploy-sync: 6 participants" }], details: { action: "who", room: "deploy-sync", count: 6, online: 4 } };
const FAILED = { content: [{ type: "text", text: "rate-limited: 20 messages per minute" }], details: undefined };

test("tool calls: one line with the call and its outcome, as in the mockup", () => {
  const at = (args: Record<string, unknown>, result: ToolResultView, width: number, isError = false): string => shown(toolResultLine(args, result, isError, THEME, width));
  assert.equal(at(SEND_DIRECT, SENT_DIRECT, 100), `💬 send → bob/reviewer: a2eae616${" ".repeat(30)}#1045 · busy, sees it at next boundary`);
  assert.equal(at(SEND_ROOM, SENT_ROOM, 100), "💬 send → room: Review of 0042 is done; two comments on t…  #1046 · 5 others: 2 busy, 2 idle, 1 away");
  assert.equal(at(READ, READ_RESULT, 100), `💬 read 20 before #1040${" ".repeat(66)}20 messages`);
  assert.equal(at(WHO, WHO_RESULT, 100), `💬 who${" ".repeat(68)}6 in deploy-sync, 4 online`);
  assert.equal(at(SEND_ROOM, FAILED, 100, true), "💬 send → room: Review of 0042 is done; two comments on the m…  rate-limited: 20 messages per minute");
  assert.equal(at(SEND_ROOM, SENT_ROOM, 160), `💬 send → room: Review of 0042 is done; two comments on the migration.${" ".repeat(50)}#1046 · 5 others: 2 busy, 2 idle, 1 away`);
  // Narrow: the body goes first, then the outcome takes its short form.
  assert.equal(at(SEND_ROOM, SENT_ROOM, 60), "💬 send → room      #1046 · 5 others: 2 busy, 2 idle, 1 away");
  assert.equal(at(SEND_DIRECT, SENT_DIRECT, 60), `💬 send → bob/reviewer: a2eae616${" ".repeat(23)}#1045`);
  assert.equal(at(SEND_ROOM, FAILED, 60, true), "💬 send → room          rate-limited: 20 messages per minute");
  assert.equal(at(SEND_ROOM, FAILED, 40, true), "💬 send → room: Review of…  rate-limited");
  // Narrower than the call and the short outcome together: only then does the edge cut.
  assert.equal(at(WHO, WHO_RESULT, 20), "💬 who  6 in deploy…");
  for (let width = 40; width <= 200; width++) {
    for (const [args, result, isError] of [[SEND_DIRECT, SENT_DIRECT, false], [SEND_ROOM, SENT_ROOM, false], [READ, READ_RESULT, false], [WHO, WHO_RESULT, false], [SEND_ROOM, FAILED, true]] as const) {
      assert.ok(visibleWidth(toolResultLine(args, result, isError, THEME, width)) <= width, `${width}`);
    }
  }
});

test("tool calls: the failure is in the error colour, other outcomes are muted; replies, recipients and empty rooms are counted", () => {
  assert.match(toolResultLine(SEND_ROOM, FAILED, true, TAGGED, 160), /<error>rate-limited: 20 messages per minute<\/>$/);
  assert.match(toolResultLine(SEND_DIRECT, SENT_DIRECT, false, TAGGED, 160), /<muted>#1045 · busy, sees it at next boundary<\/>$/);
  const replayed = { ...SENT_DIRECT, details: { ...SENT_DIRECT.details, replayed: true } };
  assert.match(shown(toolResultLine(SEND_DIRECT, replayed, false, THEME, 160)), /#1045 · busy, sees it at next boundary · replayed$/);
  const two = { ...SENT_DIRECT, details: { ...SENT_DIRECT.details, to: ["bob/reviewer", "carol/infra"], recipients: [{ handle: "bob/reviewer", outlook: "Busy" }, { handle: "carol/infra", outlook: "NotAccepting" }] } };
  assert.match(shown(toolResultLine({ action: "send", to: ["bob/reviewer", "carol/infra"], body: "x" }, two, false, THEME, 160)), /^💬 send → bob\/reviewer, carol\/infra: x +#1045 · 2 recipients: 1 busy, 1 not accepting$/);
  const alone = { ...SENT_ROOM, details: { ...SENT_ROOM.details, recipients: [] } };
  assert.match(shown(toolResultLine(SEND_ROOM, alone, false, THEME, 160)), /#1046 · nobody else here$/);
  assert.match(shown(toolResultLine({ action: "read" }, { ...READ_RESULT, details: { action: "read", count: 0 } }, false, THEME, 100)), /^💬 read 20 +no messages$/);
  // Details that do not say: the first line of the text the model received.
  assert.match(shown(toolResultLine(WHO, { ...WHO_RESULT, details: { action: "who" } }, false, THEME, 100)), /^💬 who +room deploy-sync: 6 participants$/);
});

test("tool calls: while running the call line alone; collapsed with a result the call slot is empty; expanded the full result text", () => {
  const context = (expanded: boolean, isPartial: boolean, args: unknown = SEND_DIRECT) => ({ args, expanded, isPartial, isError: false });
  assert.deepEqual(toolRenderers.renderCall(SEND_DIRECT, THEME, context(false, true)).render(100).map(shown), ["💬 send → bob/reviewer: a2eae616"]);
  assert.deepEqual(toolRenderers.renderCall(SEND_DIRECT, THEME, context(false, false)).render(100), []);
  assert.deepEqual(toolRenderers.renderResult(SENT_DIRECT, { expanded: false, isPartial: false }, THEME, context(false, false)).render(100).map(shown),
    [`💬 send → bob/reviewer: a2eae616${" ".repeat(30)}#1045 · busy, sees it at next boundary`]);
  assert.deepEqual(toolRenderers.renderCall(SEND_DIRECT, THEME, context(true, false)).render(100).map(shown), ["💬 send → bob/reviewer: a2eae616"]);
  assert.deepEqual(toolRenderers.renderResult(SENT_DIRECT, { expanded: true, isPartial: false }, THEME, context(true, false)).render(100).map(shown),
    ["sent #1045 to bob/reviewer", "bob/reviewer: busy, will see it at its next turn boundary"]);
  assert.deepEqual(toolResultExpanded({ content: [{ type: "text", text: "a\tb\n\nc\u001b[2J" }], details: undefined }, THEME, 40), ["a   b", "", "c[2J"]);
  // A call still streaming its arguments.
  assert.equal(shown(toolCallLine({}, THEME, 100)), "💬 blabber");
  assert.equal(shown(toolCallLine({ action: "send" }, THEME, 100)), "💬 send → room");
  assert.equal(shown(toolCallLine({ action: "read" }, THEME, 100)), "💬 read 20");
});
