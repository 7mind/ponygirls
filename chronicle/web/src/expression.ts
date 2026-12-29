interface Token { start: number; end: number; text: string; literal: boolean; depth: number }
class IncompleteExpression extends Error {}
export interface ExpressionParts { body: string; modeDirective: string | null; mode: 'Lexical' | 'Semantic' | 'Hybrid' }
function scalarText(value: string) {
  for (let index = 0; index < value.length; index++) {
    const char = value.charCodeAt(index);
    if (char === 0) throw new Error('NUL is not permitted in a search expression.');
    if (char >= 0xd800 && char <= 0xdbff) {
      const next = value.charCodeAt(++index);
      if (!(next >= 0xdc00 && next <= 0xdfff)) throw new Error('Search expressions require scalar Unicode.');
    } else if (char >= 0xdc00 && char <= 0xdfff) throw new Error('Search expressions require scalar Unicode.');
  }
}
function quotedValue(value: string): string {
  let decoded: unknown;
  try { decoded = JSON.parse(value); } catch { throw new Error('Use valid JSON-compatible quoted values before applying a quick filter.'); }
  if (typeof decoded !== 'string') throw new Error('Expected a quoted search value.');
  scalarText(decoded); return decoded;
}
function tokens(expression: string, strict: boolean): Token[] {
  if (strict) scalarText(expression);
  const result: Token[] = [], groups: string[] = [];
  let index = 0;
  while (index < expression.length) {
    const char = expression[index]!;
    if (/\s/.test(char)) { index++; continue; }
    const start = index;
    if (char === '(' || char === '{') { result.push({ start, end: ++index, text: char, literal: false, depth: groups.length }); groups.push(char); continue; }
    if (char === ')' || char === '}') {
      const opening = groups.pop();
      if (strict && opening !== (char === ')' ? '(' : '{')) throw new Error('Close quotes and groups before applying a quick filter.');
      result.push({ start, end: ++index, text: char, literal: false, depth: groups.length }); continue;
    }
    if (char === ':') { result.push({ start, end: ++index, text: char, literal: false, depth: groups.length }); continue; }
    let quoted = false, escaped = false, literal = false, quoteStart = 0;
    while (index < expression.length) {
      const current = expression[index]!;
      if (escaped) { escaped = false; index++; continue; }
      if (current === '\\') { literal = true; escaped = true; index++; continue; }
      if (current === '"') {
        literal = true;
        if (quoted && strict) quotedValue(expression.slice(quoteStart, index + 1)); else if (!quoted) quoteStart = index;
        quoted = !quoted; index++; continue;
      }
      if (!quoted && /[\s:(){}]/.test(current)) break;
      index++;
    }
    if (quoted || escaped) throw new IncompleteExpression('Close quotes and groups before applying a quick filter.');
    result.push({ start, end: index, text: expression.slice(start, index), literal, depth: groups.length });
  }
  if (groups.length !== 0) throw new IncompleteExpression('Close quotes and groups before applying a quick filter.');
  return result;
}
// A conversation expression (Archive, Search) has its operators AND, OR and NOT in capitals only: in any other
// spelling they are words. A metadata expression (Activity) reads them in any letter case. The server's rule:
// ExpressionSyntax.Dialect.
function operatorOf(token: Token | undefined, value: string, anyCase: boolean): boolean {
  return token !== undefined && !token.literal && (anyCase ? token.text.toUpperCase() : token.text) === value;
}
function validateStructure(scanned: readonly Token[], anyCase: boolean) {
  const operator = (token: Token | undefined, value: string) => operatorOf(token, value, anyCase);
  let needsOperand = true;
  const invalid = () => { throw new Error('Complete Boolean operands and field values before applying a quick filter.'); };
  for (let index = 0; index < scanned.length; index++) {
    const token = scanned[index]!;
    if (!token.literal && (token.text === '(' || token.text === '{')) { needsOperand = true; continue; }
    if (!token.literal && (token.text === ')' || token.text === '}')) { if (needsOperand) invalid(); needsOperand = false; continue; }
    if (operator(token, 'AND') || operator(token, 'OR')) { if (needsOperand) invalid(); needsOperand = true; continue; }
    if (operator(token, 'NOT')) { needsOperand = true; continue; }
    if (!token.literal && token.text === ':') invalid();
    if (scanned[index + 1]?.text === ':') {
      const value = scanned[index + 2];
      if (value === undefined || (!value.literal && [':', '(', ')', '{', '}'].includes(value.text))) invalid();
      index += 2;
    }
    needsOperand = false;
  }
  if (scanned.length > 0 && needsOperand) invalid();
}

// This is an editing gate, not validation: complete invalid expressions still reach the server unchanged.
export function incompleteExpression(expression: string): boolean {
  let scanned: Token[];
  try { scanned = tokens(expression, false); } catch (cause) { if (cause instanceof IncompleteExpression) return true; throw cause; }
  const last = scanned.at(-1), previous = scanned.at(-2);
  if (last === undefined) return false;
  if (['AND', 'OR', 'NOT'].some(value => operatorOf(last, value, false)) && previous?.text !== ':') return true;
  return last.text === ':' && !last.literal;
}

// Validate structure before removing a directive; fields and search policy remain server-authoritative.
export function splitGlobalMode(expression: string): ExpressionParts {
  const scanned = tokens(expression, true), modes: number[] = [];
  const operator = (token: Token | undefined, value: string) => operatorOf(token, value, false);
  validateStructure(scanned, false);
  for (let index = 0; index < scanned.length; index++) {
    const token = scanned[index]!;
    if (!token.literal && token.text.toLowerCase() === 'mode' && scanned[index + 1]?.text === ':') modes.push(index);
  }
  if (modes.length > 1) throw new Error('Use only one global mode directive before applying a quick filter.');
  const modeIndex = modes[0];
  if (modeIndex === undefined) return { body: expression.trim(), modeDirective: null, mode: 'Hybrid' };
  const first = scanned[modeIndex]!, last = scanned[modeIndex + 2];
  if (last === undefined || last.text === ':' || last.text === '(' || last.text === '{' || last.text === ')' || last.text === '}') throw new Error('Complete the global mode directive before applying a quick filter.');
  const outerOr = scanned.some((token, index) => token.depth === 0 && operator(token, 'OR') && scanned[index - 1]?.text !== ':');
  if (first.depth !== 0 || outerOr || operator(scanned[modeIndex - 1], 'NOT')) throw new Error('The mode must be an outer AND directive, not inside OR, NOT or groups. Group the Boolean body first, for example (A OR B) mode:lexical.');
  const value = (last.text.startsWith('"') ? quotedValue(last.text) : last.text.replace(/\\(.)/gs, '$1')).toLowerCase();
  const mode = value === 'lexical' ? 'Lexical' : value === 'semantic' ? 'Semantic' : value === 'hybrid' ? 'Hybrid' : null;
  if (mode === null) throw new Error('Search mode must be lexical, semantic or hybrid.');
  let start = first.start, end = last.end;
  const before = scanned[modeIndex - 1], after = scanned[modeIndex + 3];
  // A written AND goes with the directive only when the directive was one of its two sides and no other operand is
  // left for it to join. Between two operands it stays: what stands together without it is one term to the server.
  if (operator(before, 'AND') && (after === undefined || operator(after, 'AND'))) start = before!.start;
  else if (operator(after, 'AND') && before === undefined) end = after!.end;
  const body = [expression.slice(0, start).trim(), expression.slice(end).trim()].filter(Boolean).join(' ');
  validateStructure(tokens(body, true), false);
  return { body, modeDirective: expression.slice(first.start, last.end), mode };
}
// An item as the server reads it (ExpressionSyntax): a quoted phrase is its JSON value, a bare word the word without
// its escapes (a backslash stands for the scalar after it, a quotation mark among them). Null for a token that is
// neither (a quotation mark inside a word that is not escaped), which the server refuses.
function itemText(token: Token): string | null {
  if (!token.literal) return token.text;
  if (token.text.startsWith('"')) { try { return quotedValue(token.text); } catch { return null; } }
  let text = '';
  for (let index = 0; index < token.text.length; index++) {
    const char = token.text[index]!;
    if (char === '"') return null;
    if (char !== '\\') { text += char; continue; }
    const scalar = token.text.codePointAt(++index);
    if (scalar === undefined) return null;
    text += String.fromCodePoint(scalar); if (scalar > 0xffff) index++;
  }
  return text;
}
// The texts of the terms of ONE item (one bare word or one quoted phrase) of a conversation expression, each once, in
// the order typed. The server's reading (ExpressionSyntax.Dialect.Archive): the items that stand together without a
// written operator are one term; a written AND, OR or NOT and a group end such a run, the operand of a NOT stands by
// itself, and a field or the mode directive is no item and ends no run. A field's value is one token or, unquoted,
// that token with what colons join to it without a space (`after:2026-12-01T00:00:00Z`). In mode:lexical every item is
// a term of its own. A result's link starts the conversation's Find only with the text of such a term (Search.tsx,
// matchLink): the text of a term of several items need not occur anywhere.
//
// This reads the expression itself, on this file's tokenizer and operator rule; it does not ask the quick-filter gate
// (splitGlobalMode, validateStructure), which refuses expressions that the server accepts. Both readings are held to
// one fixture, tests/archive-one-item-terms.json. None for an expression that cannot be read: an open quote or group,
// a missing operand or field value, a directive that is no outer conjunct or stands twice.
export function oneItemTermTexts(expression: string): string[] {
  let scanned: Token[];
  try { scanned = tokens(expression, true); } catch { return []; }
  const structural = (token: Token | undefined, ...texts: string[]) => token !== undefined && !token.literal && texts.includes(token.text);
  const quoted = (token: Token) => token.text.startsWith('"');
  const runs: (string | null)[][] = [];
  let run: (string | null)[] = [], negated = false, needsOperand = true, directive = false, lexical = false, outerOr = false;
  const end = () => { if (run.length > 0) runs.push(run); run = []; };
  for (let index = 0; index < scanned.length; index++) {
    const token = scanned[index]!;
    if (structural(token, '(', '{')) { end(); negated = false; needsOperand = true; continue; }
    if (structural(token, ')', '}')) { if (needsOperand) return []; end(); continue; }
    if (operatorOf(token, 'AND', false) || operatorOf(token, 'OR', false)) {
      if (needsOperand) return [];
      if (token.text === 'OR' && token.depth === 0) outerOr = true;
      end(); needsOperand = true; continue;
    }
    if (operatorOf(token, 'NOT', false)) { end(); negated = true; needsOperand = true; continue; }
    if (structural(token, ':')) return [];
    if (structural(scanned[index + 1], ':')) {
      // A field, or the mode directive: its name, the colon and its value.
      let value = scanned[index + 2];
      if (token.literal || value === undefined || structural(value, ':', '(', ')', '{', '}')) return [];
      let text = itemText(value); index += 2;
      while (!quoted(value) && structural(scanned[index + 1], ':') && scanned[index + 1]!.start === value.end) {
        const colon = scanned[index + 1]!, part = scanned[index + 2];
        if (part === undefined || part.start !== colon.end || structural(part, ':', '(', ')', '{', '}') || quoted(part)) return [];
        const more = itemText(part); text = text === null || more === null ? null : `${text}:${more}`;
        value = part; index += 2;
      }
      if (token.text.toLowerCase() === 'mode') {
        const mode = text === null ? null : text.toLowerCase();
        if (directive || negated || token.depth !== 0 || (mode !== 'lexical' && mode !== 'semantic' && mode !== 'hybrid')) return [];
        directive = true; lexical = mode === 'lexical';
      }
    } else run.push(itemText(token));
    needsOperand = false;
    if (negated) { end(); negated = false; }
  }
  if ((scanned.length > 0 && needsOperand) || (directive && outerOr)) return [];
  end();
  const texts = new Set<string>();
  for (const items of runs) if (lexical || items.length === 1) for (const text of items) if (text !== null) texts.add(text);
  return [...texts];
}
function filterAttribute(attribute: string): string {
  if (!/^[a-z][a-z0-9_-]*$/i.test(attribute)) throw new Error('Invalid quick-filter attribute.');
  return attribute;
}
function quickFilterClause(attribute: string, value: string): string {
  scalarText(value); return `${filterAttribute(attribute)}:${JSON.stringify(value)}`;
}
function conjoin(body: string, clause: string): string { return body.length === 0 ? clause : `(${body}) AND ${clause}`; }
export function addExpressionField(expression: string, attribute: string): string {
  const { body, modeDirective } = splitGlobalMode(expression);
  return [modeDirective, conjoin(body, `${filterAttribute(attribute)}:`)].filter(part => part !== null).join(' ');
}
export function addExpressionFilter(expression: string, attribute: string, value: string): string {
  const { body, modeDirective } = splitGlobalMode(expression), clause = quickFilterClause(attribute, value);
  return [modeDirective, conjoin(body, clause)].filter(part => part !== null).join(' ');
}
export function validateMetadataExpression(expression: string): void {
  const scanned = tokens(expression, true); validateStructure(scanned, true);
  for (let index = 0; index < scanned.length; index++) {
    const token = scanned[index]!;
    if (!token.literal && token.text.toLowerCase() === 'mode' && scanned[index + 1]?.text === ':') throw new Error('Search mode directives are not supported in Activity. Search metadata without a mode.');
  }
}
export function addMetadataFilter(expression: string, attribute: string, value: string): string {
  validateMetadataExpression(expression);
  const body = expression.trim(), clause = quickFilterClause(attribute, value);
  return conjoin(body, clause);
}
export function addMetadataField(expression: string, attribute: string): string {
  validateMetadataExpression(expression);
  return conjoin(expression.trim(), `${filterAttribute(attribute)}:`);
}
/** Top-level un-negated positive conjunction terms (`attribute:value`) for AST-safe preset toggling. */
function topLevelFilterRange(expression: string, attribute: string, value: string | null, metadata: boolean): { start: number; end: number; value: string } | null {
  let scanned: Token[];
  try { scanned = tokens(expression, true); } catch { return null; }
  const lowerAttr = attribute.toLowerCase();
  let hasOuterOr = false;
  for (const token of scanned) {
    if (token.depth === 0 && operatorOf(token, 'OR', metadata)) hasOuterOr = true;
  }
  if (hasOuterOr) return null;
  let negated = false;
  for (let index = 0; index < scanned.length; index++) {
    const token = scanned[index]!;
    if (token.depth !== 0) { negated = false; continue; }
    if (operatorOf(token, 'NOT', metadata)) { negated = true; continue; }
    if (operatorOf(token, 'AND', metadata)) { negated = false; continue; }
    const colon = scanned[index + 1], val = scanned[index + 2];
    if (!token.literal && colon !== undefined && !colon.literal && colon.text === ':' && val !== undefined) {
      const parsed = itemText(val);
      if (!negated && token.text.toLowerCase() === lowerAttr && parsed !== null && (value === null || parsed.toLowerCase() === value.toLowerCase())) {
        let start = token.start, end = val.end;
        const prev = scanned[index - 1], next = scanned[index + 3];
        if (prev !== undefined && prev.depth === 0 && operatorOf(prev, 'AND', metadata)) start = prev.start;
        else if (next !== undefined && next.depth === 0 && operatorOf(next, 'AND', metadata)) end = next.end;
        return { start, end, value: parsed };
      }
      index += 2;
    }
    negated = false;
  }
  return null;
}
export function hasFilterPreset(expression: string, attribute: string, value: string, metadata: boolean): boolean {
  return topLevelFilterRange(expression, attribute, value, metadata) !== null;
}
export function toggleFilterPreset(expression: string, attribute: string, value: string, metadata: boolean, exclusiveValues?: readonly string[]): { expression: string; active: boolean } {
  const existing = topLevelFilterRange(expression, attribute, value, metadata);
  if (existing !== null) {
    const removed = (expression.slice(0, existing.start) + ' ' + expression.slice(existing.end)).replace(/\s+/g, ' ').trim();
    return { expression: removed, active: false };
  }
  let base = expression;
  if (exclusiveValues !== undefined) {
    for (const other of exclusiveValues) {
      if (other.toLowerCase() === value.toLowerCase()) continue;
      const conflict = topLevelFilterRange(base, attribute, other, metadata);
      if (conflict !== null) base = (base.slice(0, conflict.start) + ' ' + base.slice(conflict.end)).replace(/\s+/g, ' ').trim();
    }
  }
  const clause = quickFilterClause(attribute, value);
  if (metadata) {
    validateMetadataExpression(base);
    const trimmed = base.trim();
    const needsParens = trimmed.length > 0 && tokens(trimmed, true).some(t => t.depth === 0 && operatorOf(t, 'OR', true));
    const joined = trimmed.length === 0 ? clause : needsParens ? `(${trimmed}) AND ${clause}` : `${trimmed} AND ${clause}`;
    return { expression: joined, active: true };
  }
  const { body, modeDirective } = splitGlobalMode(base);
  const needsParens = body.length > 0 && tokens(body, true).some(t => t.depth === 0 && operatorOf(t, 'OR', false));
  const joined = body.length === 0 ? clause : needsParens ? `(${body}) AND ${clause}` : `${body} AND ${clause}`;
  return { expression: [modeDirective, joined].filter(part => part !== null).join(' '), active: true };
}
