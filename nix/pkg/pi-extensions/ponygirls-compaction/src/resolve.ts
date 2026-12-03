/**
 * Layer resolution and the translation to Pi's compaction settings. Pure: the layers, the model
 * and what `settings.json` gives come in as values.
 *
 * Order: session → trusted project → global → managed → Pi's defaults. The managed layer is what
 * Home Manager gives: the defaults file's threshold for the model id, then `settings.json`.
 */
import { resolveScopedSetting, type ScopedSettingsOrigin, type ScopedSettingsSnapshot } from "@ponygirls/pi-settings";
import { PI_DEFAULT_KEEP_RECENT_TOKENS, PI_DEFAULT_RESERVE_TOKENS, type CompactAt, type CompactionOverrides, type CompactionValues,
  type SummaryThinking, type ThinkingLevel } from "./values.ts";

/** What `settings.json` gives for the model: `event.base`, `ctx.getCompactionSettings()`. */
export interface BaseSettings {
  readonly enabled: boolean;
  readonly reserveTokens: number;
  readonly keepRecentTokens: number;
  readonly thinkingLevel?: ThinkingLevel;
  readonly summaryTokens?: number;
}
export interface ModelFacts {
  readonly id: string;
  /** Zero or less: unknown. */
  readonly contextWindow: number;
}
export interface Layers {
  readonly session: CompactionOverrides;
  /** Empty when the project is not trusted: its file is not read then. */
  readonly project: CompactionOverrides;
  readonly global: CompactionOverrides;
  readonly projectTrusted: boolean;
  /** The defaults file: thresholds in tokens by model id. */
  readonly modelDefaults: Readonly<Record<string, number>>;
}

/** Where the managed layer got a value. */
export type ManagedSource = "settings.json" | "defaults";
export interface Resolved<T> {
  readonly value: T;
  readonly origin: ScopedSettingsOrigin;
}
/** A token threshold the model's window cannot hold: its layer was passed over. */
export interface PassedOver {
  readonly origin: ScopedSettingsOrigin;
  readonly tokens: number;
}
export interface ResolvedCompactAt extends Resolved<CompactAt> {
  readonly managedSource: ManagedSource | null;
  /** Context size at which automatic compaction starts; null when the window is unknown. */
  readonly thresholdTokens: number | null;
  /** The reserve that gives this threshold; null when the window is unknown. */
  readonly reserveTokens: number | null;
  readonly passedOver: readonly PassedOver[];
}
export interface Resolution {
  readonly model: ModelFacts;
  readonly compactAt: ResolvedCompactAt;
  readonly summaryTokens: Resolved<number>;
  readonly thinkingLevel: Resolved<SummaryThinking>;
  readonly keepRecentTokens: Resolved<number>;
  /** The unmerged layers as the settings pane reads them. */
  readonly layers: Pick<ScopedSettingsSnapshot<CompactionValues>, "defaults" | "managed" | "global" | "project" | "session" | "projectTrusted">;
}

const windowKnown = (model: ModelFacts): boolean => Number.isFinite(model.contextWindow) && model.contextWindow > 0;

/** A token threshold applies to a model when the window holds it with Pi's built-in reserve left over. */
export function windowHolds(contextWindow: number, tokens: number): boolean {
  return tokens <= contextWindow - PI_DEFAULT_RESERVE_TOKENS;
}

/** The threshold a value gives on a window, in tokens. A share is rounded down. */
export function thresholdOn(contextWindow: number, value: CompactAt): number {
  if (value.unit === "percent") return Math.floor(contextWindow * value.value / 100);
  if (value.unit === "reserve") return contextWindow - value.value;
  return value.value;
}

function isUser(origin: ScopedSettingsOrigin): boolean {
  return origin === "session" || origin === "project" || origin === "global";
}

function resolveCompactAt(layers: Layers, base: BaseSettings, model: ModelFacts): { resolved: ResolvedCompactAt; managed: CompactAt | undefined } {
  const known = windowKnown(model);
  const fromDefaults = Object.hasOwn(layers.modelDefaults, model.id) ? layers.modelDefaults[model.id] : undefined;
  const fromSettings: CompactAt | undefined = base.reserveTokens === PI_DEFAULT_RESERVE_TOKENS ? undefined : { unit: "reserve", value: base.reserveTokens };
  const candidates: { value: CompactAt | undefined; origin: ScopedSettingsOrigin; source: ManagedSource | null }[] = [
    { value: layers.session.compactAt, origin: "session", source: null },
    { value: layers.projectTrusted ? layers.project.compactAt : undefined, origin: "project", source: null },
    { value: layers.global.compactAt, origin: "global", source: null },
    { value: fromDefaults === undefined ? undefined : { unit: "modelDefault", value: fromDefaults, model: model.id }, origin: "managed", source: "defaults" },
    { value: fromSettings, origin: "managed", source: "settings.json" },
    { value: { unit: "reserve", value: PI_DEFAULT_RESERVE_TOKENS }, origin: "default", source: null },
  ];
  const passedOver: PassedOver[] = [];
  let managed: CompactAt | undefined;
  let chosen: (typeof candidates)[number] | undefined;
  for (const candidate of candidates) {
    const { value } = candidate;
    if (value === undefined) continue;
    const inTokens = value.unit === "tokens" || value.unit === "modelDefault";
    // An unknown window cannot refuse a value; it gives no reserve either (below).
    if (inTokens && known && !windowHolds(model.contextWindow, value.value)) {
      passedOver.push({ origin: candidate.origin, tokens: value.value });
      continue;
    }
    if (candidate.origin === "managed" && managed === undefined) managed = value;
    if (chosen === undefined) chosen = candidate;
  }
  // The last candidate is Pi's default, which is not in tokens and so is never passed over.
  if (chosen === undefined || chosen.value === undefined) throw new Error("Compaction threshold resolution invariant violated");
  const threshold = known ? thresholdOn(model.contextWindow, chosen.value) : null;
  return {
    managed,
    resolved: {
      value: chosen.value, origin: chosen.origin, managedSource: chosen.source, passedOver,
      thresholdTokens: threshold === null ? null : Math.max(0, threshold),
      reserveTokens: threshold === null ? null : model.contextWindow - Math.max(0, threshold),
    },
  };
}

export function resolveCompaction(layers: Layers, base: BaseSettings, model: ModelFacts): Resolution {
  const compactAt = resolveCompactAt(layers, base, model);
  const managed: Partial<CompactionValues> = {};
  if (compactAt.managed !== undefined) managed.compactAt = compactAt.managed;
  if (base.summaryTokens !== undefined) managed.summaryTokens = base.summaryTokens;
  if (base.thinkingLevel !== undefined) managed.thinkingLevel = base.thinkingLevel;
  if (base.keepRecentTokens !== PI_DEFAULT_KEEP_RECENT_TOKENS) managed.keepRecentTokens = base.keepRecentTokens;
  const snapshot = {
    defaults: { compactAt: { unit: "reserve", value: PI_DEFAULT_RESERVE_TOKENS }, summaryTokens: 0, thinkingLevel: "session", keepRecentTokens: PI_DEFAULT_KEEP_RECENT_TOKENS },
    managed, global: layers.global, project: layers.projectTrusted ? layers.project : {}, session: layers.session, projectTrusted: layers.projectTrusted,
    targets: { session: "session", project: "project", global: "global" },
  } satisfies ScopedSettingsSnapshot<CompactionValues>;
  const { targets: _targets, ...shown } = snapshot;
  return {
    model, compactAt: compactAt.resolved, layers: shown,
    summaryTokens: resolveScopedSetting<CompactionValues, "summaryTokens">(snapshot, "summaryTokens", "effective"),
    thinkingLevel: resolveScopedSetting<CompactionValues, "thinkingLevel">(snapshot, "thinkingLevel", "effective"),
    keepRecentTokens: resolveScopedSetting<CompactionValues, "keepRecentTokens">(snapshot, "keepRecentTokens", "effective"),
  };
}

/** What a `compaction_settings` handler may return. */
export interface SettingsOverride {
  reserveTokens?: number;
  keepRecentTokens?: number;
  thinkingLevel?: ThinkingLevel;
  summaryTokens?: number;
}

/**
 * What the handler returns: only the fields a layer above `settings.json` decides, so that
 * `settings.json` and earlier handlers stay in force for the rest. Undefined: nothing to change.
 * `sessionLevel` is the session's current thinking level.
 */
export function settingsOverride(resolution: Resolution, base: BaseSettings, sessionLevel: ThinkingLevel): SettingsOverride | undefined {
  const result: SettingsOverride = {};
  const { compactAt, summaryTokens, thinkingLevel, keepRecentTokens } = resolution;
  if ((isUser(compactAt.origin) || compactAt.managedSource === "defaults") && compactAt.reserveTokens !== null) result.reserveTokens = compactAt.reserveTokens;
  if (isUser(summaryTokens.origin)) result.summaryTokens = summaryTokens.value;
  if (isUser(keepRecentTokens.origin)) result.keepRecentTokens = keepRecentTokens.value;
  if (isUser(thinkingLevel.origin)) {
    if (thinkingLevel.value !== "session") result.thinkingLevel = thinkingLevel.value;
    // A handler cannot unset the level of settings.json; the session's current level says the same.
    else if (base.thinkingLevel !== undefined) result.thinkingLevel = sessionLevel;
  }
  return Object.keys(result).length === 0 ? undefined : result;
}

/** The level summary requests think at under this resolution (Pi clamps it to what the model supports). */
export function summaryThinkingLevel(resolution: Resolution, sessionLevel: ThinkingLevel): ThinkingLevel {
  return resolution.thinkingLevel.value === "session" ? sessionLevel : resolution.thinkingLevel.value;
}
