import { lstatSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { CONFIG_DIR_NAME, type ExtensionContext } from "@earendil-works/pi-coding-agent";
import {
  SCOPED_SETTINGS_SCOPES, ScopedSettingsController, readJsonPreferences, resolveScopedSetting,
  sessionSetting, withFileLock, writeJsonPreferences, type ScopedSettingChange, type ScopedSettingFields,
  type ScopedSettingsScope, type ScopedSettingsSnapshot, type ScopedSettingsThrough,
} from "@ponygirls/pi-settings";
import { err } from "./errors.ts";
import { SCHEDULER_LIMIT_KEYS, SCHEDULER_LIMIT_MAXIMA, validateSchedulerLimitValue, validateSchedulerLimits } from "./policy.ts";
import { DEFAULT_LIMITS, type SchedulerLimits } from "./scheduler.ts";

const GLOBAL_PREFERENCE_FILE = "subagents-limits.json";
// The agent directory can itself be the project's config directory.
const PROJECT_PREFERENCE_FILE = "subagents-project-limits.json";
export const CAPACITY_SESSION_SETTING = "ponygirls.subagents.capacity";
export const CAPACITY_SETTINGS_TITLE = "Subagent settings";

type Overrides = Readonly<Partial<SchedulerLimits>>;
type Snapshot = ScopedSettingsSnapshot<SchedulerLimits>;
type Context = Pick<ExtensionContext, "cwd" | "isProjectTrusted" | "sessionManager">;
type FileScope = Exclude<ScopedSettingsScope, "session">;
type Change = ScopedSettingChange<SchedulerLimits>;

interface LimitDocument {
  readonly version: 1;
  readonly limits: Overrides;
}

interface SessionLimitDocument extends LimitDocument {
  readonly sessionId: string;
}

export interface CapacityPreferenceFiles {
  locked<T>(path: string, scope: FileScope, work: () => T): T;
  read(path: string, scope: FileScope): Overrides;
  write(path: string, scope: FileScope, limits: Overrides): void;
}

function decode(value: unknown): Overrides {
  if (typeof value !== "object" || value === null || Array.isArray(value) || !("version" in value) || value.version !== 1 || !("limits" in value)) {
    throw err("INVALID", "expected version 1 and a limits object");
  }
  const raw = value.limits;
  if (typeof raw !== "object" || raw === null || Array.isArray(raw)) throw err("INVALID", "expected a limits object");
  const limits: Partial<SchedulerLimits> = {};
  for (const [name, entry] of Object.entries(raw)) {
    const key = SCHEDULER_LIMIT_KEYS.find(key => key === name);
    if (key === undefined) throw err("INVALID", `unknown subagent limit: ${name}`);
    limits[key] = validateSchedulerLimitValue(key, entry);
  }
  return limits;
}

function checkPreferencePath(path: string, scope: FileScope): void {
  if (scope === "project" && lstatSync(dirname(path), { throwIfNoEntry: false })?.isDirectory() === false) {
    throw err("INVALID", `the project settings directory must not be redirected: ${dirname(path)}`);
  }
  if (lstatSync(path, { throwIfNoEntry: false })?.isFile() === false) {
    throw err("INVALID", `subagent limit preferences must be a regular file: ${path}`);
  }
}

export const capacityPreferenceFiles: CapacityPreferenceFiles = {
  locked(path, scope, work) {
    checkPreferencePath(path, scope);
    return withFileLock(path, work);
  },
  read(path, scope) {
    checkPreferencePath(path, scope);
    return readJsonPreferences(path, () => ({}), decode, "subagent limit preferences");
  },
  write(path, scope, limits) {
    checkPreferencePath(path, scope);
    writeJsonPreferences(path, { version: 1, limits } satisfies LimitDocument);
  },
};

export function resolveCapacityLimits(snapshot: Snapshot, through: ScopedSettingsThrough): SchedulerLimits {
  return validateSchedulerLimits(Object.fromEntries(SCHEDULER_LIMIT_KEYS.map(key => [key, resolveScopedSetting(snapshot, key, through).value])));
}

export class CapacityPreferences {
  private readonly globalPath: string;
  private readonly files: CapacityPreferenceFiles;
  private readonly append: (record: SessionLimitDocument) => void;

  constructor(agentDir: string, files: CapacityPreferenceFiles, append: (record: SessionLimitDocument) => void) {
    this.globalPath = resolve(agentDir, GLOBAL_PREFERENCE_FILE);
    this.files = files;
    this.append = append;
  }

  snapshot(ctx: Context, managed: Overrides): Snapshot {
    const targets = {
      session: ctx.sessionManager.getSessionId(),
      project: resolve(ctx.cwd, CONFIG_DIR_NAME, PROJECT_PREFERENCE_FILE),
      global: this.globalPath,
    };
    const projectTrusted = ctx.isProjectTrusted() === true;
    return {
      targets, projectTrusted, defaults: DEFAULT_LIMITS, managed,
      global: this.files.read(targets.global, "global"),
      project: projectTrusted ? this.files.read(targets.project, "project") : {},
      session: sessionSetting(ctx.sessionManager.getEntries(), targets.session, CAPACITY_SESSION_SETTING, decode) ?? {},
    };
  }

  save(ctx: Context, managed: Overrides, scope: ScopedSettingsScope, changes: readonly Change[], signal: AbortSignal): SchedulerLimits {
    signal.throwIfAborted();
    const save = () => this.saveCurrent(ctx, managed, scope, changes, signal);
    if (scope === "session") return save();
    // A project tuple inherits global limits. Serialize validation with changes to
    // either layer, always global first; profiles sharing a project also share its lock.
    return this.files.locked(this.globalPath, "global", () => {
      if (scope === "global") return save();
      if (!ctx.isProjectTrusted()) throw err("POLICY_DENIED", "project settings require a trusted project");
      return this.files.locked(resolve(ctx.cwd, CONFIG_DIR_NAME, PROJECT_PREFERENCE_FILE), "project", save);
    });
  }

  private saveCurrent(ctx: Context, managed: Overrides, scope: ScopedSettingsScope, changes: readonly Change[], signal: AbortSignal): SchedulerLimits {
    const previous = this.snapshot(ctx, managed);
    if (scope === "project" && !previous.projectTrusted) throw err("POLICY_DENIED", "project settings require a trusted project");
    const limits = { ...previous[scope] };
    for (const change of changes) {
      if (change.op === "set") limits[change.key] = validateSchedulerLimitValue(change.key, change.value);
      else delete limits[change.key];
    }
    const candidate = { ...previous, [scope]: limits };
    // Higher scopes must not mask an invalid tuple saved for sessions without them.
    const affectedScopes = SCOPED_SETTINGS_SCOPES.slice(0, SCOPED_SETTINGS_SCOPES.indexOf(scope) + 1).reverse();
    for (const through of affectedScopes) {
      if (through !== "session") resolveCapacityLimits(candidate, through);
    }
    const effective = resolveCapacityLimits(candidate, "effective");
    signal.throwIfAborted();
    const target = previous.targets[scope];
    if (scope === "session") this.append({ version: 1, sessionId: target, limits });
    else this.files.write(target, scope, limits);
    return effective;
  }
}

export function capacitySettingsController(
  ctx: ExtensionContext,
  preferences: CapacityPreferences,
  managed: Overrides,
  applyLimits: (limits: SchedulerLimits) => void,
): ScopedSettingsController<SchedulerLimits> {
  function numberField(key: keyof SchedulerLimits, label: string, description: string): ScopedSettingFields<SchedulerLimits>[keyof SchedulerLimits] {
    return {
      kind: "value", label, description,
      decode: (raw) => validateSchedulerLimitValue(key, raw),
      equals: (left, right) => left === right,
      format: (value) => String(value),
      async edit({ value, signal }) {
        const input = await ctx.ui.input(`${label} (1–${SCHEDULER_LIMIT_MAXIMA[key]})`, String(value), { signal });
        if (input === undefined || signal.aborted) return { kind: "cancel" };
        const text = input.trim();
        if (!/^\d+$/.test(text)) throw err("INVALID", `${label} requires a whole number`);
        return { kind: "set", value: validateSchedulerLimitValue(key, Number(text)) };
      },
    };
  }
  return new ScopedSettingsController({
    fields: {
      maxRunnable: numberField("maxRunnable", "Runnable slots", "Concurrent subagent runs, including reviewers. Work beyond this limit queues."),
      maxResidentWorkers: numberField("maxResidentWorkers", "Resident workers", "Loaded Pi worker processes, including idle workers."),
      maxOpenAgents: numberField("maxOpenAgents", "Open agents", "Agent identities, including settled agents not yet closed."),
    },
    order: SCHEDULER_LIMIT_KEYS,
    inactive: () => "",
    adapter: {
      read: () => preferences.snapshot(ctx, managed),
      apply: (scope, changes, signal) => applyLimits(preferences.save(ctx, managed, scope, changes, signal)),
      applied() {},
    },
  });
}
