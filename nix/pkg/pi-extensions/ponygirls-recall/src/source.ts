// The contract of a recall source: one module a source, named in the one list of `sources.ts`.
import { Type } from 'typebox';

/** The modes a caller of `recall` can choose. A source names its own mode for each one it can search in. */
export const RECALL_MODES = ['lexical', 'semantic', 'hybrid', 'literal'] as const;
export type RecallMode = typeof RECALL_MODES[number];
export const RECALL_SCOPES = ['project', 'all'] as const;
export type RecallScope = typeof RECALL_SCOPES[number];

/** The arguments of a tool call, as JSON. */
export type JsonValue = string | number | boolean | null | readonly JsonValue[] | { readonly [member: string]: JsonValue };
export type ToolArguments = { readonly [argument: string]: JsonValue };
export interface ToolCall { readonly tool: string; readonly args: ToolArguments }

/**
 * What a read call of a source is: its tool, and the arguments that every read of it has, which is the action where
 * the tool has several. A hit's read call is made of it (`readCall`), and a call that is given to `recall` to be read
 * is held against it (`isReadOf`): the two cannot differ.
 */
export interface SourceRead { readonly tool: string; readonly always: ToolArguments }
/** A read call of a source with these further arguments. */
export function readCall(read: SourceRead, args: ToolArguments): ToolCall {
  return { tool: read.tool, args: { ...read.always, ...args } };
}
/** Whether a call is a read of this kind: that tool, with each of the arguments every read has as it is there. */
export function isReadOf(read: SourceRead, call: ToolCall): boolean {
  return call.tool === read.tool && Object.entries(read.always).every(([name, value]) => Object.hasOwn(call.args, name) && call.args[name] === value);
}

/** What a source can apply of a query. The core asks nothing of a source that cannot apply what was chosen. */
export interface SourceAbilities {
  /** For each mode of `recall`, the name of that mode in the source's own tool, or null where it has none. */
  readonly modes: Readonly<Record<RecallMode, string | null>>;
  /** Whether it narrows a search to the session's project, and so can also search every project. */
  readonly project: boolean;
  /** Whether it applies `after` and `before`. */
  readonly dates: boolean;
  /** The longest query its tool takes, in UTF-16 units; null where the tool sets no bound. */
  readonly longestQuery: number | null;
}

/**
 * The repository of the session, as the extensions name a project: its name, and the root of its main checkout (the
 * directory itself outside a repository). Unknown where it could not be resolved.
 */
export type SessionRepository = { readonly kind: 'named'; readonly name: string; readonly root: string } | { readonly kind: 'unknown'; readonly reason: string };
/** The project of the session that calls: what a source that knows a project narrows a search to under the scope `project`. */
export interface SessionProject {
  /** The session's working directory. */
  readonly directory: string;
  readonly repository: SessionRepository;
}

/** One query as the core puts it to one source: every member is one that the source said it can apply. */
export interface SourceQuery {
  readonly query: string;
  /** The source's own name of the mode: the chosen one, or `ownMode` where none was chosen. */
  readonly mode: string;
  readonly scope: RecallScope;
  readonly project: SessionProject;
  readonly after: string | null;
  readonly before: string | null;
  readonly limit: number;
}

/** A tool as the session has it registered when a call begins. */
export interface RegisteredTool {
  readonly name: string;
  /** The schema of its parameters as its extension registered it last: an extension may register a tool again while the session runs. */
  readonly parameters: unknown;
}

export type SourcePlan =
  /** `searched` says what the call searches, for the heading: "this project's journal". */
  | { readonly kind: 'call'; readonly call: ToolCall; readonly searched: string }
  | { readonly kind: 'not-applicable'; readonly reason: string };

/** What a tool call came to, as the calling tool gets it. */
export interface ToolOutcome {
  /** The text of its content, as a model would read it: pi cuts the text of an MCP tool above 20 KB. */
  readonly text: string;
  readonly isError: boolean;
  /** Its structured content, or null where it gave none. Of an MCP tool this is the server's whole answer, never cut. */
  readonly structured: unknown;
  /**
   * The result's own `details`, as its tool gave them; undefined where it gave none. The source of the session index
   * reads them: its tool gives its answer there as data.
   */
  readonly details: unknown;
}

export interface RecallHit {
  /** What the hit is, in one line: a title, a key, a session and a time. */
  readonly what: string;
  /** The passage the source showed, as it gave it; null where it gave none. */
  readonly excerpt: string | null;
  /** The call that reads the record from the hit on; null where no call can be named that reads this record and no other, which `what` then says. */
  readonly read: ToolCall | null;
}

export type SourceReading =
  /**
   * `total`: how many the source says match; null where it says only that there are more than it returned.
   * `partial`: the source's own statement that it did not search everything, or null.
   * `mode`: the mode the source says it answered in, where that is more than the mode it was asked for (its own default).
   * `ranking`: where the hits are the first of a ranking and not of a count of matches, what they are the first
   *   of, in the source's figures: "7 sessions, those of the best 41 passages". The heading then says that, and no count.
   */
  | { readonly kind: 'hits'; readonly hits: readonly RecallHit[]; readonly total: number | null; readonly partial: string | null; readonly mode?: string; readonly ranking?: string }
  | { readonly kind: 'failed'; readonly reason: string }
  /** The tool ended the search at a bound of its own and gave nothing of a result. */
  | { readonly kind: 'timed-out'; readonly reason: string }
  /** The outcome is no answer the adapter knows: the core reports it with the beginning of the text, and guesses nothing. */
  | { readonly kind: 'unreadable' };

/**
 * A recall source. The core decides from `tools` whether it is installed and available, from `abilities` whether a
 * query can be put to it, and calls `tools` only through the session's own tool pipeline.
 */
export interface RecallSource {
  readonly id: string;
  readonly title: string;
  /** What it holds, for the tool's description. */
  readonly holds: string;
  /** Local sources and remote ones have different bounds of time. */
  readonly place: 'local' | 'remote';
  /** The tools its calls name. All of them must be registered and callable for the source to be asked. */
  readonly tools: readonly string[];
  /** When its extension offers those tools and when it withdraws them, as that extension documents it. */
  readonly offered: string;
  readonly abilities: SourceAbilities;
  /** The source's own name of the mode it searches in when the caller chose none. */
  readonly ownMode: string;
  /** What a read call of it is; null where its hits have none. */
  readonly reads: SourceRead | null;
  /**
   * How a query becomes a call of its tool, or the reason this query cannot be put to it. `registered` are the
   * source's own `tools` as the session has them now, in their order: for a tool whose parameters change while the
   * session runs.
   */
  plan(query: SourceQuery, registered: readonly RegisteredTool[]): SourcePlan;
  /** How the outcome of that call becomes hits, or a failure. */
  read(outcome: ToolOutcome, query: SourceQuery): SourceReading;
}

/** A whole number that a tool takes as an offset or a count from `least` on. */
export function wholeFrom(least: number) {
  return Type.Integer({ minimum: least, maximum: Number.MAX_SAFE_INTEGER });
}

/** The text of an error outcome as a reason: one line. */
export function errorReason(text: string): string {
  return text.replace(/\s+/g, ' ').trim();
}
