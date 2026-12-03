/**
 * The `/compaction` command's arguments: parsing and completion.
 *
 *   /compaction                                  the status pane
 *   /compaction settings                         the scoped settings pane
 *   /compaction [project|default] at <75%|750k|inherit>
 *   /compaction [project|default] limit <30k|0|inherit>
 *   /compaction [project|default] thinking <level|session|inherit>
 *   /compaction [project|default] keep <20k|inherit>
 */
import type { ScopedSettingsScope } from "@ponygirls/pi-settings";
import { completeArgument, type ArgumentChoice, type CompletionItem } from "@ponygirls/pi-ui";
import type { CompactionChange } from "./stores.ts";
import { THINKING_LEVELS, parseCompactAt, parseKeepRecentTokens, parseSummaryThinking, parseSummaryTokens } from "./values.ts";

export const USAGE = "Usage: /compaction [settings | [project|default] at <75%|750k|inherit> | limit <30k|0|inherit> | thinking <level|session|inherit> | keep <20k|inherit>]";

export type CompactionCommand =
  | { readonly kind: "status" }
  | { readonly kind: "settings" }
  | { readonly kind: "change"; readonly scope: ScopedSettingsScope; readonly change: CompactionChange };

const SCOPES: Readonly<Record<string, ScopedSettingsScope>> = { project: "project", default: "global" };
const INHERIT = "inherit";

/** Throws with what is wrong; the caller shows it with `USAGE`. */
export function parseCompactionCommand(args: string): CompactionCommand {
  const words = args.trim().split(/\s+/).filter((word) => word !== "");
  if (words.length === 0) return { kind: "status" };
  if (words.length === 1 && words[0].toLowerCase() === "settings") return { kind: "settings" };
  const scoped = Object.hasOwn(SCOPES, words[0].toLowerCase());
  const scope: ScopedSettingsScope = scoped ? SCOPES[words[0].toLowerCase()] : "session";
  const rest = scoped ? words.slice(1) : words;
  if (rest.length !== 2) throw new Error("Expected a setting and one value");
  const setting = rest[0].toLowerCase(), value = rest[1];
  const inherit = value.toLowerCase() === INHERIT;
  if (setting === "at") return { kind: "change", scope, change: inherit ? { key: "compactAt", op: "inherit" } : { key: "compactAt", op: "set", value: parseCompactAt(value) } };
  if (setting === "limit") return { kind: "change", scope, change: inherit ? { key: "summaryTokens", op: "inherit" } : { key: "summaryTokens", op: "set", value: parseSummaryTokens(value) } };
  if (setting === "thinking") return { kind: "change", scope, change: inherit ? { key: "thinkingLevel", op: "inherit" } : { key: "thinkingLevel", op: "set", value: parseSummaryThinking(value) } };
  if (setting === "keep") return { kind: "change", scope, change: inherit ? { key: "keepRecentTokens", op: "inherit" } : { key: "keepRecentTokens", op: "set", value: parseKeepRecentTokens(value) } };
  throw new Error(`Unknown setting "${rest[0]}"`);
}

const choice = (token: string, description: string, continues: boolean): ArgumentChoice => ({ token, label: token, description, continues });
const SETTINGS = [
  choice("at", "Context size that starts compaction: 75%, 750k or inherit", true),
  choice("limit", "Summary size limit in tokens: 30k, 0 for none, or inherit", true),
  choice("thinking", "Thinking level of summary requests, session or inherit", true),
  choice("keep", "Recent tokens kept unsummarised: 20k or inherit", true),
];
const inherit = (what: string): ArgumentChoice => choice(INHERIT, `Remove this scope's ${what}`, false);

/** Shares and token amounts are typed, not chosen; `inherit` and the fixed words are completed. */
export function completeCompactionArguments(prefix: string): CompletionItem[] | null {
  return completeArgument(prefix, (previous) => {
    const words = previous.map((word) => word.toLowerCase());
    if (words.length === 0) return [choice("settings", "Open the scoped settings", false), ...SETTINGS,
      choice("project", "Change the project's value", true), choice("default", "Change the global value", true)];
    const rest = Object.hasOwn(SCOPES, words[0]) ? words.slice(1) : words;
    if (rest.length === 0) return SETTINGS;
    if (rest.length !== 1) return null;
    if (rest[0] === "at") return [inherit("threshold")];
    if (rest[0] === "keep") return [inherit("value")];
    if (rest[0] === "limit") return [choice("0", "No limit", false), inherit("limit")];
    if (rest[0] === "thinking") return [choice("session", "The session's level", false), ...THINKING_LEVELS.map((level) => choice(level, "Thinking level", false)), inherit("level")];
    return null;
  });
}
