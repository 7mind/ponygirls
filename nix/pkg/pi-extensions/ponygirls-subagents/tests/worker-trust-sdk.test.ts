/**
 * A worker follows the governing session's trust in its project, in a real worker process on the
 * real SDK: the project settings file of the worker's working directory is read only when the
 * supervisor's port says that the project is trusted. The file used here sets a reserve at which
 * the reported context compacts and a summary limit, so the worker's session file and its summary
 * request show whether Pi read it.
 */
import assert from "node:assert/strict";
import test from "node:test";
import { WorkerHandle } from "../src/worker-launch.ts";
import { KEEP, OWN_PROJECT_SETTINGS, sdkRoot, sizeLimits, twoTasks, withScriptedWorkers } from "./real-worker-fixture.ts";

test("a trusted project: the worker reads the settings file of its working directory", async () => {
  // 150000 is above 200000 - 100000, the file's reserve; its limit of 500 tokens is stated as 2000 characters.
  const run = await twoTasks(undefined, OWN_PROJECT_SETTINGS, true);
  assert.equal(run.compactions, 1, "the file's reserve is in force");
  assert.deepEqual(sizeLimits(run.bodies), ["2000"], "and so is its summary limit");
});

test("a project that is not trusted: the worker does not read the settings file of its working directory", async () => {
  // 150000 is not above 200000 - 16384, Pi's built-in reserve.
  const run = await twoTasks(undefined, OWN_PROJECT_SETTINGS, false);
  assert.equal(run.compactions, 0, "the file's reserve is not in force");
  assert.equal(run.bodies.length, 2, "two answers, no summary request");
});

test("a supervisor without the port: no decision is not trust, the worker does not read the file", async () => {
  const run = await twoTasks(undefined, OWN_PROJECT_SETTINGS, undefined);
  assert.equal(run.compactions, 0, "the file's reserve is not in force");
  assert.equal(run.bodies.length, 2, "two answers, no summary request");
});

test("an initialize payload without the field: the worker does not read the file, whatever the supervisor would have said", async (t) => {
  // The supervisor always says a decision, so the field is taken out of the payload on its way to the worker.
  const request = WorkerHandle.prototype.request;
  const takenOut: unknown[] = [];
  t.mock.method(WorkerHandle.prototype, "request", function (this: WorkerHandle, ...args: Parameters<WorkerHandle["request"]>) {
    const [operation, payload, opts] = args;
    if (operation !== "initialize") return request.apply(this, args);
    const { projectTrusted, ...rest } = payload as Record<string, unknown>;
    takenOut.push(projectTrusted);
    return request.call(this, operation, rest, opts);
  });
  const run = await twoTasks(undefined, OWN_PROJECT_SETTINGS, true);
  assert.deepEqual(takenOut, [true], "one launch, whose payload said true before the field was taken out");
  assert.equal(run.compactions, 0, "the file's reserve is not in force");
  assert.equal(run.bodies.length, 2, "two answers, no summary request");
});

test("a project that is not trusted and given compaction values: the given reserve applies, the file's summary limit is not read", async () => {
  const run = await twoTasks({ reserveTokens: 100_000, keepRecentTokens: KEEP }, OWN_PROJECT_SETTINGS, false);
  assert.equal(run.compactions, 1, "150000 is above 200000 - 100000, the given reserve");
  assert.ok(run.bodies.length >= 3, "the summary request reached the endpoint");
  assert.deepEqual(sizeLimits(run.bodies), [], "no limit was given and the file's is not read, so the summary request states none");
});

test("a project that is not trusted and a settings file that is not JSON: the worker initializes and answers both tasks", async () => {
  // twoTasks itself asserts that both tasks succeeded.
  const run = await twoTasks(undefined, '{ "compaction": ', false);
  assert.equal(run.compactions, 0);
  assert.equal(run.bodies.length, 2, "two answers, no summary request");
});

test("a real worker refuses an initialize payload whose projectTrusted is not a boolean, with the payload check's message and no session", async () => {
  await withScriptedWorkers(async (_dir, initialize) => {
    const refused = await initialize("a-string", sdkRoot(), undefined, { projectTrusted: "yes" });
    assert.deepEqual([refused.ok, refused.code, refused.sessionId], [false, "INVALID", undefined], refused.message);
    assert.equal(refused.message, "INVALID: initialize.projectTrusted must be a boolean");
    // The same worker and payload with a decision, and without one: the refusal above is about the value.
    for (const [agentId, more] of [["trusted", { projectTrusted: true }], ["untrusted", { projectTrusted: false }], ["no-decision", {}]] as const) {
      const accepted = await initialize(agentId, sdkRoot(), undefined, more);
      assert.equal(accepted.ok, true, accepted.message);
      assert.ok(typeof accepted.sessionId === "string" && accepted.sessionId.length > 0, agentId);
    }
  });
});
