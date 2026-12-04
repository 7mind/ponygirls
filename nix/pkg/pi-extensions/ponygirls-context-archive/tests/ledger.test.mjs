import assert from "node:assert/strict";
import test from "node:test";
import { SessionManager } from "@earendil-works/pi-coding-agent";
import { ArchiveLedger, DEFAULT_POLICY, planArchive, planArchiveWith, recallArchive, recallArchiveWith, restoreArchive, restoreArchiveWith, restoreRequest, restoreRequestWith } from "../src/archive.ts";
import { apply, assistant, LARGE_PAYLOAD_CHARS, manifests, toolGroup } from "./fixtures.mjs";
import { hashesIn, workIn } from "./work-count.mjs";

const policy = { ...DEFAULT_POLICY, keepRecentTurns: 1, keepRecentTokens: 0, minPayloadChars: 1000, minBatchTokens: 1 };
const planned = (manager) => planArchive(manager.getBranch(), manager.buildSessionProjection().entries, 4000, policy, { tokens: null, protectedTargets: new Set() }).entries;
function outcome(run) {
  try { return { value: run() }; } catch (error) { return { error: error.message }; }
}
/** What a session manager projects from a branch without compaction: an edited entry shows its latest replacement, an omitted one nothing. */
function projectionOf(branch) {
  const edits = new Map(branch.filter((entry) => entry.type === "context_edit").map((entry) => [entry.targetId, entry.replacement]));
  return branch.filter((entry) => entry.type === "message" && edits.get(entry.id) !== null).map((entry) => {
    const replacement = edits.get(entry.id);
    return { sourceEntry: entry, messages: [replacement === undefined ? entry.message : { ...entry.message, content: replacement.content }] };
  });
}
/** Every public operation over `branch` must return or throw the same through `ledger` as a scan without one. */
function assertSame(ledger, branch, label) {
  const projection = projectionOf(branch);
  const request = projection.map((projected) => projected.messages[0]);
  const operations = {
    list: [recallArchive, recallArchiveWith, [branch, { action: "list", offset: 0, limit: 20 }]],
    find: [recallArchive, recallArchiveWith, [branch, { action: "find", query: "said", offset: 0, limit: 8 }]],
    request: [restoreRequest, restoreRequestWith, [branch, request]],
    restoration: [restoreArchive, restoreArchiveWith, [branch, projection]],
    plan: [planArchive, planArchiveWith, [branch, projection, 4000, policy, { tokens: null, protectedTargets: new Set() }]],
  };
  const scanned = {};
  for (const [name, [scan, withLedger, args]] of Object.entries(operations)) {
    scanned[name] = outcome(() => scan(...args));
    assert.deepEqual(outcome(() => withLedger(ledger, ...args)), scanned[name], `${label}: ${name}`);
  }
  for (const item of "value" in scanned.list ? scanned.list.value.items : []) {
    const read = { action: "read", entryId: item.entryId, sha256: item.sha256, offset: 0, limit: 12000 };
    assert.deepEqual(outcome(() => recallArchiveWith(ledger, branch, read)), outcome(() => recallArchive(branch, read)), `${label}: read ${item.entryId}`);
  }
  return { ...scanned, given: request };
}

test("another object with the same content is hashed again; what two branches share is hashed once", () => {
  const manager = SessionManager.inMemory();
  const turn = (name) => { toolGroup(manager, name, 0); manager.appendMessage(assistant([{ type: "text", text: "a turn" }])); apply(manager, planned(manager)); };
  manager.appendMessage({ role: "user", content: "fixture", timestamp: 1 });
  for (let i = 0; i < 4; i++) turn(`shared-${i}`);
  const fork = manager.getLeafId();
  const list = { action: "list", offset: 0, limit: 20 };
  const ledger = new ArchiveLedger();
  assert.equal(hashesIn(() => recallArchiveWith(ledger, manager.getBranch(), list)).hashes, 4);
  turn("left");
  const left = manager.getBranch();
  manager.branch(fork);
  turn("right");
  const right = manager.getBranch();
  assert.deepEqual([left, right, left, right].map((branch) => hashesIn(() => recallArchiveWith(ledger, branch, list)).hashes), [1, 1, 0, 0]);
  const reloaded = structuredClone(right);
  assert.deepEqual([reloaded, reloaded, right].map((branch) => hashesIn(() => recallArchiveWith(ledger, branch, list)).hashes), [5, 0, 0], "new objects, as after a reload");
});

test("a ledger serialises and copies for an archive only when its manifest or the latest edit of its original is new", () => {
  const manager = SessionManager.inMemory();
  const turn = (name, commandChars) => {
    const ids = toolGroup(manager, name, commandChars);
    manager.appendMessage(assistant([{ type: "text", text: "a turn" }]));
    apply(manager, planned(manager));
    return ids;
  };
  manager.appendMessage({ role: "user", content: "fixture", timestamp: 1 });
  const command = turn("with a large command", LARGE_PAYLOAD_CHARS);
  const result = turn("with a small command", 0);
  const ledger = new ArchiveLedger();
  const work = () => { const { value, ...counted } = workIn(() => recallArchiveWith(ledger, manager.getBranch(), { action: "list", offset: 0, limit: 20 })); return counted; };
  // Per archive: the original once for its digest, then its stub and the edit in place, to compare them; a copy where the stub keeps the other blocks of a call.
  assert.deepEqual(work(), { hashes: 3, serialisations: 9, copies: 1 }, "three archives seen for the first time");
  assert.deepEqual(work(), { hashes: 0, serialisations: 0, copies: 0 }, "nothing new");
  manager.appendMessage(assistant([{ type: "text", text: "another turn" }]));
  assert.deepEqual(work(), { hashes: 0, serialisations: 0, copies: 0 }, "a new entry that is no archive");
  turn("a later call", 0);
  assert.deepEqual(work(), { hashes: 1, serialisations: 3, copies: 0 }, "one new archive");
  manager.appendContextEdit(result.output, { content: [{ type: "text", text: "another party's replacement" }] });
  assert.deepEqual(work(), { hashes: 0, serialisations: 2, copies: 0 }, "a new edit of one archived result");
  manager.appendContextEdit(command.input, null);
  assert.deepEqual(work(), { hashes: 0, serialisations: 2, copies: 1 }, "a new edit of one archived command");
  assert.deepEqual(work(), { hashes: 0, serialisations: 0, copies: 0 });
});

test("a ledger reads only the entries a branch has gained since it read it", () => {
  const manager = SessionManager.inMemory();
  const turn = (name) => { toolGroup(manager, name, 0); manager.appendMessage(assistant([{ type: "text", text: "a turn" }])); apply(manager, planned(manager)); };
  // An entry counts as read when its type is looked at; the same entry is always watched through the same object.
  const read = new Set(); const watchers = new WeakMap();
  const watched = (entry) => {
    if (!watchers.has(entry)) watchers.set(entry, new Proxy(entry, { get(target, key, receiver) { if (key === "type") read.add(target); return Reflect.get(target, key, receiver); } }));
    return watchers.get(entry);
  };
  const ledger = new ArchiveLedger();
  const entriesRead = (branch) => {
    read.clear();
    const result = outcome(() => recallArchiveWith(ledger, branch.map(watched), { action: "list", offset: 0, limit: 20 }));
    assert.deepEqual(result, outcome(() => recallArchive(branch, { action: "list", offset: 0, limit: 20 })));
    return read.size;
  };
  manager.appendMessage({ role: "user", content: "fixture", timestamp: 1 });
  turn("first"); turn("second");
  const fork = manager.getLeafId();
  assert.deepEqual([entriesRead(manager.getBranch()), entriesRead(manager.getBranch())], [manager.getBranch().length, 0]);
  manager.appendMessage(assistant([{ type: "text", text: "a turn" }]));
  assert.equal(entriesRead(manager.getBranch()), 1, "a new entry");
  turn("third");
  assert.equal(entriesRead(manager.getBranch()), 5, "a call, its result, a turn, a manifest and an edit");
  const long = manager.getBranch();

  // A manifest that is refused is not read into the ledger: it is tried, and refused, again.
  const refused = [...long, { ...manifests(long)[0] }];
  assert.deepEqual([entriesRead(refused), entriesRead(refused), entriesRead(long)], [1, 1, 0]);

  // The ledger follows one branch: whatever does not begin with all the entries it read is read from its root.
  assert.equal(entriesRead(long.slice(0, -1)), long.length - 1, "an ancestor");
  manager.branch(fork);
  turn("sibling");
  const sibling = manager.getBranch();
  assert.deepEqual([entriesRead(sibling), entriesRead(long), entriesRead(long)], [sibling.length, long.length, 0]);
});

/** A linear session whose prefixes are its earlier states: archived, partly restored, edited by another party, compacted. */
function eventfulBranch() {
  const manager = SessionManager.inMemory();
  const plan = () => planned(manager);
  manager.appendMessage({ role: "user", content: "fixture", timestamp: 1 });
  const first = toolGroup(manager, "first", LARGE_PAYLOAD_CHARS);
  const second = toolGroup(manager, "second", 0);
  manager.appendMessage(assistant([{ type: "text", text: "a turn" }]));
  apply(manager, plan());
  const third = toolGroup(manager, "third", LARGE_PAYLOAD_CHARS);
  manager.appendMessage(assistant([{ type: "text", text: "another turn" }]));
  apply(manager, plan());
  manager.appendContextEdit(second.output, { content: [{ type: "text", text: "another party's replacement" }] });
  manager.appendContextEdit(third.output, null);
  apply(manager, restoreArchive(manager.getBranch(), manager.buildSessionProjection().entries).slice(0, 1));
  manager.appendLabelChange(first.input, "kept");
  toolGroup(manager, "fourth", 0);
  manager.appendMessage(assistant([{ type: "text", text: "a last turn" }]));
  apply(manager, plan());
  manager.appendCompaction("a summary", manager.getLeafId(), 1000);
  return { manager, first, second, third };
}

test("a ledger returns or throws what a scan without one does, over a branch that grows entry by entry", () => {
  const branch = eventfulBranch().manager.getBranch();
  assert.equal(manifests(branch).length, 6);
  const ledger = new ArchiveLedger();
  const reached = { stubs: 0, matches: 0, originalsInRequest: 0, restorations: 0, plans: 0 };
  for (let length = 0; length <= branch.length; length++) {
    const { list, find, request, restoration, plan, given } = assertSame(ledger, branch.slice(0, length), `prefix of ${length}`);
    reached.stubs += list.value.items.filter((item) => item.active).length;
    reached.matches += find.value.matches.length;
    reached.originalsInRequest += request.value.filter((message, index) => message !== given[index]).length;
    reached.restorations += restoration.value.length;
    reached.plans += plan.value.entries.length;
  }
  for (const [what, count] of Object.entries(reached)) assert.ok(count > 0, `the prefixes reach ${what}`);
});

test("a ledger that verified a branch returns or throws what a scan does on every variant of it", () => {
  const { manager, first, second } = eventfulBranch();
  const good = manager.getBranch();
  const at = (id) => good.find((entry) => entry.id === id);
  const manifestOf = (id) => manifests(good).find((entry) => entry.data.entryId === id);
  const other = { ...at(first.output), message: { ...at(first.output).message, content: [{ type: "text", text: "other content" }] } };
  const variants = {
    "a second message under the id of an original, after its manifest": [...good, { ...at(first.output), message: at(second.output).message }],
    "a second message under the id of an original, before it": [{ ...at(first.output), message: at(second.output).message }, ...good],
    "an original that is missing": good.filter((entry) => entry.id !== first.output),
    "an original after its manifest": [...good.filter((entry) => entry.id !== first.output), at(first.output)],
    "another object with other content under the id of an original": good.map((entry) => entry.id === first.output ? other : entry),
    "an original whose message is no object": good.map((entry) => entry.id === first.output ? { ...entry, message: null } : entry),
    "the entries in reverse": [...good].reverse(),
    "the same content under new objects": structuredClone(good),
    "the same message under another entry object": good.map((entry) => entry.id === first.output ? { ...entry, timestamp: "another time" } : entry),
    "a stub whose manifest is gone": good.filter((entry) => entry !== manifestOf(first.output)),
    "a manifest twice": [...good, manifestOf(first.output)],
    "a malformed manifest": [...good, { ...manifestOf(first.output), data: { version: 999 } }],
    "a manifest with another digest": good.map((entry) => entry === manifestOf(first.output) ? { ...entry, data: { ...entry.data, sha256: "0".repeat(64) } } : entry),
    "manifests in another order": [...good.filter((entry) => !manifests(good).includes(entry)), ...manifests(good).reverse()],
    "no entries": [],
  };
  const failures = [];
  const ledger = new ArchiveLedger();
  assertSame(ledger, good, "the branch itself");
  for (const [name, variant] of Object.entries(variants)) {
    if ("error" in assertSame(ledger, variant, name).list) failures.push(name);
    assertSame(ledger, variant, `${name}, again`);
    assertSame(ledger, good, `the branch itself after ${name}`);
  }
  // Whatever the ledger read last, it is no better and no worse informed about the next branch.
  for (const [before, earlier] of Object.entries(variants)) {
    for (const [after, later] of Object.entries(variants)) {
      assertSame(ledger, earlier, `${before}, before ${after}`);
      assertSame(ledger, later, `${after}, after ${before}`);
    }
  }
  assert.deepEqual(failures, [
    "a second message under the id of an original, after its manifest", "a second message under the id of an original, before it",
    "an original that is missing", "an original after its manifest", "another object with other content under the id of an original",
    "an original whose message is no object", "the entries in reverse", "a stub whose manifest is gone", "a manifest twice", "a malformed manifest", "a manifest with another digest",
  ]);
});

test("a ledger returns or throws what a scan does while two branches that share a prefix grow in turn", () => {
  const manager = SessionManager.inMemory();
  const plan = () => apply(manager, planned(manager));
  manager.appendMessage({ role: "user", content: "fixture", timestamp: 1 });
  toolGroup(manager, "shared", 0);
  manager.appendMessage(assistant([{ type: "text", text: "a turn" }]));
  plan();
  const leaves = { left: manager.getLeafId(), right: manager.getLeafId() };
  const ledger = new ArchiveLedger();
  for (let round = 0; round < 3; round++) {
    for (const side of ["left", "right"]) {
      manager.branch(leaves[side]);
      toolGroup(manager, `${side}-${round}`, round === 1 ? LARGE_PAYLOAD_CHARS : 0);
      manager.appendMessage(assistant([{ type: "text", text: `a ${side} turn` }]));
      assertSame(ledger, manager.getBranch(), `${side} ${round} before its archive`);
      plan();
      leaves[side] = manager.getLeafId();
      const { list } = assertSame(ledger, manager.getBranch(), `${side} ${round}`);
      assert.equal(list.value.total, 2 + round + (round >= 1 ? 1 : 0), "only this side's archives and the shared one");
    }
  }
});

// The one accepted difference from a scan without a ledger. Pi documents session entries as never modified; if other
// code in the process changes a hashed message in place all the same, a ledger keeps sending its stub, and every use
// of the original fails.
const catalogRequest = { action: "list", offset: 0, limit: 20 };
/** A ledger that verified a branch, then `change` applied in place to the message of an archived call whose stub is in place; a scan throws `refusal`. */
function changedAfterVerification(change, refusal) {
  const { manager, third } = eventfulBranch();
  const branch = manager.getBranch();
  const ledger = new ArchiveLedger();
  const catalog = recallArchiveWith(ledger, branch, catalogRequest);
  const item = catalog.items.find((candidate) => candidate.entryId === third.input);
  assert.equal(item.active, true);
  change(manager.getEntry(third.input).message);
  assert.throws(() => recallArchive(branch, catalogRequest), refusal, "a scan without a ledger refuses at once");
  assert.deepEqual(recallArchiveWith(ledger, branch, catalogRequest), catalog, "the ledger still lists it");
  return { ledger, branch, item, projection: projectionOf(branch) };
}
const usesOfAnOriginal = {
  read: ({ ledger, branch, item }) => recallArchiveWith(ledger, branch, { action: "read", entryId: item.entryId, sha256: item.sha256, offset: 0, limit: 100 }),
  find: ({ ledger, branch }) => recallArchiveWith(ledger, branch, { action: "find", query: "said", offset: 0, limit: 8 }),
  "restore in a request": ({ ledger, branch, projection }) => restoreRequestWith(ledger, branch, projection.map((projected) => projected.messages[0])),
  "restore at a boundary": ({ ledger, branch, projection }) => restoreArchiveWith(ledger, branch, projection),
};
test("a message changed in place after it was hashed is refused whenever its original is used, not in advance", () => {
  for (const [name, use] of Object.entries(usesOfAnOriginal)) {
    const fixture = changedAfterVerification((message) => { message.content[0].arguments.command += " changed"; }, /changed/);
    assert.throws(() => use(fixture), /changed/, name);
    assert.deepEqual(outcome(() => recallArchiveWith(fixture.ledger, fixture.branch, catalogRequest)), outcome(() => recallArchive(fixture.branch, catalogRequest)),
      `after a refused ${name} the ledger has forgotten what it verified`);
  }
});

test("an original that can no longer be serialised is refused at its next use, and everything is checked again after it", () => {
  for (const [name, use] of Object.entries(usesOfAnOriginal)) {
    const fixture = changedAfterVerification((message) => { message.content[0].cycle = message.content[0]; }, TypeError);
    assert.throws(() => use(fixture), TypeError, name);
    const scanned = outcome(() => recallArchive(fixture.branch, catalogRequest));
    assert.ok("error" in scanned);
    assert.deepEqual(outcome(() => recallArchiveWith(fixture.ledger, fixture.branch, catalogRequest)), scanned, `after a failed ${name} the ledger has forgotten what it verified`);
  }
});
