// Chronicle's archive of session transcripts, through the MCP tool `search_sessions` of the server `chronicle`.
import { Type, type Static } from 'typebox';
import { Check } from 'typebox/value';
import { failureReason, mcpAnswer, mcpOffered, mcpTool } from './mcp.ts';
import { wholeFrom, type RecallSource, type SourceQuery, type SourceReading } from './source.ts';

export const CHRONICLE_SEARCH = mcpTool('chronicle', 'search_sessions');
export const CHRONICLE_READ = mcpTool('chronicle', 'read_message_context');
/** The longest query the tool takes, in characters. */
export const CHRONICLE_LONGEST_QUERY = 2_048;
/** How much of the transcript a hit's read call asks for on either side of the passage, in bytes: the most the tool gives. */
export const CHRONICLE_CONTEXT_BYTES = 2_048;
const MILLISECOND = 1;

const uuid = Type.String({ pattern: '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' });
const text = Type.Union([Type.String(), Type.Null()]);
const span = Type.Object({ messageId: Type.String({ minLength: 1 }), start: wholeFrom(0), end: wholeFrom(0) });
/** A hit is one session with its best passage; the passage's first span is what a read is anchored at. */
const hit = Type.Object({
  session: Type.Object({
    id: uuid,
    view: Type.Object({ revision: wholeFrom(1), generationId: Type.Union([uuid, Type.Null()]) }),
    metadata: Type.Object({ title: Type.String(), project: text, startedAt: text }),
  }),
  chunks: Type.Array(Type.Object({ text: Type.String(), spans: Type.Array(span, { minItems: 1 }) }), { minItems: 1 }),
});
const answer = Type.Object({ Search: Type.Object({ result: Type.Object({
  hits: Type.Array(hit),
  total: wholeFrom(0),
  countScope: Type.Union([Type.Literal('ExactMatches'), Type.Literal('CandidateWindow')]),
}) }) });

/** The instant of a date or a date and time as the tool wants it. A date is the beginning of that day in UTC. */
function instant(value: string, shiftMs: number): string {
  return new Date(Date.parse(value) + shiftMs).toISOString();
}
/**
 * The bounds on a session's start. The tool's bounds include their instant; recall's `before` does not, so the
 * instant asked for is the millisecond before it.
 */
function bounds(query: SourceQuery): { readonly after: string | null; readonly before: string | null } {
  return { after: query.after === null ? null : instant(query.after, 0), before: query.before === null ? null : instant(query.before, -MILLISECOND) };
}

function read(body: string): SourceReading {
  let parsed: unknown;
  try { parsed = JSON.parse(body); }
  catch { return { kind: 'unreadable' }; }
  if (!Check(answer, parsed)) return { kind: 'unreadable' };
  const { hits, total, countScope } = parsed.Search.result;
  return {
    kind: 'hits', partial: null,
    // Of a ranking the server counts the candidates it ranked, not what matches.
    total: countScope === 'ExactMatches' ? total : null,
    hits: hits.map(({ session, chunks }: Static<typeof hit>) => ({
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
  holds: 'Chronicle: the archived transcripts of earlier agent sessions, one hit a session with its best passage',
  place: 'remote',
  tools: [CHRONICLE_SEARCH, CHRONICLE_READ],
  offered: mcpOffered('chronicle'),
  abilities: { modes: { lexical: 'lexical', semantic: 'semantic', hybrid: 'hybrid', literal: null }, project: true, dates: true, longestQuery: CHRONICLE_LONGEST_QUERY },
  // Not the service's hybrid: under a filter that few sessions pass, as a project is, its searches by meaning have run to their deadline.
  ownMode: 'lexical',
  plan(query) {
    const { after, before } = bounds(query);
    return {
      kind: 'call',
      call: { tool: CHRONICLE_SEARCH, args: {
        query: query.query, mode: query.mode,
        ...(query.scope === 'project' ? { project: query.project.directory } : {}),
        ...(after === null ? {} : { after }), ...(before === null ? {} : { before }),
        limit: query.limit,
      } },
      searched: `the indexed sessions ${query.scope === 'project' ? `whose project is ${query.project.directory}` : 'of every project'}` +
        `${after === null ? '' : `, started from ${after} on`}${before === null ? '' : `, started up to ${before}`}`,
    };
  },
  read(outcome) {
    if (outcome.isError) return { kind: 'failed', reason: failureReason(outcome.text) };
    const whole = mcpAnswer(outcome);
    return whole === null ? { kind: 'unreadable' } : read(whole.text);
  },
};
