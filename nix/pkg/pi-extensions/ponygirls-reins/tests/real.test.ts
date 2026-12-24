import assert from "node:assert/strict";
import { chmodSync, copyFileSync, existsSync, mkdirSync, mkdtempSync, renameSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test, type TestContext } from "node:test";
import { SqliteInboxStore } from "../../ponygirls-inbox/src/store.ts";
import { childProcess, credentials } from "../src/configuration.ts";
import { DiskPreferences, DiskTokenFile, fromHome, localProject } from "../src/node.ts";
import { FILENAME, ReinsSettings, SESSION_SETTING } from "../src/settings.ts";
import { Bridge } from "../src/bridge.ts";
import { MemoryClock, MemorySession, MemoryTransport } from "../src/memory.ts";
import { credentialsContract, inboxContract, settingsContract } from "./contracts.ts";

delete process.env.PI_INBOX_POSTGRES_CONFIG;

function temporary(t: TestContext): string {
  const root = mkdtempSync(join(tmpdir(), "reins-contract-"));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  return root;
}

inboxContract("SQLite", t => {
  const path = join(temporary(t), "db", "questions.sqlite");
  const reader = new SqliteInboxStore(path), writer = new SqliteInboxStore(path);
  t.after(() => { reader.close(); writer.close(); });
  return { reader, writer };
});
settingsContract("disk", t => ({ root: temporary(t), files: new DiskPreferences() }));
credentialsContract("disk", t => {
  const path = join(temporary(t), "token");
  return { path, file: new DiskTokenFile(), put: text => writeFileSync(path, text, { mode: 0o600 }) };
});

test("no endpoint normalisation to loopback, userinfo, base paths, secrets in URL, or redirects to another endpoint", () => {
  let reads = 0;
  const file = { readPrivate: () => { reads++; return "a".repeat(43); } };
  assert.equal(credentials({}, file), null);
  for (const url of ["ftp://host", "https://host:0", "https://host:", "https://host/path/..", "https://host/?", "https://host#", "https://host/%2E%2E",
    "https://host:123/a", "https://a@host", "https://@host", "https://a:b@host", "https://host\\", "https://host\t", "http://remote.invalid/",
    "http://localhost", "http://127.1", "http://[0:0:0:0:0:0:0:1]", "http://0x7f000001", "ws://127.0.0.1", "http://127.0.0.1.evil.invalid"]) {
    assert.throws(credentials({ PI_REINS_TOKEN_FILE: "/token", PI_REINS_URL: url }, file)!);
  }
  assert.throws(credentials({ PI_REINS_TOKEN_FILE: "relative", PI_REINS_URL: "https://host" }, file)!);
  assert.throws(credentials({ PI_REINS_TOKEN_FILE: "/token" }, file)!);
  assert.throws(credentials({ PI_REINS_URL: "https://host" }, file)!);
  assert.equal(reads, 0);
});

test("only a private regular token file is eligible, without following a symlink", t => {
  const root = temporary(t), token = join(root, "bearer"), alias = join(root, "alias");
  const config = (path: string) => credentials({ PI_REINS_URL: "https://example.test/", PI_REINS_TOKEN_FILE: path }, new DiskTokenFile())!;
  writeFileSync(token, "b".repeat(43), { mode: 0o600 });
  const read = config(token);
  assert.equal(read().token.length, 43);
  symlinkSync(token, alias);
  assert.throws(config(alias));
  assert.throws(config(root));
  chmodSync(token, 0o640);
  assert.throws(read);
});

test("bad settings fail closed, do not report the values, and an untrusted file cannot opt in", t => {
  const root = temporary(t), session = new MemorySession();
  session.cwd = root;
  const settings = new ReinsSettings(session, session, new DiskPreferences(), join(root, "agent"), ".pi", () => session.active);
  mkdirSync(join(root, ".pi"));
  const local = join(root, ".pi", FILENAME);
  for (const text of ['{"version":1,"url":"private-url","inbox":true}', '{"version":1,"prompts":"yes"}', '{"version":2}', '{"t":private-url}']) {
    writeFileSync(local, text);
    assert.throws(() => settings.access(), error => error instanceof Error && !error.message.includes("private-url"));
  }
  session.trusted = false;
  assert.deepEqual(settings.access(), { inbox: false, prompts: false });
  writeFileSync(local, JSON.stringify({ version: 1, inbox: true, prompts: true }));
  assert.deepEqual(settings.access(), { inbox: false, prompts: false });
  session.trusted = true;
  assert.deepEqual(settings.access(), { inbox: true, prompts: true });
  session.appendEntry(SESSION_SETTING, { sessionId: session.sessionId, version: 1, token: "forbidden" });
  assert.throws(() => settings.access());
  assert.throws(() => settings.access());
});

test("project routing follows resolved identity and is partitioned by host and storage rather than display name", t => {
  const root = temporary(t);
  const first = join(root, "one", "repo"), second = join(root, "two", "repo"), alias = join(root, "alias");
  mkdirSync(first, { recursive: true });
  mkdirSync(second, { recursive: true });
  symlinkSync(first, alias);
  const project = localProject("test", "ada", "/home/ada", root, first);
  assert.match(project.projectKey, /^[0-9a-f]{64}$/);
  assert.equal(project.projectKey, localProject("test", "ada", "/home/ada", root, alias).projectKey);
  assert.equal(project.project, localProject("test", "ada", "/home/ada", root, second).project);
  assert.notEqual(project.projectKey, localProject("test", "ada", "/home/ada", root, second).projectKey);
  assert.notEqual(project.projectKey, localProject("other", "ada", "/home/ada", root, first).projectKey);
  assert.notEqual(project.projectKey, localProject("test", "ada", "/home/ada", join(root, "other"), first).projectKey);
});

test("a directory is written from the user's home as ~, and only below that home", t => {
  const root = temporary(t), home = join(root, "home", "ada"), work = join(home, "work", "repo");
  mkdirSync(work, { recursive: true });
  const at = (directory: string) => localProject("test", "ada", home, root, directory).cwd;
  assert.equal(at(work), "~/work/repo");
  assert.equal(at(home), "~");
  // Another user's home begins with the same letters and is not this one.
  const other = join(root, "home", "adam");
  mkdirSync(other);
  assert.equal(at(other), other);
  assert.equal(fromHome("/srv/data", "/"), "/srv/data");
  assert.equal(fromHome("/srv/data", ""), "/srv/data");
  // A home written with a separator at its end is the same home.
  assert.deepEqual([fromHome("/home/ada/repo", "/home/ada/"), fromHome("/home/ada", "/home/ada//")], ["~/repo", "~"]);
});

test("a replacement store at the same host and paths cannot inherit a reviewed item's routing key", t => {
  const root = temporary(t), db = join(root, "decisions", "questions.sqlite");
  const seed = (origin: string) => {
    const store = new SqliteInboxStore(db);
    try {
      return store.ask(root, { sessionId: origin, toolCallId: origin, question: origin, options: [],
        recommended: [], recommendation: "", context: "" });
    } finally { store.close(); }
  };
  const attached = () => {
    const project = localProject("workstation", "ada", "/home/ada", root, root);
    const inbox = project.openInbox();
    try { return project.projectKey; } finally { inbox.close(); }
  };
  const original = seed("first"), key = attached();
  assert.equal(attached(), key);
  renameSync(db, `${db}.previous`);
  const replacement = seed("second");
  assert.equal(replacement.id, original.id);
  assert.equal(replacement.revision, original.revision);
  assert.notEqual(attached(), key);
  renameSync(db, `${db}.second`);
  copyFileSync(`${db}.previous`, db);
  assert.notEqual(attached(), key, "copied database no longer shares a backing file");
});

test("opting into the inbox retires a prompt-only route before it can address the store", t => {
  const root = temporary(t), db = join(root, "decisions", "questions.sqlite");
  const session = new MemorySession(), transport = new MemoryTransport();
  const bridge = new Bridge(session, { clock: new MemoryClock(), transport,
    credentials: () => ({ url: "ws://127.0.0.1", token: "dummy" }), project: () => localProject("test", "ada", "/home/ada", root, root) });
  t.after(() => bridge.stop());
  session.flags.prompts = true;
  bridge.start();
  const original = transport.sockets[0];
  original.accept();
  const before = bridge.connection().presence;
  assert.ok(before?.prompts && !before.inbox);
  assert.equal(existsSync(db), false);
  session.flags.inbox = true;
  bridge.refresh();
  assert.equal(original.isOpen(), false);
  transport.sockets[1].accept();
  const shared = bridge.connection().presence;
  assert.ok(shared?.inbox && shared.prompts);
  assert.notEqual(shared.projectKey, before.projectKey);
  original.events.received(JSON.stringify({ Dispatch: { ticket: "1", command: { Prompt: { text: "obsolete" } } } }));
  assert.deepEqual(session.prompts, []);
});

test("Pi worker and nested tool processes may not attach a bridge", () => {
  assert.equal(childProcess({}), false);
  for (const env of [{ PI_SUBAGENTS_WORKER: "1" }, { PI_SUBAGENTS_AGENT_ID: "child" }, { PI_SESSION_ID: "parent" }]) assert.ok(childProcess(env));
});
