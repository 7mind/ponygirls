// A literal find through the index answers what the scan answers: over generated branches and queries, page by page,
// whatever part of the branch the index holds. And it reads fewer originals: counted, never timed.
import assert from "node:assert/strict";
import test from "node:test";
import { SessionManager } from "@earendil-works/pi-coding-agent";
import { ArchiveLedger, MAX_FIND_ITEMS, MAX_FIND_QUERY_CHARS, archivesOnBranch, recallArchive, recallArchiveThrough, recallArchiveWith } from "../src/archive.ts";
import { ArchiveSearch } from "../src/search.ts";
import { INPUT_FIELDS, PLANTED, Random, archivedResult, archivesASlice, calls, excerptRead, generatedText, manifest, outcome, result, steppingClock, watchedPorts } from "./search-fixtures.mjs";
import { workIn } from "./work-count.mjs";

const textLength = (random) => random.pick([0, 1, 2, 3, 40, 40, 200, 200, 700]);
/** Longer than a chunk of the word index, whatever its characters. */
const LONG_TEXT_CHARS = 3000;

/**
 * A session of several branches. Results have from none to three texts, answers a command and a written file; some
 * originals repeat an earlier one's texts. Two branches leave a common stem, and each archives the stem's last answer
 * with another selection, so one entry is two archives. An entry of each branch is left without a manifest.
 */
function generatedSession(random) {
  const manager = SessionManager.inMemory();
  const texts = [];
  const text = () => { const made = random.below(5) === 0 && texts.length > 0 ? random.pick(texts) : generatedText(random, textLength(random)); texts.push(made); return made; };
  const archive = () => {
    if (random.below(3) === 0) {
      const id = manager.appendMessage(calls(text(), text()));
      manifest(manager, id, { kind: "inputs", fields: random.below(2) === 0 ? INPUT_FIELDS : [random.pick(INPUT_FIELDS)] });
    } else {
      archivedResult(manager, ...Array.from({ length: random.below(4) }, text));
    }
  };
  manager.appendMessage({ role: "user", content: "needle in a prompt, which no find searches", timestamp: 1 });
  for (let count = 3 + random.below(4); count > 0; count--) archive();
  const long = generatedText(random, LONG_TEXT_CHARS);
  texts.push(long);
  archivedResult(manager, long);
  const shared = manager.appendMessage(calls(text(), text()));
  const stem = manager.getLeafId();
  const leaves = [];
  for (const fields of [INPUT_FIELDS, [INPUT_FIELDS[1]]]) {
    manager.branch(stem);
    manifest(manager, shared, { kind: "inputs", fields });
    for (let count = 2 + random.below(5); count > 0; count--) archive();
    manager.appendMessage(result(`needle ${text()}`));
    leaves.push(manager.getLeafId());
  }
  return { branches: leaves.map((leaf) => manager.getBranch(leaf)), texts };
}

/** Queries that occur, that do not, that are too short for the index, that span what JSON escapes, and that are refused. */
function generatedQueries(random, texts) {
  const queries = [...PLANTED, "absent-from-every-text", "zzq", "a", "\n", '"', "\\", "ab", "\ud800", "😀", "  ", "", "q".repeat(MAX_FIND_QUERY_CHARS + 1)];
  const nonEmpty = texts.filter((text) => text.length > 0);
  for (let count = 0; count < 30; count++) {
    const text = random.pick(nonEmpty);
    const at = random.below(text.length);
    queries.push(text.slice(at, at + random.pick([3, 4, 5, 7, 12, 30, MAX_FIND_QUERY_CHARS])));
  }
  // A passage around a character that JSON escapes, where a text has one.
  for (const text of nonEmpty) {
    const at = text.search(/["\\\u0000-\u001f]/);
    if (at >= 0) queries.push(text.slice(Math.max(0, at - 2), at + 3));
  }
  // A passage that occurs nowhere, though each of its halves does.
  for (let count = 0; count < 5; count++) queries.push(random.pick(nonEmpty).slice(0, 4) + random.pick(nonEmpty).slice(-4));
  return [...new Set(queries)];
}

/** Every page of a find from the first to exhaustion, and one beyond; each is a value or the error thrown. */
function pagesOf(find, query, limit) {
  const pages = [];
  for (let offset = 0; offset !== null;) {
    const page = outcome(() => find({ action: "find", query, offset, limit }));
    pages.push(page);
    offset = page.value === undefined ? null : page.value.nextOffset;
  }
  pages.push(outcome(() => find({ action: "find", mode: "literal", query, offset: 1_000_000, limit })));
  return pages;
}

test("a literal find through the index answers what the scan answers, with the index empty, part filled and full", () => {
  let pagesCompared = 0, matchesCompared = 0, archivesLeftUnread = 0;
  for (const seed of [1, 2, 3, 4]) {
    const random = new Random(seed);
    const { branches, texts } = generatedSession(random);
    const queries = generatedQueries(random, texts);
    const clock = steppingClock(8);
    const watch = watchedPorts(clock);
    const search = new ArchiveSearch(watch.ports).at(null);
    const ledger = new ArchiveLedger();
    const compare = (stage) => {
      // Paging to exhaustion costs the square of the occurrences. Every query is paged with the largest page; one of
      // three characters or more, which the index can narrow, also with a small one: 1 and 3 in turn.
      for (const [at, branch] of branches.entries()) for (const [number, query] of queries.entries()) for (const limit of query.length < 3 ? [MAX_FIND_ITEMS] : [MAX_FIND_ITEMS, number % 2 === 0 ? 1 : 3]) {
        const scanned = workIn(() => pagesOf((request) => recallArchive(branch, request), query, limit));
        const indexed = workIn(() => pagesOf((request) => recallArchiveThrough(ledger, search, branch, request), query, limit));
        assert.deepEqual(indexed.value, scanned.value, `seed ${seed}, branch ${at}, ${stage}, limit ${limit}, query ${JSON.stringify(query)}`);
        pagesCompared += scanned.value.length;
        matchesCompared += scanned.value.reduce((sum, page) => sum + (page.value === undefined ? 0 : page.value.matches.length), 0);
        archivesLeftUnread += Math.max(0, scanned.hashes - indexed.hashes);
      }
    };
    compare("no index opened");
    // Slices of six archives, on the first branch until it is held, then on the second: the second is part filled meanwhile.
    for (const branch of branches) {
      const archives = archivesOnBranch(branch, ledger);
      for (let slices = Math.ceil(archives.length / archivesASlice(clock.step)); slices > 0; slices--) {
        search.fill([], archives);
        compare(`index of ${watch.indices[0].counts().documents} documents`);
      }
    }
    assert.deepEqual(watch.discarded, [], "the index never failed");
    // Full: nothing is left for a slice to do, and a literal that occurs nowhere reads no original of either branch.
    for (const branch of branches) {
      const before = watch.callCount();
      search.fill([], archivesOnBranch(branch, ledger));
      assert.equal(watch.callCount(), before);
      assert.equal(workIn(() => recallArchiveThrough(ledger, search, branch, { action: "find", query: "absent-from-every-text", offset: 0, limit: 4 })).hashes, 0);
    }
    search.close();
  }
  // The generated cases are of the kinds they are meant to be.
  assert.ok(pagesCompared > 10_000 && matchesCompared > 30_000, `${pagesCompared} pages, ${matchesCompared} matches`);
  assert.ok(archivesLeftUnread > 100_000, `${archivesLeftUnread} originals the scan read and the index did not`);
});

test("an excerpt found through the index is read back with its coordinates", () => {
  const manager = SessionManager.inMemory();
  for (let at = 0; at < 6; at++) archivedResult(manager, `filler ${at}\n`.repeat(50), at === 4 ? 'before "quoted\\path"\n\t🎯 TARGET-482 🎯 after' : "nothing here");
  const branch = manager.getBranch(), ledger = new ArchiveLedger();
  const search = new ArchiveSearch(watchedPorts(steppingClock(0)).ports).at(null);
  search.fill([], archivesOnBranch(branch, ledger));
  const { matches } = recallArchiveThrough(ledger, search, branch, { action: "find", query: "TARGET-482", offset: 0, limit: 4 });
  assert.equal(matches.length, 1);
  assert.equal(excerptRead(branch, matches[0]), matches[0].excerpt);
  assert.match(matches[0].excerpt, /"quoted\\path"\n\t🎯 TARGET-482 🎯 after$/);
});

/** Many archived results, one of which holds `RARE`; every one holds `COMMON`. */
const RARE = "RARE-OBSERVATION-7731", COMMON = "common line";
function manyArchives(count) {
  const manager = SessionManager.inMemory();
  for (let at = 0; at < count; at++) archivedResult(manager, `${COMMON} ${at}\nnothing of note\n`.repeat(20) + (at === 11 ? RARE : ""));
  return manager.getBranch();
}

test("with the branch indexed, a literal that occurs nowhere reads no original, and one that occurs in one archive reads that one", () => {
  const count = 40, branch = manyArchives(count), ledger = new ArchiveLedger();
  const watch = watchedPorts(steppingClock(0));
  const search = new ArchiveSearch(watch.ports).at(null);
  recallArchiveWith(ledger, branch, { action: "list", offset: 0, limit: 1 });
  const find = (index, query) => {
    const callsBefore = watch.callCount();
    const { value, ...work } = workIn(() => index === null
      ? recallArchiveWith(ledger, branch, { action: "find", query, offset: 0, limit: 4 })
      : recallArchiveThrough(ledger, index, branch, { action: "find", query, offset: 0, limit: 4 }));
    return { work: { ...work, indexCalls: watch.callCount() - callsBefore }, value };
  };
  const absent = "ABSENT-OBSERVATION";
  const scanAbsent = find(null, absent), scanRare = find(null, RARE);
  assert.deepEqual(scanAbsent.work, { hashes: count, serialisations: count, copies: 0, indexCalls: 0 }, "the scan serialises and hashes every original");
  // For an excerpt the scan serialises three more strings: the prefix of its field, the text before it, and the excerpt.
  assert.deepEqual(scanRare.work, { hashes: count, serialisations: count + 3, copies: 0, indexCalls: 0 });

  // An index that holds nothing of the branch changes nothing, and is not even asked.
  assert.deepEqual(find(search, absent), scanAbsent);
  search.fill([], archivesOnBranch(branch, ledger));
  assert.equal(watch.indices[0].counts().documents, count);

  const indexedAbsent = find(search, absent), indexedRare = find(search, RARE);
  assert.deepEqual([indexedAbsent.value, indexedRare.value], [scanAbsent.value, scanRare.value]);
  assert.equal(indexedRare.value.matches.length, 1);
  // The one serialisation left is the list of the branch's document keys, which the engine makes for its one statement.
  assert.deepEqual(indexedAbsent.work, { hashes: 0, serialisations: 1, copies: 0, indexCalls: 1 }, "no original is serialised or hashed");
  assert.deepEqual(indexedRare.work, { hashes: 1, serialisations: 1 + 1 + 3, copies: 0, indexCalls: 1 }, "the one original that holds the literal");
  // A literal that every archive holds is found in the first ones, as by the scan, and the rest is not read.
  const common = find(search, COMMON);
  assert.deepEqual(common.value, find(null, COMMON).value);
  assert.equal(common.work.hashes, 1);
  // A literal too short for trigrams is not narrowed: every original is read, as by the scan.
  assert.equal(find(search, "zq").work.hashes, count);
  search.close();
});

test("the stated exception: an original changed in place is not noticed by a find that need not read it", () => {
  const branch = manyArchives(12), ledger = new ArchiveLedger(), scanLedger = new ArchiveLedger();
  const search = new ArchiveSearch(watchedPorts(steppingClock(0)).ports).at(null);
  search.fill([], archivesOnBranch(branch, ledger));
  recallArchiveWith(scanLedger, branch, { action: "list", offset: 0, limit: 1 });
  const { items } = recallArchiveThrough(ledger, search, branch, { action: "list", offset: 0, limit: 20 });
  const changed = branch.filter((entry) => entry.type === "message")[3];
  changed.message.content[0].text += " changed after it was archived and indexed";
  const find = (query) => ({ action: "find", query, offset: 0, limit: 8 });
  // The scan reads every original and refuses the changed one, whatever is looked for.
  assert.throws(() => recallArchiveWith(scanLedger, branch, find("ABSENT-OBSERVATION")), /Context archive original changed/);
  // The index names the archives that can hold the literal: the changed one is not among them, and is not read.
  assert.deepEqual(recallArchiveThrough(ledger, search, branch, find("ABSENT-OBSERVATION")).matches, []);
  assert.equal(recallArchiveThrough(ledger, search, branch, find(RARE)).matches.length, 1);
  // Whatever hands the changed original's content out still hashes it at that moment, and refuses.
  assert.throws(() => recallArchiveThrough(ledger, search, branch, find(`${COMMON} 3`)), /Context archive original changed/);
  assert.throws(() => recallArchiveThrough(ledger, search, branch, { action: "read", entryId: changed.id, sha256: items[3].sha256, offset: 0, limit: 100 }), /missing, changed, or duplicated/, "the ledger has forgotten what it verified");
  search.close();
});

test("an archive that the index cannot hold stays with the scan: an entry id SQLite cannot store, a text part without a string", () => {
  const manager = SessionManager.inMemory();
  archivedResult(manager, "indexed needle");
  const strange = archivedResult(manager, "needle under a strange id");
  archivedResult(manager, "needle beside a part without a text");
  const [first, firstManifest, second, secondManifest, third] = structuredClone(manager.getBranch());
  // An id with an unpaired surrogate, as a damaged journal could hold it.
  const id = `${strange}\ud800`;
  const renamed = [first, firstManifest, { ...second, id }, { ...secondManifest, data: { ...secondManifest.data, entryId: id } }];
  // A text part whose text is a number: the scan fails on it, and so must a find through the index.
  third.message.content.push({ type: "text", text: 7 });
  const withNumber = [first, firstManifest, third, { type: "custom", customType: secondManifest.customType, id: "m3", parentId: third.id, timestamp: third.timestamp,
    data: { version: 1, entryId: third.id, sha256: manifestDigest(third.message), selection: { kind: "result" } } }];
  for (const branch of [renamed, withNumber]) {
    const ledger = new ArchiveLedger(), watch = watchedPorts(steppingClock(0));
    const search = new ArchiveSearch(watch.ports).at(null);
    search.fill([], archivesOnBranch(branch, ledger));
    search.fill([], archivesOnBranch(branch, ledger));
    assert.equal(watch.indices[0].counts().documents, 1, "the other archive is indexed");
    assert.deepEqual(watch.discarded, [], "such an archive is no failure of the index");
    for (const query of ["needle", "strange", "absent"]) {
      const find = { action: "find", query, offset: 0, limit: 8 };
      assert.deepEqual(outcome(() => recallArchiveThrough(ledger, search, branch, find)), outcome(() => recallArchive(branch, find)), query);
    }
    assert.equal(search.ranked(archivesOnBranch(branch, ledger), "needle", 0, 8).unindexed, 1);
    search.close();
  }
});
test("the index holds an original as it is serialised, not as it stands in memory", () => {
  class Block {
    type = "text"; text = "transient cache";
    toJSON() { return { text: "stored receipt: AX-482", type: this.type }; }
  }
  const manager = SessionManager.inMemory(), message = result();
  message.content.push(new Block());
  manifest(manager, manager.appendMessage(message));
  archivedResult(manager, "another archive");
  const branch = manager.getBranch(), ledger = new ArchiveLedger();
  const search = new ArchiveSearch(watchedPorts(steppingClock(0)).ports).at(null);
  search.fill([], archivesOnBranch(branch, ledger));
  const find = (query) => ({ action: "find", query, offset: 0, limit: 8 });
  for (const query of ["AX-482", "transient cache", "another"]) assert.deepEqual(recallArchiveThrough(ledger, search, branch, find(query)), recallArchive(branch, find(query)), query);
  assert.equal(recallArchiveThrough(ledger, search, branch, find("AX-482")).matches.length, 1);
  const transient = workIn(() => recallArchiveThrough(ledger, search, branch, find("transient cache")));
  assert.deepEqual([transient.value.matches, transient.hashes], [[], 0], "what only the object in memory holds is in no archive, and the index knows");
  search.close();
});

function manifestDigest(message) {
  const manager = SessionManager.inMemory();
  return manifest(manager, manager.appendMessage(message));
}
