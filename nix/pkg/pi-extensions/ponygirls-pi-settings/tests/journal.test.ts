// Behavioral-active blackbox/group: the incremental journal readers against a real session manager.
import assert from "node:assert/strict";
import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { SessionManager, type SessionEntry } from "@earendil-works/pi-coding-agent";
import { JournalTail, SessionSettingReader, journalOf, type JournalSource } from "../src/journal.ts";
import { sessionEnabled, sessionEnabledData, sessionSetting } from "../src/session-settings.ts";
import { SharedScopedToggleConfiguration } from "../src/scoped-toggle.ts";
import type { ToggleOverrideStore } from "../src/toggle.ts";

const SETTING = "fixture.journal.setting";

/** A real manager whose whole-journal copies are counted. */
function counted(manager: SessionManager): JournalSource & { copies(): number } {
  let copies = 0;
  return {
    getSessionId: () => manager.getSessionId(), getHeader: () => manager.getHeader(), getEntryCount: () => manager.getEntryCount(),
    getEntries: () => { copies++; return manager.getEntries(); }, copies: () => copies,
  };
}
const user = (manager: SessionManager, text: string) => manager.appendMessage({ role: "user", content: text, timestamp: 1 });

test("a tail returns every entry once, in journal order, and copies the journal only after it grew", () => {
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
  assert.equal(source.copies(), copies, "and costs no copy");
  const third = user(manager, "three");
  assert.deepEqual(tail.advance(source).entries.map((entry) => entry.id), [third], "an entry on another branch is still a new entry");
});

// Regression: the leaf was the change signal. An entry appended and then left behind by tree navigation back to the
// leaf of the previous read was not returned until the next append: a session setting written in between did not
// count, and a reader of evidence could take the journal for shorter than it was.
test("entries left behind by navigation back to an earlier leaf are returned by the next read", () => {
  const manager = SessionManager.inMemory(), source = counted(manager), tail = new JournalTail();
  const anchor = user(manager, "anchor");
  tail.advance(source);
  const left = [user(manager, "said on a branch that is then left"), manager.appendCustomEntry(SETTING, sessionEnabledData(manager.getSessionId(), false))];
  manager.branch(anchor);
  assert.equal(manager.getLeafId(), anchor, "the leaf is the one of the previous read");
  assert.deepEqual(tail.advance(source).entries.map((entry) => entry.id), left);
  manager.resetLeaf();
  assert.deepEqual(tail.advance(source), { restarted: false, entries: [] }, "a leaf reset to before the first entry adds nothing");
});

// What the tail relies on, against pi itself: the count moves by one with every kind of append and with nothing else.
test("pi's entry count moves by one with every append and not with navigation", () => {
  const manager = SessionManager.inMemory();
  const count = () => journalOf(manager).getEntryCount();
  assert.equal(journalOf(manager), manager, "the source is the manager itself");
  assert.equal(count(), 0);
  const appends: Array<[string, () => unknown]> = [
    ["a message", () => user(manager, "one")],
    ["a custom entry", () => manager.appendCustomEntry(SETTING, {})],
    ["a custom message", () => manager.appendCustomMessageEntry("fixture", "text", false)],
    ["a model change", () => manager.appendModelChange("provider", "model")],
    ["a thinking level change", () => manager.appendThinkingLevelChange("high")],
    ["a session name", () => manager.appendSessionInfo("name")],
    ["a label", () => manager.appendLabelChange(manager.getLeafId()!, "label")],
    ["a compaction", () => manager.appendCompaction("summary", manager.getLeafId()!, 1)],
    ["a branch summary", () => manager.branchWithSummary(manager.getEntries()[0]!.id, "summary")],
  ];
  for (const [kind, append] of appends) {
    const before = count();
    append();
    assert.equal(count(), before + 1, kind);
    assert.equal(count(), manager.getEntries().length, kind);
  }
  const settled = count();
  manager.branch(manager.getEntries()[0]!.id);
  manager.resetLeaf();
  assert.equal(count(), settled, "navigation appends nothing");
  assert.throws(() => journalOf({ getSessionId: () => "s", getHeader: () => null, getEntries: () => [] }), /no getEntryCount\(\)/);
});

// A session file loaded again into the same manager brings the same session id, the same entry ids and the same
// count; only the objects are new. Its content is then read again, whatever it is.
test("a journal loaded again under the same ids is read again, not taken for the one read before", (t) => {
  const dir = mkdtempSync(join(tmpdir(), "journal-tail-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const file = join(dir, "session.jsonl");
  const write = (enabled: boolean) => writeFileSync(file, [
    { type: "session", version: 3, id: "session-under-test", timestamp: "2026-01-01T00:00:00.000Z", cwd: dir },
    { type: "custom", id: "aaaaaaaa", parentId: null, timestamp: "2026-01-01T00:00:01.000Z", customType: SETTING, data: sessionEnabledData("session-under-test", enabled) },
    { type: "custom", id: "bbbbbbbb", parentId: "aaaaaaaa", timestamp: "2026-01-01T00:00:02.000Z", customType: "another.type", data: {} },
  ].map((entry) => `${JSON.stringify(entry)}\n`).join(""));
  write(true);
  const manager = SessionManager.open(file, dir), source = counted(manager);
  const reader = new SessionSettingReader(SETTING, (value) => ("enabled" in value ? value.enabled : null));
  assert.equal(reader.read(source), true);
  const before = { session: manager.getSessionId(), leaf: manager.getLeafId(), count: manager.getEntryCount() };
  write(false);
  manager.setSessionFile(file);
  assert.deepEqual({ session: manager.getSessionId(), leaf: manager.getLeafId(), count: manager.getEntryCount() }, before, "the ids and the count are the same");
  assert.equal(reader.read(source), false);
  assert.equal(reader.read(source), sessionSetting(manager.getEntries(), manager.getSessionId(), SETTING, (value) => ("enabled" in value ? value.enabled : null)));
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

  let entries: SessionEntry[] = manager.getEntries();
  const header = {};
  const replaced: JournalSource = { getSessionId: () => "fixed", getHeader: () => header, getEntryCount: () => entries.length, getEntries: () => entries };
  const second = new JournalTail();
  second.advance(replaced);
  entries = [...other.getEntries(), ...other.getEntries()];
  const rewritten = second.advance(replaced);
  assert.equal(rewritten.restarted, true, "a different prefix is not a continuation");
  assert.equal(rewritten.entries.length, entries.length);
  entries = entries.slice(0, 1);
  assert.equal(second.advance(replaced).restarted, true, "a shorter journal is not a continuation");

  // The port's own terms, for sources that are not pi's manager: another source object, or another session id, is
  // another journal, whatever its header and its count say.
  const twin = (id: string, held: SessionEntry[]): JournalSource => ({ getSessionId: () => id, getHeader: () => null, getEntryCount: () => held.length, getEntries: () => held });
  const one = manager.getEntries().slice(0, 1), two = other.getEntries().slice(0, 1);
  const third = new JournalTail();
  third.advance(twin("same", one));
  assert.deepEqual(third.advance(twin("same", two)), { restarted: true, entries: two }, "another source with the same header, id and count");
  let id = "before";
  const renamed: JournalSource = { getSessionId: () => id, getHeader: () => header, getEntryCount: () => one.length, getEntries: () => one };
  third.advance(renamed);
  id = "after";
  assert.deepEqual(third.advance(renamed), { restarted: true, entries: one }, "the same source under another session id");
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
  set(true); manager.branch(on); agree("a record left behind by navigation back before any read still decides");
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
  // The user switches the toggle back on and navigates to an earlier entry before anything reads it again.
  const anchor = manager.getEntries()[0]!.id;
  manager.appendCustomEntry(SETTING, sessionEnabledData(manager.getSessionId(), true));
  manager.branch(manager.getEntries().at(-2)!.id);
  assert.deepEqual([settings.read(ctx).values.enabled, settings.read(ctx).sources.enabled], [true, "session"], "a setting spans branches");
  manager.branch(anchor);
  assert.equal(settings.read(ctx).values.enabled, true);
});
