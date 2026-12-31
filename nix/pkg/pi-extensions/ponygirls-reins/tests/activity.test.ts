import assert from "node:assert/strict";
import { test } from "node:test";
import { MemoryInboxStore } from "../../ponygirls-inbox/src/store.ts";
import { readAction } from "../src/activity.ts";
import { Bridge, TIMING } from "../src/bridge.ts";
import { serverOrigin } from "../src/configuration.ts";
import { ProjectInbox } from "../src/inbox.ts";
import { MemoryClock, MemoryPreferences, MemorySession, MemoryTransport } from "../src/memory.ts";
import { permission, ReinsSettings } from "../src/settings.ts";
import { presentation } from "../src/status.ts";
import { ClientFrame_Finish } from "@ponygirls/reins-api/reins/api/ClientFrame.js";
import { readFrame, wire } from "./wire.ts";

test("a saved change still has exactly one local receipt when the socket closes before the reply", t => {
  const session = new MemorySession(), clock = new MemoryClock(), transport = new MemoryTransport();
  session.flags.inbox = true;
  const store = new MemoryInboxStore();
  const inbox = new ProjectInbox(store, session.cwd);
  t.after(() => inbox.close());
  const item = store.ask(session.cwd, { question: "choose", context: "", recommendation: "", options: [], recommended: [],
    toolCallId: "private-transcript-tool", sessionId: "closed" });
  const bridge = new Bridge(session, { clock, transport,
    credentials: () => ({ url: "ws://127.0.0.1", token: "dummy" }),
    project: () => ({ host: "machine", user: "ada", cwd: "~/repo", project: "repo", projectKey: "4".repeat(64),
      openInbox: () => ({
        inboxVersion: () => inbox.inboxVersion(),
        execute(command) {
          const result = inbox.execute(command);
          transport.sockets[0].close();
          return result;
        },
        close() {},
      }),
    }),
  });
  bridge.start();
  t.after(() => bridge.stop());
  const socket = transport.sockets[0];
  socket.accept();
  const at = clock.timestamp();
  const payload = wire("9", { UpdateItem: {
    id: item.id, revision: item.revision, change: { Answer: { text: "private answer" } },
  } });
  socket.events.received(payload);
  socket.events.received(payload);
  assert.equal(bridge.connection().presence, null);
  assert.equal(bridge.connection().retryMs, TIMING.retryMs);
  assert.ok(socket.sent.every(frame => !(readFrame(frame) instanceof ClientFrame_Finish)));
  assert.equal(store.get(session.cwd, item.id).revision, item.revision + 1);
  assert.deepEqual(session.activity, [{ kind: "answer", id: item.id, at }]);
});

test("an imported or copied receipt cannot render as this session's remote activity", () => {
  const sessionId = "first", at = new Date(0).toISOString();
  const record = { version: 1, sessionId, at, kind: "done", id: "OA7" };
  assert.deepEqual(readAction(record, sessionId), { kind: "done", id: record.id, at });
  assert.equal(readAction(record, "other"), null);
  // A rename is of the session, not of an item: its receipt names none.
  assert.deepEqual(readAction({ ...record, kind: "rename", id: null }, sessionId), { kind: "rename", id: null, at });
  for (const receipt of [{ ...record, id: "OA7\x1b[m" }, { ...record, kind: "control" }, { ...record, at: "invalid" }, { ...record, kind: "rename" }]) {
    assert.equal(readAction(receipt, sessionId), null);
  }
});

test("blocked global access and invalid operator configuration are reported without exposing secrets", () => {
  const session = new MemorySession();
  const settings = new ReinsSettings(session, session, new MemoryPreferences(), "/agent", ".pi", () => session.active);
  settings.apply("global", [{ key: "inbox", op: "set", value: true }], new AbortController().signal);
  session.trusted = false;
  const blocked = settings.read();
  assert.equal(permission(blocked, "inbox").blocked, true);
  assert.equal(permission(blocked, "inbox").enabled, settings.access().inbox);
  const server = serverOrigin("https://user:private@example.test");
  assert.equal(server, null);
  const reading = { settings: blocked, recent: null, server, now: 0,
    connection: { state: "configuration-error", presence: null, retryMs: 2000, connectedMs: null, unrecovered: true } } as const;
  const reported = presentation(reading);
  assert.equal(reported.overview.state.state, "error");
  assert.equal(JSON.stringify(reported).includes("private"), false);
  const unconfigured = presentation({ ...reading, connection: { ...reading.connection, state: "unconfigured", retryMs: null } });
  assert.equal(unconfigured.status.state.state, "settled");
  assert.equal(presentation({ ...reading, settings: null }).status.state.state, "error");
});
