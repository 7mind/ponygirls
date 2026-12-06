import type { ExtensionAPI } from '@earendil-works/pi-coding-agent';
import { DEFAULT_BOUNDS, SYSTEM_TIMERS } from './src/call.ts';
import { registerRecallPane } from './src/pane-command.ts';
import { SOURCES } from './src/sources.ts';
import { RecallStatistics } from './src/statistics.ts';
import { recallTool, type RecallParts } from './src/tool.ts';
import type { SessionProject } from './src/source.ts';
import { basename, dirname } from 'node:path';
import { projectDisplayName, resolveProject } from '../ponygirls-inbox/src/project.ts';

const GIT_DIRECTORY = '.git';
/**
 * The project as the inbox and the Historian resolve it: the repository of the working directory, whichever of its
 * worktrees that is, or the directory itself outside one. Its root is where the main checkout is.
 */
export function sessionProject(cwd: string): SessionProject {
  try {
    const identity = resolveProject(cwd);
    return { directory: cwd, repository: { kind: 'named', name: projectDisplayName(identity), root: basename(identity) === GIT_DIRECTORY ? dirname(identity) : identity } };
  } catch (error) { return { directory: cwd, repository: { kind: 'unknown', reason: error instanceof Error ? error.message : String(error) } }; }
}

/** Registers the tool, the command of its pane and the pane's entry in the overview: no handler, nothing on disk. */
export function registerRecallWith(pi: ExtensionAPI, parts: RecallParts): void {
  pi.registerTool(recallTool(pi, parts));
  registerRecallPane(pi, parts);
}

export default function (pi: ExtensionAPI): void {
  registerRecallWith(pi, { sources: SOURCES, timers: SYSTEM_TIMERS, bounds: DEFAULT_BOUNDS, statistics: new RecallStatistics(SOURCES.map(source => source.id)), project: sessionProject });
}
