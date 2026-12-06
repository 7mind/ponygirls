// Manure's artifacts (files and directories), through the MCP tool `search` of the server `manure`: their metadata,
// never their contents.
import { Type, type Static } from 'typebox';
import { Check } from 'typebox/value';
import { failureReason, mcpAnswer, mcpOffered, mcpTool } from './mcp.ts';
import { readCall, wholeFrom, type RecallSource, type SourceQuery, type SourceRead, type SourceReading } from './source.ts';

export const MANURE_SEARCH = mcpTool('manure', 'search');
export const MANURE_GET = mcpTool('manure', 'get_artifact');
/** A read of an artifact's record: the tool `get_artifact`, which does nothing else. */
const READ: SourceRead = { tool: MANURE_GET, always: {} };
/**
 * The longest search text a search of any mode takes, in UTF-16 units: the bound of the index behind the server. The
 * tool's own bound on the text of an expression, 4,096 units, is wider, and a text between the two is refused.
 */
export const MANURE_LONGEST_TEXT = 2_048;
/** The mode asked for where the caller chose none: no `mode:` term, so that the tool takes its own default. */
const OWN_DEFAULT = 'default';
const MODES = ['lexical', 'semantic', 'hybrid'] as const;

const artifact = Type.Object({
  artifact_id: Type.String({ pattern: '^[0-9a-f]{32}$' }), name: Type.String(), kind: Type.String(), tags: Type.Array(Type.String()), created_at: Type.String(),
  project_path: Type.Union([Type.String(), Type.Null()]),
});
const hit = Type.Object({ artifact, evidence: Type.Array(Type.Object({ field: Type.String(), text: Type.String() })) });
/** A page of ranked retrieval, as far as a hit and its heading are made of it. A page of the catalogue has no `hits` and is not read. */
const answer = Type.Object({
  hits: Type.Array(hit),
  total: wholeFrom(0),
  count_scope: Type.Union([Type.Literal('exactmatches'), Type.Literal('candidatewindow')]),
  mode: Type.Union(MODES.map(mode => Type.Literal(mode))),
  pending_note: Type.Union([Type.String(), Type.Null()]),
});

/**
 * The expression of one search. The caller's text is one `text:` term with a JSON string, which the expression's
 * parser takes whole: no part of it can become a field, a mode or an operator of the expression. The mode and the
 * project are terms of their own, made here from recall's own parameters only.
 */
export function manureExpression(query: SourceQuery): string {
  const { repository } = query.project;
  return [
    ...(query.mode === OWN_DEFAULT ? [] : [`mode:${query.mode}`]),
    ...(query.scope === 'project' && repository.kind === 'named' ? [`project:${JSON.stringify(repository.root)}`] : []),
    `text:${JSON.stringify(query.query)}`,
  ].join(' ');
}

function read(structured: unknown, query: SourceQuery): SourceReading {
  if (!Check(answer, structured)) return { kind: 'unreadable' };
  if (query.mode !== OWN_DEFAULT && structured.mode !== query.mode) return { kind: 'unreadable' };
  // Under the scope project an artifact of another project path is not what was asked for.
  const { repository } = query.project;
  if (query.scope === 'project' && structured.hits.some(found => repository.kind !== 'named' || found.artifact.project_path !== repository.root)) return { kind: 'unreadable' };
  const hits = structured.hits.map((found: Static<typeof hit>) => ({
    what: `artifact ${found.artifact.artifact_id} "${found.artifact.name}" (${found.artifact.kind}; tags ${found.artifact.tags.length === 0 ? 'none' : found.artifact.tags.join(', ')}; created ${found.artifact.created_at})`,
    excerpt: found.evidence.length === 0 ? null : `matched its ${found.evidence[0].field}: ${found.evidence[0].text}`,
    read: readCall(READ, { artifact_id: found.artifact.artifact_id }),
  }));
  // Of a ranking the server counts the candidates it ranked, not what matches.
  return { kind: 'hits', hits, mode: structured.mode, total: structured.count_scope === 'exactmatches' ? structured.total : null, partial: structured.pending_note };
}

export const MANURE: RecallSource = {
  id: 'manure',
  title: 'Manure',
  holds: 'files and directories kept as artifacts, found by their names, tags and paths, never by their contents',
  place: 'remote',
  tools: [MANURE_SEARCH, MANURE_GET],
  offered: mcpOffered('manure'),
  abilities: { modes: { lexical: 'lexical', semantic: 'semantic', hybrid: 'hybrid', literal: null }, project: true, dates: false, longestQuery: MANURE_LONGEST_TEXT },
  ownMode: OWN_DEFAULT,
  reads: READ,
  plan(query) {
    const { repository } = query.project;
    if (query.scope === 'project' && repository.kind === 'unknown') return { kind: 'not-applicable', reason: `the project of this session could not be resolved (${repository.reason}); scope all asks every project` };
    return {
      kind: 'call',
      call: { tool: MANURE_SEARCH, args: { query: manureExpression(query), limit: query.limit } },
      searched: `the metadata of the artifacts ${query.scope === 'project' && repository.kind === 'named' ? `uploaded with the project path ${repository.root}` : 'of every project'}`,
    };
  },
  read(outcome, query) {
    if (outcome.isError) return { kind: 'failed', reason: failureReason(outcome.text) };
    const whole = mcpAnswer(outcome);
    return whole === null ? { kind: 'unreadable' } : read(whole.structured, query);
  },
};
