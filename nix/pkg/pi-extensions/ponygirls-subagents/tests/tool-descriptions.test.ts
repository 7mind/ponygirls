/**
 * What a child is told about where its file and shell tools run follows its
 * isolation: only a sandboxed child is told of a sandbox. The supervisor
 * sends the isolation in the initialize payload, and the worker words its
 * native tools by it.
 */
import assert from "node:assert/strict";
import test from "node:test";
import { join } from "node:path";
import { Type, type TSchema } from "typebox";
import { validateInitializePayload } from "../src/protocol.ts";
import { childToolSpec } from "../src/tools.ts";
import { ISOLATION_LEVELS, type Isolation } from "../src/types.ts";
import { nativeToolDefinition } from "../src/worker.ts";
import { DummyWorkspaceManager } from "../src/workspace.ts";
import { mkSup } from "./ctl-worker.ts";
import { TEST_GOVERNOR_CWD } from "./fake-worker.ts";

const spec = (name: string, isolation: Isolation) => childToolSpec<TSchema>(Type, name, isolation);
const text = (name: string, isolation: Isolation): string => spec(name, isolation).description;

test("the supervisor sends each child's isolation in its initialize payload, and the worker words bash by it", async () => {
  const workspace = new DummyWorkspaceManager();
  workspace.checkout = { workTree: TEST_GOVERNOR_CWD, gitDir: join(TEST_GOVERNOR_CWD, ".git"), head: "c0" };
  const { sup, byAgent } = mkSup({ workspace, policy: (p) => { p.repos = [{ repoId: "r1", checkoutPath: "/repo", readRoots: ["/repo"], allowWriters: true }]; } });
  const told: string[] = [];
  for (const isolation of ISOLATION_LEVELS) {
    const child = await sup.spawn("governor", { taskName: isolation, message: "m", profile: "writer", isolation, ...(isolation === "sandbox" ? { repoId: "r1" } : {}) }, `r-${isolation}`);
    const worker = byAgent(child.agentId)[0]!;
    assert.equal(worker.init!["isolation"], isolation);
    assert.ok(worker.initTools.includes("bash"), isolation);
    // The payload as the worker takes it, and the definition the worker registers from it.
    const checked = validateInitializePayload(worker.init);
    assert.ok(checked.ok, isolation);
    const bash = nativeToolDefinition<TSchema>(Type, checked.value, "bash").description;
    assert.equal(bash, text("bash", isolation));
    assert.equal(bash === text("bash", "sandbox"), isolation === "sandbox", `${isolation}: ${bash}`);
    told.push(bash);
  }
  assert.equal(new Set(told).size, ISOLATION_LEVELS.length, "one wording per isolation");
});

test("the worker takes only a known isolation, and words a payload without one as isolation none", () => {
  const payload = {
    taskText: "do it",
    profile: "writer",
    instructionHash: "",
    instructions: { contextFiles: [], skills: [] },
    model: { provider: "p", id: "m", thinkingLevel: "low" },
    taskRunId: "t-1",
    executionGeneration: 1,
    workdir: "/tmp",
    readRoots: [],
    writable: true,
    tools: ["bash"],
  };
  for (const isolation of ISOLATION_LEVELS) assert.equal(validateInitializePayload({ ...payload, isolation }).ok, true, isolation);
  for (const isolation of ["host", "", null, true]) {
    const checked = validateInitializePayload({ ...payload, isolation });
    assert.equal(!checked.ok && checked.error.message, "INVALID: initialize.isolation must be none/worktree/sandbox", String(isolation));
  }
  const without = validateInitializePayload(payload);
  assert.ok(without.ok);
  assert.equal(nativeToolDefinition<TSchema>(Type, without.value, "bash").description, text("bash", "none"));
});
