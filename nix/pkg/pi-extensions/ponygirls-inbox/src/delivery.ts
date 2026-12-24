import { JournalTail, type JournalSource } from "@ponygirls/pi-settings";
import { currentActivity, isOpen, type DecisionItem, type InboxItem, type ItemStatus } from "./store.ts";
import { currentSessionFirst } from "./order.ts";

export const INDEX_ROW_LIMIT = 5;
/** Of the items it was never told of, what the message names that settles a session from before receipts recorded what an index counted. */
export const SETTLING_LIMIT = 5;
export const NOTICE_LIMIT = 5;

/**
 * Names in session journals. The extension writes the first of each pair; it also reads the second, under which
 * it wrote before it held operator actions, so that receipts of earlier sessions keep counting. Code from before
 * the rename ignores the new names instead of failing on a record it cannot read.
 */
export const TOOL_NAME = "inbox";
export const LEGACY_TOOL_NAME = "decisions";
export const NOTICE_TYPE = "inbox-notice";
export const LEGACY_NOTICE_TYPE = "decisions-answer";
export const INDEX_TYPE = "inbox-index";
export const LEGACY_INDEX_TYPE = "decisions-context";

/** The session entry that records what the first request to carry a notice sent in its place. */
export const OUTCOME_TYPE = "inbox-notice-outcome";
// Earlier extensions reject A ids in the decision receipt format. They ignore these two journal types.
export const ANSWER_NOTICE_TYPE = "inbox-answer-follow-up";
export const ANSWER_OUTCOME_TYPE = "inbox-answer-follow-up-outcome";

export const isNoticeType = (customType: unknown): boolean => customType === NOTICE_TYPE || customType === LEGACY_NOTICE_TYPE || customType === ANSWER_NOTICE_TYPE;
export const isIndexType = (customType: unknown): boolean => customType === INDEX_TYPE || customType === LEGACY_INDEX_TYPE;

export interface ItemVersion {
  id: string;
  revision: number;
  status: ItemStatus;
  /** Older sessions may have read the same number without seeing the discussion. */
  hasActivity?: true;
}

export interface DeliveryReceipt {
  version: 1;
  project: string;
  recipientSessionId: string;
  kind: "snapshot" | "changes" | "full";
  records: ItemVersion[];
  /**
   * Of an index: the items it counted without naming them, which the session knows of from then on. Receipts from
   * before 24 December 2026 have no such member, and what their messages counted stayed unknown.
   */
  counted?: ItemVersion[];
}

/**
 * What a session sends in a notice's place, decided by the first request that carried the notice and the same in
 * every later one. `current`: the update was the item's state then. `superseded`, `unverified`: a short text
 * stands in its place. `read`, `earlier`: the notice is left out, because a tool result had shown the item's
 * current version in full, or a later notice of the item stood in the same request.
 */
export interface NoticeOutcome {
  kind: "current" | "superseded" | "unverified" | "read" | "earlier";
  /** The text sent in the notice's place. Absent where the notice's own text is sent (`current`) or nothing is. */
  content?: string;
}

/** A notice's outcome as the session's journal holds it. */
export interface OutcomeRecord extends NoticeOutcome {
  version: 1;
  project: string;
  recipientSessionId: string;
  id: string;
  revision: number;
  hasActivity?: true;
}

export interface JournalEntry {
  type: string;
  customType?: string;
  details?: unknown;
  /** Of a custom entry. */
  data?: unknown;
  content?: unknown;
  message?: { role: string; toolName?: string; isError?: boolean; details?: unknown; content?: unknown };
}

export interface DeliveryHistory {
  initialized: boolean;
  /** An index has recorded what it counted (its receipt has `counted`): an item the session was not told of since then is new. */
  settled: boolean;
  versions: Map<string, ItemVersion>;
  full: Set<string>;
  /** The outcomes recorded for this session's notices, by the key of the notice's item version. */
  outcomes: Map<string, NoticeOutcome>;
}

export interface IndexMessage {
  content: string;
  kind: "snapshot" | "changes";
  /** The items the message names. */
  records: ItemVersion[];
  /** The items it only counts and thereby makes known to the session. */
  counted: ItemVersion[];
}

const emptyHistory = (): DeliveryHistory => ({ initialized: false, settled: false, versions: new Map(), full: new Set(), outcomes: new Map() });

function object(value: unknown): Record<string, unknown> | null {
  return typeof value === "object" && value !== null ? value as Record<string, unknown> : null;
}

const QUESTION_STATUSES: readonly unknown[] = ["pending", "blocked", "answered", "dismissed"];
const ACTION_STATUSES: readonly unknown[] = ["pending", "blocked", "done", "dismissed"];
const ANSWER_STATUSES: readonly unknown[] = ["asked", "unread", "viewed"];
const ANSWER_ID = /^A[1-9]\d*$/;

export function itemVersion(value: unknown): ItemVersion | null {
  const row = object(value);
  if (row === null || typeof row.id !== "string" || typeof row.revision !== "number" || !Number.isSafeInteger(row.revision) || row.revision < 1) return null;
  const statuses = /^Q[1-9]\d*$/.test(row.id) ? QUESTION_STATUSES : /^OA[1-9]\d*$/.test(row.id) ? ACTION_STATUSES
    : ANSWER_ID.test(row.id) ? ANSWER_STATUSES : null;
  if (statuses === null || !statuses.includes(row.status) || (row.hasActivity !== undefined && row.hasActivity !== true)) return null;
  return { id: row.id, revision: row.revision, status: row.status as ItemStatus, ...activityFlag(row.hasActivity === true) };
}

function activityFlag(included: boolean): Pick<ItemVersion, "hasActivity"> {
  return included ? { hasActivity: true } : {};
}

function versionOf(item: DecisionItem): ItemVersion {
  return { id: item.id, revision: item.revision, status: item.status, ...activityFlag(item.activity.length > 0) };
}

/** An answer's read state or the arrival of its original reply must neither consume nor repeat a follow-up. */
export function deliveryVersionOf(item: InboxItem): ItemVersion | null {
  if (item.kind !== "answer") return versionOf(item);
  const latest = item.activity.at(-1);
  return latest === undefined ? null : { id: item.id, revision: latest.revision, status: item.status, hasActivity: true };
}

export function versionKey(record: Pick<ItemVersion, "id" | "revision" | "hasActivity">): string {
  return `${record.id}:${record.revision}${record.hasActivity ? ":activity" : ""}`;
}

/** The item of a version key. */
function keyItem(key: string): string {
  return key.slice(0, key.indexOf(":"));
}

export function receipt(project: string, sessionId: string, kind: DeliveryReceipt["kind"], records: ItemVersion[]): DeliveryReceipt {
  return { version: 1, project, recipientSessionId: sessionId, kind, records: records.map(({ id, revision, status, hasActivity }) => ({ id, revision, status, ...activityFlag(hasActivity === true) })) };
}

/** The receipt of an index message. */
export function indexReceipt(project: string, sessionId: string, update: IndexMessage): DeliveryReceipt {
  return { ...receipt(project, sessionId, update.kind, update.records), counted: update.counted };
}

/** The item version a notice is about, as its details name it; null when they name none. */
export function noticeVersion(details: unknown): Pick<ItemVersion, "id" | "revision" | "hasActivity"> | null {
  const row = object(details);
  if (row === null || typeof row.id !== "string" || typeof row.revision !== "number" ||
      !Number.isSafeInteger(row.revision) || row.revision < 1 || (row.hasActivity !== undefined && row.hasActivity !== true)) return null;
  if (!/^(Q|OA)[1-9]\d*$/.test(row.id) && !(ANSWER_ID.test(row.id) && row.hasActivity === true && row.revision > 1)) return null;
  return { id: row.id, revision: row.revision, ...activityFlag(row.hasActivity === true) };
}

const OUTCOME_KINDS: readonly unknown[] = ["current", "superseded", "unverified", "read", "earlier"];

/** The record of an outcome, for the session's journal. */
export function outcomeRecord(project: string, sessionId: string, version: Pick<ItemVersion, "id" | "revision" | "hasActivity">, outcome: NoticeOutcome): OutcomeRecord {
  return { version: 1, project, recipientSessionId: sessionId, id: version.id, revision: version.revision, ...activityFlag(version.hasActivity === true),
    kind: outcome.kind, ...(outcome.content === undefined ? {} : { content: outcome.content }) };
}

/** A journaled outcome with the key of its notice; null when the data is no outcome this version wrote. */
function recordedOutcome(row: Record<string, unknown>): { key: string; outcome: NoticeOutcome } | null {
  const version = noticeVersion(row);
  if (row.version !== 1 || version === null || !OUTCOME_KINDS.includes(row.kind)) return null;
  const kind = row.kind as NoticeOutcome["kind"];
  const sendsText = kind === "superseded" || kind === "unverified", sendsNothing = kind === "read" || kind === "earlier";
  if (row.content !== undefined && typeof row.content !== "string") return null;
  if ((sendsText && row.content === undefined) || (sendsNothing && row.content !== undefined)) return null;
  return { key: versionKey(version), outcome: { kind, ...(row.content === undefined ? {} : { content: row.content }) } };
}

/** The delivered version a complete item result showed the model, including its latest activity page. */
export function fullToolVersion(message: NonNullable<JournalEntry["message"]>, project: string): ItemVersion | null {
  if (message.role !== "toolResult" || (message.toolName !== TOOL_NAME && message.toolName !== LEGACY_TOOL_NAME) || message.isError === true || !Array.isArray(message.content)) return null;
  const text = message.content.map(part => {
    const row = object(part);
    return row !== null && row.type === "text" && typeof row.text === "string" ? row.text : "";
  }).join("");
  try {
    const row = object(JSON.parse(text));
    if (row === null || !Object.hasOwn(row, "context") || (row.activityOffset !== undefined && row.activityOffset !== 0)) return null;
    const details = object(message.details);
    const delivery = details === null ? null : object(details.delivery);
    // A legacy SQLite result has only the canonical path. A remote-backed
    // result also identifies its database in the hidden delivery receipt.
    const canonical = project.slice(project.indexOf("\0") + 1);
    if (row.project !== canonical || (delivery?.project ?? row.project) !== project) return null;
    const question = typeof row.question === "string" && Object.hasOwn(row, "answer");
    const action = typeof row.request === "string" && Object.hasOwn(row, "note");
    const version = itemVersion(row);
    if (version === null) return null;
    const activity = Array.isArray(row.activity) ? row.activity : [];
    if (ANSWER_ID.test(version.id)) {
      const latest = object(activity.at(-1));
      if (!question || row.kind !== "answer" || latest === null || latest.kind !== "comment" || typeof latest.comment !== "string" ||
          typeof latest.revision !== "number" || !Number.isSafeInteger(latest.revision) || latest.revision < 2 || latest.revision > version.revision) return null;
      return { ...version, revision: latest.revision, hasActivity: true };
    }
    // A question's JSON under an action's id, or the reverse, is not what the store returns.
    return (version.id.startsWith("Q") ? question : action && !question)
      ? { ...version, ...activityFlag(activity.length > 0) } : null;
  } catch { return null; }
}

export function deliveryHistory(entries: readonly JournalEntry[], project: string, sessionId: string): DeliveryHistory {
  const history = emptyHistory();
  fold(history, entries, project, sessionId);
  return history;
}

/**
 * One session's delivery history, kept current from the journal's new entries: the journal is read whole once
 * and never again. `read` returns or throws what `deliveryHistory` over the whole journal would.
 */
export class DeliveryLedger {
  private readonly tail = new JournalTail();
  readonly project: string;
  private readonly sessionId: string;
  private history = emptyHistory();
  private failure: { readonly error: unknown } | null = null;

  constructor(project: string, sessionId: string) {
    this.project = project;
    this.sessionId = sessionId;
  }

  read(journal: JournalSource): DeliveryHistory {
    const { restarted, entries } = this.tail.advance(journal);
    if (restarted) {
      this.history = emptyHistory();
      this.failure = null;
    }
    if (this.failure === null && entries.length > 0) {
      // An invalid receipt stays in the journal, so the fault stays as well.
      try { fold(this.history, entries, this.project, this.sessionId); } catch (error) { this.failure = { error }; }
    }
    if (this.failure !== null) throw this.failure.error;
    return this.history;
  }
}

function fold(history: DeliveryHistory, entries: readonly JournalEntry[], project: string, sessionId: string): void {
  const observe = (record: ItemVersion, full: boolean): void => {
    const previous = history.versions.get(record.id);
    if (previous === undefined || previous.revision < record.revision ||
      (previous.revision === record.revision && record.hasActivity)) history.versions.set(record.id, record);
    if (full) history.full.add(versionKey(record));
  };
  for (const entry of entries) {
    if (entry.type === "custom" && (entry.customType === OUTCOME_TYPE || entry.customType === ANSWER_OUTCOME_TYPE)) {
      const data = object(entry.data);
      // A fork decides its inherited notices itself, as it counts no receipt of the session it came from.
      if (data === null || data.project !== project || data.recipientSessionId !== sessionId) continue;
      const recorded = recordedOutcome(data);
      if (recorded === null) throw new Error("Invalid inbox notice outcome");
      // Decided once: a second record of one notice changes nothing.
      if (!history.outcomes.has(recorded.key)) history.outcomes.set(recorded.key, recorded.outcome);
      continue;
    }
    if (entry.type === "custom_message" && (isIndexType(entry.customType) || isNoticeType(entry.customType))) {
      const data = object(entry.details);
      if (data === null || data.project !== project) continue;
      if (data.version === undefined) {
        // Earlier full notices already communicated these revisions; old title summaries did not carry revision receipts.
        if (isNoticeType(entry.customType) && typeof data.id === "string" && typeof data.revision === "number") {
          history.full.add(versionKey({ id: data.id, revision: data.revision }));
        }
        continue;
      }
      if (data.recipientSessionId !== sessionId) continue;
      const counted = data.counted === undefined ? [] : data.counted;
      if (data.version !== 1 || !Array.isArray(data.records) || !Array.isArray(counted) || (data.counted !== undefined && data.kind === "full") ||
          (data.kind !== "snapshot" && data.kind !== "changes" && data.kind !== "full")) throw new Error("Invalid inbox delivery receipt");
      if (data.kind === "snapshot") history.initialized = true;
      if (data.counted !== undefined) history.settled = true;
      for (const rows of [data.records, counted]) {
        for (const raw of rows) {
          const record = itemVersion(raw);
          if (record === null) throw new Error("Invalid inbox delivery record");
          observe(record, data.kind === "full");
        }
      }
    }
    if (entry.type === "message" && entry.message !== undefined) {
      const data = object(entry.message.details);
      const delivery = data === null ? null : object(data.delivery);
      if (delivery !== null && delivery.recipientSessionId !== sessionId) continue;
      const record = fullToolVersion(entry.message, project);
      if (record !== null) observe(record, true);
    }
  }
}

function pendingFirst(a: DecisionItem, b: DecisionItem): number {
  const aOpen = isOpen(a.status), bOpen = isOpen(b.status);
  if (aOpen !== bOpen) return aOpen ? -1 : 1;
  const time = aOpen ? a.createdAt.localeCompare(b.createdAt) : b.updatedAt.localeCompare(a.updatedAt);
  return time || a.number - b.number;
}

function changeText(item: DecisionItem, previous: ItemVersion | undefined): string {
  const activity = currentActivity(item);
  if (activity?.kind === "comment") return `follow-up added; still ${item.status}`;
  if (activity?.kind === "unblock") return "unblocked; pending";
  if (item.status === "blocked") return "blocked; not approval";
  if (item.kind === "question") {
    if (item.status === "pending" && item.revision > 1) return "reopened; previous answer withdrawn";
    if (item.status === "dismissed") return "dismissed without an answer; not approval";
    if (item.status === "answered") {
      if (previous === undefined) return "answered";
      if (previous.status === "answered") return "answer revised";
      return `${previous.status === "pending" ? "unanswered" : previous.status} → answered`;
    }
    return "unanswered";
  }
  if (item.status === "pending" && item.revision > 1) return "reopened; previous report withdrawn";
  if (item.status === "dismissed") return "dismissed; not performed, not approval";
  if (item.closedOnMarker) return "closed on its completion marker; nobody reported it";
  if (item.status === "done") {
    if (previous === undefined) return "reported done";
    if (previous.status === "done") return "report revised";
    return `${previous.status} → reported done`;
  }
  return "pending";
}

const SNAPSHOT_GROUPS: ReadonlyArray<{ label: string; own: boolean; includes: (item: DecisionItem) => boolean }> = [
  { label: "Unanswered questions in current session", own: true, includes: item => item.kind === "question" && item.status === "pending" },
  { label: "Pending operator actions in current session", own: true, includes: item => item.kind === "action" && item.status === "pending" },
  { label: "Blocked in current session", own: true, includes: item => item.status === "blocked" },
  { label: "Unanswered questions in other sessions", own: false, includes: item => item.kind === "question" && item.status === "pending" },
  { label: "Pending operator actions in other sessions", own: false, includes: item => item.kind === "action" && item.status === "pending" },
  { label: "Blocked in other sessions", own: false, includes: item => item.status === "blocked" },
  { label: "Answered in other sessions", own: false, includes: item => item.status === "answered" },
  { label: "Done in other sessions", own: false, includes: item => item.status === "done" },
  { label: "Dismissed in other sessions", own: false, includes: item => item.status === "dismissed" },
];

export function indexMessage(items: readonly DecisionItem[], sessionId: string, history: DeliveryHistory): IndexMessage | null {
  const changed = items.filter(item => {
    const previous = history.versions.get(item.id);
    return (previous === undefined || previous.revision < item.revision ||
      (previous.revision === item.revision && !previous.hasActivity && item.activity.length > 0)) &&
      (item.sessionId !== sessionId || isOpen(item.status));
  });
  if (changed.length === 0) return null;
  const compareSession = currentSessionFirst(sessionId);
  changed.sort((a, b) => compareSession(a, b) || pendingFirst(a, b));
  // What the session was told of. Notices from before receipts carried a version left what they told of in `full`
  // alone; they went to the session that asked, so of another session's item (a fork inherits them) they say nothing.
  const read = new Set([...history.full].map(keyItem));
  const told = (item: DecisionItem): boolean => history.versions.has(item.id) || (item.sessionId === sessionId && read.has(item.id));
  const records: ItemVersion[] = [];
  const lines: string[] = [];
  if (!history.initialized) {
    for (const group of SNAPSHOT_GROUPS) {
      const all = changed.filter(item => (item.sessionId === sessionId) === group.own && group.includes(item));
      if (all.length === 0) continue;
      const shown = all.slice(0, INDEX_ROW_LIMIT);
      records.push(...shown.map(versionOf));
      lines.push(`${group.label}: ${shown.map(item => item.id).join(", ")}${all.length > shown.length ? ` (+${all.length - shown.length} more)` : ""}`);
    }
  } else {
    // Every change is named, however many, so that a message follows a change and none follows while nothing
    // changes (the owner, inbox Q188 of project /home/pavel/work/flakes). Only the message that settles a session
    // counts: of the items the session was never told of, which are then mostly what its first index left unnamed,
    // it names a few.
    let untold = 0, unnamed = 0;
    for (const item of changed) {
      if (!history.settled && !told(item) && ++untold > SETTLING_LIMIT) { unnamed++; continue; }
      records.push(versionOf(item));
      lines.push(`${item.id}: ${changeText(item, history.versions.get(item.id))} (revision ${item.revision}; origin: ${item.sessionId === sessionId ? "current session" : "other session"})`);
    }
    if (unnamed > 0) lines.push(`+${unnamed} more changes; use ${TOOL_NAME} list/get.`);
  }
  if (records.length === 0) return null;
  // What a session's first index only counts is told by its count, and `list` shows it: left for later messages, a
  // project's closed items made one for every run of a session, five at a time, with nothing changed. The message
  // that settles a session does the same once. A change of an item the session was told of is never counted: a
  // first index that does not name it leaves it for the next message.
  const named = new Set(records.map(record => record.id));
  const counted = changed.filter(item => !named.has(item.id) && !told(item)).map(versionOf);
  return {
    kind: history.initialized ? "changes" : "snapshot",
    records,
    counted,
    content: [history.initialized ? "Inbox changed — index only" : "Inbox — same project, index only", ...lines,
      `Use ${TOOL_NAME} get <id> for current details; list for overflow. An index entry is not a delivered answer or report. An open (pending or blocked) or dismissed item is not approval. Continue only independent work; never poll waiting for a response.`,
    ].join("\n"),
  };
}
