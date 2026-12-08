import { constants, closeSync, fchmodSync, fstatSync, lstatSync, mkdirSync, openSync, chmodSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { DatabaseSync, type StatementSync } from "node:sqlite";

type OpenStatus = "pending" | "blocked";
export type QuestionStatus = OpenStatus | "answered" | "dismissed";
export type ActionStatus = OpenStatus | "done" | "dismissed";
export type ItemStatus = QuestionStatus | ActionStatus;
export type ItemKind = "question" | "action";

export const isOpen = (status: ItemStatus): status is OpenStatus => status === "pending" || status === "blocked";

export type DiscussionUpdate =
	| { kind: "comment" | "block"; comment: string }
	| { kind: "unblock" };
export type ItemActivity = DiscussionUpdate & { revision: number; at: string };

interface ItemBase {
	/** `Q<number>` for a question, `OA<number>` for an operator action; each kind has its own sequence per project. */
	id: string;
	project: string;
	number: number;
	context: string;
	revision: number;
	createdAt: string;
	updatedAt: string;
	activity: readonly ItemActivity[];
	sessionId: string;
	toolCallId: string;
}

/** Something the user decides. */
export interface Question extends ItemBase {
	kind: "question";
	question: string;
	options: string[];
	/** Numbers of the options the asker recommends, counted from 1. */
	recommended: number[];
	recommendation: string;
	status: QuestionStatus;
	answer: string | null;
}

/** Something only the user can do. */
export interface OperatorAction extends ItemBase {
	kind: "action";
	request: string;
	instructions: string;
	/** Absolute path of a file that the action creates when it ends; null when it leaves none. */
	marker: string | null;
	status: ActionStatus;
	/** The user's note on the outcome; null while open and when none was written. */
	note: string | null;
	/** The action stands as closed by `closeOnMarker`: its marker appeared and nobody has reported on it since. */
	closedOnMarker: boolean;
}

export type InboxItem = Question | OperatorAction;

export interface AskInput {
	question: string;
	context: string;
	options: string[];
	recommended: number[];
	recommendation: string;
	sessionId: string;
	toolCallId: string;
}

export interface RequestInput {
	request: string;
	instructions: string;
	context: string;
	marker: string | null;
	sessionId: string;
	toolCallId: string;
}

/**
 * The state an item is put into. A question is answered (text required), dismissed (no text) or reopened;
 * an operator action is done or dismissed, each with an optional note of the user, or reopened.
 */
export type Resolution =
	| { status: "pending" }
	| { status: "answered"; answer: string }
	| { status: "done"; note: string | null }
	| { status: "dismissed"; note: string | null };

export interface InboxStore {
	/** All items of both kinds, oldest first, including resolved ones. */
	list(project: string): InboxItem[];
	get(project: string, id: string): InboxItem;
	/** The first ask for (project, sessionId, toolCallId) wins, even after resolution. */
	ask(project: string, input: AskInput): Question;
	/** The first request for (project, sessionId, toolCallId) wins, even after resolution. */
	request(project: string, input: RequestInput): OperatorAction;
	/** Every successful compare-and-swap increments revision, including a same-value edit. */
	resolve(project: string, id: string, revision: number, resolution: Resolution): InboxItem;
	/** Records a nonterminal change with the same compare-and-swap used for resolutions. */
	discuss(project: string, id: string, revision: number, update: DiscussionUpdate): InboxItem;
	/**
	 * Closes an operator action as done because its marker appeared. A comment leaves the marker armed;
	 * blocking or resolving the action hands completion back to the user.
	 */
	closeOnMarker(project: string, id: string): OperatorAction;
	/**
	 * Differs after every committed change to any project's items, through this store or another connection.
	 * While it is equal, a list read at the earlier value is still current; reading it does not read the items.
	 */
	generation(): string;
	close(): void;
}

export const INBOX_LIMITS = Object.freeze({
	question: 2_000,
	request: 2_000,
	context: 12_000,
	instructions: 12_000,
	options: 9,
	option: 2_000,
	recommendation: 4_000,
	answer: 16_000,
	note: 16_000,
	comment: 2_000,
	marker: 4_096,
	project: 16_384,
	sessionId: 4_096,
	toolCallId: 4_096,
});

export type InboxStoreErrorCode = "validation" | "not_found" | "conflict" | "closed" | "schema";

export class InboxStoreError extends Error {
	readonly code: InboxStoreErrorCode;

	constructor(code: InboxStoreErrorCode, message: string, options?: ErrorOptions) {
		super(message, options);
		this.name = "InboxStoreError";
		this.code = code;
	}
}

const ID_PREFIX: Readonly<Record<ItemKind, string>> = { question: "Q", action: "OA" };
const ID = /^(Q|OA)([1-9]\d*)$/;

export function itemId(kind: ItemKind, number: number): string {
	return `${ID_PREFIX[kind]}${number}`;
}

/** The kind and number an id names; ids are exact (`Q12`, `OA3`). */
export function parseItemId(id: string): { kind: ItemKind; number: number } {
	const match = typeof id === "string" ? ID.exec(id) : null;
	if (match === null || !Number.isSafeInteger(Number(match[2]))) {
		throw new InboxStoreError("validation", "An item ID is Q (a question) or OA (an operator action) followed by a positive safe integer");
	}
	return { kind: match[1] === "Q" ? "question" : "action", number: Number(match[2]) };
}

function text(value: unknown, name: string, limit: number, nonempty: boolean): asserts value is string {
	if (typeof value !== "string" || value.length > limit || value.includes("\0") || (nonempty && !value.trim())) {
		throw new InboxStoreError("validation", `${name} must be ${nonempty ? "a nonempty" : "a"} string of at most ${limit} characters without NULs`);
	}
}

function validateProject(project: string): void {
	text(project, "project", INBOX_LIMITS.project, true);
}

function validateOrigin(input: { sessionId: string; toolCallId: string }): void {
	text(input.sessionId, "sessionId", INBOX_LIMITS.sessionId, true);
	text(input.toolCallId, "toolCallId", INBOX_LIMITS.toolCallId, true);
}

function validateAsk(project: string, input: AskInput): void {
	validateProject(project);
	if (!input || typeof input !== "object") throw new InboxStoreError("validation", "Ask input is required");
	text(input.question, "question", INBOX_LIMITS.question, true);
	text(input.context, "context", INBOX_LIMITS.context, false);
	text(input.recommendation, "recommendation", INBOX_LIMITS.recommendation, false);
	validateOrigin(input);
	if (!Array.isArray(input.options) || input.options.length > INBOX_LIMITS.options) {
		throw new InboxStoreError("validation", `options must be an array of at most ${INBOX_LIMITS.options} strings`);
	}
	// Do not use forEach: sparse arrays must not bypass validation.
	for (const option of input.options) text(option, "option", INBOX_LIMITS.option, true);
	if (!Array.isArray(input.recommended) || input.recommended.length > input.options.length) {
		throw new InboxStoreError("validation", "recommended must be an array of option numbers, at most one per option");
	}
	for (let i = 0; i < input.recommended.length; i++) {
		const number: unknown = input.recommended[i];
		if (typeof number !== "number" || !Number.isSafeInteger(number) || number < 1 || number > input.options.length || input.recommended.indexOf(number) !== i) {
			throw new InboxStoreError("validation", `recommended must name distinct options by number, 1 to ${input.options.length}`);
		}
	}
}

function validateMarker(marker: unknown): void {
	if (marker === null) return;
	text(marker, "marker", INBOX_LIMITS.marker, true);
	// The path is shown inside the texts the model reads: no control character (C0, DEL, C1) and no line or paragraph separator.
	if (!marker.startsWith("/") || marker.endsWith("/") || /[\u0000-\u001f\u007f-\u009f\u2028\u2029]/.test(marker)) {
		throw new InboxStoreError("validation", "marker must be the absolute path of a file, without control characters or line separators");
	}
}

function validateRequest(project: string, input: RequestInput): void {
	validateProject(project);
	if (!input || typeof input !== "object") throw new InboxStoreError("validation", "Request input is required");
	text(input.request, "request", INBOX_LIMITS.request, true);
	text(input.instructions, "instructions", INBOX_LIMITS.instructions, false);
	text(input.context, "context", INBOX_LIMITS.context, false);
	validateMarker(input.marker);
	validateOrigin(input);
}

function validateRevision(revision: number): void {
	if (!Number.isSafeInteger(revision) || revision < 1 || revision >= Number.MAX_SAFE_INTEGER) {
		throw new InboxStoreError("validation", "revision must be a positive safe integer below the maximum");
	}
}

function validateQuestionState(status: unknown, answer: unknown): void {
	if (status === "answered") text(answer, "answer", INBOX_LIMITS.answer, true);
	else if ((status !== "pending" && status !== "dismissed") || answer !== null) {
		throw new InboxStoreError("validation", "A pending or dismissed question has no answer; a question is pending, answered or dismissed");
	}
}

function validateActionState(status: unknown, note: unknown): void {
	if (status === "pending") {
		if (note !== null) throw new InboxStoreError("validation", "A pending operator action has no note");
	} else if (status !== "done" && status !== "dismissed") {
		throw new InboxStoreError("validation", "An operator action is pending, done or dismissed");
	} else if (note !== null) text(note, "note", INBOX_LIMITS.note, true);
}

/** The stored state a resolution gives an item of this kind, or a validation error naming the mismatch. */
function resolved(kind: ItemKind, resolution: Resolution): { status: ItemStatus; text: string | null } {
	if (!resolution || typeof resolution !== "object") throw new InboxStoreError("validation", "A resolution is required");
	const status: unknown = resolution.status;
	if (kind === "question") {
		if (status === "done") throw new InboxStoreError("validation", "A question is answered, not done");
		const answer: unknown = resolution.status === "answered" ? resolution.answer : resolution.status === "dismissed" ? resolution.note : null;
		validateQuestionState(status, answer);
		return { status: status as QuestionStatus, text: answer as string | null };
	}
	if (status === "answered") throw new InboxStoreError("validation", "An operator action is done, not answered");
	const note: unknown = resolution.status === "done" || resolution.status === "dismissed" ? resolution.note : null;
	validateActionState(status, note);
	return { status: status as ActionStatus, text: note as string | null };
}

function copy<T extends InboxItem>(item: T): T {
	const activity = item.activity.map((entry) => ({ ...entry }));
	return item.kind === "question" ? { ...item, activity, options: [...item.options], recommended: [...item.recommended] } : { ...item, activity };
}

function notFound(id: string): never {
	throw new InboxStoreError("not_found", `${id} was not found in this project`);
}

function checkRevision(item: InboxItem, revision: number): void {
	if (item.revision !== revision) {
		throw new InboxStoreError("conflict", `${item.id} changed (expected revision ${revision}, current ${item.revision}); reload before saving`);
	}
}

const FIRST_REVISION = 1;
const MARKER_REVISION = FIRST_REVISION + 1;

/** A plain comment advances the public CAS revision, not the lifecycle revision shared with old sessions. */
function commentCount(activity: readonly ItemActivity[]): number {
	return activity.reduce((count, entry) => count + (entry.kind === "comment" ? 1 : 0), 0);
}

function lifecycleRevision(item: InboxItem): number {
	return item.revision - commentCount(item.activity);
}

export function currentActivity(item: InboxItem): ItemActivity | undefined {
	const latest = item.activity.at(-1);
	return latest?.revision === item.revision ? latest : undefined;
}

/** A gap before a blocker means a resolution (possibly from an old session) has superseded it. */
export function blockerOf(item: Pick<InboxItem, "activity" | "revision">): string | null {
	let revision = item.revision;
	for (let i = item.activity.length - 1; i >= 0; i--) {
		const entry = item.activity[i]!;
		if (entry.revision !== revision-- || entry.kind === "unblock") break;
		if (entry.kind === "block") return entry.comment;
	}
	return null;
}

function withDiscussion(item: InboxItem, update: DiscussionUpdate): InboxItem {
	if (!update || (update.kind !== "comment" && update.kind !== "block" && update.kind !== "unblock")) {
		throw new InboxStoreError("validation", "A discussion update must be a comment, block or unblock");
	}
	if (!isOpen(item.status)) throw new InboxStoreError("validation", `${item.id} is not open`);
	if (update.kind === "unblock") {
		if (item.status !== "blocked") throw new InboxStoreError("validation", `${item.id} is not blocked`);
	} else text(update.comment, "comment", INBOX_LIMITS.comment, true);
	const status = update.kind === "block" ? "blocked" : update.kind === "unblock" ? "pending" : item.status;
	const revision = item.revision + 1, updatedAt = new Date().toISOString();
	const entry: ItemActivity = update.kind === "unblock" ? { kind: update.kind, revision, at: updatedAt }
		: { kind: update.kind, comment: update.comment, revision, at: updatedAt };
	return { ...item, status, revision, updatedAt, activity: [...item.activity, entry] };
}

/** An operator action with a marker; one that `awaitsMarker` is still to be closed on it. */
export type MarkedAction = OperatorAction & { marker: string };

export function awaitsMarker(item: InboxItem): item is MarkedAction {
	return item.kind === "action" && item.marker !== null && item.status === "pending" && lifecycleRevision(item) === FIRST_REVISION;
}

function markerClosure(item: InboxItem, updatedAt: string): OperatorAction {
	if (item.kind !== "action" || item.marker === null) throw new InboxStoreError("validation", `${item.id} has no marker to close it on`);
	if (!awaitsMarker(item)) throw new InboxStoreError("conflict", `${item.id} no longer awaits its completion marker`);
	return { ...item, status: "done", note: null, closedOnMarker: true, revision: item.revision + 1, updatedAt };
}

/**
 * Both kinds in one list, oldest first. Each kind keeps its ascending numbers, which are the order of its
 * creation, whatever its timestamps say (a clock set back does not reorder a kind); a question and an action are
 * placed by their creation times, and of two created at the same instant the question comes first.
 */
function interleave(questions: readonly Question[], actions: readonly OperatorAction[]): InboxItem[] {
	const items: InboxItem[] = [];
	let q = 0, a = 0;
	while (q < questions.length && a < actions.length) {
		items.push(questions[q]!.createdAt <= actions[a]!.createdAt ? questions[q++]! : actions[a++]!);
	}
	return [...items, ...questions.slice(q), ...actions.slice(a)];
}

function withState<T extends InboxItem>(item: T, state: { status: ItemStatus; text: string | null }, revision: number, updatedAt: string): T {
	if (item.status === "blocked" && state.status === "pending") throw new InboxStoreError("validation", `${item.id} is open but blocked; use unblock ${item.id}`);
	return item.kind === "question"
		? { ...item, status: state.status as QuestionStatus, answer: state.text, revision, updatedAt }
		: { ...item, status: state.status as ActionStatus, note: state.text, closedOnMarker: false, revision, updatedAt };
}

/** A strict in-memory implementation for consumers and the shared contract tests. */
export class MemoryInboxStore implements InboxStore {
	private readonly projects = new Map<string, { question: Question[]; action: OperatorAction[] }>();
	private changes = 0;
	private closed = false;

	private ensureOpen(): void {
		if (this.closed) throw new InboxStoreError("closed", "Inbox store is closed");
	}

	private items(project: string): { question: Question[]; action: OperatorAction[] } {
		let items = this.projects.get(project);
		if (items === undefined) {
			items = { question: [], action: [] };
			this.projects.set(project, items);
		}
		return items;
	}

	list(project: string): InboxItem[] {
		this.ensureOpen();
		validateProject(project);
		const items = this.projects.get(project);
		return items === undefined ? [] : interleave(items.question, items.action).map(copy);
	}

	get(project: string, id: string): InboxItem {
		this.ensureOpen();
		validateProject(project);
		const { kind, number } = parseItemId(id);
		const item = this.projects.get(project)?.[kind][number - 1];
		return item ? copy(item) : notFound(id);
	}

	ask(project: string, input: AskInput): Question {
		this.ensureOpen();
		validateAsk(project, input);
		const questions = this.items(project).question;
		const existing = questions.find((q) => q.sessionId === input.sessionId && q.toolCallId === input.toolCallId);
		if (existing) return copy(existing);
		const now = new Date().toISOString();
		const question: Question = {
			...input, options: [...input.options], recommended: [...input.recommended], kind: "question", id: itemId("question", questions.length + 1),
			project, number: questions.length + 1, status: "pending", answer: null, revision: 1, createdAt: now, updatedAt: now, activity: [],
		};
		questions.push(question);
		this.changes++;
		return copy(question);
	}

	request(project: string, input: RequestInput): OperatorAction {
		this.ensureOpen();
		validateRequest(project, input);
		const actions = this.items(project).action;
		const existing = actions.find((a) => a.sessionId === input.sessionId && a.toolCallId === input.toolCallId);
		if (existing) return copy(existing);
		const now = new Date().toISOString();
		const action: OperatorAction = {
			...input, kind: "action", id: itemId("action", actions.length + 1), project, number: actions.length + 1,
			status: "pending", note: null, closedOnMarker: false, revision: 1, createdAt: now, updatedAt: now, activity: [],
		};
		actions.push(action);
		this.changes++;
		return copy(action);
	}

	resolve(project: string, id: string, revision: number, resolution: Resolution): InboxItem {
		return this.change(project, id, revision, (item) => withState(item, resolved(item.kind, resolution), revision + 1, new Date().toISOString()));
	}

	discuss(project: string, id: string, revision: number, update: DiscussionUpdate): InboxItem {
		return this.change(project, id, revision, (item) => withDiscussion(item, update));
	}

	private change(project: string, id: string, revision: number, apply: (item: InboxItem) => InboxItem): InboxItem {
		this.ensureOpen();
		validateRevision(revision);
		const item = this.get(project, id);
		checkRevision(item, revision);
		const updated = apply(item);
		(this.items(project)[item.kind] as InboxItem[])[item.number - 1] = updated;
		this.changes++;
		return copy(updated);
	}

	closeOnMarker(project: string, id: string): OperatorAction {
		this.ensureOpen();
		const closed = markerClosure(this.get(project, id), new Date().toISOString());
		this.items(project).action[closed.number - 1] = closed;
		this.changes++;
		return copy(closed);
	}

	generation(): string {
		this.ensureOpen();
		return String(this.changes);
	}

	close(): void {
		this.closed = true;
	}
}

const SCHEMA_VERSION = 1;
const QUESTION_COLUMNS = "project, number, question, context, options, recommended, recommendation, status, answer, revision, created_at, updated_at, session_id, tool_call_id";
const ACTION_COLUMNS = "project, number, request, instructions, context, status, note, revision, created_at, updated_at, session_id, tool_call_id, marker, marker_revision";

type Row = Record<string, unknown>;

function readActivity(value: unknown): ItemActivity[] {
	const parsed: unknown = JSON.parse(value as string);
	if (!Array.isArray(parsed)) throw new Error("Invalid activity");
	let previous = FIRST_REVISION;
	const activity: ItemActivity[] = [];
	for (const entry of parsed) {
		if (typeof entry !== "object" || entry === null || !Number.isSafeInteger(entry.revision) || entry.revision <= previous ||
			typeof entry.at !== "string" || !Number.isFinite(Date.parse(entry.at))) throw new Error("Invalid activity entry");
		const { kind, revision, at } = entry;
		if (kind === "unblock") activity.push({ kind, revision, at });
		else {
			if (kind !== "comment" && kind !== "block") throw new Error("Invalid activity kind");
			text(entry.comment, "comment", INBOX_LIMITS.comment, true);
			activity.push({ kind, revision, at, comment: entry.comment });
		}
		previous = revision;
	}
	return activity;
}

function rowBase(row: Row, kind: ItemKind): ItemBase {
	const number = row.number as number;
	parseItemId(itemId(kind, number));
	if (!Number.isSafeInteger(row.revision) || (row.revision as number) < FIRST_REVISION) throw new Error("Invalid revision");
	const activity = readActivity(row.activity);
	const revision = (row.revision as number) + commentCount(activity);
	if (!Number.isSafeInteger(revision) || (activity.length > 0 && activity.at(-1)!.revision > revision)) throw new Error("Invalid activity revision");
	if (typeof row.created_at !== "string" || typeof row.updated_at !== "string" ||
		!Number.isFinite(Date.parse(row.created_at)) || !Number.isFinite(Date.parse(row.updated_at))) {
		throw new Error("Invalid timestamps");
	}
	return {
		id: itemId(kind, number), project: row.project as string, number, context: row.context as string, revision, activity,
		createdAt: row.created_at, updatedAt: row.updated_at, sessionId: row.session_id as string, toolCallId: row.tool_call_id as string,
	};
}

function projectedStatus<S extends ItemStatus>(status: S, item: ItemBase): S | "blocked" {
	if (blockerOf(item) === null) return status;
	if (status !== "pending") throw new Error("A resolved item has an active blocker");
	return "blocked";
}

function questionFromRow(row: Row): Question {
	try {
		const input: AskInput = {
			question: row.question as string,
			context: row.context as string,
			options: JSON.parse(row.options as string),
			recommended: JSON.parse(row.recommended as string),
			recommendation: row.recommendation as string,
			sessionId: row.session_id as string,
			toolCallId: row.tool_call_id as string,
		};
		validateAsk(row.project as string, input);
		validateQuestionState(row.status, row.answer);
		const item = rowBase(row, "question");
		return { ...input, ...item, kind: "question", status: projectedStatus(row.status as QuestionStatus, item), answer: row.answer as string | null };
	} catch (cause) {
		throw new InboxStoreError("schema", "Invalid question record; database was not reset", { cause });
	}
}

function actionFromRow(row: Row): OperatorAction {
	try {
		const input: RequestInput = {
			request: row.request as string,
			instructions: row.instructions as string,
			context: row.context as string,
			marker: row.marker as string | null,
			sessionId: row.session_id as string,
			toolCallId: row.tool_call_id as string,
		};
		validateRequest(row.project as string, input);
		validateActionState(row.status, row.note);
		// A marker closes only at the second lifecycle revision, even if comments advanced the public revision first.
		if (row.marker_revision !== null && row.marker_revision !== MARKER_REVISION) throw new Error("Invalid marker revision");
		const closedOnMarker = row.marker_revision !== null && row.revision === MARKER_REVISION;
		if (closedOnMarker && (row.status !== "done" || row.note !== null || input.marker === null)) throw new Error("Invalid marker closure");
		const item = rowBase(row, "action");
		return { ...input, ...item, kind: "action", status: projectedStatus(row.status as ActionStatus, item), note: row.note as string | null, closedOnMarker };
	} catch (cause) {
		throw new InboxStoreError("schema", "Invalid operator action record; database was not reset", { cause });
	}
}

/** Only the immediate storage directory is tightened, never Pi's home or any other ancestor. */
function privateDatabasePath(path: string): string {
	if (path === ":memory:") return path;
	const absolute = resolve(path);
	const directory = dirname(absolute);
	mkdirSync(directory, { recursive: true, mode: 0o700 });
	if (!lstatSync(directory).isDirectory()) throw new Error("Inbox database directory must not be a symlink");
	chmodSync(directory, 0o700);
	const fd = openSync(absolute, constants.O_CREAT | constants.O_RDWR | constants.O_NOFOLLOW, 0o600);
	try {
		if (!fstatSync(fd).isFile()) throw new Error("Inbox database must be a regular file");
		fchmodSync(fd, 0o600);
	} finally {
		closeSync(fd);
	}
	return absolute;
}

/**
 * Questions live in the tables of the first schema (`projects`, `decisions`); what came later is added to it
 * without a new schema version: a column of recommended options, a second sequence per project, the table of
 * operator actions and its two marker columns. Earlier code names its columns and tables, so sessions that still
 * run it keep reading and writing what they know in the same file and do not see the rest.
 */
export class SqliteInboxStore implements InboxStore {
	private readonly database: DatabaseSync;
	private readonly dataVersion: StatementSync;
	private commits = 0;
	private closed = false;

	constructor(path: string) {
		this.database = new DatabaseSync(privateDatabasePath(path));
		try {
			// A write reservation before reading sequences or revisions prevents deferred-transaction races.
			this.database.exec("PRAGMA busy_timeout = 10000; PRAGMA foreign_keys = ON;");
			this.transaction(() => this.initialize());
			this.dataVersion = this.database.prepare("PRAGMA data_version");
		} catch (cause) {
			this.database.close();
			const reason = cause instanceof Error ? cause.message : String(cause);
			throw new InboxStoreError("schema", `Cannot open inbox database: ${reason}; it was not reset`, { cause });
		}
	}

	private initialize(): void {
		const version = this.database.prepare("PRAGMA user_version").get()!.user_version;
		if (version !== 0 && version !== SCHEMA_VERSION) {
			throw new Error(`Unsupported inbox schema version ${version}`);
		}
		if (version === 0) {
			const existing = this.database.prepare("SELECT name FROM sqlite_schema WHERE name NOT LIKE 'sqlite_%'").all();
			if (existing.length) throw new Error("Unversioned nonempty database is not an inbox database");
			this.database.exec(`
				CREATE TABLE projects (
					project TEXT PRIMARY KEY,
					next_number INTEGER NOT NULL CHECK(next_number > 0)
				) STRICT;
				CREATE TABLE decisions (
					project TEXT NOT NULL REFERENCES projects(project),
					number INTEGER NOT NULL CHECK(number > 0),
					question TEXT NOT NULL,
					context TEXT NOT NULL,
					options TEXT NOT NULL CHECK(json_valid(options) AND json_type(options) = 'array'),
					recommendation TEXT NOT NULL,
					status TEXT NOT NULL CHECK(status IN ('pending', 'answered', 'dismissed')),
					answer TEXT,
					revision INTEGER NOT NULL CHECK(revision > 0),
					created_at TEXT NOT NULL,
					updated_at TEXT NOT NULL,
					session_id TEXT NOT NULL,
					tool_call_id TEXT NOT NULL,
					PRIMARY KEY(project, number),
					UNIQUE(project, session_id, tool_call_id),
					CHECK((status = 'answered' AND answer IS NOT NULL AND length(trim(answer)) > 0)
						OR (status IN ('pending', 'dismissed') AND answer IS NULL))
				) STRICT;
				PRAGMA user_version = ${SCHEMA_VERSION};
			`);
		}
		const checks = this.database.prepare("PRAGMA quick_check").all();
		if (checks.length !== 1 || checks[0].quick_check !== "ok") throw new Error("Inbox database integrity check failed");
		// A claimed version alone is insufficient: fail closed on missing or incompatible tables, before anything is added.
		this.database.prepare("SELECT project, number, question, context, options, recommendation, status, answer, revision, created_at, updated_at, session_id, tool_call_id FROM decisions LIMIT 0").all();
		this.database.prepare("SELECT project, next_number FROM projects LIMIT 0").all();
		this.extend();
		this.database.prepare(`SELECT ${QUESTION_COLUMNS}, activity FROM decisions LIMIT 0`).all();
		this.database.prepare(`SELECT ${ACTION_COLUMNS}, activity FROM operator_actions LIMIT 0`).all();
		this.database.prepare("SELECT project, next_number, next_action_number FROM projects LIMIT 0").all();
	}

	/** Additions to the first schema, each applied once; see the class comment for why the version stays. */
	private extend(): void {
		const has = (table: string, column: string): boolean =>
			this.database.prepare("SELECT 1 FROM pragma_table_info(?) WHERE name = ?").get(table, column) !== undefined;
		if (!has("decisions", "recommended")) {
			this.database.exec("ALTER TABLE decisions ADD COLUMN recommended TEXT NOT NULL DEFAULT '[]' CHECK(json_valid(recommended) AND json_type(recommended) = 'array')");
		}
		if (!has("projects", "next_action_number")) {
			this.database.exec("ALTER TABLE projects ADD COLUMN next_action_number INTEGER NOT NULL DEFAULT 1 CHECK(next_action_number > 0)");
		}
		this.database.exec(`
			CREATE TABLE IF NOT EXISTS operator_actions (
				project TEXT NOT NULL REFERENCES projects(project),
				number INTEGER NOT NULL CHECK(number > 0),
				request TEXT NOT NULL,
				instructions TEXT NOT NULL,
				context TEXT NOT NULL,
				status TEXT NOT NULL CHECK(status IN ('pending', 'done', 'dismissed')),
				note TEXT,
				revision INTEGER NOT NULL CHECK(revision > 0),
				created_at TEXT NOT NULL,
				updated_at TEXT NOT NULL,
				session_id TEXT NOT NULL,
				tool_call_id TEXT NOT NULL,
				PRIMARY KEY(project, number),
				UNIQUE(project, session_id, tool_call_id),
				CHECK(note IS NULL OR (status IN ('done', 'dismissed') AND length(trim(note)) > 0))
			) STRICT;
		`);
		if (!has("operator_actions", "marker")) {
			this.database.exec("ALTER TABLE operator_actions ADD COLUMN marker TEXT CHECK(marker IS NULL OR length(marker) > 0)");
		}
		if (!has("operator_actions", "marker_revision")) {
			this.database.exec("ALTER TABLE operator_actions ADD COLUMN marker_revision INTEGER CHECK(marker_revision IS NULL OR marker_revision > 1)");
		}
		for (const table of ["decisions", "operator_actions"]) {
			if (!has(table, "activity")) this.database.exec(`ALTER TABLE ${table} ADD COLUMN activity TEXT NOT NULL DEFAULT '[]' CHECK(json_valid(activity) AND json_type(activity) = 'array')`);
		}
	}

	private ensureOpen(): void {
		if (this.closed) throw new InboxStoreError("closed", "Inbox store is closed");
	}

	private transaction<T>(operation: () => T): T {
		this.database.exec("BEGIN IMMEDIATE");
		try {
			const result = operation();
			this.database.exec("COMMIT");
			this.commits++;
			return result;
		} catch (error) {
			try { this.database.exec("ROLLBACK"); } catch { /* Preserve the original failure. */ }
			throw error;
		}
	}

	list(project: string): InboxItem[] {
		this.ensureOpen();
		validateProject(project);
		// Two tables, one state: inside a read transaction no other connection commits between the two reads.
		// It is not a change, so it does not go through transaction() and leaves the generation alone.
		this.database.exec("BEGIN");
		try {
			const questions = this.database.prepare(`SELECT ${QUESTION_COLUMNS}, activity FROM decisions WHERE project = ? ORDER BY number`).all(project).map(questionFromRow);
			const actions = this.database.prepare(`SELECT ${ACTION_COLUMNS}, activity FROM operator_actions WHERE project = ? ORDER BY number`).all(project).map(actionFromRow);
			return interleave(questions, actions);
		} finally {
			this.database.exec("COMMIT");
		}
	}

	get(project: string, id: string): InboxItem {
		this.ensureOpen();
		validateProject(project);
		const { kind, number } = parseItemId(id);
		if (kind === "question") {
			const row = this.database.prepare(`SELECT ${QUESTION_COLUMNS}, activity FROM decisions WHERE project = ? AND number = ?`).get(project, number);
			return row ? questionFromRow(row) : notFound(id);
		}
		const row = this.database.prepare(`SELECT ${ACTION_COLUMNS}, activity FROM operator_actions WHERE project = ? AND number = ?`).get(project, number);
		return row ? actionFromRow(row) : notFound(id);
	}

	/** Takes the project's next number of one sequence inside the caller's transaction. */
	private allocate(project: string, sequence: "next_number" | "next_action_number"): number {
		this.database.prepare("INSERT INTO projects(project, next_number) VALUES (?, 1) ON CONFLICT(project) DO NOTHING").run(project);
		const number = this.database.prepare(`SELECT ${sequence} AS next FROM projects WHERE project = ?`).get(project)!.next as number;
		if (!Number.isSafeInteger(number) || number < 1 || number >= Number.MAX_SAFE_INTEGER) {
			throw new InboxStoreError("schema", "Project sequence is invalid or exhausted");
		}
		this.database.prepare(`UPDATE projects SET ${sequence} = ? WHERE project = ?`).run(number + 1, project);
		return number;
	}

	ask(project: string, input: AskInput): Question {
		this.ensureOpen();
		validateAsk(project, input);
		return this.transaction(() => {
			const existing = this.database.prepare(`SELECT ${QUESTION_COLUMNS}, activity FROM decisions WHERE project = ? AND session_id = ? AND tool_call_id = ?`)
				.get(project, input.sessionId, input.toolCallId);
			if (existing) return questionFromRow(existing);
			const number = this.allocate(project, "next_number");
			const now = new Date().toISOString();
			this.database.prepare(`INSERT INTO decisions (${QUESTION_COLUMNS}) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`).run(
				project, number, input.question, input.context, JSON.stringify(input.options), JSON.stringify(input.recommended), input.recommendation,
				"pending", null, 1, now, now, input.sessionId, input.toolCallId,
			);
			return {
				...input, options: [...input.options], recommended: [...input.recommended], kind: "question", id: itemId("question", number), project, number,
				status: "pending", answer: null, revision: 1, createdAt: now, updatedAt: now, activity: [],
			};
		});
	}

	request(project: string, input: RequestInput): OperatorAction {
		this.ensureOpen();
		validateRequest(project, input);
		return this.transaction(() => {
			const existing = this.database.prepare(`SELECT ${ACTION_COLUMNS}, activity FROM operator_actions WHERE project = ? AND session_id = ? AND tool_call_id = ?`)
				.get(project, input.sessionId, input.toolCallId);
			if (existing) return actionFromRow(existing);
			const number = this.allocate(project, "next_action_number");
			const now = new Date().toISOString();
			this.database.prepare(`INSERT INTO operator_actions (${ACTION_COLUMNS}) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`).run(
				project, number, input.request, input.instructions, input.context, "pending", null, 1, now, now, input.sessionId, input.toolCallId, input.marker, null,
			);
			return { ...input, kind: "action", id: itemId("action", number), project, number, status: "pending", note: null, closedOnMarker: false, revision: 1, createdAt: now, updatedAt: now, activity: [] };
		});
	}

	resolve(project: string, id: string, revision: number, resolution: Resolution): InboxItem {
		return this.change(project, id, revision, (item) => withState(item, resolved(item.kind, resolution), revision + 1, new Date().toISOString()));
	}

	discuss(project: string, id: string, revision: number, update: DiscussionUpdate): InboxItem {
		return this.change(project, id, revision, (item) => withDiscussion(item, update));
	}

	private change(project: string, id: string, revision: number, apply: (item: InboxItem) => InboxItem): InboxItem {
		this.ensureOpen();
		validateRevision(revision);
		return this.transaction(() => {
			const item = this.get(project, id);
			checkRevision(item, revision);
			const updated = apply(item);
			const statement = updated.kind === "question"
				? "UPDATE decisions SET status = ?, answer = ?, revision = ?, updated_at = ?, activity = ? WHERE project = ? AND number = ? AND revision = ?"
				: "UPDATE operator_actions SET status = ?, note = ?, revision = ?, updated_at = ?, activity = ? WHERE project = ? AND number = ? AND revision = ?";
			// Readers from before discussion see a blocked item as pending, never resolved.
			const status = updated.status === "blocked" ? "pending" : updated.status;
			this.database.prepare(statement).run(status, updated.kind === "question" ? updated.answer : updated.note, lifecycleRevision(updated),
				updated.updatedAt, JSON.stringify(updated.activity), project, item.number, lifecycleRevision(item));
			return this.get(project, id);
		});
	}

	closeOnMarker(project: string, id: string): OperatorAction {
		this.ensureOpen();
		return this.transaction(() => {
			const closed = markerClosure(this.get(project, id), new Date().toISOString());
			this.database.prepare("UPDATE operator_actions SET status = ?, note = ?, revision = ?, marker_revision = ?, updated_at = ? WHERE project = ? AND number = ? AND revision = ?")
				.run(closed.status, closed.note, MARKER_REVISION, MARKER_REVISION, closed.updatedAt, project, closed.number, FIRST_REVISION);
			return closed;
		});
	}

	generation(): string {
		this.ensureOpen();
		// data_version moves with other connections' commits and not with this one's, so the two are combined.
		return `${this.dataVersion.get()!.data_version}.${this.commits}`;
	}

	close(): void {
		if (this.closed) return;
		this.database.close();
		this.closed = true;
	}
}
