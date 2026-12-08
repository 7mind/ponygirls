import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, renameSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test, { type TestContext } from "node:test";
import { createEventBus } from "@earendil-works/pi-coding-agent";
import { hostChildContext, registerChildContext, type ChildContextContributor } from "../../child-context/contract.ts";
import { directoryIdentity } from "../../child-context/filesystem.ts";
import { defaultSupervisorPolicy } from "../src/policy.ts";
import { HostToolExecutor } from "../src/sandbox.ts";
import { Supervisor } from "../src/supervisor.ts";
import { CtlWorker } from "./ctl-worker.ts";
import { testGovernor } from "./fake-worker.ts";

function fixture(t: TestContext, source: () => ChildContextContributor | undefined) {
  const root = mkdtempSync(join(tmpdir(), "child-access-")), project = join(root, "project"), cwd = join(project, "middle/package");
  mkdirSync(cwd, { recursive: true });
  const workers: CtlWorker[] = [], host = new HostToolExecutor();
  const jobs = t.mock.method(host, "exec");
  const sup = new Supervisor({ rootId: "access", rootDir: join(root, "store"), policy: defaultSupervisorPolicy(), childContext: source,
    governor: () => ({ ...testGovernor(), cwd }), executors: { host, sandbox: host },
    workerFactory: ({ agentId }) => { const worker = new CtlWorker(agentId); workers.push(worker); return worker; } });
  t.after(async () => { try { await sup.shutdown(); } finally { rmSync(root, { recursive: true, force: true }); } });
  return { project, cwd, sup, workers, readerJobs: () => jobs.mock.calls.filter(call => call.arguments[0].argv.includes("--input-type=commonjs")).length,
    spawn: (taskName: string) => sup.spawn("governor", { taskName, profile: "writer", message: "Write.", isolation: "none" }, taskName) };
}

const offer = (text: string) => ({ prefix: text, fragments: [{ key: "build", text, offset: 0, replay: "tool-result-only" as const }] });

test("a contributor reads both exact files in its chosen directory order and a different relative file after access", async t => {
  const source: ChildContextContributor = { id: "manifest",
    plan: spawn => ({ availableFiles: spawn.availableFiles, selection: spawn.selection,
      workspace: dirs => [dirs.at(-1)!, dirs[0]!].flatMap(directory => ["LABEL", "REVISION"].map(name => ({ directory, names: [name], required: true }))),
      prepare(_selected, read) { if ("error" in read) throw read.error; return { files: read.files, data: "build", verifyInstallation: false }; },
      validate() {} }),
    onAccess: () => ({ workspace: dirs => [{ directory: dirs.at(-1)!, names: ["info/flags.txt"], required: true }],
      finish: files => offer(`${files[0]!.content}\n`) }),
  };
  const { project, cwd, workers, readerJobs, spawn } = fixture(t, () => source);
  execFileSync("git", ["-C", project, "init", "-q"]);
  execFileSync("git", ["-C", project, "-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false", "-c", "user.name=test", "-c", "user.email=test@invalid", "commit", "--allow-empty", "-qm", "base"]);
  const files = [cwd, project].flatMap((dir, i) => ["LABEL", "REVISION"].map(name => ({ path: join(dir, name), content: `\uFEFF${name} ${i}` })));
  for (const file of files) writeFileSync(file.path, file.content);
  writeFileSync(join(project, "middle/LABEL"), Buffer.alloc(150_000));
  mkdirSync(join(cwd, "info")); writeFileSync(join(cwd, "info/flags.txt"), "\uFEFFflags"); writeFileSync(join(cwd, "data"), "value");
  await spawn("manifest");
  assert.deepEqual(workers[0].init?.instructions, { skills: [], contextFiles: files });
  assert.equal((await workers[0].call("read", { path: "data" })).content, "\uFEFFflags\nvalue");
  assert.equal(readerJobs(), 2);
});

test("startup files and access annotations need neither opaque state nor an installation receipt", async t => {
  const file = { path: "build", content: "1.0" };
  const source: ChildContextContributor = { id: "metadata",
    plan: spawn => ({ availableFiles: spawn.availableFiles, selection: spawn.selection, workspace: null,
      prepare: selected => ({ files: [...selected, file], data: null, verifyInstallation: false }), validate() {} }),
    onAccess: access => {
      assert.equal(access.data, null); assert.deepEqual(access.files, [file]);
      return { workspace: null, finish: () => offer("meta\n") };
    },
  };
  const { cwd, workers, readerJobs, spawn } = fixture(t, () => source);
  writeFileSync(join(cwd, "data"), "value"); await spawn("metadata");
  assert.deepEqual(workers[0].init?.instructions, { skills: [], contextFiles: [file] });
  assert.equal(workers[0].init?.verifyInstalledInstructions, undefined);
  const reply = await workers[0].call("read", { path: "data" });
  assert.equal(reply.content, "meta\nvalue"); assert.equal(reply.isError, false);
  assert.equal(readerJobs(), 0);
});

test("a bare access observer uses the verified directory without startup data, installation receipts or reader jobs", async t => {
  const bus = createEventBus(), host = hostChildContext(bus, () => undefined);
  const { cwd, workers, sup, readerJobs, spawn } = fixture(t, host.current);
  const scope = { rootSessionId: "access", cwd }; host.attach(scope); t.after(() => host.close());
  const actual = join(cwd, "output"); mkdirSync(actual); symlinkSync(actual, join(cwd, "alias"));
  let calls = 0;
  const stateless: ChildContextContributor = { id: "output", onAccess(input, directory) {
    calls++;
    assert.equal(input.data, null);
    const { path, dev, ino, birth } = directory;
    assert.deepEqual({ path, dev, ino, birth }, directoryIdentity(actual));
    return { workspace: null, finish: () => offer(`Output: ${directory.path}\n`) };
  } };
  await spawn("ordinary");
  const declined = registerChildContext(bus, scope, { ...stateless, plan: () => undefined }, assert.fail);
  await spawn("declined"); declined();
  const stop = registerChildContext(bus, scope, stateless, assert.fail); t.after(stop);
  await spawn("observed");
  for (const [i, worker] of workers.entries()) {
    assert.equal(worker.init?.verifyInstalledInstructions, undefined);
    const reply = await worker.call("write", { path: "alias/file", content: "ok" });
    assert.equal(reply.isError, false);
    assert.equal(reply.content, `${i === 2 ? `Output: ${actual}\n` : ""}Wrote 2 bytes to alias/file`);
  }
  assert.equal(calls, 1); assert.equal(readerJobs(), 0);
  const records = sup.runStore.readSince(0, Infinity).records;
  assert.ok(!records.some(r => r.kind === "history.source" && r.body.installedInstructionHash));
  assert.deepEqual(records.filter(r => r.kind === "agent.spawned").map(r => r.body.childContext), [undefined, undefined, { contributorId: stateless.id, data: null, verifyInstallation: false }]);
});

for (const required of [true, false]) test(`a replaced directory cannot satisfy a post-access file request (required: ${required})`, async t => {
  const source: ChildContextContributor = { id: "flags", onAccess: (_input, directory) => ({
    workspace: () => [{ directory: directory.path, names: ["flags"], required }],
    finish: files => files.length ? offer(files[0]!.content) : undefined, failure: () => "Flags unavailable\n",
  }) };
  const { cwd, workers, spawn, sup } = fixture(t, () => source), dir = join(cwd, "pkg");
  mkdirSync(dir);
  await spawn("writer");
  const read = sup.toolBroker.readWorkspace.bind(sup.toolBroker);
  t.mock.method(sup.toolBroker, "readWorkspace", (...args: Parameters<typeof read>) => {
    renameSync(dir, join(cwd, "moved")); mkdirSync(dir); writeFileSync(join(dir, "flags"), "replacement");
    return read(...args);
  });
  const reply = await workers[0].call("write", { path: "pkg/file", content: "ok" });
  assert.deepEqual(reply, { content: `${required ? "Flags unavailable\n" : ""}Wrote 2 bytes to pkg/file`, isError: false });
  assert.equal(readFileSync(join(cwd, "moved/file"), "utf8"), "ok");
});

test("a selector narrowing its access grant cannot launch a reader or attach anything to a completed write", async t => {
  let granted = true;
  const source: ChildContextContributor = { id: "manifest", observes: () => granted, onAccess: () => ({
    workspace(dirs) { granted = false; return [{ directory: dirs[0]!, names: ["file"], required: true }]; },
    finish: () => offer("unapproved\n"),
  }) };
  const { workers, readerJobs, spawn } = fixture(t, () => source);
  await spawn("writer");
  assert.deepEqual(await workers[0].call("write", { path: "file", content: "ok" }), { content: "Wrote 2 bytes to file", isError: false });
  assert.equal(readerJobs(), 0);
});

for (const fault of ["observes before", "observes after", "onAccess", "finish", "failure", "invalid offer"]) test(`observer fault (${fault}) does not prevent or relabel a native write`, async t => {
  const source: ChildContextContributor = { id: "annotator",
    observes() {
      if (fault === "observes before" || fault === "observes after" && existsSync(path)) throw Error(fault);
      return true;
    },
    onAccess() {
      if (fault === "onAccess") throw Error(fault);
      return { workspace: null, finish() {
        if (fault === "invalid offer") return { ...offer("missing text"), prefix: "x" };
        throw Error("finish");
      }, ...(fault === "failure" ? { failure() { throw Error("failure"); } } : {}) };
    },
  };
  const { cwd, workers, readerJobs, spawn, sup } = fixture(t, () => source), path = join(cwd, "file");
  await spawn("writer");
  const reply = await workers[0].call("write", { path: "file", content: "ok" });
  const records = sup.runStore.readSince(0, Infinity).records;
  assert.deepEqual(reply, { content: "Wrote 2 bytes to file", isError: false });
  assert.equal(readFileSync(path, "utf8"), "ok"); assert.equal(readerJobs(), 0);
  assert.deepEqual(records.filter(r => r.kind === "tool.outcome").map(r => [r.body.status, r.body.preview]), [["ok", reply.content]]);
  assert.ok(!records.some(r => r.kind === "agent.context_offered"));
  assert.ok(sup.noticesSince(0, 100).lines.some(line => line.includes("annotator") && line.includes(fault === "invalid offer" ? "finish" : fault)));
});

test("a context receipt journal fault remains an error; it is not an observer diagnostic", async t => {
  const source: ChildContextContributor = { id: "annotator", onAccess: () => ({ workspace: null, finish: () => offer("built\n"), failure: () => "fallback\n" }) };
  const { cwd, workers, spawn, sup } = fixture(t, () => source);
  await spawn("writer");
  const append = sup.runStore.append.bind(sup.runStore);
  t.mock.method(sup.runStore, "append", (...args: Parameters<typeof append>) => {
    if (args[0] === "agent.context_offered") throw Error("journal refused receipt");
    return append(...args);
  });
  const reply = await workers[0].call("write", { path: "file", content: "ok" });
  assert.equal(readFileSync(join(cwd, "file"), "utf8"), "ok"); assert.equal(reply.isError, true);
  assert.match(reply.content, /journal refused receipt/);
  assert.ok(!sup.noticesSince(0, 100).lines.some(line => line.includes("annotator")));
});
