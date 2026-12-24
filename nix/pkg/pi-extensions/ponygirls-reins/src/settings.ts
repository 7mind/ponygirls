import { join } from "node:path";
import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";
import {
  applyScopedSettingsChanges, resolveScopedSetting, scopedBooleanField, SessionSettingReader,
  type JournalSource, type ScopedSettingChange, type ScopedSettingOverrides, type ScopedSettingsScope,
  type ScopedSettingsSnapshot,
} from "@ponygirls/pi-settings";

export interface Access { inbox: boolean; prompts: boolean }
export type Overrides = ScopedSettingOverrides<Access>;
export const FILENAME = "reins.json";
export const SESSION_SETTING = "ponygirls.reins.settings";
export const KEYS = ["inbox", "prompts"] as const;
/** What a session that is listed says of itself, whichever switch lists it. */
const LISTED = "The session is listed with its name, the beginning of its first prompt, its host, user and directory.";
export const FIELDS = {
  inbox: scopedBooleanField("Share project inbox", `Your signed-in browsers can read and update this project's inbox, including items from closed sessions, read this session's recent messages and rename it. ${LISTED} Trust the server with all of that.`),
  prompts: scopedBooleanField("Accept prompts", `Your signed-in browsers can prompt this session with all its permissions, read its recent messages and rename it. ${LISTED} Trust the server with all of that.`),
};

export interface Preferences {
  read(path: string): Overrides;
  update(path: string, change: (saved: Overrides) => Overrides): void;
}

export function overrides(record: unknown, session: boolean): Overrides {
  if (!record || typeof record !== "object" || Array.isArray(record) || !("version" in record) || record.version !== 1) {
    throw new Error("Invalid Reins settings");
  }
  const values: Partial<Access> = {};
  for (const [key, value] of Object.entries(record)) {
    if (key === "version" || (session && key === "sessionId")) continue;
    if ((key !== "inbox" && key !== "prompts") || typeof value !== "boolean") throw new Error("Invalid Reins setting");
    values[key] = value;
  }
  return Object.freeze(values);
}

export function permission(snapshot: ScopedSettingsSnapshot<Access>, key: keyof Access) {
  const { value, origin } = resolveScopedSetting(snapshot, key, "effective");
  const blocked = value && !snapshot.projectTrusted && origin !== "session";
  return { enabled: value && !blocked, origin, blocked };
}

export interface SettingsContext {
  readonly cwd: string;
  readonly sessionManager: JournalSource;
  isProjectTrusted(): boolean;
}

/** A saved setting spans branches, never a fork or a replacement session. */
export class ReinsSettings {
  private readonly reader = new SessionSettingReader(SESSION_SETTING, value => overrides(value, true));
  private readonly targets: ScopedSettingsSnapshot<Access>["targets"];
  private readonly ctx: SettingsContext;
  private readonly pi: Pick<ExtensionAPI, "appendEntry">;
  private readonly files: Preferences;
  private readonly current: () => boolean;

  constructor(pi: Pick<ExtensionAPI, "appendEntry">, ctx: SettingsContext, files: Preferences,
    agentDir: string, projectDirectory: string, current: () => boolean) {
    this.pi = pi;
    this.ctx = ctx;
    this.files = files;
    this.current = current;
    this.targets = Object.freeze({ session: ctx.sessionManager.getSessionId(),
      project: join(ctx.cwd, projectDirectory, FILENAME), global: join(agentDir, FILENAME) });
  }

  read(): ScopedSettingsSnapshot<Access> {
    if (!this.current()) throw new Error("Inactive Reins session");
    const projectTrusted = this.ctx.isProjectTrusted() === true;
    return {
      targets: this.targets, projectTrusted, defaults: { inbox: false, prompts: false }, managed: {},
      global: this.files.read(this.targets.global), project: projectTrusted ? this.files.read(this.targets.project) : {},
      session: this.reader.read(this.ctx.sessionManager) ?? {},
    };
  }

  access(): Access {
    const snapshot = this.read();
    return { inbox: permission(snapshot, "inbox").enabled, prompts: permission(snapshot, "prompts").enabled };
  }

  apply(scope: ScopedSettingsScope, changes: readonly ScopedSettingChange<Access>[], signal: AbortSignal): void {
    const guard = () => {
      signal.throwIfAborted();
      if (scope === "project" && this.ctx.isProjectTrusted() !== true) throw new Error("Project settings require trust");
      if (!this.current()) throw new Error("Inactive Reins session");
      signal.throwIfAborted();
    };
    guard();
    if (changes.length === 0) return;
    const update = (original: Overrides) => {
      const saved = applyScopedSettingsChanges<Access>(FIELDS, KEYS, original, changes);
      guard();
      return saved;
    };
    if (scope === "session") {
      const saved = update(this.reader.read(this.ctx.sessionManager) ?? {});
      this.pi.appendEntry(SESSION_SETTING, { version: 1, sessionId: this.targets.session, ...saved });
    } else if (scope === "project" || scope === "global") {
      this.files.update(this.targets[scope], update);
    } else throw new Error("Invalid Reins settings scope");
  }
}
