import { execFileSync } from "node:child_process";
import { closeSync, constants, fstatSync, lstatSync, openSync, readFileSync, realpathSync, statSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { join, resolve } from "node:path";
import { CONFIG_DIR_NAME, ProjectTrustStore, type ExtensionAPI, type ExtensionContext, type SessionEntry } from "@earendil-works/pi-coding-agent";
import { ScopedSettingsController, applyScopedSettingsChanges, readJsonPreferences, scopedBooleanField, withFileLock, writeJsonPreferences, type ScopedSettingChange, type ScopedSettingsScope, type ScopedSettingsSnapshot } from "@ponygirls/pi-settings";
import { DISCOVERY_KEYS, DISCOVERY_OFF, type Discovery } from "./rules.ts";

const KEYS = ["enabled", "mainNested", ...DISCOVERY_KEYS] as const;
type Preferences = Discovery & { enabled: boolean; mainNested: boolean };
const ALL_OFF: Readonly<Preferences> = Object.freeze({ enabled: false, mainNested: false, ...DISCOVERY_OFF });
const FILE = "context-junkie.json";
const MANAGED_FILE = "context-junkie-defaults.json";
const EMPTY = Object.freeze({ version: 1 });
const ENTRY = "context-junkie.preferences";
export const discoveryFields = {
  enabled: scopedBooleanField("Context junkie enabled", "Run automatic instruction discovery and show the editor badge."),
  mainNested: scopedBooleanField("Main: auto-discover nested AGENTS.md", "Discover instructions after successful file access below the main working directory."),
  nested: scopedBooleanField("Subagents: auto-discover nested AGENTS.md", "Discover rules when a subagent accesses a path below its working directory."),
  worktree: scopedBooleanField("Subagents: worktree AGENTS.md", "Load rules from the subagent checkout and allow explicitly named local instruction files."),
  parent: scopedBooleanField("Subagents: project AGENTS.md", "Use the direct parent's loaded project rules."),
  global: scopedBooleanField("Subagents: global AGENTS.md", "Use the Pi agent directory's instruction file."),
};

export function isMainSetting(key: string): boolean {
  return key === "enabled" || key === "mainNested";
}

type Context = Pick<ExtensionContext, "cwd" | "sessionManager" | "isProjectTrusted">;
function document(raw: unknown): Record<string, unknown> {
  if (raw === null || typeof raw !== "object" || Array.isArray(raw) || !("version" in raw) || raw.version !== 1) throw new Error("Invalid Context junkie preferences version");
  return raw as Record<string, unknown>;
}
function enabled(raw: unknown): boolean | undefined {
  const own = document(raw);
  if (!Object.hasOwn(own, "enabled")) return undefined;
  const value = own.enabled;
  if (typeof value !== "boolean") throw new Error("Invalid Context junkie preference: enabled");
  return value;
}
function decode(raw: unknown): Partial<Preferences> {
  const values: Partial<Preferences> = {};
  for (const [key, value] of Object.entries(document(raw))) {
    if (key === "version") continue;
    if (!KEYS.some(k => k === key) || typeof value !== "boolean") throw new Error(`Invalid Context junkie preference: ${key}`);
    values[key as keyof Preferences] = value;
  }
  return values;
}
function read<T>(path: string, decode: (raw: unknown) => T): T {
  return readJsonPreferences(path, () => decode(EMPTY), decode, "Context junkie preferences");
}
function sessionDocument(sessionId: string, entries: readonly SessionEntry[]): unknown {
  for (let i = entries.length - 1; i >= 0; i--) {
    const entry = entries[i];
    if (entry.type !== "custom" || entry.customType !== ENTRY) continue;
    const data = entry.data as { sessionId?: unknown; values?: unknown } | null;
    if (!data || typeof data.sessionId !== "string") throw new Error("Invalid Context junkie session preference");
    if (data.sessionId === sessionId) return data.values;
  }
  return EMPTY;
}
function projectScope(cwd: string, agentDir: string) {
  const dir = join(realpathSync(cwd), CONFIG_DIR_NAME), path = join(dir, FILE);
  const project = lstatSync(dir, { bigint: true, throwIfNoEntry: false });
  const user = statSync(agentDir, { bigint: true });
  if (project && (!project.isDirectory() || (project.dev === user.dev && project.ino === user.ino))) return null;
  const file = lstatSync(path, { bigint: true, throwIfNoEntry: false });
  if (file && (!file.isFile() || file.nlink !== 1n)) return null;
  const globalPath = join(agentDir, FILE);
  const global = statSync(globalPath, { bigint: true, throwIfNoEntry: false });
  if (global && file && global.dev === file.dev && global.ino === file.ino) return null;
  if (!global && lstatSync(globalPath, { throwIfNoEntry: false })?.isSymbolicLink()) return null;
  return { dir, path, project, file };
}

function readProject<T>(cwd: string, agentDir: string, target: NonNullable<ReturnType<typeof projectScope>>, decode: (raw: unknown) => T): T {
  if (!target.file) return decode(EMPTY);
  const fd = openSync(target.path, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
  try {
    const current = fstatSync(fd, { bigint: true });
    const named = projectScope(cwd, agentDir)?.file;
    if (!named || current.dev !== target.file.dev || current.ino !== target.file.ino || current.nlink !== 1n || current.dev !== named.dev || current.ino !== named.ino) return decode(EMPTY);
    try { return decode(JSON.parse(readFileSync(fd, "utf8"))); }
    catch (cause) { throw new Error(`Invalid Context junkie preferences in ${target.path}`, { cause }); }
  } finally { closeSync(fd); }
}

export class InstructionPreferences {
  private readonly agentDir: string;
  constructor(agentDir: string) { this.agentDir = resolve(agentDir); }

  snapshot(ctx: Context): ScopedSettingsSnapshot<Preferences> {
    const targets = { global: join(this.agentDir, FILE), project: join(ctx.cwd, CONFIG_DIR_NAME, FILE), session: ctx.sessionManager.getSessionId() };
    const projectTrusted = ctx.isProjectTrusted() === true && new ProjectTrustStore(this.agentDir).get(ctx.cwd) === true;
    const session = decode(sessionDocument(targets.session, ctx.sessionManager.getEntries()));
    const target = projectTrusted ? projectScope(ctx.cwd, this.agentDir) : null;
    return { targets, defaults: ALL_OFF, managed: read(join(this.agentDir, MANAGED_FILE), decode), global: read(targets.global, decode),
      project: target ? readProject(ctx.cwd, this.agentDir, target, decode) : {}, projectTrusted, session };
  }

  effective(ctx: Context, entries?: readonly SessionEntry[]): Preferences {
    const layers = [
      () => sessionDocument(ctx.sessionManager.getSessionId(), entries ?? ctx.sessionManager.getEntries()),
      () => this.automaticProject(ctx),
      () => read(join(this.agentDir, FILE), document),
      () => read(join(this.agentDir, MANAGED_FILE), document),
    ];
    const reached: unknown[] = [];
    let active: boolean | undefined;
    for (const layer of layers) {
      const raw = layer();
      reached.push(raw);
      active = enabled(raw);
      if (active !== undefined) break;
    }
    if (!active) return { ...ALL_OFF };
    const [session, project, global, managed] = layers.map((layer, i) => decode(i < reached.length ? reached[i] : layer()));
    return { ...ALL_OFF, ...managed, ...global, ...project, ...session };
  }

  private automaticProject(ctx: Context): unknown {
    if (!ctx.isProjectTrusted()) return EMPTY;
    const hasSavedGrant = () => new ProjectTrustStore(this.agentDir).getReadOnly(ctx.cwd) === true;
    let target: ReturnType<typeof projectScope>;
    try {
      const dir = join(ctx.cwd, CONFIG_DIR_NAME);
      if (!lstatSync(dir, { throwIfNoEntry: false })?.isDirectory() || !lstatSync(join(dir, FILE), { throwIfNoEntry: false })) return EMPTY;
      target = projectScope(ctx.cwd, this.agentDir);
    } catch (error) {
      if (hasSavedGrant()) throw error;
      return EMPTY;
    }
    if (!target?.file || !hasSavedGrant()) return EMPTY;
    return readProject(ctx.cwd, this.agentDir, target, document);
  }

  controller(pi: Pick<ExtensionAPI, "appendEntry">, ctx: Context, available: () => boolean, applied: () => void): ScopedSettingsController<Preferences> {
    return new ScopedSettingsController({
      fields: discoveryFields, order: KEYS,
      inactive: () => "",
      adapter: {
        read: () => this.snapshot(ctx),
        apply: (scope, changes, signal) => {
          signal.throwIfAborted();
          if (changes.some(c => !isMainSetting(c.key)) && !available()) throw new Error("ponygirls-subagents unavailable");
          this.apply(pi, ctx, scope, changes);
        },
        applied,
      },
    });
  }

  apply(pi: Pick<ExtensionAPI, "appendEntry">, ctx: Context, scope: ScopedSettingsScope, changes: readonly ScopedSettingChange<Preferences>[]): void {
    const merge = (snapshot: ScopedSettingsSnapshot<Preferences>) => ({
      version: 1, ...applyScopedSettingsChanges(discoveryFields, KEYS, snapshot[scope], changes),
    });
    if (scope === "session") {
      const snapshot = this.snapshot(ctx);
      pi.appendEntry(ENTRY, { sessionId: snapshot.targets.session, values: merge(snapshot) });
      return;
    }
    if (scope === "global") {
      const path = join(this.agentDir, FILE);
      withFileLock(path, () => writeJsonPreferences(path, merge(this.snapshot(ctx))));
      return;
    }
    if (!ctx.isProjectTrusted() || new ProjectTrustStore(this.agentDir).get(ctx.cwd) !== true) throw new Error("Project settings require a trusted project");
    const target = projectScope(ctx.cwd, this.agentDir);
    if (!target) throw new Error("Project settings must be a distinct file in a real project .pi directory");
    withFileLock(target.path, () => {
      const snapshot = this.snapshot(ctx);
      if (!snapshot.projectTrusted) throw new Error("Project settings require a trusted project");
      const values = merge(snapshot);
      const current = projectScope(ctx.cwd, this.agentDir);
      if (!current?.project || current.dir !== target.dir || !ctx.isProjectTrusted() || new ProjectTrustStore(this.agentDir).get(ctx.cwd) !== true) throw new Error("Project settings target changed before saving");
      execFileSync(process.execPath, [fileURLToPath(new URL("./project-preference-write.mjs", import.meta.url)), this.agentDir, FILE, String(current.project.dev), String(current.project.ino)], {
        cwd: current.dir, env: {}, input: JSON.stringify(values), stdio: ["pipe", "pipe", "pipe"], timeout: 5000,
      });
    });
  }
}
