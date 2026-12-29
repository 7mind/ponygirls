/**
 * ponygirls-subagents — governing pi extension entry.
 *
 * Thin registration over the Supervisor: seven core tools plus manage_gate,
 * one /agents command/inspector, and boundary event wiring. All policy,
 * scheduling, journaling, brokering, and gate logic lives in the supervisor
 * and its collaborators; this file only binds sessions to supervisors.
 */

import { Type, type TSchema } from "typebox";
import type { ExtensionAPI, ExtensionContext } from "@earendil-works/pi-coding-agent";
import { defineTool } from "@earendil-works/pi-coding-agent";
import { BORDER_ORDER, CustomViewToggle, PONY_ENTER, PONY_ORDER, ScopedSettingsView, borderBadge, borderBadgeCompact, completeArgument, providePonyEntry } from "@ponygirls/pi-ui";
import { CAPACITY_SESSION_SETTING, CAPACITY_SETTINGS_TITLE, CapacityPreferences, capacityPreferenceFiles, capacitySettingsController, resolveCapacityLimits } from "./src/capacity-settings.ts";
import { FileJournalArchive, FileRunStore } from "./src/store.ts";
import { profileIds } from "../model-ids.ts";
import { AgentReferences, type ReadArgs } from "./src/references.ts";
import { ProfileGates } from "./src/gate-stats.ts";
import { STATS_ARG, statsCount } from "./src/gate-stats-view.ts";
import { hostChildContext, type ChildContextContributor } from "../child-context/contract.ts";
import { HISTORY_CHANNEL, type HistoryRequest } from "./src/history.ts";
import { RUNS_CHANNEL, type RunRequest } from "./src/runs.ts";
import { CUSTOM_NOTICE, NoticeDelivery, type NoticeSink } from "./src/notice-delivery.ts";
import { renderNotice, renderSpawnCall, renderSpawnResult } from "./src/render.ts";
import { Supervisor, TOOL_RESULT_MAX, type AgentView, type CallerId } from "./src/supervisor.ts";
import type { PromptCacheRequest } from "./src/cache-window.ts";
import { requestPromptCachePreference } from "../prompt-cache-preference.ts";
import type { GateSpecInput, ReviewSpecInput } from "./src/gate.ts";
import { err } from "./src/errors.ts";
import { instructionsFromPromptOptions, parseSelection } from "./src/instructions.ts";
import { backgroundTaskPolicy } from "./src/background.ts";
import { SCHEDULER_LIMIT_KEYS, LEGACY_CHECK_CEILING_MS, defaultSupervisorPolicy, validateAllowedTools, validateDefaultToolSets, validateToolSets, validateSchedulerLimits, validateWorktreeRoot, type SupervisorPolicy } from "./src/policy.ts";
import { DEFAULT_LIMITS, type SchedulerLimits } from "./src/scheduler.ts";
import { BackendRegistry, registerBackendHost } from "./src/backends.ts";
import { GoverningModels } from "./src/parent-models.ts";
import { parentAgentDir, readParentCompaction } from "./src/parent-compaction.ts";
import { snapshotGoverningHandles, type PinnedGoverningHandle } from "./src/governing-runtime.ts";
import { prepareThroughEventBus } from "./src/delegated-call.ts";
import { MAX_TIMER_MS, DELEGATION_GUIDELINES, LIST_GUIDELINE, listArgs, listParameters, gateParameters, notifyParameter, readParameters, reviewParameters, spawnParameters, toolSetDescription, waitParameters } from "./src/tools.ts";
import type { InstructionSet, Isolation, Notify, ResolvedModel } from "./src/types.ts";
import { AgentsScreen, BADGE_GLYPH, agentPaneRows, agentsBadge, agentsOverview, fileSessionReader, renderHeadless, sanitizeDisplay, widgetLine, type InspectorAction } from "./src/ui.ts";
import { themeStyle } from "./src/display.ts";
import { randomUUID } from "node:crypto";
import { existsSync, readFileSync } from "node:fs";
import { homedir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

/** Widget key of the border badge; its place on the border is BORDER_ORDER.agents. */
const STATUS_KEY = "agents";
const SETTINGS_ARG = "settings";
const GATE_CONTROL_TOOL = "manage_gate";
/** How often an open /agents screen re-reads state and transcripts. */
const SCREEN_POLL_MS = 500;
const STATUS_THROTTLE_MS = 250;
export const RELOAD_HANDOFF_TIMEOUT_MS = 30_000;
const WORKER_PATH = join(dirname(fileURLToPath(import.meta.url)), "src", "worker.ts");

function agentBaseDir(): string {
  return process.env["PI_CODING_AGENT_DIR"] ?? join(homedir(), ".pi", "agent");
}

/** What the user-owned policy file configures: root authority and admission capacity. */
export interface LoadedPolicy {
  policy: SupervisorPolicy;
  schedulerLimits: SchedulerLimits;
  schedulerOverrides: Readonly<Partial<SchedulerLimits>>;
}

/**
 * Root authority and scheduler limits from the user-owned policy file. A
 * present but invalid file is an error, never a silent fallback to defaults.
 */
export function loadPolicy(): LoadedPolicy {
  const policy = defaultSupervisorPolicy();
  const path = join(agentBaseDir(), "subagents-policy.json");
  if (!existsSync(path)) return { policy, schedulerLimits: { ...DEFAULT_LIMITS }, schedulerOverrides: {} };
  let raw: Partial<SupervisorPolicy> & Partial<Record<keyof SchedulerLimits, unknown>>;
  try {
    raw = JSON.parse(readFileSync(path, "utf8")) as Partial<SupervisorPolicy> & Partial<Record<keyof SchedulerLimits, unknown>>;
  } catch (e) {
    throw new Error(`POLICY_DENIED: ${path} is not valid JSON: ${(e as Error).message}`);
  }
  if (Array.isArray(raw.repos)) {
    policy.repos = raw.repos.filter((r) => typeof r?.repoId === "string" && typeof r?.checkoutPath === "string").map((r) => ({
      repoId: r.repoId,
      checkoutPath: r.checkoutPath,
      readRoots: Array.isArray(r.readRoots) ? r.readRoots.filter((x): x is string => typeof x === "string") : [r.checkoutPath],
      allowWriters: r.allowWriters === true,
    }));
  }
  if (typeof raw.maxDepth === "number") policy.maxDepth = Math.min(2, Math.max(1, Math.floor(raw.maxDepth)));
  if (raw.nesting === true && policy.maxDepth >= 2) policy.nesting = true;
  if (raw.gateOnPassedAllowed !== undefined) {
    if (typeof raw.gateOnPassedAllowed !== "boolean") throw new Error(`POLICY_DENIED: ${path}: gateOnPassedAllowed must be a boolean`);
    policy.gateOnPassedAllowed = raw.gateOnPassedAllowed;
  }
  if (typeof raw.gateBypassAllowed === "boolean") policy.gateBypassAllowed = raw.gateBypassAllowed;
  if (raw.gateMaxRoundsCeiling === null || typeof raw.gateMaxRoundsCeiling === "number") {
    policy.gateMaxRoundsCeiling = raw.gateMaxRoundsCeiling;
  }
  const ceiling = raw.gateCheckTimeoutCeilingMs;
  if (ceiling !== undefined) {
    if (!Number.isInteger(ceiling) || ceiling < 1 || ceiling > MAX_TIMER_MS) {
      throw new Error(`POLICY_DENIED: ${path}: gateCheckTimeoutCeilingMs must be an integer in 1..${MAX_TIMER_MS}`);
    }
    policy.gateCheckTimeoutCeilingMs = ceiling;
  }
  // Explicit null opts out of the model allowlist: every model may be
  // assigned (availability/credentials still fail naturally at launch).
  // Absent (or any other shape) keeps the default: explicit model overrides
  // are denied, children inherit their owner's model.
  if (typeof raw.workspaceOwnerCheckoutAllowed === "boolean") policy.workspaceOwnerCheckoutAllowed = raw.workspaceOwnerCheckoutAllowed;
  if (raw.allowedModels === null) policy.allowedModels = null;
  else if (Array.isArray(raw.allowedModels)) {
    policy.allowedModels = raw.allowedModels.filter((m) => typeof m?.provider === "string" && typeof m?.id === "string");
  }
  if (raw.latestModelsOnly !== undefined) {
    if (typeof raw.latestModelsOnly !== "boolean") throw new Error(`POLICY_DENIED: ${path}: latestModelsOnly must be a boolean`);
    policy.latestModelsOnly = raw.latestModelsOnly;
  }
  // Generic external allowlist: malformed lists/patterns fail visibly, never
  // silently discarded (empty default = no external delegation).
  if (raw.allowedTools === undefined) {
    policy.allowedTools = [];
  } else {
    policy.allowedTools = validateAllowedTools(raw.allowedTools);
  }
  // Pooled writer-worktree root: absent/null keeps the default home layout;
  // a present value must be an absolute path (relative/empty/NUL rejected
  // visibly, never a silent home fallback).
  policy.worktreeRoot = validateWorktreeRoot(raw.worktreeRoot);
  policy.toolSets = validateToolSets(raw.toolSets);
  policy.defaultToolSets = validateDefaultToolSets(raw.defaultToolSets, policy.toolSets);
  policy.backgroundTasks = backgroundTaskPolicy(raw.backgroundTasks);
  const schedulerLimits = validateSchedulerLimits(raw);
  const schedulerOverrides = Object.fromEntries(SCHEDULER_LIMIT_KEYS.filter(key => raw[key] !== undefined).map(key => [key, schedulerLimits[key]]));
  policy.revision += 1;
  return { policy, schedulerLimits, schedulerOverrides };
}

function policyFingerprint({ policy, schedulerLimits }: LoadedPolicy): string {
  return JSON.stringify({ policy, schedulerLimits });
}

interface SessionBinding {
  sessionId: string;
  rootDir: string;
  supervisor: Supervisor;
  refs: AgentReferences;
  /** Latest governing tool context (live getters, revoked on reload/replacement). */
  governingBaseCtx: object | null;
  /** Binding active until session shutdown (revokes external dispatch). */
  governingActive: boolean;
  historyAbort: AbortController;
  childContext: () => ChildContextContributor | undefined;
  /** Parent-provider registry remains usable during a bounded reload handoff. */
  providerActive: boolean;
  model: ResolvedModel | null;
  modelRegistry: ExtensionContext["modelRegistry"];
  backends: BackendRegistry;
  /** The governing session's working directory (host-isolated children start here). */
  cwd: string;
  /** Whether the governing session trusts its project, as its context said at the latest attachment or governing call. */
  projectTrusted: boolean;
  /** Skills and context files pi loaded for the current run (what children can receive). */
  instructions: InstructionSet | null;
  /** The start of the governing model's latest provider request; null before any. */
  lastCacheRequest: PromptCacheRequest | null;
  workerCacheRetention: (provider: string) => ReturnType<typeof requestPromptCachePreference>;
  notices: NoticeDelivery;
  ui: ExtensionContext["ui"] | null;
  statusTimer: ReturnType<typeof setTimeout> | null;
  currentCtx: ExtensionContext | null;
  pane: CustomViewToggle;
  prepareDelegatedCall: (call: Parameters<typeof prepareThroughEventBus>[1]) => ReturnType<typeof prepareThroughEventBus>;
  onSupervisorChange: () => void;
  handoffTimer: ReturnType<typeof setTimeout> | null;
  finishHandoff: (() => void) | null;
  policyFingerprint: string;
  policySchedulerOverrides: Readonly<Partial<SchedulerLimits>>;
  retiring: Promise<void> | null;
}

interface ProcessRuntimeState {
  bindings: Map<string, SessionBinding>;
}

const PROCESS_RUNTIME = Symbol.for("ponygirls.subagents.process-runtime.v1");

function processRuntime(): ProcessRuntimeState {
  const root = globalThis as typeof globalThis & Record<symbol, ProcessRuntimeState | undefined>;
  return root[PROCESS_RUNTIME] ??= { bindings: new Map() };
}

type ToolText = { content: Array<{ type: "text"; text: string }>; details: Record<string, never>; isError?: true };

function ok(value: unknown): ToolText {
  return { content: [{ type: "text", text: JSON.stringify(value).slice(0, TOOL_RESULT_MAX) }], details: {} };
}

function failed(e: unknown): ToolText {
  const code = (e as { code?: string }).code;
  const message = (e as Error).message ?? String(e);
  return { content: [{ type: "text", text: code && !message.startsWith(code) ? `${code}: ${message}` : message }], details: {}, isError: true };
}

/** Publish (or clear) the bottom-left badge; a click opens /agents. */
function publishBadge(ui: ExtensionContext["ui"] | null, views: AgentView[] | null, open: () => void): void {
  if (!ui) return;
  if (views === null) {
    ui.setWidget(STATUS_KEY, undefined);
    return;
  }
  const badge = agentsBadge(views);
  ui.setWidget(
    STATUS_KEY,
    // Styled with the theme at each render, so a theme switch restyles the badge.
    (_tui, theme) => ({
      render: (width) => [borderBadge(theme, badge, width)],
      renderCompact: (width) => borderBadgeCompact(theme, badge, width),
      invalidate: () => {},
      handleMouse: (event) => {
        if (event.type !== "click" || event.button !== "left") return undefined;
        open();
        return { handled: true };
      },
    }),
    { placement: "borderBottomLeft", order: BORDER_ORDER.agents },
  );
}

export default function (pi: ExtensionAPI): void {
  if (typeof pi.enqueueMessage !== "function") throw new Error("UNSUPPORTED_SDK: subagent notices require this flake's retained-ingress Pi patch");
  const backends = new BackendRegistry();
  const stopBackendHost = registerBackendHost(pi.events, backends);
  const bindings = new Map<string, SessionBinding>();
  const gates = new ProfileGates(new FileJournalArchive(join(agentBaseDir(), "subagents")));
  const durableBindings = processRuntime().bindings;
  // Registration precedes session_start. Keep policy errors visible through the usual session and tool paths.
  let registered: LoadedPolicy | Error;
  try {
    registered = loadPolicy();
  } catch (e) {
    registered = e instanceof Error ? e : new Error(String(e));
    registered.message += ". Correct subagents-policy.json, then reload Pi with /reload.";
  }
  const checkCeiling = registered instanceof Error ? LEGACY_CHECK_CEILING_MS : registered.policy.gateCheckTimeoutCeilingMs;
  const fingerprint = registered instanceof Error ? null : policyFingerprint(registered);
  const capacityPreferences = new CapacityPreferences(agentBaseDir(), capacityPreferenceFiles, record => pi.appendEntry(CAPACITY_SESSION_SETTING, record));
  let settingsView = new ScopedSettingsView("fullscreen");
  let currentBinding: SessionBinding | null = null;
  pi.events.on(RUNS_CHANNEL, value => {
    const request = value as Partial<RunRequest> | null;
    const binding = currentBinding;
    if (!binding || !request || typeof request.respond !== "function" || request.rootSessionId !== binding.sessionId) return;
    const active = () => {
      if (currentBinding !== binding || !binding.governingActive) return false;
      try { return binding.currentCtx?.sessionManager.getSessionId() === binding.sessionId; }
      catch (error) {
        if (error instanceof Error && error.message.includes("This extension ctx is stale")) return false;
        throw error;
      }
    };
    if (active() && typeof binding.supervisor.runs === "function") request.respond(binding.supervisor.runs("governor", binding.historyAbort.signal, active));
  });
  let contextHost: ReturnType<typeof hostChildContext> | undefined;
  pi.events.on(HISTORY_CHANNEL, (value) => {
    const request = value as Partial<HistoryRequest> | null;
    const binding = currentBinding;
    if (!request || typeof request.respond !== "function" || !binding || !binding.governingActive) return;
    if (request.rootSessionId !== binding.sessionId || binding.currentCtx?.sessionManager.getSessionId() !== binding.sessionId) return;
    request.respond(binding.supervisor.historyFeed("governor", binding.historyAbort.signal));
  });

  function refreshStatus(binding: SessionBinding): void {
    if (binding.statusTimer) return;
    binding.statusTimer = setTimeout(() => {
      binding.statusTimer = null;
      const views = binding.supervisor.list("user");
      const ctx = binding.currentCtx;
      const pane = binding.pane;
      publishBadge(binding.ui, views.length > 0 ? views : null, () => {
        if (ctx && bindings.get(binding.sessionId) === binding && binding.pane === pane) {
          void openAgents(undefined, ctx, "toggle").catch((error: unknown) => ctx.ui.notify(`/agents: ${String(error)}`, "error"));
        }
      });
    }, STATUS_THROTTLE_MS);
  }

  function noticeSink(ctx: ExtensionContext): NoticeSink {
    const sessionId = ctx.sessionManager.getSessionId();
    return {
      submit: (message) => {
        if (currentBinding?.sessionId !== sessionId || ctx.sessionManager.getSessionId() !== sessionId) throw new Error("STALE_GENERATION: governing session changed");
        pi.enqueueMessage(message, { triggerTurn: true, deliverAs: "steer" });
      },
      error: (error) => ctx.ui.notify(`subagents: notice delivery failed: ${String(error)}`, "error"),
    };
  }

  function attach(binding: SessionBinding, ctx: ExtensionContext): SessionBinding {
    if (!(binding.historyAbort instanceof AbortController) || typeof binding.supervisor.historyFeed !== "function") {
      throw new Error("UPGRADE_RESTART_REQUIRED: retained subagent runtime predates the history bridge; restart Pi before using the upgraded extension");
    }
    if (binding.retiring) throw new Error("NOT_RUNNING: detached supervisor retirement is still in progress");
    // A pre-upgrade live supervisor keeps its workers and may still issue UUIDs until restart.
    // Its governing calls receive native IDs just like this version's.
    binding.refs ??= new AgentReferences(profileIds(parentAgentDir(), binding.sessionId));
    if (binding.handoffTimer) clearTimeout(binding.handoffTimer);
    binding.handoffTimer = null;
    const finishHandoff = binding.finishHandoff;
    binding.finishHandoff = null;
    binding.supervisor.refreshBackendAuthority();
    binding.backends = backends;
    binding.modelRegistry = ctx.modelRegistry;
    binding.cwd = ctx.cwd;
    binding.projectTrusted = ctx.isProjectTrusted();
    binding.ui = ctx.ui;
    binding.currentCtx = ctx;
    binding.pane = new CustomViewToggle();
    binding.historyAbort.abort();
    binding.historyAbort = new AbortController();
    currentBinding = binding;
    binding.governingActive = true;
    binding.providerActive = true;
    const scope = { rootSessionId: binding.sessionId, cwd: ctx.cwd };
    const active = () => binding === currentBinding && binding.governingActive && binding.currentCtx?.sessionManager.getSessionId() === scope.rootSessionId && binding.currentCtx.cwd === scope.cwd;
    contextHost?.close();
    const supervisor = binding.supervisor;
    const hasSnapshot = typeof supervisor.childContextSnapshot === "function";
    const hasChildHooks = hasSnapshot || ("childContextEvidence" in supervisor && typeof supervisor.childContextEvidence === "function");
    contextHost = hasChildHooks ? hostChildContext(pi.events, id => hasSnapshot && active() ? supervisor.childContextSnapshot(id) : undefined) : undefined;
    binding.childContext = () => active() ? contextHost?.current() : undefined;
    contextHost?.attach(scope);
    binding.prepareDelegatedCall = (call) => prepareThroughEventBus(pi.events, call);
    binding.workerCacheRetention = (provider) => {
      const current = binding.currentCtx;
      if (current === null || !active()) return undefined;
      return requestPromptCachePreference(pi.events, provider, current);
    };
    finishHandoff?.();
    binding.onSupervisorChange = () => {
      if (!binding.governingActive) return;
      refreshStatus(binding);
      const failure = binding.supervisor.storageFailure;
      if (failure !== null) binding.notices.storageFailed(failure.message);
      binding.notices.changed();
    };
    binding.notices.attach(noticeSink(ctx));
    bindings.set(binding.sessionId, binding);
    binding.onSupervisorChange();
    if (typeof binding.supervisor.runs === "function") {
      try { pi.events.emit(`${RUNS_CHANNEL}:ready`, { rootSessionId: binding.sessionId }); }
      catch (error) { console.error("subagents: run feed discovery failed:", error); }
    }
    return binding;
  }

  function finishDetachedHandoff(binding: SessionBinding): void {
    if (binding.handoffTimer) clearTimeout(binding.handoffTimer);
    binding.handoffTimer = null;
    const finish = binding.finishHandoff;
    binding.finishHandoff = null;
    finish?.();
  }

  function retireDetachedBinding(binding: SessionBinding): void {
    if (binding.retiring) return;
    binding.historyAbort.abort();
    binding.providerActive = false;
    binding.prepareDelegatedCall = async () => { throw new Error("STALE_GENERATION: extension runtime did not reattach"); };
    finishDetachedHandoff(binding);
    binding.notices.dispose();
    const retirement = binding.supervisor.shutdown();
    binding.retiring = retirement;
    void retirement.then(() => {
      if (durableBindings.get(binding.rootDir) === binding) durableBindings.delete(binding.rootDir);
      binding.retiring = null;
    }, (error) => {
      console.error(`subagents: failed to retire detached root ${binding.sessionId}:`, error);
    });
  }

  function beginReloadHandoff(binding: SessionBinding): void {
    const ready = new Promise<void>((resolve) => { binding.finishHandoff = resolve; });
    binding.prepareDelegatedCall = (call) => ready.then(async () => {
      const prepared = binding.prepareDelegatedCall(call);
      return prepared === null ? call.args : await prepared;
    });
    binding.handoffTimer = setTimeout(() => {
      if (binding.governingActive) return;
      retireDetachedBinding(binding);
    }, RELOAD_HANDOFF_TIMEOUT_MS);
    binding.handoffTimer.unref?.();
  }

  function retainedBinding(rootDir: string): SessionBinding | undefined {
    const binding = durableBindings.get(rootDir);
    // The old extension checked its own policy at shutdown. Recheck with the incoming contract before attach.
    if (binding && binding.historyAbort instanceof AbortController && binding.policyFingerprint !== fingerprint) {
      retireDetachedBinding(binding);
    }
    return binding;
  }

  /** The session's supervisor; throws (no fallback) when the root store cannot be opened. */
  function bindingFor(ctx: ExtensionContext): SessionBinding {
    const sessionId = ctx.sessionManager.getSessionId();
    if (!sessionId) throw new Error("INVALID: subagents need a session id");
    const existing = bindings.get(sessionId);
    if (existing) {
      existing.ui = ctx.ui;
      existing.currentCtx = ctx;
      return existing;
    }
    const rootDir = join(agentBaseDir(), "subagents", sessionId);
    const durable = retainedBinding(rootDir);
    if (registered instanceof Error) throw registered;
    const loaded = loadPolicy();
    if (policyFingerprint(loaded) !== fingerprint) throw new Error("POLICY_DENIED: subagent policy changed after registration; reload Pi");
    if (durable) {
      attach(durable, ctx);
      if (typeof durable.supervisor.setSchedulerLimits !== "function") return durable;
      let schedulerLimits: SchedulerLimits;
      try {
        schedulerLimits = resolveCapacityLimits(capacityPreferences.snapshot(ctx, durable.policySchedulerOverrides), "effective");
      } catch (error) {
        // Bad preferences must not strand a retained tree in reload handoff.
        ctx.ui.notify(`Subagent capacity preferences not applied; keeping live limits: ${String(error)}`, "warning");
        return durable;
      }
      durable.supervisor.setSchedulerLimits(schedulerLimits);
      return durable;
    }
    const { policy, schedulerOverrides } = loaded;
    const schedulerLimits = resolveCapacityLimits(capacityPreferences.snapshot(ctx, schedulerOverrides), "effective");
    const sdkRoot = process.env["PI_SUBAGENTS_SDK_ROOT"];
    if (!sdkRoot) throw new Error("SANDBOX_UNAVAILABLE: PI_SUBAGENTS_SDK_ROOT is not set; workers cannot load the pi SDK");
    const store = new FileRunStore(rootDir, sessionId);
    // Where Pi itself reads settings.json and the compaction extension its defaults file.
    const agentDir = parentAgentDir();
    const binding: SessionBinding = {
      refs: new AgentReferences(profileIds(agentDir, sessionId)),
      sessionId, rootDir, supervisor: null as unknown as Supervisor, model: null, modelRegistry: ctx.modelRegistry, backends, cwd: ctx.cwd, instructions: null,
      lastCacheRequest: null,
      workerCacheRetention: () => undefined,
      projectTrusted: ctx.isProjectTrusted(),
      ui: ctx.ui, statusTimer: null, currentCtx: ctx, pane: new CustomViewToggle(), governingBaseCtx: null, governingActive: true, providerActive: true,
      prepareDelegatedCall: (call) => prepareThroughEventBus(pi.events, call),
      onSupervisorChange: () => {}, handoffTimer: null, finishHandoff: null,
      childContext: () => undefined, policyFingerprint: policyFingerprint(loaded),
      policySchedulerOverrides: schedulerOverrides, retiring: null, historyAbort: new AbortController(),
      // Start at the journal end: history from an earlier attachment is not redelivered.
      notices: new NoticeDelivery(
        { noticesSince: (cursor, limit, flushHeld) => binding.supervisor.noticesSince(cursor, limit, flushHeld) },
        noticeSink(ctx),
        store.durableSeq(),
      ),
    };
    binding.supervisor = new Supervisor({
      rootId: sessionId,
      refs: binding.refs,
      rootDir,
      store,
      onPassedPolicy: () => loadPolicy().policy,
      policy,
      schedulerLimits,
      governor: () => ({ model: binding.model, cwd: binding.cwd, instructions: binding.instructions }),
      backends: () => binding.backends,
      availableModels: () => binding.modelRegistry.getAvailable(),
      parentModels: new GoverningModels(() => {
        if (!binding.providerActive) throw new Error("STALE_GENERATION: governing model registry is no longer active");
        return binding.modelRegistry;
      }),
      // Each worker launch reads the governing session's compaction settings for the worker's model.
      workerCompaction: (model) => readParentCompaction({ cwd: binding.cwd, agentDir, projectTrusted: binding.projectTrusted }, model),
      // Each worker launch is told the governing session's trust in its project as last recorded here.
      workerProjectTrusted: () => binding.projectTrusted,
      // Pi reads the retention of this process's cache entries from its environment.
      cacheRetention: process.env["PI_CACHE_RETENTION"],
      workerCacheRetention: (provider) => binding.workerCacheRetention(provider),
      governorCacheRequest: () => binding.lastCacheRequest,
      governingRegistry: () => {
        if (!binding.governingActive || !binding.governingBaseCtx) return null;
        const base = binding.governingBaseCtx;
        // liveness check: revoked on reload/replacement (assertActive throws)
        try {
          const probe = (base as { tools?: unknown }).tools;
          if (!Array.isArray(probe)) return null;
        } catch {
          return null;
        }
        return {
          isActive: () => {
            if (!binding.governingActive) return false;
            try {
              void (binding.governingBaseCtx as { tools?: unknown })?.tools;
              // Touch a getter that asserts (cwd) to detect staleMessage.
              void (binding.governingBaseCtx as { cwd?: unknown })?.cwd;
              return true;
            } catch {
              return false;
            }
          },
          listHandles: () => snapshotGoverningHandles(binding.governingBaseCtx),
          getHandle: (name: string) => snapshotGoverningHandles(binding.governingBaseCtx).find((h) => h.name === name),
          baseCtx: () => binding.governingBaseCtx,
        };
      },
      prepareDelegatedCall: (call) => binding.prepareDelegatedCall(call),
      workerPath: WORKER_PATH,
      sdkRoot,
      deterministic: false,
      hostAgentDir: agentBaseDir(),
      childContext: () => binding.childContext(),
      onChange: () => binding.onSupervisorChange(),
    });
    durableBindings.set(rootDir, binding);
    attach(binding, ctx);
    // Runs left unfinished by a previous process settle before any new
    // command is accepted (recover() holds the controller chain).
    if (binding.supervisor.needsRecovery) {
      void binding.supervisor.recover().then(
        (report) => ctx.ui.notify(`subagents: recovered root (settled ${report.settled.length}, quarantined ${report.quarantined.length}, queued ${report.requeued.length})`, "info"),
        (e: Error) => ctx.ui.notify(`subagents: recovery failed: ${e.message}`, "error"),
      );
    }
    return binding;
  }

  function currentModel(ctx: ExtensionContext): ResolvedModel | null {
    return ctx.model ? { provider: ctx.model.provider, id: ctx.model.id, thinkingLevel: pi.getThinkingLevel() } : null;
  }

  /** Bind and record the governing model children inherit at this call. */
  function governing(ctx: ExtensionContext): SessionBinding {
    const binding = bindingFor(ctx);
    binding.model = currentModel(ctx);
    binding.projectTrusted = ctx.isProjectTrusted();
    if (binding.modelRegistry !== ctx.modelRegistry) binding.supervisor.refreshBackendAuthority();
    binding.backends = backends;
    binding.modelRegistry = ctx.modelRegistry;
    // Capture the live tool context for external delegation (prototype-
    // preserved scoped contexts keep getters/revocation; spawn return is NOT
    // inactivity — dispatch uses broker-owned IDs/signals after return).
    // ExtensionToolContext extends ExtensionContext with tools/executeTool.
    binding.governingBaseCtx = ctx as unknown as object;
    return binding;
  }

  const caller: CallerId = "governor";

  /**
   * manage_gate acts on a gated or reviewed run and on nothing else, so it is declared to the model from the
   * session's first such run on: by the call that starts one, and when a session whose store holds one is opened.
   * Nothing withdraws it.
   */
  const declareGateControls = (): void => {
    const active = pi.getActiveTools();
    if (!active.includes(GATE_CONTROL_TOOL)) pi.setActiveTools([...active, GATE_CONTROL_TOOL]);
  };

  pi.registerMessageRenderer(CUSTOM_NOTICE, renderNotice);

  pi.registerTool(
    defineTool({
      name: "spawn_agent",
      label: "Spawn subagent",
      description:
        "Start a subagent on a task and return immediately with its agent id, path, task-run id, generation, and workdir (it does not wait for completion; use wait_agent). Includes model, requestedThinkingLevel, and effective thinkingLevel (unresolved until confirmed by the worker). By default (isolation worktree) a writer edits its own git worktree of your checkout; its changes stay in workdir until you bring them over (e.g. git -C <workdir> diff). repo_path selects a committed Git top-level at or below your working directory as the source for a managed worktree writer; it never edits that source in place. workspace_path instead puts the child in a git work tree you prepared and keep. isolation none edits your working directory in place. The child sees only its task text plus the skills and context files you pass. It inherits your model unless `model` names an allowlisted one. The default 48-agent cap counts open identities, including nested agents and reviewers; close_agent frees their slots without deleting history. Optional gate requires unanimous reviewer validation (single model or panel), with deterministic checks for writers. Alternatively review runs one-shot advisory reviewers without gating or automatic repairs. Both return all feedback through read_agent view=reviews.",
      promptGuidelines: [...DELEGATION_GUIDELINES.spawn_agent],
      parameters: spawnParameters<TSchema>(Type, {
        model: Type.Optional(Type.Object({ provider: Type.String(), id: Type.String(), thinkingLevel: Type.Optional(Type.String()) })),
        gate: Type.Optional(gateParameters<TSchema>(Type, checkCeiling)),
        review: Type.Optional(reviewParameters<TSchema>(Type)),
        repo_path: Type.Optional(Type.String({
          description: "Absolute path of a committed Git top-level equal to or beneath your working directory, compared after resolving symlinks. Governing session and worktree writers only: selects the source of a fresh managed worktree, not an in-place workspace. Cannot combine with repo_id or workspace_path",
        })),
        workspace_path: Type.Optional(Type.String({
          description: "Absolute path of a git work tree you prepared for this child (its top-level directory, with a commit), used instead of a worktree made for it; isolation worktree only, without base_commit. It stays yours: nothing creates, resets, or removes it",
        })),
      }, registered instanceof Error ? "Subagent policy unavailable" : toolSetDescription(registered.policy)),
      executionMode: "sequential",
      renderCall: (args, theme, context) => renderSpawnCall(args, theme, context),
      renderResult: (result, options, theme, context) => renderSpawnResult(result, options, theme, context),
      async execute(toolCallId, params, _signal, _onUpdate, ctx) {
        try {
          const p = params as { task_name: string; message: string; notify?: Notify; tools?: string[]; scope?: string[]; result?: "record"; profile: "reader" | "writer"; isolation?: Isolation; repo_id?: string; repo_path?: string; base_commit?: string; workspace_path?: string; result_limit?: number; model?: { provider: string; id: string; thinkingLevel?: string }; gate?: GateSpecInput; review?: ReviewSpecInput };
          const { supervisor, refs } = governing(ctx);
          const spawned = await supervisor.spawn(caller, {
            taskName: p.task_name,
            notify: p.notify,
            tools: p.tools,
            scope: p.scope,
            result: p.result,
            message: p.message,
            profile: p.profile,
            isolation: p.isolation,
            repoId: p.repo_id ?? null,
            repoPath: p.repo_path ?? null,
            baseCommit: p.base_commit ?? null,
            workspacePath: p.workspace_path ?? null,
            resultLimit: p.result_limit ?? null,
            skills: parseSelection(params as Record<string, unknown>, "skills"),
            contextFiles: parseSelection(params as Record<string, unknown>, "context_files"),
            model: p.model ?? null,
            gate: p.gate ?? null,
            review: p.review ?? null,
          }, `tool:${toolCallId}`, _signal);
          if (p.gate || p.review) declareGateControls();
          return ok(refs.spawned(spawned));
        } catch (e) {
          return failed(e);
        }
      },
    }),
  );

  pi.registerTool(
    defineTool({
      name: "send_message",
      label: "Message subagent",
      description: "Send a durable attributed message to a subagent. mode note persists without starting work; steer affects the running generation (rejects idle agents); task starts a new task run (queued behind unfinished work; reloads an idle agent). The governing session can reuse any ordinary open descendant, including nested agents, via mode=task. Ordinary reuse needs no new identity slot; close_agent instead permanently closes a subtree and releases its open-agent slots. Optional model explicitly switches a settled non-gated agent before its task, subject to the root allowlist and current checkpoint (rejects busy/queued/closed targets). Optional gate gives a settled writer in a Git workspace a fresh gated run with the same model and conversation; the new panel needs open reviewer slots. Gate cannot be combined with a main model override or used for a busy or queued agent. Root model changes never update retained children automatically. reply_to answers a child's question (see openQuestion in list_agents or messages in wait_agent).",
      promptGuidelines: [...DELEGATION_GUIDELINES.send_message],
      parameters: Type.Object({
        target: Type.String({ description: "Agent id" }),
        message: Type.String(),
        mode: Type.Union([Type.Literal("note"), Type.Literal("steer"), Type.Literal("task")]),
        notify: notifyParameter<TSchema>(Type, "task"),
        request_reply: Type.Optional(Type.Boolean()),
        reply_to: Type.Optional(Type.String({ description: "Question message id being answered" })),
        gate: Type.Optional(gateParameters<TSchema>(Type, checkCeiling)),
        model: Type.Optional(Type.Object({ provider: Type.String(), id: Type.String(), thinkingLevel: Type.Optional(Type.String()) }, { description: "Explicit model for safe settled task reuse; requires root allowedModels approval" })),
      }),
      executionMode: "sequential",
      async execute(toolCallId, params, _signal, _onUpdate, ctx) {
        try {
          if (Object.hasOwn(params, "result")) throw err("INVALID", "result is set only at spawn");
          const p = params as { target: string; message: string; mode: "note" | "steer" | "task"; notify?: Notify; request_reply?: boolean; reply_to?: string; model?: { provider: string; id: string; thinkingLevel?: string }; gate?: GateSpecInput };
          const { supervisor, refs } = governing(ctx);
          const sent = await supervisor.sendMessage(caller, refs.resolve("agent", p.target), p.mode, p.message, {
            notify: p.notify, requestReply: p.request_reply, replyTo: p.reply_to === undefined ? undefined : refs.resolve("message", p.reply_to), model: p.model, gate: p.gate,
          }, `tool:${toolCallId}`);
          if (p.gate) declareGateControls();
          return ok(refs.sent(sent));
        } catch (e) {
          return failed(e);
        }
      },
    }),
  );

  pi.registerTool(
    defineTool({
      name: "list_agents",
      label: "List subagents",
      description: "Return the subagent tree (agents: id, path, profile, model, requestedThinkingLevel, effective thinkingLevel (unresolved until confirmed), the external tools (MCP etc) it may call, observed state, pending intent, current task-run id, generation, outcome, usage, and any open question a child asked you) and capacity: runnable/resident/open use against the configured limits (maxRunnable, maxResidentWorkers, maxOpenAgents), shared by the whole tree, or request compact units or history.",
      promptGuidelines: [LIST_GUIDELINE],
      parameters: listParameters<TSchema>(Type),
      async execute(_toolCallId, params, _signal, _onUpdate, ctx) {
        try {
          const { supervisor, refs } = governing(ctx);
          const args = params as Record<string, unknown>;
          if (typeof supervisor.listAgents !== "function") {
            if (listArgs(args)) throw new Error("UPGRADE_RESTART_REQUIRED: restart Pi for compact list views");
            return ok(refs.list(supervisor.listWithCapacity(caller)));
          }
          const reply = supervisor.listAgents(caller, args);
          return typeof reply === "string" ? { content: [{ type: "text" as const, text: reply }], details: {} } : ok(reply);
        } catch (e) {
          return failed(e);
        }
      },
    }),
  );

  pi.registerTool(
    defineTool({
      name: "read_agent",
      label: "Read subagent",
      description: "Read a subagent's status, task result, reviewer feedback (view=reviews after settlement), or bounded events. Status includes model, requestedThinkingLevel, and effective thinkingLevel (unresolved until confirmed). Results keep the main deliverable separate; reviews concatenates every review and error in panel order across all rounds. result/reviews use task_run_id for an earlier run and offset/length for paging; continue from nextOffset until null to receive all text. result.reviewCount says how many reviews are available.",
      parameters: readParameters<TSchema>(Type),
      async execute(_toolCallId, params, _signal, _onUpdate, ctx) {
        try {
          const { supervisor, refs } = governing(ctx);
          return ok(refs.read(supervisor, caller, params as ReadArgs));
        } catch (e) {
          return failed(e);
        }
      },
    }),
  );

  pi.registerTool(
    defineTool({
      name: "wait_agent",
      label: "Wait for subagents",
      description: "Wait for durable events after a cursor; returns a bounded event batch, messages addressed to you (with text), and a new cursor to pass next time. condition activity, any_settled, or all_settled; targets capture exact task-run ids (taskRunId null = the agent's current run; no targets = all unfinished runs). A child's question ends a settlement wait early with reason needs_response. A wait can end with reason timeout before timeout_ms has passed, so that your next request still finds the prompt cache: wait again to go on waiting. New user input or Escape cancels the wait (children keep running).",
      parameters: waitParameters<TSchema>(Type),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal, _onUpdate, ctx) {
        try {
          const p = params as { cursor?: number; timeout_ms?: number; targets?: Array<{ agentId: string; taskRunId: string | null }>; condition?: "activity" | "any_settled" | "all_settled" };
          const { supervisor, refs } = governing(ctx);
          if (signal?.aborted) return ok({ completed: false, reason: "cancelled" });
          const onAbort = (): void => supervisor.cancelCallerWaits(caller);
          signal?.addEventListener("abort", onAbort, { once: true });
          try {
            return ok(refs.wait(await supervisor.wait(caller, p.cursor ?? 0, p.timeout_ms ?? 30_000, refs.targets(p.targets), p.condition ?? "activity")));
          } finally {
            signal?.removeEventListener("abort", onAbort);
          }
        } catch (e) {
          return failed(e);
        }
      },
    }),
  );

  pi.registerTool(
    defineTool({
      name: "interrupt_agent",
      label: "Interrupt subagent",
      description: "Request interruption of a subagent's task run, its linked gate, and active descendants. Returns acceptance plus the previous snapshot; confirm the stopped state separately. Sessions and worktrees are preserved.",
      parameters: Type.Object({ target: Type.String() }),
      executionMode: "sequential",
      async execute(toolCallId, params, _signal, _onUpdate, ctx) {
        try {
          const { supervisor, refs } = governing(ctx);
          const { accepted, previous } = await supervisor.interrupt(caller, refs.resolve("agent", params.target), `tool:${toolCallId}`);
          return ok({ accepted, previous: refs.accepted(() => refs.status(previous)) });
        } catch (e) {
          return failed(e);
        }
      },
    }),
  );

  pi.registerTool(
    defineTool({
      name: "close_agent",
      label: "Close subagent",
      description: `Permanently close any subordinate subtree, including nested agents, and its managed reviewers after interruption/cleanup. The governing session may target any descendant. Each closed identity releases one open-agent admission slot (default cap ${DEFAULT_LIMITS.maxOpenAgents}); repeated closes do not release extra slots. Closed identities cannot resume. Sessions, results, dirty worktrees, and cumulative usage are preserved; closing does not resolve uncertain external effects or delete retained files.`,
      parameters: Type.Object({ target: Type.String() }),
      executionMode: "sequential",
      async execute(toolCallId, params, _signal, _onUpdate, ctx) {
        try {
          const { supervisor, refs } = governing(ctx);
          const target = refs.resolve("agent", params.target);
          await supervisor.close(caller, target, `tool:${toolCallId}`);
          return ok({ closed: refs.accepted(() => refs.short("agent", target)), capacity: supervisor.capacity() });
        } catch (e) {
          return failed(e);
        }
      },
    }),
  );

  pi.registerTool(
    defineTool({
      name: GATE_CONTROL_TOOL,
      label: "Manage validation gate",
      defaultActive: false,
      description: "Governor-only controls for gated tasks: resume_review (interrupted review, same run and counters; needs review_id), retry_review (terminal run: linked new run reviewing the same candidate; needs candidate_id; gate replaces the run's own specification when given), bypass (explicit acceptance without validation, recorded as gate_bypassed, never approval; needs candidate_id and reason), set_limits (agreement cap within root authority; max_rounds).",
      parameters: Type.Object({
        target: Type.String({ description: "Task-run id the action applies to" }),
        action: Type.Union([Type.Literal("resume_review"), Type.Literal("retry_review"), Type.Literal("bypass"), Type.Literal("set_limits")]),
        review_id: Type.Optional(Type.String()),
        candidate_id: Type.Optional(Type.String()),
        reason: Type.Optional(Type.String()),
        max_rounds: Type.Optional(Type.Union([Type.Integer({ minimum: 1 }), Type.Null()])),
        gate: Type.Optional(gateParameters<TSchema>(Type, checkCeiling)),
      }),
      executionMode: "sequential",
      async execute(toolCallId, params, _signal, _onUpdate, ctx) {
        try {
          const p = params as {
            target: string; action: "resume_review" | "retry_review" | "bypass" | "set_limits";
            review_id?: string; candidate_id?: string; reason?: string; max_rounds?: number | null;
            gate?: GateSpecInput;
          };
          const { supervisor, refs } = governing(ctx);
          const taskRunId = refs.resolve("run", p.target);
          const apply = async (action: Parameters<Supervisor["manageGate"]>[1]) => {
            const run = await supervisor.manageGate(caller, action, `tool:${toolCallId}`);
            return ok({ taskRunId: refs.accepted(() => refs.short("run", run.taskRunId)) });
          };
          const need = (v: string | undefined, what: string): string => {
            if (!v) throw new Error(`INVALID: ${p.action} requires ${what}`);
            return v;
          };
          if (p.action === "resume_review") return await apply({ kind: "resume_review", taskRunId, reviewId: need(p.review_id, "review_id") });
          if (p.action === "retry_review") {
            return await apply({ kind: "retry_review", taskRunId, candidateId: need(p.candidate_id, "candidate_id"), gate: p.gate ?? null });
          }
          if (p.action === "bypass") return await apply({ kind: "bypass", taskRunId, candidateId: need(p.candidate_id, "candidate_id"), reason: need(p.reason, "reason") });
          if (p.max_rounds === undefined) throw new Error("INVALID: set_limits requires max_rounds (a positive integer or null)");
          return await apply({ kind: "set_limits", taskRunId, maxRounds: p.max_rounds });
        } catch (e) {
          return failed(e);
        }
      },
    }),
  );

  const openAgents = async (count: number | undefined, ctx: ExtensionContext, action: "open" | "toggle"): Promise<void> => {
      let binding: SessionBinding;
      try {
        binding = bindingFor(ctx);
      } catch (e) {
        ctx.ui.notify(`/agents: ${(e as Error).message}`, "error");
        return;
      }
      const sub = binding.supervisor;
      if (ctx.mode !== "tui" || !ctx.hasUI) {
        if (count !== undefined) {
          ctx.ui.notify("Gate statistics require the interactive terminal.", "warning");
          return;
        }
        const views = sub.list("user");
        ctx.ui.notify(`${widgetLine(views)}\n${renderHeadless(views)}`, "info");
        return;
      }
      await binding.pane[action](ctx.ui, (tui, theme, keys, done) => {
        const style = themeStyle(theme);
        const render = (): void => tui.requestRender();
        const requestId = (): string => `ui:${randomUUID()}`;
        const questionOf = (agentId: string): { messageId: string; text: string } | null => {
          const q = sub.pendingQuestions("user").find((x) => x.from === agentId && x.to === "governor");
          return q ? { messageId: q.messageId, text: q.text } : null;
        };
        let poll: ReturnType<typeof setInterval> | null = null;
        const finish = (): void => {
          if (poll) clearInterval(poll);
          poll = null;
          done();
        };
        const afterAction = (note: string): void => {
          screen.inspector.notice(note);
          screen.refresh();
          render();
        };
        const handleAction = (action: InspectorAction): void => {
          const id = action.agentId;
          const short = id.slice(0, 8);
          if (action.kind === "interrupt") {
            void sub.interrupt("user", id, requestId()).then(
              () => afterAction(`interrupt accepted for ${short}; confirm stopped state separately`),
              (e: Error) => afterAction(`interrupt rejected: ${e.message}`),
            );
            return;
          }
          if (action.kind === "close") {
            void sub.close("user", id, requestId()).then(
              () => afterAction(`closed ${short}; sessions and dirty worktrees preserved`),
              (e: Error) => afterAction(`close rejected: ${e.message}`),
            );
            return;
          }
          if (action.kind === "retry_review") {
            const view = sub.list("user").find((v) => v.id === id);
            const taskRunId = view?.managedGateFor ?? view?.gateTaskRunId ?? null;
            const state = taskRunId ? sub.gateController.inspect(taskRunId) : null;
            if (!taskRunId || !state) {
              afterAction(`no gate for ${short}`);
              return;
            }
            if (!state.terminal && state.review?.status === "interrupted") {
              void sub.manageGate("user", { kind: "resume_review", taskRunId, reviewId: state.review.reviewId }, requestId()).then(
                () => afterAction(`review ${state.review?.reviewId} resumed with fresh context; counters kept`),
                (e: Error) => afterAction(`resume rejected: ${e.message}`),
              );
            } else if (state.terminal && state.candidate) {
              void sub.manageGate("user", { kind: "retry_review", taskRunId, candidateId: state.candidate.candidateId, gate: null }, requestId()).then(
                (next) => afterAction(`linked review run ${next.taskRunId.slice(0, 8)} started under the same gate; the original outcome stays`),
                (e: Error) => afterAction(`retry rejected: ${e.message}`),
              );
            } else {
              afterAction(`nothing to resume or retry for ${short} (review active, or no candidate)`);
            }
            return;
          }
          // Editor flows leave the screen: the editor owns the terminal while open.
          finish();
          void (async () => {
            try {
              if (action.kind === "message" || action.kind === "task") {
                const text = await ctx.ui.editor(action.kind === "message" ? `Note to subagent ${short}` : `New task for subagent ${short}`, "");
                if (text === undefined || !text.trim()) {
                  ctx.ui.notify(`${action.kind} cancelled.`, "info");
                  return;
                }
                const res = await sub.sendMessage("user", id, action.kind === "message" ? "note" : "task", text, {}, requestId());
                ctx.ui.notify(`${action.kind} accepted (message ${res.messageId.slice(0, 8)}).`, "info");
              } else if (action.kind === "answer") {
                const open = sub.pendingQuestions("user").filter((q) => q.from === id || q.to === id);
                if (open.length === 0) {
                  ctx.ui.notify(`No open questions for ${short}.`, "warning");
                  return;
                }
                if (open.length > 1) ctx.ui.notify(`${open.length} open questions; answering the first.`, "warning");
                const text = await ctx.ui.editor(`Answer to ${short}: ${sanitizeDisplay(open[0]!.text, 200)}`, "");
                if (text === undefined || !text.trim()) {
                  ctx.ui.notify("Answer cancelled.", "info");
                  return;
                }
                await sub.sendMessage("user", open[0]!.from, "note", text, { replyTo: open[0]!.messageId }, requestId());
                ctx.ui.notify("Answer recorded; the asker resumes without a new root turn.", "info");
              }
            } catch (e) {
              ctx.ui.notify(`${action.kind} rejected: ${(e as Error).message}`, "error");
            }
          })();
        };
        const rows = (): number => agentPaneRows(tui, screen);
        const screen = new AgentsScreen({
          keys, gates,
          list: () => sub.list("user"),
          describe: (agentId) => {
            const read = sub.read("user", agentId, "result", 0, 1, null);
            return { result: read.result?.text || null, question: read.status.openQuestion?.text ?? null };
          },
          inspectTools: typeof sub.inspectTools === "function" ? (agentId) => sub.inspectTools(agentId, pi.getAllTools().map(({ name }) => name)) : null,
          transcript: (agentId, back) => ({
            view: () => sub.list("user").find((v) => v.id === agentId) ?? null,
            source: () => sub.transcript("user", agentId),
            question: () => questionOf(agentId),
            send: async (text, mode) => {
              if (mode.kind === "unavailable") throw new Error(mode.reason);
              const res = await sub.sendMessage("user", agentId, mode.kind === "task" ? "task" : mode.kind === "steer" ? "steer" : "note", text, mode.kind === "answer" ? { replyTo: mode.replyTo } : {}, requestId());
              return mode.kind === "answer" ? "answer delivered" : mode.kind === "steer" ? "steer delivered to the running task" : `new task ${res.taskRunId?.slice(0, 8) ?? ""} accepted`;
            },
            back,
            requestRender: render,
            rows,
            reader: fileSessionReader,
            style,
            theme,
          }),
          onAction: handleAction,
          onClose: finish,
          requestRender: render,
          rows,
          theme,
        });
        if (count !== undefined) screen.openStats(count, false);
        poll = setInterval(() => {
          screen.refresh();
          render();
        }, SCREEN_POLL_MS);
        return Object.assign(screen, { dispose: () => { screen.disposeStats(); if (poll) clearInterval(poll); poll = null; } });
      });
  };

  pi.registerCommand("agents", {
    description: "Subagents: tree, gate statistics and capacity settings",
    getArgumentCompletions: prefix => completeArgument(prefix, previous => previous.length ? null : [
      { token: STATS_ARG, label: `${STATS_ARG} [N]`, description: "Review rounds, outcomes and cost", continues: false },
      { token: SETTINGS_ARG, label: SETTINGS_ARG, description: "Edit capacity limits", continues: false },
    ]),
    handler: async (args, ctx) => {
      const argument = args.trim();
      const count = statsCount(argument);
      if (argument === "" || count !== undefined) return openAgents(count, ctx, "open");
      if (argument !== SETTINGS_ARG) {
        ctx.ui.notify(`Use /agents, /agents ${STATS_ARG} [positive integer] or /agents ${SETTINGS_ARG}.`, "warning");
        return;
      }
      await settingsView.show(ctx, () => {
        const binding = bindings.get(ctx.sessionManager.getSessionId());
        if (binding && typeof binding.supervisor.setSchedulerLimits !== "function") {
          throw new Error("The retained subagent runtime predates live capacity settings. Start a new Pi session to edit limits.");
        }
        const managed = binding?.policySchedulerOverrides ?? loadPolicy().schedulerOverrides;
        return capacitySettingsController(ctx, capacityPreferences, managed, limits => bindingFor(ctx).supervisor.setSchedulerLimits(limits));
      }, { title: CAPACITY_SETTINGS_TITLE });
    },
  });

  // The /pony overview, when it is loaded, lists this entry; the command is the one registered above.
  providePonyEntry<ExtensionContext>(pi.events, {
    id: "agents", title: "Agents", glyph: BADGE_GLYPH, order: PONY_ORDER.agents,
    actions: [
      { key: PONY_ENTER, label: "agents", command: "agents" },
      { key: "s", label: SETTINGS_ARG, command: `agents ${SETTINGS_ARG}` },
    ],
    // bindingFor would make the store and the supervisor; a summary reads the binding the session has.
    summary: (ctx) => {
      const binding = bindings.get(ctx.sessionManager.getSessionId());
      if (!binding) throw new Error("Subagents are unavailable for this session");
      const { agents, capacity, storageFailure } = binding.supervisor.listWithCapacity("user");
      const summary = agentsOverview(agents, storageFailure);
      if (storageFailure !== null) return summary;
      const { runnable, resident, open, limits } = capacity;
      return { ...summary, facts: [[...summary.facts.flat(), { label: "Capacity", value: [
        { text: `${runnable}/${limits.maxRunnable} runnable` },
        { text: `${resident}/${limits.maxResidentWorkers} resident` },
        { text: `${open}/${limits.maxOpenAgents} open` },
      ] }]] };
    },
  });

  pi.on("session_start", async (_event, ctx) => {
    try {
      const sessionId = ctx.sessionManager.getSessionId();
      const retiring = sessionId ? retainedBinding(join(agentBaseDir(), "subagents", sessionId))?.retiring : null;
      if (retiring) await retiring;
      const binding = bindingFor(ctx);
      binding.model = currentModel(ctx);
      if (binding.supervisor.gateController.hasTasks()) declareGateControls();
    } catch (e) {
      ctx.ui.notify(`subagents unavailable: ${(e as Error).message}`, "error");
    }
  });

  pi.on("model_select", (_event, ctx) => {
    const binding = bindings.get(ctx.sessionManager.getSessionId());
    if (binding) binding.model = currentModel(ctx);
  });

  // What pi loaded for this run is what children can be handed.
  pi.on("before_agent_start", async (event, ctx) => {
    const binding = bindings.get(ctx.sessionManager.getSessionId());
    if (!binding) return;
    try {
      binding.instructions = instructionsFromPromptOptions(event.systemPromptOptions);
    } catch (e) {
      binding.instructions = null;
      ctx.ui.notify(`subagents: cannot snapshot skills/context files: ${(e as Error).message}`, "error");
    }
  });

  pi.on("input", async (_event, ctx) => {
    const binding = bindings.get(ctx.sessionManager.getSessionId());
    if (!binding) return;
    // New user input cancels waits without cancelling children.
    binding.supervisor.cancelCallerWaits(caller);
  });

  pi.on("prompt_cache_request", (event, ctx) => {
    const binding = bindings.get(ctx.sessionManager.getSessionId());
    if (binding) binding.lastCacheRequest = { startedAt: event.startedAt, cacheRetention: event.cacheRetention };
  });

  pi.on("session_tree", () => {
    settingsView.dispose();
    settingsView = new ScopedSettingsView("fullscreen");
  });

  pi.on("session_shutdown", async (event, ctx) => {
    settingsView.dispose();
    contextHost?.close();
    contextHost = undefined;
    stopBackendHost();
    const sessionId = ctx.sessionManager.getSessionId();
    const binding = bindings.get(sessionId);
    if (!binding) return;
    binding.pane.dispose();
    bindings.delete(sessionId);
    binding.historyAbort.abort();
    if (currentBinding === binding) currentBinding = null;
    binding.governingActive = false;
    binding.childContext = () => undefined;
    binding.governingBaseCtx = null;
    binding.currentCtx = null;
    binding.onSupervisorChange = () => {};
    binding.notices.detach();
    if (binding.statusTimer) clearTimeout(binding.statusTimer);
    binding.statusTimer = null;
    publishBadge(binding.ui, null, () => {});
    binding.ui = null;
    let preserve = event.reason === "reload";
    if (preserve) {
      try {
        const loaded = loadPolicy();
        preserve = policyFingerprint(loaded) === binding.policyFingerprint;
        if (preserve) binding.policySchedulerOverrides = loaded.schedulerOverrides;
      } catch {
        preserve = false;
      }
    }
    if (preserve) {
      beginReloadHandoff(binding);
      return;
    }
    durableBindings.delete(binding.rootDir);
    binding.providerActive = false;
    binding.prepareDelegatedCall = async () => { throw new Error("STALE_GENERATION: extension runtime is shutting down"); };
    finishDetachedHandoff(binding);
    binding.notices.dispose();
    // Switching sessions, quitting, or a policy-changing reload cancels and
    // joins the live subtree, closes owned tool jobs, and preserves durable state.
    await binding.supervisor.shutdown();
  });
}
