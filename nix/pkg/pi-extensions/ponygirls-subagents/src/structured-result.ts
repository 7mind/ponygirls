import { err } from "./errors.ts";
import type { TaskRunId } from "./types.ts";

export const MAX_STATEMENT_BYTES = 8000;
export const MAX_OPEN_ITEMS = 16;
export const MAX_OPEN_TEXT = 500;
export const MAX_NOTES = 2000;
export const OPEN_KINDS = ["question", "blocker", "deviation", "unverified"] as const;

interface OpenItem {
  kind: typeof OPEN_KINDS[number];
  text: string;
}

export interface WorkerStatement {
  ready: boolean;
  open: OpenItem[];
  notes?: string;
}

export interface RunStatement {
  taskRunId: TaskRunId;
  generation: number;
  statement: WorkerStatement;
}

function fields(raw: unknown, path: string, keys: string[]): Record<string, unknown> {
  if (typeof raw !== "object" || raw === null || Array.isArray(raw)) throw err("INVALID", `${path} must be an object`);
  for (const key of Object.keys(raw)) {
    if (!keys.includes(key)) throw err("INVALID", `unknown field ${path}.${key}`);
  }
  return raw as Record<string, unknown>;
}

function text(value: unknown, path: string, max: number): string {
  if (typeof value !== "string") throw err("INVALID", `${path} must be a string`);
  if (Array.from(value).length > max) throw err("INVALID", `${path} exceeds ${max} characters`);
  return value;
}

export function parseStatement(raw: unknown): WorkerStatement {
  const value = fields(raw, "result", ["ready", "open", "notes"]);
  if (typeof value.ready !== "boolean") throw err("INVALID", "ready must be a boolean");
  if (!Array.isArray(value.open)) throw err("INVALID", "open must be an array");
  if (value.open.length > MAX_OPEN_ITEMS) throw err("INVALID", `open exceeds ${MAX_OPEN_ITEMS} items`);
  const open = Array.from(value.open, (rawItem: unknown, i): OpenItem => {
    const path = `open[${i}]`;
    const item = fields(rawItem, path, ["kind", "text"]);
    const kind = OPEN_KINDS.find(k => k === item.kind);
    if (kind === undefined) throw err("INVALID", `${path}.kind must be one of ${OPEN_KINDS.join(", ")}`);
    return { kind, text: text(item.text, `${path}.text`, MAX_OPEN_TEXT) };
  });
  const statement: WorkerStatement = { ready: value.ready, open };
  if (Object.hasOwn(value, "notes")) statement.notes = text(value.notes, "notes", MAX_NOTES);
  const bytes = Buffer.byteLength(JSON.stringify(statement), "utf8");
  if (bytes > MAX_STATEMENT_BYTES) throw err("INVALID", `result is ${bytes} UTF-8 bytes; limit ${MAX_STATEMENT_BYTES}`);
  return statement;
}

type StatementSummary = { ready: boolean; openCount: number; omittedForSize?: true };
export type StatementView =
  | ({ taskRunId: TaskRunId; generation: number } & WorkerStatement)
  | ({ taskRunId?: TaskRunId; generation?: number } & (StatementSummary | { state: "pending" | "missing" }));

export function statementView(taskRunId: TaskRunId, submission: RunStatement | undefined, terminal: boolean, view: "list" | "full" | "page"): StatementView {
  const identity = view === "list" ? {} : { taskRunId };
  if (!submission) return { ...identity, state: terminal ? "missing" : "pending" };
  const { generation, statement } = submission;
  if (view === "full") return { taskRunId, generation, ...structuredClone(statement) };
  const summary = { ready: statement.ready, openCount: statement.open.length };
  return view === "list" ? summary : { taskRunId, generation, ...summary };
}

export function omittedStatement({ taskRunId, generation, ready, open }: WorkerStatement & { taskRunId: TaskRunId; generation: number }): StatementView {
  return { taskRunId, generation, ready, openCount: open.length, omittedForSize: true };
}
