import { defineTool, type ExtensionAPI } from "@earendil-works/pi-coding-agent";
import { Type, type Static, type TUnsafe } from "typebox";
import { config, refreshConfig } from "../config.js";
import { PaperResearchService, type PaperResearchParams } from "./service.js";
import { PAPER_PROVIDERS } from "./types.js";

const provider = Type.Union([Type.Literal("firecrawl"), Type.Literal("exa"), Type.Literal("searxng"), Type.Literal("arxiv")]);
const identifier = Type.Object({ namespace: Type.Union([Type.Literal("doi"), Type.Literal("arxiv"), Type.Literal("pmid"), Type.Literal("pmcid"), Type.Literal("firecrawl")]), value: Type.String() });
const paperFields = {
  title: Type.String(), url: Type.String(), ids: Type.Array(identifier), authors: Type.Array(Type.String()),
  abstract: Type.Optional(Type.String()), snippet: Type.Optional(Type.String()), date: Type.Optional(Type.String()),
  dateKind: Type.Optional(Type.Union([Type.Literal("published"), Type.Literal("created")])), categories: Type.Array(Type.String()), notices: Type.Optional(Type.Array(Type.String())),
};
const rankedPaper = Type.Object({ ...paperFields, sources: Type.Array(provider),
  contributions: Type.Array(Type.Object({ provider, rank: Type.Number(), weight: Type.Number(), term: Type.Number() })),
  score: Type.Number(), rrfScore: Type.Number(), textBoost: Type.Number(), exactId: Type.Boolean(), exactTitle: Type.Boolean() });
const SEARCH_MODES = ["first", "targeted", "all"] as const;
const RELATED_MODES = ["similar", "citers", "references"] as const;
const READ_SOURCES = ["firecrawl", "arxiv"] as const;
/** A string with a fixed set of values as one `enum` node, typed as their union. */
function oneOf<T extends readonly string[]>(values: T, description: string): TUnsafe<T[number]> {
  return Type.Unsafe<T[number]>({ type: "string", enum: [...values], description });
}
// One flat object. A root union reaches Anthropic models as an empty parameter list (pi-ai's anthropic-messages
// convertTools keeps only top-level properties), so the model would have to guess every argument from the
// description. Which fields an action takes is checked in requestOf; the service checks their content.
const parameters = Type.Object({
  action: Type.Unsafe<PaperResearchParams["action"]>({ type: "string", enum: ["search", "read", "related"] }),
  query: Type.Optional(Type.String({ description: "search (required): what to look for. read: a question; the passages relevant to it are returned (not from arXiv)" })),
  id: Type.Optional(Type.String({ description: "read, related (required): arxiv:1706.03762, doi:10.…, pmid:…, pmcid:…, or a Firecrawl canonical paper ID" })),
  intent: Type.Optional(Type.String({ description: "related (required): what the related papers should be about; they are ranked by it" })),
  numResults: Type.Optional(Type.Integer({ minimum: 1, maximum: 20, description: "Maximum results (default 10), or passages of a read (default 4)" })),
  source: Type.Optional(oneOf(PAPER_PROVIDERS, "search: this source alone, bypassing the others. read: firecrawl (default) or arxiv (metadata only)")),
  mode: Type.Optional(oneOf([...SEARCH_MODES, ...RELATED_MODES] as const, "search: first, targeted or all configured sources (default: as configured). related: similar (default), citers or references")),
  rerank: Type.Optional(oneOf(["rrf", "lexical"] as const, "search: rank fusion only, or lexical boosts after fusion (default: as configured)")),
});

function member<T extends readonly string[]>(values: T, value: string | undefined, what: string): T[number] | undefined {
  if (value !== undefined && !values.includes(value)) throw new Error(`${what} must be one of ${values.join(", ")}`);
  return value;
}
function required(value: string | undefined, what: string): string {
  if (value === undefined) throw new Error(`${what} is required`);
  return value;
}
/** The request an action's own fields make; a field of another action is ignored, since some models fill every optional field of a flat schema. */
export function paperRequest(params: Static<typeof parameters>): PaperResearchParams {
  const numResults = params.numResults;
  switch (params.action) {
    case "search": return { action: "search", query: required(params.query, "search query"), numResults, source: params.source,
      mode: member(SEARCH_MODES, params.mode, "search mode"), rerank: params.rerank };
    case "read": return { action: "read", id: required(params.id, "read id"), query: params.query, numResults, source: member(READ_SOURCES, params.source, "read source") };
    case "related": return { action: "related", id: required(params.id, "related id"), intent: required(params.intent, "related intent"), numResults,
      mode: member(RELATED_MODES, params.mode, "related mode") };
  }
}

export function registerPaperResearch(pi: ExtensionAPI, getService: () => PaperResearchService): void {
  pi.registerTool(defineTool({
    name: "paper_research",
    label: "Paper Research",
    description: "Research scholarly papers, separately from ordinary web search. search fuses the configured sources (Firecrawl Research, Exa publication, SearXNG science, opt-in arXiv), deduplicated by scholarly identifier; exact identifiers and complete title matches get priority. " +
      "read retrieves a paper's metadata or, with query, question-relevant passages (Firecrawl); arXiv supports metadata only. related expands similar papers, citers or references (Firecrawl). " +
      "Retains source IDs, abstracts versus snippets, dates, ranking evidence and partial failures. Does not establish peer review or factual correctness.",
    promptSnippet: "Search, inspect and follow related scholarly papers across configured research sources",
    promptGuidelines: [
      "Use paper_research for scientific literature; use web_search for ordinary websites.",
      "Read a paper with query to verify relevant passages before citing claims; an abstract or search snippet is not full-text evidence.",
      "Preserve paper identifiers and source citations; multiple retrieval paths are not independent confirmations or proof of peer review.",
    ],
    annotations: { readOnlyHint: true, destructiveHint: false, openWorldHint: true },
    parameters,
    outputSchema: Type.Object({ action: Type.Union([Type.Literal("search"), Type.Literal("read"), Type.Literal("related")]),
      results: Type.Array(rankedPaper), paper: Type.Optional(Type.Object(paperFields)),
      passages: Type.Array(Type.Object({ text: Type.String(), score: Type.Number() })),
      providers: Type.Array(Type.Object({ provider, tier: Type.Union([Type.Literal("main"), Type.Literal("alwaysInclude"), Type.Literal("native")]),
        status: Type.Union([Type.Literal("success"), Type.Literal("empty"), Type.Literal("failed"), Type.Literal("timeout"), Type.Literal("cancelled"), Type.Literal("not-started")]), count: Type.Number(), reason: Type.Optional(Type.String()), error: Type.Optional(Type.String()) })),
      notices: Type.Array(Type.String()), truncated: Type.Boolean(), cancelled: Type.Boolean(), timedOut: Type.Boolean(),
    }),
    async execute(_toolCallId, params, signal, _onUpdate, ctx) {
      refreshConfig(ctx.cwd);
      return getService().execute(paperRequest(params), config, signal);
    },
  }));
}
