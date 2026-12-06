import type { ExtensionAPI } from '@earendil-works/pi-coding-agent';
import { DEFAULT_BOUNDS, SYSTEM_TIMERS } from './src/call.ts';
import { SOURCES } from './src/sources.ts';
import { RecallStatistics } from './src/statistics.ts';
import { recallTool, type RecallParts } from './src/tool.ts';
import type { SessionProject } from './src/source.ts';
import { projectDisplayName, resolveProject } from '../ponygirls-inbox/src/project.ts';

/** The project as the inbox and the Historian resolve it: the repository of the working directory, or the directory itself outside one. */
function sessionProject(cwd: string): SessionProject {
  try { return { directory: cwd, repository: { kind: 'named', name: projectDisplayName(resolveProject(cwd)) } }; }
  catch (error) { return { directory: cwd, repository: { kind: 'unknown', reason: error instanceof Error ? error.message : String(error) } }; }
}

/** Registers the tool and nothing else: no handler, no command, nothing on disk. */
export function registerRecallWith(pi: ExtensionAPI, parts: RecallParts): void {
  pi.registerTool(recallTool(pi, parts));
}

export default function (pi: ExtensionAPI): void {
  registerRecallWith(pi, { sources: SOURCES, timers: SYSTEM_TIMERS, bounds: DEFAULT_BOUNDS, statistics: new RecallStatistics(SOURCES.map(source => source.id)), project: sessionProject });
}
