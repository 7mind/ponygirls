import assert from "node:assert/strict";
import test from "node:test";
import { mkdtempSync, mkdirSync, renameSync, symlinkSync, readFileSync, writeFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { ProjectTrustStore, SessionManager, type ExtensionContext } from "@earendil-works/pi-coding-agent";
import { InstructionPreferences } from "../preferences.ts";

const ALL_OFF = { enabled: false, mainNested: false, nested: false, worktree: false, parent: false, global: false };

test("each AGENTS.md preference resolves independently; trust, inherit and session identity survive reopening", t => {
  const dir = mkdtempSync(join(tmpdir(), "agents-md-prefs-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const project = join(dir, "project"), agent = join(dir, "agent");
  mkdirSync(join(project, ".pi"), { recursive: true }); mkdirSync(agent);
  const pref = new InstructionPreferences(agent), sessionManager = SessionManager.inMemory(project);
  let trusted = false;
  const context = { cwd: project, sessionManager, isProjectTrusted: () => trusted };
  const pi = { appendEntry: (type: string, data?: unknown) => { sessionManager.appendCustomEntry(type, data); } };
  assert.deepEqual(pref.effective(context), ALL_OFF);
  assert.deepEqual(pref.snapshot(context).defaults, ALL_OFF);
  pref.apply(pi, context, "session", [{ key: "enabled", op: "set", value: true }]);
  assert.deepEqual(pref.effective(context), { ...ALL_OFF, enabled: true });
  pref.apply(pi, context, "session", [{ key: "enabled", op: "inherit" }]);
  const file = join(project, ".pi", "context-junkie.json");
  writeFileSync(file, "untrusted invalid file");
  writeFileSync(join(agent, "context-junkie-defaults.json"), JSON.stringify({ version: 1, enabled: true, mainNested: false, parent: true, nested: true, worktree: false, global: false }));
  pref.apply(pi, context, "global", [{ key: "nested", op: "set", value: false }]);
  assert.deepEqual(pref.effective(context), { ...ALL_OFF, enabled: true, parent: true });
  assert.throws(() => pref.apply(pi, context, "project", [{ key: "parent", op: "set", value: false }]), /trusted/);
  trusted = true;
  assert.deepEqual(pref.effective(context), { ...ALL_OFF, enabled: true, parent: true });
  new ProjectTrustStore(agent).set(dir, true);
  assert.throws(() => pref.effective(context), /Invalid/);
  writeFileSync(file, JSON.stringify({ version: 1, enabled: false, parent: false, global: true }));
  assert.deepEqual(pref.effective(context), ALL_OFF);
  pref.apply(pi, context, "session", [{ key: "enabled", op: "set", value: true }, { key: "parent", op: "set", value: true }, { key: "worktree", op: "set", value: true }]);
  const next = new InstructionPreferences(agent);
  assert.deepEqual(next.effective(context), { enabled: true, mainNested: false, nested: false, parent: true, global: true, worktree: true });
  next.apply(pi, context, "session", [{ key: "parent", op: "inherit" }]);
  assert.equal(next.effective(context).parent, false);
  const other = { ...context, sessionManager: SessionManager.inMemory(project) } satisfies Pick<ExtensionContext, "cwd" | "sessionManager" | "isProjectTrusted">;
  assert.deepEqual(next.effective(other), ALL_OFF);
  next.apply(pi, context, "session", [{ key: "enabled", op: "inherit" }]);
  assert.deepEqual(next.effective(context), ALL_OFF);
  trusted = false;
  assert.deepEqual(next.effective(context), { ...ALL_OFF, enabled: true, parent: true, worktree: true });
});


for (const shared of ["linked-directory", "shared-directory", "linked-file"]) test(`Project preferences cannot read or write a ${shared} global target`, t => {
  const root = mkdtempSync(join(tmpdir(), "agents-md-scope-")); t.after(() => rmSync(root, { recursive: true, force: true }));
  const cwd = join(root, "trusted"), project = join(cwd, ".pi"), other = join(root, "other");
  const agent = shared === "shared-directory" ? project : join(root, "user"), file = "context-junkie.json";
  mkdirSync(cwd); mkdirSync(other); mkdirSync(agent);
  if (shared === "linked-directory") symlinkSync(agent, project);
  if (shared === "linked-file") { mkdirSync(project); symlinkSync(join(agent, file), join(project, file)); }
  const original = '{"version":1,"enabled":true,"parent":true,"global":false}'; writeFileSync(join(agent, file), original);
  new ProjectTrustStore(agent).set(cwd, true);
  const config = new InstructionPreferences(agent), ctx = { cwd, isProjectTrusted: () => true, sessionManager: SessionManager.inMemory(cwd) }, pi = { appendEntry: (type: string, data?: unknown) => { ctx.sessionManager.appendCustomEntry(type, data); } };
  assert.deepEqual(config.snapshot(ctx).project, {}, "the global override cannot reappear as a project value");
  assert.throws(() => config.apply(pi, ctx, "project", [{ key: "global", op: "set", value: true }]), /project/i);
  assert.equal(readFileSync(join(agent, file), "utf8"), original);
  assert.equal(config.effective({ ...ctx, cwd: other }).global, false);
  config.apply(pi, ctx, "session", [{ key: "global", op: "set", value: true }]); assert.equal(config.effective(ctx).global, true);
  config.apply(pi, ctx, "global", [{ key: "parent", op: "set", value: false }]); assert.equal(config.effective(ctx).parent, false);
});


test("a trusted Project save creates an independent file and rejects a target relinked during apply", t => {
  const dir = mkdtempSync(join(tmpdir(), "agents-md-save-")), agent = join(dir, "user"), cwd = join(dir, "cwd");
  t.after(() => rmSync(dir, { recursive: true, force: true })); mkdirSync(agent); mkdirSync(cwd);
  new ProjectTrustStore(agent).set(cwd, true);
  const config = new InstructionPreferences(agent), ctx = { cwd, isProjectTrusted: () => true, sessionManager: SessionManager.inMemory(cwd) };
  const pi = { appendEntry: () => {} };
  config.apply(pi, ctx, "project", [{ key: "parent", op: "set", value: true }]);
  assert.equal(config.snapshot(ctx).project.parent, true);
  const file = "context-junkie.json", user = join(agent, file), project = join(cwd, ".pi");
  writeFileSync(user, '{"version":1}');
  assert.throws(() => config.apply(pi, ctx, "project", [{ key: "global", op: "set", get value() {
    renameSync(project, join(cwd, "previous")); symlinkSync(agent, project); return true;
  } }]), /Project settings/);
  assert.equal(readFileSync(user, "utf8"), '{"version":1}'); assert.deepEqual(config.snapshot(ctx).project, {});
});

test("removing subagents rejects a pending subagent save without blocking main-only saves", async t => {
  const cwd = mkdtempSync(join(tmpdir(), "discovery-availability-")); t.after(() => rmSync(cwd, { recursive: true, force: true }));
  const ctx = { cwd, isProjectTrusted: () => false, sessionManager: SessionManager.inMemory(cwd) };
  const pi = { appendEntry: (type: string, data?: unknown) => { ctx.sessionManager.appendCustomEntry(type, data); } };
  writeFileSync(join(cwd, "context-junkie-defaults.json"), JSON.stringify({ version: 1, enabled: false }));
  const prefs = new InstructionPreferences(cwd);
  let available = true;
  const settings = prefs.controller(pi, ctx, () => available, () => assert.fail("must not apply"));
  settings.select(2); settings.toggleSelected();
  const save = settings.beginApply(); assert.ok(save);
  available = false; await save.run(new AbortController().signal);
  assert.deepEqual(prefs.effective(ctx), ALL_OFF); assert.match(settings.state().notice, /unavailable/);
  settings.dispose();
  let saved = 0;
  const main = prefs.controller(pi, ctx, () => false, () => { saved++; });
  main.select(0); main.toggleSelected();
  main.select(1); main.toggleSelected();
  const apply = main.beginApply(); assert.ok(apply); await apply.run(new AbortController().signal);
  assert.equal(saved, 1);
  assert.deepEqual(prefs.effective(ctx), { ...ALL_OFF, enabled: true, mainNested: true }); main.dispose();
});

for (const scope of ["session", "project", "global", "managed"] as const) test(`automatic off ignores unused values below ${scope} without relaxing editor validation`, t => {
  const root = mkdtempSync(join(tmpdir(), "a-prefs-")), cwd = join(root, "project"), agent = join(root, "agent");
  t.after(() => rmSync(root, { recursive: true, force: true }));
  mkdirSync(join(cwd, ".pi"), { recursive: true }); mkdirSync(agent);
  const sessionManager = SessionManager.inMemory(cwd);
  const ctx = { cwd, sessionManager, isProjectTrusted: () => true };
  const pref = new InstructionPreferences(agent);
  const global = join(agent, "context-junkie.json"), managed = join(agent, "context-junkie-defaults.json"), project = join(cwd, ".pi", "context-junkie.json");
  const append = (values: unknown) => sessionManager.appendCustomEntry("context-junkie.preferences", { sessionId: sessionManager.getSessionId(), values });
  const off = JSON.stringify({ version: 1, enabled: false, global: "unused" });
  new ProjectTrustStore(agent).set(root, true);
  switch (scope) {
    case "session": append("obsolete payload"); append(JSON.parse(off)); mkdirSync(global); writeFileSync(project, "unreadable as preferences"); break;
    case "project": writeFileSync(project, off); mkdirSync(global); break;
    case "global": writeFileSync(global, off); mkdirSync(managed); break;
    case "managed": writeFileSync(managed, off); break;
  }
  assert.deepEqual(pref.effective(ctx), ALL_OFF);
  if (scope === "project" || scope === "global") assert.throws(() => pref.snapshot(ctx), { code: "EISDIR" });
  else assert.throws(() => pref.snapshot(ctx), /Context junkie/);
});

test("automatic preferences reject corrupt needed activation and validate the active configuration", t => {
  const cwd = mkdtempSync(join(tmpdir(), "a-prefs-active-"));
  t.after(() => rmSync(cwd, { recursive: true, force: true }));
  const file = join(cwd, "context-junkie.json");
  const ctx = { cwd, sessionManager: SessionManager.inMemory(cwd), isProjectTrusted: () => false };
  const pref = new InstructionPreferences(cwd);
  writeFileSync(join(cwd, "context-junkie-defaults.json"), JSON.stringify({ version: 1, enabled: true }));
  for (const raw of [{ enabled: "off" }, { enabled: true, global: "invalid" }, { global: "invalid" }]) {
    writeFileSync(file, JSON.stringify({ version: 1, ...raw }));
    assert.throws(() => pref.effective(ctx), /Context junkie/);
  }
});

test("an absent session master switch inherits, but a present undefined switch is invalid", t => {
  const cwd = mkdtempSync(join(tmpdir(), "a-prefs-master-"));
  t.after(() => rmSync(cwd, { recursive: true, force: true }));
  writeFileSync(join(cwd, "context-junkie.json"), JSON.stringify({ version: 1, enabled: false }));
  const sessionManager = SessionManager.inMemory(cwd);
  const ctx = { cwd, sessionManager, isProjectTrusted: () => false };
  const pref = new InstructionPreferences(cwd);
  const append = (values: unknown) => sessionManager.appendCustomEntry("context-junkie.preferences", { sessionId: sessionManager.getSessionId(), values });
  append({ version: 1 });
  assert.deepEqual(pref.effective(ctx), ALL_OFF);
  append({ version: 1, enabled: undefined });
  assert.throws(() => pref.effective(ctx), { message: "Invalid Context junkie preference: enabled" });
});
