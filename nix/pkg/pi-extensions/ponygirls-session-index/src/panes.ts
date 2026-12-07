// What the two panes of the session index say: the facts of `/session-index`, the words of the values of
// `Activity indexed` with the text each indexes on this host, and the same as plain text. Nothing here reads a
// file or the index: `pane-command.ts` gathers what is shown, and the catalogue is read in a process of its own.
import type { ScopedSettingsOrigin } from '@ponygirls/pi-settings';
import { cutText, formatAgo, formatBytes, formatCount, homeRelative, type Fact, type FactGroup, type FactSegment, type FactsState, type PonySummary } from '@ponygirls/pi-ui';
import type { TextCounts } from './catalogue.ts';
import type { MeaningState } from './meaning-state.ts';
import type { IndexReading } from './pane-reading.ts';
import { ACTIVITY_KINDS, CONVERSATION_KINDS } from './parts.ts';
import { DEFAULT_SETTING, SETTINGS, activityWanted, type Origin, type Setting } from './setting.ts';
import { INDEXED_FILE, type IndexedPlace } from './settings.ts';

/** The values of `Activity indexed` as the settings pane names them. */
export const VALUE_WORDS: Readonly<Record<Setting, string>> = { 'conversation-and-main-activity': 'main sessions', everything: 'every session', 'conversation-only': 'none' };
const ACTIVITY_FACT: Readonly<Record<Setting, string>> = {
  'conversation-and-main-activity': 'the activity of main sessions', everything: 'the activity of every session', 'conversation-only': 'no activity' };
const ORIGINS: readonly Origin[] = ['main', 'subagent'];
const SECOND_MILLISECONDS = 1_000;
const MINUTE_MILLISECONDS = 60 * SECOND_MILLISECONDS;
const HOUR_MILLISECONDS = 60 * MINUTE_MILLISECONDS;
const DAY_MILLISECONDS = 24 * HOUR_MILLISECONDS;
/** How much of a text that a worker wrote (a failure, what it was doing) a fact shows. */
const WORKER_TEXT_CHARACTERS = 300;
/** The worker's `doing` while it waits for its next look, and while it reads session files into the index. */
const DOING_WAITING = 'waiting';
const DOING_INDEXING = 'indexing';
/** The words for what else a worker of this version does; another version's word is shown as it is. */
const DOING_WORDS: ReadonlyMap<string, string> = new Map([['starting', 'starting'], ['listing', 'looking at the session files'], ['removing', 'removing']]);

/** This session's half of the index, as `index.ts` holds it. */
export interface SessionHalf {
  /** Whether the tool is offered to this session now. */
  readonly offered: boolean;
  /** What this session last had its worker index. */
  readonly setting: Setting;
  /** The process id of this session's worker while one runs. */
  readonly worker: number | null;
  /** The last worker of this session that ended by itself: what it said, and whether another one is started. */
  readonly ended: { readonly said: string; readonly again: boolean } | null;
}

/** What a pane has of the index: nothing while the switch is off for the session, or what its reading came to. */
export type IndexSeen =
  | { readonly kind: 'off' }
  | { readonly kind: 'none' }
  | { readonly kind: 'read'; readonly reading: IndexReading }
  | { readonly kind: 'late'; readonly bound: number }
  | { readonly kind: 'failed'; readonly reason: string };

/** What a pane shows, gathered when it opens. */
export interface PaneState {
  /** The switch as the session's entry, the project's file and the account's file say now. */
  readonly enabled: boolean;
  readonly source: ScopedSettingsOrigin;
  readonly place: IndexedPlace;
  /** What the account has the index hold; where its file is faulty, what this session last had its worker index. */
  readonly setting: Setting;
  readonly half: SessionHalf;
  readonly index: IndexSeen;
  readonly root: string;
  readonly home: string;
}

/** Text of a file or of another process, on one line of a pane. */
function shown(text: string): string {
  return cutText(text.replace(/[\s\u0000-\u001f\u007f-\u009f\u2028\u2029]+/g, ' ').trim(), WORKER_TEXT_CHARACTERS);
}

const sessionFiles = (count: number): string => `${formatCount(count)} session ${count === 1 ? 'file' : 'files'}`;

/** The age of an instant of the catalogue by the clock of its reading: seconds below a minute. */
function ago(instant: number, now: number): string {
  const elapsed = Math.max(0, now - instant);
  return elapsed < MINUTE_MILLISECONDS ? `${Math.floor(elapsed / SECOND_MILLISECONDS)}s ago` : formatAgo(instant, now);
}

// ---------------------------------------------------------------------------------------- the text of a value

function bytesOf(counts: TextCounts, kinds: readonly (keyof TextCounts)[]): number {
  return kinds.reduce((sum, kind) => sum + counts[kind].bytes, 0);
}

/** The text that `setting` indexes of what the worker has seen: the conversation of every session, and the
 *  activity of the sessions whose activity the setting wants. */
export function textIndexed(reading: IndexReading, setting: Setting): number {
  return ORIGINS.reduce((sum, origin) => sum + bytesOf(reading.text[origin], CONVERSATION_KINDS)
    + (activityWanted(setting, origin) ? bytesOf(reading.text[origin], ACTIVITY_KINDS) : 0), 0);
}

/** The session files with nothing left to read. */
export function filesRead(reading: IndexReading): number {
  return reading.files - reading.progress.unread.files;
}

/** What each value of `Activity indexed` indexes on this host, as the value list says it. */
export type Measured =
  | { readonly kind: 'off' }
  | { readonly kind: 'unread'; readonly why: string }
  | { readonly kind: 'not-yet' }
  | { readonly kind: 'counted'; readonly bytes: Readonly<Record<Setting, number>>;
      /** The files that have text in the figures, the files of which bytes wait to be read, and all files with a row. */
      readonly withText: number; readonly waiting: number; readonly files: number };

export const NOT_MEASURED = 'not measured yet';
export const NOT_READ_OFF = 'not read: the session index is off in this session';
export const NOT_READ_IN_TIME = 'not read in time';

/** The figures are of every file that has text in the worker's counts, also of one that is not read to its end:
 *  before the first text is counted there is no measure. */
export function measured(index: IndexSeen): Measured {
  if (index.kind === 'off') return { kind: 'off' };
  if (index.kind === 'late') return { kind: 'unread', why: NOT_READ_IN_TIME };
  if (index.kind === 'failed') return { kind: 'unread', why: `not read: ${shown(index.reason)}` };
  if (index.kind === 'none' || index.reading.withText === 0) return { kind: 'not-yet' };
  const { reading } = index;
  const bytes = Object.fromEntries(SETTINGS.map((setting) => [setting, textIndexed(reading, setting)])) as Record<Setting, number>;
  return { kind: 'counted', bytes, withText: reading.withText, waiting: reading.progress.unread.files, files: reading.files };
}

/** Why no value has a figure, said once for all three; empty where the figures are counted. */
export function unmeasured(measure: Measured): string {
  return measure.kind === 'off' ? NOT_READ_OFF : measure.kind === 'unread' ? measure.why : measure.kind === 'not-yet' ? NOT_MEASURED : '';
}

/** Of how many files the figures are, and how many files have more to read, where files still wait; empty
 *  where nothing waits or nothing is counted. */
export function countedIn(measure: Measured): string {
  if (measure.kind !== 'counted' || measure.waiting === 0) return '';
  return `counted in ${sessionFiles(measure.withText)}; ${formatCount(measure.waiting)} of ${formatCount(measure.files)} ${measure.waiting === 1 ? 'has' : 'have'} more to read`;
}

/** The lines of the value list, in the order of `SETTINGS`: the value, and the text it indexes on this host
 *  where that is counted. Where it is not, the lines have no figure, and `unmeasured` says why for all of them. */
export function valueLines(measure: Measured): readonly { readonly setting: Setting; readonly line: string }[] {
  return SETTINGS.map((setting) => ({ setting, line: `${VALUE_WORDS[setting]}${setting === DEFAULT_SETTING ? ' (default)' : ''}${
    measure.kind === 'counted' ? ` · ${formatBytes(measure.bytes[setting])} of text` : ''}` }));
}

// ------------------------------------------------------------------------------------------- what is left to do

/** What the index does not hold yet of what the setting asks for, a segment each; none where nothing is left. */
function left(reading: IndexReading): FactSegment[] {
  const { unread, activityMissing, activityToRemove, retired } = reading.progress;
  const segments: FactSegment[] = [];
  if (unread.files > 0) segments.push({ text: sessionFiles(unread.files), state: 'running' }, { text: `${formatBytes(unread.bytes)} of session files to read` });
  if (activityMissing.files > 0) segments.push({ text: `activity of ${sessionFiles(activityMissing.files)} to add (${formatBytes(activityMissing.bytes)} to read again)`, state: 'running' });
  if (activityToRemove > 0) segments.push({ text: `activity of ${sessionFiles(activityToRemove)} to remove`, state: 'running' });
  if (retired > 0) segments.push({ text: `${formatCount(retired)} gone or changed ${retired === 1 ? 'file' : 'files'} to clear`, state: 'running' });
  return segments;
}

/** What is left of a change of the setting, as the description of the row says it. Empty where no activity is
 *  to be added or removed. */
export function changeLeft(reading: IndexReading): string {
  const { activityMissing, activityToRemove } = reading.progress;
  const parts = [
    activityMissing.files > 0 ? `The activity of ${sessionFiles(activityMissing.files)} is still to be indexed` : '',
    activityToRemove > 0 ? `${activityMissing.files > 0 ? 'the' : 'The'} activity of ${sessionFiles(activityToRemove)} is still to be removed` : '',
  ].filter((part) => part !== '');
  return parts.length === 0 ? '' : `${parts.join(', and ')}. `;
}

/** The note of the row `Activity indexed`: what the worker still has to do under the saved value. `ofSetting`:
 *  whether the reading's counts of activity are of the value that the row shows; where they are of another one
 *  (the file changed after the index was read), they are left out. */
export function settingNote(state: PaneState, ofSetting: boolean): string {
  if (state.place.read.kind === 'faulty') return 'settings file faulty';
  if (state.index.kind === 'late') return `index ${NOT_READ_IN_TIME}`;
  if (state.index.kind !== 'read') return '';
  const { unread, activityMissing, activityToRemove } = state.index.reading.progress;
  return [
    unread.files > 0 ? `to read: ${sessionFiles(unread.files)}, ${formatBytes(unread.bytes)}` : '',
    ofSetting && activityMissing.files > 0 ? `activity to add: ${sessionFiles(activityMissing.files)}` : '',
    ofSetting && activityToRemove > 0 ? `activity to remove: ${sessionFiles(activityToRemove)}` : '',
  ].filter((part) => part !== '').join(' · ');
}

// ------------------------------------------------------------------------------------------------- the status

const SOURCE_WORDS: Readonly<Record<ScopedSettingsOrigin, string>> = { session: 'session', project: 'project', global: 'global', managed: 'managed', default: 'default' };

/** Whether the failure the catalogue holds still stands: the catalogue keeps the last one and never clears it,
 *  so one that is older than the present holder's taking of the lease is of an earlier worker and is past. */
function failureStands(reading: IndexReading): boolean {
  return reading.failure !== null && (reading.lease === null || reading.failure.at >= reading.lease.acquired);
}

function errors(state: PaneState): Fact[] {
  const facts: Fact[] = [];
  const { half, index } = state;
  if (half.worker === null && half.ended !== null) {
    facts.push({ label: 'Error', value: [{ text: `this session's worker ended: ${shown(half.ended.said)}`, state: 'error' },
      { text: half.ended.again ? 'it is started again when the settings are next read' : 'it is not started again in this session' }] });
  }
  if (index.kind === 'read' && index.reading.failure !== null && failureStands(index.reading)) {
    facts.push({ label: 'Error', value: [{ text: `failed ${ago(index.reading.failure.at, index.reading.at)}: ${shown(index.reading.failure.text)}`, state: 'error' }] });
  }
  // A failure of embedding stands while the worker's record holds one: the worker clears it when a request succeeds.
  const embedding = index.kind === 'read' && index.reading.meaning.kind === 'state' ? index.reading.meaning.state.recorded.failure : null;
  if (index.kind === 'read' && embedding !== null) {
    facts.push({ label: 'Error', value: [{ text: `embedding failed ${ago(embedding.at, index.reading.at)}: ${shown(embedding.text)}`, state: 'error' }] });
  }
  return facts;
}

// --------------------------------------------------------------------------------------- the search by meaning

/** A model's name is cut at this many characters, as the confirmed mockup has it. */
const MODEL_NAME_CHARACTERS = 24;
/** An age of this fact in its largest unit alone from an hour on (`2h ago`, not `2h 13m ago`): with the
 *  confirmed mockup's figures the count with its age then stays one line of 60 columns. */
function roughAgo(instant: number, now: number): string {
  const elapsed = Math.max(0, now - instant);
  if (elapsed >= DAY_MILLISECONDS) return `${Math.floor(elapsed / DAY_MILLISECONDS)}d ago`;
  return elapsed >= HOUR_MILLISECONDS ? `${Math.floor(elapsed / HOUR_MILLISECONDS)}h ago` : ago(instant, now);
}
const NOTHING_TO_RANK = 'mode hybrid has nothing to rank with yet';
const passages = (count: number): string => `${formatCount(count)} ${count === 1 ? 'passage' : 'passages'}`;

/** How far the embedding is, by the worker's own record: the worker counts the passages without a vector and
 *  writes down when; the number of passages is of now. Nothing here says more embedded than the record does. */
function embeddedSoFar(state: MeaningState, at: number): FactSegment[] {
  const { recorded, chunks } = state;
  const failing = recorded.failure !== null;
  // The passages are of now and the worker's count is of when it counted: two segments, the count with its age.
  // Only a record that said "complete" throughout the reading, with a count of none, makes them one figure.
  const complete = recorded.complete && state.completeThroughout;
  const now: FactSegment = { text: passages(chunks), state: failing ? 'attention' : 'running' };
  if (recorded.unembedded === null || recorded.countedAt === null) return [now, { text: 'how many have a vector is not counted yet' }];
  if (complete && recorded.unembedded === 0) return [{ text: `${passages(chunks)} embedded`, state: 'ok' }];
  const counted = `${formatCount(recorded.unembedded)} ${complete ? 'could not be' : 'not'} embedded ${roughAgo(recorded.countedAt, at)}`;
  return complete ? [{ text: 'embedding complete', state: 'ok' }, { text: passages(chunks) }, { text: counted, state: 'attention' }] : [now, { text: counted }];
}

/** The fact `Meaning`: off where no embedding service is configured; otherwise how far the embedding is, what
 *  stands in its way, the model the index adopted and the graph that a question maps. None where the index has
 *  no conversation index yet. */
function meaningFact(reading: IndexReading): Fact | null {
  const { meaning } = reading;
  if (meaning.kind === 'none') return null;
  if (meaning.kind === 'failed') return { label: 'Meaning', value: [{ text: 'could not be read', state: 'error' }, { text: shown(meaning.reason), state: 'error' }] };
  const { state } = meaning;
  if (state.service === false) return { label: 'Meaning', value: [{ text: 'off', state: 'settled' }, { text: 'no embedding service in the search settings' }] };
  if (state.service === null) return { label: 'Meaning', value: [{ text: shown(state.unavailable === null ? 'the search settings cannot be read' : state.unavailable), state: 'attention' }] };
  const value = embeddedSoFar(state, reading.at);
  const { model, graph } = state;
  if (state.unavailable !== null) value.push({ text: shown(state.unavailable), state: 'attention' });
  else if (model === null || graph === null || graph.saved === null) value.push({ text: NOTHING_TO_RANK });
  if (model !== null) value.push({ text: `model ${cutText(shown(model.name), MODEL_NAME_CHARACTERS)}, ${formatCount(model.dimensions)} wide` });
  if (graph !== null && graph.saved !== null) {
    value.push({ text: `graph of ${formatCount(graph.saved.vectors)} vectors${graph.savedAt === null ? ' saved' : ` saved ${roughAgo(graph.savedAt, reading.at)}`}` });
    if (graph.newer > 0) value.push({ text: `${formatCount(graph.newer)} not in it yet` });
  } else if (graph !== null && graph.unusable !== null && graph.unusable !== 'not-saved') value.push({ text: `the saved graph cannot be used (${graph.unusable})`, state: 'attention' });
  return { label: 'Meaning', value };
}

/** `first build` exactly while no pass has begun or no file was settled yet. */
function firstBuild(reading: IndexReading): boolean {
  return reading.progress.setting === null || reading.files === reading.neverRead;
}

function workerFact(state: PaneState): Fact {
  const { half, index } = state;
  const own: FactSegment = half.worker === null ? { text: 'this session runs no worker' } : { text: `this session's worker runs (pid ${half.worker})` };
  if (index.kind !== 'read') return { label: 'Worker', value: [own] };
  const { reading } = index;
  const { lease } = reading;
  if (lease === null) return { label: 'Worker', value: [{ text: 'no worker holds the lease', state: 'attention' }, half.worker === null ? own : { text: `this session's worker (pid ${half.worker}) has not taken it` }] };
  if (reading.leaseExpired) {
    return { label: 'Worker', value: [{ text: `the lease of pid ${lease.pid} has expired`, state: 'attention' }, { text: `renewed ${ago(lease.renewed, reading.at)}` }, { text: 'the next worker that looks takes it' }] };
  }
  const value: FactSegment[] = [lease.pid === half.worker ? { text: `this session's worker holds the lease (pid ${lease.pid})`, state: 'ok' } : { text: `another session's worker holds the lease (pid ${lease.pid})` }];
  if (lease.doing === DOING_WAITING) value.push({ text: 'idle' });
  else if (firstBuild(reading)) value.push({ text: 'first build', state: 'running' });
  else if (lease.doing === DOING_INDEXING) value.push({ text: 'indexing', state: 'running' });
  else {
    const words = DOING_WORDS.get(lease.doing);
    value.push({ text: words === undefined ? shown(lease.doing) : words, state: 'running' });
  }
  value.push({ text: `lease renewed ${ago(lease.renewed, reading.at)}` });
  return { label: 'Worker', value };
}

function indexFact(state: PaneState): Fact {
  const where: FactSegment = { text: homeRelative(state.root, state.home) };
  const { index } = state;
  if (index.kind === 'read') return { label: 'Index', value: [where, { text: `${formatBytes(index.reading.diskBytes)} on disk` }] };
  if (index.kind === 'late') return { label: 'Index', value: [{ text: NOT_READ_IN_TIME, state: 'attention' }, { text: `the catalogue gave nothing within ${index.bound / SECOND_MILLISECONDS} s` }, where] };
  if (index.kind === 'failed') return { label: 'Index', value: [{ text: 'could not be read', state: 'error' }, { text: shown(index.reason), state: 'error' }, where] };
  return { label: 'Index', value: [where, { text: 'no catalogue yet: nothing is indexed', state: 'settled' }] };
}

/** The facts of the status pane and the state in its title. Off, the switch alone. */
export function statusFacts(state: PaneState): { readonly state: FactsState; readonly groups: readonly FactGroup[] } {
  const source = SOURCE_WORDS[state.source];
  if (!state.enabled) {
    return { state: { text: `off · ${source}`, state: 'settled' }, groups: [[
      { label: 'State', value: [{ text: `off (${source} setting)`, state: 'settled' },
        state.half.offered ? { text: 'this session keeps the tool and its worker until the end of its next turn', state: 'attention' } : { text: 'no tool, no worker, and the index is not read' }] },
      { label: 'Switch', value: [{ text: '/session-index settings switches it on for this session, this project or the account' }] },
    ]] };
  }
  const failed = errors(state);
  const faulty = state.place.read.kind === 'faulty' ? state.place.read.reason : null;
  const indexes: FactSegment[] = [{ text: 'the conversation of every session' }, { text: ACTIVITY_FACT[state.setting] }];
  if (faulty !== null) indexes.push({ text: `${INDEXED_FILE} is faulty: ${shown(faulty)}`, state: 'attention' });
  const first: Fact[] = [...failed,
    { label: 'State', value: [{ text: `on (${source} setting)`, state: 'ok' },
      state.half.offered ? { text: 'session_recall is offered' }
        // A session reads its settings again at the end of a turn, and follows them only where it can read both.
        : faulty !== null ? { text: `session_recall is not offered: while ${INDEXED_FILE} is faulty this session keeps its tool and its worker as they are`, state: 'attention' }
        : { text: 'session_recall is offered from the end of this session\'s next turn', state: 'attention' }] }];
  if (state.index.kind === 'read') {
    const { reading } = state.index;
    const under = reading.progress.setting;
    if (under !== null && under !== state.setting) indexes.push({ text: `the worker's last pass began under "${VALUE_WORDS[under]}"`, state: 'attention' });
    const waiting = left(reading);
    first.push({ label: 'Indexes', value: indexes },
      { label: 'Indexed', value: [{ text: `${formatCount(filesRead(reading))} of ${sessionFiles(reading.files)} in full`, ...(reading.progress.unread.files === 0 ? {} : { state: 'running' as const }) },
        { text: `${formatBytes(textIndexed(reading, state.setting))} of text counted for this setting` }] },
      { label: 'Waiting', value: waiting.length === 0 ? [{ text: 'nothing' }] : waiting });
    const meaning = meaningFact(reading);
    if (meaning !== null) first.push(meaning);
  } else first.push({ label: 'Indexes', value: indexes });
  const attention = failed.length > 0 || faulty !== null;
  return { state: attention ? { text: 'attention', state: 'attention' } : { text: `on · ${source}`, state: 'ok' }, groups: [first, [workerFact(state), indexFact(state)]] };
}

/** The facts as plain text: what the command says outside the terminal interface, and what `d` shows in the pane. */
export function statusText(state: PaneState): string {
  const facts = statusFacts(state);
  return [`Session index: ${facts.state.text}`, ...facts.groups.flatMap((group) => group.map((fact) => `${fact.label}: ${fact.value.map((segment) => segment.text).join(' · ')}`))].join('\n');
}

/** The row and the widget of the /pony overview: what the session holds, without a look at a file or the index. */
export function overview(on: boolean, source: ScopedSettingsOrigin, half: SessionHalf): PonySummary {
  const words = SOURCE_WORDS[source];
  if (!on) return { state: { text: `off · ${words}`, state: 'settled' }, facts: [[{ label: 'State', value: [{ text: `off (${words} setting)`, state: 'settled' }, { text: 'no tool, no worker' }] }]] };
  const stopped = half.worker === null && half.ended !== null;
  return { state: stopped ? { text: 'attention', state: 'attention' } : { text: `on · ${words}`, state: 'ok' }, facts: [[
    { label: 'State', value: [{ text: `on (${words} setting)`, state: 'ok' }, { text: 'session_recall is offered' }] },
    { label: 'Indexes', value: [{ text: 'the conversation of every session' }, { text: ACTIVITY_FACT[half.setting] }] },
    { label: 'Worker', value: [half.worker !== null ? { text: `this session's worker runs (pid ${half.worker})` }
      : half.ended !== null ? { text: `this session's worker ended: ${shown(half.ended.said)}`, state: 'error' } : { text: 'this session runs no worker' }] },
  ]] };
}
