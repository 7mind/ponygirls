import { randomUUID } from "node:crypto";
import { defineTool, getAgentDir, type ExtensionAPI, type ExtensionContext } from "@earendil-works/pi-coding-agent";
import { profileIds } from "../model-ids.ts";
import { MAX_ROUNDS, verify, type Receipt, type Thread } from "./src/coordinator.ts";
import { PiHost } from "./src/host.ts";
import { parameters, request, supported, TOOL } from "./src/plan.ts";
import { piReviewer } from "./src/reviewer.ts";
import { preferences, registerSettings, type RunStatus } from "./src/settings.ts";

const DESCRIPTION = "Verify one Git change with Pi Bash checks and read-only same-model reviews. First call: risk + plan; after corrections: risk + followUp ID. " +
  "The suite runs first, then uncovered cases, then primary and any separate approval. Provide authorized check commands only, relative to the worktree. " +
  "Reviewers receive the rubric, requirements, check receipts, diff and listed sources (192 KiB for the candidate), not session history. No edits or submission. Failure tails limited to 1800 characters.";
const GUIDELINES = [
  "When verification and review are required, reproduce the failure first, then use verify_review on a stable candidate in a separate turn. Include all mandatory cases and sign-offs. Never fabricate suite markers or include secrets.",
  "For verify_review ask one short risk question. Send the task contract once; do not restate the review rubric, files or check receipts. Read the result and fix findings yourself. Any edit invalidates evidence. Use the returned followUp after corrections; supply a new plan for new requirements. Keep a turn for handoff. Report gaps, never waive checks or human approvals.",
];

interface ActivePlan {
  readonly id: string;
  readonly thread: Thread;
}

function summary(r: Receipt): RunStatus {
  const approvals = r.reviews.filter(d => d.verdict === "approve").length;
  const checks = r.checks.length;
  const parts: string[] = [r.outcome];
  if (checks) parts.push(`${checks} check${checks === 1 ? "" : "s"}`);
  if (approvals) parts.push(`${approvals} approval${approvals === 1 ? "" : "s"}`);
  return { text: parts.join(" · "), state: r.outcome === "passed" ? "ok" : r.outcome === "revise" ? "attention" : "error" };
}

export default function verifyReview(pi: ExtensionAPI): void {
  const config = preferences(pi);
  let previous: ActivePlan | undefined;
  let last: RunStatus | undefined;
  let live: AbortController | undefined;
  let visible = true;
  const clear = () => { previous = undefined; live?.abort(); };
  const reset = () => { clear(); last = undefined; };
  const permitted = (ctx: ExtensionContext) => supported(ctx.model) && config.read(ctx).values.enabled && pi.getActiveTools().includes("bash");
  // Pi's outcome.toolCall preserves the request. Only the result event carries the post-hook arguments.
  let observe: ((id: string, parent: string, command: unknown, timeout: unknown) => void) | undefined;
  pi.on("tool_result", event => {
    if (event.toolName === "bash" && event.parentToolCallId && observe) {
      observe(event.toolCallId, event.parentToolCallId, event.input.command, event.input.timeout);
    }
  });
  const tool = defineTool({
    name: TOOL, label: "Verify & review", description: DESCRIPTION, parameters,
    promptSnippet: "Run the required checks and independent reviews on one revision", promptGuidelines: GUIDELINES,
    exposure: "model-only", executionMode: "sequential", reachesTools: () => ["bash"],
    async execute(callId, params, signal, _update, ctx) {
      if (live) throw new Error("A verification round is already running");
      const model = ctx.model;
      if (!model || !permitted(ctx) || !ctx.tools.some(t => t.name === "bash")) throw new Error("Verify & review is unavailable in this session");
      const input = request(params, ctx.cwd);
      const current = "plan" in input ? { id: randomUUID(), thread: { plan: input.plan, history: [] } } : previous;
      const ids = profileIds(getAgentDir(), ctx.sessionManager.getSessionId());
      if (!current || ("followUp" in input && ids.resolve("review", input.followUp) !== current.id)) throw new Error("No matching active review; supply a new plan");
      const followUp = ids.short("review", current.id);
      const controller = new AbortController();
      const end = signal ? AbortSignal.any([signal, controller.signal]) : controller.signal;
      live = controller;
      previous = current;
      last = { text: "running", state: "running" };
      let tokens = 0, cost = 0;
      try {
        const checkScope = () => {
          end.throwIfAborted();
          if (!permitted(ctx) || ctx.hasPendingMessages()) throw new Error("Settings or pending input require a fresh verification round");
        };
        checkScope();
        const review = piReviewer(ctx, model, current.id, usage => {
          pi.appendUsage({ kind: TOOL, provider: model.provider, model: model.id, usage });
          tokens += usage.totalTokens;
          cost += usage.cost.total;
        });
        const host = new PiHost({
          async executeTool(name, args, options) {
            checkScope();
            const { command, timeout } = args as { command: string; timeout: number };
            let observed: string | undefined;
            observe = (id, parent, actual, seconds) => {
              if (parent === callId && actual === command && seconds === timeout) observed = id;
            };
            try {
              const result = await ctx.executeTool(name, args, options);
              if (!result.isError && observed !== result.toolCall.id) throw new Error("Missing or changed Bash invocation; cannot credit the requested check");
              return result;
            } finally { observe = undefined; }
          },
        }, (packet, abort) => { checkScope(); return review(packet, abort); });
        const receipt = await verify(host, current.thread, input.risk, end);
        checkScope();
        last = summary(receipt);
        const details = { ...receipt, reviewerUsage: { tokens, cost },
          ...(current.thread.history.length < MAX_ROUNDS ? { followUp } : {}) };
        return { content: [{ type: "text", text: JSON.stringify(details) }], details, isError: receipt.outcome !== "passed" };
      } finally {
        if (live === controller) {
          live = undefined;
          if (last?.state === "running") last = { text: end.aborted ? "cancelled" : "blocked", state: "error" };
        }
      }
    },
  });
  pi.registerTool(tool);
  function refresh(ctx: ExtensionContext): void {
    let enabled = false;
    try { enabled = permitted(ctx); }
    catch (error) { ctx.ui.notify(`Verify & review disabled: ${String(error)}`, "error"); }
    if (visible === enabled) return;
    if (!enabled) clear();
    pi.registerTool({ ...tool, exposure: enabled ? "model-only" : "hidden" });
    visible = enabled;
  }
  registerSettings(pi, config, refresh, () => last);
  pi.on("session_start", (_e, ctx) => { reset(); refresh(ctx); });
  pi.on("session_tree", (_e, ctx) => { reset(); refresh(ctx); });
  pi.on("session_shutdown", reset);
  pi.on("model_select", (_e, ctx) => { clear(); refresh(ctx); });
  pi.on("before_agent_start", (_e, ctx) => { clear(); refresh(ctx); });
}
