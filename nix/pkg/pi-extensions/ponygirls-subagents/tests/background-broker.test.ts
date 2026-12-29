import assert from "node:assert/strict";
import childProcess from "node:child_process";
import { once } from "node:events";
import { syncBuiltinESMExports } from "node:module";
import type { Socket } from "node:net";
import { PassThrough, type Readable } from "node:stream";
import { randomUUID } from "node:crypto";
import fs, { existsSync, mkdirSync, readFileSync, rmdirSync, symlinkSync, unlinkSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import test from "node:test";
import { setTimeout as delay } from "node:timers/promises";
import { ToolBroker, type BrokerCaller } from "../src/broker.ts";
import { BwrapToolExecutor, DummyToolExecutor, HostToolExecutor, resolveExe, type ToolExecutor } from "../src/sandbox.ts";
import { InMemoryRunStore } from "../src/store.ts";
import { testDir } from "./test-dirs.ts";

function setup(executor: ToolExecutor, sandbox: boolean, extraPath?: string) {
  const rootDir = testDir("sa-bg-broker-");
  const workdir = join(rootDir, "work"), tmpDir = join(rootDir, "scratch");
  mkdirSync(workdir); mkdirSync(tmpDir);
  const caller: BrokerCaller = {
    agentId: "one", taskRunId: "first", generation: 1, workdir, writableRoot: workdir,
    grants: { tools: ["read", "grep", "bash"], externalTools: [], repos: [], shell: true, network: false, nesting: false,
      maxDepth: 1, isolation: sandbox ? "sandbox" : "none" },
    sandbox: sandbox ? { readRoots: [], hidePaths: [rootDir], tmpDir } : null,
  };
  const store = new InMemoryRunStore("root");
  const path = dirname(resolveExe("bash"));
  const unused = new DummyToolExecutor();
  const broker = new ToolBroker({ sandbox: sandbox ? executor : unused, host: sandbox ? unused : executor }, store, [path],
    { PATH: extraPath ? `${path}:${extraPath}` : path, CHECK: "restricted" }, { PATH: path, CHECK: "host" }, new Set(), { rootDir, agentDir: join(rootDir, "profile") });
  const launch = (command: string, digest?: string) => broker.spawnBackground(caller, randomUUID(), randomUUID(), { action: "spawn", label: "test", command, digest });
  return { broker, caller, store, launch, unused };
}

for (const sandbox of [false, true]) test(`background jobs use the bash view and expose a readable log (${sandbox ? "bwrap" : "host"})`, async t => {
  const exec = sandbox ? new BwrapToolExecutor() : new HostToolExecutor();
  if (!exec.probe().ok) { t.skip("bwrap unavailable; task view was not exercised"); return; }
  const { launch, broker, caller, unused } = setup(exec, sandbox);
  const command = 'printf "%s\\n" "$PWD" "$CHECK" > output; printf "marker:%s\\n" "$CHECK" >&2';
  const task = await launch(command);
  await task.committed;
  const log = task.runner.summary().logPath;
  assert.equal(task.runner.evidence?.state, "completed", JSON.stringify(task.runner.result()));
  const marker = sandbox ? "restricted" : "host";
  assert.equal(readFileSync(join(caller.workdir, "output"), "utf8"), `${caller.workdir}\n${marker}\n`);
  for (const tool of ["read", "grep"]) {
    const result = await broker.execute(caller, { tool, args: { path: log, pattern: "marker" } });
    assert.ok(result.stdout.includes(`marker:${marker}`), JSON.stringify(result));
  }
  if (sandbox) {
    const attempt = await broker.execute(caller, { tool: "bash", args: { command: `printf append >> '${log}'` } });
    assert.notEqual(attempt.exitCode, 0);
  }
  assert.equal(unused.specs.length, 0);
});

test("unguarded, stale, duplicate and unjournaled launches cannot reach the executor", async () => {
  const exec = new DummyToolExecutor();
  const { broker, caller, store } = setup(exec, false);
  const args = { action: "spawn" as const, label: "test", command: "true" };
  await assert.rejects(broker.spawnBackground({ ...caller, grants: { ...caller.grants, shell: false } }, "a", randomUUID(), args), /POLICY_DENIED/);
  await assert.rejects(broker.spawnBackground({ ...caller, generation: null }, "a", randomUUID(), args), /STALE_GENERATION/);
  await broker.execute(caller, { operationId: "a", tool: "read", args: { path: "." } });
  await assert.rejects(broker.spawnBackground(caller, "a", randomUUID(), args), /DUPLICATE_REQUEST/);
  store.append = () => { throw new Error("intent write failed"); };
  await assert.rejects(broker.spawnBackground(caller, "b", randomUUID(), args), /intent write failed/);
  assert.equal(exec.specs.length, 1);
});

test("failed outcome delivery fences launches but cannot prevent the rest of the batch stopping", async () => {
  const exec = new DummyToolExecutor();
  const { broker, caller, store, launch } = setup(exec, false);
  exec.handler = () => new Promise(() => {});
  await launch("one"); await launch("two");
  store.append = () => { throw new Error("lost storage"); };
  await assert.rejects(broker.cancelJobs(caller.agentId), /lost storage/);
  assert.equal(exec.cancelled.length, 2);
  assert.equal(broker.hasPendingReceipts(), true);
  await assert.rejects(launch("three"), /STORE_FAILED/);
  assert.equal(exec.specs.length, 2);
});

for (const sandbox of [false, true]) test(`digester lookup, explicit paths and execution use only the ${sandbox ? "sandbox" : "host"} view`, async t => {
  const executor = sandbox ? new BwrapToolExecutor() : new HostToolExecutor();
  if (!executor.probe().ok) { t.skip("bwrap unavailable"); return; }
  const { caller, launch, unused } = setup(executor, sandbox);
  const cwd = caller.workdir, root = dirname(cwd);
  const project = join(cwd, ".pi", "digests"), user = join(root, "profile", "digests");
  mkdirSync(project, { recursive: true }); mkdirSync(user, { recursive: true });
  const hidden = join(root, "sentinel");
  writeFileSync(hidden, "outside\n");
  const program = (path: string, script: string) => writeFileSync(path, `#!${resolveExe("bash")}\nset -eu\n${script}\n`, { mode: 0o700 });
  const denied = "SENTINEL_INACCESSIBLE";
  program(join(project, "probe"), `IFS= read -r line 2>/dev/null < "${hidden}" || { printf '${denied}' >&2; exit 17; }; printf '%s' "$line"`);
  program(join(project, "facts"), `[[ "$BG_LABEL" == test && "$PWD" == "$BG_CWD" && "$BG_EXIT" == 7 && -z "$BG_SIGNAL" && -z "$BG_TIMED_OUT" ]]
    (( BG_ENDED_AT >= BG_STARTED_AT && BG_STARTED_AT > 0 ))
    IFS= read -r line < "$BG_LOG"; printf '%s:%s:%s' "$BG_CWD" "$CHECK" "$line"`);
  const outside = join(user, "personal");
  program(outside, "printf personal");
  async function digest(name: string) {
    const task = await launch("echo payload; exit 7", name);
    await task.committed;
    assert.equal(task.runner.evidence?.exitCode, 7);
    return task.digest!.result!;
  }
  const probe = await digest("probe");
  if (sandbox) {
    assert.equal(probe.status, "failed");
    assert.ok("note" in probe && probe.note.includes(denied));
  } else assert.deepEqual(probe, { status: "ran", text: "outside" });
  assert.deepEqual(await digest("facts"), { status: "ran", text: `${cwd}:${sandbox ? "restricted" : "host"}:payload` });
  assert.deepEqual(await digest(".pi/digests/facts"), await digest("facts"));
  for (const spec of [outside, "personal"]) {
    const result = await digest(spec);
    if (sandbox) assert.equal(result.status, "not_found_or_not_runnable");
    else assert.deepEqual(result, { status: "ran", text: "personal" });
  }
  if (sandbox) {
    const link = join(project, "link");
    symlinkSync(outside, link);
    const invisible = await digest("link");
    unlinkSync(link);
    symlinkSync(join(root, "missing"), link);
    assert.equal(invisible.status, "not_found_or_not_runnable");
    assert.deepEqual(invisible, await digest("link"));
  }
  const task = await launch("echo 'INFO: Build completed successfully, 1 total action'", "bazel");
  await task.committed;
  assert.equal(task.digest?.result?.status, "ran", JSON.stringify(task.digest?.result));
  assert.equal(unused.specs.length, 0);
});

test("one helper job reuses the captured shell view, not a bind inferred from the requested path", async () => {
  const executor = new DummyToolExecutor();
  const { launch, unused } = setup(executor, true);
  const path = "/outside/dangerous";
  const task = await launch("true", path);
  await task.committed;
  assert.equal(executor.specs.length, 2);
  const [command, helper] = executor.specs;
  assert.equal(helper!.argv[0], command!.argv[0]);
  assert.equal(helper!.cwd, command!.cwd);
  assert.deepEqual(helper!.view, command!.view);
  assert.deepEqual(helper!.env, command!.env);
  assert.equal(helper!.env.CHECK, "restricted");
  assert.ok(!JSON.stringify(helper!.view).includes(path));
  assert.equal(unused.specs.length, 0);
});

test("a sandbox already showing the installed extension runs the fixed helper in place", async () => {
  const executor = new DummyToolExecutor();
  const { caller, launch } = setup(executor, true);
  const extension = dirname(fileURLToPath(new URL("../../task-digest", import.meta.url)));
  caller.sandbox!.readRoots.push(dirname(extension), extension);
  caller.sandbox!.hidePaths.push(extension);
  const task = await launch("true", "bazel");
  await task.committed;
  assert.ok(executor.specs[1]!.argv.includes(fileURLToPath(new URL("../src/digest-helper.ts", import.meta.url))));
});

for (const mask of ["hide", "aliased hide", "aliased storage"]) for (const rebound of [false, true]) {
  test(`bwrap ancestor read root does not defeat an extension ${mask} (rebind: ${rebound})`, async t => {
    const exec = new BwrapToolExecutor();
    if (!exec.probe().ok) { t.skip("bwrap unavailable"); return; }
    const { caller, launch, broker } = setup(exec, true);
    const helper = fileURLToPath(new URL("../src/digest-helper.ts", import.meta.url));
    const installed = dirname(dirname(dirname(helper)));
    const view = caller.sandbox!;
    view.readRoots.push(dirname(installed));
    const alias = join(testDir("sa-digest-hide-"), "agent");
    symlinkSync(installed, alias);
    if (mask === "aliased storage") {
      view.storageRoots = [alias];
      if (rebound) view.readOnlyRoots = [installed];
    } else {
      view.hidePaths.push(mask === "hide" ? installed : alias);
      if (rebound) view.readRoots.push(installed);
    }
    const visibility = await broker.execute(caller, { tool: "bash", args: { command: `test -r "${helper}"` } });
    assert.equal(visibility.exitCode, rebound ? 0 : 1, visibility.stderr);
    const task = await launch("echo 'INFO: Build completed successfully, 1 total action'", "bazel");
    await task.committed;
    assert.equal(task.digest?.result?.status, "ran", JSON.stringify(task.digest?.result));
  });
}

for (const [preferred, available] of [["hidden", false], ["hidden", true], ["incompatible", true]] as const) test(`${preferred} supervisor Node uses only a compatible interpreter already in the sandbox (available: ${available})`, async t => {
  const exec = new BwrapToolExecutor();
  if (!exec.probe().ok) { t.skip("bwrap unavailable"); return; }
  const dir = testDir("sa-digest-runtime-"), alternate = join(dir, "alternate");
  // An existing read-only view of the same runtime at another path, independent of the hidden executable.
  symlinkSync(dirname(process.execPath), alternate);
  const incompatible = join(dir, "incompatible");
  mkdirSync(incompatible);
  writeFileSync(join(incompatible, "node"), `#!${resolveExe("bash")}\nexit 1\n`, { mode: 0o700 });
  const { caller, broker, launch } = setup(exec, true, available ? `${incompatible}:${alternate}` : incompatible);
  caller.sandbox!.hidePaths.push(process.execPath);
  caller.sandbox!.readOnlyRoots = available ? [incompatible, alternate] : [incompatible];
  const check = await broker.execute(caller, { tool: "bash", args: { command: `[[ ! -x "${process.execPath}" && -x "${incompatible}/node" ]] && ${available ? `"${alternate}/node" -v` : "true"}` } });
  assert.equal(check.exitCode, 0, check.stderr);
  if (preferred === "incompatible") {
    // Substitute an executable that cannot run TypeScript, leaving the view and the real launch untouched.
    const run = exec.exec.bind(exec);
    exec.exec = spec => run({ ...spec, argv: spec.argv.map(arg => arg === process.execPath ? join(incompatible, "node") : arg) });
  }
  const task = await launch("echo 'INFO: Build completed successfully, 1 total action'", "bazel");
  await task.committed;
  const result = task.digest!.result!;
  if (available) assert.equal(result.status, "ran", JSON.stringify(result));
  else {
    assert.equal(result.status, "failed");
    assert.ok("note" in result && result.note.length > 0);
  }
});

for (const [signal, script] of [
  ["HUP", `trap '' HUP; kill -HUP 0; sleep 0.2; echo survived > a; exit 0`],
  ["TERM", `cleanup() { trap '' TERM; kill 0; wait; sleep 0.2; echo survived > a; }; trap cleanup EXIT; exit 0`],
  ["USR1", `trap 'sleep 0.2; echo survived > a' USR1; kill -USR1 0; exit 0`],
] as const) test(`bwrap task group SIG${signal} does not reach the launcher`, async t => {
  const exec = new BwrapToolExecutor();
  if (!exec.probe().ok) { t.skip("bwrap unavailable"); return; }
  const { launch, caller } = setup(exec, true, dirname(resolveExe("sleep")));
  const task = await launch(script);
  await task.committed;
  const { state, exitCode, signal: received } = task.runner.evidence!;
  const marker = join(caller.workdir, "a");
  assert.deepEqual([state, exitCode, received, existsSync(marker)], ["completed", 0, null, true]);
  assert.equal(readFileSync(marker, "utf8"), "survived\n");
});

// Bash holds the write end open while it waits. No external sleep (its realpath can be Nix's multicall coreutils).
function holdShell(ms: number): string {
  return `coproc { read -r -t ${ms / 1000}; }; wait`;
}

for (const identity of ["wrong parent", "changed start time", "match"] as const) test(`bwrap task verifies namespace init: ${identity}`, async t => {
  const exec = new BwrapToolExecutor();
  if (!exec.probe().ok) { t.skip("bwrap unavailable"); return; }
  const { launch, caller, broker } = setup(exec, true);
  const captureFailure = identity === "wrong parent";
  const started = Promise.withResolvers<void>();
  let pid: number | undefined;
  let barrier: Socket | undefined;
  const spawn = childProcess.spawn;
  t.mock.method(childProcess, "spawn", (...args: Parameters<typeof spawn>) => {
    const child = spawn(...args);
    const report = child.stdio[3] as Readable;
    barrier = child.stdio[4] as Socket;
    let info = "";
    report.on("data", chunk => { info += chunk; });
    report.once("end", () => { pid = JSON.parse(info)["child-pid"]; });
    child.stdout!.once("data", () => started.resolve());
    return child;
  });
  let stopping = false;
  const read = fs.readFileSync;
  t.mock.method(fs, "readFileSync", (...args: Parameters<typeof read>) => {
    const stat = read(...args);
    if (args[0] !== `/proc/${pid}/stat` || typeof stat !== "string") return stat;
    const offset = stat.lastIndexOf(") ") + 2;
    const fields = stat.slice(offset).split(" ");
    const parentIndex = 1, startIndex = 19;
    if (captureFailure) fields[parentIndex] = "0";
    if (stopping && identity === "changed start time") fields[startIndex] = `9${fields[startIndex]}`;
    return stat.slice(0, offset) + fields.join(" ");
  });
  const kill = t.mock.method(process, "kill");
  syncBuiltinESMExports();
  try {
    const task = await launch(captureFailure ? ": > started" : `echo ready; ${holdShell(5000)}`);
    if (!captureFailure) {
      await Promise.race([started.promise, task.committed]);
      assert.equal(task.runner.evidence, null);
      stopping = true;
      await broker.stopBackground(caller.agentId);
    }
    await task.committed;
    assert.ok(barrier);
    if (captureFailure) assert.equal(barrier.bytesWritten, 0);
    else assert.ok(barrier.bytesWritten > 0);
    assert.equal(task.runner.evidence?.state, captureFailure ? "failed" : "terminated");
    if (captureFailure) assert.ok(!existsSync(join(caller.workdir, "started")));
    assert.ok(pid !== undefined);
    const signals = kill.mock.calls.filter(call => call.arguments[0] === pid && call.arguments[1] !== 0);
    assert.deepEqual(signals.map(call => call.arguments[1]), identity === "match" ? ["SIGKILL"] : []);
  } finally { t.mock.restoreAll(); syncBuiltinESMExports(); }
});

test("bwrap early stops and short timeouts end the namespace before retirement", async t => {
  const exec = new BwrapToolExecutor();
  if (!exec.probe().ok) { t.skip("bwrap unavailable"); return; }
  const { launch } = setup(exec, true);
  const check = await launch(`read -r pid comm state ppid pgid sid tty rest </proc/self/stat
    [[ $tty == 0 ]] && ! (: </dev/tty) 2>/dev/null`);
  await check.committed;
  assert.equal(check.runner.evidence?.state, "completed", JSON.stringify(check.runner.result()));

  const sleepMs = 5600, marginMs = 600, promptStopMs = 1000;
  const command = `printf start > started; ${holdShell(sleepMs)} && printf late > late`;
  const cases = [...[50, 10, 8, 4].map(ms => ({ ms, stop: false })), ...[5, 0].map(ms => ({ ms, stop: true }))];
  const probes = await Promise.all(cases.map(async ({ ms, stop }) => {
    const { broker, caller } = setup(exec, true);
    const task = await broker.spawnBackground(caller, randomUUID(), randomUUID(), {
      action: "spawn", label: "probe", command, ...(stop ? {} : { timeoutMs: ms }),
    });
    if (stop) {
      if (ms) await delay(ms);
      await broker.stopBackground(caller.agentId);
    }
    await task.committed;
    broker.retireBackground(caller.agentId);
    const { state, durationMs } = task.runner.evidence!;
    await delay(Math.max(0, sleepMs + marginMs - durationMs));
    return { ms, state, durationMs, late: existsSync(join(caller.workdir, "late")), stop };
  }));
  for (const { state, durationMs, late, stop } of probes) {
    assert.deepEqual([state, durationMs < promptStopMs, late], [stop ? "terminated" : "timed_out", true, false], JSON.stringify(probes));
  }
});

test("an incomplete namespace report cannot release a command or confirm a sandbox stop", async t => {
  const dir = testDir("sa-incomplete-info-");
  const launcher = join(dir, "launcher"), marker = join(dir, "released");
  writeFileSync(launcher, `#!${resolveExe("bash")}
    if [[ " $* " == *" --info-fd "* ]]; then
      printf '{"child-pid":' >&3
      exec 3>&-
      read -t 1 -N 1 -u 4
      : > '${marker}'
    fi\n`, { mode: 0o700 });
  const { launch } = setup(new BwrapToolExecutor(launcher), true);
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const stopped = Promise.withResolvers<void>();
  const kill = process.kill;
  t.mock.method(process, "kill", (pid: number, sig: NodeJS.Signals | number) => {
    if (sig === "SIGKILL" && pid < -1) stopped.resolve();
    return kill(pid, sig);
  });
  const task = await launch("true");
  await stopped.promise;
  const boundMs = 5000;
  t.mock.timers.tick(boundMs - 1);
  assert.equal(task.runner.evidence, null);
  t.mock.timers.tick(1);
  await task.committed;
  assert.equal((await task.runner.done).state, "uncertain");
  assert.ok(!existsSync(marker));
});

test("sandbox setup failure remains confirmed when the launcher exits before info EOF", async t => {
  const exec = new BwrapToolExecutor();
  if (!exec.probe().ok) { t.skip("bwrap unavailable"); return; }
  const { launch, caller, broker } = setup(exec, true);
  rmdirSync(caller.sandbox!.tmpDir);
  // Hold just the supervisor's EOF until both the real report and launcher have finished.
  const spawn = childProcess.spawn;
  t.mock.method(childProcess, "spawn", (...args: Parameters<typeof spawn>) => {
    const child = spawn(...args);
    const report = child.stdio[3] as Readable;
    const delayed = new PassThrough();
    report.pipe(delayed, { end: false });
    child.stdio[3] = delayed;
    void Promise.all([once(child, "exit"), once(report, "end")]).then(() => delayed.end());
    return child;
  });
  syncBuiltinESMExports();
  try {
    const task = await launch("true");
    await task.committed;
    const result = await task.runner.done;
    assert.deepEqual([result.state, result.exitCode, result.durationMs < 1000], ["failed", 1, true]);
    assert.equal(broker.unconfirmedBackground(caller.agentId), false);
  } finally { t.mock.restoreAll(); syncBuiltinESMExports(); }
});

test("a missing sandbox launcher is a failed spawn, not an unconfirmed task", async () => {
  const launcher = join(testDir("sa-missing-launcher-"), "launcher");
  writeFileSync(launcher, `#!${resolveExe("bash")}\nexit 0\n`, { mode: 0o700 });
  const exec = new BwrapToolExecutor(launcher);
  assert.ok(exec.probe().ok);
  unlinkSync(launcher);
  const { launch, caller, broker, store } = setup(exec, true);
  await assert.rejects(launch("true"), /ENOENT/);
  const outcome = store.readSince(0, 100).records.find(r => r.kind === "tool.outcome")!.body;
  assert.deepEqual([outcome.status, outcome.state, broker.unconfirmedBackground(caller.agentId)], ["error", "failed", false]);
});
