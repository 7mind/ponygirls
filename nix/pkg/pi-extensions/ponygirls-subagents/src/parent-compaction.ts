/**
 * What a worker is given of the parent's compaction settings, read from the governing session's
 * files at each launch:
 *
 * 1. the `settings.json` compaction block as Pi itself resolves it for the worker's model (the
 *    agent directory's file, the governing session's project file when that project is trusted,
 *    `compaction.modelOverrides` for the worker's provider and model id), without `enabled`;
 * 2. the threshold of the defaults file for the worker's model id.
 *
 * A file that cannot be read or decoded, or a block Pi refuses, throws with the file's path:
 * the launch fails, and no worker runs on other settings.
 */
import { readFileSync } from "node:fs";
import { isAbsolute, join, resolve } from "node:path";
import { CONFIG_DIR_NAME, SettingsManager, getAgentDir } from "@earendil-works/pi-coding-agent";
import { COMPACTION_DEFAULTS_FILENAME, decodeCompactionDefaults, thresholdFor } from "../../compaction-defaults.ts";
import type { WorkerCompaction } from "./protocol.ts";

export interface ParentCompactionSource {
  /** The governing session's working directory: its `.pi/settings.json` is the project file. */
  cwd: string;
  /** The governing session's agent directory, absolute (`parentAgentDir()`): `settings.json` and the defaults file. */
  agentDir: string;
  /** Whether the governing session trusts its project; the project file is read only then. */
  projectTrusted: boolean;
}

/**
 * The agent directory as the governing session's own Pi resolves it, made absolute: a leading `~`
 * expanded, a relative value taken from the process's working directory. Both files are read
 * there, which is where Pi and the compaction extension read them.
 */
export function parentAgentDir(): string {
  return resolve(getAgentDir());
}

function reason(error: unknown): string {
  return error instanceof Error ? error.message : String(error);
}

/** The defaults file's threshold for a model id; no file: none. */
function defaultThreshold(agentDir: string, modelId: string): number | undefined {
  const path = join(agentDir, COMPACTION_DEFAULTS_FILENAME);
  let text: string;
  try {
    text = readFileSync(path, "utf8");
  } catch (error) {
    if (error instanceof Error && "code" in error && error.code === "ENOENT") return undefined;
    throw new Error(`Cannot read the compaction defaults ${path}: ${reason(error)}`);
  }
  try {
    return thresholdFor(decodeCompactionDefaults(JSON.parse(text)), modelId);
  } catch (error) {
    throw new Error(`Invalid compaction defaults in ${path}: ${reason(error)}`);
  }
}

export function readParentCompaction(source: ParentCompactionSource, model: { provider: string; id: string }): WorkerCompaction {
  // Pi's settings manager would expand a leading `~` for settings.json while the defaults file is joined as given: two places.
  if (!isAbsolute(source.agentDir)) {
    throw new Error(`The agent directory ${JSON.stringify(source.agentDir)} is not an absolute path: the parent's compaction settings are read in the agent directory as Pi resolves it`);
  }
  const paths = { global: join(source.agentDir, "settings.json"), project: join(source.cwd, CONFIG_DIR_NAME, "settings.json") };
  const manager = SettingsManager.create(source.cwd, source.agentDir, { projectTrusted: source.projectTrusted });
  // Pi goes on with its built-in values after a load error and reports it in its own interface; a launch has none.
  const faults = manager.drainErrors();
  if (faults.length > 0) {
    throw new Error(faults.map((fault) => `Cannot read the ${fault.scope} settings ${paths[fault.scope]}: ${fault.error.message}`).join("; "));
  }
  const files = source.projectTrusted ? [paths.global, paths.project] : [paths.global];
  let settings: ReturnType<SettingsManager["getCompactionSettings"]>;
  try {
    settings = manager.getCompactionSettings({ provider: model.provider, id: model.id });
  } catch (error) {
    throw new Error(`Pi refuses the compaction settings of ${files.join(" and ")}: ${reason(error)}`);
  }
  const compactAtTokens = defaultThreshold(source.agentDir, model.id);
  return {
    reserveTokens: settings.reserveTokens,
    keepRecentTokens: settings.keepRecentTokens,
    ...(settings.summaryTokens !== undefined ? { summaryTokens: settings.summaryTokens } : {}),
    ...(settings.thinkingLevel !== undefined ? { thinkingLevel: settings.thinkingLevel } : {}),
    ...(compactAtTokens !== undefined ? { compactAtTokens } : {}),
  };
}
