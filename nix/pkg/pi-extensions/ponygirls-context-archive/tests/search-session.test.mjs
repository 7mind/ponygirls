// The index in a session: when it is filled, what happens when it fails, and what the handlers of a request do with
// it. One extension instance on a session manager, as pi binds it; the engine is the real one, watched.
import assert from "node:assert/strict";
import test from "node:test";
import { chmodSync, existsSync, mkdirSync, mkdtempSync, rmSync, statSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { SessionManager } from "@earendil-works/pi-coding-agent";
import { recallArchive } from "../src/archive.ts";
import { SEARCH_DIRECTORY_SUFFIX } from "../src/search.ts";
import { apply, LARGE_PAYLOAD_CHARS, manifests, recentTurns, toolGroup } from "./fixtures.mjs";
import { archivesASlice, documentsIn, instance, steppingClock, watchedPorts } from "./search-fixtures.mjs";
import { hashesDuring, hashesIn, workIn } from "./work-count.mjs";

const GROUPS = 12;
/** Old tool calls with large results, every fourth with a large command too, and recent turns after them. */
function history(manager) {
  manager.appendMessage({ role: "user", content: "fixture", timestamp: 1 });
  for (let at = 0; at < GROUPS; at++) toolGroup(manager, `call-${at}`, at % 4 === 0 ? LARGE_PAYLOAD_CHARS : 0);
  recentTurns(manager);
}
/** Boundaries of an instance until it archives no more; returns the number of archives of the branch. */
function archiveEverything(extension, manager) {
  for (let drafts = extension.turnEnd(); drafts !== undefined; drafts = extension.turnEnd()) apply(manager, drafts.entries);
  return manifests(manager.getBranch()).length;
}
/** Archives everything through an instance of its own, which leaves. */
function archiveAll(manager) {
  const earlier = instance(manager, watchedPorts(steppingClock(0)).ports);
  const archived = archiveEverything(earlier, manager);
  earlier.shutdown();
  return archived;
}
/** A session in memory whose archives an earlier extension instance made: this instance's index holds none of them. */
function oldSession() {
  const manager = SessionManager.inMemory();
  history(manager);
  return { manager, archived: archiveAll(manager) };
}
/** A session with a file in a directory of its own. */
function fileSession(t) {
  const dir = mkdtempSync(join(tmpdir(), "context-archive-search-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const manager = SessionManager.create(dir, dir);
  history(manager);
  return { dir, manager, directory: `${manager.getSessionFile()}${SEARCH_DIRECTORY_SUFFIX}` };
}
const find = (query) => ({ action: "find", query, offset: 0, limit: 8 });
const words = (query) => ({ action: "find", mode: "words", query, offset: 0, limit: 8 });
const ABSENT = "no such text in any archive";
/** What the tool answers without an index, for the same request. */
const scanned = (manager, request) => recallArchive(manager.getBranch(), { offset: 0, ...request });
/** That list, read and a literal find answer as the scan does, for a literal that occurs and one that does not. */
async function answersAsTheScan(extension, manager) {
  const list = await extension.recall({ action: "list", limit: 20 });
  assert.deepEqual(list, scanned(manager, { action: "list", limit: 20 }));
  const read = { action: "read", entryId: list.items[0].entryId, sha256: list.items[0].sha256, limit: 500 };
  assert.deepEqual(await extension.recall(read), scanned(manager, read));
  for (const query of ["call-3 said", ABSENT]) assert.deepEqual(await extension.recall(find(query)), scanned(manager, find(query)), query);
  assert.equal((await extension.recall(find("call-3 said"))).matches.length, 1);
}

test("a batch is indexed at the boundary that archives it, from the serialised form its manifest was made of", async () => {
  const manager = SessionManager.inMemory();
  history(manager);
  const watch = watchedPorts(steppingClock(0));
  const extension = instance(manager, watch.ports);
  extension.request();
  const planned = hashesIn(extension.turnEnd);
  const batch = manifests(planned.value.entries).length;
  const results = manifests(planned.value.entries).filter((entry) => entry.data.selection.kind === "result").length;
  assert.ok(results >= 2 && batch > results, `${batch} manifests, ${results} of results`);
  assert.equal(planned.hashes, batch, "each original is hashed once: for its manifest, and the index takes what was hashed");
  assert.equal(watch.indices[0].counts().documents, batch, "one document for each archived result and command, before the batch is in the session");
  apply(manager, planned.value.entries);
  // No boundary since: the find reads nothing, and words reach every archive.
  const absent = await hashesDuring(() => extension.recall(find(ABSENT)));
  assert.deepEqual([absent.hashes, absent.value.matches], [0, []]);
  const ranked = await extension.recall(words("said call"));
  assert.deepEqual([ranked.unindexed, ranked.total], [0, results], "every archived result says so in its first chunk");
  assert.match(await extension.status(), new RegExp(`\\nSearch index: ${batch} archives indexed by this session \\(in memory\\)\\.$`));
  // The next boundaries archive what is left, and hash nothing but the new originals.
  for (let next = hashesIn(extension.turnEnd); next.value !== undefined; next = hashesIn(extension.beforeSettle)) {
    assert.equal(next.hashes, manifests(next.value.entries).length);
    apply(manager, next.value.entries);
  }
  const puts = watch.calls.put;
  assert.equal(puts, manifests(manager.getBranch()).length);
  assert.deepEqual([hashesIn(extension.turnEnd).hashes, hashesIn(extension.beforeSettle).hashes, watch.calls.put], [0, 0, puts], "nothing is left for a later boundary");
  assert.equal((await hashesDuring(() => extension.recall(find(ABSENT)))).hashes, 0);
});

test("an old session is filled in slices at later boundaries, each ending at its time budget", async () => {
  const { manager, archived } = oldSession();
  const clock = steppingClock(10), watch = watchedPorts(clock);
  const extension = instance(manager, watch.ports);
  extension.request();
  assert.deepEqual(watch.openings, [], "a request opens no index");
  assert.match(await extension.status(), /\nSearch index: not open\. find reads every archive until a boundary has indexed them\.$/);
  assert.equal((await hashesDuring(() => extension.recall(find(ABSENT)))).hashes, archived, "before the first boundary a find reads every archive");
  assert.equal((await extension.recall(words("said"))).unindexed, archived);

  let indexed = 0;
  const boundaries = [extension.turnEnd, extension.beforeSettle];
  for (const step of [10, 10, 25, 20]) {
    clock.step = step;
    const slice = hashesIn(boundaries[indexed % 2]);
    assert.equal(slice.value, undefined, "nothing new to archive");
    assert.equal(slice.hashes, archivesASlice(step), `a slice with a reading of the clock every ${step} ms`);
    indexed += slice.hashes;
    assert.equal((await extension.recall(words("said"))).unindexed, archived - indexed);
    assert.equal((await hashesDuring(() => extension.recall(find(ABSENT)))).hashes, archived - indexed, "a find reads what is not indexed yet");
    assert.deepEqual(await extension.recall(find("call-3 said")), scanned(manager, find("call-3 said")));
  }
  assert.equal(indexed, 4 + 4 + 1 + 2);
  clock.step = 0;
  assert.equal(hashesIn(extension.turnEnd).hashes, archived - indexed, "the rest, with time enough");
  assert.deepEqual([hashesIn(extension.turnEnd).hashes, hashesIn(extension.beforeSettle).hashes], [0, 0]);
  assert.equal((await hashesDuring(() => extension.recall(find(ABSENT)))).hashes, 0);
  assert.deepEqual(watch.openings, [null], "one index, in memory, for a session without a file");
});

test("the index lives in a private directory beside the session file; a session opened again and a fork fill theirs", async (t) => {
  const { manager, directory } = fileSession(t);
  assert.equal(existsSync(directory), false);
  const first = watchedPorts(steppingClock(0));
  const extension = instance(manager, first.ports);
  extension.request();
  assert.equal(existsSync(directory), false, "no index before a boundary");
  const archived = archiveEverything(extension, manager);
  assert.deepEqual(first.openings, [directory]);
  assert.equal(statSync(directory).mode & 0o777, 0o700);
  assert.equal(documentsIn(directory), archived);
  assert.match(await extension.status(), new RegExp(`\\nSearch index: ${archived} archives indexed by this session \\(${directory.replaceAll(".", "\\.")}\\)\\.$`));
  extension.shutdown();

  // Opened again: this instance knows nothing of what the directory holds until a boundary has put the archives again.
  const reopened = SessionManager.open(manager.getSessionFile());
  const second = watchedPorts(steppingClock(0));
  const again = instance(reopened, second.ports);
  again.request();
  assert.equal((await hashesDuring(() => again.recall(find(ABSENT)))).hashes, archived);
  assert.equal(hashesIn(again.turnEnd).hashes, archived, "each original is serialised and hashed to be put");
  assert.deepEqual([second.openings, second.discarded, documentsIn(directory)], [[directory], [], archived], "the same directory with the same documents");
  assert.equal((await hashesDuring(() => again.recall(find(ABSENT)))).hashes, 0);
  assert.equal((await again.recall(words("said call"))).unindexed, 0);
  await answersAsTheScan(again, reopened);
  again.shutdown();

  // A fork is another session file: its index starts empty, beside it.
  const forked = SessionManager.open(reopened.createBranchedSession(reopened.getLeafId()));
  const forkDirectory = `${forked.getSessionFile()}${SEARCH_DIRECTORY_SUFFIX}`;
  assert.notEqual(forkDirectory, directory);
  assert.equal(existsSync(forkDirectory), false);
  const forkClock = steppingClock(10), third = watchedPorts(forkClock);
  const fork = instance(forked, third.ports);
  fork.request();
  fork.turnEnd();
  assert.equal(documentsIn(forkDirectory), archivesASlice(10), "the first slice");
  forkClock.step = 0;
  await answersAsTheScan(fork, forked);
  fork.beforeSettle(); fork.turnEnd();
  assert.equal(documentsIn(forkDirectory), archived);
  assert.equal((await hashesDuring(() => fork.recall(find(ABSENT)))).hashes, 0);
  assert.equal(documentsIn(directory), archived, "the parent's index is not touched");
  fork.shutdown();
});

test("an index that cannot be opened: archiving, list, read and a literal find are as without one, words is refused, the status names the reason", async (t) => {
  const { manager, directory } = fileSession(t);
  const watch = watchedPorts(steppingClock(0));
  watch.failure = (name) => name === "open" ? new Error("ENOSPC: no space left on device") : null;
  const extension = instance(manager, watch.ports);
  extension.request();
  const planned = extension.turnEnd();
  assert.ok(manifests(planned.entries).length > 0, "the boundary archives its batch");
  apply(manager, planned.entries);
  // The first failure removes the index and opens an empty one in its place, once; that one fails too.
  assert.deepEqual([watch.openings, watch.discarded], [[directory, directory], [directory]]);
  extension.request();
  assert.equal(archiveEverything(extension, manager), GROUPS + GROUPS / 4, "every result and every large command, as with an index");
  await answersAsTheScan(extension, manager);
  await assert.rejects(extension.recall(words("said")), /Context archive word search is unavailable: the search index failed \(Error: ENOSPC: no space left on device\)\. Use a literal find\./);
  await assert.rejects(extension.recall(words("said")), /ENOSPC/);
  extension.turnEnd();
  assert.deepEqual([watch.openings.length, watch.discarded.length], [2, 1], "nothing is tried again");
  assert.match(await extension.status(), /\nSearch index: failed \(Error: ENOSPC: no space left on device\); replaced once by an empty one after a failure \(Error: ENOSPC: no space left on device\)\. find reads every archive; mode words is refused\.$/);
  assert.deepEqual([extension.aborts(), extension.notifications.filter(({ level }) => level === "error")], [0, []], "the session is told of no error");
});

test("an index that fails in the middle of a call is replaced by an empty one once and filled again; a second failure leaves the scan", async () => {
  const { manager, archived } = oldSession();
  const watch = watchedPorts(steppingClock(0));
  const extension = instance(manager, watch.ports);
  extension.request(); extension.turnEnd();
  assert.equal((await hashesDuring(() => extension.recall(find(ABSENT)))).hashes, 0, "indexed");

  watch.failure = (name) => name === "literalCandidates" ? new Error("database disk image is malformed") : null;
  await answersAsTheScan(extension, manager);
  assert.equal(watch.calls.literalCandidates, 2, "asked once more, and not again after it failed");
  assert.match(await extension.status(), /\nSearch index: not open; replaced once by an empty one after a failure \(Error: database disk image is malformed\)\. find reads every archive until a boundary has indexed them\.$/);
  assert.equal((await extension.recall(words("said"))).unindexed, archived, "the empty index holds nothing yet, and says so");

  // The next boundary fills the empty index.
  watch.failure = () => null;
  assert.equal(hashesIn(extension.turnEnd).hashes, archived, "filled again");
  assert.equal((await hashesDuring(() => extension.recall(find(ABSENT)))).hashes, 0);
  assert.equal((await extension.recall(words("said call"))).unindexed, 0);
  assert.equal(watch.openings.length, 2, "the first index, and the empty one that the words call opened");

  watch.failure = (name) => name === "words" ? new Error("disk I/O error") : null;
  await assert.rejects(extension.recall(words("said")), /word search is unavailable: the search index failed \(Error: disk I\/O error\)/);
  watch.failure = () => null;
  await assert.rejects(extension.recall(words("said")), /word search is unavailable: the search index failed \(Error: disk I\/O error\)/, "the index is not opened again");
  await answersAsTheScan(extension, manager);
  assert.equal((await hashesDuring(() => extension.recall(find(ABSENT)))).hashes, archived, "by the scan");
  assert.deepEqual([extension.turnEnd(), extension.beforeSettle(), watch.openings.length], [undefined, undefined, 2]);
  assert.match(await extension.status(), /\nSearch index: failed \(Error: disk I\/O error\); replaced once by an empty one after a failure \(Error: database disk image is malformed\)\./);
  assert.deepEqual([extension.aborts(), extension.notifications.filter(({ level }) => level === "error")], [0, []]);
});

test("an index that fails while a boundary writes its batch does not reach the boundary", async () => {
  const manager = SessionManager.inMemory();
  history(manager);
  const watch = watchedPorts(steppingClock(0));
  let puts = 0;
  watch.failure = (name) => name === "put" && ++puts === 3 ? new Error("database or disk is full") : null;
  const extension = instance(manager, watch.ports);
  extension.request();
  const planned = extension.turnEnd();
  assert.ok(manifests(planned.entries).length > 3, "the batch is archived all the same");
  apply(manager, planned.entries);
  assert.match(await extension.status(), /Search index: not open; replaced once by an empty one after a failure \(Error: database or disk is full\)/);
  await answersAsTheScan(extension, manager);
  extension.request();
  const archived = archiveEverything(extension, manager);
  assert.match(await extension.status(), new RegExp(`Search index: ${archived} archives indexed by this session \\(in memory\\); replaced once`));
  assert.equal((await hashesDuring(() => extension.recall(find(ABSENT)))).hashes, 0, "the empty index was filled at the next boundaries");
  assert.deepEqual([extension.aborts(), extension.notifications.filter(({ level }) => level === "error")], [0, []]);
});

test("a damaged index file is replaced by an empty index once and filled; a directory that is not private is left as it is", async (t) => {
  const damaged = fileSession(t);
  archiveAll(damaged.manager);
  const archived = manifests(damaged.manager.getBranch()).length;
  // The engine keeps its database in this file of the directory.
  const database = join(damaged.directory, "index.sqlite");
  assert.equal(existsSync(database), true);
  rmSync(damaged.directory, { recursive: true });
  mkdirSync(damaged.directory, { mode: 0o700 });
  writeFileSync(database, "not a database of SQLite, though it stands where one is expected ".repeat(64));
  const watch = watchedPorts(steppingClock(0));
  const extension = instance(SessionManager.open(damaged.manager.getSessionFile()), watch.ports);
  extension.request(); extension.turnEnd();
  assert.deepEqual([watch.openings, watch.discarded], [[damaged.directory, damaged.directory], [damaged.directory]]);
  assert.match(await extension.status(), new RegExp(`\\nSearch index: ${archived} archives indexed by this session \\(.*\\); replaced once by an empty one after a failure \\(.*not a database.*\\)\\.$`));
  assert.equal(documentsIn(damaged.directory), archived);
  assert.equal((await hashesDuring(() => extension.recall(find(ABSENT)))).hashes, 0);
  assert.equal((await extension.recall(words("said"))).unindexed, 0);
  extension.shutdown();

  const open = fileSession(t);
  archiveAll(open.manager);
  chmodSync(open.directory, 0o755);
  const refused = watchedPorts(steppingClock(0));
  const reopened = SessionManager.open(open.manager.getSessionFile());
  const other = instance(reopened, refused.ports);
  other.request(); other.turnEnd(); other.beforeSettle();
  assert.deepEqual([refused.openings, refused.discarded], [[open.directory], []], "refused once, and not removed");
  assert.equal(statSync(open.directory).mode & 0o777, 0o755);
  assert.equal(existsSync(join(open.directory, "index.sqlite")), true);
  await answersAsTheScan(other, reopened);
  await assert.rejects(other.recall(words("said")), /word search is unavailable: the search index failed \(IndexDirectoryNotPrivate: the search index directory is not private \(accessible-to-others\)/);
  assert.match(await other.status(), /\nSearch index: failed \(IndexDirectoryNotPrivate: .*\)\. find reads every archive; mode words is refused\.$/);
  assert.deepEqual([other.aborts(), other.notifications.filter(({ level }) => level === "error")], [0, []]);
});

test("the handlers before a model request do no index work, whether the index is absent, full or failed", async () => {
  const { manager } = oldSession();
  const watch = watchedPorts(steppingClock(0));
  const extension = instance(manager, watch.ports);
  extension.request();
  const request = () => {
    const calls = watch.callCount(), openings = watch.openings.length;
    const { value, ...work } = workIn(extension.request);
    return { ...work, indexCalls: watch.callCount() - calls, openings: watch.openings.length - openings };
  };
  const absent = request();
  assert.deepEqual(absent, { hashes: 0, serialisations: absent.serialisations, copies: absent.copies, indexCalls: 0, openings: 0 });
  extension.turnEnd();
  assert.ok(watch.calls.put > 0, "the index is filled");
  assert.deepEqual(request(), absent, "with a full index");
  watch.failure = () => new Error("disk I/O error");
  await assert.rejects(extension.recall(words("said")), /unavailable/);
  await assert.rejects(extension.recall(words("said")), /unavailable/);
  assert.match(await extension.status(), /Search index: failed/);
  assert.deepEqual(request(), absent, "with a failed index");
});
