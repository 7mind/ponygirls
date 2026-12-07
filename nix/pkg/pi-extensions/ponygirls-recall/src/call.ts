// One call of `recall`: which sources are asked, each under its bound of time, and what each came to.
import { mcpAbsence } from './mcp.ts';
import { isReadOf, RECALL_MODES, type RecallHit, type RegisteredTool, type RecallMode, type RecallScope, type RecallSource, type SessionProject, type SourceQuery, type ToolArguments, type ToolCall, type ToolOutcome } from './source.ts';

/** How long one source has, by where it is, and how long the whole call has. */
export interface RecallBounds { readonly localSourceMs: number; readonly remoteSourceMs: number; readonly callMs: number }
export const LOCAL_SOURCE_BOUND_MS = 5_000;
export const REMOTE_SOURCE_BOUND_MS = 15_000;
export const CALL_BOUND_MS = 20_000;
export const DEFAULT_BOUNDS: RecallBounds = { localSourceMs: LOCAL_SOURCE_BOUND_MS, remoteSourceMs: REMOTE_SOURCE_BOUND_MS, callMs: CALL_BOUND_MS };
/** The most of a failure's reason that a status repeats, in UTF-16 units. */
export const REASON_MAX_CHARS = 300;
/** The most of an answer that could not be read that its status repeats. */
export const UNREADABLE_BEGINNING_CHARS = 200;
const CANCELLED = 'recall was cancelled';
/** The reason of a failure that came with no text. */
const NO_REASON = 'its tool gave an error without a text';

/** The clocks and the timers of a call. */
export interface RecallTimers {
  /** The time of day, in milliseconds since the epoch: the timestamp of the statistics, and nothing that is measured. */
  now(): number;
  /** Milliseconds on a clock that never steps: what the bounds and the durations are measured with. */
  elapsed(): number;
  /** Runs `run` once after `ms` milliseconds unless the returned function is called first. */
  after(ms: number, run: () => void): () => void;
}
export const SYSTEM_TIMERS: RecallTimers = {
  now: () => Date.now(),
  elapsed: () => performance.now(),
  after: (ms, run) => { const timer = setTimeout(run, ms); return () => clearTimeout(timer); },
};

export type ToolExposure = 'direct' | 'model-only' | 'codemode' | 'deferred' | 'hidden';
/** The session's tools as one call sees them. */
export interface ToolHost {
  /** Every registered tool with its exposure and its parameters as registered. */
  registered(): readonly { readonly name: string; readonly exposure: ToolExposure; readonly parameters: unknown }[];
  /** The names of the active tools. */
  active(): readonly string[];
  /** Runs a tool through the session's pipeline. `signal` ends it. */
  execute(tool: string, args: ToolArguments, signal: AbortSignal): Promise<ToolOutcome>;
}

/** A query as the caller made it; null is what the caller did not choose. */
export interface RecallQuery {
  readonly query: string;
  /** The ids of the sources to ask, or null for every source. */
  readonly sources: readonly string[] | null;
  readonly scope: RecallScope;
  readonly project: SessionProject;
  readonly after: string | null;
  readonly before: string | null;
  readonly mode: RecallMode | null;
  readonly limit: number;
}

/** What was asked of a source that was called. `modeChosen` is false where the mode is the source's own. */
interface Asked { readonly mode: string; readonly modeChosen: boolean; readonly searched: string; readonly durationMs: number }
type AskedOutcome =
  // `ranking` is there only where the source's reading had it: the hits are the first of a ranking, which it names.
  | { readonly status: 'answered'; readonly hits: readonly RecallHit[]; readonly total: number | null; readonly partial: string | null; readonly ranking?: string }
  | { readonly status: 'empty'; readonly partial: string | null }
  | { readonly status: 'failed' | 'timed-out'; readonly reason: string };
type UnaskedOutcome = { readonly status: 'unavailable' | 'not-installed' | 'not-applicable'; readonly reason: string };
export type SourceResult = { readonly id: string; readonly title: string } & ((Asked & AskedOutcome) | UnaskedOutcome);
export type SourceStatus = SourceResult['status'];

/** White space, and U+0085, the one line end of the Unicode Standard that the language does not count as white space. */
const WHITE_SPACE = /[\s\u0085]+/g;
/** The beginning of a text, in one line, without parting a surrogate pair. */
export function beginning(text: string, most: number): string {
  const line = text.replace(WHITE_SPACE, ' ').trim();
  if (line.length <= most) return line;
  let end = most - 1;
  const before = line.codePointAt(end - 1);
  if (before !== undefined && before > 0xffff) end--;
  return `${line.slice(0, end)}…`;
}

type Unasked = { readonly kind: 'unasked' } & UnaskedOutcome;
type Planned = { readonly kind: 'planned'; readonly query: SourceQuery; readonly modeChosen: boolean; readonly tool: string; readonly args: ToolArguments; readonly searched: string };

/** The session's tools as they are when a call begins. */
export interface ToolsNow { readonly registered: ReturnType<ToolHost['registered']>; readonly active: ReadonlySet<string> }

/** Why a source's tools cannot be called now, or null where they can. */
export function presence(source: RecallSource, { registered, active }: ToolsNow): Unasked | null {
  for (const tool of source.tools) {
    const found = registered.find(({ name }) => name === tool);
    if (found === undefined) return { kind: 'unasked', status: 'not-installed', reason: `its tool ${tool} is not registered in this session${mcpAbsence(tool)}` };
    if (found.exposure === 'hidden') return { kind: 'unasked', status: 'unavailable', reason: `its tool ${tool} is withdrawn: ${source.offered}` };
    // Pi lets a tool call a direct tool only while it is active, and a model-only tool never.
    if (found.exposure === 'model-only') return { kind: 'unasked', status: 'unavailable', reason: `its tool ${tool} is declared to the model only, so no tool can call it` };
    if (found.exposure === 'direct' && !active.has(tool)) {
      return { kind: 'unasked', status: 'unavailable', reason: `its tool ${tool} is registered but not active in this session, so no tool can call it` };
    }
  }
  return null;
}

/** What is asked of one source, or why nothing is: a mode or a date that was chosen is applied or the source is not asked. */
function planFor(source: RecallSource, query: RecallQuery, tools: ToolsNow): Unasked | Planned {
  const absent = presence(source, tools);
  if (absent !== null) return absent;
  const unasked = (reason: string): Unasked => ({ kind: 'unasked', status: 'not-applicable', reason });
  const { abilities } = source;
  const mode = query.mode === null ? source.ownMode : abilities.modes[query.mode];
  if (mode === null) {
    return unasked(`it cannot search in mode ${query.mode}; it has ${RECALL_MODES.filter(known => abilities.modes[known] !== null).join(', ')}`);
  }
  if (!abilities.dates && (query.after !== null || query.before !== null)) return unasked('it cannot narrow a search by date (after, before)');
  if (abilities.longestQuery !== null && query.query.length > abilities.longestQuery) {
    return unasked(`its tool takes a query of at most ${abilities.longestQuery} UTF-16 units; this one has ${query.query.length}`);
  }
  const asked: SourceQuery = { query: query.query, mode, scope: query.scope, project: query.project, after: query.after, before: query.before, limit: query.limit };
  const registered = source.tools.map((name): RegisteredTool => {
    const found = tools.registered.find(tool => tool.name === name);
    if (found === undefined) throw new Error(`Recall invariant violated: the tool ${name} of the source ${source.id} is callable and not registered`);
    return { name, parameters: found.parameters };
  });
  const plan = source.plan(asked, registered);
  if (plan.kind === 'not-applicable') return unasked(plan.reason);
  if (!source.tools.includes(plan.call.tool)) throw new Error(`Recall invariant violated: the source ${source.id} plans a call of ${plan.call.tool}, which it does not name`);
  return { kind: 'planned', query: asked, modeChosen: query.mode !== null, tool: plan.call.tool, args: plan.call.args, searched: plan.searched };
}

function callBoundReason(bounds: RecallBounds): string {
  return `no answer within the ${bounds.callMs} ms of the whole call`;
}

/**
 * One source's call, in a call of `recall` that began at `started`: it ends with the tool's outcome, at the source's
 * bound, or when `ended` is aborted with its reason, whichever is first. An outcome that comes at or after a bound is
 * a timeout though the timer of that bound has not run yet: the event loop may have been held. No nested call is made
 * once `ended` is aborted, and the one that is out is ended whenever the source is given up.
 */
function ask(source: RecallSource, planned: Planned, host: ToolHost, timers: RecallTimers, bounds: RecallBounds, started: number, ended: AbortSignal): Promise<SourceResult> {
  const nested = new AbortController();
  const own = source.place === 'local' ? bounds.localSourceMs : bounds.remoteSourceMs;
  const ownReason = `no answer within its ${own} ms`;
  return new Promise(resolve => {
    let settled = false;
    /** `mode` is the mode the source says it answered in, where it says so; else the one it was asked for. */
    const settle = (outcome: AskedOutcome, mode: string) => {
      if (settled) return;
      settled = true;
      cancelOwn();
      ended.removeEventListener('abort', atEnd);
      resolve({ id: source.id, title: source.title, mode, modeChosen: planned.modeChosen, searched: planned.searched,
        durationMs: Math.round(timers.elapsed() - started), ...outcome });
    };
    const asked = planned.query.mode;
    const failed = (reason: string) => settle({ status: 'failed', reason: reason.trim() === '' ? NO_REASON : beginning(reason, REASON_MAX_CHARS) }, asked);
    const givenUp = (reason: string) => { settle({ status: 'timed-out', reason }, asked); nested.abort(); };
    /** Whether a bound has passed; then the source is given up for the bound that came first. */
    const overdue = (): boolean => {
      if (timers.elapsed() - started < Math.min(own, bounds.callMs)) return false;
      givenUp(own <= bounds.callMs ? ownReason : callBoundReason(bounds));
      return true;
    };
    const cancelOwn = timers.after(own, () => givenUp(ownReason));
    const atEnd = () => givenUp(String(ended.reason));
    if (ended.aborted) { atEnd(); return; }
    ended.addEventListener('abort', atEnd, { once: true });
    (async () => host.execute(planned.tool, planned.args, nested.signal))().then(outcome => {
      if (settled || overdue()) return;
      const reading = source.read(outcome, planned.query);
      if (reading.kind === 'failed') failed(reading.reason);
      // The tool's own bound ended the search: the nested call has ended by itself, and there is nothing to abort.
      else if (reading.kind === 'timed-out') settle({ status: 'timed-out', reason: beginning(reading.reason, REASON_MAX_CHARS) }, asked);
      else if (reading.kind === 'unreadable') failed(`its answer could not be read; it begins: ${beginning(outcome.text, UNREADABLE_BEGINNING_CHARS)}`);
      else if (reading.hits.length === 0) settle({ status: 'empty', partial: reading.partial }, reading.mode === undefined ? asked : reading.mode);
      // A source that returns more than was asked for is cut to what was asked.
      else settle({ status: 'answered', hits: reading.hits.slice(0, planned.query.limit), total: reading.total, partial: reading.partial, ...(reading.ranking === undefined ? {} : { ranking: reading.ranking }) }, reading.mode === undefined ? asked : reading.mode);
    }).catch((error: unknown) => { if (!settled && !overdue()) failed(error instanceof Error ? error.message : String(error)); });
  });
}

/**
 * Puts one query to every source of `sources` that `query.sources` names, is installed and available, and can
 * apply what was chosen: all at once, each once. The results are in the order of `sources`, one a source that was
 * named. Rejects only when `signal` ends the call; then every nested call is ended too.
 */
export async function recall(sources: readonly RecallSource[], query: RecallQuery, host: ToolHost, timers: RecallTimers, bounds: RecallBounds, signal: AbortSignal): Promise<SourceResult[]> {
  if (signal.aborted) throw new Error(CANCELLED);
  const chosen = query.sources;
  const named = chosen === null ? sources : sources.filter(source => chosen.includes(source.id));
  const tools: ToolsNow = { registered: host.registered(), active: new Set(host.active()) };
  const plans = named.map(source => ({ source, plan: planFor(source, query, tools) }));
  // Aborted with the reason that the sources still out are given up for: the call's own bound, or the caller's signal.
  const ended = new AbortController();
  const started = timers.elapsed();
  const cancelBound = timers.after(bounds.callMs, () => ended.abort(callBoundReason(bounds)));
  let onCancel = () => {};
  const cancelled = new Promise<never>((_resolve, reject) => {
    onCancel = () => { ended.abort(CANCELLED); reject(new Error(CANCELLED)); };
    signal.addEventListener('abort', onCancel, { once: true });
  });
  try {
    return await Promise.race([cancelled, Promise.all(plans.map(({ source, plan }): Promise<SourceResult> => plan.kind === 'unasked'
      ? Promise.resolve({ id: source.id, title: source.title, status: plan.status, reason: plan.reason })
      : ask(source, plan, host, timers, bounds, started, ended.signal)))]);
  } finally {
    cancelBound();
    signal.removeEventListener('abort', onCancel);
  }
}

/** What a read through `recall` came to. `text` is the tool's text as it gave it. */
export type ReadResult = { readonly id: string; readonly title: string; readonly tool: string } & (
  | { readonly status: 'read'; readonly text: string; readonly durationMs: number }
  | { readonly status: 'failed' | 'timed-out'; readonly reason: string; readonly durationMs: number }
  | { readonly status: 'unavailable' | 'not-installed'; readonly reason: string });

/** The source whose read this call is, or undefined: no other call is made through `recall`. */
export function sourceOfRead(sources: readonly RecallSource[], call: ToolCall): RecallSource | undefined {
  return sources.find(source => source.reads !== null && isReadOf(source.reads, call));
}

/**
 * Reads a hit: the call of its read line, made once, under what holds for a search of that source. Whether the
 * source's tools can be called is `presence`'s to say; the source's own bound ends a read that takes longer, and an
 * outcome that comes at or after the bound is a timeout too. Rejects when `signal` ends the call, and where the call
 * is no read of a source of `sources`: the caller refuses such a call before it comes here.
 */
export async function readHit(sources: readonly RecallSource[], call: ToolCall, host: ToolHost, timers: RecallTimers, bounds: RecallBounds, signal: AbortSignal): Promise<ReadResult> {
  if (signal.aborted) throw new Error(CANCELLED);
  const source = sourceOfRead(sources, call);
  if (source === undefined) throw new Error(`Recall invariant violated: ${call.tool} is no read of a source`);
  const named = { id: source.id, title: source.title, tool: call.tool };
  const absent = presence(source, { registered: host.registered(), active: new Set(host.active()) });
  if (absent !== null) return { ...named, status: absent.status === 'not-installed' ? 'not-installed' : 'unavailable', reason: absent.reason };
  const own = source.place === 'local' ? bounds.localSourceMs : bounds.remoteSourceMs;
  const nested = new AbortController();
  const started = timers.elapsed();
  return new Promise((resolve, reject) => {
    let settled = false;
    const settle = (end: () => void) => {
      if (settled) return;
      settled = true;
      cancelOwn();
      signal.removeEventListener('abort', onCancel);
      end();
    };
    const took = () => Math.round(timers.elapsed() - started);
    const failed = (reason: string) => settle(() => resolve({ ...named, status: 'failed', reason: reason.trim() === '' ? NO_REASON : beginning(reason, REASON_MAX_CHARS), durationMs: took() }));
    const givenUp = () => { settle(() => resolve({ ...named, status: 'timed-out', reason: `no answer within its ${own} ms`, durationMs: took() })); nested.abort(); };
    const overdue = (): boolean => {
      if (timers.elapsed() - started < own) return false;
      givenUp();
      return true;
    };
    const onCancel = () => { settle(() => reject(new Error(CANCELLED))); nested.abort(); };
    const cancelOwn = timers.after(own, givenUp);
    signal.addEventListener('abort', onCancel, { once: true });
    (async () => host.execute(call.tool, call.args, nested.signal))().then(outcome => {
      if (settled || overdue()) return;
      if (outcome.isError) failed(outcome.text);
      else settle(() => resolve({ ...named, status: 'read', text: outcome.text, durationMs: took() }));
    }).catch((error: unknown) => { if (!settled && !overdue()) failed(error instanceof Error ? error.message : String(error)); });
  });
}
