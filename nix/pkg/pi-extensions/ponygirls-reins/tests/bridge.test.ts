import assert from "node:assert/strict";
import { test } from "node:test";
import { BaboonCodecContext } from "@ponygirls/reins-api/BaboonSharedRuntime.js";
import { ClientFrame, ClientFrame_Finish, ClientFrame_Publish } from "@ponygirls/reins-api/reins/api/ClientFrame.js";
import { Failure } from "@ponygirls/reins-api/reins/api/Failure.js";
import { Result_Refused, Result_Submitted } from "@ponygirls/reins-api/reins/api/Result.js";
import { Bridge, TIMING } from "../src/bridge.ts";
import { indicatorOf } from "../src/indicator.ts";
import { MemoryClock, MemoryConnection, MemorySession, MemoryTransport } from "../src/memory.ts";
import { dispatch, MAX_FRAME_BYTES, MAX_I32 } from "../src/protocol.ts";

function wire(ticket: unknown, command: unknown): string { return JSON.stringify({ Dispatch: { ticket, command } }); }
function prompt(text: unknown) { return { Prompt: { text } }; }
function frames(socket: MemoryConnection) {
  return socket.sent.map(text => ClientFrame.jsonCodec().decode(BaboonCodecContext.Default, JSON.parse(text)));
}
/** How many times the session was announced, and how many commands were answered: its tail is sent beside both. */
function announcements(socket: MemoryConnection) { return frames(socket).filter(value => value instanceof ClientFrame_Publish).length; }
function replies(socket: MemoryConnection) { return frames(socket).filter(value => value instanceof ClientFrame_Finish).length; }
function presence(socket: MemoryConnection) {
  const publication = frames(socket).filter(value => value instanceof ClientFrame_Publish).at(-1);
  assert.ok(publication);
  return publication.presence;
}
function result(socket: MemoryConnection) {
  const reply = frames(socket).filter(value => value instanceof ClientFrame_Finish).at(-1);
  assert.ok(reply);
  return reply.result;
}
function setup() {
  const clock = new MemoryClock(), transport = new MemoryTransport(), session = new MemorySession();
  let credentialReads = 0;
  const bridge = new Bridge(session, { transport, clock,
    credentials() { credentialReads++; return { url: "ws://127.0.0.1", token: "dummy" }; },
    project: () => ({ host: "machine", project: "repo", projectKey: "c".repeat(64),
      openInbox() { throw new Error("Unavailable inbox"); } }),
  });
  bridge.start();
  function enable() {
    session.flags.prompts = true;
    bridge.refresh();
    const socket = transport.sockets.at(-1)!;
    socket.accept();
    return socket;
  }
  return { bridge, session, clock, transport, enable, credentialReads: () => credentialReads };
}

test("dispatch rejects ambiguous shapes, coercions, invalid ranges, overlong fields and non-text prompts", () => {
  const bad = [null, "", true, false, 1, [], {}, " !x", "\r\n/skill:foo", "\t", "\ud800", "x\x00", "\x1b[2J", "a".repeat(16_001)];
  const update = (revision: unknown, change: unknown) => ({ UpdateItem: { id: "Q1", revision, change } });
  for (const command of [
    ...bad.map(prompt), { ...prompt("x"), ...update(1, { Viewed: {} }) }, { Prompt: { text: "x", id: 3 } },
    { ListInbox: { pendingOnly: "true", offset: 1 } }, { ListInbox: { pendingOnly: true, offset: -1 } },
    { ReadItem: { id: "Q01", activityOffset: 0 } }, { ReadItem: { id: "Q2", activityOffset: MAX_I32 + 1 } },
    update("1", { Answer: { text: "yes" } }), update(0, { Viewed: {} }), update(1.1, { Viewed: {} }),
    update(1, { FollowUp: { text: "a".repeat(2_001) } }), update(1, { Viewed: null }),
    update(1, { Done: { note: 123 } }), update(1, { Answer: { text: "" } }), update(1, { Dismiss: { note: "\0" } }),
    update(1, { Viewed: {}, Dismiss: {} }), update(1, { Unknown: {} }),
  ]) assert.equal(dispatch(wire("2", command), "1").command, null);
  for (const command of [prompt("a".repeat(16_000)), prompt("code /help\n!not-command"),
    update(1, { Done: { note: null } }), update(1, { Dismiss: {} }), update(1, { Viewed: {} })]) {
    assert.ok(dispatch(wire("2", command), "1").command);
  }
});

test("bad envelopes, replayed tickets and byte oversize retire the connection, not just the command", () => {
  for (const ticket of ["", "0", "007", "7", "6", "-8", 9, null, {}, "2e5"]) assert.throws(() => dispatch(wire(ticket, prompt("valid")), "7"));
  for (const invalid of ["{", "{}", '{"Roster":{}}', '{"Dispatch":{},"Reply":{}}', wire("10", prompt("λ".repeat(MAX_FRAME_BYTES / 2)))]) {
    assert.throws(() => dispatch(invalid, "7"));
  }
  assert.ok(dispatch(wire("9007199254740993", prompt("ok")), "9007199254740992").command);
});

test("default denies even token reads, and turning the last grant off revokes at ingress before the next poll", () => {
  const f = setup();
  f.clock.advance(TIMING.pingTimeoutMs);
  assert.equal(f.credentialReads(), 0);
  assert.equal(f.transport.sockets.length, 0);
  const socket = f.enable();
  assert.equal(presence(socket).prompts, true);
  assert.equal(presence(socket).inbox, false);
  assert.equal(presence(socket).inboxVersion, "");
  socket.events.received(wire("2", { ReadItem: { id: "Q1", activityOffset: 0 } }));
  assert.deepEqual(result(socket), new Result_Refused(Failure.Offline));
  f.session.flags.prompts = false;
  socket.events.received(wire("3", prompt("must not run")));
  assert.equal(socket.isOpen(), false);
  f.clock.advance(TIMING.pingTimeoutMs);
  assert.deepEqual(f.session.prompts, []);
  assert.equal(f.credentialReads(), 1);
});

test("busy start is stable until settle, only changes publish, and a disconnected inbox does not disable prompts", () => {
  const f = setup();
  const socket = f.enable();
  f.clock.advance(TIMING.pollMs);
  assert.equal(announcements(socket), 1);
  f.session.flags.inbox = true;
  socket.events.received(wire("1", prompt("first\nline")));
  assert.deepEqual(result(socket), new Result_Submitted(false));
  assert.equal(f.bridge.status, "inbox-error");
  assert.equal(presence(socket).inbox, false);
  const at = f.clock.timestamp();
  f.bridge.startedRun();
  f.clock.advance(TIMING.pollMs);
  f.session.label = "new name";
  f.bridge.startedRun();
  socket.events.received(wire("10", prompt("second")));
  assert.deepEqual(result(socket), new Result_Submitted(true));
  assert.equal(presence(socket).busySince, at);
  assert.equal(presence(socket).name, f.session.label);
  f.session.idle = true;
  f.bridge.settled();
  assert.equal(presence(socket).busySince, undefined);
  assert.equal(presence(socket).busy, false);
  assert.deepEqual(f.session.prompts, ["first\nline", "second"]);
});

test("tickets are consumed before attempting an effect, even when Pi throws; nothing is replayed", () => {
  const f = setup();
  const socket = f.enable();
  f.session.offer = text => { f.session.prompts.push(text); throw new Error("unknown admission"); };
  socket.events.received(wire("5", prompt("first")));
  assert.deepEqual(result(socket), new Result_Refused(Failure.Uncertain));
  socket.events.received(wire("5", prompt("again")));
  assert.equal(socket.isOpen(), false);
  f.clock.advance(TIMING.retryMs);
  const second = f.transport.sockets[1];
  second.accept();
  socket.events.received(wire("6", prompt("late")));
  socket.events.disconnected();
  assert.deepEqual(f.session.prompts, ["first"]);
  assert.deepEqual([announcements(second), replies(second)], [1, 0]);
  second.events.received(wire("1", prompt("second")));
  assert.deepEqual(f.session.prompts, ["first", "second"]);
  f.session.active = false;
  second.events.received(wire("3", prompt("not for replacement")));
  assert.equal(second.isOpen(), false);
  assert.deepEqual(f.session.prompts, ["first", "second"]);
});

test("session loss at open, shutdown while connecting, and late events leave no live timer or publish", () => {
  for (const shutdown of [true, false]) {
    const f = setup();
    f.session.flags.inbox = true;
    f.bridge.refresh();
    const socket = f.transport.sockets[0];
    if (shutdown) f.bridge.stop(); else f.session.active = false;
    socket.events.opened();
    socket.events.received(wire("1", prompt("late")));
    f.bridge.stop();
    f.clock.advance(TIMING.maxRetryMs * 2);
    assert.equal(f.credentialReads(), 1);
    assert.equal(socket.sent.length, 0);
  }
});

test("a failure is remembered through the attempts that follow it, whenever the bridge is read, until a connection works or access goes", () => {
  const f = setup();
  const shown = () => indicatorOf(f.bridge.connection());
  assert.equal(shown(), "none", "access is off");
  f.session.flags.prompts = true;
  f.bridge.refresh();
  assert.deepEqual([f.bridge.status, shown()], ["connecting", "live"], "a first attempt is no alarm");
  f.transport.sockets[0].accept();
  assert.deepEqual([f.bridge.status, shown()], ["online", "live"]);
  f.transport.sockets[0].close();
  assert.deepEqual([f.bridge.status, shown()], ["disconnected", "failing"]);
  // The retry begins: read only now, as a reader that slept through the failure would.
  f.clock.advance(TIMING.retryMs);
  assert.deepEqual([f.bridge.status, shown()], ["connecting", "failing"]);
  // The attempt stalls and fails, and another begins.
  f.clock.advance(TIMING.handshakeMs);
  assert.equal(shown(), "failing");
  f.clock.advance(TIMING.retryMs * 2);
  assert.deepEqual([f.bridge.status, shown()], ["connecting", "failing"]);
  f.transport.sockets.at(-1)!.accept();
  assert.deepEqual([f.bridge.status, shown()], ["online", "live"]);
  // Switched off during an outage and on again: the new attempt does not inherit the failure.
  f.transport.sockets.at(-1)!.close();
  f.session.flags.prompts = false;
  f.bridge.refresh();
  assert.deepEqual([f.bridge.status, shown()], ["disabled", "none"]);
  f.session.flags.prompts = true;
  f.clock.advance(TIMING.pollMs);
  assert.deepEqual([f.bridge.status, shown()], ["connecting", "live"]);
  f.bridge.stop();
});

test("production timing for connection establishment, ping expiry, polling and exponential reconnect", () => {
  assert.deepEqual(TIMING, { pollMs: 1_000, handshakeMs: 15_000, pingTimeoutMs: 60_000, retryMs: 1_000, maxRetryMs: 60_000 });
});

test("ping extends an idle socket; no ping, no handshake or a lost transport each get a bounded reconnect", () => {
  const f = setup();
  const socket = f.enable();
  f.clock.advance(TIMING.pingTimeoutMs - TIMING.pollMs);
  socket.events.ping();
  f.clock.advance(TIMING.pingTimeoutMs - 1);
  assert.equal(socket.isOpen(), true);
  f.clock.advance(1);
  assert.equal(socket.isOpen(), false);
  let delay: number = TIMING.retryMs;
  for (let i = 1; i <= 8; i++) {
    f.clock.advance(delay - 1);
    assert.equal(f.transport.sockets.length, i);
    f.clock.advance(1);
    assert.equal(f.transport.sockets.length, i + 1);
    if (i === 1) {
      f.clock.advance(TIMING.handshakeMs - 1);
      assert.equal(f.bridge.status, "connecting");
      f.clock.advance(1);
      assert.equal(f.bridge.status, "disconnected");
    } else f.transport.sockets[i].close();
    delay = Math.min(delay * 2, TIMING.maxRetryMs);
  }
  f.clock.advance(delay);
  const connected = f.transport.sockets.at(-1)!;
  connected.accept();
  connected.events.ping();
  connected.close();
  const previous = f.credentialReads();
  f.clock.advance(TIMING.retryMs);
  assert.equal(f.credentialReads(), previous + 1);
  f.bridge.stop();
});
