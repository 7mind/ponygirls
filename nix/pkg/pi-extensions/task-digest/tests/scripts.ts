import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { mkdirSync, mkdtempSync, readFileSync, rmSync, truncateSync, appendFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import type { TestContext } from "node:test";
import { DIGEST_TIMEOUT_MS } from "../index.ts";

export function fixture(path: string) {
  return readFileSync(join(import.meta.dirname, "fixtures", path), "utf8");
}

export function workspace(t: TestContext, name: string) {
  const root = mkdtempSync(join(tmpdir(), "digest-"));
  t.after(() => rmSync(root, { recursive: true }));
  const cwd = join(root, "checkout");
  mkdirSync(cwd);
  const log = join(root, "output");
  writeFileSync(log, "");
  function largeLog(start: string, end: string) {
    writeFileSync(log, start + "\n");
    truncateSync(log, 200 * 1024 * 1024);
    appendFileSync(log, "\n" + end);
  }
  function run(expected: number) {
    const script = join(import.meta.dirname, "../shipped", name);
    const result = spawnSync(process.execPath, [script], {
      cwd, env: { BG_LOG: log, BG_CWD: cwd, BG_STARTED_AT: "10000" }, timeout: DIGEST_TIMEOUT_MS, encoding: "utf8",
    });
    assert.ifError(result.error);
    assert.equal(result.status, expected, result.stderr);
    assert(Buffer.byteLength(result.stdout) <= 12288);
    return result;
  }
  return { root, cwd, log, largeLog, run };
}
