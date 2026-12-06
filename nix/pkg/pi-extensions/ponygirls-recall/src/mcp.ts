// What the adapters of MCP tools share: the server's whole answer as pi hands it to a calling tool.
import { Type } from 'typebox';
import { Check } from 'typebox/value';
import type { ToolOutcome } from './source.ts';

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

/** The tool of an MCP server as pi names it. */
export function mcpTool(server: string, tool: string): string {
  return `mcp__${server}__${tool}`;
}

/** When pi offers the tools of an MCP server, for the status of a source whose tool is withdrawn. */
export function mcpOffered(server: string): string {
  return `pi offers it while the MCP server ${server} is enabled and lists the tool`;
}
