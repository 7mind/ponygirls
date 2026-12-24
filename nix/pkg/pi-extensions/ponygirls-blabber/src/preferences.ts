import { createHash } from "node:crypto";
import { lstatSync, realpathSync, statSync } from "node:fs";
import { isAbsolute, join, relative, resolve, sep } from "node:path";
import { ProjectTrustStore } from "@earendil-works/pi-coding-agent";
import { readJsonPreferences, withFileLock, writeJsonPreferences } from "@ponygirls/pi-settings";
import { projectRoot } from "./auto-join.ts";
import { decodeRoomOverrides, type FileOverrides } from "./preference-values.ts";

export const GLOBAL_PREFERENCES = "blabber-preferences.json";
export type FileScope = "project" | "global";
/** Permission bits of a directory: every user may write it; its group may; an entry is replaced only by its own owner. */
const WRITABLE_BY_EVERYONE = 0o002;
const WRITABLE_BY_GROUP = 0o020;
const STICKY = 0o1000;

export interface PreferenceStore {
  projectTrusted(cwd: string): boolean;
  path(scope: FileScope, cwd: string): string;
  read(scope: FileScope, cwd: string): FileOverrides;
  update(scope: FileScope, cwd: string, target: string, change: (current: FileOverrides) => FileOverrides): void;
}

function decode(value: unknown): FileOverrides {
  if (typeof value !== "object" || value === null || Array.isArray(value)) throw new Error("Expected a Blabber preferences document");
  const { version, autoJoin, ...overrides } = Object.fromEntries(Object.entries(value));
  if (version !== 1) throw new Error("Unsupported Blabber preferences version");
  if (autoJoin !== undefined && typeof autoJoin !== "boolean") throw new Error("Invalid Blabber Auto-join preference");
  return { ...decodeRoomOverrides(overrides), ...(autoJoin === undefined ? {} : { autoJoin }) };
}

function check(path: string): void {
  const file = lstatSync(path, { throwIfNoEntry: false });
  if (file !== undefined && (!file.isFile() || file.nlink !== 1 || (file.mode & 0o022) !== 0)) {
    throw new Error("Blabber preferences must be a regular file not writable by other users, not a link");
  }
}

export function filePreferences(agentDir: string): PreferenceStore {
  const directory = resolve(agentDir);
  const grants = new ProjectTrustStore(directory);
  const projectTrusted = (cwd: string): boolean => {
    const root = projectRoot(cwd);
    const agent = realpathSync(directory);
    const fromProject = relative(root, agent);
    // Pi can implicitly trust a directory with no recognised resources. Do not
    // let that, or a checkout acting as PI_CODING_AGENT_DIR, authorize a join.
    if (!isAbsolute(fromProject) && fromProject !== ".." && !fromProject.startsWith(`..${sep}`)) return false;
    // The owner's group may write it, as a umask of 002 creates every directory: whoever can replace the entries of
    // Pi's agent directory already decides what code Pi loads. In a sticky directory the group can add files without
    // that power, so a file there says nothing about who wrote it.
    const info = statSync(agent);
    const addedToByOthers = (info.mode & WRITABLE_BY_EVERYONE) !== 0 || ((info.mode & WRITABLE_BY_GROUP) !== 0 && (info.mode & STICKY) !== 0);
    if (!info.isDirectory() || addedToByOthers || (process.getuid && info.uid !== process.getuid())) return false;
    return grants.getReadOnly(root) === true && grants.getReadOnly(cwd) === true;
  };
  const path = (scope: FileScope, cwd: string): string => scope === "project"
    ? join(directory, `blabber-project-${createHash("sha256").update(projectRoot(cwd)).digest("hex")}.json`)
    : join(directory, GLOBAL_PREFERENCES);
  const requireScope = (scope: FileScope, cwd: string): void => {
    if (scope === "project" && !projectTrusted(cwd)) throw new Error("Use /trust at the project root before editing Blabber Project preferences");
  };
  const readFile = (file: string): FileOverrides => {
    check(file);
    return readJsonPreferences(file, () => ({}), decode, "Blabber preferences");
  };
  return {
    projectTrusted, path,
    read(scope, cwd) {
      requireScope(scope, cwd);
      return readFile(path(scope, cwd));
    },
    update(scope, cwd, target, change) {
      const checkTarget = (): void => {
        requireScope(scope, cwd);
        if (path(scope, cwd) !== target) throw new Error("Blabber preferences target changed; reopen settings before saving");
      };
      checkTarget();
      check(target);
      withFileLock(target, () => {
        checkTarget();
        const values = change(readFile(target));
        checkTarget();
        writeJsonPreferences(target, { version: 1, ...values });
      });
    },
  };
}
