// The one rule for tool results that the index leaves where they are. It is used where a line of a session file
// becomes parts (`parts.ts`), which is both where the worker indexes and where a text is read back. This file is
// among the sources whose bytes make the identity of an index's texts: an index built without the rule, or
// under another form of it, is built again.

/** Compatibility, added on 2026-12-06 (unit X3b), the same rule and reason as `GUARDED_BEFORE_THE_MARKER` of
 *  `../../ponygirls-context-archive/src/archive.ts`: the search results that the tool `blabber` wrote before it
 *  set `guarded` in its details. It is the only place where the index names another extension's tool, and it may
 *  go when no session file written before that date is indexed any more. */
const GUARDED_BEFORE_THE_MARKER = { tool: 'blabber', action: 'search' } as const;

/** Whether a tool result holds text that a tool's extension may withhold from a provider: its own (`details.guarded`
 *  is `true`) or other tools' (`details.forwarded` is a non-empty array). The index is a place where that
 *  extension cannot withhold it, so such a result is left where it is. Details of any other shape say nothing. */
export function guardedResult(toolName: unknown, details: unknown): boolean {
  if (typeof details !== 'object' || details === null || Array.isArray(details)) return false;
  const said = details as Readonly<Record<string, unknown>>;
  if (said.guarded === true || (Array.isArray(said.forwarded) && said.forwarded.length > 0)) return true;
  return toolName === GUARDED_BEFORE_THE_MARKER.tool && said.action === GUARDED_BEFORE_THE_MARKER.action;
}
