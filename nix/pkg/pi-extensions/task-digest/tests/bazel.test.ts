import assert from "node:assert/strict";
import { mkdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { test, type TestContext } from "node:test";
import { fixture, workspace } from "./scripts.ts";

function setup(t: TestContext) {
  const task = workspace(t, "bazel");
  const logs = join(task.root, "testlogs");
  function log(name: string) {
    return fixture(`bazel/${name}.log`).replaceAll("@TESTLOGS@", logs);
  }
  function digest(text: string) {
    writeFileSync(task.log, text);
    return task.run(0).stdout;
  }
  return { ...task, path: task.log, logs, log, digest };
}

test("Bazel reports failed rows once, excludes passes and resolves test.xml next to each log", t => {
  const { logs, log, digest } = setup(t);
  const go = join(logs, "app/store/store_test");
  const py = join(logs, "app/pipeline/baseline_mypy_lint");
  mkdirSync(go, { recursive: true });
  mkdirSync(py, { recursive: true });
  writeFileSync(join(go, "test.xml"), fixture("junit/go-failure.xml"));
  writeFileSync(join(py, "test.xml"), fixture("junit/pytest-failure.xml"));
  const output = digest(log("test-failed"));
  assert.match(output, /Build completed, 2 tests FAILED/);
  assert.match(output, /9 processes: 1530 action cache hit/);
  assert.match(output, /Executed 3 out of 3 tests: 1 test passes and 2 fail remotely/);
  assert.match(output, /baseline_mypy_lint\s+FAILED in 0.5s/);
  assert.match(output, /store_test\s+FAILED in 72.6s/);
  for (const dir of [go, py]) assert(output.includes(join(dir, "test.log")));
  assert.equal(output.match(/test\.log/g)?.length, 2);
  assert.match(output, /merge_test.go:481/);
  assert.match(output, /AssertionError: assert 1 == 0/);
  assert.doesNotMatch(output, /baseline_test|PASSED|Test output for|Remote server/);
});

test("Bazel retains FAIL paths when a summary path is absent, and isolated malformed XML diagnostics", t => {
  const { logs, log, digest } = setup(t);
  const dir = join(logs, "app/store/store_test");
  mkdirSync(dir, { recursive: true });
  writeFileSync(join(dir, "test.xml"), "<testsuite>");
  const output = digest(log("test-failed").replace(/^  .*\/test.log$/gm, ""));
  assert(output.includes(join(dir, "test.log")));
  assert(output.includes(join(dir, "test.xml")));
  assert.match(output, /2 tests FAILED/);
});

test("Bazel recognizes unprefixed timeouts and excludes all cached and ordinary passed rows", t => {
  const { log, digest } = setup(t);
  const timeout = digest(log("test-timeout"));
  assert.match(timeout, /test_differential\s+TIMEOUT in 600.0s/);
  assert.match(timeout, /test_differential\/test.log/);
  assert.match(timeout, /Executed 1 out of 1 test:/);
  const passed = digest(log("test-passed-cached"));
  assert.match(passed, /Build completed successfully/);
  assert.match(passed, /Executed 2 out of 8 tests: 8 tests pass/);
  assert.doesNotMatch(passed, /bulk_execution|PASSED/);
});

test("Bazel keeps multiline build and analysis errors, including the actual diagnostics", t => {
  const { log, digest } = setup(t);
  const build = digest(log("build-failed"));
  assert.match(build, /Build did NOT complete successfully/);
  assert.match(build, /25 processes:/);
  assert.match(build, /BUILD.bazel:14:8/);
  assert.match(build, /Run goimports on file/);
  assert.match(build, /Suggested Fix/);
  const analysis = digest(log("analysis-failed"));
  assert.match(analysis, /1 process: 1 internal/);
  assert.match(analysis, /Visibility error:\ntarget .* is not visible from/);
  assert.match(analysis, /failed; build aborted/);
});

test("Bazel test errors after a failed analysis keep that invocation's outcome, processes and diagnostics", t => {
  const { log, digest } = setup(t);
  for (const trailer of ["Couldn't start the build. Unable to run tests", "No test targets were found, yet testing was requested", "Build event upload failed"]) {
    const output = digest(log("analysis-failed") + `ERROR: ${trailer}\n`);
    assert.match(output, /^ERROR: Build did NOT complete successfully/);
    assert.match(output, /1 process: 1 internal/);
    assert.match(output, /Visibility error:\ntarget .* is not visible from/);
  }
});

test("an error followed by a second build summary belongs to the new invocation even without its ID", t => {
  const { log, digest } = setup(t);
  const analysis = log("analysis-failed").split("\n").slice(1).join("\n");
  const output = digest(log("test-passed-cached") + analysis);
  assert.match(output, /Build completed successfully/);
  assert.match(output, /Visibility error:/);
  assert.doesNotMatch(output, /Executed 2 out of 8/);
  const afterRun = digest(log("build-failed") + analysis);
  assert.match(afterRun, /failed; build aborted/);
  assert.doesNotMatch(afterRun, /Not running target/);
});

test("a new Bazel invocation ID discards diagnostics from an interrupted run", t => {
  const { log, digest } = setup(t);
  const interrupted = log("test-failed").split("\n").slice(0, 28).join("\n");
  const output = digest(interrupted + "\n" + log("test-passed-cached"));
  assert.match(output, /Build completed successfully/);
  assert.doesNotMatch(output, /baseline_mypy|store_test/);
});

test("a unittest separator inside Bazel test output does not expose nested ERROR lines", t => {
  const { log, digest } = setup(t);
  const frame = ["==================== Test output for //app:example:", "=".repeat(70), "ERROR: nested", "=".repeat(80)];
  const output = digest(log("analysis-failed").replace("\n", `\n${frame.join("\n")}\n`));
  assert.doesNotMatch(output, /nested/);
  assert.match(output, /failed; build aborted/);
});

test("Bazel no-target error supersedes build success without starting another invocation", t => {
  const { log, digest } = setup(t);
  const output = digest(log("no-tests"));
  assert.match(output, /No test targets were found/);
  assert.match(output, /1 process:/);
  assert.doesNotMatch(output, /completed successfully/);
});

test("Bazel samples a large log, retaining earlier outcomes but details only for the last invocation", t => {
  const { log, largeLog, run, digest } = setup(t);
  const start = log("build-failed") + log("test-failed");
  const end = log("test-timeout");
  const complete = digest(start + end);
  largeLog(start, end);
  const { stdout } = run(0);
  assert(stdout.length > complete.length);
  assert.match(stdout, /Build did NOT complete/);
  assert.match(stdout, /2 tests FAILED/);
  assert.doesNotMatch(stdout, /goimports|baseline_mypy|25 processes|9 processes/);
  assert.match(stdout, /TIMEOUT in 600.0s/);
  assert.match(stdout, /3 processes:/);
});

test("Bazel recovers a summary after sampling drops the closing test output rule", t => {
  const { log, largeLog, run } = setup(t);
  largeLog("==================== Test output for //app:long:\nnoise", log("test-timeout"));
  assert.match(run(0).stdout, /TIMEOUT in 600.0s/);
});

test("Bazel bounds earlier outcomes and the final invocation's output", t => {
  const { log, digest } = setup(t);
  const output = digest(log("no-tests").repeat(11) + log("test-timeout") + "//app:target FAILED in 1.0s\n".repeat(500));
  assert.match(output, /^3\b/m);
  assert.equal(output.match(/No test targets were found/g)?.length, 8);
  assert.match(output, /TIMEOUT in 600.0s/);
  assert.equal(output.match(/\/\/app:target FAILED/g)?.length, 255);
});

test("Bazel rejects unrelated failures", t => {
  const task = setup(t);
  writeFileSync(task.path, "ERROR: test failed\n//example:target FAILED in 1.0s\n");
  task.run(1);
});

test("Bazel frames end at an attached rule or the next Bazel line without losing that line", t => {
  const { digest } = setup(t);
  for (const prefix of ["", "(12:34:56) "]) {
    const failure = "FAIL: //app:lost (Exit 1) (see /missing/test.log)";
    for (const boundary of ["x".repeat(5000) + "=".repeat(80), failure, "INFO: From Testing //app:t:", "INFO: Found 1 target", "INFO: Elapsed time: 1s"]) {
      const output = digest(["===== Test output for //app:t:", "ERROR: nested", prefix + boundary,
        "ERROR: surfaced", "ERROR: Build did NOT complete successfully"].join("\n"));
      assert.match(output, /surfaced/);
      assert.doesNotMatch(output, /nested/);
      if (boundary === failure) assert.match(output, /\/missing\/test.log/);
    }
  }
});

test("Bazel counts excess Java frames without losing the underlying cause", t => {
  const { log, digest } = setup(t);
  const output = digest(log("java-failed"));
  assert.equal(output.match(/^\tat /gm)?.length, 2);
  assert.match(output, /GrpcRemoteExecutor\.java:180/);
  assert.match(output, /38 .*frames/);
  assert.match(output, /Caused by: .*INVALID_ARGUMENT/);
  assert.match(output, /operator_test_mypy_lint +FAILED TO BUILD/);
  const cut = digest(log("java-failed").replace("GrpcRemoteExecutor", "x".repeat(4000)));
  assert.match(cut, /38 .*frames/);
  assert.match(cut, /block.*cut/);
});

test("Bazel distinguishes cut error blocks from sampling and earlier omissions, ignoring preamble errors", t => {
  const { log, digest, largeLog, run } = setup(t);
  const passed = log("test-passed-cached");
  assert.equal(digest("ERROR: preamble\n" + passed), digest(passed));
  for (const separator of ["", "\n"]) {
    const output = digest("ERROR: bad" + separator + "x".repeat(5000) + "\nERROR: Build did NOT complete successfully");
    assert.match(output, /block.*cut/);
    assert.doesNotMatch(output, /sampled/);
  }
  largeLog(passed.repeat(10), log("test-failed"));
  const result = run(0).stdout;
  assert.match(result, /2 earlier invocations omitted/);
  assert.match(result, /log sampled/);
});
