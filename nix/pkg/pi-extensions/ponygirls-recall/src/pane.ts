// What the pane /recall shows, as values: for each source whether a call would ask it now, and what the calls of
// this session came to. Nothing here calls a tool or keeps anything.
import { formatAgo, formatCount, type FactSegment, type PonySummary, type UiState } from '@ponygirls/pi-ui';
import { presence, type RecallBounds, type SourceStatus, type ToolExposure, type ToolsNow } from './call.ts';
import type { RecallSource } from './source.ts';
import type { LastCall, SourceStatistics } from './statistics.ts';

/** What a source is now: `available` where a call would ask it, else why not in one word. */
export type SourceNow = 'available' | 'inactive' | 'hidden' | 'unavailable' | 'not installed';
export interface SourceTool { readonly name: string; /** Null where no tool of the name is registered. */ readonly exposure: ToolExposure | null }
export interface SourceRow {
  readonly id: string;
  readonly title: string;
  readonly tools: readonly SourceTool[];
  readonly now: SourceNow;
  /** Why a call would not ask the source, in the words of the call's own answer; null where it would. */
  readonly reason: string | null;
}
/** The counts of one source as the tabs name them. A call at which the source was unavailable or not installed is in none of them. */
export interface StatsRow {
  readonly id: string;
  readonly title: string;
  readonly available: boolean;
  readonly ok: number;
  readonly empty: number;
  readonly failed: number;
  readonly timeout: number;
  readonly notApplicable: number;
  readonly last: LastCall | null;
}
export interface RecallPaneModel {
  readonly sources: readonly SourceRow[];
  readonly stats: readonly StatsRow[];
  /** The time of day at which this was read, on the clock that stamps the statistics. */
  readonly at: number;
}

/**
 * Whether a call would ask `source` now is the call's own judgement (`presence`), and so is the reason. The one word
 * is that judgement with the exposure of the tool it turned down: a withdrawn tool is `hidden`, a direct one that is
 * not active `inactive`.
 */
function sourceRow(source: RecallSource, tools: ToolsNow): SourceRow {
  const exposureOf = (name: string): ToolExposure | null => {
    const found = tools.registered.find(tool => tool.name === name);
    return found === undefined ? null : found.exposure;
  };
  const row = { id: source.id, title: source.title, tools: source.tools.map(name => ({ name, exposure: exposureOf(name) })) };
  const absent = presence(source, tools);
  if (absent === null) return { ...row, now: 'available', reason: null };
  if (absent.status === 'not-installed') return { ...row, now: 'not installed', reason: absent.reason };
  // The tool that the call turned down: the first that it would turn down alone.
  const refused = source.tools.find(name => presence({ ...source, tools: [name] }, tools) !== null);
  const exposure = refused === undefined ? null : exposureOf(refused);
  return { ...row, now: exposure === 'hidden' ? 'hidden' : exposure === 'direct' ? 'inactive' : 'unavailable', reason: absent.reason };
}

/** The pane's rows: the sources in the order of the extension's list, each with the statistics kept under its id. */
export function recallPaneModel(sources: readonly RecallSource[], tools: ToolsNow, statistics: readonly SourceStatistics[], at: number): RecallPaneModel {
  const rows = sources.map(source => sourceRow(source, tools));
  return {
    at, sources: rows,
    stats: rows.map((row) => {
      const kept = statistics.find(each => each.id === row.id);
      if (kept === undefined) throw new Error(`Recall invariant violated: no statistics are kept for the source ${row.id}`);
      const { calls } = kept;
      return { id: row.id, title: row.title, available: row.now === 'available', ok: calls.answered, empty: calls.empty, failed: calls.failed, timeout: calls['timed-out'],
        notApplicable: calls['not-applicable'], last: kept.last };
    }),
  };
}

/** The calls that asked the source and ended. */
export function callsOf(row: StatsRow): number {
  return row.ok + row.empty + row.failed + row.timeout;
}

/** The words of the tabs for what a call came to, with the state that colours each. */
export const OUTCOME_WORDS: Readonly<Record<SourceStatus, { readonly word: string; readonly state: UiState }>> = {
  'answered': { word: 'ok', state: 'ok' },
  'empty': { word: 'empty', state: 'attention' },
  'failed': { word: 'failed', state: 'error' },
  'timed-out': { word: 'timeout', state: 'attention' },
  'not-applicable': { word: 'n/a', state: 'settled' },
  'unavailable': { word: 'unavailable', state: 'settled' },
  'not-installed': { word: 'not installed', state: 'settled' },
};
export const NOW_STATES: Readonly<Record<SourceNow, UiState>> = { 'available': 'ok', 'inactive': 'attention', 'hidden': 'attention', 'unavailable': 'attention', 'not installed': 'settled' };

export function latencyText(durationMs: number): string {
  return `${(durationMs / 1000).toFixed(1)} s`;
}

/** `4 of 6 installed sources available`, for the title and the overview. */
export function availabilityText(model: RecallPaneModel): string {
  const installed = model.sources.filter(row => row.now !== 'not installed').length;
  const available = model.sources.filter(row => row.now === 'available').length;
  return installed === 0 ? 'no source installed' : `${formatCount(available)} of ${formatCount(installed)} installed ${installed === 1 ? 'source' : 'sources'} available`;
}

export function boundsText(bounds: RecallBounds): string {
  const seconds = (ms: number): string => `${ms / 1000} s`;
  return `A local source has ${seconds(bounds.localSourceMs)}, a remote one ${seconds(bounds.remoteSourceMs)}, a call ${seconds(bounds.callMs)} in all.`;
}

/** The same facts as text, for a session without a terminal interface. */
export function recallText(model: RecallPaneModel): string {
  const lines = [`Recall: ${availabilityText(model)}`, '', 'Sources:'];
  for (const row of model.sources) {
    const tools = row.tools.map(tool => `${tool.name} (${tool.exposure === null ? 'not registered' : tool.exposure})`).join(', ');
    lines.push(`- ${row.title} (${row.id}): ${row.now}; ${row.tools.length === 1 ? 'tool' : 'tools'} ${tools}${row.reason === null ? '' : `; ${row.reason}`}`);
  }
  lines.push('', 'Calls of recall in this session, a source:');
  for (const row of model.stats) {
    const calls = callsOf(row);
    const counts = `${formatCount(calls)} ${calls === 1 ? 'call' : 'calls'} (${formatCount(row.ok)} ok, ${formatCount(row.empty)} empty, ${formatCount(row.failed)} failed, ` +
      `${formatCount(row.timeout)} timeout), ${formatCount(row.notApplicable)} not applicable`;
    const last = row.last === null ? 'last: never'
      : `last: ${OUTCOME_WORDS[row.last.status].word}, ${formatAgo(row.last.at, model.at)}${row.last.durationMs === null ? '' : `, ${latencyText(row.last.durationMs)}`}`;
    lines.push(`- ${row.title} (${row.id}): ${counts}; ${last}`);
  }
  return lines.join('\n');
}

/** The row and the widget of the /pony overview: how many sources a call would ask now, each by name, and the calls so far. */
export function recallOverview(model: RecallPaneModel): PonySummary {
  const available = model.sources.some(row => row.now === 'available');
  const sources: FactSegment[] = model.sources.map(row => row.now === 'available' ? { text: row.title } : { text: `${row.title} ${row.now}`, state: NOW_STATES[row.now] });
  const calls = model.stats.reduce((sum, row) => sum + callsOf(row), 0);
  const failed = model.stats.reduce((sum, row) => sum + row.failed + row.timeout, 0);
  return {
    state: { text: availabilityText(model), state: available ? 'settled' : 'attention' },
    facts: [[
      { label: 'Sources', value: sources.length === 0 ? [{ text: 'none' }] : sources },
      // A call in which no source was asked has still happened: the Stats tab names it as the last one.
      { label: 'Calls', value: calls === 0 ? [{ text: model.stats.some(row => row.last !== null) ? 'no source asked in this session yet' : 'none in this session yet' }]
        : [{ text: `${formatCount(calls)} of a source in this session` }, ...(failed === 0 ? [] : [{ text: `${formatCount(failed)} failed or timed out`, state: 'attention' as const }])] },
    ]],
  };
}
