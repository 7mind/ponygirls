import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { mkdirSync, symlinkSync, utimesSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { test } from "node:test";
import { DIGEST_TIMEOUT_MS } from "../index.ts";
import { fixture, workspace } from "./scripts.ts";

test("JUnit combines old logged files with changed reports once, skips stale, linked and dependency trees", t => {
  const { root, cwd, log, run, largeLog } = workspace(t, "junit");
  const go = fixture("junit/go-failure.xml");
  const outside = join(root, "old report.xml");
  const old = join(cwd, "old.xml");
  writeFileSync(outside, go);
  writeFileSync(old, go);
  for (const path of [old, outside]) utimesSync(path, 1, 1);
  for (const directory of [join(cwd, "node_modules"), join(cwd, ".git"), join(root, "other")]) {
    mkdirSync(directory);
    writeFileSync(join(directory, "ignored.xml"), go);
  }
  symlinkSync(join(root, "other"), join(cwd, "link"));
  mkdirSync(join(cwd, "tests"));
  writeFileSync(join(cwd, "tests/report.xml"), fixture("junit/pytest-failure.xml"));
  const start = `--junitxml="${outside}"`;
  const end = "report: tests/report.xml\n";
  writeFileSync(log, `${start}\n${end}`);
  const complete = run(0).stdout;
  largeLog(start, end);
  const { stdout } = run(0);
  assert.match(stdout, /5 tests, 2 failures, 0 errors, 1 skipped, 74\.349s/);
  assert.match(stdout, /example.com\/app\/store.TestMergeKeepsEmbeddings \/ TestMergeKeepsEmbeddings/);
  assert.match(stdout, /merge_test.go:481.*\n.*Error Trace:/);
  assert.match(stdout, /pytest \/ test_command_notifier/);
  assert.match(stdout, /AssertionError: assert 1 == 0\n.*<function.*'--context'/);
  assert(stdout.length > complete.length);
});

test("Node test reporter's direct testcase children contribute failures", t => {
  const { cwd, run } = workspace(t, "junit");
  writeFileSync(join(cwd, "tiny.cjs"), `require('node:test').test('broken', () => { throw Error('node failure'); });`);
  const result = spawnSync(process.execPath, ["--test", "--test-reporter=junit", "tiny.cjs"], {
    cwd, env: {}, encoding: "utf8", timeout: DIGEST_TIMEOUT_MS,
  });
  assert.ifError(result.error);
  assert.equal(result.status, 1, result.stderr);
  writeFileSync(join(cwd, "node.xml"), result.stdout);
  const { stdout } = run(0);
  assert.match(stdout, /1 tests, 1 failures/);
  assert.match(stdout, /broken\nnode failure/);
});

test("nested totals are not double counted; CDATA is literal and malformed files do not contaminate results", t => {
  const { cwd, run } = workspace(t, "junit");
  writeFileSync(join(cwd, "broken.xml"), '<testsuite><testcase><failure/></testsuite>');
  writeFileSync(join(cwd, "bad-entity.xml"), '<testsuite name="&bad;"/>');
  writeFileSync(join(cwd, "nested.xml"), "<testsuites tests='1' errors='1'><testsuite name='outer' tests='1'>" +
    "<testsuite name='inner'><testcase name='a&gt;b' time='0.5'><error><![CDATA[<broken> &amp;]]></error>" +
    "<system-out><![CDATA[<failure/>]]></system-out></testcase></testsuite></testsuite></testsuites>");
  const { stdout } = run(0);
  assert.match(stdout, /1 tests, 0 failures, 1 errors, 0 skipped, 0\.500s/);
  assert.match(stdout, /inner \/ a>b\n<broken> &amp;/);
  assert.match(stdout, /broken.xml/);
  assert.match(stdout, /bad-entity.xml/);
  assert.doesNotMatch(stdout, /<failure\/>/);
});

test("embedded XML in system-out is not counted as test evidence", t => {
  const { cwd, run } = workspace(t, "junit");
  writeFileSync(join(cwd, "suite.xml"), "<testsuite><testcase/><system-out><failure>noise</failure></system-out></testsuite>");
  const { stdout } = run(0);
  assert.match(stdout, /1 tests, 0 failures/);
  assert.doesNotMatch(stdout, /noise/);
});

test("without results JUnit requests fallback, including unreadable-only and unrelated XML", t => {
  const { cwd, run } = workspace(t, "junit");
  run(1);
  writeFileSync(join(cwd, "pom.xml"), "<project/>");
  writeFileSync(join(cwd, "broken.xml"), "<testsuite>");
  assert.match(run(1).stderr, /broken.xml/);
});

test("wide JUnit scan stops at its report budget and accounts for unprinted cases and message lines", t => {
  const { cwd, run } = workspace(t, "junit");
  for (let i = 0; i < 300; i++) {
    writeFileSync(join(cwd, `${i}.xml`), `<testsuite name='suite'><testcase name='t${i}'><failure>1\n2\n3\n4\n5\n6\n7-hidden</failure></testcase></testsuite>`);
  }
  const { stdout } = run(0);
  assert.equal(stdout.match(/suite \/ t/g)?.length, 20);
  assert.match(stdout, /^236\b/m);
  assert.match(stdout, /256 tests, 256 failures/);
  assert.doesNotMatch(stdout, /7-hidden/);
});
