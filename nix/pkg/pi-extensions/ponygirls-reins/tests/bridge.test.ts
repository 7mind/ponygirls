import assert from "node:assert/strict";
import { test } from "node:test";
import { encodeUeba } from "@ponygirls/reins-api/BaboonSharedRuntime.js";
import { ClientFrame_Finish, ClientFrame_Publish } from "@ponygirls/reins-api/reins/api/ClientFrame.js";
import { ServerFrame, ServerFrame_Roster } from "@ponygirls/reins-api/reins/api/ServerFrame.js";
import { Failure } from "@ponygirls/reins-api/reins/api/Failure.js";
import { Result_Refused, Result_Renamed, Result_Submitted } from "@ponygirls/reins-api/reins/api/Result.js";
import { Bridge, TIMING } from "../src/bridge.ts";
import { indicatorOf } from "../src/indicator.ts";
import { MemoryClock, MemoryConnection, MemorySession, MemoryTransport } from "../src/memory.ts";
import { dispatch, MAX_FRAME_BYTES, MAX_I32, MAX_NAME } from "../src/protocol.ts";
import { readFrame, wire } from "./wire.ts";

function prompt(text: unknown) { return { Prompt: { text } }; }
function frames(socket: MemoryConnection) {
  return socket.sent.map(readFrame);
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
function rename(name: unknown) { return { Rename: { name } }; }
/** `place`: where the session runs. `inbox`: whether its project's inbox can be opened. */
function setup(place: { user: string; cwd: string; host?: string } = { user: "ada", cwd: "~/repo" }, inbox = false) {
  const clock = new MemoryClock(), transport = new MemoryTransport(), session = new MemorySession();
  let credentialReads = 0;
  const bridge = new Bridge(session, { transport, clock,
    credentials() { credentialReads++; return { url: "ws://127.0.0.1", token: "dummy" }; },
    project: () => ({ host: "machine", ...place, project: "repo", projectKey: "c".repeat(64),
      openInbox() {
        if (!inbox) throw new Error("Unavailable inbox");
        return { inboxVersion: () => "1", execute: () => new Result_Refused(Failure.Unavailable), close() {} };
      } }),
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

test("dispatch rejects invalid ranges, overlong fields, control characters and unsafe prompts", () => {
  const bad = ["", " !x", "\r\n/skill:foo", "\t", "x\x00", "\x1b[2J", "a".repeat(16_001)];
  const update = (revision: number, change: unknown) => ({ UpdateItem: { id: "Q1", revision, change } });
  for (const command of [
    ...bad.map(prompt), { ListInbox: { pendingOnly: true, offset: -1 } },
    { ReadItem: { id: "Q01", activityOffset: 0 } }, { ReadItem: { id: "Q2", activityOffset: -1 } },
    update(0, { Viewed: {} }), update(MAX_I32, { Viewed: {} }),
    update(1, { FollowUp: { text: "a".repeat(2_001) } }), update(1, { Answer: { text: "" } }), update(1, { Dismiss: { note: "\0" } }),
  ]) assert.equal(dispatch(wire("2", command), "1").command, null);
  for (const command of [prompt("a".repeat(16_000)), prompt("code /help\n!not-command"),
    update(1, { Done: { note: null } }), update(1, { Dismiss: {} }), update(1, { Viewed: {} })]) {
    assert.ok(dispatch(wire("2", command), "1").command);
  }
});

test("bad envelopes, replayed tickets and byte oversize retire the connection, not just the command", () => {
  for (const ticket of ["", "0", "007", "7", "6", "-8", "2e5"]) assert.throws(() => dispatch(wire(ticket, prompt("valid")), "7"));
  const valid = wire("10", prompt("x"));
  const list = wire("10", { ListInbox: { pendingOnly: true, offset: 1 } });
  list[list.length - 5] = 2; // Non-boolean flag, followed by i32 offset.
  const viewed = wire("10", { UpdateItem: { id: "Q1", revision: 1, change: { Viewed: {} } } });
  viewed[viewed.length - 2] = 255; // Unknown change tag before the empty product.
  for (const invalid of [Buffer.from('{"Dispatch":{"ticket":"10","command":{"Prompt":{"text":"x"}}}}'),
    encodeUeba(ServerFrame.binCodec(), new ServerFrame_Roster([])), list, viewed, valid.slice(0, -1), valid.with(-1, 255),
    Buffer.concat([valid, valid]), Buffer.concat([valid, Buffer.of(0)]), wire("10", prompt("λ".repeat(MAX_FRAME_BYTES / 2)))]) {
    assert.throws(() => dispatch(invalid, "7"));
    const f = setup(), socket = f.enable();
    socket.events.received(invalid);
    assert.equal(f.bridge.status, "protocol-error");
    assert.equal(socket.isOpen(), false);
    assert.deepEqual(f.session.prompts, []);
    f.bridge.stop();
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
  assert.equal(presence(socket).since, at);
  assert.equal(presence(socket).name, f.session.label);
  f.clock.advance(TIMING.pollMs);
  const rested = f.clock.timestamp();
  f.session.idle = true;
  f.bridge.settled();
  assert.equal(presence(socket).since, rested);
  assert.equal(presence(socket).busy, false);
  assert.deepEqual(f.session.prompts, ["first\nline", "second"]);
});

test("a session is announced with where it runs, what it is called and since when it rests, each as one bounded line", () => {
  const deep = `~/${"directory/".repeat(200)}last`;
  const f = setup({ user: "ada\x1b[31m", cwd: deep });
  f.session.label = "two\nlines \x1b[1mbold\x1b[0m\t tab";
  f.session.first = "Fix the importer.\n\nIt rejects   every file.";
  f.session.created = "2026-03-04T00:02:00.000Z";
  f.session.said = { at: "2026-03-04T08:30:00.000Z" };
  const socket = f.enable();
  const announced = presence(socket);
  assert.equal(announced.user, "ada");
  // A line break or a tab in a name is a space; the spaces of a name stay. Of a prompt only its words are shown.
  assert.equal(announced.name, "two lines bold  tab");
  assert.equal(announced.firstMessage, "Fix the importer. It rejects every file.");
  assert.equal(announced.startedAt, f.session.created);
  // Before its first run under this bridge an idle session rests since someone last spoke in it.
  assert.deepEqual([announced.busy, announced.since], [false, f.session.said.at]);
  // A directory too long for the wire keeps its end, where its last names are.
  assert.ok(announced.cwd.length <= 1024 && announced.cwd.startsWith("…") && announced.cwd.endsWith("directory/last"));
  // A session in which nobody spoke yet rests since it was created.
  const fresh = setup();
  fresh.session.created = "2026-03-04T00:02:00.000Z";
  assert.equal(presence(fresh.enable()).since, fresh.session.created);
  // One in which someone spoke at a time its journal does not tell rests since nobody knows when: not since it began.
  const undated = setup();
  undated.session.created = "2026-03-04T00:02:00.000Z";
  undated.session.said = { at: undefined };
  const rested = presence(undated.enable());
  assert.deepEqual([rested.startedAt, rested.since], [undated.session.created, undefined]);
  assert.equal(presence(setup().enable()).since, undefined);
  // Two directories that differ in their spaces are two directories; a host name is one line like the rest.
  const spaced = presence(setup({ user: "ada", cwd: "~/a  b/c\td", host: "node\n7" }).enable());
  assert.deepEqual([spaced.cwd, spaced.host], ["~/a  b/c d", "node 7"]);
  // An escape of the longest kind that is removed can end inside a character: what is left is still text the wire carries.
  const escaped = setup();
  escaped.session.label = `\x1b]${"a".repeat(255)}😀end`;
  assert.ok(presence(escaped.enable()).name.isWellFormed());
  assert.equal(escaped.bridge.status, "online");
});

test("a name from a browser is set on a session whatever it shares; an empty one takes the name away; a name is one line", () => {
  // Connected for its inbox only: prompts are off.
  const f = setup(undefined, true);
  f.session.flags.inbox = true;
  f.bridge.refresh();
  const socket = f.transport.sockets.at(-1)!;
  socket.accept();
  assert.deepEqual([presence(socket).inbox, presence(socket).prompts], [true, false]);
  const at = f.clock.timestamp();
  socket.events.received(wire("1", rename("  importer  ")));
  assert.deepEqual(result(socket), new Result_Renamed("importer"));
  assert.equal(f.session.label, "importer");
  assert.equal(presence(socket).name, "importer");
  // The name is announced before the word that it was set: a list sent after that word cannot have the old one.
  const sent = frames(socket);
  assert.ok(sent.findIndex(value => value instanceof ClientFrame_Publish && value.presence.name === "importer") < sent.findIndex(value => value instanceof ClientFrame_Finish));
  // The local receipt says that the session was renamed, not to what.
  assert.deepEqual(f.session.activity, [{ kind: "rename", id: null, at }]);
  socket.events.received(wire("2", rename("")));
  assert.deepEqual(result(socket), new Result_Renamed(""));
  assert.equal(presence(socket).name, "");
  // The answer is the name as the session has it, with the spaces inside it.
  socket.events.received(wire("5", rename("alpha  beta")));
  assert.deepEqual([result(socket), presence(socket).name], [new Result_Renamed("alpha  beta"), "alpha  beta"]);
  socket.events.received(wire("6", rename("")));
  socket.events.received(wire("7", prompt("still not allowed")));
  assert.deepEqual(result(socket), new Result_Refused(Failure.Offline));
  f.session.rename = () => { throw new Error("pi refused"); };
  socket.events.received(wire("8", rename("lost")));
  assert.deepEqual(result(socket), new Result_Refused(Failure.Uncertain));
  assert.equal(f.session.activity.length, 4);
  // The other way round, a session that takes prompts and shares no inbox: it is answered the same.
  const prompted = setup(), other = prompted.enable();
  assert.deepEqual([presence(other).inbox, presence(other).prompts], [false, true]);
  other.events.received(wire("1", rename("notes")));
  assert.deepEqual(result(other), new Result_Renamed("notes"));
  assert.equal(prompted.session.label, "notes");

  for (const name of ["two\nlines", "tab\there", "\x1b[2J", "first\u2028second", "first\u2029second", "a".repeat(MAX_NAME + 1)]) {
    assert.equal(dispatch(wire("2", rename(name)), "1").command, null);
  }
  for (const command of [rename(""), rename("a".repeat(MAX_NAME)), rename("naïve 名前")]) assert.ok(dispatch(wire("2", command), "1").command);
  const valid = wire("2", rename("x"));
  assert.throws(() => dispatch(valid.with(-1, 255), "1"));
  assert.throws(() => dispatch(Buffer.concat([valid, Buffer.of(1, 121)]), "1"));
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
