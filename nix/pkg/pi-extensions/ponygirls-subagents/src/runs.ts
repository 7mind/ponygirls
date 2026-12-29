import { err } from "./errors.ts";
import { fingerprintSummary, type CandidateRecord, type GateCheckEvidence, type GateDecisionInput, type GateFinding, type NormalizedGateSpec } from "./gate.ts";
import type { TaskFacts } from "./observations.ts";
import type { JournalRecord, RunStore } from "./store.ts";
import type { AgentProfile, AgentRecord, Isolation } from "./types.ts";

export const RUNS_CHANNEL = "ponygirls-subagents:runs-v1";
const PAGE_RECORDS = 256;
const PAGE_BYTES = 256 * 1024;
const MAX_ITEMS = 32;
const MAX_IDENTIFIER = 128;

export interface RunOrigin {
  requestId: string;
  from: string;
  fromTaskRunId: string | null;
}

interface Assignment {
  profile: AgentProfile;
  isolation: Isolation;
  shared: boolean;
}

type RunDetail =
  | ({ kind: "agent.spawned" | "mailbox.accepted"; origin: RunOrigin } & Assignment)
  | ({ kind: "gate.registered"; origin: RunOrigin | null; linkedFrom: string | null; mode: "gate" | "review"; reviewerIds: string[]; omitted: number } & Assignment)
  | { kind: "gate.candidate"; candidateId: string; generation: number; baseCommit: string | null; fingerprint: string }
  | { kind: "gate.round_admitted"; round: number; candidateId: string }
  | { kind: "gate.evidence"; round: number; checks: { id: string; exitCode: number | null }[]; omitted: number }
  | { kind: "gate.decision" | "gate.review_failed"; reviewId: string; reviewerId: string; round: number; candidateId: string;
      decision: GateDecisionInput["decision"] | null; blockers: string[]; advisories: string[]; omitted: number }
  | { kind: "gate.repair_command"; reviewId: string; commandId: string; blockers: number }
  | { kind: "task.terminal"; outcome: string }
  | { kind: "task.facts"; tasks: number; tasksFailed: number | null; omitted: number;
      head: string | null; changed: number | null; dirty: number | null; shared: boolean | null };

export type RunEvent = RunDetail & { rootSessionId: string; seq: number; at: string; agentId: string; taskRunId: string };
export interface RunFeed {
  watermark(): number;
  writing(): boolean;
  read(afterSeq: number, limit: number): { events: RunEvent[]; nextSeq: number; eof: boolean };
  subscribe(wake: () => void): () => void;
}
export interface RunRequest { rootSessionId: string; respond(feed: RunFeed): void }

export function sharedWriter(record: AgentRecord): boolean {
  return record.profile === "writer" && (record.grants.isolation === "none" || record.allocation.external === true);
}

function origin({ requestId, from, fromTaskRunId }: RunOrigin): RunOrigin {
  return { requestId, from, fromTaskRunId: fromTaskRunId ?? null };
}

function identifiers<T extends { id: string }>(items: T[]): T[] {
  return items.slice(0, MAX_ITEMS).filter(({ id }) => id.length <= MAX_IDENTIFIER && !/\p{Cc}/u.test(id));
}

function project({ kind, body }: JournalRecord, assignment: () => Assignment): RunDetail | null {
  switch (kind) {
    case "agent.spawned":
      if (body.managedGate) return null;
      return { kind, ...assignment(), origin: {
        from: (body.parentId as string | null) ?? "governor", fromTaskRunId: (body.parentTaskRunId as string | undefined) ?? null,
        requestId: body.requestId as string,
      } };
    case "mailbox.accepted":
      if (body.mode !== "task") return null;
      return { kind, ...assignment(), origin: origin(body as unknown as RunOrigin) };
    case "gate.registered": {
      const ids = (body.reviewerIds as string[] | undefined) ?? (body.reviewerId ? [body.reviewerId as string] : []);
      return { kind, ...assignment(), origin: body.origin ? origin(body.origin as RunOrigin) : null, linkedFrom: (body.linkedFrom as string | undefined) ?? null,
        mode: (body.spec as NormalizedGateSpec).mode === "review" ? "review" : "gate", reviewerIds: ids.slice(0, MAX_ITEMS), omitted: Math.max(0, ids.length - MAX_ITEMS) };
    }
    case "gate.candidate": {
      const { candidateId, generation, baseCommit, fingerprint } = body.candidate as CandidateRecord;
      return { kind, candidateId, generation, baseCommit, fingerprint: fingerprintSummary(fingerprint) };
    }
    case "gate.round_admitted":
      return { kind, round: body.round as number, candidateId: body.candidateId as string };
    case "gate.evidence": {
      const evidence = body.evidence as GateCheckEvidence[];
      const checks = identifiers(evidence).map(({ id, exitCode }) => ({ id, exitCode }));
      return { kind, round: body.round as number, checks, omitted: evidence.length - checks.length };
    }
    case "gate.decision":
    case "gate.review_failed": {
      const verdict = body.verdict as GateDecisionInput | null;
      const required = (body.blockers as GateFinding[] | undefined) ?? [];
      const optional = verdict?.advisories ?? (body.advisories as GateFinding[] | undefined) ?? [];
      const blockers = identifiers(required).map(f => f.id);
      const advisories = identifiers(optional).map(f => f.id);
      return { kind, round: body.round as number, candidateId: body.candidateId as string, reviewId: body.reviewId as string,
        reviewerId: body.reviewerId as string, decision: body.decision as GateDecisionInput["decision"] | null,
        blockers, advisories, omitted: required.length + optional.length - blockers.length - advisories.length };
    }
    case "gate.repair_command":
      return { kind, reviewId: body.reviewId as string, commandId: body.commandId as string, blockers: body.blockers as number };
    case "task.terminal":
      return { kind, outcome: body.outcome as string };
    case "task.facts": {
      const facts = body as unknown as TaskFacts;
      const workspace = facts.workspace && "head" in facts.workspace ? facts.workspace : null;
      return { kind, tasks: facts.tasks.length + facts.tasksOmitted, tasksFailed: facts.tasksFailed, omitted: facts.tasksOmitted,
        head: workspace?.head ?? null, dirty: workspace?.dirty ?? null, changed: workspace?.changed ?? null, shared: workspace?.shared ?? null };
    }
    default: return null;
  }
}

export function runFeed(store: RunStore, identity: (agentId: string) => AgentRecord, writing: () => boolean,
  active: () => boolean, signal: AbortSignal): RunFeed {
  const available = () => !signal.aborted && active();
  const guard = () => {
    if (!available()) throw err("STALE_GENERATION", "run feed revoked");
  };
  return {
    watermark() { guard(); return store.durableSeq(); },
    writing() { guard(); return writing(); },
    read(afterSeq, limit) {
      guard();
      const end = store.durableSeq();
      if (!Number.isSafeInteger(afterSeq) || afterSeq < 0 || afterSeq > end) throw err("INVALID", "invalid run cursor");
      if (!Number.isSafeInteger(limit) || limit < 1 || limit > PAGE_RECORDS) throw err("INVALID", "invalid run page limit");
      const events: RunEvent[] = [];
      let nextSeq = afterSeq;
      let remaining = PAGE_BYTES;
      const count = Math.min(end - afterSeq, limit);
      const { records } = store.readSince(afterSeq, count);
      if (records.length !== count) throw err("RECOVERY_CORRUPT", "run journal gap before durable end");
      for (const record of records) {
        const { seq, at, body } = record;
        if (seq !== nextSeq + 1) throw err("RECOVERY_CORRUPT", "run journal sequence gap");
        const agentId = (record.kind === "mailbox.accepted" ? body.to : body.agentId) as string;
        const detail = project(record, () => {
          const agent = identity(agentId);
          return { profile: agent.profile, isolation: agent.grants.isolation, shared: sharedWriter(agent) };
        });
        if (detail) {
          const event = { rootSessionId: store.rootId, seq, at, agentId, taskRunId: body.taskRunId as string, ...detail };
          const bytes = Buffer.byteLength(JSON.stringify(event)) + 1;
          if (bytes > PAGE_BYTES) throw err("PAYLOAD_TOO_LARGE", "run event exceeds page bound");
          if (bytes > remaining) break;
          remaining -= bytes;
          events.push(event);
        }
        nextSeq = seq;
      }
      return { events, nextSeq, eof: nextSeq === end };
    },
    subscribe(wake) {
      guard();
      if (typeof wake !== "function") throw err("INVALID", "run feed listener must be a function");
      const remove = store.commits.subscribe(() => { if (available()) return wake(); });
      const unsubscribe = () => { remove(); signal.removeEventListener("abort", unsubscribe); };
      signal.addEventListener("abort", unsubscribe, { once: true });
      return unsubscribe;
    },
  };
}
