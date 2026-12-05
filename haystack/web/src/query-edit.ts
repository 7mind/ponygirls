// Conservative UI edits for the documented Haystack Boolean/JSON-string dialect.
const FIELDS = new Set(["project", "id", "type", "status", "importance", "human-attention", "tag", "created-by", "modified-by", "archived"]);
const MAX_QUERY = 4096;
/** Values written without quotes, as the server spells them in completions. */
const BARE_VALUE = /^[A-Za-z0-9._~-]+$/;

function completeBody(query: string): boolean {
  let quoted = false, escaped = false, depth = 0, brackets = 0;
  let structure = "";
  for (const char of query) {
    if (escaped) { escaped = false; structure += "x"; continue; }
    if (quoted && char === "\\") { escaped = true; structure += "x"; continue; }
    if (char === '"') { quoted = !quoted; structure += "x"; continue; }
    if (quoted) { structure += "x"; continue; }
    structure += char;
    if (char === "(") depth++;
    if (char === ")" && --depth < 0) return false;
    if (char === "[") brackets++;
    if (char === "]" && --brackets < 0) return false;
  }
  if (quoted || escaped || depth !== 0 || brackets !== 0 || /\(\s*\)|\[\s*\]|(?:[:<>=!,])\s*\]|(?:[:<>=!,]|\b(?:AND|OR|NOT)|(?:^|[\s(])-)\s*\)|\(\s*(?:AND|OR)\b/i.test(structure)) return false;
  for (const link of structure.matchAll(/\blink:\s*\[([^\]]*)\]/gi)) {
    if (!/^\s*[^,\s][^,]*,\s*[^,\s][^,]*$/.test(link[1]!)) return false;
  }
  for (const field of structure.matchAll(/\bfield\s*\[[^\]]*\]/gi)) {
    if (!/^\s*(?:!=|<=|>=|=|<|>)/.test(structure.slice(field.index + field[0].length))) return false;
  }
  const tail = query.trimEnd();
  return tail === "" || !/(?:\b(?:AND|OR|NOT)\b|[-:(<>=!,])\s*$/i.test(tail);
}

export function appendFilter(query: string, field: string, value: string): string | null {
  if (!FIELDS.has(field) || !completeBody(query) ||
    (field === "tag" && (value.length === 0 || value.length > 128 || value.includes("\u0000"))) ||
    (field === "archived" && !["true", "false", "all"].includes(value.toLowerCase())) ||
    /[\uD800-\uDBFF](?![\uDC00-\uDFFF])|(?<![\uD800-\uDBFF])[\uDC00-\uDFFF]/u.test(value)) return null;
  const split = withoutDirectives(query);
  if (split === null) return null;
  const next = [...(split.body === "" ? [] : [`(${split.body})`]), `${field}:${JSON.stringify(value)}`, ...split.directives].join(" ");
  return next.length <= MAX_QUERY ? next : null;
}

/**
 * `terms` conjoined with the whole `body` in parentheses, the body as it is: a directive in it is not moved. null when
 * the body is no complete expression or the result passes the query limit.
 */
export function conjoinTerms(body: string, terms: readonly string[]): string | null {
  if (!completeBody(body)) return null;
  const whole = body.trim();
  const next = [...(whole === "" ? [] : [`(${whole})`]), ...terms].join(" ");
  return next.length <= MAX_QUERY ? next : null;
}

/** `field:value` as one term; the value is quoted only when it has to be. */
export function filterTerm(field: string, value: string): string {
  return `${field}:${BARE_VALUE.test(value) ? value : JSON.stringify(value)}`;
}

/** A top-level term and its place in the expression (UTF-16 offsets, the end exclusive). */
interface Term { readonly text: string; readonly start: number; readonly end: number }

/** Top-level terms of an expression: characters of `space` outside JSON strings, parentheses and brackets separate them. */
function termsBetween(query: string, space: (char: string) => boolean): Term[] {
  const terms: Term[] = [];
  let start = -1, quoted = false, escaped = false, depth = 0;
  const close = (end: number) => { if (start !== -1) terms.push({ text: query.slice(start, end), start, end }); start = -1; };
  for (let index = 0; index < query.length; index++) {
    const char = query[index]!;
    if (escaped) escaped = false;
    else if (quoted && char === "\\") escaped = true;
    else if (char === '"') quoted = !quoted;
    else if (!quoted && (char === "(" || char === "[")) depth++;
    else if (!quoted && (char === ")" || char === "]")) depth--;
    if (!quoted && depth === 0 && space(char)) { close(index); continue; }
    if (start === -1) start = index;
  }
  close(query.length);
  return terms;
}

/** Top-level terms of an expression: whitespace outside JSON strings, parentheses and brackets separates them. */
function topLevelTerms(query: string): string[] {
  return termsBetween(query, (char) => /\s/.test(char)).map((term) => term.text);
}

/** Negation of the following term: `NOT` or a standalone unary minus. */
const NEGATION = /^(?:NOT|-)$/i;
const COMPARISON = /^(?:!=|<=|>=|=|<|>)$/;
const CONJUNCTION = /^AND$/i;

/** The search modes the directive `mode:<value>` names. */
export type DirectiveMode = "lexical" | "semantic" | "hybrid";
/** The directive of an expression: its mode and its term's place (UTF-16 offsets, the end exclusive). */
export interface Directive { readonly mode: DirectiveMode; readonly start: number; readonly end: number }
const DIRECTIVE_FIELD = "mode";
const DIRECTIVE_PREFIX = `${DIRECTIVE_FIELD}:`;
const DIRECTIVE = /^mode:(lexical|semantic|hybrid)$/i;
/** The directive's values in the order the completion offers them, each with what the list says of it. */
const DIRECTIVE_MODES: ReadonlyArray<{ readonly mode: DirectiveMode; readonly detail: string }> = [
  { mode: "hybrid", detail: "words and meaning (default)" },
  { mode: "lexical", detail: "every word must occur" },
  { mode: "semantic", detail: "nearest in meaning" },
];
/**
 * The white space of the server's lexer. ECMAScript's `\s` has more (U+00A0 among them), which the server reads as part
 * of a token: `tag:x<U+00A0>mode:lexical` is one tag value there.
 */
const lexerSpace = (char: string) => char === " " || char === "\t" || char === "\n" || char === "\r";

function directiveMode(term: string): DirectiveMode | null {
  const match = DIRECTIVE.exec(term);
  if (match === null) return null;
  const value = match[1]!.toLowerCase();
  const known = DIRECTIVE_MODES.find((candidate) => candidate.mode === value);
  if (known === undefined) throw new Error(`directive pattern accepted an unknown mode: ${term}`);
  return known.mode;
}

/**
 * Indices of the directives among `terms`. In every expression the server accepts, the directive is exactly the one
 * top-level term that matches `mode:(lexical|semantic|hybrid)` without case. A matching term under a negation or
 * beside a comparison is none: the server refuses that expression, and an edit leaves it as it is.
 */
function directiveIndices(terms: readonly Term[]): number[] {
  return terms.flatMap((term, index) => directiveMode(term.text) !== null &&
    (index === 0 || !(NEGATION.test(terms[index - 1]!.text) || COMPARISON.test(terms[index - 1]!.text))) &&
    (index + 1 === terms.length || !COMPARISON.test(terms[index + 1]!.text)) ? [index] : []);
}

/** The directive of `query`, null when it has none. */
export function directiveOf(query: string): Directive | null {
  const terms = termsBetween(query, lexerSpace);
  const index = directiveIndices(terms)[0];
  if (index === undefined) return null;
  const term = terms[index]!;
  return { mode: directiveMode(term.text)!, start: term.start, end: term.end };
}

/** `query` with the value of its `directive` replaced by `mode`; null past the query limit. */
export function replaceDirective(query: string, directive: Directive, mode: DirectiveMode): string | null {
  const next = query.slice(0, directive.start + DIRECTIVE_PREFIX.length) + mode + query.slice(directive.end);
  return next.length <= MAX_QUERY ? next : null;
}

/**
 * `query` without its directives, and those as typed: an edit that puts the body into parentheses keeps them outside,
 * where alone the server accepts one. A directive leaves with one adjacent AND, as a removed conjunct does. null when
 * what is left is no complete expression.
 */
function withoutDirectives(query: string): { body: string; directives: string[] } | null {
  const terms = termsBetween(query, lexerSpace);
  const found = directiveIndices(terms);
  const removed = new Set<number>();
  const and = (at: number) => at >= 0 && at < terms.length && !removed.has(at) && CONJUNCTION.test(terms[at]!.text);
  for (const index of found) {
    removed.add(index);
    if (and(index - 1)) removed.add(index - 1);
    else if (and(index + 1)) removed.add(index + 1);
  }
  // A kept term stays with the white space that follows it.
  const body = terms.map((term, index) => removed.has(index) ? "" : query.slice(term.start, index + 1 === terms.length ? query.length : terms[index + 1]!.start)).join("").trim();
  return completeBody(body) ? { body, directives: found.map((index) => terms[index]!.text) } : null;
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
 * Turns a filter shortcut on (conjoins its term with the whole expression) or off (removes that conjunct and its
 * adjacent AND). null when the expression is incomplete or the result would exceed the query limit.
 */
export function toggleConjunct(query: string, term: string): string | null {
  if (!completeBody(query)) return null;
  const terms = topLevelTerms(query);
  const index = conjunctIndex(terms, term);
  let next: string;
  if (index === -1) {
    const body = query.trim();
    if (body === "") next = term;
    else if (terms.some((candidate) => /^OR$/i.test(candidate))) {
      const split = withoutDirectives(query);
      if (split === null) return null;
      next = [`(${split.body})`, term, ...split.directives].join(" ");
    } else next = `${body} ${term}`;
  } else {
    const and = (at: number) => at >= 0 && at < terms.length && CONJUNCTION.test(terms[at]!);
    const from = and(index - 1) ? index - 1 : index;
    const to = from === index && and(index + 1) ? index + 2 : index + 1;
    next = [...terms.slice(0, from), ...terms.slice(to)].join(" ");
  }
  return next.length <= MAX_QUERY ? next : null;
}

/** Appends a field prefix (`type:`, or the directive's `mode:`) as the next term of the draft; null past the query limit. */
export function appendField(query: string, field: string): string | null {
  if (!FIELDS.has(field) && field !== DIRECTIVE_FIELD) throw new Error(`unknown query field: ${field}`);
  const body = query.trimEnd();
  const next = `${body}${body === "" || body.endsWith("(") ? "" : " "}${field}:`;
  return next.length <= MAX_QUERY ? next : null;
}

/** The completion API accepts a fragment, not a replacement span. Never splice
 * inside quotes (including a closed quoted value) or a noncollapsed selection. */
export function completionRange(query: string, start: number, end: number): { start: number; end: number; fragment: string } | null {
  if (start !== end || start < 0 || start > query.length || start > 0 && /[\uD800-\uDBFF]/.test(query[start - 1]!) && /[\uDC00-\uDFFF]/.test(query[start]!)) return null;
  let left = start, right = start;
  // Syntax delimiters inside JSON literals must not be treated as boundaries.
  let quote = false, escape = false, tokenStart = 0;
  for (let i = 0; i < start; i++) {
    const c = query[i]!;
    if (escape) { escape = false; continue; }
    if (quote && c === "\\") { escape = true; continue; }
    if (c === '"') { quote = !quote; continue; }
    if (!quote && /[\s()]/.test(c)) tokenStart = i + 1;
  }
  if (quote) return null;
  left = tokenStart;
  for (; right < query.length && !/[\s()]/.test(query[right]!); right++) { /* whole token */ }
  const token = query.slice(left, right);
  if (token.includes('"') || token.includes("[") || token.includes("]") || token.includes("\\")) return null;
  if (right < query.length && right > 0 && /[\uD800-\uDBFF]/.test(query[right - 1]!) && /[\uDC00-\uDFFF]/.test(query[right]!)) return null;
  return { start: left, end: right, fragment: query.slice(left, start) };
}

export function completionEdit(query: string, range: { start: number; end: number; fragment?: string }, suggestion: string): { query: string; caret: number } | null {
  if (!Number.isInteger(range.start) || !Number.isInteger(range.end) || range.start < 0 || range.end > query.length || range.start > range.end ||
    typeof suggestion !== "string" || suggestion.length === 0 ||
    /[\uD800-\uDBFF](?![\uDC00-\uDFFF])|(?<![\uD800-\uDBFF])[\uDC00-\uDFFF]/u.test(suggestion)) return null;
  const before = query.slice(0, range.start) + suggestion;
  const after = query.slice(range.end);
  const separator = !suggestion.endsWith(":") && !/^(field|exists)$/i.test(suggestion) && !/^[\s)]/.test(after) ? " " : "";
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

/**
 * What the completion popup lists for the token at `range`, and which entry Enter inserts when the reader has chosen
 * none. Listed are the server's `suggestions` that can be inserted and would change the expression, at most `limit`.
 * Preselected is the first one that continues the token as it is typed up to the caret (`range.fragment`); texts are
 * compared without case. None is (NO_SUGGESTION) when nothing of the token is typed, when the token goes on after the
 * caret (an insertion replaces the whole token), when no suggestion continues it (plain text, for which the record keys
 * that contain it are offered), or when the token already is a suggested term that needs nothing after it (`type:todo`,
 * not `type:`): Enter then applies the expression as typed.
 */
export function suggestionList(query: string, range: { start: number; end: number; fragment: string }, suggestions: readonly string[], limit: number): { values: string[]; preselected: number } {
  const insertable = suggestions.filter((suggestion) => completionEdit(query, range, suggestion) !== null);
  const values = insertable.filter((suggestion) => completionEdit(query, range, suggestion)!.query !== query).slice(0, limit);
  const typed = range.fragment.toLowerCase(), token = query.slice(range.start, range.end).toLowerCase();
  const isToken = (suggestion: string) => unquoted(suggestion).toLowerCase() === token;
  if (typed === "" || typed !== token || insertable.some((suggestion) => isToken(suggestion) && !suggestion.endsWith(":"))) return { values, preselected: NO_SUGGESTION };
  const continuing = values.findIndex((suggestion) => !isToken(suggestion) && unquoted(suggestion).toLowerCase().startsWith(typed));
  return { values, preselected: continuing === -1 ? NO_SUGGESTION : continuing };
}

/**
 * The dashboard's own completion of the directive, which the server's `complete` does not know. For a token that
 * begins with `mode:`, the three values in the spelling of the name as typed: the server is not asked. Otherwise null.
 */
export function directiveValues(fragment: string): string[] | null {
  if (!fragment.toLowerCase().startsWith(DIRECTIVE_PREFIX)) return null;
  const typed = fragment.slice(0, DIRECTIVE_PREFIX.length);
  return DIRECTIVE_MODES.map(({ mode }) => `${typed}${mode}`);
}

/** The server's `suggestions` for `fragment`, with `mode:` among them when the fragment is a non-empty beginning of it. */
export function withDirectivePrefix(fragment: string, suggestions: readonly string[]): string[] {
  if (fragment === "" || !DIRECTIVE_PREFIX.startsWith(fragment.toLowerCase())) return [...suggestions];
  // After the server's field names and keywords, before its record keys (terms with a value).
  const values = suggestions.findIndex((suggestion) => suggestion.includes(":") && !suggestion.endsWith(":"));
  const at = values === -1 ? suggestions.length : values;
  return [...suggestions.slice(0, at), DIRECTIVE_PREFIX, ...suggestions.slice(at)];
}

/** What the completion list says beside a suggestion: the meaning of a directive's value, null for every other one. */
export function suggestionDetail(suggestion: string): string | null {
  const mode = directiveMode(suggestion);
  return mode === null ? null : DIRECTIVE_MODES.find((candidate) => candidate.mode === mode)!.detail;
}
