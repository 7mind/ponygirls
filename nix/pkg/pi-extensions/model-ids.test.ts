import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { execFile } from "node:child_process";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test, type TestContext } from "node:test";
import { promisify } from "node:util";
import { MemoryIdStore, profileIds, sessionIds, UnknownModelId, type ModelIds } from "./model-ids.ts";

function contract(name: string, open: (t: TestContext) => (owner: string) => ModelIds) {
  test(`${name}: addresses are stable, sequential across kinds and scoped to their owner`, async t => {
    const scope = open(t);
    const raw = randomUUID();
    const ids = scope("parent");
    const agent = ids.short("agent", raw);
    assert.match(agent, /^[1-9]\d*$/);
    assert.equal(ids.short("agent", raw), agent);
    const task = ids.short("background", raw);
    const fork = scope("fork");
    const other = fork.short("agent", raw);
    assert.equal(Number(task), Number(agent) + 1);
    assert.equal(Number(other), Number(task) + 1);
    await Promise.resolve();
    const resumed = scope("parent");
    assert.equal(resumed.short("agent", raw), agent);
    assert.equal(resumed.resolve("agent", agent), raw);
    assert.equal(resumed.resolve("agent", raw), raw);
    assert.equal(resumed.resolve("background", task), raw);
    for (const bad of [task, other, `0${agent}`, "9".repeat(60)]) {
      assert.throws(() => resumed.resolve("agent", bad), UnknownModelId);
    }
    assert.throws(() => fork.resolve("agent", agent), UnknownModelId);
  });
}

contract("memory", () => {
  const store = new MemoryIdStore();
  return owner => store.scope(owner);
});

function profile(t: TestContext): string {
  const dir = mkdtempSync(join(tmpdir(), "pi-model-ids-"));
  t.after(() => rmSync(dir, { recursive: true }));
  return dir;
}

contract("SQLite", t => {
  const dir = profile(t);
  return owner => profileIds(dir, owner);
});

test("session handles cannot shadow custom numeric session IDs", t => {
  const dir = profile(t);
  const native = randomUUID();
  const sessions = sessionIds(dir);
  const id = sessions.short(native);
  assert.match(id, /^#\d+$/);
  assert.equal(sessionIds(dir).resolve(id), native);
  for (const custom of [id.slice(1), id, "#historical", "another"]) {
    assert.notEqual(sessions.short(custom), id);
    assert.equal(sessions.resolve(sessions.short(custom)), custom);
  }
  assert.equal(sessions.resolve(native), native);
});

test("concurrent processes agree on shared references and never alias unrelated runs", async t => {
  const dir = profile(t);
  const worker = `import { profileIds } from ${JSON.stringify(import.meta.resolve("./model-ids.ts"))};
    const ids = profileIds(process.argv[1], "root");
    console.log(ids.short("agent", "shared"), ids.short("run", process.argv[2]));`;
  const runs = [randomUUID(), randomUUID(), randomUUID()];
  const results = await Promise.all(runs.map(async run => {
    const { stdout } = await promisify(execFile)(process.execPath, ["--input-type=module", "-e", worker, dir, run]);
    return stdout.trim().split(" ");
  }));
  const ids = profileIds(dir, "root");
  for (const [i, [agent, run]] of results.entries()) {
    assert.equal(agent, ids.short("agent", "shared"));
    assert.equal(ids.resolve("run", run!), runs[i]);
  }
});
