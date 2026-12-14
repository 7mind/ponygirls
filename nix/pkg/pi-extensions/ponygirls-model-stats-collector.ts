/** Headless /perf collection shared by interactive sessions and isolated workers. */
import { appendFileSync, closeSync, openSync, readFileSync, readSync, renameSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { withFileLock } from "@ponygirls/pi-settings";
import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";
import {
	classifyOutcome, DAY_MS, isUsableRecord, parseStatsLine, pruneRecords,
	serializeStatsRecord, WEEK_MS, type ResponseSample, type StatsRecord,
} from "./ponygirls-model-stats-state.ts";

const PRUNE_EVERY = 64;
/**
 * A prune reads and rewrites the whole file (hundreds of thousands of records after a busy week), so it waits
 * until the oldest record is this far past retention. Readers apply their own periods, so the extra day in the
 * file changes nothing they show.
 */
const PRUNE_SLACK_MS = DAY_MS;
/** Bytes read from the head of the file to find its first record; a record is about 130 bytes. */
const HEAD_BYTES = 4096;

function writeRecords(path: string, records: readonly StatsRecord[]): void {
	const temporary = `${path}.${process.pid}.tmp`;
	writeFileSync(temporary, records.map((record) => serializeStatsRecord(record) + "\n").join(""), "utf-8");
	renameSync(temporary, path);
}

function loadRecords(path: string): { kept: StatsRecord[]; dropped: number } {
	const raw = readFileSync(path, "utf-8");
	const kept: StatsRecord[] = [];
	let dropped = 0;
	for (const line of raw.split("\n")) {
		if (!line.trim()) continue;
		const record = parseStatsLine(line);
		if (!record || !isUsableRecord(record)) {
			dropped += 1;
			continue;
		}
		kept.push(record);
	}
	return { kept, dropped };
}

/** A clean read needs no lock. A repair must use the records as of taking it,
 * not the older snapshot that revealed the bad line. Storage is best-effort. */
export function readStatsRecords(path: string): StatsRecord[] {
	let records: ReturnType<typeof loadRecords>;
	try { records = loadRecords(path); } catch { return []; }
	if (records.dropped > 0) {
		try {
			withFileLock(path, () => {
				records = loadRecords(path);
				if (records.dropped > 0) writeRecords(path, records.kept);
			});
		} catch {
			// The in-memory view is still filtered; a rewrite failure must not hide stats.
		}
	}
	return records.kept;
}

/**
 * The timestamp of the file's first record, which is its oldest: records are appended as responses end, and a
 * rewrite keeps their order. Undefined when the file has no first line that is a record.
 */
function oldestTimestamp(path: string): number | undefined {
	let fd: number;
	try {
		fd = openSync(path, "r");
	} catch {
		return undefined;
	}
	try {
		const head = Buffer.alloc(HEAD_BYTES);
		const read = readSync(fd, head, 0, HEAD_BYTES, 0);
		const end = head.subarray(0, read).indexOf(0x0a);
		return end < 0 ? undefined : parseStatsLine(head.subarray(0, end).toString("utf-8"))?.ts;
	} finally {
		closeSync(fd);
	}
}

/** What a collector holds in memory of the responses it measured. */
export interface StatsCollector {
	/** The last response sampled, undefined before the first. A failed response is counted in the file and leaves this one in place. */
	lastSample(): ResponseSample | undefined;
}

export function createStatsCollector(pi: ExtensionAPI, agentDir: string): StatsCollector {
	const path = join(agentDir, "model-stats.jsonl");
	let attempt: { startedAt: number; firstTokenAt?: number } | undefined;
	let writesSincePrune = 0;
	let lastSample: ResponseSample | undefined;
	pi.on("before_provider_headers", () => {
		attempt = { startedAt: Date.now() };
	});
	pi.on("provider_stream_event", () => {
		if (attempt && attempt.firstTokenAt === undefined) attempt.firstTokenAt = Date.now();
	});
	pi.on("message_end", (event) => {
		const open = attempt;
		attempt = undefined;
		if (!open || event.message.role !== "assistant") return;
		const message = event.message;
		const finishedAt = Date.now();
		const key = `${message.provider}/${message.model}`;
		const outcome = classifyOutcome(message.stopReason, message.errorMessage);
		const effort = message.thinkingLevel === undefined ? {} : { effort: message.thinkingLevel };
		const record: StatsRecord = outcome === "ok"
			? { type: "ok", ts: finishedAt, key, ttftMs: (open.firstTokenAt ?? finishedAt) - open.startedAt,
				totalMs: finishedAt - open.startedAt, outputTokens: message.usage.output, ...effort }
			: { type: "fail", ts: finishedAt, key, kind: outcome, ...effort };
		if (!isUsableRecord(record)) return;
		if (record.type === "ok") lastSample = record;
		try {
			withFileLock(path, () => {
				appendFileSync(path, `${serializeStatsRecord(record)}\n`, "utf-8");
				if (++writesSincePrune < PRUNE_EVERY) return;
				writesSincePrune = 0;
				const cutoff = Date.now() - WEEK_MS;
				const oldest = oldestTimestamp(path);
				// A head that is no record is rewritten as before: reading drops the invalid lines.
				if (oldest === undefined || oldest < cutoff - PRUNE_SLACK_MS) writeRecords(path, pruneRecords(loadRecords(path).kept, cutoff));
			});
		} catch {
			// Stats are best-effort; a storage failure must not disturb the turn.
		}
	});
	return { lastSample: () => lastSample };
}

/** The collector of a session that reads nothing back from it: an isolated worker's. */
export function registerStatsCollector(pi: ExtensionAPI, agentDir: string): void {
	createStatsCollector(pi, agentDir);
}
