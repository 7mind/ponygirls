import assert from "node:assert/strict";
import test from "node:test";
import { InMemoryRunStore } from "../src/store.ts";
import { mkSup } from "./ctl-worker.ts";

test("run pages count filtered records, bound check data and fail closed on lost sequence", async t => {
  const store = new InMemoryRunStore("root-1");
  const { sup } = mkSup({ store });
  t.after(() => sup.shutdown());
  const signal = new AbortController().signal;
  assert.throws(() => sup.runs("child", signal, () => true), /FORBIDDEN/);
  const feed = sup.runs("governor", signal, () => true);
  const start = feed.watermark();
  store.append("tool.intent", { command: "private command" });
  const evidence = Array.from({ length: 100 }, (_, i) => ({ id: "x".repeat(120) + i, output: "private output", exitCode: i % 2 }));
  store.appendBatch(Array.from({ length: 80 }, (_, round) => ({
    kind: "gate.evidence", body: { agentId: "writer", taskRunId: "task", round, evidence },
  })));
  const empty = feed.read(start, 1);
  assert.deepEqual(empty, { events: [], nextSeq: start + 1, eof: false });
  const page = feed.read(empty.nextSeq, 256);
  assert.ok(!page.eof && page.nextSeq > empty.nextSeq);
  const first = page.events[0];
  assert.ok(first?.kind === "gate.evidence");
  assert.ok(first.omitted > 0);
  assert.equal(first.omitted + first.checks.length, evidence.length);
  assert.doesNotMatch(JSON.stringify(page), /private/);
  first.checks[0]!.id = "replaced";
  const replay = feed.read(empty.nextSeq, 1).events[0];
  assert.ok(replay?.kind === "gate.evidence");
  assert.equal(replay.checks[0]!.id, evidence[0]!.id);
  assert.equal(feed.read(page.nextSeq, 256).events.length + page.events.length, 80);
  for (const bad of [-1, 0.5, feed.watermark() + 1]) assert.throws(() => feed.read(bad, 1), /cursor/);
  for (const bad of [0, 1.5, 257]) assert.throws(() => feed.read(0, bad), /limit/);
  assert.throws(() => feed.subscribe(null as never), /INVALID/);
  const read = store.readSince.bind(store);
  const mock = t.mock.method(store, "readSince", (cursor: number, count: number) => read(cursor + 1, count));
  assert.throws(() => feed.read(start, 1), /RECOVERY_CORRUPT/);
  mock.mock.restore();
});

test("observer failures, unsubscribe and session revocation cannot interfere with committed runs", async t => {
  const { sup } = mkSup({});
  t.after(() => sup.shutdown());
  const controller = new AbortController();
  const feed = sup.runs("governor", controller.signal, () => true);
  const logged = t.mock.method(console, "error", () => {});
  const stop = feed.subscribe(async () => { throw new Error("observer unavailable"); });
  const seen: number[] = [];
  feed.subscribe(() => seen.push(feed.watermark()));
  const record = sup.runStore.append("task.terminal", { agentId: "agent", taskRunId: "run", outcome: "failed" });
  assert.equal(seen.length, 0);
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(logged.mock.callCount(), 1);
  assert.deepEqual(seen, [record.seq]);
  stop();
  sup.runStore.append("tool.outcome", { operationId: "late" });
  controller.abort();
  await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(seen, [record.seq]);
  assert.throws(() => feed.read(0, 1), /revoked/);
});
