import assert from "node:assert/strict";
import { execFile } from "node:child_process";
import { chmodSync, existsSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { after, test, type TestContext } from "node:test";
import { promisify } from "node:util";
import { inboxOpener, openInboxStore } from "../src/backend.ts";
import { PostgresInboxStore } from "../src/postgres.ts";
import { INBOX_LIMITS, InboxStoreError, type AskInput } from "../src/store.ts";
import { ownedPostgres } from "./postgres-fixture.ts";

const cluster = await ownedPostgres();
after(() => cluster.stop());
const ask: AskInput = {
	question: "What's next?", context: "a ? and a $1 must stay data", options: ["Yes", "No"], recommended: [2],
	recommendation: "", sessionId: "s", toolCallId: "t",
};

function reader(t: TestContext, path: string): PostgresInboxStore {
	const store = new PostgresInboxStore(path);
	t.after(() => store.close());
	return store;
}

function concurrent(path: string, operation: string, number: number): Promise<string> {
	const source = `
		import { PostgresInboxStore } from ${JSON.stringify(new URL("../src/postgres.ts", import.meta.url).href)};
		const store = new PostgresInboxStore(process.argv[1]);
		const question = ${JSON.stringify(ask)};
		const number = process.argv[2];
		try { ${operation} } finally { store.close(); }
	`;
	return promisify(execFile)(process.execPath, ["--input-type=module", "-e", source, path, String(number)],
		{ timeout: 15000, env: {} }).then(({ stdout }) => stdout.trim());
}

test("concurrent first use, duplicate calls and conflicting answers across processes", async t => {
	const { path } = cluster.create();
	const numbers = await Promise.all([1, 2, 3].map(n => concurrent(path, `
		store.ask('repo', question);
		console.log(store.ask('repo', { ...question, toolCallId: number }).number);
	`, n)));
	assert.deepEqual(numbers.sort(), ["2", "3", "4"]);
	const store = reader(t, path);
	assert.equal(store.list("repo").length, 4);
	const basis = store.generation();
	const results = await Promise.all([1, 2].map(n => concurrent(path, `
		try { console.log(store.resolve('repo', 'Q1', 1, { status: 'answered', answer: number }).answer); }
		catch (error) { if (error.code !== 'conflict') throw error; console.log(error.code); }
	`, n)));
	assert.equal(results.filter(s => s === "conflict").length, 1);
	const answer = store.get("repo", "Q1");
	assert.ok(answer.kind === "question");
	assert.equal(answer.answer, results.find(s => s !== "conflict"));
	assert.equal(answer.revision, 2);
	assert.notEqual(store.generation(), basis);
	assert.equal(reader(t, path).storeIdentity(), store.storeIdentity());
	assert.notEqual(reader(t, cluster.create().path).storeIdentity(), store.storeIdentity());
});

test("an insert failure rolls back the sequence and the public generation", t => {
	const { path, sql } = cluster.create();
	const store = reader(t, path);
	const before = store.generation();
	sql("ALTER TABLE pi_inbox.decisions ADD CONSTRAINT refuse_fixture CHECK (question <> 'reject');");
	assert.throws(() => store.ask("repo", { ...ask, question: "reject" }), error => error instanceof InboxStoreError && error.code === "storage");
	assert.equal(store.generation(), before);
	assert.equal(store.ask("repo", ask).id, "Q1");
});

test("large UTF-8 project and origin keys do not collide or exceed a PostgreSQL index tuple", t => {
	const store = reader(t, cluster.create().path);
	const project = "界".repeat(INBOX_LIMITS.project - 1);
	const origin = "界".repeat(INBOX_LIMITS.sessionId - 1);
	const common = { ...ask, sessionId: origin, toolCallId: "界".repeat(INBOX_LIMITS.toolCallId) };
	const first = store.ask(project, common);
	assert.deepEqual(store.get(project, first.id), first);
	assert.equal(store.ask(project, { ...common, sessionId: origin + "x" }).number, 2);
	assert.equal(store.ask(project + "x", common).number, 1);
	assert.equal(store.list(project).length, 2);
});

test("a foreign or unsupported schema is refused without replacing it", t => {
	const foreign = cluster.create();
	foreign.sql("CREATE SCHEMA pi_inbox;");
	assert.throws(() => reader(t, foreign.path).list("test"), { code: "schema" });
	const database = cluster.create();
	const initial = reader(t, database.path);
	const item = initial.ask("repo", ask);
	database.sql("UPDATE pi_inbox.metadata SET version=77;");
	assert.throws(() => reader(t, database.path).generation(), { code: "schema" });
	database.sql("UPDATE pi_inbox.metadata SET version=1;");
	assert.deepEqual(reader(t, database.path).list("repo"), [item]);
});

test("failed PostgreSQL startup is not retried on each poll; a new binding can recover", () => {
	const { path, config } = cluster.create();
	const open = inboxOpener(path);
	writeFileSync(path, "{}");
	assert.throws(() => open("unused"), (error: unknown) => error instanceof InboxStoreError && error.code === "storage");
	writeFileSync(path, JSON.stringify(config));
	assert.throws(() => open("unused"), (error: unknown) => error instanceof InboxStoreError && error.code === "storage");
	const replacement = inboxOpener(path)("unused");
	try { assert.deepEqual(replacement.list("new project"), []); }
	finally { replacement.close(); }
});

test("invalid selection or unsafe credentials never open SQLite or expose submitted content", t => {
	const dir = mkdtempSync(join(tmpdir(), "inbox-access-"));
	t.after(() => rmSync(dir, { recursive: true, force: true }));
	const sqlite = join(dir, "fallback", "questions.sqlite"), config = join(dir, "config"), passwordFile = join(dir, "password");
	const invalid = "private-test-value";
	const { config: working } = cluster.create();
	const unavailable = (path: string) => {
		const store = openInboxStore(sqlite, path);
		try {
			assert.throws(() => store.generation(), error => error instanceof InboxStoreError && error.code === "storage" &&
				!error.message.includes(invalid) && !error.message.includes(passwordFile));
		} finally { store.close(); }
		assert.equal(existsSync(sqlite), false);
	};
	unavailable("");
	unavailable(config);
	writeFileSync(passwordFile, invalid, { mode: 0o600 });
	writeFileSync(config, JSON.stringify({ ...working, passwordFile }));
	unavailable(config);
	chmodSync(passwordFile, 0o644);
	unavailable(config);
	for (const override of [{ host: "db.invalid" }, { password: invalid }, { port: 0 }, { caFile: false }]) {
		writeFileSync(config, JSON.stringify({ ...working, ...override }));
		unavailable(config);
	}
});
