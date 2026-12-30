// Conservative UI edits for the documented Haystack Boolean/JSON-string dialect.
const FIELDS = new Set(["project", "id", "type", "status", "importance", "human-attention", "tag", "created-by", "modified-by", "archived"]);
const MAX_QUERY = 4096;
/** Values written without quotes, as the server spells them in completions. */
const BARE_VALUE = /^[A-Za-z0-9._~-]+$/;
/**
 * The white space of the server's lexer, which separates the tokens of an expression, and no other. ECMAScript's `\s`
 * has more (U+00A0 among them), which the server reads as part of a token: `tag:x<U+00A0>mode:lexical` is one tag value
 * there. Every edit and the completion's token use this one predicate.
 */
const lexerSpace = (char: string) => char === " " || char === "\t" || char === "\n" || char === "\r";
/**
 * Whether the server reads `query` as no query at all (`Parser.blank`: every character is white space by Java's
 * `Character.isWhitespace` or `Character.isSpaceChar`, or U+FEFF). That is ECMAScript's `\s` and U+001C to U+001F, which
 * Java's `isWhitespace` has and `\s` has not. A blank query has no terms and an empty body for every edit; in a query
 * that is not blank these characters separate nothing (`lexerSpace`).
 */
const BLANK = /^[\s\u001c-\u001f]*$/;
const blank = (query: string) => BLANK.test(query);
/** `query` without the separators at its end, and at both ends: any other character there belongs to a term. */
function withoutTrailingSpace(query: string): string {
  if (blank(query)) return "";
  let end = query.length;
  while (end > 0 && lexerSpace(query[end - 1]!)) end--;
  return query.slice(0, end);
}
function withoutOuterSpace(query: string): string {
  const body = withoutTrailingSpace(query);
  let start = 0;
  while (start < body.length && lexerSpace(body[start]!)) start++;
  return body.slice(start);
}

function completeBody(query: string): boolean {
  let quoted = false, escaped = false, depth = 0, brackets = 0;
  // The expression outside its strings, each separator as one space: the patterns below know no other white space.
  let structure = "";
  for (const char of query) {
    if (escaped) { escaped = false; structure += "x"; continue; }
    if (quoted && char === "\\") { escaped = true; structure += "x"; continue; }
    if (char === '"') { quoted = !quoted; structure += "x"; continue; }
    if (quoted) { structure += "x"; continue; }
    structure += lexerSpace(char) ? " " : char;
    if (char === "(") depth++;
    if (char === ")" && --depth < 0) return false;
    if (char === "[") brackets++;
    if (char === "]" && --brackets < 0) return false;
  }
  if (quoted || escaped || depth !== 0 || brackets !== 0 || /\( *\)|\[ *\]|(?:[:<>=!,]) *\]|(?:[:<>=!,]|\b(?:AND|OR|NOT)|(?:^|[ (])-) *\)|\( *(?:AND|OR)\b/i.test(structure)) return false;
  for (const link of structure.matchAll(/\blink: *\[([^\]]*)\]/gi)) {
    if (!/^ *[^, ][^,]*, *[^, ][^,]*$/.test(link[1]!)) return false;
  }
  for (const field of structure.matchAll(/\bfield *\[[^\]]*\]/gi)) {
    if (!/^ *(?:!=|<=|>=|=|<|>)/.test(structure.slice(field.index + field[0].length))) return false;
  }
  const tail = withoutTrailingSpace(query);
  return tail === "" || !/(?:\b(?:AND|OR|NOT)\b|[-:(<>=!,])$/i.test(tail);
}

export function appendFilter(query: string, field: string, value: string): string | null {
  if (!FIELDS.has(field) || !completeBody(query) ||
    (field === "tag" && (value.length === 0 || value.length > 128 || value.includes("\u0000"))) ||
    (field === "archived" && !["true", "false", "all"].includes(value.toLowerCase())) ||
    /[\uD800-\uDBFF](?![\uDC00-\uDFFF])|(?<![\uD800-\uDBFF])[\uDC00-\uDFFF]/u.test(value)) return null;
  const body = withoutOuterSpace(query);
  const next = directiveOf(query) !== null ? afterDirectiveQuery(query, `${field}:${JSON.stringify(value)}`) : `${body ? `(${body}) ` : ""}${field}:${JSON.stringify(value)}`;
  return next.length <= MAX_QUERY ? next : null;
}

/**
 * `terms` conjoined with `body`, the body as it is: after a body that holds a directive, nothing in parentheses
 * (`afterDirectiveQuery`); otherwise with the whole body in parentheses. null when the body is no complete expression
 * or the result passes the query limit.
 */
export function conjoinTerms(body: string, terms: readonly string[]): string | null {
  if (!completeBody(body)) return null;
  const whole = withoutOuterSpace(body);
  const next = directiveOf(body) !== null ? terms.reduce(afterDirectiveQuery, body) : [...(whole === "" ? [] : [`(${whole})`]), ...terms].join(" ");
  return next.length <= MAX_QUERY ? next : null;
}

/** `field:value` as one term; the value is quoted only when it has to be. */
export function filterTerm(field: string, value: string): string {
  return `${field}:${BARE_VALUE.test(value) ? value : JSON.stringify(value)}`;
}

/** A top-level term and its place in the expression (UTF-16 offsets, the end exclusive). */
interface Term { readonly text: string; readonly start: number; readonly end: number }

/** A token as the server's lexer cuts it (UTF-16 offsets, the end exclusive). */
type TokenKind = "lparen" | "rparen" | "lbracket" | "rbracket" | "comma" | "colon" | "minus" | "op" | "quoted" | "word";
interface Token { readonly kind: TokenKind; readonly start: number; readonly end: number }
const PUNCTUATION: ReadonlyMap<string, TokenKind> = new Map([["(", "lparen"], [")", "rparen"], ["[", "lbracket"], ["]", "rbracket"], [",", "comma"], [":", "colon"], ["-", "minus"]]);
const COMPARISON_START = "=<>!";
/** Where the lexer ends a word: at its white space and at ten characters more. */
const WORD_END = ' \t\n\r()"[],=<>!';

/**
 * The tokens of an expression: a port of the server's `Lexer.lex`, line by line
 * (haystack/server/src/main/scala/haystack/query/Parser.scala, lines 20 to 51 at cff132175; the numbers below are its).
 * It differs in one thing: where the lexer refuses the expression (a lone `!`, a string that is not closed or is no JSON
 * string) the port yields the token it was reading, because an edit keeps every character of a draft.
 */
function tokensOf(query: string): Token[] {
  const tokens: Token[] = [];
  let i = 0;
  while (i < query.length) {
    const start = i, c = query[i]!;
    const punctuation = PUNCTUATION.get(c);
    if (lexerSpace(c)) i++;                                                                   // 25
    else if (punctuation !== undefined) { i++; tokens.push({ kind: punctuation, start, end: i }); }   // 20, 26
    else if (COMPARISON_START.includes(c)) {                                                  // 27
      i++;
      if (i < query.length && query[i] === "=" && c !== "=") i++;                             // 29
      tokens.push({ kind: "op", start, end: i });                                             // 31; 30 refuses a lone `!`
    } else if (c === '"') {                                                                   // 32
      i++;
      let escaped = false, closed = false;
      while (i < query.length && !closed) {                                                   // 36
        const d = query[i]!;
        if (!escaped && d === '"') closed = true;                                             // 38
        escaped = !escaped && d === "\\";                                                     // 39
        i++;
      }
      tokens.push({ kind: "quoted", start, end: i });                                         // 44; 42 and 45 refuse the string
    } else {
      while (i < query.length && !WORD_END.includes(query[i]!)) i++;                          // 21, 49
      tokens.push({ kind: "word", start, end: i });                                           // 50
    }
  }
  return tokens;
}

/** A word token that is AND, OR or NOT, without case, is that operator to the server's parser wherever it stands (`keyword`, line 109). */
const OPERATOR = /^(?:AND|OR|NOT)$/i;
/** A word token `mode:…`, whatever its value (the parser's `modeToken`, line 122). */
const MODE_TOKEN = /^mode:/i;
/**
 * Whether `next` is the value of `name`: the parser gives a name without a value (a word token whose first colon is its
 * last character) the word or string after it, whatever white space lies between (`value`, lines 192 to 198), and in the
 * language of `find` never a `mode:` token (line 196).
 */
function takesValue(query: string, name: Token, next: Token): boolean {
  return name.kind === "word" && query.slice(name.start, name.end).indexOf(":") === name.end - name.start - 1 &&
    (next.kind === "quoted" || (next.kind === "word" && !MODE_TOKEN.test(query.slice(next.start, next.end))));
}

/**
 * Top-level terms of an expression, from its tokens. Tokens with none of the lexer's white space between them are one
 * term, as typed (`tag:"a b"`, `field["/n"]>=3`, `-draft`), and brackets belong to their term with all they hold. Where
 * the server's parser reads otherwise, its reading is taken:
 * - an operator and a parenthesised group are terms of their own although nothing separates them from their
 *   neighbours (`a OR(b)`, `"a"OR b`; lines 140 to 141, 164 to 165, 173 to 178);
 * - a minus begins a term, since it negates what follows it (`"a"- b`; line 173), unless it follows a comparison, where
 *   it is the sign of a number (line 221);
 * - a name without a value takes the word or string after it as its value, and that value takes none itself
 *   (`tag: OR`; `takesValue`).
 */
function termsOf(query: string): Term[] {
  const terms: Term[] = [];
  if (blank(query)) return terms;
  const tokens = tokensOf(query);
  const text = (token: Token) => query.slice(token.start, token.end);
  const operator = (token: Token) => token.kind === "word" && OPERATOR.test(text(token));
  /** The token that closes what the token at `open` opens; the last token when none does. */
  const closing = (open: number, opens: TokenKind, closes: TokenKind) => {
    let depth = 0;
    for (let index = open; index < tokens.length; index++) {
      if (tokens[index]!.kind === opens) depth++;
      else if (tokens[index]!.kind === closes && --depth === 0) return index;
    }
    return tokens.length - 1;
  };
  let first = 0;
  while (first < tokens.length) {
    let last = first;
    if (tokens[first]!.kind === "lparen") last = closing(first, "lparen", "rparen");
    else if (!operator(tokens[first]!)) {
      let isValue = false;
      for (;;) {
        if (tokens[last]!.kind === "lbracket") last = closing(last, "lbracket", "rbracket");
        const next = tokens[last + 1];
        if (next === undefined) break;
        const value: boolean = !isValue && takesValue(query, tokens[last]!, next);
        if (!value && (next.start !== tokens[last]!.end || next.kind === "lparen" || operator(next) || (next.kind === "minus" && tokens[last]!.kind !== "op"))) break;
        last++;
        isValue = value;
      }
    }
    const start = tokens[first]!.start, end = tokens[last]!.end;
    terms.push({ text: query.slice(start, end), start, end });
    first = last + 1;
  }
  return terms;
}

function topLevelTerms(query: string): string[] {
  return termsOf(query).map((term) => term.text);
}

/** Negation of the following term: `NOT` or a standalone unary minus. */
const NEGATION = /^(?:NOT|-)$/i;
const COMPARISON = /^(?:!=|<=|>=|=|<|>)$/;

/** The search modes the directive `mode:<value>` names. */
export type DirectiveMode = "lexical" | "semantic" | "hybrid";
/** The directive of an expression: its mode and its term's place (UTF-16 offsets, the end exclusive). */
export interface Directive { readonly mode: DirectiveMode; readonly start: number; readonly end: number }
export const DIRECTIVE_FIELD = "mode";
const DIRECTIVE_PREFIX = `${DIRECTIVE_FIELD}:`;
const DIRECTIVE = /^mode:(lexical|semantic|hybrid)$/i;
/** The directive's values in the order the completion offers them, each with what the list says of it. */
const DIRECTIVE_MODES: ReadonlyArray<{ readonly mode: DirectiveMode; readonly detail: string }> = [
  { mode: "hybrid", detail: "words and meaning (default)" },
  { mode: "lexical", detail: "every word must occur" },
  { mode: "semantic", detail: "nearest in meaning" },
];
function directiveMode(term: string): DirectiveMode | null {
  const match = DIRECTIVE.exec(term);
  if (match === null) return null;
  const value = match[1]!.toLowerCase();
  const known = DIRECTIVE_MODES.find((candidate) => candidate.mode === value);
  if (known === undefined) throw new Error(`directive pattern accepted an unknown mode: ${term}`);
  return known.mode;
}

/**
 * The directive of `query`, null when it has none. In every expression the server accepts, the directive is exactly
 * the one top-level word token that matches `mode:(lexical|semantic|hybrid)` without case and has the lexer's white
 * space or an end of the expression on both sides: the server refuses one that touches another token (`readDirective`,
 * line 132). The top level is where as many parentheses and brackets were closed as opened, of either kind: that is
 * also what is read in a draft in which they do not match, where the terms of the edits are not looked for.
 */
export function directiveOf(query: string): Directive | null {
  const separated = (token: Token) => (token.start === 0 || lexerSpace(query[token.start - 1]!)) && (token.end === query.length || lexerSpace(query[token.end]!));
  let depth = 0;
  for (const token of tokensOf(query)) {
    if (token.kind === "lparen" || token.kind === "lbracket") depth++;
    else if (token.kind === "rparen" || token.kind === "rbracket") depth--;
    else if (depth === 0 && token.kind === "word" && separated(token)) {
      const mode = directiveMode(query.slice(token.start, token.end));
      if (mode !== null) return { mode, start: token.start, end: token.end };
    }
  }
  return null;
}

const ARCHIVED_FIELD = "archived";
const STATUS_FIELD = "status";
const ARCHIVED_STATUS = "archived";

/**
 * Whether the server reads an archive selector in `query`, an expression it accepted: then its default, which leaves
 * archived records out, does not apply (`Query.hasArchiveSelector`,
 * haystack/server/src/main/scala/haystack/query/Model.scala, lines 44 to 51 at cff132175). A selector is an `archived:`
 * predicate or `status:archived`, at any depth and under any operator. As the parser reads them (Parser.scala): the name
 * without case (line 235), the status exactly (line 272), the value after the name's colon or, for a name without one,
 * the word or string after it (`takesValue`), which is then no term of its own.
 */
export function hasArchiveSelector(query: string): boolean {
  const tokens = tokensOf(query);
  for (let index = 0; index < tokens.length; index++) {
    const token = tokens[index]!;
    if (token.kind !== "word") continue;
    const text = query.slice(token.start, token.end), colon = text.indexOf(":");
    if (colon === -1) continue;
    const name = text.slice(0, colon).toLowerCase();
    const next = tokens[index + 1];
    const apart = next !== undefined && takesValue(query, token, next) ? next : null;
    if (apart !== null) index++;
    if (name === ARCHIVED_FIELD) return true;
    if (name === STATUS_FIELD && (apart === null ? text.slice(colon + 1) : valueOf(query, apart)) === ARCHIVED_STATUS) return true;
  }
  return false;
}

/** The value a word or string token stands for; null for a string that is no JSON string, which the server refuses. */
function valueOf(query: string, token: Token): string | null {
  const text = query.slice(token.start, token.end);
  if (token.kind !== "quoted") return text;
  let value: unknown;
  try { value = JSON.parse(text); } catch { return null; }
  return typeof value === "string" ? value : null;
}

/** `query` with the value of its `directive` replaced by `mode`; null past the query limit. */
export function replaceDirective(query: string, directive: Directive, mode: DirectiveMode): string | null {
  const next = query.slice(0, directive.start + DIRECTIVE_PREFIX.length) + mode + query.slice(directive.end);
  return next.length <= MAX_QUERY ? next : null;
}

/** Where the value of the directive of `query` stands, for the `mode:` inserter to select it; null when the query has none. */
export function directiveValueRange(query: string): { start: number; end: number } | null {
  const directive = directiveOf(query);
  return directive === null ? null : { start: directive.start + DIRECTIVE_PREFIX.length, end: directive.end };
}

/**
 * `term` conjoined with a query that holds a directive: after the query, one space between. An edit never moves or
 * removes the directive and changes no other text for its sake. A query the server accepts that holds a directive has
 * no top-level OR, so nothing needs parentheses; a draft that has one is refused before and after the edit.
 */
function afterDirectiveQuery(query: string, term: string): string {
  return `${query} ${term}`;
}

/** Index of `term` as an unnegated conjunct of a complete expression without a top-level OR, else -1. */
function conjunctIndex(terms: readonly string[], term: string): number {
  if (terms.some((candidate) => /^OR$/i.test(candidate))) return -1;
  return terms.findIndex((candidate, index) => candidate === term &&
    (index === 0 || !(NEGATION.test(terms[index - 1]!) || COMPARISON.test(terms[index - 1]!))) &&
    (index + 1 === terms.length || !COMPARISON.test(terms[index + 1]!)));
}

/** A filter shortcut is on when its exact term is a top-level conjunct of the expression. */
export function hasConjunct(query: string, term: string): boolean {
  return completeBody(query) && conjunctIndex(topLevelTerms(query), term) !== -1;
}

/**
 * `query` without its terms `from` to `to` (exclusive) and one separator beside them: every other term keeps the
 * separator it had, and none appears where there was none. The separator after the removed terms goes with them when
 * they had one on both sides or began the expression, the one before them when they ended it; where they touched one
 * of their two neighbours, the only separator stays between the two. White space outside the first and the last term
 * separates nothing and stays.
 */
function withoutTerms(query: string, terms: readonly Term[], from: number, to: number): string {
  const start = terms[from]!.start, end = terms[to - 1]!.end;
  const before = terms[from - 1], after = terms[to];
  if (after === undefined) return query.slice(0, before === undefined ? start : before.end) + query.slice(end);
  if (before === undefined || (before.end < start && end < after.start)) return query.slice(0, start) + query.slice(after.start);
  return query.slice(0, start) + query.slice(end);
}

/**
 * Turns a filter shortcut on (conjoins its term with the whole expression) or off (removes that conjunct and its
 * adjacent AND, `withoutTerms`). null when the expression is incomplete or the result would exceed the query limit.
 */
export function toggleConjunct(query: string, term: string): string | null {
  if (!completeBody(query)) return null;
  const placed = termsOf(query);
  const terms = placed.map((candidate) => candidate.text);
  const index = conjunctIndex(terms, term);
  let next: string;
  if (index === -1) {
    const body = withoutOuterSpace(query);
    next = body === "" ? term : directiveOf(query) !== null ? afterDirectiveQuery(query, term)
      : terms.some((candidate) => /^OR$/i.test(candidate)) ? `(${body}) ${term}` : `${body} ${term}`;
  } else {
    const and = (at: number) => at >= 0 && at < terms.length && /^AND$/i.test(terms[at]!);
    const from = and(index - 1) ? index - 1 : index;
    const to = from === index && and(index + 1) ? index + 2 : index + 1;
    next = withoutTerms(query, placed, from, to);
  }
  return next.length <= MAX_QUERY ? next : null;
}

/** Appends a field prefix (`type:`, or the directive's `mode:`) as the next term of the draft; null past the query limit. */
export function appendField(query: string, field: string): string | null {
  if (!FIELDS.has(field) && field !== DIRECTIVE_FIELD) throw new Error(`unknown query field: ${field}`);
  const body = withoutTrailingSpace(query);
  const next = `${body}${body === "" || body.endsWith("(") ? "" : " "}${field}:`;
  return next.length <= MAX_QUERY ? next : null;
}

import { preselectedIndex, scalarBoundary } from "ui-web/query-combobox.js";
/** The completion API accepts a fragment, not a replacement span. Supports leading `-` negation and open quoted values (`tag:"mac`), while refusing closed quoted values or non-collapsed selections. */
export function completionRange(query: string, start: number, end: number): { start: number; end: number; fragment: string } | null {
  if (start !== end || !scalarBoundary(query, start)) return null;
  let left = start, right = start;
  // Syntax delimiters inside JSON literals must not be treated as boundaries.
  const boundary = (char: string) => lexerSpace(char) || char === "(" || char === ")";
  let quote = false, escape = false, tokenStart = 0;
  for (let i = 0; i < start; i++) {
    const c = query[i]!;
    if (escape) { escape = false; continue; }
    if (quote && c === "\\") { escape = true; continue; }
    if (c === '"') { quote = !quote; continue; }
    if (!quote && boundary(c)) tokenStart = i + 1;
  }
  left = tokenStart;
  if (quote) {
    // Allow completing inside an unclosed open quoted field value (`tag:"mac`, `id:"proj`), never inside a closed quoted literal (`tag:"foo bar"`).
    const prefix = query.slice(left, start);
    const colon = prefix.indexOf(":");
    if (colon <= 0 || prefix[colon + 1] !== '"') return null;
    for (let j = start; j < query.length; j++) {
      if (query[j] === "\\") { j++; continue; }
      if (query[j] === '"') return null; // already closed quote
    }
    right = query.length;
    if (!scalarBoundary(query, right)) return null;
    const rawFragment = query.slice(left, start);
    const cleanFragment = rawFragment.slice(0, colon + 1) + rawFragment.slice(colon + 2);
    return { start: left, end: right, fragment: cleanFragment };
  }
  if (left < start && query[left] === "-") left++;
  for (; right < query.length && !boundary(query[right]!); right++) { /* whole token */ }
  const token = query.slice(left, right);
  if (token.includes('"') || token.includes("[") || token.includes("]") || token.includes("\\")) return null;
  if (!scalarBoundary(query, right)) return null;
  return { start: left, end: right, fragment: query.slice(left, start) };
}

export function completionEdit(query: string, range: { start: number; end: number; fragment?: string }, suggestion: string): { query: string; caret: number } | null {
  if (!Number.isInteger(range.start) || !Number.isInteger(range.end) || range.start < 0 || range.end > query.length || range.start > range.end ||
    typeof suggestion !== "string" || suggestion.length === 0 ||
    /[\uD800-\uDBFF](?![\uDC00-\uDFFF])|(?<![\uD800-\uDBFF])[\uDC00-\uDFFF]/u.test(suggestion)) return null;
  const before = query.slice(0, range.start) + suggestion;
  const after = query.slice(range.end);
  const separated = after !== "" && (lexerSpace(after[0]!) || after[0] === ")");
  const separator = !suggestion.endsWith(":") && !/^(field|exists)$/i.test(suggestion) && !separated ? " " : "";
  const next = before + separator + after;
  return next.length <= MAX_QUERY ? { query: next, caret: before.length + separator.length } : null;
}

/** No entry of a suggestion list. */
export const NO_SUGGESTION = -1;

/** A suggestion as the reader would type it: a quoted value without its JSON quoting. */
function unquoted(suggestion: string): string {
  const quote = suggestion.indexOf(':"');
  if (quote === -1) return suggestion;
  let value: unknown;
  try { value = JSON.parse(suggestion.slice(quote + 1)); } catch { return suggestion; }
  return typeof value === "string" ? suggestion.slice(0, quote + 1) + value : suggestion;
}

const FIELD_DETAILS: Readonly<Record<string, string>> = {
  "project:": "Namespace project ID",
  "id:": "Exact qualified record key",
  "type:": "Record type",
  "status:": "Lifecycle status",
  "importance:": "low | normal | high | critical",
  "human-attention:": "required | cleared",
  "created-by:": "Creator account ID",
  "modified-by:": "Last editor account ID",
  "created-at": "Timestamp · >= \"YYYY-MM-DDTHH:MM:SSZ\"",
  "modified-at": "Timestamp · >= \"YYYY-MM-DDTHH:MM:SSZ\"",
  "archived:": "false | true | all",
  "tag:": "Exact tag filter",
  "tags:": "Alias for tag:",
  "link:": "Typed link · link:[\"rel\",\"key\"]",
  "linked-to:": "Records linking to key",
  "linked-from:": "Records linked from key",
  "exists": "JSON pointer exists · exists[\"/path\"]",
  "field": "JSON field · field[\"/path\"] = val",
  "mode:": "hybrid | lexical | semantic",
  "AND": "Conjunction",
  "OR": "Disjunction",
  "NOT": "Negation",
};

/**
 * What the completion popup lists for the token at `range`, and which entry Enter inserts when the reader has chosen
 * none. Uses the shared safe preselection contract (`ui-web/query-combobox.js`): auto-preselects ONLY committed `field:`
 * value completions (never bare field names or operators so Enter always submits plain-text queries predictably).
 */
export function suggestionList(query: string, range: { start: number; end: number; fragment: string }, suggestions: readonly string[], limit: number): { values: string[]; preselected: number } {
  const before = query.slice(0, range.start).trimEnd();
  const allowsBinaryOp = before.length > 0 && !/(AND|OR|NOT|\(|-)$/i.test(before);
  const filtered = suggestions.filter((suggestion) => allowsBinaryOp || (suggestion !== "AND" && suggestion !== "OR"));
  const insertable = filtered.filter((suggestion) => completionEdit(query, range, suggestion) !== null);
  const values = insertable.filter((suggestion) => completionEdit(query, range, suggestion)!.query !== query).slice(0, limit);
  const typed = range.fragment.toLowerCase(), token = query.slice(range.start, range.end).toLowerCase();
  const isToken = (suggestion: string) => unquoted(suggestion).toLowerCase() === token;
  if (typed === "" || !typed.includes(":") || (typed !== token && !token.startsWith(typed.slice(0, typed.indexOf(":") + 1) + '"')) || insertable.some((suggestion) => isToken(suggestion) && !suggestion.endsWith(":"))) {
    return { values, preselected: NO_SUGGESTION };
  }
  const idx = preselectedIndex("value", values.map((suggestion) => ({
    disabled: isToken(suggestion) || !unquoted(suggestion).toLowerCase().startsWith(typed),
  })));
  return { values, preselected: idx === null ? NO_SUGGESTION : idx };
}

/**
 * Local completion for `mode:` directive values and timestamp operators after `created-at` / `modified-at`.
 */
export function directiveValues(fragment: string, query?: string, rangeStart?: number): string[] | null {
  if (fragment.toLowerCase().startsWith(DIRECTIVE_PREFIX)) {
    const typed = fragment.slice(0, DIRECTIVE_PREFIX.length);
    const valPrefix = fragment.slice(DIRECTIVE_PREFIX.length).toLowerCase();
    const all = DIRECTIVE_MODES.map(({ mode }) => `${typed}${mode}`);
    if (valPrefix === "" || DIRECTIVE_MODES.some(({ mode }) => mode === valPrefix)) return all;
    return DIRECTIVE_MODES.filter(({ mode }) => mode.startsWith(valPrefix)).map(({ mode }) => `${typed}${mode}`);
  }
  if (query !== undefined && rangeStart !== undefined && fragment === "") {
    const before = query.slice(0, rangeStart).trimEnd();
    if (/(?:^|[\s(])(created-at|modified-at)$/i.test(before)) {
      return [">=", "<=", "=", "!=", ">", "<"];
    }
  }
  return null;
}

/** The server's `suggestions` for `fragment`, with `mode:` among them when the fragment is empty or begins `mode:`. */
export function withDirectivePrefix(fragment: string, suggestions: readonly string[]): string[] {
  if (fragment !== "" && !DIRECTIVE_PREFIX.startsWith(fragment.toLowerCase())) return [...suggestions];
  // After the server's field names and keywords, before its record keys (terms with a value).
  const values = suggestions.findIndex((suggestion) => suggestion.includes(":") && !suggestion.endsWith(":"));
  const at = values === -1 ? suggestions.length : values;
  return [...suggestions.slice(0, at), DIRECTIVE_PREFIX, ...suggestions.slice(at)];
}

/** Inline detail shown beside `mode:` values (field descriptions are exposed via `suggestionDescription`). */
export function suggestionDetail(suggestion: string): string | null {
  const mode = directiveMode(suggestion);
  if (mode !== null) return DIRECTIVE_MODES.find((candidate) => candidate.mode === mode)!.detail;
  return null;
}

/** Semantic kind of a Haystack completion entry for badge styling. */
export function suggestionKind(suggestion: string): "field" | "value" | "operator" {
  if (/^(AND|OR|NOT|>=|<=|!=|=|>|<)$/i.test(suggestion)) return "operator";
  if (suggestion.endsWith(":") || suggestion === "created-at" || suggestion === "modified-at" || suggestion === "exists" || suggestion === "field") return "field";
  return "value";
}

/** Description line rendered beneath a suggestion label in `.query-suggest`. */
export function suggestionDescription(suggestion: string): string | null {
  const direct = suggestionDetail(suggestion) ?? FIELD_DETAILS[suggestion];
  if (direct !== undefined) return direct;
  const colon = suggestion.indexOf(":");
  if (colon > 0) {
    const fieldDesc = FIELD_DETAILS[suggestion.slice(0, colon + 1).toLowerCase()];
    if (fieldDesc !== undefined) return fieldDesc;
  }
  return null;
}

/** Tooltip hint for fields, operators, and mode values. */
export function suggestionTitle(suggestion: string): string | undefined {
  return suggestionDescription(suggestion) ?? undefined;
}
