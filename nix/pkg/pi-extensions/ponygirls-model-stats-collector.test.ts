import assert from "node:assert/strict";
import test from "node:test";
import { mkdtempSync, rmSync, statSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";
import { createStatsCollector, readStatsRecords, registerStatsCollector, type StatsCollector } from "./ponygirls-model-stats-collector.ts";
import { DAY_MS, HOUR_MS, summarize, WEEK_MS } from "./ponygirls-model-stats-state.ts";

function session(dir: string): (name: string, event: unknown) => void {
	const handlers = new Map<string, (event: unknown) => void>();
	registerStatsCollector({ on: (name: string, handler: (event: unknown) => void) => { handlers.set(name, handler); } } as ExtensionAPI, dir);
	return (name, event) => {
		const handler = handlers.get(name);
		assert.ok(handler, `missing handler: ${name}`);
		handler(event);
	};
}

/** A collector with the function that sends it an event: the collector of a session that reads it. */
function reading(dir: string): { collector: StatsCollector; emit: (name: string, event: unknown) => void } {
	const handlers = new Map<string, (event: unknown) => void>();
	const collector = createStatsCollector({ on: (name: string, handler: (event: unknown) => void) => { handlers.set(name, handler); } } as ExtensionAPI, dir);
	return {
		collector,
		emit: (name, event) => {
			const handler = handlers.get(name);
			assert.ok(handler, `missing handler: ${name}`);
			handler(event);
		},
	};
}

// Behavioral / Effectual / Group: independent session collectors, real shared file.
test("parent and worker collectors keep independent anchors and aggregate the same file", (ctx) => {
	const dir = mkdtempSync(join(tmpdir(), "perf-collectors-"));
	ctx.after(() => rmSync(dir, { recursive: true, force: true }));
	ctx.mock.timers.enable({ apis: ["Date"], now: 1_000 });
	const parent = session(dir);
	const worker = session(dir);
	parent("before_provider_headers", {});
	ctx.mock.timers.tick(100);
	parent("provider_stream_event", {});
	worker("before_provider_headers", {});
	ctx.mock.timers.tick(100);
	worker("provider_stream_event", {});
	ctx.mock.timers.tick(200);
	const message = { role: "assistant", provider: "provider", model: "model", thinkingLevel: "high", stopReason: "stop", usage: { output: 10 } };
	worker("message_end", { message });
	ctx.mock.timers.tick(100);
	parent("message_end", { message });
	parent("message_end", { message });
	for (const [stopReason, errorMessage] of [["aborted", ""], ["error", "timed out"], ["error", "invalid"]]) {
		worker("before_provider_headers", {});
		worker("message_end", { message: { ...message, stopReason, errorMessage } });
	}
	const records = readStatsRecords(join(dir, "model-stats.jsonl"));
	assert.deepEqual(records.slice(0, 2), [
		{ type: "ok", ts: 1400, key: "provider/model", ttftMs: 100, totalMs: 300, outputTokens: 10, effort: "high" },
		{ type: "ok", ts: 1500, key: "provider/model", ttftMs: 100, totalMs: 500, outputTokens: 10, effort: "high" },
	]);
	const row = summarize(records, Date.now(), "effort")[0]!.models[0]!;
	assert.equal(row.responses, 2);
	assert.equal(row.effort, "high");
	assert.deepEqual(row.failures, { aborted: 1, timeout: 1, error: 1 });
});

// Regression: every 64th response of every pi process read, pruned and rewrote the whole file, whether or not a
// record had left the retention period: 655 ms for the 42 MB (301,000 records) one week of work had left there.
test("the stats file is rewritten only once its oldest record is a day past retention", (ctx) => {
	const dir = mkdtempSync(join(tmpdir(), "perf-collectors-"));
	ctx.after(() => rmSync(dir, { recursive: true, force: true }));
	const now = Date.parse("2026-06-15T12:00:00Z");
	ctx.mock.timers.enable({ apis: ["Date"], now });
	const path = join(dir, "model-stats.jsonl");
	const stored = (ts: number) => `${JSON.stringify({ type: "ok", ts, key: "provider/model", ttftMs: 100, totalMs: 300, outputTokens: 10 })}\n`;
	const message = { role: "assistant", provider: "provider", model: "model", stopReason: "stop", usage: { output: 10 } };
	const respond = (emit: ReturnType<typeof session>, times: number) => {
		for (let i = 0; i < times; i++) { emit("before_provider_headers", {}); ctx.mock.timers.tick(10); emit("message_end", { message }); }
	};
	const timestamps = () => readStatsRecords(path).map((record) => record.ts);

	// The oldest record left retention an hour ago: it stays in the file, and the file is appended to, not replaced.
	const justPast = now - WEEK_MS - HOUR_MS;
	writeFileSync(path, stored(justPast) + stored(now - DAY_MS));
	const inode = statSync(path).ino;
	respond(session(dir), 200);
	assert.equal(statSync(path).ino, inode, "200 responses rewrote nothing");
	assert.deepEqual(timestamps().slice(0, 2), [justPast, now - DAY_MS]);
	assert.equal(timestamps().length, 202);
	assert.equal(summarize(readStatsRecords(path), Date.now(), "model").at(-1)!.models[0]!.responses, 201, "the week's summary leaves the record past retention out");

	// A day and an hour past retention: the next check prunes, and keeps what is within retention.
	const longPast = now - WEEK_MS - DAY_MS - HOUR_MS;
	writeFileSync(path, stored(longPast) + stored(justPast) + stored(now - DAY_MS));
	const before = statSync(path).ino;
	respond(session(dir), 63);
	assert.equal(statSync(path).ino, before, "not before the 64th response of a process");
	respond(session(dir), 64);
	assert.notEqual(statSync(path).ino, before, "the file was replaced");
	assert.deepEqual(timestamps().slice(0, 1), [now - DAY_MS], "both records past retention are gone");
	assert.equal(timestamps().length, 1 + 63 + 64);

	// A first line that is no record is repaired by the rewrite, as before.
	writeFileSync(path, `not a record\n${stored(now - DAY_MS)}`);
	respond(session(dir), 64);
	assert.equal(timestamps().length, 65);
	assert.equal(timestamps()[0], now - DAY_MS);
});

// Behavioral / Effectual / Atomic: what a session reads of its collector without the file.
test("a collector holds the last response it sampled: a failed or unmeasured response leaves it, another collector has its own", (ctx) => {
	const dir = mkdtempSync(join(tmpdir(), "perf-collectors-"));
	ctx.after(() => rmSync(dir, { recursive: true, force: true }));
	ctx.mock.timers.enable({ apis: ["Date"], now: 1_000 });
	const { collector, emit } = reading(dir);
	const other = reading(dir);
	const message = { role: "assistant", provider: "provider", model: "model", thinkingLevel: "high", stopReason: "stop", usage: { output: 10 } };
	const respond = (ttftMs: number | undefined, totalMs: number, sent: object) => {
		emit("before_provider_headers", {});
		if (ttftMs !== undefined) { ctx.mock.timers.tick(ttftMs); emit("provider_stream_event", {}); }
		ctx.mock.timers.tick(totalMs - (ttftMs ?? 0));
		emit("message_end", { message: sent });
	};
	assert.equal(collector.lastSample(), undefined);

	respond(100, 300, message);
	const first = { type: "ok", ts: 1300, key: "provider/model", ttftMs: 100, totalMs: 300, outputTokens: 10, effort: "high" };
	assert.deepEqual(collector.lastSample(), first);
	assert.deepEqual(readStatsRecords(join(dir, "model-stats.jsonl")), [first], "the record that was stored");

	respond(100, 300, { ...message, stopReason: "aborted" });
	respond(100, 300, { ...message, stopReason: "error", errorMessage: "timed out" });
	// The first stream event arrived 10 ms before the end: a buffered dump, which is not stored either.
	respond(290, 300, message);
	assert.deepEqual(collector.lastSample(), first);

	respond(undefined, 400, { ...message, model: "other" });
	assert.deepEqual(collector.lastSample(), { type: "ok", ts: 2600, key: "provider/other", ttftMs: 400, totalMs: 400, outputTokens: 10, effort: "high" });
	assert.equal(other.collector.lastSample(), undefined);
});

test("a collector that cannot store a response still holds it", (ctx) => {
	const dir = mkdtempSync(join(tmpdir(), "perf-collectors-"));
	ctx.after(() => rmSync(dir, { recursive: true, force: true }));
	ctx.mock.timers.enable({ apis: ["Date"], now: 1_000 });
	writeFileSync(join(dir, "occupied"), "not a directory");
	const { collector, emit } = reading(join(dir, "occupied"));
	emit("before_provider_headers", {});
	ctx.mock.timers.tick(200);
	emit("message_end", { message: { role: "assistant", provider: "provider", model: "model", stopReason: "stop", usage: { output: 10 } } });
	assert.deepEqual(collector.lastSample(), { type: "ok", ts: 1200, key: "provider/model", ttftMs: 200, totalMs: 200, outputTokens: 10 });
	assert.deepEqual(readStatsRecords(join(dir, "occupied", "model-stats.jsonl")), []);
});
