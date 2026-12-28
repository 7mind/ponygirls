/** The governor and its workers share one session's references. Translate only
 * subagent identity fields, never free text, filesystem paths or external tool data. */
import { isUuid, type ModelIds } from "../../model-ids.ts";
import { omittedStatement } from "./structured-result.ts";
import { TOOL_RESULT_MAX } from "./tools.ts";
import { err } from "./errors.ts";
import type { AgentView, CallerId, ReadResult, SpawnResult, Supervisor } from "./supervisor.ts";
import type { JournalEventView, WaitResult } from "./types.ts";

type Kind = "background" | "agent" | "run" | "message" | "join";
type Target = { agentId: string; taskRunId: string | null };
export type ReadArgs = {
  target: string; view: "status" | "result" | "reviews" | "events"; task_run_id?: string;
  cursor?: number; limit?: number; offset?: number; length?: number;
};

export class AgentReferences {
  private readonly ids: ModelIds;

  constructor(ids: ModelIds) { this.ids = ids; }

  short(kind: Kind, id: string): string;
  short(kind: Kind, id: string | null): string | null;
  short(kind: Kind, id: string | null): string | null {
    return id !== null && isUuid(id) ? this.ids.short(kind, id) : id;
  }

  resolve(kind: Kind, id: string): string {
    return this.ids.resolve(kind, id);
  }

  /** A presentation failure cannot roll back a command that the supervisor has accepted. */
  accepted<T>(render: () => T): T {
    try {
      return render();
    } catch (e) {
      throw err("STORE_FAILED", `Subagent command accepted but its IDs could not be displayed; inspect list_agents before retrying: ${e instanceof Error ? e.message : String(e)}`);
    }
  }

  targets(targets: Target[] | undefined): Target[] | null {
    return targets?.map(({ agentId, taskRunId }) => ({
      agentId: this.resolve("agent", agentId), taskRunId: taskRunId == null ? null : this.resolve("run", taskRunId),
    })) ?? null;
  }

  /** Only replacement reviewers get this generated suffix. Ordinary task slugs cannot contain '_'. */
  path(path: string): string {
    return path.replace(/(\/__gate(?:-\d+)?)-([\da-f-]{36})$/, (whole, base: string, run: string) =>
      isUuid(run) ? `${base}-run-${this.short("run", run)}` : whole);
  }

  promptIds(agentId: string, taskRunId: string) {
    return { agentId: this.short("agent", agentId), taskRunId: this.short("run", taskRunId) };
  }

  spawned(value: SpawnResult): SpawnResult {
    return this.accepted(() => ({ ...value, ...this.promptIds(value.agentId, value.taskRunId) }));
  }

  sent(value: { messageId: string; taskRunId: string | null }) {
    return this.accepted(() => ({ messageId: this.short("message", value.messageId), taskRunId: this.short("run", value.taskRunId) }));
  }

  status(value: AgentView): AgentView {
    const q = value.openQuestion;
    const statement = value.agentStatement;
    return {
      ...value,
      ...(statement?.taskRunId ? { agentStatement: { ...statement, taskRunId: this.short("run", statement.taskRunId) } } : {}),
      id: this.short("agent", value.id), path: this.path(value.path), parentId: this.short("agent", value.parentId),
      currentTaskRunId: this.short("run", value.currentTaskRunId), managedGateFor: this.short("run", value.managedGateFor),
      gateTaskRunId: this.short("run", value.gateTaskRunId),
      openQuestion: q && { ...q, messageId: this.short("message", q.messageId), to: this.short("agent", q.to) },
    };
  }

  list(value: ReturnType<Supervisor["listWithCapacity"]>) {
    const reply = { ...value, agents: value.agents.map(agent => this.status(agent)) };
    // Never cut an otherwise complete JSON reply to make room for observations.
    if (reply.agents.some(agent => agent.lastFacts || agent.agentStatement)) {
      let excess = JSON.stringify(reply).length - TOOL_RESULT_MAX;
      for (const key of ["lastFacts", "agentStatement"] as const) {
        for (let i = reply.agents.length - 1; i >= 0 && excess > 0; i--) {
          const agent = reply.agents[i]!;
          if (!agent[key]) continue;
          excess -= JSON.stringify({ [key]: agent[key] }).length - 1;
          delete agent[key];
        }
      }
    }
    return reply;
  }

  private event({ route, ...value }: JournalEventView): JournalEventView {
    const summary = route ? `${value.summary} ${this.short("agent", route.from)}→${this.short("agent", route.to)}`
      : value.kind === "agent.spawned" ? this.path(value.summary) : value.summary;
    return { ...value, agentId: this.short("agent", value.agentId), taskRunId: this.short("run", value.taskRunId), summary };
  }

  read(supervisor: Supervisor, caller: CallerId, args: ReadArgs): ReadResult {
    const target = this.resolve("agent", args.target);
    const run = args.task_run_id == null ? null : this.resolve("run", args.task_run_id);
    const cursor = args.cursor ?? 0;
    const page = { offset: args.offset ?? 0, length: args.length ?? null };
    const { status, result, events, ...rest } = args.view === "reviews" ? supervisor.readReviews(caller, target, run, page, cursor)
      : args.view === "result" ? supervisor.readResult(caller, target, run, page, cursor)
      : supervisor.read(caller, target, args.view, cursor, args.limit ?? 20, run);
    const reply = {
      ...rest, status: this.status(status), events: events.map(event => this.event(event)),
      result: result && { ...result, taskRunId: this.short("run", result.taskRunId) },
    };
    const statement = reply.status.agentStatement;
    if (statement && "open" in statement && JSON.stringify(reply).length > TOOL_RESULT_MAX) {
      reply.status.agentStatement = omittedStatement(statement);
    }
    const facts = reply.status.lastFacts;
    if (facts) {
      while (facts.outsideScope?.length && JSON.stringify(reply).length > TOOL_RESULT_MAX) {
        facts.outsideScope.pop();
        facts.outsideOmitted = facts.outside! - facts.outsideScope.length;
      }
      if (JSON.stringify(reply).length > TOOL_RESULT_MAX) delete reply.status.lastFacts;
    }
    const hook = reply.status.onPassed;
    if (hook && JSON.stringify(reply).length > TOOL_RESULT_MAX) {
      // Keep exit evidence; the full recorded prefix is also in the paged review report.
      reply.status.onPassed = { ...hook, output: "", omittedForSize: true };
      if (JSON.stringify(reply).length > TOOL_RESULT_MAX) throw err("PAYLOAD_TOO_LARGE", "agent status and handover evidence exceed the tool budget");
    }
    return reply;
  }

  wait(value: WaitResult): WaitResult {
    return {
      ...value,
      events: value.events.map(event => this.event(event)),
      messages: value.messages.map(message => ({
        ...message, messageId: this.short("message", message.messageId), from: this.short("agent", message.from),
        replyTo: this.short("message", message.replyTo),
      })),
      joinTaskRunIds: value.joinTaskRunIds.map(run => this.short("run", run)), joinToken: this.short("join", value.joinToken),
    };
  }
}
