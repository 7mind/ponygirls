import assert from "node:assert/strict";
import { execFile } from "node:child_process";
import { chmodSync, mkdtempSync, mkdirSync, readFileSync, rmSync, statSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { after, describe, test, type TestContext } from "node:test";
import { storageKey } from "../src/backend.ts";
import { PostgresInboxStore } from "../src/postgres.ts";
import { ownedPostgres } from "./postgres-fixture.ts";
import { promisify } from "node:util";
import {
	INBOX_LIMITS,
	InboxStoreError,
	MemoryInboxStore,
	SqliteInboxStore,
	awaitsMarker,
	blockerOf,
	type Answer,
	type AskInput,
	type InboxItem,
	type InboxStore,
	type OperatorAction,
	type Question,
	type RequestInput,
	type Resolution,
} from "../src/store.ts";
import { SqliteDecisionStore as StoreV1 } from "./fixtures/decisions-store-v1.ts";

const execute = promisify(execFile);
const storeUrl = new URL("../src/store.ts", import.meta.url).href;

function input(overrides?: Partial<AskInput>): AskInput {
	return {
		question: "Which database should we use?",
		context: "The application runs locally.\nDurability matters.",
		options: ["SQLite", "PostgreSQL"],
		recommended: [1],
		recommendation: "SQLite: no separate server is needed.",
		sessionId: "session-1",
		toolCallId: "call-1",
		...overrides,
	};
}

function request(overrides?: Partial<RequestInput>): RequestInput {
	return {
		request: "Merge MR !12 into trunk",
		instructions: "1. Open the merge request.\n2. Press **Merge**.",
		context: "The assistant may not merge; the next part waits on it.",
		marker: null,
		sessionId: "session-1",
		toolCallId: "request-1",
		...overrides,
	};
}

const pending: Resolution = { status: "pending" };
const dismissed: Resolution = { status: "dismissed", note: null };
const answered = (answer: string): Resolution => ({ status: "answered", answer });
const done = (note: string | null): Resolution => ({ status: "done", note });
/** Narrowing for results the test knows the kind of. */
function asQuestion(item: InboxItem): Question {
	assert.equal(item.kind, "question");
	return item as Question;
}
function asAction(item: InboxItem): OperatorAction {
	assert.equal(item.kind, "action");
	return item as OperatorAction;
}

function errorCode(code: string): (error: unknown) => boolean {
	return (error) => error instanceof InboxStoreError && error.code === code;
}

function temporary(t: TestContext): string {
	const directory = mkdtempSync(join(tmpdir(), "pi-decisions-store-"));
	t.after(() => rmSync(directory, { recursive: true, force: true }));
	return directory;
}

function databasePath(t: TestContext): string {
	return join(temporary(t), "decisions", "questions.sqlite");
}

// Run the same rules without exposing the implementation to the cases.
const postgres = await ownedPostgres();
after(() => postgres.stop());
for (const adapter of [
	{ name: "memory", create: (_t: TestContext): InboxStore => new MemoryInboxStore() },
	{ name: "sqlite", create: (t: TestContext): InboxStore => new SqliteInboxStore(databasePath(t)) },
	{ name: "postgres", create: (): InboxStore => new PostgresInboxStore(postgres.create().path) },
]) {
	describe(`${adapter.name}: shared InboxStore contract`, () => {
		function fresh(t: TestContext): InboxStore {
			const store = adapter.create(t);
			t.after(() => store.close());
			return store;
		}

		test("answers have their own numbers; /question entries are answered once, and the same answer again returns the entry", (t) => {
			const store = fresh(t);
			store.ask("p", input());
			const asked = store.pose("p", { question: "Why does the badge flicker?", context: "Pushed the branch.", sessionId: "s", toolCallId: "question:1" });
			assert.deepEqual(asked, {
				kind: "answer", id: "A1", project: "p", number: 1, question: "Why does the badge flicker?", answer: null, context: "Pushed the branch.",
				entryId: null, status: "asked", revision: 1, createdAt: asked.createdAt, updatedAt: asked.createdAt, activity: [], sessionId: "s", toolCallId: "question:1",
			});
			assert.deepEqual(store.pose("p", { question: "Other text", context: "", sessionId: "s", toolCallId: "question:1" }), asked, "a pose is idempotent by origin");
			assert.throws(() => store.resolve("p", "A1", 1, { status: "unread" }), errorCode("validation"), "nothing unread before the answer");
			const aside = store.resolve("p", "A1", 1, { status: "viewed" }) as Answer;
			assert.deepEqual([aside.status, aside.answer, aside.revision], ["viewed", null, 2], "the user can set an unanswered entry aside");
			assert.throws(() => store.resolve("p", "A1", 2, { status: "unread" }), errorCode("validation"), "and it cannot become unread without an answer");
			const saved = store.respond("p", { id: "A1", answer: "The pane asks for a frame too early.", entryId: "entry-7", sessionId: "s", toolCallId: "call-9" });
			assert.equal(saved.status, "unread", "a late answer is unread again");
			assert.equal(saved.revision, 3);
			assert.equal(saved.answer, "The pane asks for a frame too early.");
			assert.equal(saved.entryId, "entry-7");
			assert.equal(saved.question, "Why does the badge flicker?");
			assert.deepEqual(store.get("p", "A1"), saved);
			assert.deepEqual(store.respond("p", { id: "A1", answer: "The pane asks for a frame too early.", entryId: null, sessionId: "s", toolCallId: "call-9" }), saved, "a replay returns it");
			assert.throws(() => store.respond("p", { id: "A1", answer: "Another answer.", entryId: null, sessionId: "s", toolCallId: "call-10" }), errorCode("conflict"));
			assert.throws(() => store.respond("p", { id: "Q1", answer: "x", entryId: null, sessionId: "s", toolCallId: "call-11" }), errorCode("validation"));
			assert.throws(() => store.respond("p", { id: "A9", answer: "x", entryId: null, sessionId: "s", toolCallId: "call-12" }), errorCode("not_found"));
			assert.deepEqual(store.get("p", "A1"), saved, "refused answers change nothing");
		});

		test("an answer without an entry is created unread, once per origin, and is marked viewed and unread with compare-and-swap", (t) => {
			const store = fresh(t);
			const created = store.respond("p", { id: null, question: "What is a leaf?", answer: "A partition of the index.", context: "", entryId: null, sessionId: "s", toolCallId: "call-1" });
			assert.equal(created.id, "A1");
			assert.equal(created.status, "unread");
			assert.equal(created.revision, 1);
			assert.deepEqual(store.respond("p", { id: null, question: "Q", answer: "Other", context: "", entryId: null, sessionId: "s", toolCallId: "call-1" }), created);
			assert.equal(store.respond("p", { id: null, question: "Q2", answer: "Two", context: "", entryId: "e", sessionId: "s", toolCallId: "call-2" }).id, "A2");
			const viewed = store.resolve("p", "A1", 1, { status: "viewed" });
			assert.deepEqual([viewed.status, viewed.revision], ["viewed", 2]);
			assert.throws(() => store.resolve("p", "A1", 1, { status: "unread" }), errorCode("conflict"));
			assert.equal(store.resolve("p", "A1", 2, { status: "unread" }).status, "unread");
			for (const resolution of [pending, dismissed, answered("x"), done(null)]) {
				assert.throws(() => store.resolve("p", "A1", 3, resolution), errorCode("validation"), resolution.status);
			}
			store.ask("p", input());
			assert.throws(() => store.resolve("p", "Q1", 1, { status: "viewed" }), errorCode("validation"), "only answers are viewed");
			assert.deepEqual(store.list("p").map((item) => item.id).sort(), ["A1", "A2", "Q1"], "all kinds in one list");
		});

		test("follow-ups on asked, unread and viewed answers preserve their text, reply and read state", (t) => {
			const store = fresh(t);
			const asked = store.pose("p", { question: "Why is the export shorter?", context: "Ran the export.", sessionId: "s", toolCallId: "question:export" });
			const addFollowUp = (item: InboxItem, comment: string): InboxItem => {
				const update = { kind: "comment", comment } as const;
				const saved = store.discuss("p", item.id, item.revision, update);
				assert.deepEqual(saved, { ...item, revision: item.revision + 1, updatedAt: saved.updatedAt,
					activity: [...item.activity, { ...update, revision: item.revision + 1, at: saved.updatedAt }] });
				assert.throws(() => store.discuss("p", item.id, item.revision, update), errorCode("conflict"));
				assert.throws(() => store.discuss("p", item.id, saved.revision, { kind: "block", comment }), errorCode("validation"));
				assert.deepEqual(store.get("p", item.id), saved);
				return saved;
			};
			const initial = addFollowUp(asked, "This was the compact export.");
			const late = store.respond("p", { id: asked.id, answer: "Blank lines are skipped.", entryId: "entry-7", sessionId: "s", toolCallId: "reply" });
			assert.equal(late.revision, initial.revision + 1);
			assert.deepEqual(late.activity, initial.activity);
			assert.deepEqual(store.get("p", asked.id), late);
			const unread = addFollowUp(late, "Only leading blank lines?");
			const viewed = store.resolve("p", asked.id, unread.revision, { status: "viewed" });
			assert.deepEqual(viewed.activity, unread.activity);
			const followed = addFollowUp(viewed, "What about quoted empty fields?\nThose contain quotes.");
			assert.deepEqual(store.list("p"), [followed]);
		});

		test("answer input is validated", (t) => {
			const store = fresh(t);
			const respond = { id: null, question: "Q", answer: "A", context: "", entryId: null, sessionId: "s", toolCallId: "c" } as const;
			for (const bad of [{ answer: " " }, { question: "" }, { answer: "x".repeat(INBOX_LIMITS.response + 1) }, { question: "x".repeat(INBOX_LIMITS.userQuestion + 1) }, { entryId: "" }, { sessionId: "" }]) {
				assert.throws(() => store.respond("p", { ...respond, ...bad } as never), errorCode("validation"), JSON.stringify(bad).slice(0, 40));
			}
			assert.throws(() => store.pose("p", { question: " ", context: "", sessionId: "s", toolCallId: "c" }), errorCode("validation"));
			assert.deepEqual(store.list("p"), []);
		});

		test("empty projects are isolated and missing questions are explicit errors", (t) => {
			const store = fresh(t);
			assert.deepEqual(store.list("project-a"), []);
			assert.throws(() => store.get("project-a", "Q1"), errorCode("not_found"));
			store.ask("project-a", input());
			assert.deepEqual(store.list("project-b"), []);
			assert.throws(() => store.get("project-b", "Q1"), errorCode("not_found"));
		});

		test("allocates independent project numbers and preserves the complete payload", (t) => {
			const store = fresh(t);
			const question = input();
			const first = store.ask("project-a", question);
			assert.deepEqual(first, {
				...question, kind: "question", id: "Q1", number: 1, project: "project-a", status: "pending", answer: null,
				revision: 1, createdAt: first.createdAt, updatedAt: first.createdAt, activity: [],
			});
			assert.equal(new Date(first.createdAt).toISOString(), first.createdAt);
			assert.equal(store.ask("project-a", input({ toolCallId: "call-2" })).id, "Q2");
			assert.equal(store.ask("project-b", question).id, "Q1");
			assert.deepEqual(store.get("project-a", "Q1"), first);
			assert.deepEqual(store.list("project-a").map((d) => d.id), ["Q1", "Q2"]);
		});

		test("a conditional ask checks the public question revision only for a new origin", (t) => {
			const store = fresh(t);
			const original = store.ask("a", input());
			const closed = store.resolve("a", original.id, original.revision, dismissed);
			const next = input({ toolCallId: "next", question: "Which version?" });
			const reopened = store.resolve("a", closed.id, closed.revision, pending);
			const before = store.generation();
			assert.throws(() => store.askIfUnchanged("a", next, closed), errorCode("conflict"));
			assert.equal(store.generation(), before);
			assert.deepEqual(store.list("a"), [reopened]);

			const retired = store.resolve("a", reopened.id, reopened.revision, dismissed);
			const updated = store.discuss("a", retired.id, retired.revision, { kind: "comment", comment: "See the new requirements" });
			assert.throws(() => store.askIfUnchanged("a", next, retired), errorCode("conflict"));
			const created = store.askIfUnchanged("a", next, updated);
			assert.equal(created.id, "Q2");
			const saved = store.resolve("a", created.id, created.revision, answered("Latest"));
			const current = store.resolve("a", updated.id, updated.revision, pending);
			assert.deepEqual(store.askIfUnchanged("a", next, updated), saved);
			assert.deepEqual(store.ask("a", next), saved);
			assert.deepEqual(store.askIfUnchanged("a", input(), closed), current);
			assert.deepEqual(store.list("a"), [current, saved]);
		});

		test("a conditional ask requires a question in the same project and a valid revision", (t) => {
			const store = fresh(t);
			const foreign = store.ask("b", input());
			const action = store.request("a", request());
			const answer = store.pose("a", input());
			const before = store.generation();
			assert.throws(() => store.askIfUnchanged("a", input(), foreign), errorCode("not_found"));
			for (const guard of [action, answer, { id: "Q0", revision: 1 }, { id: "Q1", revision: 0 }]) {
				assert.throws(() => store.askIfUnchanged("a", input(), guard), errorCode("validation"));
			}
			assert.equal(store.generation(), before);
			assert.deepEqual(store.list("b"), [foreign]);
			assert.equal(store.ask("a", input()).id, "Q1");
			store.close();
			assert.throws(() => store.askIfUnchanged("a", input(), {} as never), errorCode("closed"));
		});

		if (adapter.name === "MemoryInboxStore") {
			test("storageKey identifies an in-memory store without touching sqlitePath", () => {
				const store = new MemoryInboxStore();
				assert.equal(storageKey(store, "/nonexistent/inbox.sqlite"), `memory:${store.storeIdentity()}`);
			});
		}

		test("asks are idempotent by project, session, and tool call, including after answering", (t) => {
			const store = fresh(t);
			const first = store.ask("a", input());
			assert.deepEqual(store.ask("a", input({ question: "Replacement?", options: [], recommended: [] })), first);
			const saved = store.resolve("a", first.id, first.revision, answered("Use SQLite"));
			assert.deepEqual(store.ask("a", input()), saved);
			assert.equal(store.ask("a", input({ sessionId: "session-2" })).id, "Q2");
			assert.equal(store.ask("a", input({ toolCallId: "call-2" })).id, "Q3");
			assert.equal(store.ask("b", input()).id, "Q1");
		});

		test("deduplication does not confuse delimiter-containing identities", (t) => {
			const store = fresh(t);
			assert.equal(store.ask("a", input({ sessionId: "b:c", toolCallId: "d" })).id, "Q1");
			assert.equal(store.ask("a", input({ sessionId: "b", toolCallId: "c:d" })).id, "Q2");
			assert.equal(store.ask("a:b", input({ sessionId: "c", toolCallId: "d" })).id, "Q1");
		});

		test("input and returned snapshots cannot mutate stored question content or options", (t) => {
			const store = fresh(t);
			const question = input();
			const created = store.ask("a", question);
			question.options.push("Injected input");
			question.question = "Injected question";
			question.recommended.push(2);
			created.options[0] = "Injected return";
			created.recommended[0] = 2;
			created.question = "Injected return";
			const read = asQuestion(store.get("a", "Q1"));
			read.options.length = 0;
			read.recommended.length = 0;
			const listed = store.list("a").map(asQuestion);
			listed[0]!.options.push("Injected listing");
			listed[0]!.status = "dismissed";
			const resolved = asQuestion(store.resolve("a", "Q1", 1, answered("answer")));
			resolved.options.push("Injected resolution");
			const saved = asQuestion(store.get("a", "Q1"));
			assert.equal(saved.question, input().question);
			assert.deepEqual(saved.options, input().options);
			assert.deepEqual(saved.recommended, input().recommended);
			assert.equal(saved.status, "answered");
		});

		test("answers may be edited, dismissed, and reopened without rewriting question metadata", (t) => {
			const store = fresh(t);
			const original = store.ask("a", input());
			let current = original;
			for (const resolution of [answered("SQLite"), answered("Actually PostgreSQL"), pending, dismissed, pending, answered("Final answer"), dismissed]) {
				const previous = current;
				current = asQuestion(store.resolve("a", "Q1", previous.revision, resolution));
				assert.equal(current.revision, previous.revision + 1);
				assert.equal(current.status, resolution.status);
				assert.equal(current.answer, resolution.status === "answered" ? resolution.answer : null);
				assert.equal(current.createdAt, original.createdAt);
				assert.ok(current.updatedAt >= original.updatedAt);
				assert.deepEqual({ ...current, status: original.status, answer: original.answer, revision: 1, updatedAt: original.updatedAt }, original);
			}
			assert.deepEqual(store.list("a"), [current]);
		});

		test("a stale revision cannot clobber an answer and failed CAS leaves the store usable", (t) => {
			const store = fresh(t);
			store.ask("a", input());
			const first = store.resolve("a", "Q1", 1, answered("First writer"));
			assert.throws(() => store.resolve("a", "Q1", 1, answered("Stale writer")), errorCode("conflict"));
			assert.deepEqual(store.get("a", "Q1"), first);
			assert.equal(store.resolve("a", "Q1", first.revision, pending).revision, 3);
			assert.throws(() => store.resolve("b", "Q1", 1, dismissed), errorCode("not_found"));
		});

		test("timestamps preserve creation and track every successful edit, not reads or rejected writes", (t) => {
			t.mock.timers.enable({ apis: ["Date"], now: Date.parse("2026-01-01T00:00:00Z") });
			const store = fresh(t);
			const original = store.ask("a", input());
			assert.equal(original.createdAt, new Date().toISOString());
			for (const resolution of [answered("First"), answered("Edited"), dismissed, pending, pending]) {
				t.mock.timers.tick(60_000);
				const before = store.get("a", "Q1");
				const saved = store.resolve("a", "Q1", before.revision, resolution);
				assert.equal(saved.createdAt, original.createdAt);
				assert.equal(saved.updatedAt, new Date().toISOString());
				assert.notEqual(saved.updatedAt, before.updatedAt);
				t.mock.timers.tick(60_000);
				assert.throws(() => store.resolve("a", "Q1", before.revision, dismissed), errorCode("conflict"));
				assert.deepEqual(store.ask("a", input()), saved);
				assert.deepEqual(store.list("a"), [saved]);
			}
		});

		test("same-value saves also advance revision", (t) => {
			const store = fresh(t);
			store.ask("a", input());
			assert.equal(store.resolve("a", "Q1", 1, pending).revision, 2);
			assert.throws(() => store.resolve("a", "Q1", 1, pending), errorCode("conflict"));
		});

		test("invalid ask payloads fail without consuming sequence numbers", (t) => {
			const store = fresh(t);
			const invalid = [
				{ question: " \n" }, { question: "x".repeat(INBOX_LIMITS.question + 1) },
				{ question: "has\0NUL" }, { context: "x".repeat(INBOX_LIMITS.context + 1) },
				{ recommendation: "x".repeat(INBOX_LIMITS.recommendation + 1) },
				{ options: new Array(2) }, { options: [" "] }, { options: ["x".repeat(INBOX_LIMITS.option + 1)] },
				{ options: Array(INBOX_LIMITS.options + 1).fill("x") }, { options: "not an array" },
				{ sessionId: "" }, { toolCallId: "" }, { toolCallId: "x".repeat(INBOX_LIMITS.toolCallId + 1) },
				{ question: null }, { context: null }, { recommendation: undefined }, { options: [4] },
				{ recommended: [0] }, { recommended: [3] }, { recommended: [1, 1] }, { recommended: [1.5] }, { recommended: ["1"] },
				{ recommended: [1, 2, 1] }, { recommended: null }, { recommended: "1" }, { recommended: new Array(1) },
				{ options: [], recommended: [1] },
			];
			for (const override of invalid) {
				assert.throws(() => store.ask("a", input(override as Partial<AskInput>)), errorCode("validation"));
			}
			assert.throws(() => store.ask("a", null as unknown as AskInput), errorCode("validation"));
			assert.throws(() => store.ask("", input()), errorCode("validation"));
			assert.deepEqual(store.list("a"), []);
			assert.equal(store.ask("a", input()).id, "Q1");
		});

		test("accepts exact content bounds and empty optional explanatory fields", (t) => {
			const store = fresh(t);
			const question = input({
				question: "q".repeat(INBOX_LIMITS.question), context: "c".repeat(INBOX_LIMITS.context),
				options: Array(INBOX_LIMITS.options).fill("o".repeat(INBOX_LIMITS.option)),
				recommendation: "r".repeat(INBOX_LIMITS.recommendation),
			});
			const created = store.ask("a", question);
			assert.equal(created.question, question.question);
			assert.equal(asQuestion(store.resolve("a", "Q1", 1, answered("a".repeat(INBOX_LIMITS.answer)))).answer?.length, INBOX_LIMITS.answer);
			const minimal = store.ask("a", input({ context: "", recommendation: "", options: [], recommended: [], toolCallId: "minimal" }));
			assert.deepEqual(minimal.options, []);
		});

		test("invalid answers, statuses, and revisions never change the record", (t) => {
			const store = fresh(t);
			const original = store.ask("a", input());
			for (const resolution of [
				{ status: "answered", answer: null }, { status: "answered", answer: "" }, { status: "answered", answer: " \n\t" }, { status: "answered" },
				{ status: "answered", answer: "x".repeat(INBOX_LIMITS.answer + 1) }, { status: "answered", answer: "NUL\0" },
				{ status: "dismissed", note: "a dismissed question records no text" }, { status: "dismissed" }, { status: "done", note: null },
				{ status: "unknown" }, null, "answered",
			]) {
				assert.throws(() => store.resolve("a", "Q1", 1, resolution as Resolution), errorCode("validation"), JSON.stringify(resolution));
			}
			for (const revision of [0, -1, 1.5, NaN, Infinity, Number.MAX_SAFE_INTEGER + 1]) {
				assert.throws(() => store.resolve("a", "Q1", revision, pending), errorCode("validation"));
			}
			assert.deepEqual(store.get("a", "Q1"), original);
			assert.equal(store.resolve("a", "Q1", 1, answered("valid")).revision, 2);
		});

		test("rejects malformed IDs and empty projects consistently", (t) => {
			const store = fresh(t);
			store.ask("a", input());
			for (const id of ["Q0", "Q01", "q1", "Q-1", "Q1.0", "Q1x", "", "Q9007199254740992", "OA0", "OA01", "oa1", "O1", "B1", "A0", "A01", "a1", "OAQ1", "QOA1", "OA1 ", "OA9007199254740992"]) {
				assert.throws(() => store.get("a", id), errorCode("validation"));
				assert.throws(() => store.resolve("a", id, 1, pending), errorCode("validation"));
			}
			assert.throws(() => store.list(" \t"), errorCode("validation"));
			assert.throws(() => store.get("", "Q1"), errorCode("validation"));
		});

		test("close is idempotent and rejects future operations", (t) => {
			const store = fresh(t);
			store.close();
			store.close();
			assert.throws(() => store.ask("a", input()), errorCode("closed"));
			assert.throws(() => store.list("a"), errorCode("closed"));
			assert.throws(() => store.get("a", "Q1"), errorCode("closed"));
			assert.throws(() => store.request("a", request()), errorCode("closed"));
			assert.throws(() => store.resolve("a", "Q1", 1, pending), errorCode("closed"));
			assert.throws(() => store.generation(), errorCode("closed"));
		});

		test("operator actions have their own numbers and ids beside questions, and keep the complete request", (t) => {
			const store = fresh(t);
			const payload = request();
			store.ask("a", input());
			const first = store.request("a", payload);
			assert.deepEqual(first, {
				...payload, kind: "action", id: "OA1", number: 1, project: "a", status: "pending", note: null, closedOnMarker: false,
				revision: 1, createdAt: first.createdAt, updatedAt: first.createdAt, activity: [],
			});
			assert.equal(store.ask("a", input({ toolCallId: "call-2" })).id, "Q2");
			assert.equal(store.request("a", request({ toolCallId: "request-2" })).id, "OA2");
			assert.equal(store.request("b", payload).id, "OA1");
			assert.deepEqual(store.get("a", "OA1"), first);
			assert.equal(store.get("a", "Q1").kind, "question");
			assert.throws(() => store.get("a", "OA3"), errorCode("not_found"));
			assert.throws(() => store.get("c", "OA1"), errorCode("not_found"));
			const minimal = store.request("a", request({ instructions: "", context: "", toolCallId: "minimal" }));
			assert.deepEqual([minimal.instructions, minimal.context], ["", ""]);
		});

		test("requests are idempotent by project, session and tool call, apart from asks of the same call", (t) => {
			const store = fresh(t);
			const first = store.request("a", request({ toolCallId: "shared" }));
			assert.deepEqual(store.request("a", request({ toolCallId: "shared", request: "Something else" })), first);
			assert.equal(store.ask("a", input({ toolCallId: "shared" })).id, "Q1", "an ask of the same call is another item");
			const reported = store.resolve("a", first.id, first.revision, done(null));
			assert.deepEqual(store.request("a", request({ toolCallId: "shared" })), reported);
			assert.equal(store.request("a", request({ toolCallId: "shared", sessionId: "session-2" })).id, "OA2");
		});

		test("an action is reported done or dismissed with an optional note, and reopening withdraws the note", (t) => {
			const store = fresh(t);
			const original = store.request("a", request());
			let current = original;
			for (const resolution of [done("Merged at 09:10."), done(null), done("Revised note"), pending, { status: "dismissed", note: "Not needed any more" } as Resolution, dismissed, pending, done(null)]) {
				const previous = current;
				current = asAction(store.resolve("a", "OA1", previous.revision, resolution));
				assert.equal(current.revision, previous.revision + 1);
				assert.equal(current.status, resolution.status);
				assert.equal(current.note, resolution.status === "pending" ? null : (resolution as { note: string | null }).note);
				assert.deepEqual({ ...current, status: "pending", note: null, revision: 1, updatedAt: original.updatedAt }, original);
			}
			assert.deepEqual(store.list("a"), [current]);
			assert.throws(() => store.resolve("a", "OA1", 1, done(null)), errorCode("conflict"));
			assert.deepEqual(store.get("a", "OA1"), current);
		});

		test("a resolution of the other kind, an empty note and oversized fields never change an action", (t) => {
			const store = fresh(t);
			const original = store.request("a", request());
			for (const resolution of [
				{ status: "answered", answer: "yes" }, { status: "done", note: "" }, { status: "done", note: " \n" }, { status: "done" },
				{ status: "done", note: "x".repeat(INBOX_LIMITS.note + 1) }, { status: "dismissed", note: "NUL\0" }, { status: "dismissed", note: 4 },
				{ status: "unknown", note: null }, null,
			]) {
				assert.throws(() => store.resolve("a", "OA1", 1, resolution as Resolution), errorCode("validation"), JSON.stringify(resolution));
			}
			assert.deepEqual(store.get("a", "OA1"), original);
			assert.equal(asAction(store.resolve("a", "OA1", 1, done("n".repeat(INBOX_LIMITS.note)))).note?.length, INBOX_LIMITS.note);
			for (const override of [
				{ request: " \n" }, { request: "x".repeat(INBOX_LIMITS.request + 1) }, { request: "has\0NUL" }, { request: null },
				{ instructions: "x".repeat(INBOX_LIMITS.instructions + 1) }, { instructions: null }, { context: "x".repeat(INBOX_LIMITS.context + 1) },
				{ sessionId: "" }, { toolCallId: "" },
			]) {
				assert.throws(() => store.request("a", request({ toolCallId: "invalid", ...override } as Partial<RequestInput>)), errorCode("validation"), JSON.stringify(override).slice(0, 60));
			}
			assert.throws(() => store.request("a", null as unknown as RequestInput), errorCode("validation"));
			assert.equal(store.request("a", request({ toolCallId: "next" })).id, "OA2", "refused requests consume no number");
			const exact = store.request("a", request({ request: "r".repeat(INBOX_LIMITS.request), instructions: "i".repeat(INBOX_LIMITS.instructions), toolCallId: "exact" }));
			assert.equal(exact.instructions.length, INBOX_LIMITS.instructions);
		});

		test("an action keeps the marker it was requested with, and a marker that is no absolute file path is refused", (t) => {
			const store = fresh(t);
			const marked = store.request("a", request({ marker: "/tmp/exchange/u/job 1.done" }));
			assert.deepEqual([marked.marker, marked.closedOnMarker, marked.status, marked.revision], ["/tmp/exchange/u/job 1.done", false, "pending", 1]);
			assert.deepEqual(store.get("a", "OA1"), marked);
			assert.deepEqual(store.list("a"), [marked]);
			for (const marker of ["job.done", "./job.done", "", " ", "/tmp/exchange/u/", "/tmp/a\nb.done", "/tmp/a\rb.done", "/tmp/a\0b.done", "/tmp/a\tb.done", "/tmp/a\x7fb.done",
				"/tmp/a\u0085b.done", "/tmp/a\u009fb.done", "/tmp/a\u2028b.done", "/tmp/a\u2029b.done", `/${"m".repeat(INBOX_LIMITS.marker)}`, 7, undefined]) {
				assert.throws(() => store.request("a", request({ toolCallId: "invalid", marker } as Partial<RequestInput>)), errorCode("validation"), JSON.stringify(marker)?.slice(0, 40));
			}
			assert.equal(store.request("a", request({ toolCallId: "next" })).id, "OA2", "refused requests consume no number");
			assert.equal(store.request("a", request({ toolCallId: "exact", marker: `/${"m".repeat(INBOX_LIMITS.marker - 1)}` })).marker?.length, INBOX_LIMITS.marker);
		});

		test("an action that nobody resolved is closed on its marker, as done, without a note, and says so until it changes", (t) => {
			const store = fresh(t);
			const original = store.request("a", request({ marker: "/x/job.done" }));
			assert.equal(awaitsMarker(original), true);
			assert.equal(awaitsMarker(store.request("a", request({ toolCallId: "unmarked" }))), false, "an action without a marker waits for none");
			assert.equal(awaitsMarker(store.ask("a", input())), false);
			const before = store.generation();
			const closed = store.closeOnMarker("a", "OA1");
			assert.equal(awaitsMarker(closed), false);
			assert.deepEqual(closed, { ...original, status: "done", note: null, closedOnMarker: true, revision: 2, updatedAt: closed.updatedAt });
			assert.deepEqual(store.get("a", "OA1"), closed);
			assert.notEqual(store.generation(), before);
			assert.throws(() => store.closeOnMarker("a", "OA1"), errorCode("conflict"), "closed once");
			assert.deepEqual(store.get("a", "OA1"), closed);
			// The user's later word replaces the closing: a note, and then a reopening.
			const reported = asAction(store.resolve("a", "OA1", 2, done("Ran it; it failed on the second step.")));
			assert.deepEqual([reported.status, reported.closedOnMarker, reported.marker, reported.revision], ["done", false, "/x/job.done", 3]);
			const reopened = asAction(store.resolve("a", "OA1", 3, pending));
			assert.deepEqual([reopened.status, reopened.closedOnMarker, reopened.revision], ["pending", false, 4]);
			assert.equal(awaitsMarker(reopened), false, "pending again, and the user's to close");
			assert.throws(() => store.closeOnMarker("a", "OA1"), errorCode("conflict"), "a reopened action is the user's to close");
			assert.deepEqual(store.get("a", "OA1"), reopened);
		});

		test("the user's word comes first: a resolved action, one without a marker and a question are not closed on a marker", (t) => {
			const store = fresh(t);
			const dismissedFirst = store.request("a", request({ marker: "/x/first.done" }));
			const stays = store.resolve("a", dismissedFirst.id, 1, { status: "dismissed", note: "Not needed" });
			assert.throws(() => store.closeOnMarker("a", "OA1"), errorCode("conflict"));
			assert.deepEqual(store.get("a", "OA1"), stays);
			const unmarked = store.request("a", request({ toolCallId: "unmarked" }));
			assert.throws(() => store.closeOnMarker("a", unmarked.id), errorCode("validation"));
			assert.deepEqual(store.get("a", unmarked.id), unmarked);
			const question = store.ask("a", input());
			assert.throws(() => store.closeOnMarker("a", question.id), errorCode("validation"));
			assert.deepEqual(store.get("a", question.id), question);
			assert.throws(() => store.closeOnMarker("a", "OA9"), errorCode("not_found"));
			assert.throws(() => store.closeOnMarker("b", "OA1"), errorCode("not_found"));
			assert.throws(() => store.closeOnMarker("a", "oa1"), errorCode("validation"));
		});

		test("questions and actions remain open through discussion, with durable ordered activity", (t) => {
			const store = fresh(t);
			const originals = [store.ask("a", input()), store.request("a", request())];
			const discussion = [
				{ kind: "comment", comment: "Can we check the dependency first?" },
				{ kind: "block", comment: "Waiting for review." },
				{ kind: "comment", comment: "I sent the patch.\nNo reply yet." },
				{ kind: "block", comment: "Review received; waiting for operations." },
				{ kind: "unblock" },
			] as const;
			for (const original of originals) {
				let item: InboxItem = original;
				for (const [index, update] of discussion.entries()) {
					const generation = store.generation();
					item = store.discuss("a", original.id, item.revision, update);
					assert.equal(item.status, ["pending", "blocked", "blocked", "blocked", "pending"][index]);
					assert.equal(item.kind === "action" ? item.note : item.answer, null);
					assert.equal(item.revision, index + 2);
					assert.equal(item.createdAt, original.createdAt);
					assert.deepEqual(item.activity.at(-1), { ...update, revision: item.revision, at: item.updatedAt });
					assert.notEqual(store.generation(), generation);
					assert.throws(() => store.discuss("a", item.id, item.revision - 1, update), errorCode("conflict"));
				}
				assert.deepEqual(store.list("a").find((record) => record.id === item.id), item);
				const blocked = store.discuss("a", item.id, item.revision, { kind: "block", comment: "A new dependency" });
				assert.throws(() => store.resolve("a", item.id, blocked.revision, pending), /use unblock/);
				assert.deepEqual(store.get("a", item.id), blocked);
				const closed = store.resolve("a", item.id, blocked.revision, item.kind === "question" ? answered("Yes") : done("Reported"));
				assert.equal(closed.status, item.kind === "question" ? "answered" : "done");
				assert.deepEqual(closed.activity, blocked.activity);
				const followUp = { kind: "comment", comment: "Can we revisit this next week?" } as const;
				const followed = store.discuss("a", item.id, closed.revision, followUp);
				assert.deepEqual(followed, { ...closed, revision: closed.revision + 1, updatedAt: followed.updatedAt,
					activity: [...closed.activity, { ...followUp, revision: followed.revision, at: followed.updatedAt }] });
				assert.equal(blockerOf(followed), null, "a follow-up does not restore an earlier blocker");
				assert.throws(() => store.discuss("a", item.id, followed.revision, { kind: "block", comment: "Too late" }), errorCode("validation"));
				const reopened = store.resolve("a", item.id, followed.revision, pending);
				assert.equal(reopened.status, "pending", "a cleared blocker does not reappear after reopening");
				const commented = store.discuss("a", item.id, reopened.revision, { kind: "comment", comment: "Open again." });
				assert.equal(commented.status, "pending", "old blockers stay cleared even after a new comment");
			}
		});

		test("discussion requires valid text and unblocking requires an active blocker", (t) => {
			const store = fresh(t);
			for (const item of [store.ask("a", input()), store.request("a", request())]) {
				for (const comment of ["", " \n", "bad\0text", "a".repeat(2_001)]) {
					assert.throws(() => store.discuss("a", item.id, item.revision, { kind: "comment", comment }), errorCode("validation"));
					assert.throws(() => store.discuss("a", item.id, item.revision, { kind: "block", comment }), errorCode("validation"));
				}
				assert.throws(() => store.discuss("a", item.id, item.revision, { kind: "unblock" }), errorCode("validation"));
				assert.deepEqual(store.get("a", item.id), item);
			}
		});

		test("an ordinary comment leaves a completion marker armed, but a user block takes over completion", (t) => {
			const store = fresh(t);
			const action = store.request("a", request({ marker: "/x/reference.done" }));
			const commented = store.discuss("a", action.id, action.revision, { kind: "comment", comment: "Running now." });
			assert.equal(awaitsMarker(commented), true);
			const closed = store.closeOnMarker("a", action.id);
			assert.deepEqual([closed.status, closed.closedOnMarker, closed.revision, closed.activity], ["done", true, 3, commented.activity]);
			assert.deepEqual(store.get("a", action.id), closed);
			assert.throws(() => store.resolve("a", action.id, commented.revision, done(null)), errorCode("conflict"));
			const followed = store.discuss("a", action.id, closed.revision, { kind: "comment", comment: "Where are the results?" });
			assert.equal(asAction(followed).closedOnMarker, true, "a follow-up does not turn a marker into a user's report");
			assert.equal(followed.status, "done");

			const other = store.request("a", request({ toolCallId: "other", marker: "/x/review.done" }));
			const blocked = store.discuss("a", other.id, other.revision, { kind: "block", comment: "Needs independent review." });
			assert.equal(awaitsMarker(blocked), false);
			assert.throws(() => store.closeOnMarker("a", other.id), errorCode("conflict"));
			const unblocked = store.discuss("a", other.id, blocked.revision, { kind: "unblock" });
			assert.equal(unblocked.status, "pending");
			assert.equal(awaitsMarker(unblocked), false, "clearing a blocker does not report completion");
			assert.throws(() => store.closeOnMarker("a", other.id), errorCode("conflict"));
		});

		test("the list holds both kinds oldest first, each kind in the order of its numbers", (t) => {
			t.mock.timers.enable({ apis: ["Date"], now: Date.parse("2026-01-01T00:00:00Z") });
			const store = fresh(t);
			const create = (kind: "Q" | "OA", call: string) => {
				const item = kind === "Q" ? store.ask("a", input({ toolCallId: call })) : store.request("a", request({ toolCallId: call }));
				t.mock.timers.tick(1_000);
				return item.id;
			};
			const ids = [create("Q", "1"), create("OA", "2"), create("OA", "3"), create("Q", "4"), create("OA", "5")];
			assert.deepEqual(ids, ["Q1", "OA1", "OA2", "Q2", "OA3"]);
			assert.deepEqual(store.list("a").map((item) => item.id), ids);
			const [question, action] = [store.ask("b", input()), store.request("b", request())];
			assert.equal(question.createdAt, action.createdAt);
			assert.deepEqual(store.list("b").map((item) => item.id), ["Q1", "OA1"], "of one instant the question comes first");
			store.resolve("a", "OA1", 1, done(null));
			assert.deepEqual(store.list("a").map((item) => item.id), ids, "a resolution does not move an item");
			// A clock set back: within a kind the numbers are the order of creation, whatever the timestamps say, and
			// the timestamps place a question among the operator actions (here before OA3, which they call later).
			t.mock.timers.setTime(Date.parse("2025-12-31T23:59:00Z"));
			assert.equal(create("Q", "late"), "Q3");
			assert.deepEqual(store.list("a").map((item) => item.id), ["Q1", "OA1", "OA2", "Q2", "Q3", "OA3"]);
		});

		test("recommended options are kept as given, and a question may recommend none", (t) => {
			const store = fresh(t);
			assert.deepEqual(store.ask("a", input({ options: ["x", "y", "z"], recommended: [3, 1] })).recommended, [3, 1]);
			assert.deepEqual(store.ask("a", input({ recommended: [], toolCallId: "none" })).recommended, []);
			assert.deepEqual(store.list("a").map((item) => asQuestion(item).recommended), [[3, 1], []]);
			assert.deepEqual(asQuestion(store.resolve("a", "Q1", 1, answered("z"))).recommended, [3, 1], "an answer keeps the marks");
		});

		test("the generation stays while questions are only read and differs after every stored change", (t) => {
			const store = fresh(t);
			const seen = [store.generation()];
			const unchanged = (step: string) => assert.equal(store.generation(), seen.at(-1), step);
			const changed = (step: string) => {
				const next = store.generation();
				assert.ok(!seen.includes(next), step);
				seen.push(next);
			};
			store.list("a");
			assert.throws(() => store.get("a", "Q1"), errorCode("not_found"));
			unchanged("reads of an empty store");
			const first = store.ask("a", input());
			changed("a new question");
			store.get("a", "Q1");
			store.list("a");
			store.list("b");
			unchanged("reads");
			store.resolve("a", first.id, first.revision, answered("Use SQLite"));
			changed("an answer");
			store.resolve("a", first.id, first.revision + 1, answered("Use SQLite"));
			changed("a same-value save, which moves the revision");
			const action = store.request("a", request());
			changed("a new operator action");
			store.resolve("a", action.id, action.revision, done(null));
			changed("a report on an operator action");
			store.ask("b", input());
			changed("a question of another project");
			store.list("a");
			unchanged("reads after changes");
		});
	});
}

// Targeted SQLite semantics: persistence, process contention, rollback, and safe
// handling of on-disk files. These deliberately do not grow the memory dummy.
describe("SQLite durability and exact semantics", () => {
	// Questions and actions are two tables. Read apart, a commit between the two reads gave a list that never
	// existed: a question still pending beside an action requested after it was answered.
	test("a list is read as one state: a writer cannot commit between its questions and its actions", (t) => {
		const path = databasePath(t);
		const reader = new SqliteInboxStore(path);
		t.after(() => reader.close());
		reader.ask("a", input());
		const writer = new DatabaseSync(path);
		t.after(() => writer.close());
		writer.exec("PRAGMA busy_timeout = 0");
		// The statement class is not exported by node:sqlite; its prototype is reached through an instance.
		const scratch = new DatabaseSync(":memory:");
		const statements = Object.getPrototypeOf(scratch.prepare("SELECT 1")) as { all: (...parameters: unknown[]) => unknown[]; sourceSQL: string };
		scratch.close();
		const all = statements.all;
		const attempts: string[] = [];
		statements.all = function (this: { sourceSQL: string }, ...parameters: unknown[]) {
			const rows = all.apply(this, parameters);
			if (attempts.length === 0 && /FROM decisions WHERE project = \?/.test(this.sourceSQL)) {
				try { writer.exec("UPDATE decisions SET status = 'dismissed', revision = revision + 1"); attempts.push("committed"); }
				catch (error) { attempts.push(String((error as Error).message)); }
			}
			return rows;
		};
		let listed: string[];
		try { listed = reader.list("a").map((item) => `${item.id}:${item.status}`); } finally { statements.all = all; }
		assert.deepEqual(attempts, ["database is locked"], "the write between the two reads waits for the list to end");
		assert.deepEqual(listed, ["Q1:pending"]);
		writer.exec("UPDATE decisions SET status = 'dismissed', revision = revision + 1");
		assert.deepEqual(reader.list("a").map((item) => `${item.id}:${item.status}`), ["Q1:dismissed"], "and goes through once it has");
	});

	test("another connection's commit moves the generation; its reads do not", (t) => {
		const path = databasePath(t);
		const here = new SqliteInboxStore(path), there = new SqliteInboxStore(path);
		t.after(() => { here.close(); there.close(); });
		const empty = here.generation();
		const asked = there.ask("a", input());
		const afterAsk = here.generation();
		assert.notEqual(afterAsk, empty);
		there.list("a");
		there.get("a", "Q1");
		assert.equal(here.generation(), afterAsk);
		there.resolve("a", asked.id, asked.revision, dismissed);
		assert.notEqual(here.generation(), afterAsk);
		assert.deepEqual(here.list("a").map((d) => d.status), ["dismissed"]);
	});

	// Sessions started before an upgrade keep running the earlier code on the same file.
	test("the earlier store and this one share a database: questions both ways, the rest unseen by the earlier one", (t) => {
		t.mock.timers.enable({ apis: ["Date"], now: Date.parse("2026-01-01T00:00:00Z") });
		const path = databasePath(t);
		const asked = { question: "From before the upgrade?", context: "ctx", options: ["yes", "no"], recommendation: "yes", sessionId: "old", toolCallId: "old-1" };
		let earlier = new StoreV1(path);
		assert.equal(earlier.ask("p", asked).id, "Q1");
		earlier.close();

		const store = new SqliteInboxStore(path);
		t.after(() => store.close());
		assert.deepEqual(asQuestion(store.get("p", "Q1")).recommended, [], "earlier questions recommend nothing");
		assert.equal(store.ask("p", input({ toolCallId: "new-1" })).id, "Q2");
		assert.equal(store.request("p", request()).id, "OA1");

		earlier = new StoreV1(path);
		t.after(() => earlier.close());
		assert.deepEqual(earlier.list("p").map((d) => d.id), ["Q1", "Q2"], "the earlier code reads the questions and ignores what it does not know");
		t.mock.timers.tick(1_000);
		assert.equal(earlier.ask("p", { ...asked, toolCallId: "old-2" }).id, "Q3", "one sequence of question numbers for both");
		const before = store.generation();
		assert.equal(earlier.resolve("p", "Q2", 1, "answered", "Answered by an old session").revision, 2);
		assert.notEqual(store.generation(), before);
		assert.deepEqual(store.list("p").map((item) => `${item.id}:${item.status}`), ["Q1:pending", "Q2:answered", "OA1:pending", "Q3:pending"]);
		assert.deepEqual(asQuestion(store.get("p", "Q3")).recommended, []);
		assert.deepEqual(asQuestion(store.get("p", "Q2")).recommended, [1], "an earlier session's answer keeps the marks");
		assert.equal(store.request("p", request({ toolCallId: "request-2" })).id, "OA2");
		assert.equal(store.ask("p", input({ toolCallId: "new-2" })).id, "Q4");
		assert.equal(new DatabaseSync(path, { readOnly: true }).prepare("PRAGMA user_version").get()!.user_version, 1);
	});

	test("discussion survives reload and older clients can resolve a blocked question without erasing its activity", (t) => {
		const path = databasePath(t);
		const earlier = new StoreV1(path);
		t.after(() => earlier.close());
		let store = new SqliteInboxStore(path);
		const item = store.ask("a", input());
		const commented = store.discuss("a", item.id, item.revision, { kind: "comment", comment: "Review requested." });
		const blocked = store.discuss("a", item.id, commented.revision, { kind: "block", comment: "Waiting for the reviewer." });
		store.close();
		store = new SqliteInboxStore(path);
		t.after(() => store.close());
		assert.deepEqual(store.get("a", item.id), blocked);
		const oldView = earlier.get("a", item.id);
		assert.equal(oldView.status, "pending");
		const oldAnswer = earlier.resolve("a", item.id, oldView.revision, "answered", "Proceed");
		const current = asQuestion(store.get("a", item.id));
		assert.deepEqual([current.status, current.answer, current.revision, current.activity], ["answered", "Proceed", blocked.revision + 1, blocked.activity]);
		assert.throws(() => store.resolve("a", item.id, blocked.revision, dismissed), errorCode("conflict"));
		earlier.resolve("a", item.id, oldAnswer.revision, "pending", null);
		assert.equal(store.get("a", item.id).status, "pending", "an old reopen does not re-activate a blocker");
	});

	test("a database this store created is one the earlier store opens", (t) => {
		const path = databasePath(t);
		const store = new SqliteInboxStore(path);
		t.after(() => store.close());
		store.request("p", request());
		store.pose("p", { question: "Asked by the user?", context: "", sessionId: "s", toolCallId: "question:1" });
		store.ask("p", input());
		const earlier = new StoreV1(path);
		t.after(() => earlier.close());
		assert.deepEqual(earlier.list("p").map((d) => d.question), [input().question]);
	});

	test("answers survive reopening, and the table refuses an asked entry with an answer", (t) => {
		const path = databasePath(t);
		let store = new SqliteInboxStore(path);
		store.pose("p", { question: "Why?", context: "Before.", sessionId: "s", toolCallId: "question:1" });
		const answered = store.respond("p", { id: "A1", answer: "Because.", entryId: "e1", sessionId: "s", toolCallId: "c1" });
		const viewed = store.resolve("p", "A1", answered.revision, { status: "viewed" });
		const followed = store.discuss("p", viewed.id, viewed.revision, { kind: "comment", comment: "Does this explanation cover the default?" });
		store.close();
		store = new SqliteInboxStore(path);
		t.after(() => store.close());
		assert.deepEqual(store.get("p", "A1"), followed);
		assert.equal(store.pose("p", { question: "Next?", context: "", sessionId: "s", toolCallId: "question:2" }).id, "A2", "the sequence continues");
		const database = new DatabaseSync(path);
		t.after(() => database.close());
		assert.throws(() => database.exec("UPDATE answers SET answer = 'x' WHERE number = 2"), /CHECK constraint failed/);
		assert.throws(() => database.exec("UPDATE answers SET status = 'unread' WHERE number = 2"), /CHECK constraint failed/, "nor an unread one without");
	});

	test("the additions are made once, and an incompatible table of the same name is refused without changing the file", (t) => {
		const path = databasePath(t);
		new SqliteInboxStore(path).close();
		const schema = () => {
			const database = new DatabaseSync(path, { readOnly: true });
			try { return database.prepare("SELECT name, sql FROM sqlite_schema ORDER BY name").all(); } finally { database.close(); }
		};
		const first = schema();
		assert.deepEqual(first.map((row) => row.name).filter((name) => !String(name).startsWith("sqlite_")), ["answers", "decisions", "operator_actions", "projects"]);
		new SqliteInboxStore(path).close();
		assert.deepEqual(schema(), first, "opening again adds nothing");

		const foreign = join(temporary(t), "questions.sqlite");
		new StoreV1(foreign).close();
		const database = new DatabaseSync(foreign);
		database.exec("CREATE TABLE operator_actions (something_else TEXT)");
		database.close();
		const before = readFileSync(foreign);
		assert.throws(() => new SqliteInboxStore(foreign), errorCode("schema"));
		assert.deepEqual(readFileSync(foreign), before, "the columns added before the refusal are rolled back");
	});

	// The table as the store created it before actions had markers; sessions started then keep writing it so.
	const ACTIONS_BEFORE_MARKERS = `CREATE TABLE operator_actions (
		project TEXT NOT NULL REFERENCES projects(project), number INTEGER NOT NULL CHECK(number > 0), request TEXT NOT NULL, instructions TEXT NOT NULL,
		context TEXT NOT NULL, status TEXT NOT NULL CHECK(status IN ('pending', 'done', 'dismissed')), note TEXT, revision INTEGER NOT NULL CHECK(revision > 0),
		created_at TEXT NOT NULL, updated_at TEXT NOT NULL, session_id TEXT NOT NULL, tool_call_id TEXT NOT NULL,
		PRIMARY KEY(project, number), UNIQUE(project, session_id, tool_call_id),
		CHECK(note IS NULL OR (status IN ('done', 'dismissed') AND length(trim(note)) > 0))) STRICT`;

	test("a database from before the markers gets their columns once; its actions have none, and the earlier code keeps writing it", (t) => {
		const path = databasePath(t);
		new StoreV1(path).close();
		const database = new DatabaseSync(path);
		t.after(() => database.close());
		database.exec("ALTER TABLE projects ADD COLUMN next_action_number INTEGER NOT NULL DEFAULT 1 CHECK(next_action_number > 0)");
		database.exec(ACTIONS_BEFORE_MARKERS);
		const earlierInsert = (number: number, toolCallId: string) => database.prepare(
			"INSERT INTO operator_actions (project, number, request, instructions, context, status, note, revision, created_at, updated_at, session_id, tool_call_id) VALUES ('p', ?, 'From before', '', '', 'pending', NULL, 1, '2026-12-04T15:00:00.000Z', '2026-12-04T15:00:00.000Z', 'old', ?)").run(number, toolCallId);
		database.exec("INSERT INTO projects(project, next_number, next_action_number) VALUES ('p', 1, 2)");
		earlierInsert(1, "old-1");

		const store = new SqliteInboxStore(path);
		t.after(() => store.close());
		const columns = () => database.prepare("SELECT name FROM pragma_table_info('operator_actions')").all().map((row) => row.name);
		assert.ok(columns().includes("marker"));
		assert.ok(columns().includes("marker_revision"));
		assert.deepEqual([asAction(store.get("p", "OA1")).marker, asAction(store.get("p", "OA1")).closedOnMarker], [null, false]);
		assert.throws(() => store.closeOnMarker("p", "OA1"), errorCode("validation"));
		const marked = store.request("p", request({ marker: "/x/job.done" }));
		assert.equal(marked.id, "OA2");
		// A session of the earlier code: it names its twelve columns and resolves by them.
		database.exec("UPDATE projects SET next_action_number = 4 WHERE project = 'p'");
		earlierInsert(3, "old-3");
		assert.equal(asAction(store.get("p", "OA3")).marker, null);
		store.closeOnMarker("p", "OA2");
		database.prepare("UPDATE operator_actions SET status = 'done', note = 'Reported from an old session', revision = revision + 1 WHERE number = 2").run();
		assert.deepEqual([asAction(store.get("p", "OA2")).closedOnMarker, asAction(store.get("p", "OA2")).note, store.get("p", "OA2").revision], [false, "Reported from an old session", 3]);
		const before = columns();
		new SqliteInboxStore(path).close();
		assert.deepEqual(columns(), before, "opening again adds nothing");
	});

	test("a closing on the marker survives a reload, and a stored one that no code path writes is a schema fault", (t) => {
		const path = databasePath(t);
		let store = new SqliteInboxStore(path);
		store.request("a", request({ marker: "/x/job.done" }));
		const closed = store.closeOnMarker("a", "OA1");
		store.close();
		store = new SqliteInboxStore(path);
		t.after(() => store.close());
		assert.deepEqual(store.get("a", "OA1"), closed);
		const database = new DatabaseSync(path);
		try {
			assert.throws(() => database.prepare("UPDATE operator_actions SET marker = ''").run(), /CHECK constraint/);
			assert.throws(() => database.prepare("UPDATE operator_actions SET marker_revision = 1").run(), /CHECK constraint/);
			database.prepare("UPDATE operator_actions SET marker = 'relative.done'").run();
			assert.throws(() => store.get("a", "OA1"), errorCode("schema"));
			database.prepare("UPDATE operator_actions SET marker = '/x/job.done', status = 'dismissed'").run();
			assert.throws(() => store.get("a", "OA1"), errorCode("schema"), "closed on the marker and dismissed");
			database.prepare("UPDATE operator_actions SET status = 'done', note = 'a note nobody wrote'").run();
			assert.throws(() => store.list("a"), errorCode("schema"), "closed on the marker with a note");
			database.prepare("UPDATE operator_actions SET note = NULL, marker = NULL").run();
			assert.throws(() => store.get("a", "OA1"), errorCode("schema"), "closed on a marker it does not have");
			database.prepare("UPDATE operator_actions SET marker = '/x/job.done', revision = 3, marker_revision = 3").run();
			assert.throws(() => store.get("a", "OA1"), errorCode("schema"), "a closing at a revision that no closing writes");
		} finally { database.close(); }
	});

	test("a failed insert of an action rolls back its number and leaves the question sequence alone", (t) => {
		const path = databasePath(t);
		const store = new SqliteInboxStore(path);
		t.after(() => store.close());
		const database = new DatabaseSync(path);
		try {
			database.exec("CREATE TRIGGER fail_action BEFORE INSERT ON operator_actions BEGIN SELECT RAISE(ABORT, 'injected failure'); END");
			assert.throws(() => store.request("a", request()), /injected failure/);
			assert.equal(store.ask("a", input()).id, "Q1");
			database.exec("DROP TRIGGER fail_action");
			assert.equal(store.request("a", request()).id, "OA1");
			assert.equal(store.ask("a", input({ toolCallId: "second" })).id, "Q2");
		} finally { database.close(); }
	});

	test("stored records that no code path writes are reported as schema faults, not shown", (t) => {
		const path = databasePath(t);
		const store = new SqliteInboxStore(path);
		t.after(() => store.close());
		store.request("a", request());
		store.ask("b", input());
		const database = new DatabaseSync(path);
		try {
			assert.throws(() => database.prepare("UPDATE operator_actions SET note = 'kept while pending'").run(), /CHECK constraint/);
			assert.throws(() => database.prepare("UPDATE operator_actions SET status = 'answered'").run(), /CHECK constraint/);
			database.prepare("UPDATE operator_actions SET request = ' '").run();
			assert.throws(() => store.list("a"), errorCode("schema"));
			assert.throws(() => store.get("a", "OA1"), errorCode("schema"));
			assert.throws(() => database.prepare("UPDATE decisions SET recommended = '{}'").run(), /CHECK constraint/);
			database.prepare("UPDATE decisions SET recommended = '[7]'").run();
			assert.throws(() => store.get("b", "Q1"), errorCode("schema"), "a mark for an option that does not exist");
		} finally { database.close(); }
	});

	test("reload preserves resolutions, idempotency, and sequences", (t) => {
		const path = databasePath(t);
		let store = new SqliteInboxStore(path);
		store.ask("a", input());
		const saved = store.resolve("a", "Q1", 1, answered("Durable answer"));
		const action = store.request("a", request());
		const reported = store.resolve("a", action.id, 1, done("Merged at 09:10."));
		store.close();
		store = new SqliteInboxStore(path);
		t.after(() => store.close());
		assert.deepEqual(store.get("a", "Q1"), saved);
		assert.deepEqual(store.ask("a", input()), saved);
		assert.equal(store.ask("a", input({ toolCallId: "second" })).id, "Q2");
		assert.deepEqual(store.get("a", "OA1"), reported);
		assert.deepEqual(store.request("a", request()), reported);
		assert.equal(store.request("a", request({ toolCallId: "second" })).id, "OA2");
	});

	test("multiple processes allocate contiguous unique IDs and deduplicate a shared ask", async (t) => {
		const path = databasePath(t);
		const worker = `
			import { SqliteInboxStore } from ${JSON.stringify(storeUrl)};
			const [path, worker, count] = process.argv.slice(1);
			const store = new SqliteInboxStore(path);
			const base = ${JSON.stringify(input())};
			const shared = store.ask('project', base);
			const ids = [];
			for (let i = 0; i < Number(count); i++) {
				ids.push(store.ask('project', {...base, toolCallId: worker + ':' + i}).id);
			}
			store.close();
			console.log(JSON.stringify({shared: shared.id, ids}));
		`;
		const results = await Promise.all(Array.from({ length: 4 }, (_, workerId) =>
			execute(process.execPath, ["--input-type=module", "-e", worker, path, String(workerId), "15"], { timeout: 30_000 }),
		));
		const parsed = results.map((result) => JSON.parse(result.stdout));
		assert.equal(new Set(parsed.map((r) => r.shared)).size, 1);
		const store = new SqliteInboxStore(path);
		t.after(() => store.close());
		assert.equal(new Set(parsed.flatMap((r) => r.ids)).size, 60);
		assert.deepEqual(store.list("project").map((d) => d.number), Array.from({ length: 61 }, (_, i) => i + 1));
	});

	test("competing process CAS saves have exactly one winner", async (t) => {
		const path = databasePath(t);
		const store = new SqliteInboxStore(path);
		t.after(() => store.close());
		store.ask("a", input());
		const worker = `
			import { SqliteInboxStore } from ${JSON.stringify(storeUrl)};
			const store = new SqliteInboxStore(process.argv[1]);
			try {
				store.resolve('a', 'Q1', 1, { status: 'answered', answer: process.argv[2] });
				console.log('saved');
			} catch (error) { console.log(error.code); }
			finally { store.close(); }
		`;
		const results = await Promise.all(["first", "second"].map((answer) =>
			execute(process.execPath, ["--input-type=module", "-e", worker, path, answer], { timeout: 30_000 }),
		));
		assert.deepEqual(results.map((r) => r.stdout.trim()).sort(), ["conflict", "saved"]);
		const saved = asQuestion(store.get("a", "Q1"));
		assert.equal(saved.revision, 2);
		assert.ok(["first", "second"].includes(saved.answer!));
	});

	test("failed inserts roll back the project sequence and release the transaction", (t) => {
		const path = databasePath(t);
		const store = new SqliteInboxStore(path);
		t.after(() => store.close());
		const database = new DatabaseSync(path);
		try {
			// Backend-only fault injection, after sequence allocation but before insert.
			database.exec("CREATE TRIGGER fail_insert BEFORE INSERT ON decisions BEGIN SELECT RAISE(ABORT, 'injected failure'); END");
			assert.throws(() => store.ask("a", input()), /injected failure/);
			assert.deepEqual(store.list("a"), []);
			database.exec("DROP TRIGGER fail_insert");
			assert.equal(store.ask("a", input()).id, "Q1");
		} finally { database.close(); }
	});

	test("the final safe revision remains readable but cannot overflow", (t) => {
		const path = databasePath(t);
		const store = new SqliteInboxStore(path);
		t.after(() => store.close());
		store.ask("a", input());
		const database = new DatabaseSync(path);
		try {
			database.prepare("UPDATE decisions SET revision = ?").run(Number.MAX_SAFE_INTEGER - 1);
			const final = store.resolve("a", "Q1", Number.MAX_SAFE_INTEGER - 1, answered("Final revision"));
			assert.equal(final.revision, Number.MAX_SAFE_INTEGER);
			assert.deepEqual(store.get("a", "Q1"), final);
			assert.throws(() => store.resolve("a", "Q1", final.revision, pending), errorCode("validation"));
		} finally { database.close(); }
	});

	test("corrupt bytes are rejected without resetting the file", (t) => {
		const path = join(temporary(t), "questions.sqlite");
		const bytes = Buffer.from("This is not SQLite. Preserve these bytes.\0\xff");
		writeFileSync(path, bytes);
		assert.throws(() => new SqliteInboxStore(path), errorCode("schema"));
		assert.deepEqual(readFileSync(path), bytes);
	});

	test("unknown versions and unversioned existing schemas fail closed", (t) => {
		for (const version of [0, 999]) {
			const path = join(temporary(t), "questions.sqlite");
			const database = new DatabaseSync(path);
			database.exec(`CREATE TABLE precious(data TEXT); INSERT INTO precious VALUES ('keep me'); PRAGMA user_version = ${version}`);
			database.close();
			const before = readFileSync(path);
			assert.throws(() => new SqliteInboxStore(path), errorCode("schema"));
			assert.deepEqual(readFileSync(path), before);
		}
	});

	test("a claimed supported version without the required schema is not recreated", (t) => {
		const path = join(temporary(t), "questions.sqlite");
		const database = new DatabaseSync(path);
		database.exec("PRAGMA user_version = 1");
		database.close();
		const before = readFileSync(path);
		assert.throws(() => new SqliteInboxStore(path), errorCode("schema"));
		assert.deepEqual(readFileSync(path), before);
	});

	test("directory and file are private without chmodding existing ancestors", (t) => {
		const ancestor = temporary(t);
		chmodSync(ancestor, 0o755);
		const directory = join(ancestor, "decisions");
		mkdirSync(directory, { mode: 0o777 });
		chmodSync(directory, 0o777);
		const path = join(directory, "questions.sqlite");
		writeFileSync(path, "", { mode: 0o666 });
		chmodSync(path, 0o666);
		const store = new SqliteInboxStore(path);
		t.after(() => store.close());
		assert.equal(statSync(ancestor).mode & 0o777, 0o755);
		assert.equal(statSync(directory).mode & 0o777, 0o700);
		assert.equal(statSync(path).mode & 0o777, 0o600);
	});

	test("symlink database files are rejected without touching their targets", (t) => {
		const directory = temporary(t);
		const target = join(directory, "target");
		writeFileSync(target, "keep me");
		const path = join(directory, "questions.sqlite");
		symlinkSync(target, path);
		assert.throws(() => new SqliteInboxStore(path));
		assert.equal(readFileSync(target, "utf8"), "keep me");
	});
});
