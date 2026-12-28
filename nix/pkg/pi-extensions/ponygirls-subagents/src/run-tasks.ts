import type { TaskEvidence } from "./background.ts";
import type { JournalRecord } from "./store.ts";
import { BG_TASK } from "./tools.ts";
import type { TaskRunId } from "./types.ts";

export const MAX_RECORDED_TASKS = 64;

interface TaskFact {
  id: string;
  label: string;
  state: TaskEvidence["state"];
  exitCode: number | null;
  signal: string | null;
  durationMs: number | null;
}

export interface RunTasks {
  tasks: TaskFact[];
  tasksOmitted: number;
  tasksFailed: number | null;
  tasksIncomplete?: true;
}

interface Accumulator {
  tasks: TaskFact[];
  omitted: number;
  failed: number;
  incomplete: boolean;
  pending: Set<string>;
}

/** A gate repair retires the broker's generation, not this run's evidence. */
export class RunTaskSummaries {
  private readonly runs = new Map<TaskRunId, Accumulator>();
  private readonly operations = new Map<string, { run: Accumulator; task: TaskFact }>();

  record({ kind, body }: JournalRecord): void {
    const { taskRunId, operationId, backgroundId, label } = body;
    if (typeof operationId !== "string" || typeof backgroundId !== "string") return;
    if (kind === "tool.intent" && body.tool === BG_TASK && typeof taskRunId === "string") {
      let run = this.runs.get(taskRunId);
      if (!run) {
        run = { tasks: [], omitted: 0, failed: 0, incomplete: false, pending: new Set() };
        this.runs.set(taskRunId, run);
      }
      if (run.pending.size >= MAX_RECORDED_TASKS || typeof label !== "string") {
        run.omitted++;
        run.incomplete = true;
        return;
      }
      const task: TaskFact = { id: backgroundId, label, state: "uncertain", exitCode: null, signal: null, durationMs: null };
      if (run.tasks.length < MAX_RECORDED_TASKS) run.tasks.push(task);
      else run.omitted++;
      run.pending.add(operationId);
      this.operations.set(operationId, { run, task });
    } else if (kind === "tool.outcome") {
      const pending = this.operations.get(operationId);
      if (!pending || pending.task.id !== backgroundId) return;
      const { run, task } = pending;
      this.operations.delete(operationId);
      run.pending.delete(operationId);
      const { state, exitCode, signal, durationMs } = body;
      if (state === "completed" || state === "failed" || state === "timed_out" || state === "terminated" || state === "uncertain") {
        task.state = state;
        task.exitCode = typeof exitCode === "number" ? exitCode : null;
        task.signal = typeof signal === "string" ? signal : null;
        task.durationMs = typeof durationMs === "number" ? durationMs : null;
      } else if (body.status === "error") {
        // Job setup failed before a runner could measure duration.
        task.state = "failed";
      } else run.incomplete = true;
      if (task.state !== "completed") run.failed++;
    }
  }

  take(taskRunId: TaskRunId): RunTasks | undefined {
    const run = this.runs.get(taskRunId);
    if (!run) return undefined;
    this.runs.delete(taskRunId);
    for (const id of run.pending) this.operations.delete(id);
    const incomplete = run.incomplete || run.pending.size > 0;
    return { tasks: run.tasks, tasksOmitted: run.omitted, tasksFailed: incomplete ? null : run.failed, ...(incomplete ? { tasksIncomplete: true } : {}) };
  }
}
