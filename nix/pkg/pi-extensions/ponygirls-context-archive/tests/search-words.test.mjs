// find with mode words: ranked chunks of archived text, each read back with its coordinates; what is not indexed
// yet is counted; a changed original and a refused request are errors of the call.
import assert from "node:assert/strict";
import test from "node:test";
import { SessionManager } from "@earendil-works/pi-coding-agent";
import { MAX_CHUNK_BYTES } from "@ponygirls/pi-search";
import { ArchiveLedger, MAX_FIND_ITEMS, archivesOnBranch, recallArchive, recallArchiveThrough } from "../src/archive.ts";
import { ArchiveSearch } from "../src/search.ts";
import { INPUT_FIELDS, PLANTED, Random, archivedResult, calls, excerptRead, generatedText, manifest, steppingClock, watchedPorts } from "./search-fixtures.mjs";
import { hashesIn } from "./work-count.mjs";

/** The longest excerpt: a literal query at its longest, with the context on both sides. */
const MAX_EXCERPT_UNITS = 128 + 2 * 96;

/** A branch, and a search that a test fills by slices of `step`'s size (0: whole). */
function searched(manager, step) {
  const branch = manager.getBranch(), ledger = new ArchiveLedger();
  const watch = watchedPorts(steppingClock(step));
  const search = new ArchiveSearch(watch.ports).at(null);
  const fill = () => search.fill([], archivesOnBranch(branch, ledger));
  const words = (query, offset = 0, limit = 4) => recallArchiveThrough(ledger, search, branch, { action: "find", mode: "words", query, offset, limit });
  return { branch, ledger, search, watch, fill, words };
}
/** That a hit is what the contract says: bounded, well formed, and what a read with its coordinates returns. */
function checkHit(branch, hit) {
  assert.deepEqual(Object.keys(hit).sort(), ["entryId", "excerpt", "readLimit", "readOffset", "score", "sha256"]);
  assert.ok(hit.excerpt.length > 0 && hit.excerpt.length <= MAX_EXCERPT_UNITS, `${hit.excerpt.length} units`);
  assert.equal(excerptRead(branch, hit), hit.excerpt);
}

test("words ranks the chunks that hold every word of the query, in any case and order, and a read returns each excerpt", () => {
  const manager = SessionManager.inMemory();
  const escapes = 'path "C:\\logs\\run"\n\tand 🎯 marks; ';
  const texts = {
    twice: `${escapes}the HTTPServer was restarted; after the restart the server answered. ${"filler ".repeat(40)}`,
    once: `${"padding line\n".repeat(30)}${escapes}RESTART of the Server pending`,
    other: "nothing about it: the cache was cleared and the queue drained",
    command: "systemctl restart server.service # by hand",
  };
  const twice = archivedResult(manager, texts.twice);
  const once = archivedResult(manager, texts.other, texts.once);
  const input = manager.appendMessage(calls(texts.command, "a file with no such words"));
  manifest(manager, input, { kind: "inputs", fields: INPUT_FIELDS });
  manager.appendMessage({ role: "toolResult", toolName: "read", toolCallId: "r", isError: false, timestamp: 1, content: [{ type: "text", text: "restart server, but in no archive" }] });
  const f = searched(manager, 0);
  f.fill();

  const page = f.words("server restart", 0, MAX_FIND_ITEMS);
  assert.deepEqual(Object.keys(page).sort(), ["hits", "nextOffset", "total", "unindexed", "warning"]);
  assert.deepEqual([page.total, page.unindexed, page.nextOffset], [3, 0, null]);
  assert.deepEqual(new Set(page.hits.map((hit) => hit.entryId)), new Set([twice, once, input]));
  assert.deepEqual(page.hits.map((hit) => hit.score), page.hits.map((hit) => hit.score).sort((a, b) => b - a), "best first");
  for (const hit of page.hits) {
    checkHit(f.branch, hit);
    assert.match(hit.excerpt, /restart|server/i);
  }
  // The excerpt stands around the first word of the query in the chunk, and the escapes before it are counted.
  const byEntry = new Map(page.hits.map((hit) => [hit.entryId, hit]));
  assert.ok(byEntry.get(twice).excerpt.includes('"C:\\logs\\run"\n\tand 🎯 marks; the HTTPServer was restarted'));
  assert.ok(byEntry.get(once).excerpt.includes("RESTART of the Server pending"));
  assert.ok(byEntry.get(input).excerpt.startsWith("systemctl restart server.service"));
  // A part of a compound is a word of it: HTTPServer holds http and server.
  assert.deepEqual(f.words("http").hits.map((hit) => hit.entryId), [twice]);
  // Every word is required; a word that only an unarchived entry or another text holds finds nothing.
  assert.deepEqual(f.words("restart cache"), { warning: page.warning, hits: [], total: 0, unindexed: 0, nextOffset: null });
  // The literal find is not changed by the mode's existence: it still wants the exact case.
  assert.equal(recallArchiveThrough(f.ledger, f.search, f.branch, { action: "find", query: "server restart", offset: 0, limit: 4 }).matches.length, 0);
  f.search.close();
});

test("the excerpt of a hit stands around the first word or part that the query asks for, as the index cut the chunk", () => {
  const CONTEXT = 96;
  const cases = [
    // A part at the end of a long run: the run begins 300 units before it.
    { text: "a".repeat(300) + "Needle", query: "needle", word: "Needle" },
    // A capital sigma that the letters after the full stop keep from being final: the chunk's fold has the word, the word's own fold has another.
    { text: ".".repeat(150) + "ΟΔΟΣ.Name", query: "οδοσ", word: "ΟΔΟΣ" },
    // A fold longer than the text: each of these capitals folds to two units.
    { text: `${"İ".repeat(120)} then the target follows ${"z ".repeat(200)}`, query: "target", word: "target" },
    // Of two words asked for, the one that stands first, though the query names it last; it is a part of a compound.
    { text: `${"x ".repeat(200)}parseHTTPResponse(${"y ".repeat(200)}`, query: "response http", word: "HTTP" },
    // A word that the fold changes, after a capital that folds to two units, inside a compound.
    { text: `${"- ".repeat(150)}İİ readÉcole ${"- ".repeat(150)}`, query: "école", word: "École" },
  ];
  const manager = SessionManager.inMemory();
  const ids = cases.map(({ text }) => archivedResult(manager, text));
  const f = searched(manager, 0);
  f.fill();
  for (const [number, { text, query, word }] of cases.entries()) {
    const { hits } = f.words(query);
    assert.deepEqual(hits.map((hit) => hit.entryId), [ids[number]], query);
    const at = text.indexOf(word);
    assert.equal(hits[0].excerpt, text.slice(Math.max(0, at - CONTEXT), Math.min(text.length, at + word.length + CONTEXT)), query);
    assert.ok(hits[0].excerpt.includes(word));
    checkHit(f.branch, hits[0]);
  }
  // A cut that would land inside a surrogate pair moves past it, and the word stays in the excerpt.
  const astral = `${"😀".repeat(100)} marker ${"😀".repeat(100)}`;
  const manager2 = SessionManager.inMemory();
  archivedResult(manager2, astral);
  const g = searched(manager2, 0);
  g.fill();
  const [hit] = g.words("marker").hits;
  assert.ok(hit.excerpt.includes(" marker ") && hit.excerpt.isWellFormed());
  assert.equal(hit.excerpt, astral.slice(astral.indexOf("marker") - CONTEXT + 1, astral.indexOf("marker") + "marker".length + CONTEXT - 1));
  checkHit(manager2.getBranch(), hit);
  f.search.close(); g.search.close();
});

test("words pages by hits; a hit in a later chunk of a long text keeps exact coordinates", () => {
  const manager = SessionManager.inMemory();
  const line = (at) => `entry ${at}: "quoted" \\ value 🎯\n`;
  const long = Array.from({ length: 400 }, (_, at) => line(at)).join("") + "the rare marker sits at the end\n";
  assert.ok(Buffer.byteLength(long) > 4 * MAX_CHUNK_BYTES);
  archivedResult(manager, long);
  for (let at = 0; at < 5; at++) archivedResult(manager, `marker number ${at}`);
  const f = searched(manager, 0);
  f.fill();
  const hits = [];
  for (let offset = 0; offset !== null;) {
    const page = f.words("marker", offset, 2);
    assert.equal(page.total, 6);
    assert.ok(page.hits.length <= 2);
    hits.push(...page.hits);
    offset = page.nextOffset;
  }
  assert.equal(hits.length, 6);
  for (const hit of hits) checkHit(f.branch, hit);
  const deep = hits.find((hit) => hit.excerpt.includes("rare marker"));
  assert.ok(deep.readOffset > 4 * MAX_CHUNK_BYTES, "far into the original's JSON");
  // Many chunks of one original are one serialisation and one hash of it.
  const entries = f.words("entry quoted value", 0, MAX_FIND_ITEMS);
  assert.ok(entries.total > 4 && entries.hits.length === Math.min(entries.total, MAX_FIND_ITEMS), `${entries.total} chunks`);
  assert.equal(new Set(entries.hits.map((hit) => hit.entryId)).size, 1);
  assert.equal(hashesIn(() => f.words("entry quoted value", 0, MAX_FIND_ITEMS)).hashes, 1);
  assert.equal(hashesIn(() => f.words("no such word anywhere")).hashes, 0, "without a hit no original is read");
  f.search.close();
});

test("words counts the archives that are not indexed yet, so a partial answer is not taken for a complete one", () => {
  const manager = SessionManager.inMemory();
  const count = 9;
  for (let at = 0; at < count; at++) archivedResult(manager, `observation ${at} of the pump`);
  const f = searched(manager, 10);
  const before = f.words("pump", 0, MAX_FIND_ITEMS);
  assert.deepEqual([before.hits.length, before.total, before.unindexed], [0, 0, count], "nothing is indexed before the first boundary");
  const seen = [];
  for (let slice = 0; slice < 3; slice++) {
    f.fill();
    const page = f.words("pump", 0, MAX_FIND_ITEMS);
    seen.push([page.total, page.unindexed]);
    for (const hit of page.hits) checkHit(f.branch, hit);
  }
  assert.deepEqual(seen, [[4, 5], [8, 1], [9, 0]]);
  // Another branch that leaves after the first manifest: the archives of the first branch are no hits there and are not counted.
  manager.branch(f.branch[1].id);
  archivedResult(manager, "the pump of another branch");
  const sibling = recallArchiveThrough(f.ledger, f.search, manager.getBranch(), { action: "find", mode: "words", query: "pump", offset: 0, limit: 8 });
  assert.deepEqual([sibling.total, sibling.unindexed], [1, 1], "the first archive is shared, the new one is not indexed yet");
  f.search.close();
});

test("a hit whose original has changed is an error of the call, as in read", () => {
  const manager = SessionManager.inMemory();
  archivedResult(manager, "the valve was closed");
  archivedResult(manager, "the gauge was read");
  const f = searched(manager, 0);
  f.fill();
  assert.equal(f.words("valve").hits.length, 1);
  f.branch[0].message.content[0].text += " (changed in place)";
  assert.throws(() => f.words("valve"), /Context archive original changed/);
  f.search.close();
});

test("a request the engine refuses is an error with the reason, and so are the archive's own refusals", () => {
  const manager = SessionManager.inMemory();
  archivedResult(manager, "one archived line");
  const f = searched(manager, 0);
  f.fill();
  assert.throws(() => f.words("?!... --"), /Context archive search refused: the query has no word character/);
  assert.throws(() => f.words("line", 5), /Context archive search refused: the offset 5 is beyond the 1 matching chunks/);
  assert.throws(() => f.words("中".repeat(100)), /Context archive search refused: a word of the query has 300 bytes, above the limit of 255/);
  assert.throws(() => f.words("line", 0, MAX_FIND_ITEMS + 1), /Invalid context archive range \(limit 1\.\.8\)/);
  assert.throws(() => f.words("  "), /nonblank context archive query/);
  assert.throws(() => f.words("w".repeat(129)), /nonblank context archive query/);
  assert.throws(() => recallArchiveThrough(f.ledger, f.search, f.branch, { action: "find", mode: "fuzzy", query: "line", offset: 0, limit: 4 }), /find mode "literal" or "words"/);
  assert.deepEqual(f.watch.discarded, [], "a refusal is no failure of the index");
  assert.equal(f.words("line").hits.length, 1);
  // Without an index there is nothing to rank; the scan says so instead of answering with no hit.
  assert.throws(() => recallArchive(f.branch, { action: "find", mode: "words", query: "line", offset: 0, limit: 4 }), /word search needs the search index/);
  f.search.close();
});

test("over generated texts with what JSON escapes, code points above U+FFFF and unpaired surrogates, every hit is read back with its coordinates", () => {
  let hits = 0;
  for (const seed of [11, 12]) {
    const random = new Random(seed), manager = SessionManager.inMemory();
    for (let count = 0; count < 12; count++) archivedResult(manager, ...Array.from({ length: 1 + random.below(3) }, () => generatedText(random, random.pick([30, 300, 3000]))));
    const f = searched(manager, 0);
    f.fill();
    for (const query of [...PLANTED, "needle drawer", "hi say", "abc", "σ", "中文", "xyz needle tab"]) {
      for (let offset = 0; offset !== null;) {
        let page;
        try { page = f.words(query, offset, MAX_FIND_ITEMS); } catch (error) {
          // Of the planted texts one has no word character.
          assert.match(String(error), /no word character/, JSON.stringify(query));
          break;
        }
        for (const hit of page.hits) checkHit(f.branch, hit);
        hits += page.hits.length;
        offset = page.nextOffset;
      }
    }
    f.search.close();
  }
  assert.ok(hits > 300, `${hits} hits`);
});
