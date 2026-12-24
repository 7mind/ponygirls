import assert from "node:assert/strict";
import { chmodSync, existsSync, mkdirSync, mkdtempSync, realpathSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { ProjectTrustStore } from "@earendil-works/pi-coding-agent";
import { autoJoinRoom, projectRoot } from "../src/auto-join.ts";
import { modelWakeAllowed, resolveRoomPreferences, type ModelWakeLimit } from "../src/preference-values.ts";
import { filePreferences } from "../src/preferences.ts";
import { WAKE_MODES } from "../src/policy.ts";

test("resolve policy per field instead of replacing all preferences at the first configured scope", () => {
  const global = { wake: "all", accept: "own" } as const;
  assert.deepEqual(resolveRoomPreferences(global, { wake: "off" }, {}), { wake: "off", accept: "own" });
  assert.deepEqual(resolveRoomPreferences(global, { wake: "off" }, { accept: "room" }), { wake: "off", accept: "room" });
  assert.deepEqual(resolveRoomPreferences(global, {}, { wake: "dm" }), { wake: "dm", accept: "own" });
});

test("the model can reduce its mode and restore it no higher than its explicit limit", () => {
  const permitted = (limit: ModelWakeLimit | undefined) => WAKE_MODES.filter((mode) => modelWakeAllowed(limit, mode));
  assert.deepEqual(permitted(undefined), []);
  assert.deepEqual(permitted("disabled"), []);
  assert.deepEqual(permitted("dm"), WAKE_MODES.filter((mode) => mode !== "all"));
  assert.deepEqual(permitted("all"), WAKE_MODES);
});

test("explicitly trusted project preferences are distinct local overrides, not global defaults or files supplied by the checkout", () => {
  const dir = mkdtempSync(join(tmpdir(), "blabber-scopes-"));
  try {
    const project = join(dir, "project"), agent = join(dir, "agent");
    mkdirSync(join(project, ".pi"), { recursive: true });
    mkdirSync(agent);
    const store = filePreferences(agent);
    writeFileSync(join(project, ".pi", "blabber-project-preferences.json"), '{"version":1,"autoJoin":true,"wake":"all"}');
    assert.throws(() => store.read("project", project), /Use \/trust/);
    const trust = new ProjectTrustStore(agent);
    trust.set(project, true);
    assert.deepEqual(store.read("project", project), {}, "even trusted checkout files cannot create a preference");
    const target = store.path("project", project);
    store.update("global", project, store.path("global", project), () => ({ wake: "off", accept: "own" }));
    store.update("project", project, target, () => ({ wake: "all", autoJoin: true }));
    assert.deepEqual(store.read("global", project), { wake: "off", accept: "own" });
    assert.deepEqual(store.read("project", project), { wake: "all", autoJoin: true });
    store.update("project", project, target, ({ wake: _inherited, ...rest }) => rest);
    assert.deepEqual(resolveRoomPreferences(store.read("global", project), store.read("project", project), {}), { wake: "off", accept: "own" });
    trust.set(project, false);
    assert.throws(() => store.read("project", project), /Use \/trust/);
    assert.throws(() => store.update("project", project, target, () => ({ autoJoin: true })), /Use \/trust/);
  } finally { rmSync(dir, { recursive: true, force: true }); }
});

test("a Git worktree uses the root preference file and invalid owner-project names are not truncated into another room", () => {
  const dir = mkdtempSync(join(tmpdir(), "blabber-worktree-"));
  try {
    const root = join(dir, "Flakes");
    const child = join(root, "nested");
    mkdirSync(child, { recursive: true });
    writeFileSync(join(root, ".git"), "gitdir: synthetic-worktree-metadata\n");
    assert.equal(projectRoot(child), realpathSync(root));
    const agent = join(dir, "agent");
    mkdirSync(agent);
    const trust = new ProjectTrustStore(agent);
    trust.set(root, true);
    const store = filePreferences(agent);
    store.update("project", root, store.path("project", root), () => ({ autoJoin: true }));
    assert.deepEqual(store.read("project", child), { autoJoin: true });
    assert.equal(autoJoinRoom("pavel", projectRoot(child)), "pavel-flakes");
    assert.equal(autoJoinRoom("pavel/human", root), null);
    assert.equal(autoJoinRoom("pavel", join(dir, "project with spaces")), null);
    assert.equal(autoJoinRoom("pavel", join(dir, "q".repeat(60))), null);
    trust.set(child, false);
    assert.throws(() => store.read("project", child), /Use \/trust/);
  } finally { rmSync(dir, { recursive: true, force: true }); }
});

test("the file store refuses to commit a draft when the canonical project root changes during the update", () => {
  const dir = mkdtempSync(join(tmpdir(), "blabber-target-"));
  try {
    const root = join(dir, "project"), cwd = join(root, "nested"), agent = join(dir, "agent");
    mkdirSync(join(root, ".git"), { recursive: true });
    mkdirSync(cwd);
    mkdirSync(agent);
    new ProjectTrustStore(agent).set(root, true);
    const store = filePreferences(agent);
    const target = store.path("project", cwd);
    assert.throws(() => store.update("project", cwd, target, () => {
      mkdirSync(join(cwd, ".git"));
      return { autoJoin: true };
    }), /target changed/);
    assert.notEqual(store.path("project", cwd), target);
    assert.equal(existsSync(target), false);
    assert.deepEqual(store.read("project", cwd), {});
  } finally { rmSync(dir, { recursive: true, force: true }); }
});

test("saved trust counts in an agent directory that the owner's group may write, and not in one that others may add files to", () => {
  const dir = mkdtempSync(join(tmpdir(), "blabber-agent-mode-"));
  try {
    const project = join(dir, "project");
    mkdirSync(project);
    const trusted = (name: string, mode: number): boolean => {
      const agent = join(dir, name);
      mkdirSync(agent);
      new ProjectTrustStore(agent).set(project, true);
      // Set after creation: mkdir's own mode is cut by the umask of whoever runs the suite.
      chmodSync(agent, mode);
      return filePreferences(agent).projectTrusted(project);
    };
    assert.equal(trusted("private", 0o700), true);
    assert.equal(trusted("group", 0o775), true, "a umask of 002 gives every new directory this mode");
    assert.equal(trusted("everyone", 0o777), false);
    assert.equal(trusted("sticky", 0o1775), false, "its group can add a file of its own beside files it cannot replace");
    assert.equal(trusted("sticky-private", 0o1755), true);
  } finally { rmSync(dir, { recursive: true, force: true }); }
});

test("file layers cannot grant model authority, follow a preference link, or trust an agent directory owned by the checkout", () => {
  const dir = mkdtempSync(join(tmpdir(), "blabber-boundary-"));
  try {
    const global = join(dir, "agent"), project = join(dir, "project");
    mkdirSync(global);
    mkdirSync(project);
    const store = filePreferences(global);
    const path = store.path("global", project);
    // The mode the store itself writes: the file has to pass the store's check of it under any umask.
    writeFileSync(path, JSON.stringify({ version: 1, modelLimit: "all" }), { mode: 0o600 });
    assert.throws(() => store.read("global", project), /Unexpected Blabber preference/);
    new ProjectTrustStore(global).set(project, true);
    const target = store.path("project", project);
    symlinkSync(path, target);
    assert.throws(() => store.update("project", project, target, () => ({ wake: "all" })), /not a link/);
    const localAgent = join(project, "agent");
    mkdirSync(localAgent);
    const inProject = filePreferences(localAgent);
    new ProjectTrustStore(localAgent).set(project, true);
    assert.equal(inProject.projectTrusted(project), false, "the checkout cannot supply both the trust store and a join preference");
  } finally { rmSync(dir, { recursive: true, force: true }); }
});
