import { basename, dirname } from 'node:path';
import { FactsView, formatAgo, formatCount, homeRelative, shortId, type Fact, type FactGroup, type FactSegment, type FactsState, type FactsViewOptions, type PonySummary, type UiTheme } from '@ponygirls/pi-ui';
import type { AttemptSummary } from './attempt.ts';
import { formatDuration } from './duration.ts';
import type { HistorianChronicleStatus, HistorianStatus } from './controller.ts';
import type { MeaningStatus } from './journal-hybrid.ts';

export function styleHistorianStatus(text: string, theme: UiTheme): string {
  return text.split('\n').map(line => {
    if (line.startsWith('Historian ')) return theme.bold(theme.fg(line.startsWith('Historian ERROR') ? 'error' : line.startsWith('Historian ON') ? 'success' : 'muted', line));
    const field = /^([^:]+): (.*)$/.exec(line);
    if (field === null) return theme.fg('muted', line);
    const [, label, value] = field;
    const error = label === 'Error' || label === 'Markdown projection error';
    const color = error ? (value === 'none' ? 'muted' : 'error') : label === 'Coverage' ? 'warning' : 'text';
    const gap = ['Project', 'Activity', 'Attempt totals', 'Attempt diagnostics', 'Error', 'Coverage'].includes(label) ? '\n' : '';
    return `${gap}${theme.fg('accent', label + ':')} ${theme.fg(color, value)}`;
  }).join('\n');
}

export function styleHistorianJournal(text: string, theme: UiTheme): string {
  return text.split('\n').map(line => {
    if (/^#{1,3} /.test(line)) return theme.bold(theme.fg(line.startsWith('### ') ? 'accent' : 'success', line));
    if (line.startsWith('- Evidence ') || line.startsWith('Episode ')) return theme.fg('muted', line);
    if (line.includes('Coverage:') || line.startsWith('- Session ')) return theme.fg('warning', line);
    return line;
  }).join('\n');
}

const GIT_DIRECTORY = '.git';
const ATTENTION: FactsState = { text: 'attention', state: 'attention' };

/** A counter with its unit; callers leave out the zero ones. */
function counted(count: number, unit: string): string { return `${formatCount(count)} ${unit}`; }
function errorFact(label: string, message: string): Fact { return { label, value: [{ text: message, state: 'error' }] }; }
/** A repository is named by its directory, not by the `.git` directory that identifies it. */
function projectDirectory(project: string): string { return basename(project) === GIT_DIRECTORY ? dirname(project) : project; }

function chronicleValue(chronicle: HistorianChronicleStatus): FactSegment[] {
  if (chronicle.kind === 'unavailable') return [{ text: 'upload unavailable', state: 'error' }, { text: 'invalid settings', state: 'error' }];
  const upload = `upload ${chronicle.enabled ? 'on' : 'off'}`;
  const value: FactSegment[] = chronicle.endpoint === '' ? [{ text: upload }, { text: 'no destination' }] : [{ text: `${upload} → ${new URL(chronicle.endpoint).host}` }];
  if (chronicle.source !== 'global') value.push({ text: chronicle.source === 'default' ? 'default' : `${chronicle.source} setting` });
  value.push(chronicle.uploading ? { text: 'uploading', state: 'running' } : { text: 'idle' });
  const queue = chronicle.queue;
  if (queue === null) return [...value, { text: 'queue unknown' }];
  value.push({ text: queue.pending === 0 ? 'nothing pending' : counted(queue.pending, 'pending') });
  if (queue.stopped > 0) value.push({ text: counted(queue.stopped, 'stopped'), state: 'attention' });
  if (queue.acknowledged > 0) value.push({ text: counted(queue.acknowledged, 'acknowledged') });
  if (queue.otherDestinations > 0) value.push({ text: counted(queue.otherDestinations, 'for other destinations') });
  return value;
}

function attemptsValue(attempts: AttemptSummary | null): FactSegment[] {
  if (attempts === null) return [{ text: 'journal not open' }];
  if (attempts.total === 0) return [{ text: 'none this session' }];
  const value: FactSegment[] = [{ text: counted(attempts.total, 'this session') }];
  for (const outcome of ['validated', 'failed', 'recovered', 'cancelled', 'interrupted'] as const) {
    if (attempts[outcome] > 0) value.push({ text: counted(attempts[outcome], outcome) });
  }
  if (attempts.running > 0) value.push({ text: counted(attempts.running, 'running'), state: 'running' });
  return value;
}

export interface HistorianFacts { state: FactsState; groups: FactGroup[] }

/** State first, then where it comes from; zero counters become words and errors get their own first row. */
export function historianFacts(status: HistorianStatus, home: string, nowMs: number): HistorianFacts {
  if (status.kind === 'fault') return { state: ATTENTION, groups: [[errorFact('Error', status.message)]] };
  const { chronicle } = status;
  const chronicleError = chronicle.kind === 'ready' ? chronicle.error : null;
  const attention = status.error !== null || status.projectionError !== null || chronicleError !== null || chronicle.kind === 'unavailable';
  const enabled = status.enabled ? 'on' : 'off';
  const enabledState = status.enabled ? 'ok' : 'settled';

  const state: FactSegment[] = [{ text: `${enabled} (${status.enabledSource} setting)`, state: enabledState },
    { text: status.capturing ? 'capturing this session' : 'not capturing this session' }];
  if (status.coverageNotices > 0) state.push({ text: counted(status.coverageNotices, status.coverageNotices === 1 ? 'coverage notice' : 'coverage notices') });
  const model: FactSegment[] = status.model === null ? [{ text: 'not configured' }] : [{ text: `${status.model.provider}/${status.model.id}` }, { text: status.model.thinking }];
  const journal = homeRelative(status.journal, home).replace(`/${status.projectDigest}/`, `/${shortId(status.projectDigest)}/`);

  const activity: FactSegment[] = [status.activity === 'journaling' ? { text: 'journaling', state: 'running' }
    : status.activity === 'draining' ? { text: 'cancelled, waiting for provider drain', state: 'running' } : { text: 'idle' },
    { text: status.pendingEvents === 0 ? 'nothing pending' : counted(status.pendingEvents, 'pending') },
    { text: status.lastCommit === null ? 'no commits this run' : `last commit ${formatAgo(Date.parse(status.lastCommit), nowMs)}` }];
  if (status.failures > 0) {
    activity.push({ text: `${formatCount(status.failures)} failed in a row`, state: 'error' });
    if (status.nextAttemptInMs !== null) activity.push({ text: `next attempt in ${formatDuration(status.nextAttemptInMs)}`, state: 'error' });
  }

  return {
    state: attention ? ATTENTION : { text: `${enabled} · ${status.enabledSource}`, state: enabledState },
    groups: [
      [
        ...(status.error === null ? [] : [errorFact('Error', status.error)]),
        ...(status.projectionError === null ? [] : [errorFact('Markdown error', status.projectionError)]),
        { label: 'State', value: state },
        { label: 'Model', value: model },
        { label: 'Project', value: [{ text: homeRelative(projectDirectory(status.project), home) }] },
        { label: 'Journal', value: [{ text: journal }] },
      ],
      [
        ...(chronicleError === null ? [] : [errorFact('Chronicle error', chronicleError)]),
        { label: 'Activity', value: activity },
        { label: 'Chronicle', value: chronicleValue(chronicle) },
        { label: 'Attempts', value: attemptsValue(status.attempts) },
      ],
    ],
  };
}

/** The facts of the status pane that the /pony overview repeats, in its order: every error, then the state and the activity. */
const OVERVIEW_FACTS: readonly string[] = ['Error', 'Markdown error', 'Chronicle error', 'State', 'Activity'];
/** A widget of the overview holds at most this many facts; with three errors the activity is left to the pane. */
const OVERVIEW_FACT_LIMIT = 4;

/**
 * The status pane's state and its first facts, for the row and the widget of the /pony overview. While a journal
 * pass runs the row is at work, as the border badge is; the pane's title has no such state. Attention outranks it.
 */
export function historianOverview(status: HistorianStatus, home: string, nowMs: number): PonySummary {
  const { state, groups } = historianFacts(status, home, nowMs);
  const shown = groups.flat();
  const facts = OVERVIEW_FACTS.flatMap(label => shown.filter(fact => fact.label === label));
  const journaling = status.kind === 'ready' && status.activity === 'journaling' && state.state !== 'attention';
  return { state: journaling ? { text: 'journaling', state: 'running' } : state, facts: [facts.slice(0, OVERVIEW_FACT_LIMIT)] };
}

/** The mode hybrid of `historian_recall` as the session has it: with the service of the host's settings, or without one and, for faulty settings, why. */
export type RecallMeaning =
  | { readonly kind: 'unavailable'; readonly fault: string | null }
  | { readonly kind: 'available'; readonly host: string | null; readonly status: MeaningStatus };

/** One fact: whether `find` has its mode hybrid, where its texts go, and what the last find of the mode came to. */
export function meaningFact(meaning: RecallMeaning): Fact {
  const label = 'Hybrid';
  if (meaning.kind === 'unavailable') {
    return meaning.fault === null
      ? { label, value: [{ text: 'unavailable', state: 'settled' }, { text: 'no embedding service is configured (programs.pi.search.embedding)' }] }
      : { label, value: [{ text: 'unavailable', state: 'attention' }, { text: meaning.fault, state: 'attention' }] };
  }
  const { status } = meaning;
  if (status.kind === 'failed') return { label, value: [{ text: 'failed', state: 'error' }, { text: status.reason, state: 'error' }, { text: 'refused until the next session' }] };
  const value: FactSegment[] = [{ text: 'available', state: 'ok' }];
  if (meaning.host !== null) value.push({ text: meaning.host });
  if (status.kind === 'unused') value.push({ text: 'not used in this session' });
  else if (status.last.kind === 'none') value.push({ text: 'opened' });
  else if (status.last.kind === 'refused') value.push({ text: `the last find was refused (${status.last.refusal})`, state: 'attention' });
  else {
    value.push({ text: 'the last find was ranked' });
    if (status.last.pending > 0) value.push({ text: counted(status.last.pending, 'passages pending') });
    if (status.last.unindexed > 0) value.push({ text: counted(status.last.unindexed, 'episodes unindexed') });
  }
  return { label, value };
}

/**
 * What the status pane shows: the structured status and the complete text it summarises. `meaning` is the mode
 * hybrid of the recall tool as the session has it; without it the pane has no fact of the mode.
 */
export interface HistorianStatusContent { status: HistorianStatus; text: string; home: string; nowMs: number; meaning?: RecallMeaning }
export type HistorianStatusHost = Pick<FactsViewOptions, 'theme' | 'keys' | 'rows' | 'requestRender' | 'close'>;

/** The one status pane: facts first, the complete status text behind `d`. */
export function historianStatusView(content: HistorianStatusContent, host: HistorianStatusHost): FactsView {
  const facts = historianFacts(content.status, content.home, content.nowMs);
  const { meaning } = content;
  // The fact stands last in the group of what the Historian does for the session; a fault of the Historian is shown alone.
  const groups = meaning === undefined || content.status.kind === 'fault' ? facts.groups
    : facts.groups.map((group, index) => index === facts.groups.length - 1 ? [...group, meaningFact(meaning)] : group);
  return new FactsView({ ...host, title: 'Historian', state: facts.state, facts: () => groups,
    details: () => styleHistorianStatus(content.text, host.theme) });
}
