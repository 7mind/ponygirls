/**
 * The page's connection as a state machine on a manual clock with a scripted socket: the ping and its room, the pong,
 * the back-off with its countdown, offline, 4401, and frames read strictly. Against the service's own socket model the
 * same connection runs in workspace.test.ts.
 */
import assert from "node:assert/strict";
import { test } from "node:test";
import { decodeUeba, encodeUeba } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { LiveFrame } from "@ponygirls/blabber-api/blabber/api/LiveFrame.js";
import { CLOSE_SIGNED_OUT, LIVE_TIMING, LiveConnection, pingBytes, readFrame, type LiveState, type SocketLike } from "../src/live.ts";
import { PageClock } from "./support.ts";

class ScriptedSocket implements SocketLike {
  readyState = 0;
  sent: Array<{ nonce: string; clientTs: number; room: string | null }> = [];
  closed: number[] = [];
  onopen: (() => void) | null = null;
  onmessage: ((event: { data: unknown }) => void) | null = null;
  onclose: ((event: { code: number }) => void) | null = null;
  send(bytes: Uint8Array): void {
    const frame = decodeUeba(LiveFrame.binCodec(), bytes);
    assert.equal(frame.kind, "ping");
    assert.deepEqual([frame.serverTs, frame.head], [undefined, undefined]);
    assert.ok(frame.nonce !== undefined && frame.clientTs !== undefined);
    this.sent.push({ nonce: frame.nonce, clientTs: frame.clientTs, room: frame.room ?? null });
  }
  close(code: number): void { this.closed.push(code); this.readyState = 3; }
  open(): void { this.readyState = 1; this.onopen?.(); }
  /** The server's pong to the ping sent `index`-th (the last one by default). */
  pong(index = this.sent.length - 1): void {
    const ping = this.sent[index]!;
    this.frame(new LiveFrame("pong", ping.nonce, ping.clientTs, 1, undefined, undefined));
  }
  frame(frame: LiveFrame | Uint8Array<ArrayBuffer>): void {
    const bytes = frame instanceof LiveFrame ? encodeUeba(LiveFrame.binCodec(), frame) : frame;
    this.onmessage?.({ data: bytes.buffer });
  }
  end(code: number): void { this.readyState = 3; this.onclose?.({ code }); }
}

function connection(nonce?: () => string) {
  const clock = new PageClock(1_000_000);
  const sockets: ScriptedSocket[] = [];
  const states: LiveState[] = [];
  const events: string[] = [];
  let nonces = 0;
  const live = new LiveConnection({
    state: (state) => states.push(state), room: (room) => events.push(`room:${room}`), rooms: () => events.push("rooms"),
    opened: () => events.push("opened"), signedOut: () => events.push("signed-out"), heartbeat: () => events.push("heartbeat"),
  }, { now: clock.now, setTimeout: clock.setTimeout, clearTimeout: clock.clearTimeout, random: () => 0, nonce: nonce ?? (() => `n${++nonces}`),
    open: () => { const socket = new ScriptedSocket(); sockets.push(socket); return socket; } }, LIVE_TIMING);
  return { clock, sockets, states, events, live, last: () => sockets.at(-1)!, kind: (): LiveState["kind"] => live.state.kind };
}

test("connecting, then live on the first pong; a ping every 10 s names the room a visible tab shows, or none", async () => {
  const { clock, live, last, events, kind } = connection();
  assert.equal(kind(), "connecting");
  live.show("deploy-sync");
  last().open();
  assert.deepEqual(events, ["opened"]);
  assert.equal(last().sent.length, 1);
  assert.equal(last().sent[0]!.room, "deploy-sync", "the first ping reports the room");
  last().pong();
  assert.equal(kind(), "live");
  live.show(null);
  assert.equal(last().sent.at(-1)!.room, null, "a hidden tab reports no room at once");
  last().pong();
  const sent = last().sent.length;
  await clock.advance(LIVE_TIMING.pingMs - 1);
  assert.equal(last().sent.length, sent);
  await clock.advance(1);
  assert.equal(last().sent.length, sent + 1, "the next ping after 10 s");
  live.stop();
  assert.equal(kind(), "stopped");
});

test("hints are passed on as which reads to make; a frame the page cannot understand is read as rooms, the socket stays", async () => {
  const { last, events, kind, sockets } = connection();
  last().open(); last().pong();
  const hint = new LiveFrame("room", undefined, undefined, undefined, "a", 7);
  last().frame(hint);
  last().frame(new LiveFrame("rooms", undefined, undefined, undefined, undefined, undefined));
  assert.deepEqual(events.filter((event) => event.startsWith("room")), ["room:a", "rooms"]);
  // Trailing bytes, missing bytes, not UEBA, unknown kind, room without an id. No part of them is used.
  const bytes = encodeUeba(LiveFrame.binCodec(), hint);
  const unreadable = [new Uint8Array([...bytes, 0]), bytes.slice(0, -1), new TextEncoder().encode("not UEBA"),
    hint.with({ kind: "hello" }), hint.with({ room: undefined })];
  for (const frame of unreadable) last().frame(frame);
  assert.deepEqual(events.filter((event) => event.startsWith("room")), ["room:a", "rooms", "rooms", "rooms", "rooms", "rooms", "rooms"]);
  assert.equal(kind(), "live", "the socket stays");
  assert.equal(sockets.length, 1);
  assert.equal(readFrame(new TextEncoder().encode("not UEBA")), null);
  assert.equal(readFrame(new Uint8Array([...bytes, 0])), null);
  assert.equal(readFrame(encodeUeba(LiveFrame.binCodec(), hint.with({ room: "a".repeat(65_536) }))), null);
  const ping = pingBytes("n", 5, null);
  assert.equal(decodeUeba(LiveFrame.binCodec(), ping).room, undefined);
  // The generated decoder can read a non-finite f64; the wire contract does not allow that timestamp.
  new DataView(ping.buffer).setFloat64(ping.length - 3 - 8, NaN, true); // clientTs precedes three absent options
  assert.equal(readFrame(ping), null);
});

test("legacy text is rejected before delivering hints or accepting a pong", () => {
  const { last, events, kind } = connection();
  last().open();
  const ping = last().sent[0]!;
  last().onmessage?.({ data: JSON.stringify({ kind: "pong", nonce: ping.nonce, clientTs: ping.clientTs, serverTs: 1, room: null, head: null }) });
  assert.deepEqual(events, ["opened"]);
  assert.deepEqual(last().closed, [4003]);
  assert.equal(kind(), "reconnecting");
});

test("a pong overdue ends the socket; the back-off doubles with a countdown; offline after the attempts; Reconnect", async () => {
  const { clock, live, sockets, last, kind } = connection();
  last().open();
  await clock.advance(LIVE_TIMING.pongMs);
  assert.equal(kind(), "reconnecting");
  assert.deepEqual(sockets[0]!.closed, [1000], "the page closes the socket it gave up on");
  const delays: number[] = [];
  while (kind() === "reconnecting") {
    const state = live.state;
    assert.ok(state.kind === "reconnecting" && state.nextAttemptAt !== null);
    delays.push(state.nextAttemptAt - clock.now());
    await clock.advance(state.nextAttemptAt - clock.now());
    last().end(1006);
  }
  assert.equal(kind(), "offline");
  assert.equal(delays.length, LIVE_TIMING.attempts - 1);
  assert.deepEqual(delays, delays.map((_, index) => Math.min(LIVE_TIMING.maxRetryMs, LIVE_TIMING.firstRetryMs * 2 ** index) / 2), "doubling, spread by the random factor");
  const opened = sockets.length;
  await clock.advance(LIVE_TIMING.maxRetryMs * 10);
  assert.equal(sockets.length, opened, "offline tries nothing by itself");
  live.reconnect();
  assert.equal(sockets.length, opened + 1);
  last().open(); last().pong();
  assert.equal(kind(), "live");
});

test("4401 ends the socket for good and says so; nothing reconnects", async () => {
  const { clock, live, sockets, last, events, kind } = connection();
  last().open(); last().pong();
  last().end(CLOSE_SIGNED_OUT);
  assert.equal(kind(), "signed-out");
  assert.ok(events.includes("signed-out"));
  await clock.advance(LIVE_TIMING.maxRetryMs * 10);
  assert.equal(sockets.length, 1);
  live.reconnect();
  assert.equal(sockets.length, 1, "a signed-out connection is not reopened");
});

test("U15-05: a nonce that cannot be made ends the socket with a deadline for the next attempt, never a socket without one", () => {
  const { live, last, kind } = connection(() => { throw new Error("no source of nonces"); });
  last().open();
  assert.equal(kind(), "reconnecting", "the attempt failed instead of staying open without a deadline");
  const state = live.state;
  assert.ok(state.kind === "reconnecting" && state.nextAttemptAt !== null, "the next attempt is scheduled");
});

test("R07: a ping sent early for a change of room keeps the earlier ping's pong valid; each ping has its own deadline", async () => {
  // The earlier ping is answered late but in time, after the room changed; the newer one is answered within its own time.
  const first = connection();
  first.last().open(); first.last().pong();
  await first.clock.advance(LIVE_TIMING.pingMs);
  const sent = first.last().sent.length;
  await first.clock.advance(LIVE_TIMING.pongMs - 1_000);
  first.live.show("deploy-sync");
  assert.equal(first.last().sent.length, sent + 1, "the change of room is reported at once");
  first.last().pong(sent - 1);
  assert.equal(first.kind(), "live", "the earlier ping's pong is accepted");
  await first.clock.advance(1_000);
  assert.equal(first.kind(), "live", "the earlier ping's deadline is gone with its pong");
  await first.clock.advance(LIVE_TIMING.pongMs - 2_000);
  first.last().pong(sent);
  await first.clock.advance(LIVE_TIMING.pongMs);
  assert.equal(first.kind(), "live", "the newer ping answered within its own time");
  // Only the newer ping is answered: it answers the earlier one as well.
  const second = connection();
  second.last().open(); second.last().pong();
  await second.clock.advance(LIVE_TIMING.pingMs);
  await second.clock.advance(LIVE_TIMING.pongMs - 1_000);
  second.live.show("deploy-sync");
  second.last().pong();
  await second.clock.advance(LIVE_TIMING.pongMs);
  assert.equal(second.kind(), "live", "the newer pong answers the earlier ping too");
  // The newer ping is not answered: its own deadline ends the socket, not before.
  const third = connection();
  third.last().open(); third.last().pong();
  await third.clock.advance(LIVE_TIMING.pingMs);
  const before = third.last().sent.length;
  await third.clock.advance(LIVE_TIMING.pongMs - 1_000);
  third.live.show("deploy-sync");
  third.last().pong(before - 1);
  await third.clock.advance(LIVE_TIMING.pongMs - 1);
  assert.equal(third.kind(), "live", "the newer ping's deadline has not passed");
  await third.clock.advance(1);
  assert.equal(third.kind(), "reconnecting", "the unanswered newer ping ends the socket at its own deadline");
});
