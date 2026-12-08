import { completeArchiveArguments } from "./src/complete.ts";
import { homedir } from "node:os";
import { isAbsolute, join, relative } from "node:path";
import { SessionMemo, journalOf, parseScopedToggleCommand, parseToggleCommand, resolveScopedSetting, sessionEnabledData, type ScopedSettingsOrigin } from "@ponygirls/pi-settings";
import { BORDER_ORDER, CustomViewToggle, FactsView, PONY_ENTER, PONY_ORDER, borderBadge, borderBadgeCompact, formatCompact, formatCount, homeRelative, providePonyEntry, type BorderBadge, type FactGroup, type FactSegment, type FactsState, type FactsViewOptions, type PonySummary } from "@ponygirls/pi-ui";
import { Type, type Static } from "typebox";
import { Check } from "typebox/value";
import { defineTool, estimateTokens, getAgentDir, type BoundaryState, type ExtensionAPI, type ExtensionContext, type SessionBoundaryDraft, type SessionEntry } from "@earendil-works/pi-coding-agent";
import { ARCHIVE_TYPE, DEFAULT_POLICY, MAX_FIND_ITEMS, MAX_FIND_QUERY_CHARS, MAX_LIST_ITEMS, MAX_READ_CHARS, RECALL_TOOL, ArchiveLedger, archivesOnBranch, keepingPayloads, planArchiveWith, plannedOriginals, recallArchiveHybrid, recallArchiveThrough, recallArchiveWith, restoreArchiveWith, restoreRequestWith, type FindMode, type HybridFindRequest, type PlannedOriginal, type RecallRequest } from "./src/archive.ts";
import { ArchiveHybrid, HYBRID_SWITCH_FILENAME, NO_HYBRID, systemHybrid, type HybridSource } from "./src/hybrid.ts";
import { hybridFacts, systemHybridPanes, type EmbeddingReading, type HybridPaneState, type HybridPanes } from "./src/hybrid-panes.ts";
import { FileArchiveProjectStore, FilePreferenceStore, validateThresholds, type ArchiveDefaults, type ArchiveThresholds, type PreferenceStore } from "./src/preferences.ts";
import { ArchiveSearch, SEARCH_DIRECTORY_SUFFIX, SYSTEM_SEARCH_PORTS, type SearchPorts } from "./src/search.ts";
import { SESSION_SETTING_TYPE, SESSION_THRESHOLDS_TYPE } from "./src/session-settings.ts";
import { ArchiveSettings, createArchiveSettingsController, createArchiveSettingsControllerWith, newArchiveSettingsView, type ArchiveSettingsSnapshot } from "./src/settings.ts";
import { stripStaleThinking } from "./src/stale-thinking.ts";
import { MARK_TYPE, UNMARKED_BATCH, decidePass, firstChanged, latestAnswer, markAt, markPlace, markRecord, markRoom, turnAtStake, type Pass } from "./src/cache-mark.ts";

export const PREFERENCE_FILENAME = "context-archive.json";
export const BADGE_KEY = "context-archive";
const BADGE_GLYPH = "🗃️";
const DEFAULT_READ_CHARS = 8000;
const DEFAULT_LIST_ITEMS = 10;
const DEFAULT_FIND_ITEMS = 4;
const PERCENT_DISPLAY_DIGITS = 15;
const FIND_MODES: readonly FindMode[] = ["literal", "words"];
type HybridFindMode = FindMode | HybridFindRequest["mode"];
const RECALL_ABOUT_FIND = "Recover historical tool evidence on this branch. Use find with a case-sensitive literal to get exact excerpts across archived output/input; follow nextOffset for more matches. When you do not know the exact wording, use find with mode=words: it ranks the passages that hold every word of the query, in any case and order. Its unindexed counts archives that words cannot reach yet; above 0, confirm an absence with a literal.";
const RECALL_ABOUT_THE_REST = " Use list to browse entries, or read with entryId and sha256 for original message JSON. A hit's readOffset/readLimit are UTF-16 coordinates for read. An empty first page of a literal find means no match in archived text, not in the whole project. History is not current state or permission to act.";
const RECALL_DESCRIPTION = `${RECALL_ABOUT_FIND}${RECALL_ABOUT_THE_REST}`;
const QUERY_TEXT = `find (required): the literal, case-sensitive, or with mode=words the words; at most ${MAX_FIND_QUERY_CHARS} UTF-16 units`;
const MODE_TEXT = "find: literal (default) or words";
// The texts of the tool while the hybrid switch is on. Without the switch file none of them is used.
const HYBRID_FIND_MODES: readonly HybridFindMode[] = [...FIND_MODES, "hybrid"];
const HYBRID_RECALL_DESCRIPTION = `${RECALL_ABOUT_FIND} For a question or a description in ordinary words, use find with mode=hybrid: it ranks the archived passages by words and by meaning together. It may miss, and its pending counts passages not ranked by meaning yet: confirm an absence with a literal. It ranks the best 100 passages only: keep offset + limit at most 100.${RECALL_ABOUT_THE_REST}`;
const HYBRID_QUERY_TEXT = `find (required): the literal, case-sensitive; with mode=words the words; with mode=hybrid a question or description; at most ${MAX_FIND_QUERY_CHARS} UTF-16 units`;
const HYBRID_MODE_TEXT = "find: literal (default), words or hybrid";
/** A request never ends by a signal that nobody holds. */
const NEVER_ABORTED = new AbortController().signal;

type Mode = { kind: "ready"; effective: ArchiveDefaults; defaults: ArchiveDefaults; snapshot: ArchiveSettingsSnapshot } | { kind: "fault"; message: string };

function formatPercent(value: number): string {
  // Round display noise only; selection uses the unrounded policy values.
  return `${Number((value * 100).toPrecision(PERCENT_DISPLAY_DIGITS))}%`;
}

/** The values behind the status text, for the status pane. `contextWindow` is null when the model's capacity is unknown. */
export type ArchiveStatus =
  | { kind: "fault"; message: string; globalPath: string }
  | {
    kind: "ready";
    enabled: boolean; enabledSource: ScopedSettingsOrigin; thresholds: ArchiveThresholds; thresholdsSource: ScopedSettingsOrigin;
    archived: number; tokens: number | null; contextWindow: number | null;
    globalPath: string; cwd: string; projectPath: string; projectTrusted: boolean;
  };

/** Session and project scopes override; everything below them is the global default. */
function scopeLabel(origin: ScopedSettingsOrigin, inherited: string): string {
  return origin === "project" ? "project override" : origin === "session" ? "session override" : inherited;
}

/** State first, then where it comes from; the complete text stays behind the pane's details key. */
export function archiveStatusFacts(status: ArchiveStatus, home: string): { state: FactsState; groups: FactGroup[] } {
  const globalSettings: FactSegment = { text: homeRelative(status.globalPath, home) };
  if (status.kind === "fault") {
    return { state: { text: "attention", state: "attention" }, groups: [[
      { label: "State", value: [{ text: "archival stopped", state: "attention" }, { text: status.message, state: "attention" }] },
      { label: "Settings", value: [globalSettings] },
    ]] };
  }
  const { contextWindow, thresholds } = status;
  const enabled = status.enabled ? "on" : "off";
  const enabledState = status.enabled ? "ok" : "settled";
  const source = scopeLabel(status.enabledSource, "global default");
  const archived = status.archived === 0 ? `nothing archived on this branch${status.enabled ? " yet" : ""}`
    : `${formatCount(status.archived)} archived ${status.archived === 1 ? "entry" : "entries"} on this branch`;
  const amount = (watermark: number): string => contextWindow === null ? "" : ` (${formatCompact(Math.ceil(contextWindow * watermark))})`;
  const inProject = relative(status.cwd, status.projectPath);
  const projectSettings = inProject.startsWith("..") || isAbsolute(inProject) ? homeRelative(status.projectPath, home) : inProject;
  return { state: { text: `${enabled} · ${source}`, state: enabledState }, groups: [[
    { label: "State", value: [{ text: `${enabled} (${source})`, state: enabledState }, { text: archived }] },
    { label: "Context", value: [{ text: contextWindow === null ? "model context capacity unknown"
      : `${status.tokens === null ? "unknown" : formatCompact(status.tokens)} / ${formatCompact(contextWindow)} tokens` }] },
    { label: "Thresholds", value: [
      { text: `archive at ${formatPercent(thresholds.highWatermark)}${amount(thresholds.highWatermark)} → release to ${formatPercent(thresholds.lowWatermark)}${amount(thresholds.lowWatermark)}` },
      { text: scopeLabel(status.thresholdsSource, "defaults") },
    ] },
    { label: "Settings", value: [globalSettings, { text: `project ${projectSettings}${status.projectTrusted ? "" : " (ignored: untrusted)"}` }] },
  ]] };
}

/** The facts of the status pane that the /pony overview repeats; where the settings are stored stays in the pane. */
const OVERVIEW_FACTS: ReadonlySet<string> = new Set(["State", "Context", "Thresholds"]);

/** The status pane's state and its first facts, for the row and the widget of the /pony overview. */
export function archiveOverview(status: ArchiveStatus, home: string): PonySummary {
  const { state, groups } = archiveStatusFacts(status, home);
  return { state, facts: groups.map((group) => group.filter((fact) => OVERVIEW_FACTS.has(fact.label))) };
}

/**
 * What the status pane shows: the structured status and the complete text it summarises. `hybrid` is what the pane
 * was given of the hybrid mode when it opened; without it the pane has the facts of before the mode was shown.
 */
export interface ArchiveStatusContent { status: ArchiveStatus; text: string; home: string; hybrid?: HybridPaneState }
export type ArchiveStatusHost = Pick<FactsViewOptions, "theme" | "keys" | "rows" | "requestRender" | "close">;

/** The one status pane: facts first, the complete status text behind `d`. */
export function archiveStatusView(content: ArchiveStatusContent, host: ArchiveStatusHost): FactsView {
  const facts = archiveStatusFacts(content.status, content.home);
  // The experiment is a group of its own under the archive's facts, and changes neither them nor the title's state.
  const groups = content.hybrid === undefined ? facts.groups : [...facts.groups, hybridFacts(content.hybrid)];
  return new FactsView({ ...host, title: "Context archive", state: facts.state, facts: () => groups, details: () => content.text });
}

/** Where the search index of the session lives: beside the session file, or in memory for a session without one. */
function searchDirectory(ctx: ExtensionContext): string | null {
  const file = ctx.sessionManager.getSessionFile();
  return file === undefined ? null : `${file}${SEARCH_DIRECTORY_SUFFIX}`;
}

export function registerContextArchive(pi: ExtensionAPI, preferences: PreferenceStore): void {
  registerContextArchiveWith(pi, preferences, SYSTEM_SEARCH_PORTS);
}

/** Without the hybrid mode and without a look for its switch file. */
export function registerContextArchiveWith(pi: ExtensionAPI, preferences: PreferenceStore, searchPorts: SearchPorts): void {
  registerContextArchiveOf(pi, preferences, searchPorts, NO_HYBRID);
}

/** `hybridSource` is asked at each session start whether the hybrid mode of find is on, and with which ports. The panes neither show nor set the switch. */
export function registerContextArchiveOf(pi: ExtensionAPI, preferences: PreferenceStore, searchPorts: SearchPorts, hybridSource: HybridSource): void {
  registerContextArchiveWithPanes(pi, preferences, searchPorts, hybridSource, null);
}

/**
 * `hybridPanes` is what the two panes show and set of the switch, asked only while one of them opens or saves;
 * null leaves the panes as they were before the switch could be set in one.
 */
export function registerContextArchiveWithPanes(pi: ExtensionAPI, preferences: PreferenceStore, searchPorts: SearchPorts, hybridSource: HybridSource, hybridPanes: HybridPanes | null): void {
  let statusView = new CustomViewToggle();
  let settingsView = newArchiveSettingsView();
  const configuration = new ArchiveSettings(pi, preferences, path => new FileArchiveProjectStore(path));
  const ledger = new ArchiveLedger();
  const search = new ArchiveSearch(searchPorts);
  /** The hybrid mode of this session: null unless the session's start found its switch on. */
  let hybrid: ArchiveHybrid | null = null;
  /** Why a switch file that is there does not switch the mode on; null where there is none or it is sound. */
  let hybridFault: string | null = null;
  let mode: Mode = { kind: "fault", message: "settings not loaded" };
  let lastReason = "no boundary evaluated";
  let lastWarning: string | null = null;
  let visible = false;
  /** The branch a `context` handler read, when the request ended ON there: for the `context_with_system` handler of the same request, which empties it. */
  let handedOver: SessionEntry[] | null = null;
  /** The cache mark that requests carry for a batch that waits for it or was applied under it (src/cache-mark.ts). */
  let pass: Pass | null = null;
  /** Whether the latest request seen had room for a cache mark. */
  let markable = false;

  // What a find call is checked against before the host coerces its arguments: the literal and the cursor are
  // searched as given, never as a converted value. Fields of the other actions are not its concern.
  const findArguments = Type.Object({ action: Type.Literal("find"), query: Type.String({ minLength: 1, maxLength: MAX_FIND_QUERY_CHARS }),
    offset: Type.Optional(Type.Integer({ minimum: 0 })), limit: Type.Optional(Type.Integer({ minimum: 1, maximum: MAX_FIND_ITEMS })) });
  // One flat object. A root union reaches Anthropic models as an empty parameter list (pi-ai's anthropic-messages
  // convertTools keeps only top-level properties), so the model would have to guess every argument from the
  // description. Which fields an action needs and their ranges are checked in execute and by recallArchive.
  const parametersWith = (queryText: string, modeText: string) => Type.Object({
    action: Type.Unsafe<RecallRequest["action"]>({ type: "string", enum: ["list", "read", "find"] }),
    query: Type.Optional(Type.String({ description: queryText })),
    mode: Type.Optional(Type.String({ description: modeText })),
    entryId: Type.Optional(Type.String({ description: "read (required): an entry's entryId, from list or a find hit" })),
    sha256: Type.Optional(Type.String({ description: "read (required): that entry's sha256" })),
    offset: Type.Optional(Type.Integer({ description: "list: entries to skip; find: matches or hits to skip; read: UTF-16 offset into the JSON (default 0)" })),
    limit: Type.Optional(Type.Integer({ description: `list: entries (default ${DEFAULT_LIST_ITEMS}, at most ${MAX_LIST_ITEMS}); find: matches or hits (default ${DEFAULT_FIND_ITEMS}, at most ${MAX_FIND_ITEMS}); read: UTF-16 characters (default ${DEFAULT_READ_CHARS}, at most ${MAX_READ_CHARS})` })),
  }, { additionalProperties: false });
  const parameters = parametersWith(QUERY_TEXT, MODE_TEXT);
  /** The request an action's own fields make; a field of another action is ignored, since some models fill every optional field of a flat schema. */
  const requestOf = (params: Static<typeof parameters>): RecallRequest | HybridFindRequest => {
    // A null is an argument left out, here as in prepareArguments.
    const or = (value: number | null | undefined, fallback: number): number => value === undefined || value === null ? fallback : value;
    const offset = or(params.offset, 0);
    if (params.action === "list") return { action: "list", offset, limit: or(params.limit, DEFAULT_LIST_ITEMS) };
    if (params.action === "find") {
      if (params.query === undefined || params.query === null) throw new Error("find requires query: the literal to look for");
      const modes = hybrid === null ? FIND_MODES : HYBRID_FIND_MODES;
      const mode = params.mode === undefined || params.mode === null ? "literal" : modes.find((known) => known === params.mode);
      if (mode === undefined) throw new Error(`find mode must be one of: ${modes.join(", ")}`);
      return { action: "find", mode, query: params.query, offset, limit: or(params.limit, DEFAULT_FIND_ITEMS) };
    }
    if (params.entryId === undefined || params.entryId === null || params.sha256 === undefined || params.sha256 === null) throw new Error("read requires entryId and sha256, as list or a find hit gives them");
    return { action: "read", entryId: params.entryId, sha256: params.sha256, offset, limit: or(params.limit, DEFAULT_READ_CHARS) };
  };
  const recallTool = (description: string, declared: typeof parameters) => defineTool({
    name: RECALL_TOOL, label: "Recall context archive", description, parameters: declared,
    annotations: { readOnlyHint: true, destructiveHint: false, idempotentHint: true, openWorldHint: false },
    prepareArguments(args) {
      if (typeof args === "object" && args !== null && "action" in args && args.action === "find") {
        const { action, query, offset, limit } = args as Record<string, unknown>;
        // A null is an argument left out, as the host reads it: a model that fills every optional field sends them.
        const given = Object.fromEntries(Object.entries({ action, query, offset, limit }).filter(([, value]) => value !== undefined && value !== null));
        if (!Check(findArguments, given)) throw new Error("Invalid find arguments: use a literal string and integer pagination");
      }
      return args as Static<typeof parameters>;
    },
    async execute(_id, params, signal, _onUpdate, ctx) {
      const index = search.at(searchDirectory(ctx));
      const branch = ctx.sessionManager.getBranch();
      const request = requestOf(params);
      // Only a session whose hybrid switch is on makes a hybrid request.
      const result = request.action === "find" && request.mode === "hybrid"
        ? await recallArchiveHybrid(ledger, hybridOf(), branch, request, signal === undefined ? NEVER_ABORTED : signal)
        : recallArchiveThrough(ledger, index, branch, request);
      return { content: [{ type: "text", text: JSON.stringify(result) }], details: result };
    },
  });
  const plainRecall = recallTool(RECALL_DESCRIPTION, parameters);
  /** The tool as it is registered now: the plain one, or the one of a session whose hybrid switch is on. */
  let recall = plainRecall;
  function hybridOf(): ArchiveHybrid {
    if (hybrid === null) throw new Error("Context archive invariant violated: a hybrid request without the hybrid mode");
    return hybrid;
  }
  /** Ends the hybrid mode of the session that is over, with its step in flight. */
  function releaseHybrid(): void {
    if (hybrid === null) return;
    hybrid.release();
    hybrid = null;
  }
  /** Asks whether the hybrid mode is on in the session that starts, and registers the tool that says so where it is not the one registered. */
  function startHybrid(): void {
    const opening = hybridSource();
    hybridFault = opening.kind === "faulty" ? opening.reason : null;
    hybrid = opening.kind === "on" ? new ArchiveHybrid(opening.ports, search) : null;
    const tool = hybrid === null ? plainRecall : recallTool(HYBRID_RECALL_DESCRIPTION, parametersWith(HYBRID_QUERY_TEXT, HYBRID_MODE_TEXT));
    if (tool === recall) return;
    recall = tool;
    pi.registerTool({ ...recall, exposure: visible ? "direct" : "hidden" });
  }
  pi.registerTool({ ...recall, exposure: "hidden" });

  function warn(ctx: ExtensionContext, message: string): void {
    if (lastWarning !== message) ctx.ui.notify(`Context archive: ${message}`, "error");
    lastWarning = message;
  }
  function publish(ctx: ExtensionContext): void {
    if (mode.kind === "ready" && !mode.effective.enabled) {
      ctx.ui.setWidget(BADGE_KEY, undefined);
      return;
    }
    const fault = mode.kind === "fault";
    const controller = statusView;
    const badge: BorderBadge = { glyph: BADGE_GLYPH, state: fault ? "attention" : "settled", label: fault ? "!" : "", compact: fault ? "!" : "" };
    ctx.ui.setWidget(BADGE_KEY, (_tui, theme) => ({
      render: (width) => [borderBadge(theme, badge, width)],
      renderCompact: (width) => borderBadgeCompact(theme, badge, width),
      invalidate() {},
      handleMouse: (event) => {
        if (event.type !== "click" || event.button !== "left" || ctx.mode !== "tui" || !ctx.hasUI) return undefined;
        void showStatus(ctx, controller).catch((error: unknown) => warn(ctx, String(error)));
        return { handled: true };
      },
    }), { placement: "borderBottomLeft", order: BORDER_ORDER.archive });
  }
  function refresh(ctx: ExtensionContext, reconcileTools: boolean): boolean {
    return refreshOn(ctx, ctx.sessionManager.getBranch(), reconcileTools);
  }
  /** `branch` is the session's current branch: a handler that needs it anyway reads it once. */
  function refreshOn(ctx: ExtensionContext, branch: SessionEntry[], reconcileTools: boolean): boolean {
    try {
      const snapshot = configuration.read(ctx);
      const defaults = { enabled: resolveScopedSetting(snapshot, 'enabled', 'global').value, ...resolveScopedSetting(snapshot, 'thresholds', 'global').value };
      const effective = { enabled: snapshot.values.enabled, ...snapshot.values.thresholds };
      mode = { kind: "ready", defaults, snapshot, effective };
      lastWarning = null;
    } catch (error) {
      mode = { kind: "fault", message: String(error) };
      warn(ctx, `${mode.message}; automatic archival stopped. Check global defaults at ${preferences.path} and session setting records.`);
    }
    const hasArchives = branch.some((e) => e.type === "custom" && e.customType === ARCHIVE_TYPE);
    const wanted = (mode.kind === "ready" && mode.effective.enabled) || hasArchives;
    const changed = visible !== wanted;
    if (changed) {
      pi.registerTool({ ...recall, exposure: wanted ? "direct" : "hidden" });
      visible = wanted;
    }
    if (changed || reconcileTools) {
      const active = pi.getActiveTools().filter((name) => name !== RECALL_TOOL);
      pi.setActiveTools(wanted ? [...active, RECALL_TOOL] : active);
    }
    publish(ctx);
    return mode.kind === "ready" && mode.effective.enabled;
  }
  function fail(ctx: ExtensionContext, error: unknown): never {
    mode = { kind: "fault", message: String(error) };
    publish(ctx);
    warn(ctx, `${mode.message}; operation aborted rather than reducing unverifiable evidence.`);
    ctx.abort();
    throw error;
  }
  function boundary(event: BoundaryState, ctx: ExtensionContext): { entries: SessionBoundaryDraft[] } | undefined {
    try {
      const branch = ctx.sessionManager.getBranch();
      const enabled = refreshOn(ctx, branch, false);
      if (event.outcome !== "completed" || (ctx.signal !== undefined && ctx.signal.aborted)) return;
      // Preview includes earlier extensions' drafts; never compete for their targets.
      const competing = new Set(event.entries.filter((e) => e.type === "context_edit").map((e) => e.targetId));
      let additions: SessionBoundaryDraft[];
      let planned: PlannedOriginal[] = [];
      if (!enabled || mode.kind === "fault") {
        pass = null;
        additions = restoreArchiveWith(ledger, branch, event.context.contextEntries).filter((e) => e.type !== "context_edit" || !competing.has(e.targetId));
      } else {
        const usage = ctx.getContextUsage();
        const contextWindow = usage === undefined ? ctx.model === undefined ? 0 : ctx.model.contextWindow : usage.contextWindow;
        if (!Number.isFinite(contextWindow) || contextWindow <= 0) {
          pass = null;
          lastReason = "model context capacity unknown; no archival";
          return;
        }
        if (!pi.getActiveTools().includes(RECALL_TOOL)) { pass = null; lastReason = "recall tool inactive; no archival"; return; }
        // Pi invalidates usage after persisted edits/compaction, but not earlier handlers' pending drafts.
        const invalidatesUsage = event.entries.some((e) => e.type === "context_edit" || e.type === "compaction");
        const addedTokens = event.entries.reduce((n, e) => e.type === "custom_message"
          ? n + estimateTokens({ role: "custom", customType: e.customType, content: e.content, display: e.display, timestamp: 0 }) : n, 0);
        const contextTokens = usage === undefined || usage.tokens === null || invalidatesUsage ? null : usage.tokens + addedTokens;
        const policy = { ...DEFAULT_POLICY, highWatermark: mode.effective.highWatermark, lowWatermark: mode.effective.lowWatermark };
        const payloads = new Map<string, string>();
        const plan = planArchiveWith(keepingPayloads(ledger, payloads), branch, event.context.contextEntries, contextWindow, policy, { tokens: contextTokens, protectedTargets: competing });
        // The request after a batch reads the prompt cache only up to a mark that a request before the batch carried.
        const decision = decidePass(pass, firstChanged(plan.entries, branch), latestAnswer(branch), markable);
        pass = decision.pass;
        const waits = plan.entries.length > 0 && !decision.apply;
        // A batch that no request marked the cache for says so beside its manifests.
        additions = waits ? [] : decision.apply && decision.pass === null ? [...plan.entries, { type: "custom", customType: MARK_TYPE, data: UNMARKED_BATCH }] : plan.entries;
        lastReason = waits ? `${plan.reason}; applied after one request that marks the prompt cache before it` : plan.reason;
        planned = plannedOriginals(additions, (id) => ctx.sessionManager.getEntry(id), payloads);
      }
      // The index is filled here and nowhere else. The branch was verified just above, by the restoration or the plan.
      const archives = archivesOnBranch(branch, ledger);
      search.at(searchDirectory(ctx)).fill(planned, archives);
      if (hybrid !== null) hybrid.boundary([...archives, ...planned]);
      if (additions.length > 0) return { entries: [...event.entries, ...additions] };
    } catch (error) {
      return fail(ctx, error);
    }
  }

  /**
   * What both status presentations read from the session: branch archive count and Pi's context usage. Each walks
   * a copy of the branch, and the /pony overview reads the status every second: they are derived once per state
   * of the session and model.
   */
  const observed = new SessionMemo<{ archived: number; tokens: number | null; contextWindow: number }>();
  function observe(ctx: ExtensionContext): { archived: number; tokens: number | null; contextWindow: number } {
    return observed.read(journalOf(ctx.sessionManager), ctx.model, () => {
      const catalog = recallArchiveWith(ledger, ctx.sessionManager.getBranch(), { action: "list", offset: 0, limit: 1 });
      if (!("total" in catalog)) throw new Error("Archive catalog invariant violated");
      const usage = ctx.getContextUsage();
      const contextWindow = usage === undefined ? ctx.model === undefined ? 0 : ctx.model.contextWindow : usage.contextWindow;
      return { archived: catalog.total, tokens: usage === undefined ? null : usage.tokens, contextWindow };
    });
  }
  function status(ctx: ExtensionContext): ArchiveStatus {
    if (mode.kind === "fault") return { kind: "fault", message: mode.message, globalPath: preferences.path };
    const { archived, tokens, contextWindow } = observe(ctx);
    const { snapshot } = mode;
    return { kind: "ready", enabled: mode.effective.enabled, enabledSource: snapshot.sources.enabled,
      thresholds: { highWatermark: mode.effective.highWatermark, lowWatermark: mode.effective.lowWatermark }, thresholdsSource: snapshot.sources.thresholds,
      archived, tokens, contextWindow: Number.isFinite(contextWindow) && contextWindow > 0 ? contextWindow : null,
      globalPath: preferences.path, cwd: ctx.cwd, projectPath: snapshot.targets.project, projectTrusted: snapshot.projectTrusted };
  }
  /** The host's search settings for a pane. A port that fails is an answer too: nothing of a pane's reading is thrown. */
  async function embeddingFor(panes: HybridPanes): Promise<EmbeddingReading> {
    try {
      return await panes.embedding();
    } catch (error) {
      return { kind: "refused", reason: error instanceof Error ? error.message : String(error) };
    }
  }
  /** What the status pane shows of the hybrid mode: the switch as it stands, the session's half, and the service while either is on. */
  async function hybridState(panes: HybridPanes): Promise<HybridPaneState> {
    const place = panes.place();
    const session = hybrid === null ? null : hybrid.status();
    return { place, session, embedding: place.read.kind === "on" || session !== null ? await embeddingFor(panes) : null };
  }
  /** Command and badge open the same pane; its content is read when it opens, not when it closes. */
  function showStatus(ctx: ExtensionContext, view: CustomViewToggle): Promise<void> {
    const host = (tui: { terminal: { rows: number }; requestRender(): void }, theme: ArchiveStatusHost["theme"], keys: ArchiveStatusHost["keys"], done: () => void): ArchiveStatusHost =>
      ({ theme, keys, rows: () => tui.terminal.rows, requestRender: () => tui.requestRender(), close: done });
    if (hybridPanes === null) return view.toggle(ctx.ui, (tui, theme, keys, done) => archiveStatusView({ status: status(ctx), text: statusText(ctx), home: homedir() }, host(tui, theme, keys, done)));
    const panes = hybridPanes;
    return view.toggle(ctx.ui, async (tui, theme, keys, done) => {
      // A fault of this reading is reported, and the pane opens with the archive's own facts.
      let shown: HybridPaneState | undefined;
      try {
        shown = await hybridState(panes);
      } catch (error) {
        warn(ctx, `the hybrid switch could not be read for the status pane: ${String(error)}`);
      }
      return archiveStatusView({ status: status(ctx), text: statusText(ctx), home: homedir(), hybrid: shown }, host(tui, theme, keys, done));
    });
  }
  function statusText(ctx: ExtensionContext): string {
    const enabled = mode.kind === "ready" && mode.effective.enabled;
    const { archived, tokens, contextWindow } = observe(ctx);
    const pressure = mode.kind === "fault" ? "Threshold status unavailable due to settings error.\n" : Number.isFinite(contextWindow) && contextWindow > 0
      ? `Pi context usage: ${tokens === null ? "unknown" : tokens} / ${contextWindow} tokens; archive trigger ${Math.ceil(contextWindow * mode.effective.highWatermark)} (${formatPercent(mode.effective.highWatermark)}), release toward ${Math.ceil(contextWindow * mode.effective.lowWatermark)} (${formatPercent(mode.effective.lowWatermark)}).\n`
      : `Effective thresholds: trigger ${formatPercent(mode.effective.highWatermark)}, release toward ${formatPercent(mode.effective.lowWatermark)}; model context capacity unknown.\n`;
    const source = mode.kind === "fault" ? "settings error" : mode.snapshot.sources.enabled === 'project' ? 'project override' : mode.snapshot.sources.enabled !== 'session' ? "inherited global default" : `session override; global default ${mode.defaults.enabled ? "ON" : "OFF"}`;
    const thresholdSource = mode.kind === "fault" ? "" : `Threshold source: ${mode.snapshot.sources.thresholds === 'project' ? 'project override' : mode.snapshot.sources.thresholds !== 'session' ? "inherited global defaults" : "session override"}; global defaults ${formatPercent(mode.defaults.highWatermark)} / ${formatPercent(mode.defaults.lowWatermark)}.\n`;
    return `Context archive: ${mode.kind === "fault" ? "ERROR" : enabled ? "ON" : "OFF"} (${source})\n` +
      `${archived} archived entries on this branch. Last boundary: ${lastReason}.\n` + pressure + thresholdSource +
      (enabled ? "Automatic selection begins at a completed-turn boundary; no summarizer calls.\n" : "No new archival. Retained originals reach future requests; native restoration waits for the next completed boundary. Independent Pi compaction is not undone.\n") +
      `Global defaults: ${preferences.path}` + (mode.kind === 'ready' ? `\nEffective sources: enabled=${mode.snapshot.sources.enabled}; thresholds=${mode.snapshot.sources.thresholds}.\nProject settings: ${mode.snapshot.targets.project}${mode.snapshot.projectTrusted ? '' : ' (ignored: untrusted)'}` : '') +
      `\n${search.at(searchDirectory(ctx)).statusLine()}` +
      (hybrid !== null ? `\n${hybrid.statusLine()}` : hybridFault !== null ? `\nHybrid search: off; ${HYBRID_SWITCH_FILENAME} is faulty: ${hybridFault}.` : "");
  }

  pi.registerCommand("context-archive", {
    description: "Move old tool output out of context: on/off, thresholds",
    getArgumentCompletions: completeArchiveArguments,
    handler: async (args, ctx) => {
      if (args.trim().toLowerCase() === 'settings') {
        if (hybridPanes === null || ctx.mode !== "tui" || !ctx.hasUI) {
          await settingsView.show(ctx, () => createArchiveSettingsController(configuration, ctx, () => { refresh(ctx, true); }), { title: 'Context archive settings' });
          return;
        }
        // The host's search settings are read here, when the pane opens. A session start that comes meanwhile disposes the view, which then shows nothing.
        const view = settingsView, panes = hybridPanes;
        const embedding = await embeddingFor(panes);
        await view.show(ctx, () => createArchiveSettingsControllerWith(configuration, ctx, () => { refresh(ctx, true); }, { panes, embedding, sessionOn: () => hybrid !== null }), { title: 'Context archive settings' });
        return;
      }
      const scoped = parseScopedToggleCommand(args);
      if (scoped !== null && parseToggleCommand(args) === null) {
        try {
          const change = scoped.enabled === null ? { key: 'enabled' as const, op: 'inherit' as const } : { key: 'enabled' as const, op: 'set' as const, value: scoped.enabled };
          configuration.apply(ctx, scoped.scope, [change], ctx.signal === undefined ? new AbortController().signal : ctx.signal);
          refresh(ctx, true); ctx.ui.notify(statusText(ctx), 'info');
        } catch (error) { warn(ctx, String(error)); }
        return;
      }
      const words = args.trim().toLowerCase().split(/\s+/);
      const action = words[0];
      if (action === 'project' && words[1] === 'thresholds') {
        try {
          const value = words.length === 3 && words[2] === 'inherit' ? null : words.length === 4 && words.slice(2).every(word => /^(?:\d+(?:\.\d+)?|\.\d+)$/.test(word)) ? validateThresholds({ highWatermark: Number(words[2]) / 100, lowWatermark: Number(words[3]) / 100 }) : undefined;
          if (value === undefined) throw new Error('Usage: /context-archive project thresholds HIGH LOW|inherit');
          const change = value === null ? { key: 'thresholds' as const, op: 'inherit' as const } : { key: 'thresholds' as const, op: 'set' as const, value };
          configuration.apply(ctx, 'project', [change], ctx.signal === undefined ? new AbortController().signal : ctx.signal);
          refresh(ctx, true); ctx.ui.notify(statusText(ctx), 'info');
        } catch (error) { warn(ctx, String(error)); }
        return;
      }
      const toggle = parseToggleCommand(args);
      const thresholdAction = words.length === 3 && action === "thresholds";
      const inheritThresholdAction = words.length === 2 && action === "thresholds" && words[1] === "inherit";
      const defaultThresholdAction = words.length === 4 && action === "default" && words[1] === "thresholds";
      const statusAction = toggle !== null && toggle.kind === "status";
      if (toggle === null && !thresholdAction && !inheritThresholdAction && !defaultThresholdAction) {
        ctx.ui.notify("Usage: /context-archive [on|off|inherit|default on|default off|thresholds HIGH LOW|thresholds inherit|default thresholds HIGH LOW|status]", "warning"); return;
      }
      try {
        if (toggle !== null && toggle.kind === "session") pi.appendEntry(SESSION_SETTING_TYPE, sessionEnabledData(ctx.sessionManager.getSessionId(), toggle.enabled));
        if (toggle !== null && toggle.kind === "default") preferences.writeOverrides({ ...preferences.readOverrides(), enabled: toggle.enabled });
        if (thresholdAction || defaultThresholdAction) {
          const values = words.slice(defaultThresholdAction ? 2 : 1);
          if (!values.every((word) => /^(?:\d+(?:\.\d+)?|\.\d+)$/.test(word))) throw new Error("Thresholds must be numeric percentages: 0 <= LOW < HIGH <= 100");
          const thresholds = validateThresholds({ highWatermark: Number(values[0]) / 100, lowWatermark: Number(values[1]) / 100 });
          if (defaultThresholdAction) preferences.writeOverrides({ ...preferences.readOverrides(), thresholds });
          else pi.appendEntry(SESSION_THRESHOLDS_TYPE, { version: 1, sessionId: ctx.sessionManager.getSessionId(), thresholds });
        }
        if (inheritThresholdAction) pi.appendEntry(SESSION_THRESHOLDS_TYPE, { version: 1, sessionId: ctx.sessionManager.getSessionId(), thresholds: null });
        refresh(ctx, !statusAction);
        if (statusAction && ctx.mode === "tui" && ctx.hasUI) await showStatus(ctx, statusView);
        else ctx.ui.notify(statusText(ctx), "info");
      } catch (error) { warn(ctx, String(error)); }
    },
  });
  // The /pony overview, when it is loaded, lists this entry; the commands are the ones registered above.
  providePonyEntry<ExtensionContext>(pi.events, {
    id: "context-archive", title: "Context archive", glyph: BADGE_GLYPH, order: PONY_ORDER.archive,
    actions: [{ key: PONY_ENTER, label: "status", command: "context-archive" }, { key: "s", label: "settings", command: "context-archive settings" }],
    summary: (ctx) => archiveOverview(status(ctx), homedir()),
  });
  pi.on("session_start", (_event, ctx) => { releaseHybrid(); search.close(); startHybrid(); statusView.dispose(); statusView = new CustomViewToggle(); settingsView.dispose(); settingsView = newArchiveSettingsView(); lastReason = "no boundary evaluated"; pass = null; markable = false; refresh(ctx, true); });
  pi.on("session_tree", (_event, ctx) => { settingsView.dispose(); settingsView = newArchiveSettingsView(); lastReason = "no boundary evaluated"; pass = null; refresh(ctx, true); });
  pi.on("context", (event, ctx) => {
    handedOver = null;
    try {
      const branch = ctx.sessionManager.getBranch();
      const enabled = refreshOn(ctx, branch, false);
      if (!enabled) return { messages: restoreRequestWith(ledger, branch, event.messages) };
      recallArchiveWith(ledger, branch, { action: "list", offset: 0, limit: 1 });
      handedOver = branch;
    } catch (error) { return fail(ctx, error); }
  });
  // Acts only on what the `context` handler of the same request handed over: with nothing there, pi skipped that
  // handler or the request did not end ON in it. An economy, with no abort of its own: pi reports what it throws and
  // sends the request as it was.
  pi.on("context_with_system", (event) => {
    const branch = handedOver;
    handedOver = null;
    if (branch === null) return;
    const messages = stripStaleThinking(branch, event.messages);
    if (messages !== event.messages) return { messages };
  });
  // What it is given is the request as the provider's adapter built it from the context above.
  pi.on("before_provider_request", (event) => {
    const room = markRoom(event.payload);
    markable = room !== null;
    if (pass === null) return;
    const payload = event.payload as Record<string, unknown>;
    // The first request that can carry the mark says where it stands; the requests after it keep that place, also
    // when the batch has taken the thinking blocks that decided it, or a message has ended the turn since.
    if (room !== null && pass.opening === null) pass = { ...pass, opening: turnAtStake(payload, pass.key) };
    const place = room === null ? "no room" : markPlace(payload, pass.key, pass.opening === true);
    // Why a request after a batch read little cannot be told from its usage: each request that was to carry the mark says what it sent.
    pi.appendEntry(MARK_TYPE, markRecord(payload, place, pass.applied));
    if (room === null || typeof place === "string") return;
    const marked = markAt(payload, place, room.cacheControl);
    if (marked !== payload) return marked;
  });
  pi.on("turn_end", boundary);
  pi.on("agent_before_settle", boundary);
  pi.on("session_shutdown", (_event, ctx) => { settingsView.dispose(); statusView.dispose(); ledger.forget(); releaseHybrid(); search.close(); handedOver = null; pass = null; markable = false; ctx.ui.setWidget(BADGE_KEY, undefined); });
}

export default function (pi: ExtensionAPI): void {
  const agentDirectory = getAgentDir();
  registerContextArchiveWithPanes(pi, new FilePreferenceStore(join(agentDirectory, PREFERENCE_FILENAME)), SYSTEM_SEARCH_PORTS, systemHybrid(agentDirectory), systemHybridPanes(agentDirectory));
}
