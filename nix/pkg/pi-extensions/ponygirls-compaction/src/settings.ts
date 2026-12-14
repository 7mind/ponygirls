/**
 * Reads the layers from their stores, applies changes to one scope, and builds the controller of
 * the scoped settings pane.
 */
import { join } from "node:path";
import { CONFIG_DIR_NAME, type ExtensionAPI, type ExtensionContext } from "@earendil-works/pi-coding-agent";
import { ScopedSettingsController, SessionMemo, journalOf, type ScopedSettingChange, type ScopedSettingsScope, type ScopedSettingsSnapshot } from "@ponygirls/pi-settings";
import { formatCompact } from "@ponygirls/pi-ui";
import { windowHolds, type Layers } from "./resolve.ts";
import { PROJECT_FILENAME, SESSION_SETTINGS_TYPE, applyChanges, sessionOverrides, validateChanges, type CompactionChange, type DefaultsStore, type OverrideStore } from "./stores.ts";
import { compactAtEquals, compactAtInputText, decodeCompactAt, decodeKeepRecentTokens, decodeSummaryThinking, decodeSummaryTokens, formatCompactAt,
  formatKeepRecentTokens, formatSummaryThinking, formatSummaryTokens, parseCompactAt, parseKeepRecentTokens, parseSummaryThinking, parseSummaryTokens,
  THINKING_LEVELS, tokenAmountText, type CompactionValues } from "./values.ts";

type Context = Pick<ExtensionContext, "cwd" | "isProjectTrusted" | "sessionManager">;

export interface CompactionStores {
  readonly global: OverrideStore;
  readonly projects: (path: string) => OverrideStore;
  readonly defaults: DefaultsStore;
}

export function projectSettingsPath(cwd: string): string {
  return join(cwd, CONFIG_DIR_NAME, PROJECT_FILENAME);
}

export class CompactionSettings {
  private readonly pi: Pick<ExtensionAPI, "appendEntry">;
  private readonly stores: CompactionStores;
  /** Read before every threshold check and by every status: the journal is walked once per state of the session. */
  private readonly sessionLayer = new SessionMemo<Layers["session"]>();
  constructor(pi: Pick<ExtensionAPI, "appendEntry">, stores: CompactionStores) { this.pi = pi; this.stores = stores; }

  /** The stored layers. Throws when one cannot be read; an untrusted project's file is not opened. */
  read(ctx: Context): Layers {
    const projectTrusted = ctx.isProjectTrusted();
    if (typeof projectTrusted !== "boolean") throw new Error("Project trust unavailable");
    return {
      session: this.sessionLayer.read(journalOf(ctx.sessionManager), null, () => sessionOverrides(ctx.sessionManager.getEntries(), ctx.sessionManager.getSessionId())),
      project: projectTrusted ? this.stores.projects(projectSettingsPath(ctx.cwd)).read() : {},
      global: this.stores.global.read(), projectTrusted, modelDefaults: this.stores.defaults.read(),
    };
  }

  apply(ctx: Context, scope: ScopedSettingsScope, changes: readonly CompactionChange[], signal: AbortSignal): void {
    signal.throwIfAborted();
    const checked = validateChanges(changes), sessionId = ctx.sessionManager.getSessionId(), cwd = ctx.cwd;
    const current = (): void => {
      signal.throwIfAborted();
      if (ctx.sessionManager.getSessionId() !== sessionId || ctx.cwd !== cwd) throw new Error("Compaction settings target changed");
      if (scope === "project" && ctx.isProjectTrusted() !== true) throw new Error("Project settings require a trusted project");
    };
    current();
    if (checked.length === 0) return;
    if (scope === "session") { this.pi.appendEntry(SESSION_SETTINGS_TYPE, { version: 1, sessionId, changes: checked }); return; }
    if (scope !== "global" && scope !== "project") throw new Error("Unknown settings scope");
    const store = scope === "global" ? this.stores.global : this.stores.projects(projectSettingsPath(cwd));
    store.update(before => {
      const next = applyChanges(before, checked);
      current();
      return next;
    });
  }
}

/** What the settings pane needs beside the stores: the layers as resolved for the current model. */
export interface SettingsPaneSource {
  snapshot(): ScopedSettingsSnapshot<CompactionValues>;
  /** The current model's window; zero or less when unknown. */
  contextWindow(): number;
  apply(scope: ScopedSettingsScope, changes: readonly CompactionChange[], signal: AbortSignal): void;
  applied(): void;
}

export function createCompactionSettingsController(source: SettingsPaneSource, ui: Pick<ExtensionContext["ui"], "input">): ScopedSettingsController<CompactionValues> {
  const ask = async <T>(title: string, example: string, signal: AbortSignal, parse: (text: string) => T): Promise<{ kind: "cancel" } | { kind: "set"; value: T }> => {
    const answer = await ui.input(title, example, { signal });
    if (answer === undefined || signal.aborted) return { kind: "cancel" };
    return { kind: "set", value: parse(answer) };
  };
  return new ScopedSettingsController<CompactionValues>({
    fields: {
      compactAt: {
        kind: "value", label: "Compact at", description: "Context size at which automatic compaction starts: a share of the model's window (75%) or tokens (750k).",
        decode: decodeCompactAt, equals: compactAtEquals, format: formatCompactAt,
        edit: (request) => ask("Compact at: a share of the window (75%) or tokens (750k)", compactAtInputText(request.value), request.signal, parseCompactAt),
      },
      summaryTokens: {
        kind: "value", label: "Summary limit", description: "Size the summary is asked to keep to, in tokens of 4 characters; 0 is no limit.",
        decode: decodeSummaryTokens, equals: (left, right) => left === right, format: formatSummaryTokens,
        edit: (request) => ask("Summary limit in tokens (30k); 0 is no limit", tokenAmountText(request.value), request.signal, parseSummaryTokens),
      },
      thinkingLevel: {
        kind: "value", label: "Thinking for summaries", description: "Thinking level of the summary request; \"session\" follows the session's level.",
        decode: decodeSummaryThinking, equals: (left, right) => left === right, format: formatSummaryThinking,
        edit: (request) => ask(`Thinking for summaries: session, ${THINKING_LEVELS.join(", ")}`, request.value, request.signal, parseSummaryThinking),
      },
      keepRecentTokens: {
        kind: "value", label: "Keep recent", description: "Recent tokens kept as they are, not summarised.",
        decode: decodeKeepRecentTokens, equals: (left, right) => left === right, format: formatKeepRecentTokens,
        edit: (request) => ask("Keep recent, in tokens (20k)", tokenAmountText(request.value), request.signal, parseKeepRecentTokens),
      },
    },
    order: ["compactAt", "summaryTokens", "thinkingLevel", "keepRecentTokens"],
    // The pane resolves by layer order alone; a token threshold the window cannot hold is passed over.
    inactive: (key, effective) => {
      if (key !== "compactAt") return "";
      const value = effective.compactAt, contextWindow = source.contextWindow();
      if (value.unit !== "tokens" || contextWindow <= 0 || windowHolds(contextWindow, value.value)) return "";
      return `passed over for this model: its window of ${formatCompact(contextWindow)} cannot hold ${formatCompact(value.value)}; the next layer below decides`;
    },
    adapter: {
      read: () => source.snapshot(),
      apply: (scope, changes, signal) => source.apply(scope, validateChanges(changes satisfies readonly ScopedSettingChange<CompactionValues>[]), signal),
      applied: () => source.applied(),
    },
  });
}
