import { join } from "node:path";
import { CONFIG_DIR_NAME } from "@earendil-works/pi-coding-agent";
import {
  SessionSettingReader, journalOf, readJsonPreferences, resolveScopedSetting, withFileLock, writeJsonPreferences,
  type ScopedSettingChange, type ScopedSettingsScope, type ScopedSettingsSnapshot,
} from "@ponygirls/pi-settings";
import type { PromptCacheContext } from "../prompt-cache-preference.ts";

export const PREFERENCE_FILE = "prompt-cache.json";
export const SESSION_SETTING = "ponygirls.prompt-cache.preferences";
export type Retention = "long" | "short";
export type ProviderPreferences = Record<string, Retention>;
type Overrides = Readonly<Partial<ProviderPreferences>>;
export type PreferenceChange = ScopedSettingChange<ProviderPreferences>;

export function decodeRetention(value: unknown): Retention {
  if (value !== "long" && value !== "short") throw new Error("Expected Long or Provider default");
  return value;
}

function decodeProviders(value: unknown): Overrides {
  if (value === null || typeof value !== "object" || Array.isArray(value)) throw new Error("Expected provider preferences");
  return Object.fromEntries(Object.entries(value).map(([provider, retention]) => {
    if (provider.length === 0 || provider.trim() !== provider) throw new Error("Expected a nonempty provider ID");
    return [provider, decodeRetention(retention)];
  }));
}

interface PreferenceRecord {
  readonly version: 1;
  readonly providers: Overrides;
}

interface SessionPreferenceRecord extends PreferenceRecord {
  readonly sessionId: string;
}

export interface PreferenceStore {
  read(path: string): Overrides;
  write(path: string, overrides: Overrides): void;
  update(path: string, change: (current: Overrides) => Overrides): void;
}

export const filePreferences: PreferenceStore = {
  read: (path) => readJsonPreferences(path, () => ({}), value => {
    if (value === null || typeof value !== "object" || Array.isArray(value) || !("version" in value) || value.version !== 1 || !("providers" in value)) {
      throw new Error("Expected version 1 and a providers object");
    }
    return decodeProviders(value.providers);
  }, "prompt-cache preferences"),
  write: (path, providers) => writeJsonPreferences(path, { version: 1, providers } satisfies PreferenceRecord),
  update(path, change) { withFileLock(path, () => this.write(path, change(this.read(path)))); },
};

export class PromptCachePreferences {
  private readonly session = new SessionSettingReader(SESSION_SETTING, value => {
    if (!("providers" in value)) throw new Error("Expected session provider preferences");
    return decodeProviders(value.providers);
  });

  private readonly files: PreferenceStore;
  private readonly globalPath: string;
  private readonly managed: Retention | undefined;
  private readonly saveSession: (entry: SessionPreferenceRecord) => void;

  constructor(files: PreferenceStore, globalPath: string, managed: Retention | undefined, saveSession: (entry: SessionPreferenceRecord) => void) {
    this.files = files;
    this.globalPath = globalPath;
    this.managed = managed;
    this.saveSession = saveSession;
  }

  private targets(ctx: PromptCacheContext): ScopedSettingsSnapshot<ProviderPreferences>["targets"] {
    return { global: this.globalPath, project: join(ctx.cwd, CONFIG_DIR_NAME, PREFERENCE_FILE), session: ctx.sessionManager.getSessionId() };
  }

  snapshot(ctx: PromptCacheContext, providers: readonly string[]): ScopedSettingsSnapshot<ProviderPreferences> {
    const targets = this.targets(ctx);
    const projectTrusted = ctx.isProjectTrusted();
    return {
      defaults: Object.fromEntries(providers.map(provider => [provider, "short" as const])),
      managed: this.managed === undefined ? {} : Object.fromEntries(providers.map(provider => [provider, this.managed])),
      global: this.files.read(targets.global), project: projectTrusted ? this.files.read(targets.project) : {},
      session: this.session.read(journalOf(ctx.sessionManager)) ?? {}, projectTrusted, targets,
    };
  }

  effective(ctx: PromptCacheContext, provider: string) {
    return resolveScopedSetting(this.snapshot(ctx, [provider]), provider, "effective");
  }

  request(ctx: PromptCacheContext, provider: string): Retention | undefined {
    const effective = this.effective(ctx, provider);
    // Leave the adapter's own environment/auth defaults alone without a saved override.
    return effective.origin === "managed" || effective.origin === "default" ? undefined : effective.value;
  }

  apply(ctx: PromptCacheContext, scope: ScopedSettingsScope, changes: readonly PreferenceChange[], signal: AbortSignal): void {
    signal.throwIfAborted();
    const target = this.targets(ctx)[scope];
    if (scope === "project" && !ctx.isProjectTrusted()) throw new Error("The project is not trusted");
    const merge = (existing: Overrides): Overrides => {
      const next = new Map(Object.entries(existing));
      for (const change of changes) {
        if (change.op === "set") next.set(change.key, decodeRetention(change.value));
        else next.delete(change.key);
      }
      signal.throwIfAborted();
      if (this.targets(ctx)[scope] !== target) throw new Error(`The ${scope} prompt-cache target changed`);
      if (scope === "project" && !ctx.isProjectTrusted()) throw new Error("The project is no longer trusted");
      return Object.fromEntries(next);
    };
    if (scope === "session") this.saveSession({ version: 1, sessionId: target, providers: merge(this.session.read(journalOf(ctx.sessionManager)) ?? {}) });
    else this.files.update(target, merge);
  }
}
