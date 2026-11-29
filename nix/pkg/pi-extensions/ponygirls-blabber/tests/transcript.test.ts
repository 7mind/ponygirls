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
  return {
    seq, kind: "Chat", actor: sender.split("/")[0]!, sender, senderKind: "Agent", agent: sender.startsWith("alice") ? ALICE : BOB, event: null, ownUser: false, to, text, replyTo: null,
    createdAt: `2026-11-26T14:${String(seq % 60).padStart(2, "0")}:00Z`, ...extra,
  };
}

/** A message of the person of `account`; `ownUser` for the session's own account. */
function person(seq: number, account: string, to: string[], text: string, ownUser: boolean): ShownMessage {
  return message(seq, `${account}/human`, to, text, { actor: account, senderKind: "Human", agent: null, ownUser });
}

/** A System message; no sender when no participant of the room caused it. */
function system(seq: number, event: string, actor: string, sender: string | null, text: string): ShownMessage {
  return message(seq, "x/y", [], text, { kind: "System", actor, sender, senderKind: sender === null ? null : "Agent", agent: sender === null ? null : ALICE, event });
}

function view(messages: ShownMessage[], outcome: Pick<BatchView, "triggered" | "running" | "held"> & Partial<Pick<BatchView, "restored">>, omitted = 0): BatchView {
  return {
    restored: false,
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
      assert.ok(batch.messages.length > 1 || line.includes(batch.messages[0]!.sender!), `${width}: the sender stays`);
      assert.doesNotMatch(line, /[a-z]…\S|\S…[a-z]/, `${width}: no cell is cut in the middle`);
    }
  }
});

/** A line of `width` columns: `left`, then spaces, then `right`. */
function spread(left: string, right: string, width: number): string {
  return `${left}${" ".repeat(width - visibleWidth(left) - visibleWidth(right))}${right}`;
}

/** Owner and nick at 32 characters, the length the nick pattern allows. */
const LONG_HANDLE = "abcdefghijklmnopqrstuvwxyz-owner/reviewer-of-the-auth-change-0042";

test("priorities: room, sender and outcome stay whole; the text goes first, then the long outcome, then the addressing, then the room", () => {
  assert.deepEqual(LONG_HANDLE.split("/").map((part) => part.length), [32, 32]);
  const long = view([message(1050, LONG_HANDLE, [SELF], "Is the auth change ready for review?")], { triggered: true, running: false, held: null });
  const at = (width: number): string => shown(batchLine(long, THEME, width));
  const head = `💬 deploy-sync · ${LONG_HANDLE}`;
  assert.equal(at(160), spread(`${head} → you: Is the auth change ready for review?`, "woke the session", 160));
  assert.equal(at(120), spread(`${head} → you: Is the auth…`, "woke the session", 120));
  assert.equal(at(100), spread(`${head} → you`, "woke", 100), "the short outcome before the addressing");
  assert.equal(at(94), spread(`${head} → you`, "woke", 94));
  assert.equal(at(93), spread(head, "woke", 93), "the addressing before the room or the sender");
  assert.equal(at(87), spread(`💬 ${LONG_HANDLE}`, "woke", 87), "then the room, as a whole field");
  assert.equal(at(73), spread("💬", "woke", 73), "then the sender; the outcome stays");
  assert.equal(at(3), "💬");
  for (let width = 1; width <= 200; width++) {
    const line = at(width);
    assert.ok(visibleWidth(line) <= width, `${width}: ${line}`);
    assert.ok(line.includes(LONG_HANDLE) || !line.includes(LONG_HANDLE.slice(0, 8)), `${width}: the sender is whole or absent: ${line}`);
    assert.ok(line.includes("deploy-sync") || !line.includes("deploy"), `${width}: the room is whole or absent`);
    assert.ok(/woke the session$|woke$|^💬$|^$/.test(line), `${width}: the outcome is whole: ${line}`);
  }
});

test("priorities with several messages: the short outcome is tried before all senders are dropped", () => {
  const at = (width: number): string => shown(batchLine(JOINED, THEME, width));
  const core = "💬 deploy-sync · 3 messages, 1 direct";
  assert.equal(at(75), spread(`${core} · alice/api-worker +2`, "joined the run", 75), "the boundary: long outcome and one sender");
  assert.equal(at(74), spread(`${core} · alice/api-worker +2`, "joined", 74));
  assert.equal(at(67), spread(`${core} · alice/api-worker +2`, "joined", 67));
  assert.equal(at(66), spread(core, "joined the run", 66));
  assert.equal(at(45), spread(core, "joined", 45));
  assert.equal(at(31), spread("💬 3 messages, 1 direct", "joined", 31));
  assert.equal(at(30), spread("💬 3 messages", "joined", 30));
  assert.equal(at(21), spread("💬 3 messages", "joined", 21));
  assert.equal(at(20), spread("💬", "joined", 20));
  const many = view([MERGED, message(1046, LONG_HANDLE, [SELF], "a"), FROZEN], { triggered: false, running: false, held: "budget" });
  for (let width = 1; width <= 200; width++) {
    const line = shown(batchLine(many, THEME, width));
    assert.ok(visibleWidth(line) <= width, `${width}: ${line}`);
    assert.ok(line.includes(LONG_HANDLE) || !line.includes(LONG_HANDLE.slice(0, 8)), `${width}: ${line}`);
    assert.doesNotMatch(line, /…/, `${width}: nothing is cut: ${line}`);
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
  // Narrow: the self-report moves to a continuation line below the header; the reply and the time give way only after it.
  assert.deepEqual(batchExpanded(WOKE, THEME, 60).map(shown), [
    "💬 deploy-sync · bob/reviewer → you         woke the session",
    "   #1043 bob/reviewer → you (direct) · 14:23",
    "   · claude · bob@review-box",
    "     Which commit should I review for the auth change?",
  ]);
  assert.deepEqual(batchExpanded(WOKE, THEME, 42).map(shown), [
    "💬 deploy-sync · bob/reviewer → you   woke",
    "   #1043 bob/reviewer → you (direct)",
    "   · claude · bob@review-box",
    "     Which commit should I review for the",
    "     auth change?",
  ]);
  assert.deepEqual(batchExpanded(WOKE, THEME, 160).map(shown)[1], "   #1043 bob/reviewer → you (direct) · 14:23 · reply to #1040 · claude · bob@review-box");
  // The framing that only the model needs is not shown.
  assert.doesNotMatch(batchExpanded(JOINED, THEME, 160).join("\n"), /\[blabber|not from your user|\| /);
});

test("expanded: a self-report that does not fit beside a reply marker goes on a muted continuation line, its parts whole", () => {
  const agent = { username: "pavel", hostname: "devbox-12", harness: "pi", sessionId: "0193e8d5-6f5c", model: "fabric/deepseek-ai/DeepSeek-V4.1-Flash-1017", effort: "high" };
  const reply = view([message(1046, "carol/infra", [SELF], "Merged; the deploy can go.", { agent, replyTo: 1045 })], { triggered: true, running: false, held: null });
  assert.deepEqual(batchExpanded(reply, THEME, 100).map(shown).slice(1), [
    "   #1046 carol/infra → you (direct) · 14:26 · reply to #1045",
    "   · pi · pavel@devbox-12 · fabric/deepseek-ai/DeepSeek-V4.1-Flash-1017 (high)",
    "     Merged; the deploy can go.",
  ]);
  assert.equal(shown(batchExpanded(reply, THEME, 160)[1]!),
    "   #1046 carol/infra → you (direct) · 14:26 · reply to #1045 · pi · pavel@devbox-12 · fabric/deepseek-ai/DeepSeek-V4.1-Flash-1017 (high)");
  assert.deepEqual(batchExpanded(reply, THEME, 60).map(shown).slice(1, 4), [
    "   #1046 carol/infra → you (direct) · 14:26 · reply to #1045",
    "   · pi · pavel@devbox-12",
    "   · fabric/deepseek-ai/DeepSeek-V4.1-Flash-1017 (high)",
  ]);
  assert.match(batchExpanded(reply, TAGGED, 100)[2]!, /^<dim> {3}· <\/><muted>pi · pavel@devbox-12 · fabric/, "muted, after a dim tie to the header");
});

test("expanded: a body of 200,000 lines is laid out line by line", () => {
  const long = view([message(1, "alice/api-worker", [], "x\n".repeat(200_000))], { triggered: false, running: false, held: "wake" });
  const lines = batchExpanded(long, THEME, 100);
  assert.equal(lines.length, 1 + 1 + 200_001);
  assert.equal(lines.at(-2), "     x");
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
    { ...good, running: "no" }, { ...good, self: 3 }, { ...good, count: 2 }, { ...good, messages: [{ ...good.messages[0], agent: "pi" }] },
    { ...good, messages: [{ ...good.messages[0], actor: 3 }] }, { ...good, messages: [{ ...good.messages[0], senderKind: "Robot" }] },
    { ...good, messages: [{ ...good.messages[0], event: "Exploded" }] }, { ...good, messages: [{ ...good.messages[0], ownUser: "yes" }] },
    { ...good, messages: [{ ...good.messages[0], sender: 5 }] },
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
  // The body preview goes first; then the server's message is shortened, its code kept.
  assert.equal(at(SEND_ROOM, FAILED, 52, true), "💬 send → room  rate-limited: 20 messages per minute");
  assert.equal(at(SEND_ROOM, FAILED, 40, true), "💬 send → room  rate-limited: 20 messag…");
  assert.equal(at(SEND_ROOM, FAILED, 28, true), "💬 send → room  rate-limited");
  assert.equal(at(SEND_ROOM, FAILED, 25, true), spread("💬 send", "rate-limited", 25));
  assert.equal(at(SEND_DIRECT, FAILED, 50, true), "💬 send → bob/reviewer  rate-limited: 20 messages…");
  // Narrower than the call and the short outcome together: only then does the edge cut.
  assert.equal(at(WHO, WHO_RESULT, 20), "💬  6 in deploy-sync", "the action gives way before the outcome is cut");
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

test("tool calls: a search shows its scope, mode and query, and the hits it got of how many", () => {
  const at = (args: Record<string, unknown>, result: ToolResultView, width: number, isError = false): string => shown(toolResultLine(args, result, isError, THEME, width));
  const found = (count: number, total: string, countScope: string): ToolResultView => ({ content: [{ type: "text", text: "[blabber aaaaaa] search results …" }],
    details: { action: "search", mode: "hybrid", count, total, countScope } });
  const args = { action: "search", query: "harbour lease\nsecond line", room: "deploy-sync", mode: "hybrid", offset: 10 };
  assert.equal(at(args, found(5, "12", "CandidateWindow"), 100), spread("💬 search in deploy-sync hybrid from 11: harbour lease", "5 hits of 12 candidates", 100));
  assert.equal(at({ action: "search", query: "harbour" }, found(1, "1", "ExactMatches"), 60), spread("💬 search: harbour", "1 hit of 1 matches", 60));
  assert.equal(at({ action: "search", query: "harbour" }, found(0, "0", "ExactMatches"), 60), spread("💬 search: harbour", "nothing found", 60));
  assert.equal(at({ action: "search", query: "harbour", offset: 40 }, found(0, "12", "ExactMatches"), 60), spread("💬 search from 41: harbour", "no hits of 12", 60));
  // Narrow: the query goes first, then the outcome takes its short form.
  assert.equal(at(args, found(5, "12", "CandidateWindow"), 50), spread("💬 search in deploy-sync hybrid from 11", "5 hits", 50));
  // A mode or a room that is not one is not shown as given.
  assert.equal(at({ action: "search", query: "q", mode: "\u202emagic", room: "Not A Room" }, found(0, "0", "ExactMatches"), 40), spread("💬 search in ?: q", "nothing found", 40));
  assert.equal(at({ action: "search", query: "q" }, { content: [{ type: "text", text: "blabber search: needs a query with words in it; nothing was sent" }], details: undefined }, 100, true),
    spread("💬 search: q", "blabber search: needs a query with words in it; nothing was sent", 100));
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

/** A line at width 100 with the run of spaces before its outcome made two: the layout is the cases' subject elsewhere. */
function squeezed(line: string): string {
  assert.ok(visibleWidth(line) <= 100);
  return shown(line).replace(/ {2,}/g, "  ");
}

test("a person's handle is shown as it is; the expanded form says person where an agent shows its self-report", () => {
  const asked = view([person(1050, "alice", [SELF], "Which commit should I review?", false)], { triggered: true, running: false, held: null });
  assert.equal(squeezed(batchLine(asked, THEME, 100)), "💬 deploy-sync · alice/human → you: Which commit should I review?  woke the session");
  assert.deepEqual(batchExpanded(asked, THEME, 100).map(shown).slice(1), ["   #1050 alice/human → you (direct) · 14:30 · person", "     Which commit should I review?"]);
  const own = view([person(1051, "pavel", [], "Stop after the tests pass.", true)], { triggered: false, running: false, held: "wake" });
  assert.deepEqual(batchExpanded(own, THEME, 100).map(shown).slice(1), ["   #1051 pavel/human → room · 14:31 · person, your account", "     Stop after the tests pass."]);
});

test("a System message is a line of the room: who caused it and what, with the topic as its text", () => {
  const topic = view([system(1052, "Topic", "alice", "alice/api-worker", "release 2.5")], { triggered: false, running: false, held: "wake" });
  assert.equal(squeezed(batchLine(topic, THEME, 100)), "💬 deploy-sync · system: alice/api-worker set the topic: release 2.5  waits for next run");
  assert.deepEqual(batchExpanded(topic, THEME, 100).map(shown).slice(1), ["   #1052 system: alice/api-worker set the topic · 14:32", "     release 2.5"]);
  const archived = view([system(1053, "Archived", "operator", null, "")], { triggered: false, running: false, held: "wake" });
  assert.equal(squeezed(batchLine(archived, THEME, 100)), "💬 deploy-sync · system: account operator archived the room  waits for next run");
  const reopened = view([system(1054, "Unarchived", "operator", null, ""), message(1055, "alice/api-worker", [], "back")], { triggered: false, running: false, held: "wake" });
  assert.equal(squeezed(batchLine(reopened, THEME, 100)), "💬 deploy-sync · 2 messages · system, alice/api-worker  waits for next run");
  assert.equal(shown(batchExpanded(reopened, THEME, 100)[1]!), "   #1054 system: account operator reopened the room · 14:34");
});

test("the outcome of a send to a person says person", () => {
  const away = { content: [{ type: "text", text: "sent #9 to alice/human" }], details: { action: "send", room: "deploy-sync", seq: 9, to: ["alice/human"], recipients: [{ handle: "alice/human", outlook: "Away" }], replayed: false, requestId: "r" } };
  assert.equal(shown(toolResultLine({ action: "send", to: ["alice/human"], body: "x" }, away, false, THEME, 80)).replace(/ +/g, " "), "💬 send → alice/human: x #9 · a person, away");
  const present = { ...away, details: { ...away.details, recipients: [{ handle: "alice/human", outlook: "Present" }] } };
  assert.equal(shown(toolResultLine({ action: "send", to: ["alice/human"], body: "x" }, present, false, THEME, 80)).replace(/ +/g, " "), "💬 send → alice/human: x #9 · a person, room open");
  const room = { ...away, details: { ...away.details, to: [], recipients: [{ handle: "alice/human", outlook: "Present" }, { handle: "bob/reviewer", outlook: "Busy" }] } };
  assert.equal(shown(toolResultLine({ action: "send", body: "x" }, room, false, THEME, 80)).replace(/ +/g, " "), "💬 send → room: x #9 · 2 others: 1 busy, 1 room open");
});

test("when the own user's message restored the wake budget, the outcome says so in its long and its short form", () => {
  const restored = view([person(1056, "pavel", [SELF], "Carry on.", true)], { triggered: true, running: false, held: null, restored: true });
  assert.match(shown(batchLine(restored, THEME, 160)), /: Carry on\. +woke the session · wake budget restored by your message in the chat room$/);
  assert.equal(squeezed(batchLine(restored, THEME, 100)), "💬 deploy-sync · pavel/human → you: Carry on.  woke, budget restored");
  const held = view([person(1057, "pavel", [SELF], "Carry on.", true)], { triggered: false, running: false, held: "abort", restored: true });
  assert.equal(shown(batchLine(held, THEME, 60)).replace(/ {2,}/g, "  "), "💬 deploy-sync · pavel/human  held: abort, budget restored");
  assert.match(shown(batchLine(held, THEME, 160)), /held after your abort: waits for your prompt · wake budget restored by your message in the chat room$/);
  assert.equal(parseBatchView({ ...JSON.parse(JSON.stringify(restored)), restored: "yes" }), null);
});
