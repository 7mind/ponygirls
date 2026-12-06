// What the adapters of MCP tools share: the server's whole answer as pi hands it to a calling tool.
import { Type } from 'typebox';
import { Check } from 'typebox/value';
import { errorReason, type ToolOutcome } from './source.ts';

/** The result of an MCP `tools/call` as pi keeps it in a tool's structured content: the blocks as the server sent them, never cut. */
const callResult = Type.Object({
  content: Type.Array(Type.Object({ type: Type.String(), text: Type.Optional(Type.String()) })),
  structuredContent: Type.Optional(Type.Unknown()),
});

export interface McpAnswer {
  /** The text of the answer's text blocks, whole. */
  readonly text: string;
  /** The answer's own structured content; undefined where the server sent none. */
  readonly structured: unknown;
}

/** The answer of an MCP tool, or null where the outcome does not carry one in the form pi gives it. */
export function mcpAnswer(outcome: ToolOutcome): McpAnswer | null {
  if (!Check(callResult, outcome.structured)) return null;
  const text = outcome.structured.content.flatMap(block => block.type === 'text' && block.text !== undefined ? [block.text] : []).join('\n');
  return { text, structured: outcome.structured.structuredContent };
}

const failure = Type.Object({ code: Type.String(), message: Type.String() });
/** The reason of an error result: a service's `{code, message}` as "code: message", any other text in one line. */
export function failureReason(text: string): string {
  let parsed: unknown;
  try { parsed = JSON.parse(text); }
  catch { return errorReason(text); }
  return Check(failure, parsed) ? `${parsed.code}: ${parsed.message}` : errorReason(text);
}

/** The tool of an MCP server as pi names it. */
export function mcpTool(server: string, tool: string): string {
  return `mcp__${server}__${tool}`;
}

const MCP_TOOL = /^mcp__(.+?)__/;
/**
 * What it can mean that a tool is not registered, where the tool is an MCP server's: pi registers a server's tools
 * once the server has connected, and shows an extension nothing of a server before that. Empty for any other tool.
 */
export function mcpAbsence(tool: string): string {
  const named = MCP_TOOL.exec(tool);
  return named === null ? '' : `: no MCP server ${named[1]} is configured, or it has not connected in this session (/mcp shows which)`;
}

/** When pi offers the tools of an MCP server, for the status of a source whose tool is withdrawn. */
export function mcpOffered(server: string): string {
  return `pi offers it while the MCP server ${server} is enabled and lists the tool`;
}
