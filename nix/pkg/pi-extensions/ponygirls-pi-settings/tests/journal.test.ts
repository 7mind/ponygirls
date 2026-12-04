// Behavioral-active blackbox/group: the incremental journal readers against a real session manager.
import assert from "node:assert/strict";
import test from "node:test";
import { SessionManager, type SessionEntry } from "@earendil-works/pi-coding-agent";
import { JournalTail, SessionSettingReader, type JournalSource } from "../src/journal.ts";
import { sessionEnabled, sessionEnabledData, sessionSetting } from "../src/session-settings.ts";
import { SharedScopedToggleConfiguration } from "../src/scoped-toggle.ts";
import type { ToggleOverrideStore } from "../src/toggle.ts";

const SETTING = "fixture.journal.setting";

/** A real manager whose whole-journal copies are counted. */
function counted(manager: SessionManager): JournalSource & { copies(): number } {
  let copies = 0;
  return {
    getSessionId: () => manager.getSessionId(), getLeafId: () => manager.getLeafId(),
    getEntries: () => { copies++; return manager.getEntries(); }, copies: () => copies,
  };
}
const user = (manager: SessionManager, text: string) => manager.appendMessage({ role: "user", content: text, timestamp: 1 });

test("a tail returns every entry once, in journal order, and copies the journal only after the leaf moved", () => {
  const manager = SessionManager.inMemory(), source = counted(manager), tail = new JournalTail();
  assert.deepEqual(tail.advance(source), { restarted: true, entries: [] });
  const first = user(manager, "one"); user(manager, "two");
  const read = tail.advance(source);
  assert.equal(read.restarted, false);
  assert.deepEqual(read.entries.map((entry) => entry.id), manager.getEntries().map((entry) => entry.id));
  const copies = source.copies();
  for (let i = 0; i < 50; i++) assert.deepEqual(tail.advance(source), { restarted: false, entries: [] });
  assert.equal(source.copies(), copies, "an unchanged journal is not copied again");
  manager.branch(first);
  assert.deepEqual(tail.advance(source), { restarted: false, entries: [] }, "tree navigation adds no entries");
  const third = user(manager, "three");
  assert.deepEqual(tail.advance(source).entries.map((entry) => entry.id), [third], "an entry on another branch is still a new entry");
});

test("a tail restarts for another session, another manager and a journal that does not continue the one read", () => {
  const manager = SessionManager.inMemory(), source = counted(manager), tail = new JournalTail();
  user(manager, "parent"); tail.advance(source);
  manager.createBranchedSession(manager.getLeafId()!);
  const forked = tail.advance(source);
  assert.equal(forked.restarted, true, "a fork is another session");
  assert.deepEqual(forked.entries.map((entry) => entry.id), manager.getEntries().map((entry) => entry.id));
  const other = SessionManager.inMemory(); user(other, "elsewhere");
  assert.equal(tail.advance(counted(other)).restarted, true, "another manager is another journal");

  let entries: SessionEntry[] = manager.getEntries(), leaf = "a";
  const replaced: JournalSource = { getSessionId: () => "fixed", getLeafId: () => leaf, getEntries: () => entries };
  const second = new JournalTail();
  second.advance(replaced);
  entries = [...other.getEntries(), ...other.getEntries()]; leaf = "b";
  const rewritten = second.advance(replaced);
  assert.equal(rewritten.restarted, true, "a different prefix is not a continuation");
  assert.equal(rewritten.entries.length, entries.length);
  entries = entries.slice(0, 1); leaf = "c";
  assert.equal(second.advance(replaced).restarted, true, "a shorter journal is not a continuation");
});

test("the incremental setting reader agrees with a scan of the whole journal after every step", () => {
  const manager = SessionManager.inMemory(), source = counted(manager);
  const validate = (value: object) => {
    if (!("enabled" in value) || (value.enabled !== null && typeof value.enabled !== "boolean")) throw new Error("Invalid session setting: expected enabled:boolean|null");
    return value.enabled;
  };
  const reader = new SessionSettingReader(SETTING, validate);
  const outcome = (read: () => boolean | null) => { try { return { value: read() }; } catch (error) { return { error: String(error) }; } };
  const agree = (step: string) => assert.deepEqual(outcome(() => reader.read(source)), outcome(() => sessionSetting(manager.getEntries(), manager.getSessionId(), SETTING, validate)), step);
  const set = (enabled: boolean | null) => manager.appendCustomEntry(SETTING, sessionEnabledData(manager.getSessionId(), enabled));
  agree("empty journal");
  const root = user(manager, "anchor"); agree("unrelated entry");
  const on = set(true); agree("on");
  manager.branch(root); agree("navigation keeps a session-wide setting");
  set(false); agree("off on another branch");
  manager.branch(on); agree("navigation back");
  set(null); agree("an explicit inherit replaces the older value");
  manager.appendCustomEntry(SETTING, { version: 1, sessionId: "foreign", enabled: true }); agree("a foreign session's record is skipped");
  manager.appendCustomEntry("another.type", { version: 999 }); agree("another type is skipped");
  set(true);
  manager.appendCustomEntry(SETTING, { sessionId: manager.getSessionId(), version: 2, enabled: true });
  assert.throws(() => reader.read(source), /session setting/);
  agree("the newest record of this session is malformed");
  user(manager, "later"); agree("the fault stays while nothing newer decides");
  manager.appendCustomEntry(SETTING, {}); agree("a record without a session id is a fault for every session");
  set(false); agree("a newer valid record repairs");
  manager.createBranchedSession(manager.getLeafId()!); agree("a fork does not inherit the parent's setting");
  set(true); agree("the fork's own setting");
});

test("reading a toggle again in an idle session copies nothing; a new record is seen at the next read", () => {
  const manager = SessionManager.inMemory(), source = counted(manager);
  for (let i = 0; i < 200; i++) user(manager, `message ${i}`);
  const store: ToggleOverrideStore = { path: "memory", readOverrides: () => ({}), writeOverrides() {} };
  const ctx = { cwd: "/fixture", isProjectTrusted: () => false, sessionManager: source as unknown as SessionManager };
  const settings = new SharedScopedToggleConfiguration({ appendEntry: (type: string, data?: unknown) => { manager.appendCustomEntry(type, data); } },
    { defaultEnabled: true, filename: "toggle.json", projectDirectory: ".pi", customType: SETTING, global: store, projectStore: () => store });
  assert.equal(settings.read(ctx).values.enabled, true);
  const copies = source.copies();
  for (let i = 0; i < 100; i++) assert.equal(settings.read(ctx).sources.enabled, "default");
  assert.equal(source.copies(), copies, "an idle session's journal is copied once, not once per read");
  settings.apply(ctx, "session", false, new AbortController().signal);
  assert.deepEqual([settings.read(ctx).values.enabled, settings.read(ctx).sources.enabled], [false, "session"]);
  assert.equal(sessionEnabled(manager.getEntries(), manager.getSessionId(), SETTING), false);
  assert.equal(source.copies(), copies + 1);
});
