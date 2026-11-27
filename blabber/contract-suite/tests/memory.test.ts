import assert from "node:assert/strict";
import test from "node:test";
import { PRODUCTION_LIMITS } from "../src/limits.ts";
import { LIVE_CLOSE, type LiveClient, type LiveEvent } from "../src/live.ts";
import { ManualScheduler, TEST_EPOCH_MS } from "../src/memory/clock.ts";
import { directLive } from "../src/memory/live.ts";
import type { MemoryBlabber } from "../src/memory/service.ts";
import { contractService, memoryProfile, openMemoryWorld } from "../src/memory/world.ts";
import { blabberClientContract } from "../src/suite/index.ts";

for (const othersDirect of ["allowed", "refused"] as const) {
  const profile = memoryProfile(othersDirect);
  blabberClientContract(`in-memory service, othersDirect ${othersDirect}`, profile, () => openMemoryWorld(profile));
}

/** A production in-memory service on a manual clock, and a socket of a browser session of `account`. */
function served(account: string): { scheduler: ManualScheduler; service: MemoryBlabber; session: string; socket: LiveClient } {
  const scheduler = new ManualScheduler(TEST_EPOCH_MS);
  const service = contractService(scheduler, memoryProfile("refused"));
  const session = service.signIn(account, undefined);
  const socket = directLive((peer) => service.openLive(service.liveCaller({ kind: "cookie", session, actor: undefined }), peer), () => service.live.idle());
  return { scheduler, service, session, socket };
}

async function closing(socket: LiveClient): Promise<LiveEvent[]> {
  await socket.settled();
  return socket.drain();
}

test("the in-memory service's live socket: the production heartbeat is 30 s and the live limits are the example configuration's", async () => {
  assert.deepEqual({ ...PRODUCTION_LIMITS.live }, { heartbeatMs: 30_000, socketsPerAccount: 32, socketsPerSession: 8, frameBytes: 1_024 });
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
