// The hybrid switch off: without the switch file the extension is what it was before the hybrid mode existed. The
// tool's texts are compared with the strings of that version, and a whole session with the instance of a
// registration that knows no hybrid mode.
import assert from "node:assert/strict";
import test from "node:test";
import { mkdirSync, mkdtempSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { SessionManager } from "@earendil-works/pi-coding-agent";
import { HYBRID_SWITCH_FILENAME, NO_HYBRID, readHybridSwitch, systemHybrid } from "../src/hybrid.ts";
import { apply, LARGE_PAYLOAD_CHARS, manifests, recentTurns, toolGroup } from "./fixtures.mjs";
import { BASE_DESCRIPTION, BASE_PARAMETERS, ScriptedService, hybridInstance, settled, switchedBy, watchedHybridPorts } from "./hybrid-fixtures.mjs";
import { steppingClock, watchedPorts } from "./search-fixtures.mjs";

/** What a find of an unknown mode is answered with at that commit. */
const BASE_UNKNOWN_MODE = "Error: find mode must be one of: literal, words";

function agentDirectory(t) {
  const directory = mkdtempSync(join(tmpdir(), "context-archive-hybrid-"));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  return directory;
}
function history(manager) {
  manager.appendMessage({ role: "user", content: "fixture", timestamp: 1 });
  for (let at = 0; at < 8; at++) toolGroup(manager, `call-${at}`, at % 4 === 0 ? LARGE_PAYLOAD_CHARS : 0);
  recentTurns(manager);
}
const answered = async (run) => { try { return { value: await run() }; } catch (error) { return { error: String(error) }; } };
const unhandled = [];
process.on("unhandledRejection", (reason) => unhandled.push(reason));

test("without the switch file the tool is registered with the description and the schema of before, and a session is what it was, call for call and answer for answer", async (t) => {
  const manager = SessionManager.inMemory();
  history(manager);
  // The same session, seen by a registration that knows no hybrid mode and by one whose switch file is not there.
  const before = hybridInstance(manager, watchedPorts(steppingClock(0)).ports, NO_HYBRID);
  const service = new ScriptedService();
  const hybrid = watchedHybridPorts(service);
  const after = hybridInstance(manager, watchedPorts(steppingClock(0)).ports, switchedBy(join(agentDirectory(t), HYBRID_SWITCH_FILENAME), hybrid.ports));

  for (const instance of [before, after]) {
    assert.equal(instance.tool().description, BASE_DESCRIPTION);
    assert.equal(JSON.stringify(instance.tool().parameters), BASE_PARAMETERS);
  }
  // Requests and boundaries until nothing is left to archive: each instance plans the same batch, and it is applied once.
  for (let round = 0; ; round++) {
    before.request(); after.request();
    const planned = round % 2 === 0 ? [before.turnEnd(), after.turnEnd()] : [before.beforeSettle(), after.beforeSettle()];
    assert.deepEqual(planned[1], planned[0], `the batch of boundary ${round}`);
    if (planned[0] === undefined) break;
    apply(manager, planned[0].entries);
  }
  const archived = manifests(manager.getBranch());
  assert.ok(archived.length >= 8);
  const requests = [
    { action: "list", limit: 20 },
    { action: "read", entryId: archived[0].data.entryId, sha256: archived[0].data.sha256, limit: 300 },
    { action: "find", query: "call-3 said" }, { action: "find", query: "no such text" }, { action: "find", mode: "literal", query: "said", limit: 8 },
    { action: "find", mode: "words", query: "said call" }, { action: "find", mode: "words", query: "?!" },
    { action: "find", mode: "hybrid", query: "what did the third call say" }, { action: "find", mode: "semantic", query: "said" }, { action: "find", mode: "", query: "said" },
    { action: "find", query: "  " }, { action: "find", query: "said", limit: 9 }, { action: "read", entryId: "none", sha256: "0".repeat(64) },
  ];
  for (const request of requests) assert.deepEqual(await answered(() => after.recall(request)), await answered(() => before.recall(request)), JSON.stringify(request));
  assert.deepEqual(await answered(() => after.recall({ action: "find", mode: "hybrid", query: "what did the third call say" })), { error: BASE_UNKNOWN_MODE });
  assert.equal((await after.recall({ action: "find", mode: "words", query: "said call" })).hits.length, 4);
  assert.equal(await after.status(), await before.status());
  assert.doesNotMatch(await after.status(), /[Hh]ybrid/);
  before.shutdown(); after.shutdown();
  await settled();

  // What each instance asked of pi, registered tools with their texts included; and nothing of the semantic half was touched.
  assert.deepEqual(after.calls, before.calls);
  assert.deepEqual(after.calls.filter(([name]) => name === "registerTool").map(([, , description, parameters]) => [description, parameters]),
    after.calls.filter(([name]) => name === "registerTool").map(() => [BASE_DESCRIPTION, BASE_PARAMETERS]));
  assert.ok(after.calls.some(([name, exposure]) => name === "registerTool" && exposure === "direct"));
  assert.deepEqual([hybrid.serviceAsked, hybrid.opened, service.requests], [0, 0, 0], "no settings read, no semantic object, no request");
  assert.deepEqual(unhandled, []);
});

test("the switch is on only for a file that says so; a file that is there and faulty is off, with its reason in the status text", async (t) => {
  const directory = agentDirectory(t), path = join(directory, HYBRID_SWITCH_FILENAME);
  assert.deepEqual(readHybridSwitch(path), { kind: "off" });
  assert.deepEqual(systemHybrid(directory)(), { kind: "off" }, "the extension's own source, on an agent directory without the file");
  const read = (content) => { writeFileSync(path, content); return readHybridSwitch(path); };
  assert.deepEqual(read('{"version":1,"enabled":true}'), { kind: "on" });
  assert.deepEqual(read('{ "enabled": true, "version": 1 }\n'), { kind: "on" });
  assert.deepEqual(read('{"version":1,"enabled":false}'), { kind: "off" });
  assert.equal(systemHybrid(directory)().kind, "off");
  const faults = { "": /no JSON/, "{": /no JSON/, "true": /no JSON object/, "[1]": /no JSON object/, '{"enabled":true}': /version is not 1/, '{"version":2,"enabled":true}': /version is not 1/,
    '{"version":"1","enabled":true}': /version is not 1/, '{"version":1}': /enabled is no truth value/, '{"version":1,"enabled":"yes"}': /enabled is no truth value/,
    '{"version":1,"enabled":true,"service":"x"}': /a member other than version and enabled/, [`{"version":1,"enabled":true}${" ".repeat(2000)}`]: /larger than 1024 bytes/ };
  for (const [content, reason] of Object.entries(faults)) {
    const answer = read(content);
    assert.equal(answer.kind, "faulty", content.slice(0, 40));
    assert.match(answer.reason, reason);
  }
  rmSync(path); mkdirSync(path);
  assert.deepEqual(readHybridSwitch(path), { kind: "faulty", reason: "it is no regular file" });
  assert.equal(systemHybrid(directory)().kind, "faulty");

  // A link is read through, as Home Manager writes files; a link whose target is gone is there, and is faulty, not absent.
  rmSync(path, { recursive: true });
  const target = join(directory, "target-of-the-switch.json");
  writeFileSync(target, '{"version":1,"enabled":true}');
  symlinkSync(target, path);
  assert.deepEqual(readHybridSwitch(path), { kind: "on" });
  rmSync(target);
  assert.deepEqual(readHybridSwitch(path), { kind: "faulty", reason: "it could not be read (ENOENT)" });
  assert.deepEqual(systemHybrid(directory)(), { kind: "faulty", reason: "it could not be read (ENOENT)" });

  // Sessions with a faulty switch, the dangling link and a file of another version: everything as without one, and one line of the status text more.
  const dangling = hybridInstance(SessionManager.inMemory(), watchedPorts(steppingClock(0)).ports, systemHybrid(directory));
  assert.equal(dangling.tool().description, BASE_DESCRIPTION);
  assert.match(await dangling.status(), /\nHybrid search: off; context-archive-hybrid\.json is faulty: it could not be read \(ENOENT\)\.$/);
  dangling.shutdown();
  rmSync(path);
  writeFileSync(path, '{"version":2,"enabled":true}');
  const manager = SessionManager.inMemory();
  history(manager);
  const service = new ScriptedService();
  const hybrid = watchedHybridPorts(service);
  const instance = hybridInstance(manager, watchedPorts(steppingClock(0)).ports, switchedBy(path, hybrid.ports));
  assert.equal(instance.tool().description, BASE_DESCRIPTION);
  assert.equal(JSON.stringify(instance.tool().parameters), BASE_PARAMETERS);
  instance.request();
  apply(manager, instance.turnEnd().entries);
  instance.request(); instance.beforeSettle();
  assert.deepEqual(await answered(() => instance.recall({ action: "find", mode: "hybrid", query: "said" })), { error: BASE_UNKNOWN_MODE });
  assert.equal((await instance.recall({ action: "find", query: "call-1 said" })).matches.length, 1);
  assert.match(await instance.status(), /\nHybrid search: off; context-archive-hybrid\.json is faulty: its version is not 1\.$/);
  instance.shutdown();
  await settled();
  assert.deepEqual([hybrid.serviceAsked, hybrid.opened, service.requests, instance.aborts(), instance.notifications.filter(({ level }) => level === "error")], [0, 0, 0, 0, []]);
  assert.deepEqual(unhandled, []);
});
