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

const SANDBOX_BASH = "Run a shell command in the restricted sandbox: your worktree is writable, there is no network, and your home directory is private scratch.";
const HOST = ["worktree", "none"] as const;

type Schema = { properties?: Record<string, { description?: string }> };

const spec = (name: string, isolation: Isolation) => childToolSpec<TSchema>(Type, name, isolation);
const text = (name: string, isolation: Isolation): string => spec(name, isolation).description;
const pathHint = (name: string, isolation: Isolation): string | undefined => (spec(name, isolation).parameters as Schema).properties?.["path"]?.description;

for (const isolation of HOST) {
  test(`bash of a host child (${isolation}) claims no sandbox, private home or missing network, and says whose the home directory is`, () => {
    const bash = text("bash", isolation);
    assert.match(bash, /^Run a shell command on the host, under the user's real account with its environment and network access, in your working directory \(/);
    // The word occurs once, where it is denied.
    assert.deepEqual(bash.match(/[^.:]*sandbox[^.:]*/gi), [" This is not a sandbox"]);
    assert.doesNotMatch(bash, /private|no network|\bview\b/i);
    assert.match(bash, /the home directory is the user's real home, and it and everything else outside your (assigned worktree|working directory) belong to the user and to other sessions\./);
    assert.match(bash, /put scratch files in a directory you make with `mktemp -d`, and delete nothing you did not create\.$/);
  });
}

test("bash of a host child says what its working directory is: its own worktree, or its parent's directory", () => {
  const worktree = text("bash", "worktree");
  assert.match(worktree, /in your working directory \(the worktree assigned to you, or a directory inside it\)\./);
  assert.match(worktree, /Write only inside your assigned worktree and at paths your task names,/);
  const none = text("bash", "none");
  assert.match(none, /in your working directory \(your parent's own, which it shares with you\)\./);
  assert.match(none, /Write only inside your working directory and at paths your task names,/);
  assert.doesNotMatch(none, /worktree/, "a child with isolation none has no worktree");
});

test("bash of a sandboxed child is the sandbox text", () => {
  assert.equal(text("bash", "sandbox"), SANDBOX_BASH);
});

test("the file tools of a host child name the host, and no view or worktree that would confine them", () => {
  for (const isolation of HOST) {
    for (const name of ["read", "grep", "find", "ls"]) {
      assert.match(text(name, isolation), / on the host[. ]/, `${name}/${isolation}`);
      assert.doesNotMatch(text(name, isolation), /sandbox|\bview\b|worktree/i, `${name}/${isolation}`);
    }
    const own = isolation === "worktree" ? "your assigned worktree" : "your working directory";
    assert.equal(text("write", isolation), `Create or overwrite a file on the host, where nothing confines this tool: write only inside ${own} and at paths your task names.`);
    assert.ok(text("edit", isolation).startsWith(`Edit a file on the host with exact text replacements; nothing confines this tool, so edit only inside ${own} and at paths your task names. `), text("edit", isolation));
    // Relative paths resolve in the working directory, which under worktree isolation may lie below the worktree's top.
    assert.equal(pathHint("write", isolation), "Path to the file (relative to your working directory, or absolute)");
  }
  for (const name of ["write", "edit"]) assert.doesNotMatch(text(name, "none"), /worktree/, `${name}: a child with isolation none has no worktree`);
});

test("the file tools of a sandboxed child name its view and its worktree", () => {
  for (const name of ["read", "grep", "find", "ls"]) assert.match(text(name, "sandbox"), / inside your workspace view[. ]/, name);
  for (const name of ["write", "edit"]) assert.match(text(name, "sandbox"), / a file inside your assigned worktree[. ]/, name);
  assert.equal(pathHint("write", "sandbox"), "Path to the file (relative to the worktree or absolute inside it)");
  for (const name of ["read", "grep", "find", "ls", "write", "edit", "bash"]) assert.doesNotMatch(text(name, "sandbox"), /\bhost\b/, name);
});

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
    assert.equal(bash === SANDBOX_BASH, isolation === "sandbox", `${isolation}: ${bash}`);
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
