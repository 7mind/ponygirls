/**
 * ponygirls-subagents — the child tool contract shared by worker and broker.
 *
 * File/shell tools keep pi's built-in names and argument shapes (models are
 * trained on them), but execute through the supervisor broker: inside the
 * sandbox view for isolation "sandbox", directly on the host for "none" and
 * "worktree". Their descriptions say which (childToolSpec takes the child's
 * isolation). Control tools route to the same supervisor methods as the
 * governing session's tools, with the caller derived from the worker channel.
 *
 * Schemas are built with whichever TypeBox instance the caller holds (the
 * worker loads pi's at runtime), so this module stays dependency-free.
 */

import { MAX_NOTES, MAX_OPEN_ITEMS, MAX_OPEN_TEXT, MAX_STATEMENT_BYTES, OPEN_KINDS } from "./structured-result.ts";
import { MAX_SCOPE_PATTERNS, MAX_SCOPE_PATTERN_BYTES, MAX_SCOPE_REF_BYTES, pathMatcher } from "./scope.ts";
import { isDigestSpec } from "../../task-digest/index.ts";
import { err } from "./errors.ts";
import type { SupervisorPolicy } from "./policy.ts";
import type { Isolation } from "./types.ts";

export const FILE_TOOLS = ["read", "grep", "find", "ls"] as const;
export const WRITE_TOOLS = ["write", "edit"] as const;
export const SHELL_TOOL = "bash";
export const BG_TASK = "bg_task";
export const SUBMIT_RESULT = "submit_result";
export const GATE_DECISION_TOOL = "submit_gate_decision";
/** Control tools every non-reviewer child holds (parent contact, own subtree). */
export const CHILD_CONTROL_TOOLS = ["send_message", "wait_agent", "list_agents", "read_agent"] as const;
/** Control tools a child holds only when it may delegate. */
export const DELEGATION_TOOLS = ["spawn_agent", "interrupt_agent", "close_agent"] as const;

export const CHILD_TOOL_NAMES: ReadonlySet<string> = new Set([...FILE_TOOLS, ...WRITE_TOOLS, SHELL_TOOL, BG_TASK, ...CHILD_CONTROL_TOOLS, ...DELEGATION_TOOLS, GATE_DECISION_TOOL, SUBMIT_RESULT]);

/** Characters of a settled generation's final text kept as its result unless the agent was spawned with a larger result_limit. */
export const RESULT_TEXT_MAX = 8000;
export const TOOL_RESULT_MAX = 24_000;
/**
 * Largest result_limit (characters): four times a 128 KiB structured report,
 * and at most 1.5 MiB of UTF-8 per retained result (kept in a store side
 * file, never in a journal record or an IPC payload).
 */
export const RESULT_TEXT_HARD_MAX = 512 * 1024;

export const BASH_DEFAULT_TIMEOUT_MS = 120_000;
/** read: at most this many lines and bytes per call (pi's own limits), continued with offset. */
const READ_DEFAULT_LINES = 2000;
const READ_MAX_BYTES = 50 * 1024;
export const BASH_MAX_TIMEOUT_MS = 600_000;
export const MAX_DIGEST_SPEC_BYTES = 4096;
export const MAX_COMMAND_BYTES = 32 * 1024;

/** Structural subset of TypeBox's `Type` used here (schemas stay opaque). */
export interface TypeBuilder<S> {
  Object(properties: Record<string, S>, options?: Record<string, unknown>): S;
  String(options?: Record<string, unknown>): S;
  Number(options?: Record<string, unknown>): S;
  Integer(options?: Record<string, unknown>): S;
  Boolean(options?: Record<string, unknown>): S;
  Array(items: S, options?: Record<string, unknown>): S;
  Optional(schema: S): S;
  Union(schemas: S[], options?: Record<string, unknown>): S;
  Literal(value: string): S;
  Null(): S;
}

/**
 * System-prompt guidelines for whoever delegates (governing session and
 * nesting children): a subagent's view of external state is what its owner
 * observed and relayed, so relayed values carry their source and age; and a
 * subagent holds none of its owner's instructions (worker.ts discovers no
 * instruction file, system prompt addition or skill), so the applicable ones
 * travel in the brief; and a subagent inherits neither its owner's texts nor
 * its history and has Haystack's tools only by grant, so the records that
 * bear on its task travel in the brief too, and what it learns comes back in
 * its result for the owner to save.
 */
export const DELEGATION_GUIDELINES: Readonly<Record<"spawn_agent" | "send_message", readonly string[]>> = {
  spawn_agent: [
    'Use notify="failure" for a gated unit whose pass needs no decision from the governing session.',
    "For campaign units, ask for result: \"record\" and read the agent's ready and open fields before its final text.",
    "A child gets no delegated tools unless you name sets in tools or the policy sets defaults. If a brief needs an external system, name its set in the brief and at spawn.",
    "A subagent reads external systems only through the tools in its grant (externalTools in list_agents). When its task depends on external state it cannot read (merge request targets, pipelines, issues, remote refs), read that state yourself immediately before delegating and give each value with its source and observation time.",
    "A subagent does not inherit your instructions: it loads no AGENTS.md or other instruction file, gets none of your system prompt additions, and does not see your conversation. All it has of them is its brief (a managed reviewer: its rubric) and the skills and context files you pass. When you delegate, put into the brief the parts of your instructions that apply to the task, each quoted with its source (an instruction file, the system prompt, the user in this session, your own brief). Leave out what does not apply; pass a whole file with context_files only when most of it applies to the child.",
    "A subagent does not inherit your texts or your history, and it has Haystack's tools only where they are in its grant. When earlier records bear on the task, retrieve them yourself and put their keys and the relevant content into the brief; when the subagent should look for itself, say so in the brief and name the tools in its grant. What a subagent learns that should outlast the task comes back in its result; you decide what to save.",
  ],
  send_message: [
    "When a subagent asks about external state you can read (merge request targets, pipelines, issues, remote refs), read it again before replying and give the value with its source and observation time. An earlier tool result, including the response that created the object, is history, not current state; if you cannot observe the state now, say so and give the earlier value only with its age.",
  ],
};

export const LIST_GUIDELINE = 'Use list_agents view="units" for campaign status and view="history" to continue the journal from its cursor instead of typing a ledger.';

export function childToolGuidelines(name: string): string[] {
  if (name === "list_agents") return [LIST_GUIDELINE];
  if (name === SUBMIT_RESULT) return ["When the work of the task is done, call submit_result once. Do this before writing your final text."];
  return name === "spawn_agent" || name === "send_message" ? [...DELEGATION_GUIDELINES[name]] : [];
}

export interface ToolSpec<S> {
  description: string;
  parameters: S;
}

/**
 * A host child's tree in the child's own words: `own` is where a writer's changes belong, `workdir` is what its
 * working directory is. Under "worktree" a writer has a worktree (made by the extension, or prepared by its spawner)
 * and starts in it or in a directory inside it; under "none" it works in the working directory of the agent that
 * delegated to it, which that agent keeps using (supervisor.ts bindWorkspace). Null for "sandbox".
 */
function hostPlace(isolation: Isolation): { own: string; workdir: string } | null {
  switch (isolation) {
    case "sandbox":
      return null;
    case "worktree":
      return { own: "your assigned worktree", workdir: "the worktree assigned to you, or a directory inside it" };
    case "none":
      return { own: "your working directory", workdir: "your parent's own, which it shares with you" };
  }
}

/**
 * The description and schema of one child tool. `isolation` is the child's own (its record's grants.isolation); the
 * control tools read the same under all three, the file and shell tools say where their jobs run. Only "sandbox" has
 * a boundary: the broker gives those jobs a restricted view (broker.ts jobSpec, sandbox.ts BwrapToolExecutor). Under
 * "none" and "worktree" the same jobs run on the host, as the user and with the governing process's environment, and
 * nothing confines them (sandbox.ts HostToolExecutor), so a host child is never told of a sandbox, a view or a
 * private home: a child that believed in them deleted files in the user's home directory.
 */
export function childToolSpec<S>(T: TypeBuilder<S>, name: string, isolation: Isolation, toolSetsDescription?: string, recheck?: boolean, reviewCopy?: boolean): ToolSpec<S> {
  const host = hostPlace(isolation);
  const rooted = host === null || reviewCopy;
  const reads = host === null ? "inside your workspace view" : "on the host";
  switch (name) {
    case "read":
      return {
        description: `Read a text file ${reads}. Output is limited to \`limit\` lines (default 2000) from \`offset\`; continue with offset for large files.`,
        parameters: T.Object({
          path: T.String({ description: "Path to the file (relative to the working directory or absolute)" }),
          offset: T.Optional(T.Integer({ minimum: 1, description: "Line number to start reading from (1-indexed)" })),
          limit: T.Optional(T.Integer({ minimum: 1, description: "Maximum number of lines to read" })),
        }),
      };
    case "grep":
      return {
        description: `Search file contents (regex or literal) ${reads}. Skips .git and node_modules.`,
        parameters: T.Object({
          pattern: T.String({ description: "Search pattern (regex, or literal string with literal=true)" }),
          path: T.Optional(T.String({ description: "Directory or file to search (default: working directory)" })),
          glob: T.Optional(T.String({ description: "Only search files matching this glob, e.g. '*.ts' or 'src/**/*.ts'" })),
          ignoreCase: T.Optional(T.Boolean()),
          literal: T.Optional(T.Boolean()),
          context: T.Optional(T.Integer({ minimum: 0, description: "Lines of context around each match" })),
          limit: T.Optional(T.Integer({ minimum: 1, description: "Maximum matches (default 100)" })),
        }),
      };
    case "find":
      return {
        description: `Find files and directories by glob ${reads}. Patterns without '/' match names; patterns with '/' match relative paths.`,
        parameters: T.Object({
          pattern: T.String({ description: "Glob, e.g. '*.ts', '**/*.json', 'src/**/*.spec.ts'" }),
          path: T.Optional(T.String({ description: "Directory to search (default: working directory)" })),
          limit: T.Optional(T.Integer({ minimum: 1, description: "Maximum results (default 1000)" })),
        }),
      };
    case "ls":
      return {
        description: `List a directory ${reads} (directories end with '/').`,
        parameters: T.Object({
          path: T.Optional(T.String({ description: "Directory to list (default: working directory)" })),
          limit: T.Optional(T.Integer({ minimum: 1, description: "Maximum entries (default 500)" })),
        }),
      };
    case "write":
      return {
        description: rooted
          ? "Create or overwrite a file inside your assigned worktree."
          : `Create or overwrite a file on the host, where nothing confines this tool: write only inside ${host.own} and at paths your task names.`,
        parameters: T.Object({
          path: T.String({ description: rooted ? "Path to the file (relative to the worktree or absolute inside it)" : "Path to the file (relative to your working directory, or absolute)" }),
          content: T.String({ description: "Full file content" }),
        }),
      };
    case "edit":
      return {
        description: rooted
          ? "Edit a file inside your assigned worktree with exact text replacements. Each edits[].oldText must occur exactly once in the original file; edits must not overlap."
          : `Edit a file on the host with exact text replacements; nothing confines this tool, so edit only inside ${host.own} and at paths your task names. Each edits[].oldText must occur exactly once in the original file; edits must not overlap.`,
        parameters: T.Object({
          path: T.String({ description: "Path to the file to edit" }),
          edits: T.Array(
            T.Object({
              oldText: T.String({ description: "Exact text to replace; unique in the original file" }),
              newText: T.String({ description: "Replacement text" }),
            }),
            { minItems: 1 },
          ),
        }),
      };
    case BG_TASK:
      return {
        description: "Run a background bash command here; tasks stop when your turn ends. spawn(label,command[,timeout_ms]) returns id and log path. wait(id[,timeout_ms]) returns exit evidence and tail, or still running on timeout, cache window or steer: wait again to continue. read(id,offset,limit) pages log bytes; list([cursor,limit]); terminate(id) stops and joins.",
        parameters: T.Object({
          action: T.Union(["spawn", "wait", "read", "list", "terminate"].map(action => T.Literal(action))),
          label: T.Optional(T.String()), command: T.Optional(T.String()), id: T.Optional(T.String()),
          digest: T.Optional(T.String({ description: "Spawn only: replace the tail with a digest. Name in .pi/digests/, the user digests directory, or shipped bazel/junit; or an absolute or cwd-relative path containing /." })),
          timeout_ms: T.Optional(T.Integer({ minimum: 1 })), offset: T.Optional(T.Integer({ minimum: 0 })),
          limit: T.Optional(T.Integer({ minimum: 1 })), cursor: T.Optional(T.String()),
        }),
      };
    case "bash":
      return {
        description: reviewCopy ? (host === null
          ? "Run a command in the disposable checkout, with no network."
          : "Run a host command in the disposable checkout. The shell is not confined: never modify the original workspace.") : (host === null
          ? "Run a shell command in the restricted sandbox: your worktree is writable, there is no network, and your home directory is private scratch."
          : `Run a shell command on the host, under the user's real account with its environment and network access, in your working directory (${host.workdir}). This is not a sandbox: the home directory is the user's real home, and it and everything else outside ${host.own} belong to the user and to other sessions. Write only inside ${host.own} and at paths your task names, put scratch files in a directory you make with \`mktemp -d\`, and delete nothing you did not create.`) + " Use bg_task instead for commands taking over ten minutes or while doing other work.",
        parameters: T.Object({
          command: T.String({ description: "Shell command to execute" }),
          timeout: T.Optional(T.Number({ description: "Timeout in seconds (default 120, maximum 600)" })),
        }),
      };
    case SUBMIT_RESULT:
      return {
        description: `Give your own assessment of this task (at most ${MAX_STATEMENT_BYTES} UTF-8 bytes of JSON). Set ready to true if the deliverable is complete as asked, and list outstanding items in open.`,
        parameters: T.Object({
          ready: T.Boolean(),
          open: T.Array(T.Object({
            kind: T.Union(OPEN_KINDS.map(kind => T.Literal(kind))),
            text: T.String({ maxLength: MAX_OPEN_TEXT }),
          }, { additionalProperties: false }), { maxItems: MAX_OPEN_ITEMS }),
          notes: T.Optional(T.String({ maxLength: MAX_NOTES })),
        }, { additionalProperties: false }),
      };
    case "submit_gate_decision": {
      const finding = {
        id: T.String(),
        target: T.String(),
        problem: T.String(),
        requiredChange: T.String(),
        evidenceRefs: T.Array(T.String()),
      };
      const advisory = T.Object(finding);
      const blocker = recheck ? T.Object({ ...finding, returns: T.Optional(T.String({ description: "ID of your own unresolved blocker from the preceding round; a second return ends the gate." })) }) : advisory;
      return {
        description: "Submit your single structured review decision. approve: advisories only. revise: at least one blocker. blocked: reason plus missingPrerequisites. Exactly one submission per review.",
        parameters: T.Object({
          schemaVersion: T.Integer({ description: "Always 1" }),
          candidateId: T.String({ description: "The candidate id named in the review prompt" }),
          decision: T.Union([T.Literal("approve"), T.Literal("revise"), T.Literal("blocked")]),
          blockers: T.Optional(T.Array(blocker)),
          advisories: T.Optional(T.Array(advisory)),
          reason: T.Optional(T.String()),
          missingPrerequisites: T.Optional(T.Array(T.String())),
        }),
      };
    }
    case "send_message":
      return {
        description: "Send a durable attributed message. target is 'parent' or an agent id in your own subtree. mode note persists without starting work; steer affects a running generation; task schedules a new task run for a descendant. request_reply asks a question (then call wait_agent for the answer); reply_to answers one. Reuse any settled ordinary open descendant at the open-agent cap, not just direct children. Closing an unneeded descendant subtree instead releases its open-agent admission slots without erasing history or usage. Optional model explicitly switches a settled non-gated descendant for its task; requires root allowlist approval and current checkpoint, rejects busy/queued/closed targets. Root model changes never update retained children automatically.",
        parameters: T.Object({
          target: T.String({ description: "'parent' or a descendant agent id" }),
          message: T.String(),
          mode: T.Union([T.Literal("note"), T.Literal("steer"), T.Literal("task")]),
          notify: notifyParameter(T, "task"),
          request_reply: T.Optional(T.Boolean()),
          reply_to: T.Optional(T.String()),
          model: T.Optional(T.Object({ provider: T.String(), id: T.String(), thinkingLevel: T.Optional(T.String()) })),
        }),
      };
    case "wait_agent":
      return {
        description: "Wait for durable events after a cursor; returns a bounded batch, messages addressed to you (with text), and a new cursor. condition activity, any_settled, or all_settled (targets capture exact task-run ids). A wait can end with reason timeout before timeout_ms has passed, so that your next request still finds the prompt cache: wait again to go on waiting. Your runnable slot is released while you wait.",
        parameters: waitParameters(T),
      };
    case "list_agents":
      return { description: "List the agents visible to you (your parent and your subtree), including model, requestedThinkingLevel, and effective thinkingLevel (unresolved until confirmed), and the shared runnable/resident/open capacity, or request compact units or history.", parameters: listParameters(T) };
    case "read_agent":
      return { description: "Read status, a result, all reviewer feedback (view=reviews after task settlement), or bounded events. Status includes model, requestedThinkingLevel, and effective thinkingLevel (unresolved until confirmed). Result/review text is paged with offset and nextOffset.", parameters: readParameters(T) };
    case "spawn_agent":
      return {
        description: "Delegate a task to a new child agent in your subtree. Returns immediately with its id, task-run id, model, requestedThinkingLevel, and effective thinkingLevel (unresolved until confirmed); use wait_agent to join it. You must wait for (or close) your children before finishing. The default 48-agent cap counts open identities, including nested agents and reviewers; close_agent releases slots. A child is never less isolated than you; it can receive only skills and context files you have.",
        parameters: spawnParameters(T, {}, toolSetsDescription ?? toolSetDescription({ toolSets: {}, defaultToolSets: [] })),
      };
    case "interrupt_agent":
      return { description: "Interrupt a descendant's active task run (and its descendants).", parameters: T.Object({ target: T.String() }) };
    case "close_agent":
      return { description: "Permanently close any descendant subtree after interruption/cleanup and release each closed identity's open-agent admission slot. Closed identities cannot resume. Sessions, results, worktrees, and cumulative usage are preserved; closing does not resolve uncertain external effects.", parameters: T.Object({ target: T.String() }) };
    default:
      throw err("INVALID", `no child tool named ${name}`);
  }
}

const TOOL_SET_LIST_CHARS = 256;
export const MAX_TOOL_SET_DESCRIPTION_CHARS = 768;

function boundedSetNames(names: string[]): string {
  const sorted = [...new Set(names)].sort();
  let shown = "", omitted = 0;
  for (const name of sorted) {
    const next = shown ? `, ${name}` : name;
    if (shown.length + next.length > TOOL_SET_LIST_CHARS) omitted++;
    else shown += next;
  }
  return omitted ? `${shown}${shown ? ", " : ""}… (${omitted} more)` : shown;
}

export function toolSetDescription(policy: Pick<SupervisorPolicy, "toolSets" | "defaultToolSets">): string {
  const sets = boundedSetNames(Object.keys(policy.toolSets));
  const defaults = boundedSetNames(policy.defaultToolSets);
  return `Delegated tool sets, limited to your grants: all (every approved tool)${sets ? `, ${sets}` : ""}. Omitted: ${defaults ? `defaults [${defaults}]` : "none"}; []: none. Sandbox: none; do not name sets.`;
}

export function notifyParameter<S>(T: TypeBuilder<S>, use: "spawn" | "task"): S {
  const scope = use === "spawn" ? "Governing session notices (default outcome)." : "Override governing session notices for this task only (mode task, descendants only; otherwise the spawn setting holds).";
  return T.Optional(T.Union([T.Literal("outcome"), T.Literal("failure"), T.Literal("none")], {
    description: `${scope} A failed onPassed command always wakes you. Otherwise: outcome wakes on every end. failure holds succeeded (including advisory review regardless of feedback) and passed until another notice or tree idle, and wakes on other ends. none never wakes on ends, even at idle; use wait_agent to join.`,
  }));
}

/** spawn_agent arguments shared by the governing tool and child delegation. */
export function spawnParameters<S>(T: TypeBuilder<S>, extra: Record<string, S>, toolSetsDescription: string): S {
  return T.Object({
    task_name: T.String({ description: "Short task name; becomes part of the canonical path" }),
    message: T.String({ description: "Initial task text (the child sees only this, not your conversation)" }),
    profile: T.Union([T.Literal("reader"), T.Literal("writer")], { description: "reader: read/grep/find/ls; writer: adds write/edit/bash" }),
    isolation: T.Optional(T.Union([T.Literal("none"), T.Literal("worktree"), T.Literal("sandbox")], {
      description: "worktree (default, or your own isolation if stricter): host tools; a writer edits its own git worktree of your checkout, whose changes stay there (workdir in the result) and are never merged back; none: host tools in your working directory, writers edit it in place; sandbox: bubblewrap view of a registered repository (repo_id), no network",
    })),
    repo_id: T.Optional(T.String({ description: "Registered repository id (sandbox only; required for sandboxed writers)" })),
    base_commit: T.Optional(T.String({ description: "Commit a worktree/sandbox writer starts from (default HEAD; required when the checkout is dirty)" })),
    notify: notifyParameter(T, "spawn"),
    result: T.Optional(T.Union([T.Literal("record")], { description: "Ask the agent to submit its own readiness, open items and optional notes before the final text of each task run." })),
    result_limit: T.Optional(T.Integer({ description: `Characters of the child's final text kept as each task run's result (default ${RESULT_TEXT_MAX}, at most ${RESULT_TEXT_HARD_MAX}; outside that range is refused); read a long result page by page with read_agent offset` })),
    tools: T.Optional(T.Array(T.String(), { description: toolSetsDescription })),
    scope: T.Optional(T.Array(T.String({ minLength: 1 }), { maxItems: MAX_SCOPE_PATTERNS, description: `Git writers only: report changes outside these workspace-relative find globs (up to ${MAX_SCOPE_PATTERN_BYTES} bytes each). [] reports every change; omitted disables reporting. Does not limit writes.` })),
    skills: T.Optional(T.Array(T.String(), { description: "Names of your skills to pass to the child (omitted: none)" })),
    all_skills: T.Optional(T.Boolean({ description: "Pass every skill you have (instead of listing skills)" })),
    context_files: T.Optional(T.Array(T.String(), { description: "Paths of your context files (AGENTS.md and the like, as shown in your project context) to pass to the child (omitted: none)" })),
    all_context_files: T.Optional(T.Boolean({ description: "Pass every context file you have (instead of listing context_files)" })),
    ...extra,
  });
}

function reviewProperties<S>(T: TypeBuilder<S>, gate: boolean): Record<string, S> {
  const run = T.Optional(T.Boolean({ description: "For Git writers with bash, give this reviewer write/edit/bash in a disposable checkout per round (314k files with filters took about half a minute and several GB; filters are disabled here). Dirty or unavailable copies fall back to read-only; host shells are not confined." }));
  const retain: Record<string, S> = gate ? { retain: T.Optional(T.Boolean({ description: "Continue this reviewer’s conversation to check corrections. Omit or retry_review for independent review. Fresh on interruption, failed restore, model/thinking change, unknown or over-half context, oversized recheck or missing restored verdict. Expired caches refill at full price. Two consecutive blocker returns stop repairs." })) } : {};
  const model = T.Object({ provider: T.String(), id: T.String() }, { description: "Reviewer model (must be allowlisted)" });
  return {
    model: T.Optional(model),
    run,
    ...retain,
    thinkingLevel: T.Optional(T.String({ description: "Shared thinking level; required here or for every reviewer" })),
    prompt: T.Optional(T.String({ description: "Shared frozen rubric; required here or for every reviewer" })),
    reviewers: T.Optional(T.Array(T.Object({
      model,
      run,
      ...retain,
      thinkingLevel: T.Optional(T.String()),
      prompt: T.Optional(T.String({ description: "Independent rubric, replacing the shared prompt for this reviewer" })),
    }), { minItems: 1, description: "Reviewer panel, instead of model. All evaluate the same candidate independently; feedback is concatenated in this order" })),
  };
}

/**
 * A gate or a review is declared in full, fields and descriptions, at every place that takes one (four places, about
 * 1,900 characters each), and what it is for is said in the tool's description. Shorter declarations were measured
 * against this one and lost (scripts/tool-definition-pilot): declared once and referred to, a mid-sized model sent
 * the argument empty; without the field descriptions, or with a description on the object and a shorter tool
 * description, another model put the thinking level inside `model`, which the gate refuses. Other shapes of the
 * specification lost as well (amendments 11 and 12 there). With a list of reviewers only, whether a reviewer was
 * `{ model: { provider, id, thinkingLevel } }` or `{ provider, model, thinkingLevel }`, a small model wrote fewer good
 * gates and more arguments that are not valid JSON: one reviewer, which most gates name, then sits deeper. With one
 * reviewer named beside the rubric by provider, model id and thinking level, another small model passed a review
 * beside the gate in a third of its sessions.
 */
/** One-shot advisory reviews: no gate, checks, rounds, or automatic repair. */
export function reviewParameters<S>(T: TypeBuilder<S>): S {
  return T.Object(reviewProperties(T, false));
}

/** A validation gate specification (spawn_agent and manage_gate retry_review). */
export function gateParameters<S>(T: TypeBuilder<S>, ceiling: number): S {
  return T.Object({
    ...reviewProperties(T, true),
    maxRounds: T.Optional(T.Union([T.Integer({ minimum: 1 }), T.Null()], { description: "Review rounds (default 3; null: unlimited if policy allows)" })),
    enforceScope: T.Optional(T.Object({
      ref: T.Optional(T.String({ description: `Git ref name or full commit ID, at most ${MAX_SCOPE_REF_BYTES} UTF-8 bytes.` })),
    }, {
      additionalProperties: false, description: "Fail the scope check on changes outside a Git writer’s scope since its base (or merge base with ref), without limiting writes.",
    })),
    checks: T.Optional(T.Array(T.Object({
      id: T.String({ description: "Unique id; the reviewer cites its output as <id>:output" }),
      command: T.String({ description: "bash command run in the writer's workspace" }),
      timeoutMs: T.Optional(T.Integer({ minimum: 1, maximum: ceiling, description: `Maximum ${ceiling} ms. Default ${BASH_DEFAULT_TIMEOUT_MS} ms${ceiling < BASH_DEFAULT_TIMEOUT_MS ? " exceeds policy; specify a timeout" : ""}.` })),
      digest: T.Optional(T.String({ description: "Show reviewers a digest of the check log (bg_task name or path), or the tail and reason on failure." })),
    }), { description: "Writers only: commands run before review. All must exit zero for approval, then pass again on recheck." })),
    onPassed: T.Optional(T.Object({
      command: T.String({ description: "Bash command with gate check authority; publication requires the repository owner's permission." }),
      timeoutMs: T.Optional(T.Integer({ minimum: 1, maximum: ceiling, description: `Default ${BASH_DEFAULT_TIMEOUT_MS} ms; maximum ${ceiling} ms.` })),
    }, { additionalProperties: false, description: "Git writers only, requires gateOnPassedAllowed. Run once after approval and rechecks on an unchanged, committed candidate, without another turn. Failure wakes you without changing the pass or retrying." })),
    promisedOutputs: T.Optional(T.Array(T.String(), { description: "Writers only: workspace-relative files the deliverable must contain; part of the reviewed candidate" })),
  });
}

export function waitParameters<S>(T: TypeBuilder<S>): S {
  return T.Object({
    cursor: T.Optional(T.Integer({ minimum: 0 })),
    timeout_ms: T.Optional(T.Integer({ minimum: 100, maximum: 300000 })),
    targets: T.Optional(T.Array(T.Object({ agentId: T.String(), taskRunId: T.Union([T.String(), T.Null()]) }))),
    condition: T.Optional(T.Union([T.Literal("activity"), T.Literal("any_settled"), T.Literal("all_settled")])),
  });
}

const HISTORY_LIMIT = 100;
const HISTORY_DEFAULT = 20;

export function listParameters<S>(T: TypeBuilder<S>): S {
  return T.Object({
    view: T.Optional(T.Union([T.Literal("units"), T.Literal("history")], { description: "Omit for the full JSON tree, or choose plain-text units (current status) or history (journal events with a continuation cursor)." })),
    cursor: T.Optional(T.Integer({ minimum: 0, description: "History starts after this sequence, or at the beginning if omitted." })),
    limit: T.Optional(T.Integer({ minimum: 1, maximum: HISTORY_LIMIT, description: `Show at most this many history events (default ${HISTORY_DEFAULT}).` })),
  });
}

export type ListArgs = { view: "units" } | { view: "history"; cursor: number; limit: number };

export function listArgs(args: Record<string, unknown>): ListArgs | null {
  if (args.view !== "history" && (args.cursor !== undefined || args.limit !== undefined)) {
    throw err("INVALID", "cursor and limit require view=history");
  }
  if (args.view === undefined) return null;
  if (args.view === "units") return { view: "units" };
  if (args.view !== "history") throw err("INVALID", "view must be units or history");
  const cursor = args.cursor === undefined ? 0 : args.cursor;
  const limit = args.limit === undefined ? HISTORY_DEFAULT : args.limit;
  if (typeof cursor !== "number" || !Number.isSafeInteger(cursor) || cursor < 0) throw err("INVALID", "cursor must be a nonnegative integer");
  if (typeof limit !== "number" || !Number.isInteger(limit) || limit < 1 || limit > HISTORY_LIMIT) throw err("INVALID", `limit must be an integer from 1 to ${HISTORY_LIMIT}`);
  return { view: "history", cursor, limit };
}

export function readParameters<S>(T: TypeBuilder<S>): S {
  return T.Object({
    target: T.String(),
    view: T.Union([T.Literal("status"), T.Literal("result"), T.Literal("reviews"), T.Literal("events")]),
    task_run_id: T.Optional(T.String({ description: "result/reviews view: a specific earlier task run (default: the latest)" })),
    offset: T.Optional(T.Integer({ minimum: 0, description: "result/reviews view: character offset into the text (default 0); continue with nextOffset until null" })),
    length: T.Optional(T.Integer({ minimum: 1, description: "result/reviews view: at most this many characters (default: as many as fit one reply)" })),
    cursor: T.Optional(T.Integer({ minimum: 0 })),
    limit: T.Optional(T.Integer({ minimum: 1, maximum: 100 })),
  });
}

// -- broker side: argument validation and the file tools' implementations ---

function str(args: Record<string, unknown>, key: string, required: boolean): string | undefined {
  const v = args[key];
  if (v === undefined || v === null) {
    if (required) throw err("INVALID", `${key} is required`);
    return undefined;
  }
  if (typeof v !== "string") throw err("INVALID", `${key} must be a string`);
  if (required && v.length === 0) throw err("INVALID", `${key} must be nonempty`);
  return v;
}

function posInt(args: Record<string, unknown>, key: string, min: number): number | undefined {
  const v = args[key];
  if (v === undefined || v === null) return undefined;
  if (!Number.isInteger(v) || (v as number) < min) throw err("INVALID", `${key} must be an integer >= ${min}`);
  return v as number;
}

function bool(args: Record<string, unknown>, key: string): boolean | undefined {
  const v = args[key];
  if (v === undefined || v === null) return undefined;
  if (typeof v !== "boolean") throw err("INVALID", `${key} must be a boolean`);
  return v;
}

/** Validate and normalize file/shell tool arguments (unknown keys dropped). */
export function validateToolArgs(tool: string, args: Record<string, unknown>): Record<string, unknown> {
  switch (tool) {
    case "read":
      return { path: str(args, "path", true), offset: posInt(args, "offset", 1), limit: posInt(args, "limit", 1) };
    case "ls":
      return { path: str(args, "path", false), limit: posInt(args, "limit", 1) };
    case "find":
      return { pattern: str(args, "pattern", true), path: str(args, "path", false), limit: posInt(args, "limit", 1) };
    case "grep": {
      const out = {
        pattern: str(args, "pattern", true),
        path: str(args, "path", false),
        glob: str(args, "glob", false),
        ignoreCase: bool(args, "ignoreCase"),
        literal: bool(args, "literal"),
        context: posInt(args, "context", 0),
        limit: posInt(args, "limit", 1),
      };
      if (out.literal !== true) {
        try {
          new RegExp(out.pattern!);
        } catch (e) {
          throw err("INVALID", `pattern is not a valid regular expression: ${(e as Error).message}`);
        }
      }
      return out;
    }
    case "write": {
      if (typeof args["content"] !== "string") throw err("INVALID", "content must be a string");
      return { path: str(args, "path", true), content: args["content"] };
    }
    case "edit": {
      const edits = args["edits"];
      if (!Array.isArray(edits) || edits.length === 0) throw err("INVALID", "edits must be a nonempty array of {oldText, newText}");
      return {
        path: str(args, "path", true),
        edits: edits.map((e, i) => {
          const rec = (e ?? {}) as Record<string, unknown>;
          if (typeof rec["oldText"] !== "string" || rec["oldText"].length === 0) throw err("INVALID", `edits[${i}].oldText must be a nonempty string`);
          if (typeof rec["newText"] !== "string") throw err("INVALID", `edits[${i}].newText must be a string`);
          return { oldText: rec["oldText"], newText: rec["newText"] };
        }),
      };
    }
    case "bash": {
      const command = str(args, "command", true)!;
      if (Buffer.byteLength(command, "utf8") > MAX_COMMAND_BYTES) throw err("PAYLOAD_TOO_LARGE", "command exceeds 32KiB");
      const timeout = args["timeout"];
      if (timeout !== undefined && timeout !== null && (typeof timeout !== "number" || !(timeout > 0))) throw err("INVALID", "timeout must be a positive number of seconds");
      return { command, timeout: typeof timeout === "number" ? timeout : undefined };
    }
    default:
      throw err("POLICY_DENIED", `no implementation for tool ${tool}`);
  }
}

export type BackgroundArgs =
  | { action: "spawn"; label: string; command: string; timeoutMs?: number; digest?: string }
  | { action: "wait"; id: string; timeoutMs?: number }
  | { action: "terminate"; id: string }
  | { action: "list"; cursor?: string; limit: number }
  | { action: "read"; id: string; offset: number; limit: number };

const MAX_LABEL_BYTES = 128;
export const MAX_TIMER_MS = 2_147_483_647;
const LIST_PAGE = 20;
const LOG_PAGE_BYTES = 8192;

export function backgroundArgs(args: Record<string, unknown>): BackgroundArgs {
  const fields = (...names: string[]) => {
    for (const key of Object.keys(args)) {
      if ((key !== "action" && !names.includes(key)) || args[key] === null) throw err("INVALID", `unexpected or null field ${key}`);
    }
  };
  const number = (key: string, minimum: number, maximum: number) => {
    const value = posInt(args, key, minimum);
    if (value !== undefined && value > maximum) throw err("INVALID", `${key} exceeds ${maximum}`);
    return value;
  };
  const action = args["action"];
  switch (action) {
    case "spawn": {
      fields("label", "command", "timeout_ms", "digest");
      const digest = str(args, "digest", false);
      if (digest !== undefined && !isDigestSpec(digest)) throw err("INVALID", "digest must be a name or path containing /");
      const label = str(args, "label", true)!;
      if (Buffer.byteLength(label) > MAX_LABEL_BYTES) throw err("INVALID", `label exceeds ${MAX_LABEL_BYTES} bytes`);
      const { command } = validateToolArgs(SHELL_TOOL, args);
      return { action, label, command: command as string, digest, timeoutMs: number("timeout_ms", 1, MAX_TIMER_MS) };
    }
    case "wait":
      fields("id", "timeout_ms");
      return { action, id: str(args, "id", true)!, timeoutMs: number("timeout_ms", 1, MAX_TIMER_MS) };
    case "terminate":
      fields("id");
      return { action, id: str(args, "id", true)! };
    case "list":
      fields("cursor", "limit");
      return { action, cursor: str(args, "cursor", false), limit: number("limit", 1, LIST_PAGE) ?? LIST_PAGE };
    case "read":
      fields("id", "offset", "limit");
      return { action, id: str(args, "id", true)!, offset: number("offset", 0, Number.MAX_SAFE_INTEGER) ?? 0, limit: number("limit", 1, LOG_PAGE_BYTES) ?? LOG_PAGE_BYTES };
    default: throw err("INVALID", "unknown bg_task action");
  }
}

export function bashTimeoutMs(args: Record<string, unknown>): number {
  const seconds = args["timeout"];
  return typeof seconds === "number" ? Math.min(Math.ceil(seconds * 1000), BASH_MAX_TIMEOUT_MS) : BASH_DEFAULT_TIMEOUT_MS;
}

/**
 * Node scripts for file tools, run by the broker's executor for the caller:
 * inside the sandbox view, or on the host, where they reach every path the
 * user can (they check none themselves). They are static: arguments arrive
 * as JSON on stdin, never spliced into source.
 */
const PRELUDE = `const fs=require('fs'),path=require('path');const a=JSON.parse(fs.readFileSync(0,'utf8'));
const track=process.argv[1]==='track-access',cwd=track?process.cwd():null;
const observe=(p,st)=>{try{const real=fs.realpathSync.native(p),dir=st.isDirectory()?real:path.dirname(real);
const parent=fs.statSync(dir,{bigint:true}),current=fs.statSync(real,{bigint:true});
if(current.ino===st.ino&&current.dev===st.dev&&current.birthtimeNs===st.birthtimeNs)return {real,receipt:JSON.stringify({cwd,path:dir,dev:String(parent.dev),ino:String(parent.ino),birth:String(parent.birthtimeNs)})}}catch{}};
const report=(initial,p,st)=>{if(!initial)return;const final=observe(p,st);if(final&&initial.real===final.real&&initial.receipt===final.receipt)try{fs.writeSync(3,initial.receipt)}catch{}};
const useFile=(p,flag,fn)=>{if(!track)return fn(p);const fd=fs.openSync(p,flag);try{const st=fs.fstatSync(fd,{bigint:true}),initial=observe(p,st),value=fn(fd);
if(process.platform==='linux')report(initial,'/proc/self/fd/'+fd,st);else if(st.nlink===1n&&fs.fstatSync(fd,{bigint:true}).nlink===1n)report(initial,p,st);return value}finally{fs.closeSync(fd)}};
let rootAccess;const useDir=(p)=>{if(!track)return p;try{const st=fs.statSync(p,{bigint:true}),initial=observe(p,st);process.chdir(p);rootAccess={initial,st};return '.'}catch{return p}};
const entries=(d)=>{const es=fs.readdirSync(d,{withFileTypes:true});if(rootAccess&&d==='.'){report(rootAccess.initial,'.',rootAccess.st);rootAccess=undefined}return es};
const fail=(m)=>{process.stderr.write(m+'\\n');process.exit(1)};
const matcher=(g)=>(${pathMatcher.toString()})(g,path.basename);
const walk=function*(root){const st=[root];while(st.length){const d=st.pop();let es;try{es=entries(d)}catch{continue}es.sort((x,y)=>x.name<y.name?1:-1);for(const e of es){const p=path.join(d,e.name);if(e.isDirectory()){if(e.name==='.git'||e.name==='node_modules')continue;yield {p,dir:true};st.push(p)}else yield {p,dir:false}}}};
`;

const APPLY_EDITS = `const spans=[];
a.edits.forEach((e,i)=>{const at=s.indexOf(e.oldText);if(at<0)fail('edits['+i+'].oldText not found in '+a.path);
if(s.indexOf(e.oldText,at+1)>=0)fail('edits['+i+'].oldText occurs more than once in '+a.path+'; add context to make it unique');
spans.push({start:at,end:at+e.oldText.length,text:e.newText,i})});
spans.sort((x,y)=>x.start-y.start);for(let k=1;k<spans.length;k++)if(spans[k].start<spans[k-1].end)fail('edits['+spans[k-1].i+'] and edits['+spans[k].i+'] overlap in '+a.path);
let out='',pos=0;for(const sp of spans){out+=s.slice(pos,sp.start)+sp.text;pos=sp.end}out+=s.slice(pos);`;

// Unlike ordinary host writers, review file tools may only mutate the copy. Descend one directory
// at a time and check the open file before truncating: a hard link can also alias a candidate file.
const REVIEW_FILE = `${PRELUDE}
const root=process.argv[1],rel=path.relative(root,path.resolve(a.path)),parts=rel.split(path.sep),leaf=parts.pop();
const deny=()=>fail('write or edit outside the review copy or through a link is forbidden');
if(!leaf||leaf==='..'||parts.includes('..')||fs.realpathSync.native('.')!==root)deny();
let parent=root;
for(const part of parts){
  if(process.argv[2]==='write'&&!fs.existsSync(part))fs.mkdirSync(part);
  if(!fs.lstatSync(part).isDirectory())deny();
  process.chdir(part);parent=path.join(parent,part);
  if(fs.realpathSync.native('.')!==parent)deny();
}
const c=fs.constants,fd=fs.openSync(leaf,c.O_NOFOLLOW|c.O_NONBLOCK|(process.argv[2]==='write'?c.O_CREAT|c.O_WRONLY:c.O_RDWR));
const st=fs.fstatSync(fd);if(!st.isFile()||st.nlink!==1)deny();
const save=text=>{fs.ftruncateSync(fd);const bytes=Buffer.from(text);let pos=0;
while(pos<bytes.length)pos+=fs.writeSync(fd,bytes,pos,bytes.length-pos,pos);fs.closeSync(fd)};
`;

export const REVIEW_FILE_SCRIPTS = {
  write: `${REVIEW_FILE}save(a.content);process.stdout.write('Wrote '+Buffer.byteLength(a.content)+' bytes to '+a.path);`,
  edit: `${REVIEW_FILE}const s=fs.readFileSync(fd,'utf8');${APPLY_EDITS}save(out);process.stdout.write('Applied '+spans.length+' edit(s) to '+a.path);`,
};

export const TOOL_SCRIPTS: Record<string, string> = {
  read: `${PRELUDE}const s=useFile(a.path,'r',f=>fs.readFileSync(f,'utf8'));const L=s.split('\\n');const start=a.offset||1;const limit=a.limit||${READ_DEFAULT_LINES};
if(start>L.length&&L.length>0)fail('offset '+start+' is beyond the end of the file ('+L.length+' lines)');
const out=[];let bytes=0,i=start-1;for(;i<L.length&&out.length<limit;i++){const b=Buffer.byteLength(L[i])+1;if(bytes+b>${READ_MAX_BYTES}&&out.length>0)break;out.push(L[i]);bytes+=b}
let text=out.join('\\n');if(i<L.length)text+='\\n\\n[Showing lines '+start+'-'+i+' of '+L.length+(bytes>=${READ_MAX_BYTES}?' (byte limit)':'')+'. Use offset='+(i+1)+' to continue.]';
process.stdout.write(text);`,
  ls: `${PRELUDE}const d=useDir(a.path||'.');const lim=a.limit||500;const es=entries(d).map(e=>e.isDirectory()?e.name+'/':e.name).sort();
process.stdout.write(es.slice(0,lim).join('\\n')+(es.length>lim?'\\n['+(es.length-lim)+' more entries]':''));`,
  find: `${PRELUDE}const shown=a.path||'.',root=useDir(shown);const lim=a.limit||1000;const m=matcher(a.pattern);const out=[];
for(const e of walk(root)){const rel=path.relative(root,e.p);if(m(rel)){out.push(path.join(shown,rel)+(e.dir?'/':''));if(out.length>=lim)break}}
process.stdout.write(out.length?out.join('\\n'):'No files found matching pattern');`,
  grep: `${PRELUDE}const esc=(t)=>t.replace(/[.*+?^\${}()|[\\]\\\\]/g,'\\\\$&');const re=new RegExp(a.literal?esc(a.pattern):a.pattern,a.ignoreCase?'i':'');
const lim=a.limit||100;const ctx=a.context||0;const shown=a.path||'.';const single=fs.statSync(shown).isFile(),root=single?shown:useDir(shown);const gm=a.glob&&!single?matcher(a.glob):null;const out=[];let n=0;
const files=single?[root]:[...walk(root)].filter(e=>!e.dir).map(e=>e.p);
for(const f of files){if(n>=lim)break;if(gm&&!gm(path.relative(root,f)))continue;const label=single?shown:path.join(shown,path.relative(root,f));let b;try{b=single?useFile(f,'r',v=>fs.readFileSync(v)):fs.readFileSync(f)}catch{continue}if(b.subarray(0,8192).includes(0))continue;
const L=b.toString('utf8').split('\\n');for(let i=0;i<L.length&&n<lim;i++){if(!re.test(L[i]))continue;n++;
for(let j=Math.max(0,i-ctx);j<i;j++)out.push(label+'-'+(j+1)+'-'+L[j].slice(0,500));out.push(label+':'+(i+1)+':'+L[i].slice(0,500));
for(let j=i+1;j<=Math.min(L.length-1,i+ctx);j++)out.push(label+'-'+(j+1)+'-'+L[j].slice(0,500))}}
process.stdout.write(out.length?out.join('\\n')+(n>=lim?'\\n[match limit '+lim+' reached]':''):'No matches found');`,
  write: `${PRELUDE}fs.mkdirSync(path.dirname(a.path),{recursive:true});useFile(a.path,'w',f=>fs.writeFileSync(f,a.content));
process.stdout.write('Wrote '+Buffer.byteLength(a.content)+' bytes to '+a.path);`,
  edit: `${PRELUDE}const s=fs.readFileSync(a.path,'utf8');${APPLY_EDITS}useFile(a.path,'w',f=>fs.writeFileSync(f,out));
process.stdout.write('Applied '+spans.length+' edit(s) to '+a.path);`,
};
