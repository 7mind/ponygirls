// The hybrid mode with its switch on: over the engine's real store and graph, with a scripted embedding service.
import assert from "node:assert/strict";
import test from "node:test";
import { chmodSync, mkdtempSync, rmSync, statSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { SessionManager } from "@earendil-works/pi-coding-agent";
import { SEARCH_SETTINGS_FILE, VectorGraphUnavailable } from "@ponygirls/pi-search";
import { ArchiveLedger, archivesOnBranch, recallArchive, recallArchiveHybrid } from "../src/archive.ts";
import { ArchiveHybrid, HYBRID_SWITCH_FILENAME, NO_HYBRID, systemHybrid } from "../src/hybrid.ts";
import { ArchiveSearch, SEARCH_DIRECTORY_SUFFIX, SYSTEM_SEARCH_PORTS } from "../src/search.ts";
import { apply, assistant, manifests, recentTurns } from "./fixtures.mjs";
import { HYBRID_DESCRIPTION, SECOND_MANIFEST, SWITCHED_ON, ScriptedService, conceptVectors, hybridInstance, settled, watchedHybridPorts } from "./hybrid-fixtures.mjs";
import { archivedResult, excerptRead, steppingClock, watchedPorts } from "./search-fixtures.mjs";

const unhandled = [];
process.on("unhandledRejection", (reason) => unhandled.push(reason));
test.afterEach(() => assert.deepEqual(unhandled, [], "no rejection without a handler"));

const NEVER = new AbortController().signal;
const answered = async (run) => { try { return { value: await run() }; } catch (error) { return { error: String(error) }; } };
const hybrid = (query, more = {}) => ({ action: "find", mode: "hybrid", query, ...more });
/** What a session's passages are about. A query of the second words of a concept shares no word with any passage. */
const CONCEPTS = [["coolant", "refrigerant"], ["certificate", "credential"], ["harvest", "crop"]];
const PASSAGES = {
  coolant: "the coolant loop of unit two lost pressure at noon and the pump was restarted",
  certificate: "the certificate of the proxy expires in march and nobody owns the renewal",
  harvest: "the harvest job wrote four thousand rows and then stopped without an error",
  queue: "the queue drained slowly while the workers waited for the lock",
  cache: "the build cache was cleared before the nightly run began",
};
/** A text longer than one chunk of the index: the passage, then lines that say nothing. */
const long = (passage, lines = 160) => `${passage}\n${"a line of no interest to anybody\n".repeat(lines)}`;
/** One bash call and its result, large enough to be archived. */
function toolOutput(manager, name, text) {
  manager.appendMessage(assistant([{ type: "toolCall", id: name, name: "bash", arguments: { command: `run ${name}` } }]));
  return manager.appendMessage({ role: "toolResult", toolCallId: name, toolName: "bash", content: [{ type: "text", text }], isError: false, timestamp: 2 });
}
/** A session in memory whose results are archived already, by manifests of their own; `ids` by the passages' names. */
function archivedSession(names) {
  const manager = SessionManager.inMemory();
  manager.appendMessage({ role: "user", content: "fixture", timestamp: 1 });
  const ids = Object.fromEntries(names.map((name) => [name, archivedResult(manager, long(PASSAGES[name]))]));
  return { manager, ids };
}
/** An instance with the switch on, a scripted service that answers by the concepts, and the watches of its ports. */
function switchedOn(manager) {
  const service = new ScriptedService();
  service.vectorOf = conceptVectors(CONCEPTS);
  const semantic = watchedHybridPorts(service);
  const index = watchedPorts(steppingClock(0));
  return { service, semantic, index, instance: hybridInstance(manager, index.ports, SWITCHED_ON(semantic.ports)) };
}
const embeddedOf = (status) => /\nHybrid search: on; (\d+) of (\d+) passages embedded, (\d+) of them ready to rank/.exec(status);
/** Boundaries, each with the step it starts, until every passage is embedded and the graph holds it. */
async function embedToTheEnd(instance) {
  for (let boundary = 0; boundary < 200; boundary++) {
    instance.request();
    assert.equal(boundary % 2 === 0 ? instance.turnEnd() : instance.beforeSettle(), undefined);
    await settled();
    const counted = embeddedOf(await instance.status());
    if (counted !== null && counted[1] === counted[2] && counted[3] === counted[2] && counted[2] !== "0") return Number(counted[2]);
  }
  throw new Error("the embedding did not come to its end");
}
const errorNotices = (instance) => instance.notifications.filter(({ level }) => level === "error");


test("on, end to end: outputs are archived at boundaries, steps embed them, and hybrid ranks first the passage that the vectors put nearest", async () => {
  const manager = SessionManager.inMemory();
  manager.appendMessage({ role: "user", content: "fixture", timestamp: 1 });
  const ids = Object.fromEntries(["coolant", "certificate", "queue", "cache"].map((name) => [name, toolOutput(manager, name, long(PASSAGES[name]))]));
  recentTurns(manager);
  const { service, semantic, index, instance } = switchedOn(manager);
  const tool = instance.tool();
  assert.equal(tool.description, HYBRID_DESCRIPTION);
  const schema = JSON.parse(JSON.stringify(tool.parameters));
  assert.equal(schema.properties.mode.description, "find: literal (default), words or hybrid");
  assert.equal(schema.properties.query.description, "find (required): the literal, case-sensitive; with mode=words the words; with mode=hybrid a question or description; at most 128 UTF-16 units");
  assert.deepEqual([semantic.serviceAsked, semantic.opened, service.requests], [0, 0, 0], "nothing of the semantic half before the first boundary with an archive");

  // The boundary that archives the batch returns it and has started one step, which asks the service what it serves.
  instance.request();
  const planned = instance.turnEnd();
  assert.equal(manifests(planned.entries).length, 4);
  apply(manager, planned.entries);
  await settled();
  assert.deepEqual([service.asked, service.documentRequests.length], [1, 0]);
  const chunks = index.indices[0].counts().chunks;
  assert.ok(chunks >= 12, `${chunks} chunks`);

  // The manifest is adopted and nothing is embedded: the answer says how much it was made without.
  const question = "refrigerant leak";
  const early = await instance.recall(hybrid(question));
  assert.deepEqual(Object.keys(early).sort(), ["hits", "nextOffset", "pending", "unindexed", "warning"]);
  assert.deepEqual([early.hits, early.pending, early.unindexed, early.nextOffset], [[], chunks, 0, null]);

  assert.equal(await embedToTheEnd(instance), chunks);
  assert.equal(service.documentTexts.length, chunks, "each passage was sent once");
  assert.ok(service.documentRequests.every((texts) => texts.length <= 16));
  const page = await instance.recall(hybrid(question, { limit: 8 }));
  assert.deepEqual([page.pending, page.unindexed], [0, 0]);
  assert.equal(page.hits[0].entryId, ids.coolant, "no passage holds a word of the question: the vectors alone rank");
  assert.equal(page.hits[0].excerpt, long(PASSAGES.coolant).slice(0, 2 * 96), "a passage without an asked word is shown from its start");
  assert.deepEqual(page.hits.map((hit) => hit.score), page.hits.map((hit) => hit.score).sort((a, b) => b - a));
  for (const hit of page.hits) {
    assert.deepEqual(Object.keys(hit).sort(), ["entryId", "excerpt", "readLimit", "readOffset", "score", "sha256"]);
    assert.ok(hit.excerpt.length > 0 && hit.excerpt.length <= 128 + 2 * 96);
    assert.equal(excerptRead(manager.getBranch(), hit), hit.excerpt);
  }
  // A question that shares words with a passage: the excerpt stands around the first of them; pages follow each other.
  const worded = await instance.recall(hybrid("credential renewal", { limit: 1 }));
  assert.equal(worded.hits[0].entryId, ids.certificate);
  assert.match(worded.hits[0].excerpt, /nobody owns the renewal/);
  assert.equal(worded.nextOffset, 1);
  const second = await instance.recall(hybrid("credential renewal", { limit: 1, offset: 1 }));
  assert.notDeepEqual(second.hits[0], worded.hits[0]);
  assert.equal(excerptRead(manager.getBranch(), second.hits[0]), second.hits[0].excerpt);

  // A later batch: the step of the boundary that archives it embeds from originals whose manifests are not in the session yet.
  manager.appendMessage({ role: "user", content: "more", timestamp: 3 });
  // One output is a batch of its own when it is large enough to be worth one.
  const harvest = toolOutput(manager, "harvest", long(PASSAGES.harvest, 700));
  recentTurns(manager);
  instance.request();
  const later = instance.turnEnd();
  assert.equal(manifests(later.entries).length, 1);
  await settled();
  assert.ok(service.documentTexts.some((text) => text.startsWith(PASSAGES.harvest)), "sent before the batch was applied");
  apply(manager, later.entries);
  await embedToTheEnd(instance);
  assert.equal((await instance.recall(hybrid("crop"))).hits[0].entryId, harvest);

  // Whatever hands an original out hashes it at that moment: a changed one is refused, as in the other modes.
  manager.getEntry(ids.coolant).message.content[0].text += " (changed in place)";
  await assert.rejects(instance.recall(hybrid(question)), /Context archive original changed/);
  assert.deepEqual([semantic.serviceAsked, semantic.opened, instance.aborts(), errorNotices(instance)], [1, 1, 0, []]);
  instance.shutdown();
});

test("a boundary does not wait for its step: with a service that never answers it returns, a second boundary starts no second request, and the end of the session aborts the request", async () => {
  for (const end of ["shutdown", "start"]) {
    const { manager } = archivedSession(["coolant", "queue"]);
    const { service, semantic, instance } = switchedOn(manager);
    service.wait();
    instance.request();
    assert.equal(instance.turnEnd(), undefined, "the boundary returned");
    await settled();
    assert.deepEqual([service.asked, service.inFlight], [1, 1], "its step waits for the service");
    instance.request(); instance.beforeSettle(); instance.turnEnd();
    await settled();
    assert.deepEqual([service.requests, service.inFlight, semantic.opened], [1, 1, 1], "one request in flight, and no second one");
    await assert.rejects(instance.recall(hybrid("refrigerant")), /semantic search refused: no manifest is adopted yet/);
    instance[end]();
    await settled();
    assert.deepEqual([service.aborted, service.inFlight], [1, 0], `${end} aborted the request`);
    service.answer();
    await settled();
    assert.deepEqual([service.requests, errorNotices(instance), instance.aborts()], [1, [], 0]);
    if (end === "start") instance.shutdown();
  }
});

test("the end of a session while the settings are still being read leaves nothing behind", async () => {
  const { manager } = archivedSession(["coolant"]);
  const service = new ScriptedService();
  const semantic = watchedHybridPorts(service);
  let configured;
  semantic.ports.service = () => new Promise((resolve) => { configured = resolve; });
  const instance = hybridInstance(manager, watchedPorts(steppingClock(0)).ports, SWITCHED_ON(semantic.ports));
  instance.request(); instance.turnEnd(); instance.beforeSettle();
  instance.shutdown();
  configured(service);
  await settled();
  assert.deepEqual([semantic.opened, service.requests], [0, 0]);
});

test("failure isolation: a service that fails, a semantic half that throws when opened and an addon that cannot load leave archiving, list, read, literal and words as without the switch", async () => {
  const cases = {
    "a service that fails": { arrange: ({ service }) => service.fail("current", { kind: "transport" }, 100),
      refusal: /^Error: Context archive semantic search refused: no manifest is adopted yet: the service could not be asked \(transport\)$/,
      status: /\nHybrid search: on; 0 of \d+ passages embedded, 0 of them ready to rank; the embedding service has not said what it serves; the last request to the embedding service failed \(transport\)\.$/ },
    "a semantic half that throws when opened": { arrange: ({ semantic }) => { semantic.failure = (name) => name === "open" ? new Error("the semantic half is broken") : null; },
      refusal: /^Error: Context archive hybrid search is unavailable: the semantic half is broken\. Use a literal or a words find\.$/,
      status: /\nHybrid search: failed \(the semantic half is broken\); mode hybrid is refused in this session\.$/ },
    "an addon that cannot load": { arrange: ({ semantic }) => { semantic.failure = (name) => name === "open" ? new VectorGraphUnavailable(new Error("no such module")) : null; },
      refusal: /^Error: Context archive hybrid search is unavailable: the USearch addon could not be loaded: no vector graph can be opened\. Use a literal or a words find\.$/,
      status: /\nHybrid search: failed \(the USearch addon could not be loaded: no vector graph can be opened\); mode hybrid is refused in this session\.$/ },
  };
  for (const [name, { arrange, refusal, status }] of Object.entries(cases)) {
    const manager = SessionManager.inMemory();
    manager.appendMessage({ role: "user", content: "fixture", timestamp: 1 });
    for (const passage of ["coolant", "certificate", "queue", "cache"]) toolOutput(manager, passage, long(PASSAGES[passage]));
    recentTurns(manager);
    // The same session, seen by an instance without the switch and by one whose semantic half fails.
    const plain = hybridInstance(manager, watchedPorts(steppingClock(0)).ports, NO_HYBRID);
    const on = switchedOn(manager);
    arrange(on);
    plain.request(); on.instance.request();
    const planned = [plain.turnEnd(), on.instance.turnEnd()];
    assert.equal(manifests(planned[0].entries).length, 4, name);
    assert.deepEqual(planned[1], planned[0], `${name}: the batch`);
    apply(manager, planned[0].entries);
    for (let boundary = 0; boundary < 4; boundary++) {
      await settled();
      assert.deepEqual([on.instance.beforeSettle(), plain.beforeSettle()], [undefined, undefined]);
    }
    const [archive] = manifests(manager.getBranch());
    for (const request of [{ action: "list", limit: 20 }, { action: "read", entryId: archive.data.entryId, sha256: archive.data.sha256, limit: 200 },
      { action: "find", query: "coolant loop" }, { action: "find", query: "no such text" }, { action: "find", mode: "words", query: "nightly cache" }, { action: "find", mode: "words", query: "?!" }]) {
      assert.deepEqual(await answered(() => on.instance.recall(request)), await answered(() => plain.recall(request)), `${name}: ${JSON.stringify(request)}`);
    }
    assert.equal((await on.instance.recall({ action: "find", mode: "words", query: "nightly cache" })).hits.length, 1);
    for (let asked = 0; asked < 2; asked++) assert.match((await answered(() => on.instance.recall(hybrid("refrigerant leak")))).error, refusal, name);
    const text = await on.instance.status();
    assert.match(text, status, name);
    assert.equal(text.split("\n").filter((line) => line.includes("Hybrid search")).length, 1, `${name}: said once`);
    assert.equal(on.semantic.opened, 1, `${name}: the semantic half is opened once and not again`);
    assert.deepEqual([on.instance.aborts(), errorNotices(on.instance), on.service.documentTexts, on.service.queries], [0, [], [], []], name);
    plain.shutdown(); on.instance.shutdown();
    await settled();
  }
});

test("a text index that fails and is replaced by an empty one ends the hybrid mode of the session, and nothing else", async () => {
  const { manager, ids } = archivedSession(["coolant", "queue"]);
  const { service, semantic, index, instance } = switchedOn(manager);
  await embedToTheEnd(instance);
  assert.equal((await instance.recall(hybrid("refrigerant"))).hits[0].entryId, ids.coolant);
  // The index fails in the middle of a literal find: it is removed, and the vectors go with it.
  index.failure = (name) => name === "literalCandidates" ? new Error("database disk image is malformed") : null;
  assert.equal((await instance.recall({ action: "find", query: "coolant loop" })).matches.length, 1);
  index.failure = () => null;
  const requests = service.requests;
  for (let boundary = 0; boundary < 3; boundary++) { instance.request(); assert.equal(instance.turnEnd(), undefined); await settled(); }
  for (let asked = 0; asked < 2; asked++) {
    await assert.rejects(instance.recall(hybrid("refrigerant")), /^Error: Context archive hybrid search is unavailable: the search index was replaced by an empty one\. Use a literal or a words find\.$/);
  }
  assert.match(await instance.status(), /\nHybrid search: failed \(the search index was replaced by an empty one\); mode hybrid is refused in this session\.$/);
  assert.deepEqual([service.requests, semantic.opened, index.openings.length], [requests, 1, 2], "no request to the service, and no second semantic object, over the empty index");
  assert.equal((await instance.recall({ action: "find", mode: "words", query: "coolant" })).hits.length, 1, "the empty text index was filled again");
  assert.deepEqual([instance.aborts(), errorNotices(instance)], [0, []]);
  instance.shutdown();
});

test("scope: a hit is never of an archive that is not on the current branch", async () => {
  const manager = SessionManager.inMemory();
  manager.appendMessage({ role: "user", content: "fixture", timestamp: 1 });
  const shared = archivedResult(manager, long(PASSAGES.queue));
  const stem = manager.getLeafId();
  const coolant = archivedResult(manager, long(PASSAGES.coolant));
  const first = manager.getLeafId();
  const { instance } = switchedOn(manager);
  await embedToTheEnd(instance);
  assert.equal((await instance.recall(hybrid("refrigerant"))).hits[0].entryId, coolant);

  // Another branch from the stem, with an archive of its own; the first branch's passage is embedded and in the graph.
  manager.branch(stem);
  const certificate = archivedResult(manager, long(PASSAGES.certificate));
  await embedToTheEnd(instance);
  for (const question of ["refrigerant", "credential", "the pump was restarted at noon", "workers lock"]) {
    const page = await instance.recall(hybrid(question, { limit: 8 }));
    assert.ok(page.hits.length > 0, question);
    assert.ok(page.hits.every((hit) => hit.entryId === shared || hit.entryId === certificate), `${question}: only this branch's archives`);
    assert.equal(page.pending, 0);
  }
  assert.equal((await instance.recall(hybrid("credential"))).hits[0].entryId, certificate);
  manager.branch(first);
  const back = await instance.recall(hybrid("credential", { limit: 8 }));
  assert.ok(back.hits.every((hit) => hit.entryId === shared || hit.entryId === coolant));
  instance.shutdown();
});

test("only verified text is sent: an original changed after its manifest is unavailable to the engine, also where the change moves no chunk", async () => {
  const { manager, ids } = archivedSession(["coolant", "certificate", "queue"]);
  const { service, instance } = switchedOn(manager);
  instance.request(); instance.turnEnd();
  await settled();
  assert.deepEqual([service.asked, service.documentTexts], [1, []], "the text index is filled and the manifest learnt; no text was sent yet");
  // One word for another of its length: the text cuts into the very chunks the index holds, so only its digest tells it from the archived one.
  const original = manager.getEntry(ids.certificate).message.content[0];
  const changed = original.text.replace("march", "april");
  assert.equal(changed.length, original.text.length);
  assert.notEqual(changed, original.text);
  original.text = changed;
  for (let boundary = 0; boundary < 12; boundary++) { instance.beforeSettle(); await settled(); }
  assert.ok(service.documentTexts.some((text) => text.startsWith(PASSAGES.coolant)) && service.documentTexts.some((text) => text.startsWith(PASSAGES.queue)));
  assert.deepEqual(service.documentTexts.filter((text) => text.includes("april") || text.includes("certificate")), [], "neither the changed text nor the archived one");
  // Every other passage was sent once; those of the changed original, the lines of no interest among them, were not.
  const perArchive = service.documentTexts.length / 2;
  assert.match(await instance.status(), new RegExp(`\\nHybrid search: on; ${2 * perArchive} of ${3 * perArchive} passages embedded, ${2 * perArchive} of them ready to rank; ${perArchive} passages are not of this branch or of an original that verifies\\.$`));
  // The passages that could not be embedded are counted with every answer.
  const page = await instance.recall(hybrid("refrigerant"));
  assert.deepEqual([page.hits[0].entryId, page.pending], [ids.coolant, perArchive]);
  instance.shutdown();
});

test("without an embedding service a hybrid find is refused before the text index is opened, and leaves it as it was", async (t) => {
  const directory = mkdtempSync(join(tmpdir(), "context-archive-hybrid-"));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  writeFileSync(join(directory, HYBRID_SWITCH_FILENAME), '{"version":1,"enabled":true}');
  // A session with a file, archived by an instance that has left; its index directory is then open to others.
  const manager = SessionManager.create(directory, directory);
  manager.appendMessage({ role: "user", content: "fixture", timestamp: 1 });
  archivedResult(manager, long(PASSAGES.coolant));
  manager.appendMessage(assistant([{ type: "text", text: "an answer, so that the session has a file" }]));
  const index = `${manager.getSessionFile()}${SEARCH_DIRECTORY_SUFFIX}`;
  const earlier = hybridInstance(manager, SYSTEM_SEARCH_PORTS, NO_HYBRID);
  earlier.request(); earlier.turnEnd(); earlier.shutdown();
  chmodSync(index, 0o755);

  const resumed = SessionManager.open(manager.getSessionFile());
  const search = watchedPorts(steppingClock(0));
  const instance = hybridInstance(resumed, search.ports, systemHybrid(directory));
  for (let asked = 0; asked < 2; asked++) await assert.rejects(instance.recall(hybrid("refrigerant")), /^Error: Context archive semantic search refused: no embedding service is configured$/);
  assert.deepEqual(search.openings, [], "the text index was not opened for it");
  assert.match(await instance.status(), /\nSearch index: not open\. find reads every archive until a boundary has indexed them\.\nHybrid search: on, but no embedding service is configured; mode hybrid is refused\.$/);
  // The directory is made private again: the next boundary fills the index, and a word find answers from it.
  chmodSync(index, 0o700);
  instance.request(); instance.turnEnd();
  await settled();
  assert.deepEqual(search.openings, [index]);
  assert.equal((await instance.recall({ action: "find", mode: "words", query: "coolant pump" })).hits.length, 1);
  await assert.rejects(instance.recall(hybrid("refrigerant")), /no embedding service is configured$/);
  assert.equal(statSync(index).mode & 0o777, 0o700);
  instance.shutdown();
});

test("the last page of the 100 passages that hybrid ranks is reached with a limit that ends at the hundredth", async () => {
  const manager = SessionManager.inMemory();
  manager.appendMessage({ role: "user", content: "fixture", timestamp: 1 });
  for (let at = 0; at < 40; at++) archivedResult(manager, long(`observation ${at} of the turbine`));
  const { instance } = switchedOn(manager);
  assert.ok(await embedToTheEnd(instance) > 100);
  const seen = [];
  let offset = 0;
  // Pages of eight, which do not divide a hundred: the twelfth ends at 96.
  for (; offset !== null && offset + 8 <= 100;) {
    const page = await instance.recall(hybrid("turbine", { offset, limit: 8 }));
    assert.equal(page.hits.length, 8);
    seen.push(...page.hits);
    offset = page.nextOffset;
  }
  assert.deepEqual([offset, seen.length], [96, 96]);
  // The same limit would end beyond the hundredth: the engine refuses it and says why.
  await assert.rejects(instance.recall(hybrid("turbine", { offset, limit: 8 })), /^Error: Context archive semantic search refused: a page of 8 from 96 does not lie within the best 100 of a leg$/);
  const last = await instance.recall(hybrid("turbine", { offset, limit: 100 - offset }));
  assert.deepEqual([last.hits.length, last.nextOffset], [4, null]);
  seen.push(...last.hits);
  assert.equal(new Set(seen.map((hit) => `${hit.entryId} ${hit.readOffset}`)).size, 100, "a hundred different passages");
  assert.match(instance.tool().description, /It ranks the best 100 passages only: keep offset \+ limit at most 100\./);
  instance.shutdown();
});

test("each refusal reaches the model with its reason: no service configured, faulty settings, held, and the engine's own", async (t) => {
  const directory = mkdtempSync(join(tmpdir(), "context-archive-hybrid-"));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  writeFileSync(join(directory, HYBRID_SWITCH_FILENAME), '{"version":1,"enabled":true}');
  // The extension's own source and ports, on an agent directory: the engine's reader of the settings, and no service to ask.
  const started = () => { const { manager } = archivedSession(["coolant", "queue"]); return hybridInstance(manager, watchedPorts(steppingClock(0)).ports, systemHybrid(directory)); };
  const unconfigured = started();
  assert.equal(unconfigured.tool().description, HYBRID_DESCRIPTION);
  unconfigured.request(); unconfigured.turnEnd();
  await settled();
  for (let asked = 0; asked < 2; asked++) await assert.rejects(unconfigured.recall(hybrid("refrigerant")), /^Error: Context archive semantic search refused: no embedding service is configured$/);
  assert.match(await unconfigured.status(), /\nHybrid search: on, but no embedding service is configured; mode hybrid is refused\.$/);
  assert.equal((await unconfigured.recall({ action: "find", query: "coolant loop" })).matches.length, 1);
  unconfigured.shutdown();

  writeFileSync(join(directory, SEARCH_SETTINGS_FILE), '{"version":1,"embedding":');
  const misconfigured = started();
  misconfigured.request(); misconfigured.turnEnd();
  await settled();
  await assert.rejects(misconfigured.recall(hybrid("refrigerant")), /^Error: Context archive hybrid search is unavailable: the search settings are refused: the file is no JSON in UTF-8\. Use a literal or a words find\.$/);
  assert.match(await misconfigured.status(), /\nHybrid search: failed \(the search settings are refused: the file is no JSON in UTF-8\); mode hybrid is refused in this session\.$/);
  assert.equal((await misconfigured.recall({ action: "find", mode: "words", query: "coolant" })).hits.length, 1);
  assert.deepEqual([misconfigured.aborts(), errorNotices(misconfigured)], [0, []]);
  misconfigured.shutdown();

  // Held: the service answers under another identity than the one adopted. Refused until the next session.
  const { manager } = archivedSession(["coolant", "certificate", "queue"]);
  const { service, instance } = switchedOn(manager);
  instance.request(); instance.turnEnd();
  await settled();
  service.serving = SECOND_MANIFEST;
  instance.beforeSettle();
  await settled();
  const requests = service.requests;
  await assert.rejects(instance.recall(hybrid("refrigerant")), /^Error: Context archive semantic search refused: the embedding service answers under another identity than the adopted one$/);
  for (let boundary = 0; boundary < 3; boundary++) { instance.turnEnd(); await settled(); }
  assert.equal(service.requests, requests, "an object that holds sends nothing more");
  assert.match(await instance.status(), /; held for this session \(another-identity\): mode hybrid is refused\.$/);
  instance.start();
  await embedToTheEnd(instance);
  assert.equal((await instance.recall(hybrid("refrigerant"))).hits.length > 0, true, "the next session adopts what the service serves then");

  // The engine's refusals of a request, and the archive's own.
  await assert.rejects(instance.recall(hybrid("?! ...")), /^Error: Context archive semantic search refused: the word search refuses the query \(no-word\)$/);
  await assert.rejects(instance.recall(hybrid("refrigerant", { offset: 90 })), /^Error: Context archive semantic search refused: the offset 90 is beyond the \d+ ranked chunks$/);
  await assert.rejects(instance.recall(hybrid("refrigerant", { limit: 9 })), /Invalid find arguments/);
  await assert.rejects(instance.recall(hybrid("   ")), /nonblank context archive query/);
  await assert.rejects(instance.recall({ action: "find", mode: "semantic", query: "refrigerant" }), /^Error: find mode must be one of: literal, words, hybrid$/);
  service.fail("query", { kind: "deadline", deadlineMs: 5 }, 1);
  await assert.rejects(instance.recall(hybrid("refrigerant")), /^Error: Context archive semantic search refused: the query could not be embedded \(deadline\)$/);
  assert.equal((await instance.recall(hybrid("refrigerant"))).hits.length > 0, true, "a refusal is no failure of the mode");
  instance.shutdown();
});

test("for a script: the object is made of its ports, one method runs a step and returns the engine's report, and the tool's find answers from it", async () => {
  const { manager, ids } = archivedSession(["coolant", "certificate", "queue", "cache"]);
  const branch = manager.getBranch(), ledger = new ArchiveLedger();
  const search = new ArchiveSearch(watchedPorts(steppingClock(0)).ports).at(null);
  const archives = archivesOnBranch(branch, ledger);
  search.fill([], archives);
  const service = new ScriptedService();
  service.vectorOf = conceptVectors(CONCEPTS);
  const object = new ArchiveHybrid(watchedHybridPorts(service).ports, search);
  const reports = [];
  do { reports.push(await object.step(archives, NEVER)); } while (reports.at(-1).more && reports.length < 100);
  assert.deepEqual(Object.keys(reports[0]).sort(), ["cancelled", "embedded", "more", "nextAttemptAt", "superseded"]);
  assert.deepEqual([reports[0].embedded, reports.at(-1).more], [0, false], "the first step learns the manifest; the last one found nothing left");
  assert.equal(reports.reduce((sum, report) => sum + report.embedded, 0), service.documentTexts.length);
  const answer = await recallArchiveHybrid(ledger, object, branch, hybrid("credential", { offset: 0, limit: 4 }), NEVER);
  assert.deepEqual([answer.hits[0].entryId, answer.pending, answer.unindexed], [ids.certificate, 0, 0]);
  assert.equal(excerptRead(branch, answer.hits[0]), answer.hits[0].excerpt);
  assert.equal(recallArchive(branch, { action: "find", query: "certificate of the proxy", offset: 0, limit: 4 }).matches.length, 1);
  object.release(); search.close();
});
