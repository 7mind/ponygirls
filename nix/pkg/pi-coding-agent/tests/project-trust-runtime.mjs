import assert from "node:assert/strict";
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { pathToFileURL } from "node:url";

const { ProjectTrustStore } = await import(pathToFileURL(join(process.argv[2], "dist/index.js")));
const root = mkdtempSync(join(tmpdir(), "pi-trust-ro-"));
const agent = join(root, "agent"), cwd = join(root, "parent", "project"), alias = join(root, "alias");
const file = join(agent, "trust.json"), lock = `${file}.lock`;
try {
  mkdirSync(cwd, { recursive: true });
  symlinkSync(cwd, alias);
  const store = new ProjectTrustStore(agent);
  assert.equal(store.getReadOnly(alias), null);
  assert.equal(existsSync(agent), false);
  store.set(join(cwd, ".."), true);
  assert.equal(store.getReadOnly(alias), store.get(alias));
  assert.equal(store.getReadOnly(alias), true);
  store.set(alias, false);
  assert.equal(store.getReadOnly(cwd), store.get(cwd));
  assert.equal(store.getReadOnly(cwd), false);
  const contents = readFileSync(file, "utf8");
  mkdirSync(lock);
  assert.throws(() => store.getReadOnly(cwd), /Trust store is locked/);
  assert.equal(existsSync(lock), true);
  rmSync(lock, { recursive: true });
  chmodSync(agent, 0o500);
  assert.equal(store.getReadOnly(cwd), false);
  assert.equal(readFileSync(file, "utf8"), contents);
  assert.equal(existsSync(lock), false);
  chmodSync(agent, 0o700);
  for (const [invalid, error] of [['{"unfinished":true', /Failed to read trust store/], ['{"invalid":"true"}', /Invalid trust store/]]) {
    writeFileSync(file, invalid);
    assert.throws(() => store.getReadOnly(cwd), error);
    assert.equal(existsSync(lock), false);
  }
} finally {
  if (existsSync(agent)) chmodSync(agent, 0o700);
  rmSync(root, { recursive: true, force: true });
}
