/**
 * ponygirls-compaction: compaction statistics, and compaction settings by session, project and
 * global scope on top of what settings.json gives.
 *
 * The extension supplies settings (`compaction_settings`) and records what Pi's compaction did.
 * It writes no summary and returns nothing from `session_before_compact`: Pi compacts.
 */
import { homedir } from "node:os";
import { join } from "node:path";
import { getAgentDir, type ExtensionAPI, type ExtensionContext } from "@earendil-works/pi-coding-agent";
import { SessionMemo, journalOf } from "@ponygirls/pi-settings";
import { BORDER_ORDER, CustomViewToggle, PONY_ENTER, PONY_ORDER, ScopedSettingsView, borderBadge, borderBadgeCompact, providePonyEntry, type BorderBadge } from "@ponygirls/pi-ui";
import { USAGE, completeCompactionArguments, parseCompactionCommand } from "./src/complete.ts";
import { ATTEMPT_TYPE, branchStatistics, cutErrorText, lastAutomaticFailure, newestCompactionEntry, summarySizes, usageFacts,
  type AttemptRecord, type BranchStatistics, type ModelRecord, type SettingsRecord, type Trigger } from "./src/records.ts";
import { resolveCompaction, settingsOverride, type BaseSettings, type ModelFacts, type Resolution, type SettingsOverride } from "./src/resolve.ts";
import { CompactionSettings, createCompactionSettingsController, projectSettingsPath, type CompactionStores } from "./src/settings.ts";
import { DEFAULTS_FILENAME, FileDefaultsStore, FileOverrideStore, GLOBAL_FILENAME } from "./src/stores.ts";
import type { CompactionKey, ThinkingLevel } from "./src/values.ts";
import { compactionFacts, compactionOverview, compactionStatusView, compactionText, type CompactionStatus } from "./src/view.ts";

export const BADGE_KEY = "compaction";
const BADGE_GLYPH = "🗜️";
/** Width of the status text where there is no terminal to measure. */
const TEXT_WIDTH = 100;
const FIELD_LABELS: Readonly<Record<CompactionKey, string>> = { compactAt: "Compact at", summaryTokens: "Summary limit", thinkingLevel: "Thinking", keepRecentTokens: "Keep recent" };

export interface CompactionOptions {
  readonly stores: CompactionStores;
  /** Milliseconds since the epoch: start and end times of attempts, and "ago" in the pane. */
  readonly clock: () => number;
  /** IANA zone of the absolute times in the attempts table; undefined: the process's zone. */
  readonly timeZone: string | undefined;
  readonly home: string;
}

/** What `session_before_compact` showed of an attempt, kept until the attempt ends. */
interface Started {
  reason: Trigger;
  startedAt: number;
  tokensBefore: number;
  splitTurn: boolean;
  settings: SettingsRecord;
  model: ModelRecord | null;
  thinkingLevel: ThinkingLevel;
}

type Badge = "none" | "failed" | "fault";

export function registerCompaction(pi: ExtensionAPI, options: CompactionOptions): void {
  const { stores, clock } = options;
  const configuration = new CompactionSettings(pi, stores);
  let statusView = new CustomViewToggle();
  let settingsView = new ScopedSettingsView("fullscreen");
  /** A stored value that could not be read at the last resolution; while set, nothing is given to Pi. */
  let fault: string | null = null;
  let started: Started | null = null;
  /** Pi's back-off after a failed automatic attempt, as the failure event stated it. Not kept across restarts. */
  let resumeAtTokens: number | null = null;
  let badge: Badge | null = null;
  let lastWarning: string | null = null;
  /**
   * What a status shows of the session itself. Pi's context usage and the statistics each walk a copy of the
   * branch, and the /pony overview reads the status every second: they are derived once per state of the session
   * and model.
   */
  const sessionFacts = new SessionMemo<{ tokens: number | null; statistics: BranchStatistics }>();

  function warn(ctx: ExtensionContext, message: string): void {
    if (lastWarning !== message) ctx.ui.notify(`Compaction: ${message}`, "error");
    lastWarning = message;
  }
  function modelFacts(ctx: ExtensionContext): ModelFacts {
    return ctx.model === undefined ? { id: "", contextWindow: 0 } : { id: ctx.model.id, contextWindow: ctx.model.contextWindow };
  }
  /** Reads the layers and resolves them; a value that cannot be read sets the fault and gives null. */
  function resolve(ctx: ExtensionContext, base: BaseSettings, model: ModelFacts): Resolution | null {
    const before = fault;
    let resolution: Resolution | null = null;
    try {
      resolution = resolveCompaction(configuration.read(ctx), base, model);
      fault = null;
      lastWarning = null;
    } catch (error) {
      fault = error instanceof Error ? error.message : String(error);
      warn(ctx, `${fault}. Nothing is given to Pi until it is repaired: settings.json alone decides.`);
    }
    // Every reading of the layers (a threshold check, the status pane, the settings pane, a command) keeps the badge true.
    if ((fault === null) !== (before === null)) publish(ctx, false);
    return resolution;
  }

  /** The badge is shown only for what needs the user: a fault, or an automatic attempt that failed with no compaction since. */
  function publish(ctx: ExtensionContext, force: boolean): void {
    const next: Badge = fault !== null ? "fault" : lastAutomaticFailure(ctx.sessionManager.getBranch()) ? "failed" : "none";
    if (!force && next === badge) return;
    badge = next;
    if (next === "none") { ctx.ui.setWidget(BADGE_KEY, undefined); return; }
    const shown: BorderBadge = { glyph: BADGE_GLYPH, state: "attention", label: next === "fault" ? "settings fault" : "failed", compact: "!" };
    const view = statusView;
    ctx.ui.setWidget(BADGE_KEY, (_tui, theme) => ({
      render: (width) => [borderBadge(theme, shown, width)],
      renderCompact: (width) => borderBadgeCompact(theme, shown, width),
      invalidate() {},
      handleMouse: (event) => {
        if (event.type !== "click" || event.button !== "left" || ctx.mode !== "tui" || !ctx.hasUI) return undefined;
        void showStatus(ctx, view).catch((error: unknown) => warn(ctx, String(error)));
        return { handled: true };
      },
    }), { placement: "borderBottomLeft", order: BORDER_ORDER.compaction });
  }
  function refresh(ctx: ExtensionContext, force: boolean): Resolution | null {
    const resolution = resolve(ctx, ctx.getCompactionSettings(), modelFacts(ctx));
    publish(ctx, force);
    return resolution;
  }

  function status(ctx: ExtensionContext): CompactionStatus {
    const base = ctx.getCompactionSettings();
    const resolution = resolve(ctx, base, modelFacts(ctx));
    const session = sessionFacts.read(journalOf(ctx.sessionManager), ctx.model, () => {
      const usage = ctx.getContextUsage();
      return { tokens: usage === undefined ? null : usage.tokens, statistics: branchStatistics(ctx.sessionManager.getBranch()) };
    });
    return {
      fault, enabled: base.enabled, tokens: session.tokens,
      model: ctx.model === undefined ? null : { id: ctx.model.id, contextWindow: ctx.model.contextWindow, maxTokens: ctx.model.maxTokens },
      resolution, sessionLevel: pi.getThinkingLevel(), statistics: session.statistics, resumeAtTokens,
      now: clock(), timeZone: options.timeZone, home: options.home, cwd: ctx.cwd, globalPath: stores.global.path,
      projectPath: projectSettingsPath(ctx.cwd), defaultsPath: stores.defaults.path, projectTrusted: ctx.isProjectTrusted() === true,
    };
  }
  /** Command and badge open the same pane; its content is read when it opens. */
  function showStatus(ctx: ExtensionContext, view: CustomViewToggle): Promise<void> {
    return view.toggle(ctx.ui, (tui, theme, keys, done) => compactionStatusView(status(ctx),
      { theme, keys, rows: () => tui.terminal.rows, requestRender: () => tui.requestRender(), close: done }));
  }

  function record(ctx: ExtensionContext, entry: AttemptRecord): void {
    try { pi.appendEntry(ATTEMPT_TYPE, entry); } catch (error) { warn(ctx, `attempt not recorded: ${String(error)}`); }
  }
  /** The beginning of the attempt that is ending, when this extension saw one for the same trigger. */
  function takeStarted(reason: Trigger): Started | null {
    const seen = started !== null && started.reason === reason ? started : null;
    started = null;
    return seen;
  }
  function attemptBase(reason: Trigger, seen: Started | null): Pick<AttemptRecord, "version" | "startedAt" | "endedAt" | "trigger" | "tokensBefore" | "model" | "thinkingLevel" | "settings" | "splitTurn"> {
    return {
      version: 1, startedAt: seen === null ? null : seen.startedAt, endedAt: clock(), trigger: reason,
      tokensBefore: seen === null ? null : seen.tokensBefore, model: seen === null ? null : seen.model,
      thinkingLevel: seen === null ? null : seen.thinkingLevel, settings: seen === null ? null : seen.settings, splitTurn: seen === null ? null : seen.splitTurn,
    };
  }

  pi.registerCommand("compaction", {
    description: "Compaction statistics and settings by scope",
    getArgumentCompletions: completeCompactionArguments,
    handler: async (args, ctx) => {
      let command: ReturnType<typeof parseCompactionCommand>;
      try { command = parseCompactionCommand(args); } catch (error) {
        ctx.ui.notify(`${error instanceof Error ? error.message : String(error)}. ${USAGE}`, "warning");
        return;
      }
      if (command.kind === "status") {
        refresh(ctx, false);
        if (ctx.mode === "tui" && ctx.hasUI) await showStatus(ctx, statusView);
        else ctx.ui.notify(compactionText(status(ctx), TEXT_WIDTH), "info");
        return;
      }
      if (command.kind === "settings") {
        await settingsView.show(ctx, () => createCompactionSettingsController({
          snapshot: () => {
            const resolution = resolve(ctx, ctx.getCompactionSettings(), modelFacts(ctx));
            if (resolution === null) throw new Error(fault ?? "Compaction settings not read");
            return { ...resolution.layers, targets: { global: stores.global.path, project: projectSettingsPath(ctx.cwd), session: ctx.sessionManager.getSessionId() } };
          },
          contextWindow: () => modelFacts(ctx).contextWindow,
          apply: (scope, changes, signal) => configuration.apply(ctx, scope, changes, signal),
          applied: () => { refresh(ctx, false); },
        }, ctx.ui), { title: "Compaction settings" });
        return;
      }
      try {
        configuration.apply(ctx, command.scope, [command.change], ctx.signal === undefined ? new AbortController().signal : ctx.signal);
      } catch (error) {
        warn(ctx, error instanceof Error ? error.message : String(error));
        return;
      }
      if (refresh(ctx, false) === null) {
        // The fault was announced when it was first seen; say that this change did not end it.
        ctx.ui.notify(`Compaction: the change is stored, the settings fault remains: ${fault ?? "settings not read"}`, "warning");
        return;
      }
      // The value now in force for the changed field, with where it comes from: a change in one scope may be overridden by another.
      const label = FIELD_LABELS[command.change.key];
      const fact = compactionFacts(status(ctx)).groups.flat().find((item) => item.label === label);
      if (fact !== undefined) ctx.ui.notify(`${label}: ${fact.value.map((segment) => segment.text).join(" · ")}`, "info");
    },
  });

  // The /pony overview, when it is loaded, lists this entry; the commands are the ones registered above.
  providePonyEntry<ExtensionContext>(pi.events, {
    id: "compaction", title: "Compaction", glyph: BADGE_GLYPH, order: PONY_ORDER.compaction,
    actions: [{ key: PONY_ENTER, label: "status", command: "compaction" }, { key: "s", label: "settings", command: "compaction settings" }],
    summary: (ctx) => compactionOverview(status(ctx)),
  });

  pi.on("session_start", (_event, ctx) => {
    statusView.dispose(); statusView = new CustomViewToggle();
    settingsView.dispose(); settingsView = new ScopedSettingsView("fullscreen");
    started = null; resumeAtTokens = null; lastWarning = null;
    refresh(ctx, true);
  });
  // Pi drops its back-off when the branch or the model changes.
  pi.on("session_tree", (_event, ctx) => { started = null; resumeAtTokens = null; refresh(ctx, false); });
  pi.on("model_select", () => { resumeAtTokens = null; });

  pi.on("compaction_settings", (event, ctx): SettingsOverride | undefined => {
    const resolution = resolve(ctx, event.base, { id: event.model.id, contextWindow: event.model.contextWindow });
    return resolution === null ? undefined : settingsOverride(resolution, event.base, pi.getThinkingLevel());
  });

  // Nothing is returned here: a result would replace or cancel Pi's compaction.
  pi.on("session_before_compact", (event, ctx) => {
    const { settings } = event.preparation;
    started = {
      reason: event.reason, startedAt: clock(), tokensBefore: event.preparation.tokensBefore, splitTurn: event.preparation.isSplitTurn,
      settings: { reserveTokens: settings.reserveTokens, keepRecentTokens: settings.keepRecentTokens,
        summaryTokens: settings.summaryTokens === undefined ? 0 : settings.summaryTokens, thinkingLevel: settings.thinkingLevel === undefined ? null : settings.thinkingLevel },
      model: ctx.model === undefined ? null : { provider: ctx.model.provider, id: ctx.model.id, contextWindow: ctx.model.contextWindow, maxTokens: ctx.model.maxTokens },
      thinkingLevel: settings.thinkingLevel === undefined ? pi.getThinkingLevel() : settings.thinkingLevel,
    };
  });
  pi.on("session_compact", (event, ctx) => {
    const seen = takeStarted(event.reason);
    // A compaction was stored, whatever can be recorded of it: Pi dropped its back-off.
    resumeAtTokens = null;
    // The entry Pi just saved is the newest on the branch. The event's own entry is the first one whose
    // summary text equals the new summary, which is an older entry when two summaries are the same text.
    const entry = newestCompactionEntry(ctx.sessionManager.getBranch());
    if (entry === null || entry.summary !== event.compactionEntry.summary) {
      warn(ctx, `attempt not recorded: the compaction entry of the success event (${event.compactionEntry.id}) is not the newest on the branch (${entry === null ? "none" : entry.id}) and their summaries differ`);
      publish(ctx, false);
      return;
    }
    record(ctx, {
      ...attemptBase(event.reason, seen), outcome: "ok", stopReason: null, lengthRetries: event.lengthRetries, usage: usageFacts(entry.usage),
      tokensBefore: entry.tokensBefore, summary: summarySizes(entry), resumeAtTokens: null, error: null, compactionEntryId: entry.id, fromExtension: event.fromExtension,
    });
    publish(ctx, false);
  });
  pi.on("session_compact_failed", (event, ctx) => {
    const seen = takeStarted(event.reason);
    // Only a failed threshold attempt changes Pi's back-off; without a resume size Pi started none.
    if (!event.aborted && event.reason === "threshold") resumeAtTokens = event.resumeAtTokens === undefined ? null : event.resumeAtTokens;
    // An attempt begins with session_before_compact. Without that beginning Pi refused or gave up before
    // asking for any summary (/compact with nothing to compact, a recovery that already used its one
    // compaction): not an attempt, so no record, and neither the counts nor the badge change.
    if (seen === null) return;
    record(ctx, {
      ...attemptBase(event.reason, seen), outcome: event.aborted ? "aborted" : "failed",
      stopReason: event.stopReason === undefined ? null : event.stopReason, lengthRetries: null, usage: usageFacts(event.usage), summary: null,
      resumeAtTokens: event.resumeAtTokens === undefined ? null : event.resumeAtTokens,
      error: event.errorMessage === undefined ? null : cutErrorText(event.errorMessage), compactionEntryId: null, fromExtension: event.fromExtension,
    });
    publish(ctx, false);
  });
  pi.on("session_shutdown", (_event, ctx) => { settingsView.dispose(); statusView.dispose(); ctx.ui.setWidget(BADGE_KEY, undefined); });
}

export default function (pi: ExtensionAPI): void {
  const agentDir = getAgentDir();
  registerCompaction(pi, {
    stores: {
      global: new FileOverrideStore(join(agentDir, GLOBAL_FILENAME), "compaction settings"),
      projects: (path) => new FileOverrideStore(path, "project compaction settings"),
      defaults: new FileDefaultsStore(join(agentDir, DEFAULTS_FILENAME)),
    },
    clock: () => Date.now(), timeZone: undefined, home: homedir(),
  });
}
