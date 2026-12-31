import assert from "node:assert/strict";
import { createServer, type Server } from "node:net";
import test from "node:test";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { PRODUCTION_LIMITS, type ServiceLimits } from "../src/limits.ts";
import { LIVE_CLOSE, LIVE_KIND, LIVE_PATH, type LiveClient, type LiveEvent, pingBytes } from "../src/live.ts";
import { ManualScheduler, TEST_EPOCH_MS } from "../src/memory/clock.ts";
import { directLive, parsePing } from "../src/memory/live.ts";
import type { MemoryBlabber } from "../src/memory/service.ts";
import { contractService, memoryProfile, openMemoryWorld } from "../src/memory/world.ts";
import { blabberClientContract } from "../src/suite/index.ts";
import { requestLive, upgradeHeaders, websocketKey } from "../src/websocket.ts";

// The in-memory leg serves search by meaning over the scripted vectors; `memoryProfile` itself, which the dashboard's
// cases use, serves Lexical only, as a service without an embedding endpoint.
for (const othersDirect of ["allowed", "refused"] as const) {
  const profile = { ...memoryProfile(othersDirect), scriptedEmbedding: true };
  blabberClientContract(`in-memory service, othersDirect ${othersDirect}`, profile, () => openMemoryWorld(profile));
}

const never = new AbortController().signal;

/** An in-memory service on a manual clock (production limits unless given), and a socket of a browser session of `account`. */
function served(account: string, limits: ServiceLimits = PRODUCTION_LIMITS): { scheduler: ManualScheduler; service: MemoryBlabber; session: string; socket: LiveClient } {
  const scheduler = new ManualScheduler(TEST_EPOCH_MS);
  const service = contractService(scheduler, { ...memoryProfile("refused"), limits });
  const session = service.signIn(account, undefined);
  const socket = openSocket(service, session);
  return { scheduler, service, session, socket };
}

function openSocket(service: MemoryBlabber, session: string): LiveClient {
  return directLive((peer) => service.openLive(service.liveCaller({ kind: "cookie", session, actor: undefined }), peer), () => service.live.idle());
}

function withLive(change: Partial<ServiceLimits["live"]>): ServiceLimits {
  return { ...PRODUCTION_LIMITS, live: { ...PRODUCTION_LIMITS.live, ...change } };
}

function pings(count: number): Uint8Array[] {
  return Array.from({ length: count }, (_, i) => pingBytes(`n${i}`, i, undefined));
}

function attach(service: MemoryBlabber, token: string, room: string, nick: string): Promise<unknown> {
  const key = `pi:${nick}`;
  return service.sessionClient(token).attach(new AttachRequest(room, key, new AgentInfo("t", "h", "pi", nick, "m", "high"), nick, "", Accept.Room, undefined), never);
}

async function closing(socket: LiveClient): Promise<LiveEvent[]> {
  await socket.settled();
  return socket.drain();
}

test("the in-memory service's live socket: the production heartbeat is 30 s and the live limits are the example configuration's", async () => {
  assert.deepEqual({ ...PRODUCTION_LIMITS.live }, { heartbeatMs: 30_000, socketsPerAccount: 32, socketsPerSession: 8, frameBytes: 1_024, queuedFrames: 64, queuedBytes: 65_536 });
  assert.deepEqual(memoryProfile("refused").limits, PRODUCTION_LIMITS);
  const { scheduler, service, socket } = served("alice");
  await scheduler.advance(PRODUCTION_LIMITS.live.heartbeatMs - 1);
  await socket.settled();
  assert.equal(socket.heartbeats, 0, "no control ping before the heartbeat");
  await scheduler.advance(1);
  await socket.settled();
  assert.equal(socket.heartbeats, 1);
  service.close();
});

test("the in-memory service's live fixtures: a logout closes with 4401, closeSockets with the code given, an outage with 1013", async () => {
  const signedOut = served("alice");
  signedOut.service.signOut(signedOut.session);
  assert.deepEqual(await closing(signedOut.socket), [{ kind: "closed", code: LIVE_CLOSE.signedOut }]);
  const told = served("bob");
  told.service.live.closeSockets("bob", LIVE_CLOSE.heartbeatMissed);
  assert.deepEqual(await closing(told.socket), [{ kind: "closed", code: LIVE_CLOSE.heartbeatMissed }]);
  const failed = served("carol");
  failed.service.live.outage();
  assert.deepEqual(await closing(failed.socket), [{ kind: "closed", code: LIVE_CLOSE.tryLater }]);
  for (const ended of [signedOut, told, failed]) {
    assert.equal(ended.service.live.count(), 0, "a closed socket is forgotten");
    ended.service.close();
  }
});

test("the in-memory live socket bounds its control frames: as many pongs as queuedFrames wait and are written; one more closes with 1013", async () => {
  const limits = withLive({ queuedFrames: 4 });
  const within = served("alice", limits);
  within.socket.sendBurst(pings(4));
  await within.socket.settled();
  assert.deepEqual(within.socket.drain().map((event) => (event.kind === "frame" ? event.frame.kind : event.code)), Array(4).fill(LIVE_KIND.pong));
  const beyond = served("bob", limits);
  beyond.socket.sendBurst(pings(5));
  assert.deepEqual(await closing(beyond.socket), [{ kind: "closed", code: LIVE_CLOSE.tryLater }], "nothing of the queue is written before the close");
  // The bytes bound alike: two compact pongs fit in 70 bytes, three do not.
  const bytes = served("carol", withLive({ queuedBytes: 70 }));
  bytes.socket.sendBurst(pings(2));
  await bytes.socket.settled();
  assert.deepEqual(bytes.socket.drain().map((event) => event.kind === "frame" && event.frame.kind), [LIVE_KIND.pong, LIVE_KIND.pong]);
  bytes.socket.sendBurst(pings(3));
  assert.deepEqual(await closing(bytes.socket), [{ kind: "closed", code: LIVE_CLOSE.tryLater }]);
  for (const ended of [within, beyond, bytes]) ended.service.close();
});

test("the in-memory live socket judges a ping without throwing: every truncated prefix, invalid lengths and repeated values are invalid", () => {
  const valid = pingBytes("n", 1, undefined);
  assert.deepEqual(parsePing(valid), { nonce: "n", clientTs: 1, room: undefined });
  for (let end = 0; end < valid.length; end++) assert.equal(parsePing(valid.slice(0, end)), null, `truncated at ${end}`);
  for (const bytes of [Buffer.from([0, 0xff, 0xff, 0xff, 0xff, 0x7f]), Buffer.from([0, 0x84, 0, ...valid.slice(2)]),
    Buffer.concat([valid, valid]), Buffer.from([...valid, 0]), Buffer.from([...valid.slice(0, -1), 2])]) {
    assert.equal(parsePing(bytes), null);
  }
});

test("a demotion while a hint is pending suppresses the hint of a room the account may no longer read and sends rooms; nothing else", async () => {
  const { service, socket } = served("operator");
  await attach(service, service.issueToken("bob"), "elsewhere", "reviewer");
  await socket.settled();
  socket.drain();
  // A commit and the demotion in one turn: the hint is pending when the role changes.
  const posting = attach(service, service.issueToken("bob"), "elsewhere", "other");
  service.changeAccount("operator", "demote");
  await posting;
  await socket.settled();
  assert.deepEqual(socket.drain().map((event) => (event.kind === "frame" ? [event.frame.kind, event.frame.room] : [event.code])), [[LIVE_KIND.rooms, undefined]]);
  service.close();
});

test("hints held back and coalesced on the clock: a client that reads forward after every hint, and on its own timer, converges", async () => {
  const { scheduler, service, session, socket } = served("alice");
  const delayMs = 7_000;
  const person = await (async () => {
    const identity = await service.personClient(() => session, "").whoami(never);
    return service.personClient(() => session, identity.actor);
  })();
  const joined = await person.join(new JoinRequest("held", "", undefined), never);
  const bob = service.sessionClient(service.issueToken("bob"));
  await bob.attach(new AttachRequest("held", "pi:bob", new AgentInfo("t", "h", "pi", "bob", "m", "high"), "bob", "", Accept.Room, undefined), never);
  await socket.settled();
  socket.drain();
  service.live.delayHints(delayMs);
  /** The reference client: on a hint of the room it reads forward until next equals head. */
  let cursor = joined.readSeq;
  const shown: number[] = [];
  const readForward = async (): Promise<void> => {
    for (;;) {
      const page = await person.history(new HistoryRequest("held", undefined, cursor, 20, false), never);
      shown.push(...page.messages.map((message) => message.seq));
      cursor = page.next;
      if (page.next === page.head) return;
    }
  };
  const posted: number[] = [];
  for (const body of ["one", "two", "three"]) posted.push((await bob.post(new PostRequest("held", "pi:bob", [], body, undefined, `r-${body}`), never)).seq);
  await scheduler.advance(delayMs - 1);
  await socket.settled();
  assert.deepEqual(socket.drain(), [], "held back until the delay has passed");
  await scheduler.advance(1);
  await socket.settled();
  const hints = socket.drain();
  assert.equal(hints.length, 1, "three commits, one hint: coalesced");
  for (const event of hints) if (event.kind === "frame" && event.frame.kind === LIVE_KIND.room) await readForward();
  assert.deepEqual(shown, posted);
  // A post whose hint is still held when the client reads on its own timer: the late hint finds nothing new, and harm is none.
  posted.push((await bob.post(new PostRequest("held", "pi:bob", [], "four", undefined, "r-four"), never)).seq);
  await readForward();
  await scheduler.advance(delayMs);
  await socket.settled();
  for (const event of socket.drain()) if (event.kind === "frame" && event.frame.kind === LIVE_KIND.room) await readForward();
  assert.deepEqual(shown, posted, "every message once, in order");
  service.close();
});

test("the service's end ends its live sockets without a close frame, and their reports with them", async () => {
  const { service, socket } = served("alice");
  assert.equal(service.live.count(), 1);
  service.close();
  assert.deepEqual(await closing(socket), [{ kind: "closed", code: LIVE_CLOSE.abnormal }]);
  assert.equal(service.live.count(), 0);
});

/** A listener that answers a connection with `answer` (possibly nothing) and ends it. */
async function dropping(answer: string): Promise<{ origin: string; server: Server }> {
  const server = createServer((connection) => connection.end(answer));
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  const address = server.address();
  if (address === null || typeof address === "string") throw new Error("no port");
  return { origin: `http://127.0.0.1:${address.port}`, server };
}

test("a request of the live route whose connection ends before a complete response header fails, and says so", async () => {
  for (const answer of ["", "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n"]) {
    const { origin, server } = await dropping(answer);
    await assert.rejects(requestLive(origin, "GET", LIVE_PATH, upgradeHeaders(websocketKey()), null), /ended before a complete response header/);
    server.close();
  }
});
