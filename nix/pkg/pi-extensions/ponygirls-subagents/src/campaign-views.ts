import { sanitizeDisplay } from "./display.ts";
import { err } from "./errors.ts";
import type { GateController, NormalizedGateSpec } from "./gate.ts";
import type { TaskFacts } from "./observations.ts";
import type { AgentReferences } from "./references.ts";
import type { CapacitySnapshot } from "./scheduler.ts";
import type { JournalKind, JournalRecord, RunStore } from "./store.ts";
import type { StatementView, WorkerStatement } from "./structured-result.ts";
import { TOOL_RESULT_MAX } from "./tools.ts";
import type { AgentId, AgentRecord, MailboxMessage, ResolvedModel } from "./types.ts";

// Model references are decimal SQLite row IDs. Reserve space before issuing one.
const REFERENCE_WIDTH = 19;
const TOKEN_MAX = 64;
const PANEL_MAX = 32;

function token(value: string): string {
  let escaped = "";
  for (const char of sanitizeDisplay(value, TOKEN_MAX).toWellFormed()) {
    const part = encodeURIComponent(char);
    if (escaped.length + part.length > TOKEN_MAX) return `${escaped}…`;
    escaped += part;
  }
  return escaped || "-";
}

function slug(record: AgentRecord): string {
  const leaf = record.path.slice(record.path.lastIndexOf("/") + 1);
  return token(leaf.replace(/^(__gate(?:-\d+)?)-[\da-f-]{36}$/, "$1"));
}

function factsFields(facts: TaskFacts | { pending: true }): string[] {
  if ("pending" in facts) return ["facts=pending"];
  const fields: string[] = [];
  const w = facts.workspace;
  if (w && "unavailable" in w) fields.push(`unavailable=${token(w.unavailable)}`);
  else if (w) {
    fields.push(`head=${token(w.head.slice(0, 12))}`, w.dirty === 0 ? "clean" : `dirty=${w.dirty}`, `changed=${w.changed}`);
    if (w.outsideScope !== undefined) fields.push(`outside=${w.outsideScope.length + w.outsideOmitted!}`);
  }
  if (facts.overlapped) fields.push("overlap");
  fields.push(`tasks=${facts.tasks.length + facts.tasksOmitted}`, `failed=${facts.tasksFailed ?? "?"}`);
  if (facts.tasksIncomplete) fields.push("incomplete");
  return fields;
}

function statementFields(statement: StatementView | WorkerStatement): string[] {
  if ("state" in statement) return [`agentStatement=${statement.state}`];
  return [`agentReady=${statement.ready}`, `agentOpen=${"open" in statement ? statement.open.length : statement.openCount}`];
}

type Gate = ReturnType<GateController["inspect"]>;

function gateMode(spec: Partial<NormalizedGateSpec>): NormalizedGateSpec["mode"] {
  return spec.mode ?? "gate";
}

export interface UnitRow {
  record: AgentRecord;
  quarantined: boolean;
  gate: Gate;
  lastResult: { taskRunId: string; facts?: TaskFacts | { pending: true } } | null;
  statement: StatementView | undefined;
  asksGovernor: boolean;
}

function unitFields({ record, quarantined, gate, lastResult, statement, asksGovernor }: UnitRow): string {
  const state = record.observed === "starting" || record.observed === "awaiting_parent" ? "running" : record.observed;
  const fields = [slug(record), `state=${state}`];
  if (record.desiredLifecycle === "closed") fields.push("closed");
  if (quarantined) fields.push("quarantined");
  if (record.taskOutcome !== null) fields.push(`outcome=${token(record.taskOutcome)}`);
  if (gate && gate.agentId === record.id) {
    fields.push(`mode=${gateMode(gate.spec)}`);
    if (gate.roundsAdmitted && gate.terminal !== "gate_bypassed") {
      fields.push(`round=${gate.roundsAdmitted}`);
      const feedback = gate.feedback.filter(f => f.round === gate.roundsAdmitted).sort((a, b) => a.reviewerIndex - b.reviewerIndex);
      if (feedback.length) fields.push(`verdicts=${feedback.slice(0, PANEL_MAX).map(f => `${f.reviewerIndex + 1}:${f.verdict?.decision ?? "error"}`).join(",")}`);
      if (feedback.length > PANEL_MAX) fields.push(`moreVerdicts=${feedback.length - PANEL_MAX}`);
    }
  }
  if (lastResult?.facts) {
    if (lastResult.taskRunId !== record.currentTaskRunId) fields.push("previousRunFacts");
    fields.push(...factsFields(lastResult.facts));
  }
  if (statement) fields.push(...statementFields(statement));
  if (asksGovernor) fields.push("asksGovernor");
  return fields.join(" ");
}

export function renderUnits(rows: readonly UnitRow[], capacity: CapacitySnapshot, failed: boolean, refs: AgentReferences): string {
  const { runnable, resident, open, queued, created, reserved, limits } = capacity;
  const footer = `capacity runnable=${runnable}/${limits.maxRunnable} resident=${resident}/${limits.maxResidentWorkers} open=${open}/${limits.maxOpenAgents} queued=${queued} created=${created} reserved=${reserved}${failed ? " storageFailed" : ""}`;
  let room = TOOL_RESULT_MAX - `${footer} omitted=${rows.length}`.length;
  const lines: string[] = [];
  for (const row of rows) {
    const fields = unitFields(row);
    if (REFERENCE_WIDTH + fields.length + 2 > room) break;
    const line = `${refs.short("agent", row.record.id)} ${fields}`;
    lines.push(line);
    room -= line.length + 1;
  }
  const omitted = rows.length - lines.length;
  lines.push(omitted ? `${footer} omitted=${omitted}` : footer);
  return lines.join("\n");
}

const HISTORY_KINDS: ReadonlySet<JournalKind> = new Set([
  "agent.spawned", "mailbox.accepted", "mailbox.answered", "task.terminal", "gate.registered", "gate.round_admitted",
  "gate.evidence", "gate.decision", "gate.review_failed", "task.facts", "task.statement", "agent.closed", "agent.quarantined",
]);

export interface HistorySource {
  store: RunStore;
  refs: AgentReferences;
  visible(id: AgentId): AgentRecord | undefined;
  messages: ReadonlyMap<string, MailboxMessage>;
  gate: Pick<GateController, "inspect">;
}

function eventAgent({ kind, body }: JournalRecord, source: HistorySource): AgentRecord | undefined {
  if (kind !== "mailbox.accepted" && kind !== "mailbox.answered") return source.visible(body.agentId as string);
  const message = source.messages.get((kind === "mailbox.answered" ? body.replyTo : body.messageId) as string);
  if (!message || (!message.requestReply && message.mode !== "task")) return undefined;
  for (const id of [message.from, message.to]) if (id !== "governor" && !source.visible(id)) return undefined;
  const recipient = kind === "mailbox.accepted" && message.mode === "task";
  return source.visible(recipient || message.from === "governor" ? message.to : message.from);
}

function eventFields({ kind, body }: JournalRecord, source: HistorySource): string[] {
  switch (kind) {
    case "agent.spawned": {
      const model = body.model as ResolvedModel | null;
      const fields = [`profile=${body.profile}`];
      if (model) fields.push(`provider=${token(model.provider)}`, `model=${token(model.id)}`);
      fields.push(`isolation=${(body.grants as AgentRecord["grants"]).isolation}`, `scope=${body.scope !== undefined}`);
      if (!body.managedGate) fields.push("task=accepted");
      return fields;
    }
    case "mailbox.accepted": return [...(body.mode === "task" ? ["task=accepted"] : []), ...(body.requestReply ? ["question=asked"] : [])];
    case "mailbox.answered": return ["question=answered"];
    case "task.terminal": {
      const gate = source.gate.inspect(body.taskRunId as string);
      return [`outcome=${token(body.outcome as string)}`, ...(gate ? [`${gateMode(gate.spec)}=ended`] : [])];
    }
    case "gate.registered": return [`mode=${gateMode(body.spec as Partial<NormalizedGateSpec>)}`, `linked=${!!body.linkedFrom}`];
    case "gate.round_admitted": return [`round=${body.round}`, `candidate=${token(body.candidateId as string)}`];
    case "gate.evidence": {
      const checks = body.evidence as { exitCode: number | null }[];
      const passed = checks.filter(c => c.exitCode === 0).length;
      const unknown = checks.filter(c => c.exitCode === null).length;
      return [`round=${body.round}`, `passed=${passed}`, `failed=${checks.length - passed - unknown}`, `unknown=${unknown}`];
    }
    case "gate.decision":
    case "gate.review_failed":
      return [`round=${body.round}`, `candidate=${token(body.candidateId as string)}`, `reviewer=${Number(body.reviewerIndex ?? 0) + 1}`, `verdict=${body.decision ?? "error"}`];
    case "task.facts": return factsFields(body as unknown as TaskFacts);
    case "task.statement": return statementFields(body.statement as WorkerStatement);
    case "agent.closed":
    case "agent.quarantined": return [];
    default: throw err("INVALID", `not a history event: ${kind}`);
  }
}

// Bound synchronous work even across long stretches of usage and tool records.
export const HISTORY_SCAN_MAX = 4096;
// A spawn has the most variable fields: three escaped tokens plus timestamp, ID and fixed metadata.
const HISTORY_LINE_MAX = 512;

export function renderHistory(source: HistorySource, cursor: number, limit: number): string {
  const end = source.store.durableSeq();
  if (cursor > end) throw err("INVALID", `cursor ${cursor} exceeds journal end ${end}`);
  const lines: string[] = [];
  let room = TOOL_RESULT_MAX - `cursor=${end} end=false`.length;
  let left = HISTORY_SCAN_MAX;
  while (cursor < end) {
    // Never prefetch a record we cannot consume, even if every record produces a line.
    const count = Math.min(left, limit - lines.length, Math.floor(room / HISTORY_LINE_MAX));
    if (count === 0) break;
    const { records } = source.store.readSince(cursor, count);
    if (!records.length) throw err("RECOVERY_CORRUPT", "history page missing before durable end");
    left -= records.length;
    for (const record of records) {
      cursor = record.seq;
      if (!HISTORY_KINDS.has(record.kind)) continue;
      const agent = eventAgent(record, source);
      if (!agent) continue;
      const line = [record.at, source.refs.short("agent", agent.id), slug(agent), record.kind, ...eventFields(record, source)].join(" ");
      if (line.length + 1 > HISTORY_LINE_MAX) throw err("PAYLOAD_TOO_LARGE", "history line exceeds reserved space");
      lines.push(line);
      room -= line.length + 1;
    }
  }
  lines.push(`cursor=${cursor} end=${cursor === end}`);
  return lines.join("\n");
}
