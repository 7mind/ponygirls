import type { ExtensionAPI } from '@earendil-works/pi-coding-agent';
import { DEFAULT_BOUNDS, SYSTEM_TIMERS } from './src/call.ts';
import { registerRecallPane } from './src/pane-command.ts';
import { SOURCES } from './src/sources.ts';
import { RecallStatistics } from './src/statistics.ts';
import { recallTool, type RecallParts } from './src/tool.ts';

/** Registers the tool, the command of its pane and the pane's entry in the overview: no handler, nothing on disk. */
export function registerRecallWith(pi: ExtensionAPI, parts: RecallParts): void {
  pi.registerTool(recallTool(pi, parts));
  registerRecallPane(pi, parts);
}

export default function (pi: ExtensionAPI): void {
  registerRecallWith(pi, { sources: SOURCES, timers: SYSTEM_TIMERS, bounds: DEFAULT_BOUNDS, statistics: new RecallStatistics(SOURCES.map(source => source.id)) });
}
