/**
 * The query language of the search field (search unification, unit B1; Manure's flat dialect cut down:
 * `manure/docs/query.md`, "Quoting and text"). A query is tokens separated by white space. A token is a JSON string in
 * double quotes, or a run without white space and without a double quote; a term may quote its whole value
 * (`sender:"alice"`).
 *
 * - A bare token that holds a colon is a term `name:value`. A name is read in any case and given at most once:
 *   `room:<room id>` (R28), `sender:<account id>` (R46), `kind:room|direct`, `archived:true|false`,
 *   `mode:lexical|semantic|hybrid`; closed values are lower case, exact.
 * - Every other token is search text: those tokens joined by one space, in their order, a quoted one in its raw
 *   spelling with its quotes (the server's word search reads quotes as a phrase). Read plainly, for what the page
 *   itself looks for in a hit, a quoted token is the string it stands for.
 * - Nothing is taken as text silently and no term is ignored: an unknown name, a second term of a name, an empty or
 *   invalid value and a malformed JSON string are refusals, the first in the string, with its UTF-16 range. A name is
 *   judged before the form of its value: an unknown one is refused as such, whatever follows its colon.
 *
 * The shortcut row edits a draft through this module (`withRoom`, `withoutRoom`, `withArchived`, `withField`) and shows
 * what the draft holds (`draftScope`). It reads the same tokens, never the text by a pattern, and rewrites only closed
 * tokens: a token with an open quote reaches to the end of the draft and stays as typed, for Search to refuse.
 */
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { ROOM_ID } from "./participation.ts";

/** An account id (R46): the syntax of the server's declared ids (`Syntax.UserId`), which the contract suite checks too. */
export const ACCOUNT_ID = /^[a-z0-9][a-z0-9._-]{0,31}$/;

/** The names of the terms, in the order of their inserters. */
export const TERM_NAMES = ["room", "sender", "kind", "archived", "mode"] as const;
export type TermName = (typeof TERM_NAMES)[number];

/** What the terms of a query say; `null`: the term is not given. */
export interface QueryTerms {
  readonly room: string | null;
  readonly sender: string | null;
  /** `kind:direct` true, `kind:room` false. */
  readonly direct: boolean | null;
  readonly archived: boolean | null;
  readonly mode: SearchMode | null;
}
export interface Query {
  /** The search text as it is sent; empty when the string holds no text token. */
  readonly text: string;
  /** The search text read plainly: each text token as the string it stands for (a quoted one decoded), joined by one
   * space. Never sent: the page looks for its words in a hit's chunk. */
  readonly plain: string;
  readonly terms: QueryTerms;
}

/** Why a string is no query, with the UTF-16 range of what is wrong in it. */
export type QueryRefusal = (
  | { readonly kind: "unknown-name" }
  | { readonly kind: "repeated-name"; readonly name: TermName }
  | { readonly kind: "invalid-value"; readonly name: TermName }
  | { readonly kind: "unclosed-string" }
  | { readonly kind: "invalid-string" }
  | { readonly kind: "unpaired-surrogate" }
  | { readonly kind: "stray-quote" }
) & { readonly start: number; readonly end: number };
export type Parsed = { readonly query: Query; readonly refusal: null } | { readonly query: null; readonly refusal: QueryRefusal };

/** White space as JavaScript's `trim` removes it (R37's blank query). */
const WHITE_SPACE = /\s/u;
const QUOTE = '"';
const COLON = ":";
const ESCAPE = "\\";
/** A surrogate that is not half of a pair. */
const UNPAIRED = /[\ud800-\udbff](?![\udc00-\udfff])|(?<![\ud800-\udbff])[\udc00-\udfff]/;

/** One token: its UTF-16 range in the string, and where a JSON string that does not close in it opened (`null`: closed). */
interface Token { readonly start: number; readonly end: number; readonly raw: string; readonly open: number | null }

/** The tokens of `source`: runs between white space, which a JSON string holds without ending the run. */
function scan(source: string): Token[] {
  const tokens: Token[] = [];
  let at = 0;
  while (at < source.length) {
    if (WHITE_SPACE.test(source[at]!)) { at++; continue; }
    const start = at;
    let open: number | null = null, escaped = false;
    for (; at < source.length; at++) {
      const unit = source[at]!;
      if (open === null && WHITE_SPACE.test(unit)) break;
      if (escaped) escaped = false;
      else if (open !== null && unit === ESCAPE) escaped = true;
      else if (unit === QUOTE) open = open === null ? at : null;
    }
    tokens.push({ start, end: at, raw: source.slice(start, at), open });
  }
  return tokens;
}

/** A token read as a term: the name before its first colon (lower case) and where its value starts in the string;
 * `null` for a token without a colon, or with a double quote before it. */
function termOf(token: Token): { readonly name: string; readonly value: number } | null {
  const colon = token.raw.indexOf(COLON), quote = token.raw.indexOf(QUOTE);
  if (colon === -1 || (quote !== -1 && quote < colon)) return null;
  return { name: token.raw.slice(0, colon).toLowerCase(), value: token.start + colon + 1 };
}

type Literal = { readonly value: string; readonly refusal: null } | { readonly value: null; readonly refusal: "stray-quote" | "invalid-string" | "unpaired-surrogate" };

/** A closed run as the text it stands for: itself, or, when it holds a double quote, the one JSON string it must be. */
function literal(run: string): Literal {
  if (!run.includes(QUOTE)) return { value: run, refusal: null };
  let closing = 1;
  while (closing < run.length && run[closing] !== QUOTE) closing += run[closing] === ESCAPE ? 2 : 1;
  if (!run.startsWith(QUOTE) || closing !== run.length - 1) return { value: null, refusal: "stray-quote" };
  let value: unknown;
  try { value = JSON.parse(run); } catch { return { value: null, refusal: "invalid-string" }; }
  if (typeof value !== "string") throw new Error("search invariant: a run in double quotes that is JSON and no string");
  return UNPAIRED.test(value) ? { value: null, refusal: "unpaired-surrogate" } : { value, refusal: null };
}

const MODES: ReadonlyMap<string, SearchMode> = new Map([["lexical", SearchMode.Lexical], ["semantic", SearchMode.Semantic], ["hybrid", SearchMode.Hybrid]]);
/** `kind:`'s values, as the request's `direct`. */
const KINDS: ReadonlyMap<string, boolean> = new Map([["room", false], ["direct", true]]);
const FLAGS: ReadonlyMap<string, boolean> = new Map([["true", true], ["false", false]]);
const NO_TERMS: QueryTerms = { room: null, sender: null, direct: null, archived: null, mode: null };

/** What a term's value says; `null`: no value of that term. */
const READ: { readonly [Name in TermName]: (value: string) => Partial<QueryTerms> | null } = {
  room: (value) => ROOM_ID.test(value) ? { room: value } : null,
  sender: (value) => ACCOUNT_ID.test(value) ? { sender: value } : null,
  kind: (value) => { const direct = KINDS.get(value); return direct === undefined ? null : { direct }; },
  archived: (value) => { const archived = FLAGS.get(value); return archived === undefined ? null : { archived }; },
  mode: (value) => { const mode = MODES.get(value); return mode === undefined ? null : { mode }; },
};
function isTermName(name: string): name is TermName { return (TERM_NAMES as readonly string[]).includes(name); }

/** Reads a query string: its search text and its terms, or the first thing in it that is wrong. */
export function parseQuery(source: string): Parsed {
  const refuse = (refusal: QueryRefusal): Parsed => ({ query: null, refusal });
  const text: string[] = [], plain: string[] = [];
  const given = new Set<TermName>();
  let terms = NO_TERMS;
  for (const token of scan(source)) {
    const { start, end } = token;
    const term = termOf(token);
    if (term === null) {
      if (token.open !== null) return refuse({ kind: "unclosed-string", start: token.open, end });
      const quoted = literal(token.raw);
      if (quoted.refusal !== null) return refuse({ kind: quoted.refusal, start, end });
      text.push(token.raw);
      plain.push(quoted.value);
      continue;
    }
    const name = term.name;
    // Before the form of its value: text with a colon is to be told that it goes into quotes, whatever follows the colon.
    if (!isTermName(name)) return refuse({ kind: "unknown-name", start, end: name === "" ? end : term.value - COLON.length });
    if (token.open !== null) return refuse({ kind: "unclosed-string", start: token.open, end });
    const written = source.slice(term.value, end);
    const read = literal(written);
    // A double quote that is no part of the value's one JSON string concerns the whole token.
    if (read.refusal !== null) return refuse({ kind: read.refusal, start: read.refusal === "stray-quote" ? start : term.value, end });
    if (given.has(name)) return refuse({ kind: "repeated-name", name, start, end });
    given.add(name);
    const said = READ[name](read.value);
    if (said === null) return refuse({ kind: "invalid-value", name, start: written === "" ? start : term.value, end });
    terms = { ...terms, ...said };
  }
  return { query: { text: text.join(" "), plain: plain.join(" "), terms }, refusal: null };
}

/** The rooms a draft would search, as the shortcut row shows it: every room (no `room:` term), one room (one closed
 * `room:` term whose value is a room id), or neither of the two. */
export type DraftScope = { readonly kind: "all" } | { readonly kind: "room"; readonly room: string } | { readonly kind: "other" };

export function draftScope(draft: string): DraftScope {
  const rooms = scan(draft).flatMap((token) => { const term = termOf(token); return term !== null && term.name === "room" ? [{ token, term }] : []; });
  const [only] = rooms;
  if (only === undefined) return { kind: "all" };
  if (rooms.length > 1 || only.token.open !== null) return { kind: "other" };
  const { value } = literal(draft.slice(only.term.value, only.token.end));
  return value !== null && ROOM_ID.test(value) ? { kind: "room", room: value } : { kind: "other" };
}

/** The closed tokens of `draft` that are terms of `name`: those an edit may rewrite. */
function closedTerms(draft: string, name: TermName): Token[] {
  return scan(draft).filter((token) => token.open === null && termOf(token)?.name === name);
}

/** `draft` without `token` and the white space that set it apart: what follows it, or, after the last token, what
 * precedes it. */
function without(draft: string, token: Token): string {
  const before = draft.slice(0, token.start), after = draft.slice(token.end).trimStart();
  return after === "" ? before.trimEnd() : before + after;
}

/** `draft` with exactly one closed term of `name`, `term`: in place of the first one, else put first. */
function withTerm(draft: string, name: TermName, term: string): string {
  const [first, ...others] = closedTerms(draft, name);
  if (first === undefined) return `${term} ${draft}`;
  // From the last on: a removal moves nothing that stands before it.
  const edited = others.reverse().reduce(without, draft);
  return edited.slice(0, first.start) + term + edited.slice(first.end);
}

/** "This room": the draft's one `room:` term names `room`. */
export function withRoom(draft: string, room: string): string {
  if (!ROOM_ID.test(room)) throw new Error("search invariant: the room of a scope button is no room id");
  return withTerm(draft, "room", `room:${room}`);
}

/** "All my rooms": the draft holds no closed `room:` term. */
export function withoutRoom(draft: string): string { return closedTerms(draft, "room").reverse().reduce(without, draft); }

/** "Include archived rooms": the draft's one `archived:` term says true. */
export function withArchived(draft: string): string { return withTerm(draft, "archived", "archived:true"); }

/** A draft after an edit, with the selection the field takes (a caret when `start` equals `end`). */
export interface DraftEdit { readonly text: string; readonly start: number; readonly end: number }

/**
 * An inserter: the field `name:` at `caret` (at the end of a token the caret is inside), set apart by a space where
 * none is, the caret after its colon. A draft that holds a term of that name gets nothing inserted: the value of the
 * first one is selected.
 */
export function withField(draft: string, caret: number, name: TermName): DraftEdit {
  const tokens = scan(draft);
  for (const token of tokens) {
    const term = termOf(token);
    if (term !== null && term.name === name) return { text: draft, start: term.value, end: token.end };
  }
  const inside = tokens.find((token) => token.start < caret && caret < token.end);
  const at = inside === undefined ? caret : inside.end;
  const before = draft.slice(0, at), after = draft.slice(at);
  const field = `${before === "" || WHITE_SPACE.test(before.at(-1)!) ? "" : " "}${name}${COLON}`;
  const end = before.length + field.length;
  return { text: `${before}${field}${after === "" || WHITE_SPACE.test(after[0]!) ? "" : " "}${after}`, start: end, end };
}
