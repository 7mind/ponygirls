import assert from "node:assert/strict";
import { test, type TestContext } from "node:test";
import { join } from "node:path";
import { Change_Answer, Change_Dismiss, Change_Done, Change_FollowUp, Change_Viewed } from "@ponygirls/reins-api/reins/api/Change.js";
import { Command_ListInbox, Command_ReadItem, Command_UpdateItem } from "@ponygirls/reins-api/reins/api/Command.js";
import { Content_Answer, Content_OperatorAction, Content_Question } from "@ponygirls/reins-api/reins/api/Content.js";
import { Failure } from "@ponygirls/reins-api/reins/api/Failure.js";
import { ItemStatus } from "@ponygirls/reins-api/reins/api/ItemStatus.js";
import { Result_Detail, Result_Page, Result_Refused, Result_Saved } from "@ponygirls/reins-api/reins/api/Result.js";
import type { InboxStore } from "../../ponygirls-inbox/src/store.ts";
import { ProjectInbox } from "../src/inbox.ts";
import { MemorySession } from "../src/memory.ts";
import { FILENAME, ReinsSettings, type Preferences } from "../src/settings.ts";
import { credentials, type TokenFile } from "../src/configuration.ts";

const scope = "/local/private/project";
const other = "/different/project";
function question(n: number) {
  return { question: `Which ${n}?`, context: `Why ${n}`, options: ["red", "blue"], recommended: [2],
    recommendation: "blue", sessionId: `closed-${n}`, toolCallId: `private-tool-${n}` };
}

export function inboxContract(name: string, open: (t: TestContext) => { reader: InboxStore; writer: InboxStore }) {
  test(`${name}: fixed project and published version isolate equal item IDs, including changes by another session`, t => {
    const { writer, reader } = open(t);
    const inbox = new ProjectInbox(reader, scope);
    const empty = inbox.inboxVersion();
    const first = writer.ask(scope, question(1));
    const populated = inbox.inboxVersion();
    assert.notEqual(populated, empty);
    const foreign = writer.ask(other, question(2));
    assert.equal(first.id, foreign.id);
    assert.equal(inbox.inboxVersion(), populated);
    assert.deepEqual(inbox.execute(new Command_UpdateItem(first.id, first.revision, new Change_Answer("my choice"))), new Result_Saved(first.id, first.revision + 1));
    assert.notEqual(inbox.inboxVersion(), populated);
    assert.deepEqual(writer.get(other, foreign.id), foreign);
    assert.deepEqual(inbox.execute(new Command_UpdateItem(first.id, first.revision, new Change_Dismiss(undefined))), new Result_Refused(Failure.Conflict));
    assert.deepEqual(inbox.execute(new Command_ReadItem("Q2", 0)), new Result_Refused(Failure.NotFound));
    const result = inbox.execute(new Command_ReadItem(first.id, 0));
    assert.ok(result instanceof Result_Detail);
    assert.deepEqual(result.item.content, new Content_Question(first.options, first.recommended, first.recommendation, "my choice"));
    assert.equal(result.item.summary.sessionId, first.sessionId);
    assert.equal(result.item.summary.createdAt, first.createdAt);
    assert.equal(result.item.summary.status, ItemStatus.Answered);
    assert.equal(result.item.summary.revision, first.revision + 1);
    assert.equal(result.item.title, first.question);
    assert.equal(result.item.context, first.context);
    assert.deepEqual(inbox.execute(new Command_UpdateItem(first.id, result.item.summary.revision, new Change_FollowUp("afterwards"))),
      new Result_Saved(first.id, first.revision + 2));
    assert.equal(writer.get(scope, first.id).status, "answered");
  });

  test(`${name}: pending oldest first, list all newest first, page boundaries and complete Unicode detail`, t => {
    const { writer, reader } = open(t);
    const inbox = new ProjectInbox(reader, scope);
    const title = "a".repeat(254) + "🐴".repeat(4);
    const first = writer.ask(scope, { ...question(0), question: title });
    const items = [first, ...Array.from({ length: 26 }, (_, n) => writer.ask(scope, question(n + 1)))];
    const last = items.at(-1)!;
    assert.deepEqual(inbox.execute(new Command_UpdateItem(last.id, last.revision, new Change_Dismiss(undefined))), new Result_Saved(last.id, last.revision + 1));
    const pending = inbox.execute(new Command_ListInbox(true, 0));
    assert.ok(pending instanceof Result_Page);
    assert.equal(pending.items.length, 25);
    assert.equal(pending.nextOffset, pending.items.length);
    assert.ok(pending.items[0].title.length <= 256 && pending.items[0].title.isWellFormed());
    const next = inbox.execute(new Command_ListInbox(true, pending.nextOffset));
    assert.ok(next instanceof Result_Page);
    assert.equal(next.nextOffset, undefined);
    assert.deepEqual(pending.items.concat(next.items).map(i => i.id), items.slice(0, -1).map(i => i.id));
    const all = inbox.execute(new Command_ListInbox(false, 0));
    assert.ok(all instanceof Result_Page);
    assert.deepEqual(all.items.map(i => i.id), items.toReversed().slice(0, all.items.length).map(i => i.id));
    const detail = inbox.execute(new Command_ReadItem(first.id, 0));
    assert.ok(detail instanceof Result_Detail);
    assert.equal(detail.item.title, title);
    assert.deepEqual(inbox.execute(new Command_ListInbox(false, items.length)), new Result_Page([], undefined));
  });

  test(`${name}: action blocker and paged activity, no marker or origin internals, kind checks and noted outcomes`, t => {
    const { writer, reader } = open(t);
    const inbox = new ProjectInbox(reader, scope);
    const action = writer.request(scope, { request: "merge", instructions: "step 1", context: "blocking", marker: "/secret/marker",
      sessionId: "closed", toolCallId: "tool-secret" });
    const id = action.id;
    let item = writer.discuss(scope, id, action.revision, { kind: "block", comment: "waiting" });
    for (let i = 1; i <= 6; i++) item = writer.discuss(scope, id, item.revision, { kind: "comment", comment: `follow ${i}` });
    const recent = inbox.execute(new Command_ReadItem(id, 0));
    assert.ok(recent instanceof Result_Detail);
    assert.equal(recent.item.summary.status, ItemStatus.Blocked);
    assert.equal(recent.item.blocker, "waiting");
    assert.deepEqual(recent.item.content, new Content_OperatorAction(action.instructions, undefined));
    assert.deepEqual(recent.item.activity.map(e => e.text), ["follow 2", "follow 3", "follow 4", "follow 5", "follow 6"]);
    const serialized = JSON.stringify(recent);
    for (const hidden of [action.toolCallId, action.marker!, scope]) assert.ok(!serialized.includes(hidden));
    assert.equal(recent.item.nextActivityOffset, recent.item.activity.length);
    const earlier = inbox.execute(new Command_ReadItem(id, recent.item.nextActivityOffset));
    assert.ok(earlier instanceof Result_Detail);
    assert.deepEqual(earlier.item.activity.map(e => e.text), ["waiting", "follow 1"]);
    assert.equal(earlier.item.nextActivityOffset, undefined);
    assert.deepEqual(inbox.execute(new Command_UpdateItem(id, item.revision, new Change_Answer("no"))), new Result_Refused(Failure.Invalid));
    const done = inbox.execute(new Command_UpdateItem(id, item.revision, new Change_Done("one")));
    assert.ok(done instanceof Result_Saved);
    const saved = inbox.execute(new Command_ReadItem(id, 0));
    assert.ok(saved instanceof Result_Detail);
    assert.equal(saved.item.blocker, undefined);
    assert.deepEqual(saved.item.content, new Content_OperatorAction(action.instructions, "one"));
    const dismiss = inbox.execute(new Command_UpdateItem(id, done.revision, new Change_Dismiss("two")));
    assert.ok(dismiss instanceof Result_Saved);
    assert.equal(writer.get(scope, id).status, "dismissed");
  });

  test(`${name}: an asked entry can be set aside, a late answer returns as unread then becomes viewed`, t => {
    const { writer, reader } = open(t);
    const inbox = new ProjectInbox(reader, scope);
    const asked = writer.pose(scope, { question: "Why?", context: "earlier", toolCallId: "create", sessionId: "closed" });
    const view = (revision: number) => inbox.execute(new Command_UpdateItem(asked.id, revision, new Change_Viewed()));
    assert.ok(view(asked.revision) instanceof Result_Saved);
    const reply = writer.respond(scope, { id: asked.id, sessionId: asked.sessionId, toolCallId: "answer", entryId: "private-entry", answer: "because" });
    const pending = inbox.execute(new Command_ListInbox(true, 0));
    assert.ok(pending instanceof Result_Page);
    assert.equal(pending.items[0].status, ItemStatus.Unread);
    const read = inbox.execute(new Command_ReadItem(asked.id, 0));
    assert.ok(read instanceof Result_Detail);
    assert.deepEqual(read.item.content, new Content_Answer(reply.answer!));
    assert.ok(!JSON.stringify(read).includes(reply.entryId!));
    assert.ok(view(reply.revision) instanceof Result_Saved);
    assert.deepEqual(inbox.execute(new Command_ListInbox(true, 0)), new Result_Page([], undefined));
  });
}

export function settingsContract(name: string, open: (t: TestContext) => { root: string; files: Preferences }) {
  function setup(t: TestContext) {
    const { root, files } = open(t);
    const session = new MemorySession();
    session.cwd = join(root, "project");
    const settings = () => new ReinsSettings(session, session, files, join(root, "agent"), ".pi", () => session.active);
    return { session, files, settings };
  }
  test(`${name}: save only staged fields, preserve concurrent changes and distinguish explicit session opt-in from inheritance`, t => {
    const { session, settings } = setup(t);
    const first = settings(), second = settings();
    const { signal } = new AbortController();
    assert.deepEqual(first.access(), { inbox: false, prompts: false });
    first.apply("global", [{ key: "inbox", op: "set", value: true }], signal);
    second.apply("global", [{ key: "prompts", op: "set", value: true }], signal);
    assert.deepEqual(first.access(), { inbox: true, prompts: true });
    first.apply("project", [{ key: "prompts", op: "set", value: false }], signal);
    assert.deepEqual(second.access(), { inbox: true, prompts: false });
    second.apply("session", [{ key: "prompts", op: "set", value: true }, { key: "inbox", op: "set", value: false }], signal);
    assert.deepEqual(settings().access(), { inbox: false, prompts: true });
    session.trusted = false;
    assert.deepEqual(settings().access(), { inbox: false, prompts: true });
    first.apply("session", [{ key: "inbox", op: "inherit" }], signal);
    assert.deepEqual(first.access(), { inbox: false, prompts: true });
    session.sessionId = "fork";
    assert.deepEqual(settings().access(), { inbox: false, prompts: false });
    session.trusted = true;
    assert.deepEqual(settings().access(), { inbox: true, prompts: false });
    settings().apply("project", [{ key: "prompts", op: "inherit" }], signal);
    assert.deepEqual(settings().access(), { inbox: true, prompts: true });
  });
  test(`${name}: never read/write an untrusted project; a cancelled or retired operation does not persist`, t => {
    const { session, files, settings } = setup(t);
    const subject = settings();
    const controller = new AbortController();
    const change = [{ key: "prompts", op: "set", value: true }] as const;
    const read = files.read.bind(files);
    session.trusted = false;
    files.read = path => { assert.notEqual(path, join(session.cwd, ".pi", FILENAME)); return read(path); };
    assert.throws(() => subject.apply("project", change, controller.signal));
    assert.equal(subject.access().prompts, false);
    const update = files.update.bind(files);
    files.update = (path, fn) => update(path, current => { controller.abort(); return fn(current); });
    assert.throws(() => subject.apply("global", change, controller.signal));
    assert.equal(subject.read().global.prompts, undefined);
    session.active = false;
    assert.throws(() => subject.apply("session", change, new AbortController().signal));
    assert.equal(session.entries.length, 0);
  });
}

export function credentialsContract(name: string, open: (t: TestContext) => { put(text: string): void; file: TokenFile; path: string }) {
  test(`${name}: bearer and WebSocket endpoint come only from the fixed operator inputs, reread on reconnect`, t => {
    const { file, path, put } = open(t);
    const config = (url: string) => credentials({ PI_REINS_TOKEN_FILE: path, PI_REINS_URL: url }, file)!;
    const secure = config("https://host.example:444/");
    const token = "_a-".repeat(14) + "z";
    put(`${token}\n`);
    assert.deepEqual(secure(), { url: "wss://host.example:444/api/v1/bridge", token });
    put("x".repeat(43));
    assert.notEqual(secure().token, token);
    assert.equal(config("http://[::1]:8000")().url, "ws://[::1]:8000/api/v1/bridge");
    for (const invalid of [token + "x", token + "\r\n", token + "\n\n", token.slice(1), " " + token, token.slice(1) + "!"]) {
      put(invalid);
      assert.throws(secure, error => error instanceof Error && !error.message.includes(invalid));
    }
  });
}
