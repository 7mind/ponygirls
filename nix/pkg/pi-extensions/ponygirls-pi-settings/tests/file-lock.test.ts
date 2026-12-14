import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { withFileLock } from "../src/file-lock.ts";

// A process exits inside the update, bypassing normal cleanup. A second writer
// must wait for its replacement, then be able to read and update that file.
test("a waiting update sees the prior rename and the lock does not outlive its owner", async t => {
  const root = mkdtempSync(join(tmpdir(), "pi-file-lock-"));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const path = join(root, "shared.json");
  const holder = spawn(process.execPath, ["--input-type=module", "-e", `
    import { withFileLock, writeJsonPreferences } from ${JSON.stringify(new URL('../src/index.ts', import.meta.url).href)};
    const path = process.argv[1];
    withFileLock(path, () => {
      writeJsonPreferences(path, ['first']);
      process.stdout.write('holding');
      Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, 200);
      writeJsonPreferences(path, ['second']);
      process.exit(0);
    });
  `, path], { stdio: ["ignore", "pipe", "inherit"] });
  const exited = once(holder, "exit");
  try {
    await Promise.race([once(holder.stdout, "data"), exited.then(() => { throw new Error("lock holder exited before readiness"); })]);
    withFileLock(path, () => {
      const previous = JSON.parse(readFileSync(path, "utf8"));
      writeFileSync(path, JSON.stringify([...previous, "third"]));
    });
  } finally { assert.equal((await exited)[0], 0); }
  assert.deepEqual(JSON.parse(readFileSync(path, "utf8")), ["second", "third"]);
});

test("a failed update is not replayed and releases the file for the next update", t => {
  const root = mkdtempSync(join(tmpdir(), "pi-file-lock-"));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const path = join(root, "shared.json");
  const failure = new Error("update refused");
  let calls = 0;
  assert.throws(() => withFileLock(path, () => { calls++; throw failure; }), error => error === failure);
  withFileLock(path, () => writeFileSync(path, String(calls)));
  assert.equal(readFileSync(path, "utf8"), "1");
});
