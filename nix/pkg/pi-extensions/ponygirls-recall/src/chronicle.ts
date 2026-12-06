// Chronicle's archive of session transcripts, through the MCP tool `search_sessions` of the server `chronicle`.
import { Type, type Static } from 'typebox';
import { Check } from 'typebox/value';
import { failureReason, mcpAnswer, mcpOffered, mcpTool } from './mcp.ts';
import type { RecallSource, SourceQuery, SourceReading } from './source.ts';

export const CHRONICLE_SEARCH = mcpTool('chronicle', 'search_sessions');
export const CHRONICLE_READ = mcpTool('chronicle', 'read_message_context');
/** The longest query the tool takes, in UTF-16 units. */
export const CHRONICLE_LONGEST_QUERY = 2_048;
/** The longest project the tool's filter takes, in UTF-16 units. */
export const CHRONICLE_LONGEST_PROJECT = 256;
/** How much of the transcript a hit's read call asks for on either side of the passage, in bytes: the most the tool gives. */
export const CHRONICLE_CONTEXT_BYTES = 2_048;
/** The bounds of what a read is anchored at: the bytes of the passage's span, the units of a message's id, and the tool's whole numbers. */
const ANCHOR_MAX_BYTES = 2_048;
const MESSAGE_ID_MAX_UNITS = 256;
const INT_MAX = 2_147_483_647;
const MICROS_A_SECOND = 1_000_000n;
const MICROSECOND = 1n;
const FRACTION_DIGITS = 6;

const uuid = Type.String({ pattern: '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' });
const text = Type.Union([Type.String(), Type.Null()]);
const offset = Type.Integer({ minimum: 0, maximum: INT_MAX });
const span = Type.Object({ messageId: Type.String({ minLength: 1, maxLength: MESSAGE_ID_MAX_UNITS }), start: offset, end: offset });
/** A hit is one session with its best passage; the passage's first span is what a read is anchored at. */
const hit = Type.Object({
  session: Type.Object({
    id: uuid,
    view: Type.Object({ revision: Type.Integer({ minimum: 1, maximum: INT_MAX }), generationId: Type.Union([uuid, Type.Null()]) }),
    metadata: Type.Object({ title: Type.String(), project: text, startedAt: text }),
  }),
  chunks: Type.Array(Type.Object({ text: Type.String(), spans: Type.Array(span, { minItems: 1 }) }), { minItems: 1 }),
});
const answer = Type.Object({ Search: Type.Object({ result: Type.Object({
  hits: Type.Array(hit),
  total: Type.Integer({ minimum: 0, maximum: INT_MAX }),
  countScope: Type.Union([Type.Literal('ExactMatches'), Type.Literal('CandidateWindow')]),
}) }) });

/** A date, or a date and a time with its zone, as recall takes one and as the service writes a session's start. */
const INSTANT = /^(\d{4}-\d{2}-\d{2})(?:[Tt](\d{2}:\d{2})(?::(\d{2}))?(?:\.(\d*))?([Zz]|[+-]\d{2}:\d{2}))?$/;
interface Instant { readonly second: bigint; readonly digits: string }
/** The whole second of an instant since the epoch, and the digits of its fraction; null for a text of another form. */
function instantOf(value: string): Instant | null {
  const parts = INSTANT.exec(value);
  if (parts === null) return null;
  const [, day, minute, second, digits, zone] = parts;
  const whole = Date.parse(minute === undefined ? `${day}T00:00:00Z` : `${day}T${minute}:${second === undefined ? '00' : second}${zone.toUpperCase()}`);
  return Number.isNaN(whole) ? null : { second: BigInt(whole) / 1000n, digits: digits === undefined ? '' : digits };
}
/** The first microsecond that is not before the instant: the service compares a session's start to the microsecond. */
function microsecondFrom(at: Instant): bigint {
  const micros = BigInt(at.digits.slice(0, FRACTION_DIGITS).padEnd(FRACTION_DIGITS, '0'));
  return at.second * MICROS_A_SECOND + micros + (/[1-9]/.test(at.digits.slice(FRACTION_DIGITS)) ? MICROSECOND : 0n);
}
/** The microsecond the service places a session's start at: the fraction to the nearest microsecond, a half to the even one, by its own arithmetic. */
function microsecondOfStart(at: Instant): bigint {
  const scaled = at.digits === '' ? 0 : Number.parseFloat(`0.${at.digits}`) * 1_000_000;
  const nearest = Math.round(scaled);
  return at.second * MICROS_A_SECOND + BigInt(Math.abs(scaled % 1) === 0.5 && nearest % 2 !== 0 ? nearest - 1 : nearest);
}
/** A microsecond as the instant the tool takes: UTC, with all six digits. Null outside the years 0001 to 9999, which the service does not place. */
function instantText(microsecond: bigint): string | null {
  if (microsecond < -62_135_596_800n * MICROS_A_SECOND || microsecond >= 253_402_300_800n * MICROS_A_SECOND) return null;
  const second = microsecond / MICROS_A_SECOND - (microsecond % MICROS_A_SECOND < 0n ? 1n : 0n);
  const fraction = microsecond - second * MICROS_A_SECOND;
  return `${new Date(Number(second) * 1000).toISOString().slice(0, 'YYYY-MM-DDTHH:MM:SS'.length)}.${String(fraction).padStart(FRACTION_DIGITS, '0')}Z`;
}

/**
 * The bounds on a session's start as the tool takes them: both include their microsecond. recall's `after` includes
 * its instant and its `before` does not, so the bounds are the first microsecond not before `after`, and the last
 * microsecond before `before`.
 */
interface Bounds { readonly from: bigint | null; readonly to: bigint | null }
function boundsOf(query: SourceQuery): Bounds | null {
  const after = query.after === null ? null : instantOf(query.after), before = query.before === null ? null : instantOf(query.before);
  if ((query.after !== null && after === null) || (query.before !== null && before === null)) return null;
  return { from: after === null ? null : microsecondFrom(after), to: before === null ? null : microsecondFrom(before) - MICROSECOND };
}

/** Whether a hit is what was asked for: of the project, and started within the bounds. A start that cannot be placed is not known to be. */
function asked(found: Static<typeof hit>, query: SourceQuery, bounds: Bounds): boolean {
  const { project, startedAt } = found.session.metadata;
  if (query.scope === 'project' && project !== query.project.directory) return false;
  if (bounds.from === null && bounds.to === null) return true;
  const start = startedAt === null ? null : instantOf(startedAt);
  if (start === null) return false;
  const at = microsecondOfStart(start);
  return (bounds.from === null || at >= bounds.from) && (bounds.to === null || at <= bounds.to);
}
/** Whether the tool's read takes a span as its anchor. */
function anchors(at: Static<typeof span>): boolean {
  return at.end >= at.start && at.end - at.start <= ANCHOR_MAX_BYTES;
}

function read(body: string, query: SourceQuery): SourceReading {
  let parsed: unknown;
  try { parsed = JSON.parse(body); }
  catch { return { kind: 'unreadable' }; }
  const bounds = boundsOf(query);
  if (!Check(answer, parsed) || bounds === null) return { kind: 'unreadable' };
  const { hits, total, countScope } = parsed.Search.result;
  // A hit outside what was asked for, or one whose passage no read can be anchored at, is another form of answer.
  if (hits.some(found => !asked(found, query, bounds) || !anchors(found.chunks[0].spans[0]))) return { kind: 'unreadable' };
  return {
    kind: 'hits', partial: null,
    // Of a ranking the server counts the candidates it ranked, not what matches.
    total: countScope === 'ExactMatches' ? total : null,
    hits: hits.map(({ session, chunks }) => ({
      what: `session ${session.id} "${session.metadata.title}" (started ${session.metadata.startedAt === null ? 'at an unrecorded time' : session.metadata.startedAt}; project ${session.metadata.project === null ? 'unrecorded' : session.metadata.project})`,
      excerpt: chunks[0].text,
      read: { tool: CHRONICLE_READ, args: { sessionId: session.id, view: { revision: session.view.revision, generationId: session.view.generationId },
        anchor: { messageId: chunks[0].spans[0].messageId, start: chunks[0].spans[0].start, end: chunks[0].spans[0].end },
        beforeBytes: CHRONICLE_CONTEXT_BYTES, afterBytes: CHRONICLE_CONTEXT_BYTES } },
    })),
  };
}

export const CHRONICLE: RecallSource = {
  id: 'chronicle',
  title: 'Chronicle',
  holds: 'the archived transcripts of earlier agent sessions: one hit a session, with its best passage',
  place: 'remote',
  tools: [CHRONICLE_SEARCH, CHRONICLE_READ],
  offered: mcpOffered('chronicle'),
  abilities: { modes: { lexical: 'lexical', semantic: 'semantic', hybrid: 'hybrid', literal: null }, project: true, dates: true, longestQuery: CHRONICLE_LONGEST_QUERY },
  // Not the service's hybrid: under a filter that few sessions pass, as a project is, its searches by meaning have run to their deadline.
  ownMode: 'lexical',
  plan(query) {
    const { directory } = query.project;
    if (query.scope === 'project' && (directory.length === 0 || directory.length > CHRONICLE_LONGEST_PROJECT)) {
      return { kind: 'not-applicable', reason: `its tool takes a project of at most ${CHRONICLE_LONGEST_PROJECT} UTF-16 units, and this session's working directory has ${directory.length}; scope all asks every project` };
    }
    const bounds = boundsOf(query);
    const after = bounds === null || bounds.from === null ? null : instantText(bounds.from), before = bounds === null || bounds.to === null ? null : instantText(bounds.to);
    if (bounds === null || (bounds.from !== null && after === null) || (bounds.to !== null && before === null)) return { kind: 'not-applicable', reason: 'its tool places dates of the years 0001 to 9999 only' };
    return {
      kind: 'call',
      call: { tool: CHRONICLE_SEARCH, args: {
        query: query.query, mode: query.mode,
        ...(query.scope === 'project' ? { project: directory } : {}),
        ...(after === null ? {} : { after }), ...(before === null ? {} : { before }),
        limit: query.limit,
      } },
      searched: `the indexed sessions ${query.scope === 'project' ? `whose project is ${directory}` : 'of every project'}` +
        `${after === null ? '' : `, started from ${after} on`}${before === null ? '' : `, started up to ${before}`}`,
    };
  },
  read(outcome, query) {
    if (outcome.isError) return { kind: 'failed', reason: failureReason(outcome.text) };
    const whole = mcpAnswer(outcome);
    return whole === null ? { kind: 'unreadable' } : read(whole.text, query);
  },
};
