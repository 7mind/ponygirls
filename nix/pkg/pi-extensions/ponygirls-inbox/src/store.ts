import { constants, closeSync, fchmodSync, fstatSync, lstatSync, mkdirSync, openSync, chmodSync } from "node:fs";
import { randomUUID } from "node:crypto";
import { dirname, resolve } from "node:path";
import { DatabaseSync, type StatementSync } from "node:sqlite";

type OpenStatus = "pending" | "blocked";
export type QuestionStatus = OpenStatus | "answered" | "dismissed";
export type ActionStatus = OpenStatus | "done" | "dismissed";
/** An answer is asked (the model has not answered yet), unread, or viewed by the user. */
export type AnswerStatus = "asked" | "unread" | "viewed";
export type ItemStatus = QuestionStatus | ActionStatus | AnswerStatus;
export type ItemKind = "question" | "action" | "answer";

export const isOpen = (status: ItemStatus): status is OpenStatus => status === "pending" || status === "blocked";

/** What waits for the user: an open question or action, an answer still to come or not yet viewed. */
export const isWaiting = (item: Pick<InboxItem, "status">): boolean => isOpen(item.status) || item.status === "asked" || item.status === "unread";

export type DiscussionUpdate =
	| { kind: "comment" | "block"; comment: string }
	| { kind: "unblock" };
export type ItemActivity = DiscussionUpdate & { revision: number; at: string };

interface ItemBase {
	/** `Q<number>` for a question, `OA<number>` for an operator action, `A<number>` for an answer; each kind has its own sequence per project. */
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

/**
 * The model's answer to a question the user asked. `context` holds what the assistant said just before the
 * question, so that the user can recall where it was asked.
 */
export interface Answer extends ItemBase {
	kind: "answer";
	/** The user's question, as asked. */
	question: string;
	/** The model's answer; null while it is asked. */
	answer: string | null;
	/** The session entry of the user's message that asked the question; null where it was not found. */
	entryId: string | null;
	status: AnswerStatus;
}

/** The items the model is told about in indexes and notices: answers are the model's own words. */
export type DecisionItem = Question | OperatorAction;
export type InboxItem = DecisionItem | Answer;

export const isDecision = (item: InboxItem): item is DecisionItem => item.kind !== "answer";

export type QuestionRevision = Pick<Question, "id" | "revision">;

export interface AskInput {
	question: string;
	context: string;
	options: string[];
	recommended: number[];
	recommendation: string;
	sessionId: string;
	toolCallId: string;
}

/** A question the user asks through the inbox, before the model has answered it. */
export interface PoseInput {
	question: string;
	context: string;
	sessionId: string;
	toolCallId: string;
}

/**
 * The model's answer: to an asked entry (`id`), whose question it keeps, or as a new entry with its question.
 * `entryId` and `context` say where the question was asked; for an asked entry a null `entryId` keeps the stored one.
 */
export type RespondInput =
	| { id: string; answer: string; entryId: string | null; sessionId: string; toolCallId: string }
	| { id: null; question: string; answer: string; context: string; entryId: string | null; sessionId: string; toolCallId: string };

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
	| { status: "dismissed"; note: string | null }
	| { status: "viewed" }
	| { status: "unread" };

export interface InboxStore {
	/** All items of both kinds, oldest first, including resolved ones. */
	list(project: string): InboxItem[];
	get(project: string, id: string): InboxItem;
	/** The first ask for (project, sessionId, toolCallId) wins, even after resolution. */
	ask(project: string, input: AskInput): Question;
	/** Replay the first ask by origin, or insert only if the named project question still has this public revision. */
	askIfUnchanged(project: string, input: AskInput, guard: QuestionRevision): Question;
	/** The first request for (project, sessionId, toolCallId) wins, even after resolution. */
	request(project: string, input: RequestInput): OperatorAction;
	/** The first pose for (project, sessionId, toolCallId) wins. */
	pose(project: string, input: PoseInput): Answer;
	/**
	 * Answers an asked entry or creates an answered one; either is unread. A new entry is created once per
	 * (project, sessionId, toolCallId); an asked entry is answered once, and the same answer again returns it.
	 */
	respond(project: string, input: RespondInput): Answer;
	/** Every successful compare-and-swap increments revision, including a same-value edit. */
	resolve(project: string, id: string, revision: number, resolution: Resolution): InboxItem;
	/** A follow-up preserves any item's status; blocking and unblocking are for open decisions only. */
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
	/** Stable across connections to the same database. Used for delivery, never as authorization. */
	storeIdentity(): string;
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
	/** The question of an answer entry: what the user typed, which can be longer than a question the model asks. */
	userQuestion: 16_000,
	response: 64_000,
	entryId: 4_096,
	project: 16_384,
	sessionId: 4_096,
	toolCallId: 4_096,
});

export type InboxStoreErrorCode = "validation" | "not_found" | "conflict" | "closed" | "schema" | "storage" | "uncertain";

export class InboxStoreError extends Error {
	readonly code: InboxStoreErrorCode;

	constructor(code: InboxStoreErrorCode, message: string, options?: ErrorOptions) {
		super(message, options);
		this.name = "InboxStoreError";
		this.code = code;
	}
}

const ID_PREFIX: Readonly<Record<ItemKind, string>> = { question: "Q", action: "OA", answer: "A" };
const ID = /^(Q|OA|A)([1-9]\d*)$/;
const KIND_OF_PREFIX: Readonly<Record<string, ItemKind>> = { Q: "question", OA: "action", A: "answer" };

export function itemId(kind: ItemKind, number: number): string {
	return `${ID_PREFIX[kind]}${number}`;
}

/** The kind and number an id names; ids are exact (`Q12`, `OA3`). */
export function parseItemId(id: string): { kind: ItemKind; number: number } {
	const match = typeof id === "string" ? ID.exec(id) : null;
	if (match === null || !Number.isSafeInteger(Number(match[2]))) {
		throw new InboxStoreError("validation", "An item ID is Q (a question), OA (an operator action) or A (an answer) followed by a positive safe integer");
	}
	return { kind: KIND_OF_PREFIX[match[1]!]!, number: Number(match[2]) };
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

function validateEntryId(entryId: unknown): void {
	if (entryId !== null) text(entryId, "entryId", INBOX_LIMITS.entryId, true);
}

function validatePose(project: string, input: PoseInput): void {
	validateProject(project);
	if (!input || typeof input !== "object") throw new InboxStoreError("validation", "Pose input is required");
	text(input.question, "question", INBOX_LIMITS.userQuestion, true);
	text(input.context, "context", INBOX_LIMITS.context, false);
	validateOrigin(input);
}

function validateRespond(project: string, input: RespondInput): void {
	validateProject(project);
	if (!input || typeof input !== "object") throw new InboxStoreError("validation", "Respond input is required");
	text(input.answer, "answer", INBOX_LIMITS.response, true);
	validateEntryId(input.entryId);
	validateOrigin(input);
	if (input.id === null) {
		text(input.question, "question", INBOX_LIMITS.userQuestion, true);
		text(input.context, "context", INBOX_LIMITS.context, false);
	} else if (parseItemId(input.id).kind !== "answer") {
		throw new InboxStoreError("validation", `${input.id} is not an answer entry`);
	}
}

/** An asked entry has no answer and an unread one has one; a viewed one may have none, when the user set it aside unanswered. */
function validateAnswerState(status: unknown, answer: unknown): void {
	if (status === "asked") {
		if (answer !== null) throw new InboxStoreError("validation", "An asked entry has no answer yet");
	} else if (status === "unread" || (status === "viewed" && answer !== null)) text(answer, "answer", INBOX_LIMITS.response, true);
	else if (status !== "viewed") throw new InboxStoreError("validation", "An answer is asked, unread or viewed");
}

/**
 * The entry with the model's answer, or the entry itself when this answer was saved already. An entry without an
 * answer takes one even after the user set it aside: a late answer is unread again.
 */
function answered(item: InboxItem, input: Extract<RespondInput, { id: string }>, updatedAt: string): Answer | null {
	if (item.kind !== "answer") throw new InboxStoreError("validation", `${item.id} is not an answer entry`);
	if (item.answer !== null) {
		if (item.answer === input.answer) return null;
		throw new InboxStoreError("conflict", `${item.id} was answered already; a further answer goes into a new entry`);
	}
	return { ...item, answer: input.answer, entryId: input.entryId ?? item.entryId, status: "unread", revision: item.revision + 1, updatedAt };
}

function validateRevision(revision: number): void {
	if (!Number.isSafeInteger(revision) || revision < 1 || revision >= Number.MAX_SAFE_INTEGER) {
		throw new InboxStoreError("validation", "revision must be a positive safe integer below the maximum");
	}
}

export function questionId(id: string): string {
	if (parseItemId(id).kind !== "question") throw new InboxStoreError("validation", "Expected a question ID");
	return id;
}

function questionRevision(guard: QuestionRevision): QuestionRevision {
	if (!guard || typeof guard !== "object" || Array.isArray(guard)) throw new InboxStoreError("validation", "A question revision is required");
	const { id, revision } = guard;
	validateRevision(revision);
	return { id: questionId(id), revision };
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
	if (kind === "answer") {
		if (status !== "viewed" && status !== "unread") throw new InboxStoreError("validation", "An answer is marked viewed or unread");
		return { status, text: null };
	}
	if (status === "viewed" || status === "unread") throw new InboxStoreError("validation", "Only an answer is marked viewed or unread");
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
	if (update.kind !== "unblock") text(update.comment, "comment", INBOX_LIMITS.comment, true);
	const revision = item.revision + 1, updatedAt = new Date().toISOString();
	const entry: ItemActivity = update.kind === "unblock" ? { kind: update.kind, revision, at: updatedAt }
		: { kind: update.kind, comment: update.comment, revision, at: updatedAt };
	const change = { revision, updatedAt, activity: [...item.activity, entry] };
	if (update.kind === "comment") return { ...item, ...change };
	if (item.kind === "answer") throw new InboxStoreError("validation", `${item.id} is an answer: it takes no blocker`);
	if (!isOpen(item.status)) throw new InboxStoreError("validation", `${item.id} is not open`);
	if (update.kind === "unblock" && item.status !== "blocked") throw new InboxStoreError("validation", `${item.id} is not blocked`);
	return { ...item, ...change, status: update.kind === "block" ? "blocked" : "pending" };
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
 * All kinds in one list, oldest first. Each kind keeps its ascending numbers, which are the order of its
 * creation, whatever its timestamps say (a clock set back does not reorder a kind); items of different kinds are
 * placed by their creation times, and of several created at the same instant a question comes first, then an
 * action, then an answer.
 */
function interleave(...kinds: readonly (readonly InboxItem[])[]): InboxItem[] {
	const items: InboxItem[] = [];
	const next = kinds.map(() => 0);
	for (;;) {
		let pick = -1;
		for (let k = 0; k < kinds.length; k++) {
			const candidate = kinds[k]![next[k]!];
			if (candidate !== undefined && (pick < 0 || candidate.createdAt < kinds[pick]![next[pick]!]!.createdAt)) pick = k;
		}
		if (pick < 0) return items;
		items.push(kinds[pick]![next[pick]!++]!);
	}
}

function withState<T extends InboxItem>(item: T, state: { status: ItemStatus; text: string | null }, revision: number, updatedAt: string): T {
	if (item.status === "blocked" && state.status === "pending") throw new InboxStoreError("validation", `${item.id} is open but blocked; use unblock ${item.id}`);
	if (item.kind === "answer") {
		// An entry still waiting for its answer can be set aside (viewed), not made unread.
		if (item.answer === null && state.status === "unread") throw new InboxStoreError("validation", `${item.id} has no answer yet`);
		return { ...item, status: state.status as AnswerStatus, revision, updatedAt };
	}
	return item.kind === "question"
		? { ...item, status: state.status as QuestionStatus, answer: state.text, revision, updatedAt }
		: { ...item, status: state.status as ActionStatus, note: state.text, closedOnMarker: false, revision, updatedAt };
}

function newAnswer(project: string, number: number, question: string, answer: string | null, context: string, entryId: string | null,
	origin: { sessionId: string; toolCallId: string }, now: string): Answer {
	return {
		kind: "answer", id: itemId("answer", number), project, number, question, answer, context, entryId, status: answer === null ? "asked" : "unread",
		revision: FIRST_REVISION, createdAt: now, updatedAt: now, activity: [], sessionId: origin.sessionId, toolCallId: origin.toolCallId,
	};
}

/** A strict in-memory implementation for consumers and the shared contract tests. */
export class MemoryInboxStore implements InboxStore {
	private readonly identity = randomUUID();
	storeIdentity(): string { this.ensureOpen(); return this.identity; }
	private readonly projects = new Map<string, { question: Question[]; action: OperatorAction[]; answer: Answer[] }>();
	private changes = 0;
	private closed = false;

	private ensureOpen(): void {
		if (this.closed) throw new InboxStoreError("closed", "Inbox store is closed");
	}

	private items(project: string): { question: Question[]; action: OperatorAction[]; answer: Answer[] } {
		let items = this.projects.get(project);
		if (items === undefined) {
			items = { question: [], action: [], answer: [] };
			this.projects.set(project, items);
		}
		return items;
	}

	list(project: string): InboxItem[] {
		this.ensureOpen();
		validateProject(project);
		const items = this.projects.get(project);
		return items === undefined ? [] : interleave(items.question, items.action, items.answer).map(copy);
	}

	get(project: string, id: string): InboxItem {
		this.ensureOpen();
		validateProject(project);
		const { kind, number } = parseItemId(id);
		const item = this.projects.get(project)?.[kind][number - 1];
		return item ? copy(item) : notFound(id);
	}

	ask(project: string, input: AskInput): Question {
		return this.askOnce(project, input, null);
	}

	askIfUnchanged(project: string, input: AskInput, guard: QuestionRevision): Question {
		this.ensureOpen();
		return this.askOnce(project, input, questionRevision(guard));
	}

	private askOnce(project: string, input: AskInput, guard: QuestionRevision | null): Question {
		this.ensureOpen();
		validateAsk(project, input);
		const questions = this.items(project).question;
		const existing = questions.find((q) => q.sessionId === input.sessionId && q.toolCallId === input.toolCallId);
		if (existing) return copy(existing);
		if (guard !== null) checkRevision(this.get(project, guard.id), guard.revision);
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

	pose(project: string, input: PoseInput): Answer {
		this.ensureOpen();
		validatePose(project, input);
		const answers = this.items(project).answer;
		const existing = answers.find((a) => a.sessionId === input.sessionId && a.toolCallId === input.toolCallId);
		if (existing) return copy(existing);
		const answer = newAnswer(project, answers.length + 1, input.question, null, input.context, null, input, new Date().toISOString());
		answers.push(answer);
		this.changes++;
		return copy(answer);
	}

	respond(project: string, input: RespondInput): Answer {
		this.ensureOpen();
		validateRespond(project, input);
		const answers = this.items(project).answer;
		if (input.id !== null) {
			const item = this.get(project, input.id);
			const updated = answered(item, input, new Date().toISOString());
			if (updated === null) return item as Answer;
			answers[updated.number - 1] = updated;
			this.changes++;
			return copy(updated);
		}
		const existing = answers.find((a) => a.sessionId === input.sessionId && a.toolCallId === input.toolCallId);
		if (existing) return copy(existing);
		const answer = newAnswer(project, answers.length + 1, input.question, input.answer, input.context, input.entryId, input, new Date().toISOString());
		answers.push(answer);
		this.changes++;
		return copy(answer);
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
const ANSWER_COLUMNS = "project, number, question, answer, context, entry_id, status, revision, created_at, updated_at, session_id, tool_call_id";
const ACTION_COLUMNS = "project, number, request, instructions, context, status, note, revision, created_at, updated_at, session_id, tool_call_id, marker, marker_revision";

export type Row = Record<string, unknown>;
export type Parameter = string | number | null;

export interface InboxStatement {
	get(...parameters: Parameter[]): Row | undefined;
	all(...parameters: Parameter[]): Row[];
	run(...parameters: Parameter[]): void;
}

/** A write reserves the store before the first read; a list reads one consistent snapshot. */
export interface InboxDatabase {
	prepare(sql: string): InboxStatement;
	write<T>(operation: () => T): T;
	read<T>(operation: () => T): T;
	generation(): string;
	storeIdentity(): string;
	close(): void;
}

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

function answerFromRow(row: Row): Answer {
	try {
		validatePose(row.project as string, { question: row.question as string, context: row.context as string, sessionId: row.session_id as string, toolCallId: row.tool_call_id as string });
		validateEntryId(row.entry_id);
		validateAnswerState(row.status, row.answer);
		const item = rowBase(row, "answer");
		if (item.activity.some((entry) => entry.kind !== "comment")) throw new Error("An answer cannot have blocker activity");
		return { ...item, kind: "answer", question: row.question as string, answer: row.answer as string | null, entryId: row.entry_id as string | null, status: row.status as AnswerStatus };
	} catch (cause) {
		throw new InboxStoreError("schema", "Invalid answer record; database was not reset", { cause });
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
 * without a new schema version: a column of recommended options, a second and a third sequence per project, the
 * table of operator actions and its two marker columns, the table of answers. Earlier code names its columns and tables, so sessions that still
 * run it keep reading and writing what they know in the same file and do not see the rest.
 */
class SqliteDatabase implements InboxDatabase {
	private readonly database: DatabaseSync;
	private readonly dataVersion: StatementSync;
	private commits = 0;

	constructor(path: string) {
		this.database = new DatabaseSync(privateDatabasePath(path));
		try {
			// A write reservation before reading sequences or revisions prevents deferred-transaction races.
			this.database.exec("PRAGMA busy_timeout = 10000; PRAGMA foreign_keys = ON;");
			this.write(() => this.initialize());
			this.dataVersion = this.database.prepare("PRAGMA data_version");
		} catch (cause) {
			this.database.close();
			const reason = cause instanceof Error ? cause.message : String(cause);
			throw new InboxStoreError("schema", `Cannot open inbox database: ${reason}; it was not reset`, { cause });
		}
	}

	/** Created only on explicit remote sharing. Local item numbers and revisions are not unique across databases. */
	storeIdentity(): string {
		return this.write(() => {
			this.database.exec(`
				CREATE TABLE IF NOT EXISTS inbox_identity (
					singleton INTEGER PRIMARY KEY CHECK(singleton = 1), id TEXT NOT NULL
				) STRICT;
				INSERT INTO inbox_identity VALUES (1, lower(hex(randomblob(32)))) ON CONFLICT DO NOTHING;
			`);
			const id = this.database.prepare("SELECT id FROM inbox_identity WHERE singleton = 1").get()?.id;
			if (typeof id !== "string" || !/^[0-9a-f]{64}$/.test(id)) throw new Error("Invalid inbox database identity");
			return id;
		});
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
		this.database.prepare(`SELECT ${ANSWER_COLUMNS}, activity FROM answers LIMIT 0`).all();
		this.database.prepare("SELECT project, next_number, next_action_number, next_answer_number FROM projects LIMIT 0").all();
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
		if (!has("projects", "next_answer_number")) {
			this.database.exec("ALTER TABLE projects ADD COLUMN next_answer_number INTEGER NOT NULL DEFAULT 1 CHECK(next_answer_number > 0)");
		}
		this.database.exec(`
			CREATE TABLE IF NOT EXISTS answers (
				project TEXT NOT NULL REFERENCES projects(project),
				number INTEGER NOT NULL CHECK(number > 0),
				question TEXT NOT NULL,
				answer TEXT,
				context TEXT NOT NULL,
				entry_id TEXT CHECK(entry_id IS NULL OR length(entry_id) > 0),
				status TEXT NOT NULL CHECK(status IN ('asked', 'unread', 'viewed')),
				revision INTEGER NOT NULL CHECK(revision > 0),
				created_at TEXT NOT NULL,
				updated_at TEXT NOT NULL,
				session_id TEXT NOT NULL,
				tool_call_id TEXT NOT NULL,
				PRIMARY KEY(project, number),
				UNIQUE(project, session_id, tool_call_id),
				CHECK((status = 'asked' AND answer IS NULL) OR (status = 'unread' AND answer IS NOT NULL) OR status = 'viewed')
			) STRICT;
		`);
		for (const table of ["decisions", "operator_actions", "answers"]) {
			if (!has(table, "activity")) this.database.exec(`ALTER TABLE ${table} ADD COLUMN activity TEXT NOT NULL DEFAULT '[]' CHECK(json_valid(activity) AND json_type(activity) = 'array')`);
		}
	}

	prepare(sql: string): InboxStatement { return this.database.prepare(sql); }

	read<T>(operation: () => T): T {
		this.database.exec("BEGIN");
		try { return operation(); }
		finally { this.database.exec("COMMIT"); }
	}

	write<T>(operation: () => T): T {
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

	generation(): string {
		// data_version moves with other connections' commits and not with this one's, so the two are combined.
		return `${this.dataVersion.get()!.data_version}.${this.commits}`;
	}

	close(): void { this.database.close(); }
}

export class RelationalInboxStore implements InboxStore {
	private readonly database: InboxDatabase;
	private closed = false;

	constructor(database: InboxDatabase) { this.database = database; }

	private ensureOpen(): void {
		if (this.closed) throw new InboxStoreError("closed", "Inbox store is closed");
	}

	storeIdentity(): string {
		this.ensureOpen();
		return this.database.storeIdentity();
	}

	list(project: string): InboxItem[] {
		this.ensureOpen();
		validateProject(project);
		// Read every kind from one state, without advancing the generation.
		return this.database.read(() => {
			const questions = this.database.prepare(`SELECT ${QUESTION_COLUMNS}, activity FROM decisions WHERE project = ? ORDER BY number`).all(project).map(questionFromRow);
			const actions = this.database.prepare(`SELECT ${ACTION_COLUMNS}, activity FROM operator_actions WHERE project = ? ORDER BY number`).all(project).map(actionFromRow);
			const answers = this.database.prepare(`SELECT ${ANSWER_COLUMNS}, activity FROM answers WHERE project = ? ORDER BY number`).all(project).map(answerFromRow);
			return interleave(questions, actions, answers);
		});
	}

	get(project: string, id: string): InboxItem {
		this.ensureOpen();
		validateProject(project);
		const { kind, number } = parseItemId(id);
		if (kind === "question") {
			const row = this.database.prepare(`SELECT ${QUESTION_COLUMNS}, activity FROM decisions WHERE project = ? AND number = ?`).get(project, number);
			return row ? questionFromRow(row) : notFound(id);
		}
		if (kind === "answer") {
			const row = this.database.prepare(`SELECT ${ANSWER_COLUMNS}, activity FROM answers WHERE project = ? AND number = ?`).get(project, number);
			return row ? answerFromRow(row) : notFound(id);
		}
		const row = this.database.prepare(`SELECT ${ACTION_COLUMNS}, activity FROM operator_actions WHERE project = ? AND number = ?`).get(project, number);
		return row ? actionFromRow(row) : notFound(id);
	}

	/** Takes the project's next number of one sequence inside the caller's transaction. */
	private allocate(project: string, sequence: "next_number" | "next_action_number" | "next_answer_number"): number {
		this.database.prepare("INSERT INTO projects(project, next_number) VALUES (?, 1) ON CONFLICT DO NOTHING").run(project);
		const number = this.database.prepare(`SELECT ${sequence} AS next FROM projects WHERE project = ?`).get(project)!.next as number;
		if (!Number.isSafeInteger(number) || number < 1 || number >= Number.MAX_SAFE_INTEGER) {
			throw new InboxStoreError("schema", "Project sequence is invalid or exhausted");
		}
		this.database.prepare(`UPDATE projects SET ${sequence} = ? WHERE project = ?`).run(number + 1, project);
		return number;
	}

	ask(project: string, input: AskInput): Question {
		return this.askOnce(project, input, null);
	}

	askIfUnchanged(project: string, input: AskInput, guard: QuestionRevision): Question {
		this.ensureOpen();
		return this.askOnce(project, input, questionRevision(guard));
	}

	private askOnce(project: string, input: AskInput, guard: QuestionRevision | null): Question {
		this.ensureOpen();
		validateAsk(project, input);
		return this.database.write(() => {
			const existing = this.database.prepare(`SELECT ${QUESTION_COLUMNS}, activity FROM decisions WHERE project = ? AND session_id = ? AND tool_call_id = ?`)
				.get(project, input.sessionId, input.toolCallId);
			if (existing) return questionFromRow(existing);
			if (guard !== null) checkRevision(this.get(project, guard.id), guard.revision);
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
		return this.database.write(() => {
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

	pose(project: string, input: PoseInput): Answer {
		this.ensureOpen();
		validatePose(project, input);
		return this.database.write(() => {
			const existing = this.answerByOrigin(project, input);
			if (existing) return existing;
			const number = this.allocate(project, "next_answer_number");
			const answer = newAnswer(project, number, input.question, null, input.context, null, input, new Date().toISOString());
			this.insertAnswer(answer);
			return answer;
		});
	}

	respond(project: string, input: RespondInput): Answer {
		this.ensureOpen();
		validateRespond(project, input);
		return this.database.write(() => {
			if (input.id !== null) {
				const item = this.get(project, input.id);
				const updated = answered(item, input, new Date().toISOString());
				if (updated === null) return item as Answer;
				this.database.prepare("UPDATE answers SET status = ?, answer = ?, entry_id = ?, revision = ?, updated_at = ? WHERE project = ? AND number = ? AND revision = ?")
					.run(updated.status, updated.answer, updated.entryId, lifecycleRevision(updated), updated.updatedAt, project, updated.number, lifecycleRevision(item));
				return updated;
			}
			const existing = this.answerByOrigin(project, input);
			if (existing) return existing;
			const number = this.allocate(project, "next_answer_number");
			const answer = newAnswer(project, number, input.question, input.answer, input.context, input.entryId, input, new Date().toISOString());
			this.insertAnswer(answer);
			return answer;
		});
	}

	private answerByOrigin(project: string, origin: { sessionId: string; toolCallId: string }): Answer | null {
		const row = this.database.prepare(`SELECT ${ANSWER_COLUMNS}, activity FROM answers WHERE project = ? AND session_id = ? AND tool_call_id = ?`).get(project, origin.sessionId, origin.toolCallId);
		return row ? answerFromRow(row) : null;
	}

	private insertAnswer(answer: Answer): void {
		this.database.prepare(`INSERT INTO answers (${ANSWER_COLUMNS}) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`).run(
			answer.project, answer.number, answer.question, answer.answer, answer.context, answer.entryId, answer.status, answer.revision,
			answer.createdAt, answer.updatedAt, answer.sessionId, answer.toolCallId,
		);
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
		return this.database.write(() => {
			const item = this.get(project, id);
			checkRevision(item, revision);
			const updated = apply(item);
			if (updated.kind === "answer") {
				this.database.prepare("UPDATE answers SET status = ?, revision = ?, updated_at = ?, activity = ? WHERE project = ? AND number = ? AND revision = ?")
					.run(updated.status, lifecycleRevision(updated), updated.updatedAt, JSON.stringify(updated.activity), project, item.number, lifecycleRevision(item));
				return this.get(project, id);
			}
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
		return this.database.write(() => {
			const closed = markerClosure(this.get(project, id), new Date().toISOString());
			this.database.prepare("UPDATE operator_actions SET status = ?, note = ?, revision = ?, marker_revision = ?, updated_at = ? WHERE project = ? AND number = ? AND revision = ?")
				.run(closed.status, closed.note, MARKER_REVISION, MARKER_REVISION, closed.updatedAt, project, closed.number, FIRST_REVISION);
			return closed;
		});
	}

	generation(): string {
		this.ensureOpen();
		return this.database.generation();
	}

	close(): void {
		if (this.closed) return;
		this.database.close();
		this.closed = true;
	}
}

export class SqliteInboxStore extends RelationalInboxStore {
	constructor(path: string) { super(new SqliteDatabase(path)); }
}
