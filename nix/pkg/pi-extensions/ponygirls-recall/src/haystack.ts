// Haystack's records of decisions and facts, through the MCP tool `retrieve` of the server `haystack`.
import { Type, type Static } from 'typebox';
import { Check } from 'typebox/value';
import { mcpAnswer, mcpOffered, mcpTool } from './mcp.ts';
import { errorReason, readCall, wholeFrom, type RecallSource, type SourceQuery, type SourceRead, type SourceReading } from './source.ts';

export const HAYSTACK_RETRIEVE = mcpTool('haystack', 'retrieve');
export const HAYSTACK_GET = mcpTool('haystack', 'get');
/** A read of a record: the tool `get`, which does nothing else. */
const READ: SourceRead = { tool: HAYSTACK_GET, always: {} };
/** The longest query `retrieve` takes, in UTF-16 units. */
export const HAYSTACK_LONGEST_QUERY = 2_048;
/** The bounds of one part of a key, the project or the item's name: UTF-16 units of the part, and bytes of it in UTF-8. */
const KEY_PART_MAX_UNITS = 256;
const KEY_PART_MAX_BYTES = 1_024;
const UNRESERVED = /^[A-Za-z0-9._~-]$/;
// A byte order mark at the beginning of a part is a character of the part, as it is to the service.
const utf8 = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true });

/** A part of a key as the service writes one: unreserved characters as they are, every other byte of its UTF-8 as %XX. */
function encodeKeyPart(part: string): string {
  return [...new TextEncoder().encode(part)].map(byte => UNRESERVED.test(String.fromCharCode(byte)) ? String.fromCharCode(byte) : `%${byte.toString(16).toUpperCase().padStart(2, '0')}`).join('');
}
/** The part that an encoded part of a key stands for, or null where the service's `get` would not take it. */
function decodeKeyPart(encoded: string): string | null {
  if (!/^(?:[A-Za-z0-9._~-]|%[0-9A-F]{2})+$/.test(encoded)) return null;
  const bytes = Uint8Array.from([...encoded.matchAll(/%([0-9A-F]{2})|(.)/g)].map(piece => piece[1] === undefined ? piece[2].charCodeAt(0) : Number.parseInt(piece[1], 16)));
  let part: string;
  try { part = utf8.decode(bytes); }
  catch { return null; }
  if (bytes.length > KEY_PART_MAX_BYTES || part.length > KEY_PART_MAX_UNITS || part.includes('\u0000') || encodeKeyPart(part) !== encoded) return null;
  return part;
}
/** The project of a key `<project>:<item>`, or null where the key is none that `get` takes. */
export function haystackProject(key: string): string | null {
  const parts = key.split(':');
  if (parts.length !== 2) return null;
  const project = decodeKeyPart(parts[0]);
  return project === null || decodeKeyPart(parts[1]) === null ? null : project;
}
/** The mode asked for where the caller chose none: no `mode` argument, so that the tool takes its own default. */
const OWN_DEFAULT = 'default';
const MODES = ['lexical', 'semantic', 'hybrid'] as const;

/** A count that the server sends as a decimal string. */
const count = Type.String({ pattern: '^(0|[1-9][0-9]{0,14})$' });
const found = Type.Object({ key: Type.String({ minLength: 1 }), revision: wholeFrom(1), field: Type.String({ minLength: 1 }), pointer: Type.String(), text: Type.String() });
/** The structured content of a `retrieve` answer, as far as a hit and its heading are made of it. */
const answer = Type.Object({
  sources: Type.Array(found),
  total: count,
  pending: count,
  countScope: Type.Union([Type.Literal('ExactMatches'), Type.Literal('CandidateWindow')]),
  effective_mode: Type.Union(MODES.map(mode => Type.Literal(mode))),
});

function read(structured: unknown, query: SourceQuery): SourceReading {
  if (!Check(answer, structured)) return { kind: 'unreadable' };
  // A chosen mode is answered in that mode or not read at all.
  if (query.mode !== OWN_DEFAULT && structured.effective_mode !== query.mode) return { kind: 'unreadable' };
  // A key that `get` would not take, and under the scope project a record of another project, are not what was asked for.
  const { repository } = query.project;
  for (const source of structured.sources) {
    const project = haystackProject(source.key);
    if (project === null || (query.scope === 'project' && (repository.kind !== 'named' || project !== repository.name))) return { kind: 'unreadable' };
  }
  const ranked = structured.effective_mode !== 'lexical';
  const hits = structured.sources.map((source: Static<typeof found>) => ({
    what: `record ${source.key} (revision ${source.revision}): its ${source.field === 'fields' ? `field ${source.pointer}` : source.field}`,
    excerpt: source.text,
    read: readCall(READ, { key: source.key }),
  }));
  return {
    kind: 'hits', hits, mode: structured.effective_mode,
    // Of a ranking the server counts the candidates it ranked, not what matches.
    total: structured.countScope === 'ExactMatches' ? Number(structured.total) : null,
    partial: ranked && structured.pending !== '0' ? `${structured.pending} records are not indexed for the search by meaning yet and may be missing` : null,
  };
}

export const HAYSTACK: RecallSource = {
  id: 'haystack',
  title: 'Haystack',
  holds: 'short records of decisions, facts, pitfalls and handoffs that agents and people wrote down',
  place: 'remote',
  tools: [HAYSTACK_RETRIEVE, HAYSTACK_GET],
  offered: mcpOffered('haystack'),
  abilities: { modes: { lexical: 'lexical', semantic: 'semantic', hybrid: 'hybrid', literal: null }, project: true, dates: false, longestQuery: HAYSTACK_LONGEST_QUERY },
  ownMode: OWN_DEFAULT,
  reads: READ,
  plan(query) {
    const { repository } = query.project;
    if (query.scope === 'project' && repository.kind === 'unknown') return { kind: 'not-applicable', reason: `the project of this session could not be named (${repository.reason}); scope all asks every project` };
    return {
      kind: 'call',
      call: { tool: HAYSTACK_RETRIEVE, args: {
        query: query.query,
        ...(query.mode === OWN_DEFAULT ? {} : { mode: query.mode }),
        ...(query.scope === 'project' && repository.kind === 'named' ? { project: repository.name } : {}),
        limit: query.limit,
      } },
      searched: `titles, descriptions and tags of the records of ${query.scope === 'project' && repository.kind === 'named' ? `project ${repository.name}` : 'every project'}, archived ones left out`,
    };
  },
  read(outcome, query) {
    if (outcome.isError) return { kind: 'failed', reason: errorReason(outcome.text) };
    const whole = mcpAnswer(outcome);
    return whole === null ? { kind: 'unreadable' } : read(whole.structured, query);
  },
};
