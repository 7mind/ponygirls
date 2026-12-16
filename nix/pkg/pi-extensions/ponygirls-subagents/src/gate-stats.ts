import { percentile, WINDOWS } from "../../ponygirls-model-stats-state.ts";
import type { JournalArchive, JournalRecord } from "./store.ts";

export const DEFAULT_GATE_COUNT = 50;
const LAST_BUCKET = 4;

export interface Amount {
  tokens: number;
  cost: number;
  missingTokens: boolean;
  missingCost: boolean;
}

function empty(): Amount {
  return { tokens: 0, cost: 0, missingTokens: false, missingCost: false };
}

function add(target: Amount, value: Amount): void {
  target.tokens += value.tokens;
  target.cost += value.cost;
  target.missingTokens ||= value.missingTokens;
  target.missingCost ||= value.missingCost;
}

function sum(values: readonly Amount[]): Amount {
  const total = empty();
  for (const value of values) add(total, value);
  return total;
}

function valid(value: unknown): value is number {
  return typeof value === "number" && Number.isFinite(value) && value >= 0;
}

// Journal input already includes cache reads/writes; output includes reasoning.
function reported(body: JournalRecord["body"]): Amount {
  const { input, output, cost, unknown } = body;
  const tokens = (valid(input) ? input : 0) + (valid(output) ? output : 0);
  const missingTokens = unknown === true || !valid(input) || !valid(output);
  // Parent-accounted backends also settle a zero-token worker with no price.
  return { tokens, cost: valid(cost) ? cost : 0, missingTokens, missingCost: missingTokens || (!valid(cost) && tokens > 0) };
}

interface GateWork {
  initial: Amount;
  repairs: Amount;
  first: Amount;
  repeats: Amount;
}

interface FinishedGate extends GateWork {
  finished: number;
  elapsed: number | null;
  outcome: string;
  rounds: number;
}

interface Task extends GateWork {
  started: number | null;
  terminal: { finished: number; outcome: string } | null;
  rounds: number;
}

interface Run {
  task: Task;
  agentId: string;
  reviewers: Set<string>;
  round: number;
  reviewed: boolean;
  generations: Map<string, Amount>;
  pending: Map<string, Amount>;
}

function timestamp(record: JournalRecord): number {
  const time = Date.parse(record.at);
  if (!Number.isFinite(time)) throw new Error("Invalid gate timestamp");
  return time;
}

/** A linked retry reuses the candidate, but has a new run id and restarts round numbering. */
export class GateJournal {
  private readonly runs = new Map<string, Run>();
  private readonly tasks: Task[] = [];
  private readonly legacyReviewers = new Map<string, Set<string>>();

  accept(record: JournalRecord): void {
    const { kind, body } = record;
    const { taskRunId, agentId, generation } = body;
    if (typeof taskRunId !== "string" || typeof agentId !== "string") return;
    if (kind === "agent.spawned" && body.managedGate === true) {
      const ids = this.legacyReviewers.get(taskRunId) ?? new Set<string>();
      ids.add(agentId);
      this.legacyReviewers.set(taskRunId, ids);
    }
    if (kind === "gate.registered") {
      const spec = body.spec;
      if (typeof spec !== "object" || spec === null) throw new Error("Invalid gate registration");
      if ("mode" in spec && spec.mode === "review") return;
      const prior = typeof body.linkedFrom === "string" ? this.runs.get(body.linkedFrom) : undefined;
      const task = prior ? prior.task : { started: null, terminal: null, rounds: 0, initial: empty(), repairs: empty(), first: empty(), repeats: empty() };
      if (!prior) this.tasks.push(task);
      task.terminal = null;
      const reviewers = this.legacyReviewers.get(taskRunId) ?? new Set<string>();
      if (typeof body.reviewerId === "string") reviewers.add(body.reviewerId);
      if (Array.isArray(body.reviewerIds)) for (const id of body.reviewerIds) if (typeof id === "string") reviewers.add(id);
      this.runs.set(taskRunId, { task, agentId, reviewers, round: 0, reviewed: false, generations: new Map(), pending: new Map() });
      return;
    }
    const run = this.runs.get(taskRunId);
    if (!run) return;
    const { task } = run;
    const key = `${agentId}:${generation}`;
    if (kind === "task.terminal" && agentId === run.agentId) {
      if (typeof body.outcome !== "string") throw new Error("Invalid gate outcome");
      task.terminal = { finished: timestamp(record), outcome: body.outcome };
    } else if (kind === "generation.started" && agentId === run.agentId) {
      const work = body.repair === true ? task.repairs : task.initial;
      run.generations.set(key, work);
      run.pending.set(key, work);
    } else if (kind === "gate.round_admitted") {
      task.started ??= timestamp(record);
      if (!valid(body.round) || !Number.isInteger(body.round)) throw new Error("Invalid gate round");
      if (body.round > run.round) {
        run.round = body.round;
        run.reviewed = false;
      }
    } else if (kind === "gate.review_session" || kind === "gate.decision" || kind === "gate.review_failed") {
      const work = this.panel(run);
      const reviewer = body.reviewerId ?? run.reviewers.values().next().value;
      if (typeof reviewer === "string") {
        run.reviewers.add(reviewer);
        const member = `${reviewer}:round-${run.round}`;
        if (!run.generations.has(member)) run.pending.set(member, work);
      }
    } else if (kind === "usage.reported") {
      if (agentId === run.agentId) {
        add(run.generations.get(key) ?? task.initial, reported(body));
        if (!body.external && !body.late) run.pending.delete(key);
      } else if (run.reviewers.has(agentId)) {
        // A late receipt belongs to its original generation even after the next panel starts.
        const previous = body.late ? run.generations.get(key) : undefined;
        const work = previous ?? this.panel(run);
        if (!previous) {
          const member = `${agentId}:round-${run.round}`;
          run.generations.set(key, work);
          run.generations.set(member, work);
          run.pending.delete(member);
        }
        add(work, reported(body));
      }
    }
  }

  private panel(run: Run): Amount {
    // Admission precedes checks. No review took place if the gate ended before the panel started.
    if (!run.reviewed) {
      run.task.rounds++;
      run.reviewed = true;
    }
    return run.task.rounds === 1 ? run.task.first : run.task.repeats;
  }

  finish(): FinishedGate[] {
    for (const run of this.runs.values()) {
      for (const work of run.pending.values()) work.missingCost = work.missingTokens = true;
    }
    return this.tasks.flatMap(({ terminal, started, ...task }) => {
      if (!terminal) return [];
      const elapsed = started !== null && terminal.finished >= started ? terminal.finished - started : null;
      return [{ ...task, ...terminal, elapsed }];
    });
  }
}

export interface GateHistory {
  tasks: readonly FinishedGate[];
  unreadable: number;
}

type Progress = (done: number, count: number) => void;

export interface GateHistoryReader {
  read(signal: AbortSignal, progress?: Progress): Promise<GateHistory>;
}

/** Cache only compact completed-task data. Never retain prompts, results or review text. */
export class ProfileGates implements GateHistoryReader {
  private readonly archive: JournalArchive;
  private readonly cache = new Map<string, { revision: string; tasks: FinishedGate[] }>();

  constructor(archive: JournalArchive) {
    this.archive = archive;
  }

  async read(signal: AbortSignal, progress?: Progress): Promise<GateHistory> {
    const tasks: FinishedGate[] = [];
    let unreadable = 0;
    const roots = new Set(await this.archive.roots());
    for (const key of this.cache.keys()) if (!roots.has(key)) this.cache.delete(key);
    let done = 0;
    for (const root of roots) {
      signal.throwIfAborted();
      if (progress) progress(done++, roots.size);
      try {
        const snapshot = await this.archive.snapshot(root);
        let cached = this.cache.get(root);
        if (!cached || cached.revision !== snapshot.revision) {
          const journal = new GateJournal();
          await snapshot.scan(record => journal.accept(record), signal);
          cached = { revision: snapshot.revision, tasks: journal.finish() };
          this.cache.set(root, cached);
        }
        for (const task of cached.tasks) tasks.push(task);
      } catch {
        signal.throwIfAborted();
        this.cache.delete(root);
        unreadable++;
      }
    }
    return { tasks: tasks.sort((a, b) => b.finished - a.finished), unreadable };
  }
}

export interface GateSummary {
  count: number;
  outcomes: Map<string, number>;
  distribution: { rounds: number; tasks: number; passed: number }[];
  firstPassed: number;
  repeated: number;
  repeatPassed: number;
  initial: Amount;
  repairs: Amount;
  reviewers: Amount;
  repeats: Amount;
  total: Amount;
  missingPrices: number;
  missingUsage: number;
  timing: { p50: number; p90: number; count: number } | null;
}

function summarize(tasks: readonly FinishedGate[]): GateSummary {
  const groups = new Map<number, GateSummary["distribution"][number]>();
  const outcomes = new Map<string, number>();
  const elapsed: number[] = [];
  let firstPassed = 0, repeated = 0, repeatPassed = 0, missingPrices = 0, missingUsage = 0;
  for (const task of tasks) {
    outcomes.set(task.outcome, (outcomes.get(task.outcome) ?? 0) + 1);
    const rounds = Math.min(task.rounds, LAST_BUCKET);
    const group = groups.get(rounds) ?? { rounds, tasks: 0, passed: 0 };
    group.tasks++;
    if (task.rounds > 1) repeated++;
    if (task.outcome === "passed") {
      group.passed++;
      if (task.rounds === 1) firstPassed++;
      if (task.rounds > 1) repeatPassed++;
    }
    groups.set(rounds, group);
    const work = [task.initial, task.repairs, task.first, task.repeats];
    if (work.some(item => item.missingCost)) missingPrices++;
    if (work.some(item => item.missingTokens)) missingUsage++;
    if (task.elapsed !== null) elapsed.push(task.elapsed);
  }
  elapsed.sort((a, b) => a - b);
  const initial = sum(tasks.map(task => task.initial));
  const repairs = sum(tasks.map(task => task.repairs));
  const repeats = sum(tasks.map(task => task.repeats));
  const reviewers = sum([sum(tasks.map(task => task.first)), repeats]);
  return {
    count: tasks.length, outcomes, firstPassed, repeated, repeatPassed, missingPrices, missingUsage,
    distribution: [...groups.values()].sort((a, b) => a.rounds - b.rounds),
    initial, repairs, reviewers, repeats, total: sum([initial, repairs, reviewers]),
    timing: elapsed.length ? { count: elapsed.length, p50: percentile(elapsed, 50), p90: percentile(elapsed, 90) } : null,
  };
}

export function roundLabel(rounds: number): string {
  return rounds === LAST_BUCKET ? `${rounds}+` : String(rounds);
}

export function gatePeriods(history: GateHistory, count: number, now: number): GateSummary[] {
  return [summarize(history.tasks.slice(0, count)), ...WINDOWS.map(({ ms }) =>
    summarize(history.tasks.filter(task => task.finished >= now - ms && task.finished <= now)))];
}
