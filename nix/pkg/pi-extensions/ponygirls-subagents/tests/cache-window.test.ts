/**
 * A wait ends early enough for the caller's next provider request to find the prompt cache. The provider keeps a
 * cache entry for a fixed time from the start of the request that last read it, and a wait that outlasts it makes
 * the next request write its whole prompt again. The windows here are short ones given to the supervisor; the
 * production values have their own test.
 */
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { existsSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import test from "node:test";
import { LONG_PROMPT_CACHE_LIFETIME_MS, PROMPT_CACHE_LIFETIME_MS, PROMPT_CACHE_MARGIN_MS, cacheSafeWaitMs, promptCacheWindowMs } from "../src/cache-window.ts";
import type { ProviderAdmissionResponse } from "../src/protocol.ts";
import { PROTOCOL_VERSION } from "../src/types.ts";
import type { ProviderAdmissionHandler } from "../src/worker-launch.ts";
import { defaultSupervisorPolicy } from "../src/policy.ts";
import { DummyToolExecutor } from "../src/sandbox.ts";
import { InMemoryRunStore } from "../src/store.ts";
import { Supervisor } from "../src/supervisor.ts";
import { DummyWorkspaceManager } from "../src/workspace.ts";
import { CtlWorker, mkSup, tick } from "./ctl-worker.ts";
import { TEST_MODEL, bothExecutors, testGovernor, until } from "./fake-worker.ts";
import { testDir } from "./test-dirs.ts";

/** The window the test supervisors are given, and a timeout a caller asks for that is far beyond it. */
const WINDOW_MS = 400;
const ASKED_MS = 5_000;
/** A wait that ended this long before the asked timeout was not the asked timeout running out. */
const WELL_BEFORE_ASKED_MS = ASKED_MS - 1_000;
/** Timers may fire a little early by their rounding. */
const TIMER_SLACK_MS = 20;

type AdmittingWorker = CtlWorker & { admit: () => Promise<ProviderAdmissionResponse> };

/**
 * A supervisor whose workers a test can make ask for the admission of a provider request, as a real worker does
 * before each one, and whose governing session says when its model's latest request started.
 */
function admitting(windowMs: number, governorRequestStartedAt: () => number | null = () => null): { sup: ReturnType<typeof mkSup>["sup"]; worker: (agentId: string) => AdmittingWorker } {
  const workers = new Map<string, AdmittingWorker>();
  const { sup } = mkSup({
    cacheWindowMs: windowMs,
    governorCacheRequest: () => {
      const startedAt = governorRequestStartedAt();
      return startedAt === null ? null : { startedAt, cacheRetention: undefined };
    },
    policy: (p) => { p.nesting = true; p.maxDepth = 2; },
    factory: ({ agentId }) => {
      const worker = new CtlWorker(agentId);
      const made: AdmittingWorker = Object.assign(worker, {
        admit: (): Promise<ProviderAdmissionResponse> => Promise.reject(new Error("the supervisor set no admission handler")),
        setProviderAdmissionRequestHandler(handler: ProviderAdmissionHandler): void {
          made.admit = () => {
            const payload = { reason: "stream", provider: TEST_MODEL.provider, modelId: TEST_MODEL.id, thinkingLevel: TEST_MODEL.thinkingLevel, cacheRetention: null };
            return handler(payload, { protocolVersion: PROTOCOL_VERSION, rootEpoch: sup.currentEpoch, agentId, workerInstanceId: worker.instanceId, requestId: randomUUID(), seq: 1, type: "request", operation: "provider.admission", taskRunId: worker.taskRunId, executionGeneration: worker.generation, payload });
          };
        },
      });
      workers.set(agentId, made);
      return made;
    },
  });
  return { sup, worker: (agentId) => workers.get(agentId)! };
}

test("a child's wait ends while the prompt cache of its latest provider request is alive", async (t) => {
  const { sup, worker } = admitting(WINDOW_MS);
  t.after(() => sup.shutdown());
  const parent = await sup.spawn("governor", { taskName: "parent", message: "delegate", profile: "reader" }, "spawn-parent");
  const child = await sup.spawn(parent.agentId, { taskName: "child", message: "work for a long time", profile: "reader" }, "spawn-child");
  await tick();
  // The parent's model answers a request with a wait for its child, which does not settle.
  assert.deepEqual(await worker(parent.agentId).admit(), { ok: true });
  const requestStartedAt = Date.now();
  const answer = await worker(parent.agentId).call("wait_agent", { targets: [{ agentId: child.agentId, taskRunId: child.taskRunId }], condition: "all_settled", timeout_ms: ASKED_MS });
  const waited = Date.now() - requestStartedAt;
  assert.equal(answer.isError, false, answer.content);
  assert.equal((JSON.parse(answer.content) as { reason: string }).reason, "timeout");
  assert.ok(waited < WELL_BEFORE_ASKED_MS, `the wait outlasted the cache window: it took ${waited} ms with a window of ${WINDOW_MS} ms`);
  assert.ok(waited >= WINDOW_MS - TIMER_SLACK_MS, `the wait ended ${waited} ms after the request started, before the window of ${WINDOW_MS} ms`);
});

test("the governing session's wait ends while the prompt cache of its latest request is alive", async (t) => {
  let requestStartedAt: number | null = null;
  const { sup } = admitting(WINDOW_MS, () => requestStartedAt);
  t.after(() => sup.shutdown());
  // Supervisor setup can outlast the short test window; the request starts only once the session exists.
  requestStartedAt = Date.now();
  const result = await sup.wait("governor", sup.runStore.durableSeq(), ASKED_MS, null, "activity");
  const waited = Date.now() - requestStartedAt;
  assert.equal(result.reason, "timeout");
  assert.ok(waited < WELL_BEFORE_ASKED_MS, `the wait outlasted the cache window: it took ${waited} ms with a window of ${WINDOW_MS} ms`);
  assert.ok(waited >= WINDOW_MS - TIMER_SLACK_MS, `the wait ended ${waited} ms after the request started, before the window of ${WINDOW_MS} ms`);
});

test("a wait lasts as asked when no request of the caller is known, or when its cache window has passed", async (t) => {
  const askedMs = 3 * WINDOW_MS;
  let requestStartedAt: number | null = null;
  const { sup } = admitting(WINDOW_MS, () => requestStartedAt);
  t.after(() => sup.shutdown());
  for (const [name, startedAgoMs] of [["no request known", null], ["window passed", 2 * WINDOW_MS]] as const) {
    requestStartedAt = startedAgoMs === null ? null : Date.now() - startedAgoMs;
    const started = Date.now();
    const result = await sup.wait("governor", sup.runStore.durableSeq(), askedMs, null, "activity");
    assert.equal(result.reason, "timeout", name);
    assert.ok(Date.now() - started >= askedMs - TIMER_SLACK_MS, `${name}: the wait ended after ${Date.now() - started} ms, before the ${askedMs} ms asked`);
  }
});

test("a wait is shortened to what is left of the cache window, and never lengthened", () => {
  const window = 280_000;
  assert.equal(cacheSafeWaitMs(300_000, 1_000_000, 1_010_000, window), 270_000, "ten seconds of the window are spent");
  assert.equal(cacheSafeWaitMs(30_000, 1_000_000, 1_010_000, window), 30_000, "a shorter wait is left as asked");
  assert.equal(cacheSafeWaitMs(300_000, 1_000_000, 1_279_999, window), 1, "the last millisecond of the window");
  assert.equal(cacheSafeWaitMs(300_000, 1_000_000, 1_280_000, window), 300_000, "the window has just passed");
  assert.equal(cacheSafeWaitMs(300_000, 1_000_000, 2_000_000, window), 300_000, "the window passed long ago");
  assert.equal(cacheSafeWaitMs(300_000, null, 1_010_000, window), 300_000, "no request is known");
});

test("the production windows: five minutes less the margin, or an hour less the margin with long retention", () => {
  assert.equal(PROMPT_CACHE_LIFETIME_MS, 300_000);
  assert.equal(LONG_PROMPT_CACHE_LIFETIME_MS, 3_600_000);
  assert.equal(PROMPT_CACHE_MARGIN_MS, 20_000);
  assert.equal(promptCacheWindowMs(undefined), 280_000);
  assert.equal(promptCacheWindowMs("short"), 280_000);
  assert.equal(promptCacheWindowMs("long"), 3_580_000);
});

test("a worker is launched with the cache retention of the governing process, and without one when that has none", async (t) => {
  for (const cacheRetention of ["long", undefined]) {
    const dir = testDir("subagents-cache-retention-");
    const seen = join(dir, "seen.json");
    // Stands in for the worker executable: it says what it was launched with and leaves, which fails the launch.
    const workerPath = join(dir, "worker.mjs");
    writeFileSync(workerPath, `import { writeFileSync } from "node:fs";\nwriteFileSync(${JSON.stringify(seen)}, JSON.stringify({ retention: process.env.PI_CACHE_RETENTION ?? null }));\n`);
    const sup = new Supervisor({
      rootId: "root-1",
      governor: testGovernor,
      rootDir: join(dir, "root"),
      store: new InMemoryRunStore("root-1"),
      policy: defaultSupervisorPolicy(),
      executors: bothExecutors(new DummyToolExecutor()),
      workspace: new DummyWorkspaceManager(),
      workerPath,
      ...(cacheRetention === undefined ? {} : { cacheRetention }),
    });
    t.after(() => sup.shutdown());
    await sup.spawn("governor", { taskName: "probe", message: "start", profile: "reader" }, "spawn").catch(() => undefined);
    await until(() => existsSync(seen), 10_000, "the stand-in worker ran");
    assert.deepEqual(JSON.parse(readFileSync(seen, "utf8")), { retention: cacheRetention ?? null }, String(cacheRetention));
  }
});
