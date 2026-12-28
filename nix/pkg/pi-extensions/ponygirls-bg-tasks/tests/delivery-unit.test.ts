/** Deterministic guard-transition checks for the completion dispatcher (fake timers, sink, receipts). */
import assert from "node:assert/strict";
import { constants as bufferConstants } from "node:buffer";
import { appendFileSync, closeSync, ftruncateSync, openSync, writeFileSync, writeSync } from "node:fs";
import { join } from "node:path";
import test from "node:test";
import { DIGEST_TIMEOUT_MS } from "../../task-digest/index.ts";
import { FileNoticeOutput, OUTPUT_DEADLINE_MS } from "../src/notice-output.ts";
import { NoticeDispatcher, SessionFileReceipts, type CompletionMessage, type Timers } from "../src/delivery.ts";
import { MAX_NOTICE_BATCH, RETRY_BASE_MS, RETRY_MAX_MS, RECEIPT_CHECK_INTERVAL_MS, START_TIMEOUT_MS, type SessionId, type TaskRecord } from "../src/protocol.ts";
import { defer, eventually, tempDir } from "./fixtures.ts";
import { MemoryIdStore } from "../../model-ids.ts";
import { MemoryNoticeOutput } from "./memory-notice-output.ts";
import { MemoryTaskBackend } from "./memory-backend.ts";

const SID = "unit-session" as SessionId;

class FakeTimers implements Timers {
  t = 0;
  queue: Array<{ at: number; fn: () => void; id: number }> = [];
  private next = 1;
  now(): number { return this.t; }
  setTimeout(fn: () => void, ms: number): unknown {
    const id = this.next++;
    this.queue.push({ at: this.t + ms, fn, id });
    return id;
  }
  clearTimeout(handle: unknown): void { this.queue = this.queue.filter((q) => q.id !== handle); }
  async advance(ms: number): Promise<void> {
    const end = this.t + ms;
    for (;;) {
      this.queue.sort((a, b) => a.at - b.at);
      const due = this.queue[0];
      if (!due || due.at > end) break;
      this.queue.shift();
      this.t = due.at;
      due.fn();
      await flush();
    }
    this.t = end;
    await flush();
  }
}

async function flush(): Promise<void> {
  for (let i = 0; i < 20; i++) await new Promise((r) => setImmediate(r));
}

function setup(t: import("node:test").TestContext) {
  const dir = tempDir(t, "bg-unit-");
  const sessionFile = join(dir, "session.jsonl");
  writeFileSync(sessionFile, "");
  const backend = new MemoryTaskBackend(SID);
  const timers = new FakeTimers();
  const sent: CompletionMessage[] = [];
  const unconfirmed: string[][] = [];
  const errors: unknown[] = [];
  const state = { idle: true, current: true };
  const ids = new MemoryIdStore().scope(SID);
  const output = new MemoryNoticeOutput();
  const dispatcher = new NoticeDispatcher({
    sessionId: SID, ids, output,
    receipts: new SessionFileReceipts(sessionFile, SID),
    sink: { submit: (m) => { sent.push(m); } },
    reporter: { unconfirmed: (ids) => { unconfirmed.push(ids); }, error: (e) => { errors.push(e); } },
    host: { isCurrent: () => state.current, isIdle: () => state.idle },
    timers,
  });
  // A linear session tree: each appended entry is a child of the previous one.
  let leaf: string | null = null;
  let nextEntry = 1;
  const append = (entry: Record<string, unknown>) => {
    const id = `e${nextEntry++}`;
    appendFileSync(sessionFile, `${JSON.stringify({ ...entry, id, parentId: leaf })}\n`);
    leaf = id;
  };
  const persist = (message: CompletionMessage) => append({ type: "custom_message", customType: message.customType, content: message.content, display: true, details: message.details });
  const respond = (stopReason: "stop" | "error" | "aborted") => append({ type: "message", message: { role: "assistant", content: [], stopReason } });
  defer(t, () => dispatcher.dispose());
  return { backend, ids, timers, output, sent, unconfirmed, errors, state, dispatcher, persist, respond, sessionFile };
}

async function completed(backend: MemoryTaskBackend, label: string, notify = true): Promise<TaskRecord> {
  const task = await backend.spawn({ label, command: "sleep 30", cwd: "/", notify });
  backend.finish(task.id, 0);
  return backend.get(task.id);
}

/** Simulate a Pi run: start, optional consumption, settle with an outcome. */
async function run(f: ReturnType<typeof setup>, outcome: "completed" | "aborted" | "error", consume: boolean): Promise<void> {
  f.dispatcher.agentStart();
  await flush();
  if (consume) {
    for (const m of f.sent.splice(0)) f.persist(m);
    f.respond(outcome === "completed" ? "stop" : outcome);
  }
  if (outcome === "aborted") f.dispatcher.aborted();
  else f.dispatcher.beforeSettle(outcome);
  f.dispatcher.settled();
  await flush();
}

test("one in-flight batch at a time; a burst becomes one bounded message", async (t) => {
  const f = setup(t);
  f.dispatcher.attach(f.backend);
  await flush();
  const a = await completed(f.backend, "a");
  const b = await completed(f.backend, "b");
  f.dispatcher.terminal();
  await flush();
  assert.equal(f.sent.length, 1);
  const message = f.sent[0]!;
  assert.deepEqual(message.details.events.map((e) => e.taskId), [a.id, b.id]);
  const references = Array.from(message.content[0]!.text.matchAll(/\{id: "(\d+)"\}/g), (match) => match[1]!);
  assert.deepEqual(references.map((ref) => f.ids.resolve("background", ref)), [a.id, b.id]);
  for (const { taskId, logPath } of message.details.events) {
    assert.ok(message.content[0]!.text.includes(logPath));
    assert.ok(!message.content[0]!.text.replace(logPath, "").includes(taskId));
  }
  const c = await completed(f.backend, "c");
  f.dispatcher.terminal();
  await flush();
  assert.equal(f.sent.length, 1, "the next event waits for the slot");
  await run(f, "completed", true);
  assert.equal(f.sent.length, 1);
  assert.deepEqual(f.sent[0]!.details.events.map((e) => e.taskId), [c.id]);
  assert.equal((await f.backend.get(a.id)).event!.status, "received");
});

test("missing after successful settles keeps retrying with backoff, without explicit input", async (t) => {
  const f = setup(t);
  f.dispatcher.attach(f.backend);
  await flush();
  const a = await completed(f.backend, "a");
  f.dispatcher.terminal();
  await flush();
  f.sent.length = 0;
  await run(f, "completed", false);
  await f.timers.advance(RETRY_BASE_MS);
  assert.equal(f.sent.length, 1, "first retry after the base delay");
  f.sent.length = 0;
  await run(f, "completed", false);
  assert.deepEqual(f.unconfirmed, [[a.id]], "a repeated miss is reported");
  await f.timers.advance(RETRY_BASE_MS);
  assert.equal(f.sent.length, 0, "the second retry backs off further");
  await f.timers.advance(RETRY_BASE_MS);
  assert.equal(f.sent.length, 1, "retried again without input");
  await run(f, "completed", true);
  assert.equal((await f.backend.get(a.id)).event!.status, "received");
  assert.equal(f.dispatcher.localState(a), null);
});

test("retry delays grow exponentially up to the cap", async (t) => {
  const f = setup(t);
  f.dispatcher.attach(f.backend);
  await flush();
  await completed(f.backend, "a");
  f.dispatcher.terminal();
  await flush();
  let delay = RETRY_BASE_MS;
  for (let attempt = 1; attempt <= 12; attempt++) {
    f.sent.length = 0;
    await run(f, "error", false);
    await f.timers.advance(delay - 1);
    assert.equal(f.sent.length, 0, `attempt ${attempt} waits ${delay} ms`);
    await f.timers.advance(RECEIPT_CHECK_INTERVAL_MS);
    assert.equal(f.sent.length, 1, `attempt ${attempt} is retried after ${delay} ms`);
    delay = Math.min(delay * 2, RETRY_MAX_MS);
  }
});

test("an aborted run defers its events; independent later completions still go out", async (t) => {
  const f = setup(t);
  f.dispatcher.attach(f.backend);
  await flush();
  const a = await completed(f.backend, "a");
  f.dispatcher.terminal();
  await flush();
  f.sent.length = 0;
  await run(f, "aborted", false);
  assert.equal(f.dispatcher.localState(a), "deferred after abort");
  assert.equal(f.sent.length, 0, "no automatic re-wake");
  const b = await completed(f.backend, "b");
  f.dispatcher.terminal();
  await flush();
  assert.deepEqual(f.sent.map((m) => m.details.events.map((e) => e.taskId)), [[b.id]]);
});

test("a late receipt for a deferred event reconciles it without resubmission", async (t) => {
  const f = setup(t);
  f.dispatcher.attach(f.backend);
  await flush();
  const a = await completed(f.backend, "a");
  f.dispatcher.terminal();
  await flush();
  const original = f.sent.shift()!;
  await run(f, "aborted", false);
  // The kept queue item is consumed and answered in a later run.
  f.persist(original);
  f.respond("stop");
  await f.timers.advance(RECEIPT_CHECK_INTERVAL_MS * 2);
  assert.equal((await f.backend.get(a.id)).event!.status, "received");
  assert.equal(f.dispatcher.localState(a), null);
  assert.equal(f.sent.length, 0);
});

test("no run starting after an idle submission is retried with backoff and releases the slot", async (t) => {
  const f = setup(t);
  f.dispatcher.attach(f.backend);
  await flush();
  const a = await completed(f.backend, "a");
  f.dispatcher.terminal();
  await flush();
  assert.equal(f.sent.length, 1);
  await f.timers.advance(START_TIMEOUT_MS + RECEIPT_CHECK_INTERVAL_MS);
  assert.deepEqual(f.unconfirmed, [[a.id]]);
  f.sent.length = 0; // that submission never reached the session
  const b = await completed(f.backend, "b");
  f.dispatcher.terminal();
  await flush();
  assert.deepEqual(f.sent.at(-1)!.details.events.map((e) => e.taskId), [b.id], "the slot was released for independent events");
  await run(f, "completed", true);
  await f.timers.advance(RETRY_BASE_MS);
  assert.deepEqual(f.sent.map((m) => m.details.events.map((e) => e.taskId)), [[a.id]], "retried without explicit input");
});

test("a notice persisted in a run that fails is re-sent with backoff until a successful response answers it", async (t) => {
  const f = setup(t);
  f.dispatcher.attach(f.backend);
  await flush();
  const a = await completed(f.backend, "a");
  f.dispatcher.terminal();
  await flush();
  await run(f, "error", true);
  assert.equal((await f.backend.get(a.id)).event!.status, "pending", "persisted but unanswered is not a receipt");
  assert.deepEqual(f.unconfirmed, [[a.id]]);
  await f.timers.advance(RETRY_BASE_MS);
  assert.equal(f.sent.length, 1, "re-sent without explicit input");
  assert.match(f.sent[0]!.content[0]!.text, /re-sent/);
  await run(f, "completed", true);
  assert.equal((await f.backend.get(a.id)).event!.status, "received");
  await f.timers.advance(RETRY_MAX_MS);
  assert.equal(f.sent.length, 0);
});

test("a notice whose run the user aborted is not re-sent; the next input's successful run answers it", async (t) => {
  const f = setup(t);
  f.dispatcher.attach(f.backend);
  await flush();
  const a = await completed(f.backend, "a");
  f.dispatcher.terminal();
  await flush();
  await run(f, "aborted", true);
  assert.equal(f.dispatcher.localState(a), "deferred after abort");
  await f.timers.advance(RETRY_MAX_MS * 2);
  assert.equal(f.sent.length, 0, "an abort holds the notice until explicit input");
  f.dispatcher.input(false);
  f.dispatcher.agentStart();
  f.respond("stop");
  f.dispatcher.beforeSettle("completed");
  f.dispatcher.settled();
  await flush();
  assert.equal((await f.backend.get(a.id)).event!.status, "received", "answered in the input's run");
  assert.equal(f.sent.length, 0, "not re-sent");
});

test("a failed reference allocation neither claims a delivery nor loses the pending event", async (t) => {
  const f = setup(t);
  const task = await completed(f.backend, "one");
  const original = f.ids.short;
  f.ids.short = () => { throw new Error("offline"); };
  f.dispatcher.attach(f.backend);
  await flush();
  assert.equal(f.errors.length, 1);
  assert.equal(f.sent.length, 0);
  assert.equal(f.dispatcher.localState(task), null);
  f.ids.short = original;
  await f.timers.advance(RETRY_BASE_MS);
  assert.deepEqual(f.sent.map((m) => m.details.events[0]!.eventId), [task.event!.id]);
  await run(f, "completed", true);
  assert.equal((await f.backend.get(task.id)).event!.status, "received");
});

test("a failing drain is retried with backoff without another lifecycle event", async (t) => {
  const f = setup(t);
  const original = f.backend.notices.bind(f.backend);
  let failures = 0;
  f.backend.notices = async (...args) => {
    if (failures < 2) {
      failures++;
      throw new Error("injected notices failure");
    }
    return original(...args);
  };
  await completed(f.backend, "a");
  f.dispatcher.attach(f.backend);
  await flush();
  await flush();
  assert.equal(f.sent.length, 0);
  assert.ok(f.errors.length > 0, "the failure is reported");
  await f.timers.advance(RETRY_BASE_MS * 4);
  assert.equal(failures, 2);
  assert.equal(f.sent.length, 1, "delivered after the backend recovered");
});

test("muting or clearing an in-flight event releases the slot", async (t) => {
  const f = setup(t);
  f.dispatcher.attach(f.backend);
  await flush();
  const a = await completed(f.backend, "a");
  f.dispatcher.terminal();
  await flush();
  f.state.idle = false;
  f.dispatcher.agentStart();
  const muted = await f.backend.setNotify(a.id, false);
  f.dispatcher.forget(muted);
  const b = await completed(f.backend, "b");
  f.dispatcher.terminal();
  await flush();
  assert.deepEqual(f.sent.at(-1)!.details.events.map((e) => e.taskId), [b.id]);
});

test("submissions wait during compaction, after explicit idle input until its run starts, and when not current", async (t) => {
  const f = setup(t);
  f.dispatcher.attach(f.backend);
  await flush();
  f.dispatcher.compactionStarted();
  await completed(f.backend, "a");
  f.dispatcher.terminal();
  await flush();
  assert.equal(f.sent.length, 0);
  f.dispatcher.input(false);
  f.dispatcher.compactionEnded();
  await flush();
  assert.equal(f.sent.length, 0, "an accepted idle input owns the next run start");
  f.dispatcher.agentStart();
  await flush();
  assert.equal(f.sent.length, 1, "queued behind the input's run");
  f.sent.length = 0;
  f.dispatcher.beforeSettle("completed");
  f.state.current = false;
  f.dispatcher.settled();
  await f.timers.advance(RECEIPT_CHECK_INTERVAL_MS * 4);
  assert.equal(f.sent.length, 0, "a stale activation never submits");
});

test("resume restores a received mark whose session entry is missing", async (t) => {
  const f = setup(t);
  const a = await completed(f.backend, "a");
  await f.backend.setReceipts([a.event!.id], true);
  f.dispatcher.attach(f.backend);
  await flush();
  await flush();
  assert.equal((await f.backend.get(a.id)).event!.status, "pending");
  assert.equal(f.sent.length, 1);
});

test("resume re-sends a pending notice that was persisted but never answered", async (t) => {
  const f = setup(t);
  const a = await completed(f.backend, "a");
  const { buildCompletionMessage } = await import("../src/delivery.ts");
  f.persist(buildCompletionMessage(SID, [a], (task) => task.logPath, false, f.ids));
  f.respond("error");
  f.dispatcher.attach(f.backend);
  await flush();
  await flush();
  assert.equal(f.sent.length, 1, "the previous activation's unanswered notice wakes the resumed session");
  assert.match(f.sent[0]!.content[0]!.text, /re-sent/);
});

test("receipts ignore incomplete lines and entries for other sessions", (t) => {
  const dir = tempDir(t, "bg-receipts-");
  const file = join(dir, "s.jsonl");
  const entry = (sid: string, eventId: string, id: string) => JSON.stringify({ type: "custom_message", id, parentId: null, customType: "bg-task-completion", details: { schemaVersion: 1, sessionId: sid, events: [{ taskId: "t", eventId, state: "completed", reason: "exit", logPath: "/x" }] } });
  writeFileSync(file, `${entry("other", "e1", "n1")}\n${entry(SID, "e2", "n2")}`);
  const receipts = new SessionFileReceipts(file, SID);
  assert.deepEqual([...receipts.scan(["e1", "e2"]).present], []);
  appendFileSync(file, "\n");
  assert.deepEqual([...receipts.scan(["e1", "e2"]).present], ["e2"]);
});

test("a notice is answered only by a successful assistant response descending from it", (t) => {
  const dir = tempDir(t, "bg-receipts-");
  const file = join(dir, "s.jsonl");
  const line = (o: Record<string, unknown>) => `${JSON.stringify(o)}\n`;
  const notice = (id: string, parentId: string | null, eventId: string) => line({ type: "custom_message", id, parentId, customType: "bg-task-completion", details: { schemaVersion: 1, sessionId: SID, events: [{ taskId: "t", eventId, state: "completed", reason: "exit", logPath: "/x" }] } });
  const reply = (id: string, parentId: string, stopReason: string) => line({ type: "message", id, parentId, message: { role: "assistant", content: [], stopReason } });
  writeFileSync(file, line({ type: "message", id: "u", parentId: null, message: { role: "user", content: "go" } }) + notice("n1", "u", "e1") + reply("r1", "n1", "error") + notice("n2", "u", "e2"));
  const receipts = new SessionFileReceipts(file, SID);
  let r = receipts.scan(["e1", "e2"]);
  assert.deepEqual([[...r.present].sort(), [...r.answered]], [["e1", "e2"], []]);
  appendFileSync(file, reply("r2", "n2", "stop") + reply("r3", "r1", "aborted"));
  r = receipts.scan(["e1", "e2"]);
  assert.deepEqual([...r.answered], ["e2"], "a sibling branch's answer does not answer e1; errors and aborts never answer");
  appendFileSync(file, line({ type: "compaction", id: "c", parentId: "r1", summary: "s" }) + reply("r4", "c", "toolUse"));
  assert.deepEqual([...receipts.scan(["e1", "e2"]).answered].sort(), ["e1", "e2"], "answers reach through intermediate entries");
});

// Regression: the unread part of the session file was decoded as one string. Session files grow past V8's string
// limit (536,870,888 characters): with real files of 538 MB and 842 MB every scan threw "Cannot create a string
// longer than 0x1fffffe8 characters" after reading the whole file, and a 307 MB file took 0.9 GB to scan.
test("receipts read the session file in pieces: a line, a character and a later append may span any of them", (t) => {
  const dir = tempDir(t, "bg-receipts-");
  const line = (o: Record<string, unknown>) => `${JSON.stringify(o)}\n`;
  const notice = (id: string, parentId: string | null, eventId: string) => line({ type: "custom_message", id, parentId, customType: "bg-task-completion", details: { schemaVersion: 1, sessionId: SID, events: [{ taskId: "t", eventId, state: "completed", reason: "exit", logPath: "/x/日本語/👩🏽‍💻" }] } });
  const reply = (id: string, parentId: string, stopReason: string) => line({ type: "message", id, parentId, message: { role: "assistant", content: [{ type: "text", text: "héllo ✓ 👍" }], stopReason } });
  const first = line({ type: "message", id: "u", parentId: null, message: { role: "user", content: "long ".repeat(300) } }) + "\n" + notice("n1", "u", "e1") + reply("r1", "n1", "stop") + notice("n2", "r1", "e2");
  const appended = [reply("r2", "n2", "error"), "not json at all\n", notice("n3", "r2", "e3"), reply("r3", "n3", "toolUse").slice(0, -1)];
  const ids = ["e1", "e2", "e3", "e4"];
  const observed = (readBytes: number | undefined) => {
    const file = join(dir, `s-${readBytes}.jsonl`);
    writeFileSync(file, first);
    const receipts = readBytes === undefined ? new SessionFileReceipts(file, SID) : new SessionFileReceipts(file, SID, readBytes);
    const steps: string[][][] = [];
    const scan = () => { const r = receipts.scan(ids); steps.push([[...r.present].sort(), [...r.answered].sort()]); };
    scan();
    for (const piece of appended) { appendFileSync(file, piece); scan(); }
    appendFileSync(file, "\n"); scan();
    return steps;
  };
  const whole = observed(undefined);
  assert.deepEqual(whole.at(0), [["e1", "e2"], ["e1"]]);
  assert.deepEqual(whole.at(-2), [["e1", "e2", "e3"], ["e1"]], "an unfinished last line is not an entry yet");
  assert.deepEqual(whole.at(-1), [["e1", "e2", "e3"], ["e1", "e2", "e3"]], "it counts once its newline is written");
  for (const readBytes of [1, 2, 3, 5, 7, 64, 1000]) assert.deepEqual(observed(readBytes), whole, `pieces of ${readBytes} bytes`);
  assert.throws(() => new SessionFileReceipts(join(dir, "x"), SID, 0), /readBytes/);
});

test("receipts are found in a session file longer than the longest string", (t) => {
  const dir = tempDir(t, "bg-receipts-");
  const file = join(dir, "s.jsonl");
  // A sparse file: lines of NUL bytes (no entries) up to just past the limit, then a notice and its answer.
  const lineBytes = 1024 * 1024, lines = Math.ceil(bufferConstants.MAX_STRING_LENGTH / lineBytes) + 1;
  const fd = openSync(file, "w");
  try {
    ftruncateSync(fd, lines * lineBytes);
    for (let i = 1; i <= lines; i++) writeSync(fd, "\n", i * lineBytes - 1);
  } finally { closeSync(fd); }
  const entry = (o: Record<string, unknown>) => `${JSON.stringify(o)}\n`;
  appendFileSync(file, entry({ type: "custom_message", id: "n1", parentId: null, customType: "bg-task-completion", details: { schemaVersion: 1, sessionId: SID, events: [{ taskId: "t", eventId: "e1", state: "completed", reason: "exit", logPath: "/x" }] } })
    + entry({ type: "message", id: "r1", parentId: "n1", message: { role: "assistant", content: [], stopReason: "stop" } }));
  const receipts = new SessionFileReceipts(file, SID).scan(["e1"]);
  assert.deepEqual([[...receipts.present], [...receipts.answered]], [["e1"], ["e1"]]);
});

test("a scan with nothing to look up does not read the session file", (t) => {
  const dir = tempDir(t, "bg-receipts-");
  // A directory can be opened but not read: a read of it fails, so its absence is observable.
  const receipts = new SessionFileReceipts(dir, SID);
  assert.deepEqual(receipts.scan([]), { present: new Set(), answered: new Set() });
  assert.throws(() => receipts.scan(["e1"]), /EISDIR/);
});

test("a completion that arrives while the session is busy but not running is sent once it becomes idle", async (t) => {
  const f = setup(t);
  f.dispatcher.attach(f.backend);
  await flush();
  f.state.idle = false;
  await completed(f.backend, "a");
  f.dispatcher.terminal();
  await flush();
  assert.equal(f.sent.length, 0);
  f.state.idle = true;
  await f.timers.advance(RECEIPT_CHECK_INTERVAL_MS * 2);
  assert.equal(f.sent.length, 1, "retried without another lifecycle event");
});

test("independent completions are found beyond a first page of guarded events", async (t) => {
  const f = setup(t);
  f.dispatcher.attach(f.backend);
  await flush();
  for (let i = 0; i < 6; i++) {
    for (let j = 0; j < 10; j++) await completed(f.backend, `old-${i}-${j}`);
    f.dispatcher.terminal();
    await flush();
    assert.equal(f.sent.length, 1);
    f.sent.length = 0;
    await run(f, "aborted", false);
  }
  const fresh = await completed(f.backend, "fresh");
  f.dispatcher.terminal();
  await flush();
  assert.deepEqual(f.sent.map((m) => m.details.events.map((e) => e.taskId)), [[fresh.id]]);
});

test("re-enabling a muted finished task while idle starts delivery through the supervisor hint", async (t) => {
  const { startRealBackend } = await import("./fixtures.ts");
  const { connectBackend } = await import("../src/delivery.ts");
  const f = setup(t);
  const { backend } = await startRealBackend(t, "unmute-idle");
  connectBackend(f.dispatcher, backend);
  const task = await backend.spawn({ label: "m", command: "exit 0", cwd: "/", notify: false });
  await eventually(async () => (await backend.get(task.id)).state !== "running", "finish");
  await flushReal();
  assert.equal(f.sent.length, 0);
  await backend.setNotify(task.id, true);
  await eventually(async () => { await flushReal(); return f.sent.length === 1; }, "notice after unmute");
});

async function flushReal(): Promise<void> {
  await new Promise((r) => setTimeout(r, 50));
  await flush();
}

test("one hanging digester cannot consume another deadline or discard its siblings", async t => {
  const f = setup(t);
  const tasks = await Promise.all(["first", "hung", "last"].map(label => completed(f.backend, label)));
  f.output.responses.set(tasks[1].id, new Promise(() => {}));
  f.dispatcher.attach(f.backend);
  await flush();
  assert.equal(f.output.calls.length, 3);
  await f.timers.advance(DIGEST_TIMEOUT_MS - 1);
  assert.equal(f.sent.length, 0);
  await f.timers.advance(OUTPUT_DEADLINE_MS - DIGEST_TIMEOUT_MS + 1);
  assert.ok(f.output.calls[1].signal.aborted);
  assert.deepEqual(f.sent[0].details.events.map(e => e.taskId), tasks.map(task => task.id));
  assert.match(f.sent[0].content[1].text, /first.*unavailable.*last/s);
});

test("batch omissions account for UTF-8 bytes and survive retry after regrouping", async t => {
  const f = setup(t);
  const tasks = await Promise.all(["one", "two", "three"].map(label => completed(f.backend, label)));
  f.output.responses.set(tasks[0].id, Promise.resolve("é".repeat(6000)));
  f.output.responses.set(tasks[1].id, Promise.resolve("二".repeat(2000)));
  f.dispatcher.attach(f.backend);
  await flush();
  const initial = f.sent[0].content[1].text;
  assert.ok(Buffer.byteLength(initial) <= 16 * 1024);
  assert.match(initial, /é{6000}/);
  assert.doesNotMatch(initial, /二|three/);
  assert.equal(initial.match(/omitted/g)?.length, 2);
  await run(f, "error", true);
  await f.backend.setNotify(tasks[0].id, false);
  await f.timers.advance(RETRY_BASE_MS);
  assert.ok(initial.endsWith(f.sent[0].content[1].text));
  assert.equal(f.output.calls.length, 3);
});

test("previously shown blocks split across notices instead of shrinking on replay", async t => {
  const f = setup(t);
  const tasks = await Promise.all(["A", "B"].map(label => completed(f.backend, label)));
  for (const task of tasks) f.output.saved.set(f.backend.logPath(task), task.label.repeat(12000));
  const extra = await completed(f.backend, "fresh");
  f.dispatcher.attach(f.backend);
  await flush();
  assert.deepEqual(f.sent[0].details.events.map(e => e.taskId), [tasks[0].id]);
  assert.ok(f.sent[0].content[1].text.endsWith("A".repeat(12000)));
  await run(f, "completed", true);
  assert.deepEqual(f.sent[0].details.events.map(e => e.taskId), [tasks[1].id, extra.id]);
  assert.ok(f.sent[0].content[1].text.includes("B".repeat(12000)));
  assert.ok(f.sent[0].content[1].text.endsWith("fresh"));
  assert.deepEqual(f.output.calls.map(c => c.task.id), [extra.id]);
});

test("preparation respects mute, enable and cancellation before submission", async t => {
  const f = setup(t);
  const muted = await completed(f.backend, "muted", false);
  const running = await completed(f.backend, "preparing");
  f.output.responses.set(running.id, new Promise(() => {}));
  f.dispatcher.attach(f.backend);
  await flush();
  assert.deepEqual(f.output.calls.map(c => c.task.id), [running.id]);
  f.dispatcher.forget(await f.backend.setNotify(running.id, false));
  assert.ok(f.output.calls[0].signal.aborted);
  await f.backend.setNotify(muted.id, true);
  f.dispatcher.terminal();
  await flush();
  assert.deepEqual(f.sent[0].details.events.map(e => e.taskId), [muted.id]);
  assert.deepEqual(f.output.calls.map(c => c.task.id), [running.id, muted.id]);
  await run(f, "completed", true);
  const disposing = await completed(f.backend, "closing");
  f.output.responses.set(disposing.id, new Promise(() => {}));
  f.dispatcher.terminal();
  await flush();
  f.dispatcher.dispose();
  await flush();
  assert.ok(f.output.calls.at(-1)!.signal.aborted);
  assert.equal(f.sent.length, 0);
});

test("cache publication failure still submits the evidence and never repeats the digester", async t => {
  const f = setup(t);
  const task = await completed(f.backend, "uncached");
  f.output.failWrite = true;
  f.dispatcher.attach(f.backend);
  await flush();
  assert.deepEqual(f.sent[0].details.events.map(e => e.taskId), [task.id]);
  const first = f.sent[0].content[1].text;
  assert.match(first, /unavailable/);
  await run(f, "error", true);
  await f.timers.advance(RETRY_BASE_MS);
  assert.equal(f.sent[0].content[1].text, first);
  assert.equal(f.output.calls.length, 1);
});

test("an interrupted sidecar claim prevents a second execution even from a fresh reader", async t => {
  const dir = tempDir(t, "bg-claim-");
  const path = join(dir, "terminal.log");
  const roots = { project: null, user: null, shipped: dir };
  const first = new FileNoticeOutput(roots);
  assert.equal(await first.claim(path), null);
  const replacement = new FileNoticeOutput(roots);
  assert.match((await replacement.claim(path))!, /unavailable/);
});

test("a multibyte tail cannot include the incomplete line before its final 4 KiB", async t => {
  const dir = tempDir(t, "bg-bytes-");
  const path = join(dir, "terminal.log");
  const output = new FileNoticeOutput({ project: null, user: null, shipped: dir });
  const task = await completed(new MemoryTaskBackend(SID), "bounded");
  const last = "é".repeat(2048);
  writeFileSync(path, `split\n${last}`);
  const body = await output.produce(task, path, new AbortController().signal);
  assert.equal(body.slice(body.indexOf("\n") + 1), last);
});

test("an earlier-created task ending ten seconds later cannot extend an existing preparation deadline", async t => {
  const f = setup(t);
  const older = await f.backend.spawn({ label: "older", command: "sleep 30", cwd: "/", notify: true });
  const newer = await completed(f.backend, "newer");
  for (const task of [older, newer]) f.output.responses.set(task.id, new Promise(() => {}));
  f.dispatcher.attach(f.backend);
  await flush();
  await f.timers.advance(DIGEST_TIMEOUT_MS);
  assert.equal(f.sent.length, 0);
  f.backend.finish(older.id, 0);
  f.dispatcher.terminal();
  await flush();
  assert.deepEqual(f.output.calls.map(c => c.task.id), [newer.id, older.id]);
  await f.timers.advance(OUTPUT_DEADLINE_MS - DIGEST_TIMEOUT_MS);
  assert.equal(f.sent.length, 1);
  assert.deepEqual(f.sent[0].details.events.map(e => e.taskId), [newer.id]);
  assert.ok(f.sent[0].content[0].text.includes(f.backend.logPath(newer)));
  assert.ok(!f.sent[0].content[0].text.includes(f.backend.logPath(older)));
  assert.ok(f.sent[0].content[1].text.includes(f.ids.short("background", newer.id)));
  await run(f, "completed", true);
  assert.equal(f.sent.length, 0);
  await f.timers.advance(DIGEST_TIMEOUT_MS);
  assert.deepEqual(f.sent.map(m => m.details.events.map(e => e.taskId)), [[older.id]]);
  assert.ok(f.sent[0].content[0].text.includes(f.backend.logPath(older)));
  assert.ok(f.sent[0].content[1].text.includes(f.ids.short("background", older.id)));
  await run(f, "completed", true);
  await f.timers.advance(RETRY_MAX_MS);
  assert.equal(f.sent.length, 0);
  assert.equal(f.output.calls.length, 2);
});

test("ready tasks retain their order across a skipped cohort and the skipped tasks follow once", async t => {
  const f = setup(t);
  const tasks = await Promise.all(Array.from({ length: MAX_NOTICE_BATCH + 1 }, (_, i) =>
    f.backend.spawn({ label: `item-${i}`, command: "sleep 30", cwd: "/", notify: true })));
  const outer = [tasks[0], tasks.at(-1)!];
  const middle = tasks.slice(1, -1);
  const first = Promise.withResolvers<void>();
  const skipped = Promise.withResolvers<void>();
  for (const task of outer) {
    f.output.responses.set(task.id, first.promise.then(() => task.label));
    f.backend.finish(task.id, 0);
  }
  f.dispatcher.attach(f.backend);
  await flush();
  for (const task of middle) {
    f.output.responses.set(task.id, skipped.promise.then(() => task.label));
    f.backend.finish(task.id, 0);
  }
  f.dispatcher.terminal();
  await flush();
  first.resolve();
  await flush();
  const checkBatch = (expected: TaskRecord[]) => {
    assert.equal(f.sent.length, 1);
    const { content, details } = f.sent[0];
    assert.deepEqual(details.events.map(e => e.taskId), expected.map(t => t.id));
    for (const part of content) assert.deepEqual(part.text.match(/item-\d+/g), expected.map(t => t.label));
  };
  checkBatch(outer);
  await run(f, "completed", true);
  assert.equal(f.sent.length, 0);
  skipped.resolve();
  await flush();
  checkBatch(middle);
  await run(f, "completed", true);
  f.dispatcher.terminal();
  await flush();
  assert.equal(f.sent.length, 0);
  assert.equal(f.output.calls.length, tasks.length);
});
