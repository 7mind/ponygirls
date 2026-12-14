import assert from "node:assert/strict";
import { mkdtempSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test, { type TestContext } from "node:test";
import { CONFIG_DIR_NAME, SessionManager } from "@earendil-works/pi-coding-agent";
import type { ScopedSettingChange, ScopedSettingsScope } from "@ponygirls/pi-settings";
import { CAPACITY_SESSION_SETTING, CapacityPreferences, capacityPreferenceFiles, resolveCapacityLimits, type CapacityPreferenceFiles } from "../src/capacity-settings.ts";
import { SubagentsError } from "../src/errors.ts";
import type { SchedulerLimits } from "../src/scheduler.ts";

function inMemory(): CapacityPreferenceFiles {
  const documents = new Map<string, ReturnType<CapacityPreferenceFiles["read"]>>();
  return {
    locked: (_path, _scope, work) => work(),
    read: (path) => ({ ...documents.get(path) }),
    write: (path, _scope, limits) => { documents.set(path, { ...limits }); },
  };
}

const baseline = { maxRunnable: 3, maxResidentWorkers: 8, maxOpenAgents: 12 };
const invalid = (error: unknown) => error instanceof SubagentsError && error.code === "INVALID";

function fixture(t: TestContext, files: CapacityPreferenceFiles) {
  const root = mkdtempSync(join(tmpdir(), "subagent-capacity-settings-"));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const agentDir = join(root, "profile");
  const manager = SessionManager.inMemory(root);
  const project = { trusted: true };
  const ctx = { cwd: root, sessionManager: manager, isProjectTrusted: () => project.trusted };
  const preferences = new CapacityPreferences(agentDir, files, record => { manager.appendCustomEntry(CAPACITY_SESSION_SETTING, record); });
  const apply = (scope: ScopedSettingsScope, changes: readonly ScopedSettingChange<SchedulerLimits>[], signal: AbortSignal) => preferences.save(ctx, baseline, scope, changes, signal);
  const state = () => resolveCapacityLimits(preferences.snapshot(ctx, baseline), "effective");
  return { agentDir, ctx, preferences, project, apply, state };
}

for (const [label, makeFiles] of [["memory", inMemory], ["files", () => capacityPreferenceFiles]] as const) {
  test(`${label}: scoped saves and inherit reach only their own scope`, (t) => {
    const files = makeFiles();
    const { state, apply, ctx, agentDir, project } = fixture(t, files);
    const signal = new AbortController().signal;
    assert.deepEqual(state(), baseline);
    apply("global", [{ op: "set", key: "maxRunnable", value: 4 }], signal);
    apply("project", [{ op: "set", key: "maxRunnable", value: 7 }, { op: "set", key: "maxResidentWorkers", value: 10 }], signal);
    apply("session", [{ op: "set", key: "maxRunnable", value: 9 }], signal);
    assert.deepEqual(state(), { ...baseline, maxRunnable: 9, maxResidentWorkers: 10 });

    const other = SessionManager.inMemory(ctx.cwd);
    for (const entry of ctx.sessionManager.getEntries()) {
      if (entry.type === "custom") other.appendCustomEntry(entry.customType, entry.data);
    }
    const reopened = new CapacityPreferences(agentDir, files, () => assert.fail("reading capacity must not append"));
    assert.equal(resolveCapacityLimits(reopened.snapshot(ctx, baseline), "effective").maxRunnable, 9);
    assert.equal(resolveCapacityLimits(reopened.snapshot({ ...ctx, sessionManager: other }, baseline), "effective").maxRunnable, 7, "copied session records do not follow a new session ID");
    assert.equal(apply("session", [{ op: "inherit", key: "maxRunnable" }], signal).maxRunnable, 7);
    project.trusted = false;
    assert.deepEqual(state(), { ...baseline, maxRunnable: 4 });
    assert.throws(() => apply("project", [{ op: "inherit", key: "maxRunnable" }], signal), (error: unknown) => error instanceof SubagentsError && error.code === "POLICY_DENIED");
    project.trusted = true;
    assert.equal(state().maxRunnable, 7);
    assert.equal(apply("project", [{ op: "inherit", key: "maxRunnable" }], signal).maxRunnable, 4);
    assert.equal(apply("global", [{ op: "inherit", key: "maxRunnable" }], signal).maxRunnable, baseline.maxRunnable);
  });

  test(`${label}: reject invalid tuples before persistence even when masked by a higher scope`, (t) => {
    const { state, apply, preferences, ctx } = fixture(t, makeFiles());
    const signal = new AbortController().signal;
    apply("project", [{ op: "set", key: "maxResidentWorkers", value: 11 }], signal);
    assert.throws(() => apply("global", [{ op: "set", key: "maxRunnable", value: 10 }], signal), invalid);
    assert.throws(() => apply("session", [{ op: "set", key: "maxOpenAgents", value: 5 }], signal), invalid);
    assert.deepEqual(state(), { ...baseline, maxResidentWorkers: 11 });
    const saved = preferences.snapshot(ctx, baseline);
    assert.deepEqual(saved.global, {});
    assert.deepEqual(saved.session, {});
    assert.equal(apply("global", [{ op: "set", key: "maxRunnable", value: 10 }, { op: "set", key: "maxResidentWorkers", value: 10 }], signal).maxRunnable, 10);
  });

  test(`${label}: a Global save cannot invalidate the trusted Project beneath a Session override`, (t) => {
    const { state, apply, preferences, ctx } = fixture(t, makeFiles());
    const signal = new AbortController().signal;
    apply("project", [{ op: "set", key: "maxResidentWorkers", value: 5 }], signal);
    apply("session", [{ op: "set", key: "maxResidentWorkers", value: baseline.maxResidentWorkers }], signal);
    assert.throws(() => apply("global", [{ op: "set", key: "maxRunnable", value: 6 }], signal), invalid);
    assert.deepEqual(state(), baseline);
    assert.deepEqual(preferences.snapshot(ctx, baseline).global, {});
  });
}

test("project and global saves are independent when the agent directory is the project's config directory", (t) => {
  const { ctx } = fixture(t, capacityPreferenceFiles);
  const preferences = new CapacityPreferences(join(ctx.cwd, CONFIG_DIR_NAME), capacityPreferenceFiles, () => assert.fail("unexpected session write"));
  const signal = new AbortController().signal;
  preferences.save(ctx, baseline, "global", [{ op: "set", key: "maxRunnable", value: 4 }], signal);
  preferences.save(ctx, baseline, "project", [{ op: "set", key: "maxRunnable", value: 5 }], signal);
  assert.equal(resolveCapacityLimits(preferences.snapshot(ctx, baseline), "effective").maxRunnable, 5);
  const elsewhere = { ...ctx, cwd: join(ctx.cwd, "another-project") };
  assert.equal(resolveCapacityLimits(preferences.snapshot(elsewhere, baseline), "effective").maxRunnable, 4);
});

test("untrusted projects do not read user settings through a project directory link; trusted projects refuse the link", (t) => {
  const { state, apply, ctx, agentDir, project, preferences } = fixture(t, capacityPreferenceFiles);
  const signal = new AbortController().signal;
  apply("global", [{ op: "set", key: "maxRunnable", value: 4 }], signal);
  symlinkSync(agentDir, join(ctx.cwd, CONFIG_DIR_NAME));
  project.trusted = false;
  assert.equal(state().maxRunnable, 4);
  project.trusted = true;
  assert.throws(state, invalid);
  assert.throws(() => apply("project", [{ op: "set", key: "maxRunnable", value: 5 }], signal), invalid);
  project.trusted = false;
  assert.equal(state().maxRunnable, 4);
  writeFileSync(preferences.snapshot(ctx, baseline).targets.global, '{"version":1,"limits":{"nesting":true}}\n');
  assert.throws(state, /unknown subagent limit/);
});
