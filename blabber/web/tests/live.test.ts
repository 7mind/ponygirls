/**
 * The page's connection as a state machine on a manual clock with a scripted socket: the ping and its room, the pong,
 * the back-off with its countdown, offline, 4401, and frames read strictly. Against the service's own socket model the
 * same connection runs in workspace.test.ts.
 */
import assert from "node:assert/strict";
import { test } from "node:test";
import { CLOSE_SIGNED_OUT, LIVE_TIMING, LiveConnection, pingText, readFrame, type LiveState, type SocketLike } from "../src/live.ts";
import { PageClock } from "./support.ts";

class ScriptedSocket implements SocketLike {
  readyState = 0;
  sent: Array<{ nonce: string; clientTs: number; room: string | null }> = [];
  closed: number[] = [];
  onopen: (() => void) | null = null;
  onmessage: ((event: { data: unknown }) => void) | null = null;
  onclose: ((event: { code: number }) => void) | null = null;
  send(text: string): void {
    const frame = JSON.parse(text) as { kind: string; nonce: string; clientTs: number; room: string | null; serverTs: null; head: null };
    assert.deepEqual(Object.keys(frame).sort(), ["clientTs", "head", "kind", "nonce", "room", "serverTs"], "a ping is the six members of LiveFrame");
    assert.equal(frame.kind, "ping");
    this.sent.push({ nonce: frame.nonce, clientTs: frame.clientTs, room: frame.room });
  }
  close(code: number): void { this.closed.push(code); this.readyState = 3; }
  open(): void { this.readyState = 1; this.onopen?.(); }
  pong(): void {
    const last = this.sent.at(-1)!;
    this.onmessage?.({ data: JSON.stringify({ kind: "pong", nonce: last.nonce, clientTs: last.clientTs, serverTs: 1, room: null, head: null }) });
  }
  frame(json: unknown): void { this.onmessage?.({ data: typeof json === "string" ? json : JSON.stringify(json) }); }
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

test("hints are passed on as which reads to make; an invalid frame ends the socket", async () => {
  const { last, events, kind } = connection();
  last().open(); last().pong();
  last().frame({ kind: "room", nonce: null, clientTs: null, serverTs: null, room: "a", head: 7 });
  last().frame({ kind: "rooms", nonce: null, clientTs: null, serverTs: null, room: null, head: null });
  assert.deepEqual(events.filter((event) => event.startsWith("room")), ["room:a", "rooms"]);
  last().frame({ kind: "room", room: "a", head: 7 });
  assert.equal(kind(), "reconnecting", "a frame without the six members is no frame of the contract");
  assert.equal(readFrame("not json"), null);
  assert.equal(readFrame(JSON.stringify({ kind: "pong", nonce: "x", clientTs: 1, serverTs: 1, room: null, head: null, extra: 1 })), null);
  assert.equal(JSON.parse(pingText("n", 5, null)).room, null);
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
