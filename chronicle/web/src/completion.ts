import { ExpressionHintKind, type ExpressionHint, type ExpressionHintsResult } from './api.ts';
export function scalarBoundary(text: string, offset: number): boolean {
  if (!Number.isInteger(offset) || offset < 0 || offset > text.length) return false;
  const left = text.charCodeAt(offset - 1), right = text.charCodeAt(offset);
  return !(left >= 0xd800 && left <= 0xdbff && right >= 0xdc00 && right <= 0xdfff);
}
export function scalarUtf8Bytes(text: string): number {
  for (let index = 0; index < text.length; index++) {
    const code = text.charCodeAt(index);
    if (code >= 0xd800 && code <= 0xdbff) { const next = text.charCodeAt(++index); if (!(next >= 0xdc00 && next <= 0xdfff)) throw new Error('Text contains an unpaired Unicode surrogate.'); }
    else if (code >= 0xdc00 && code <= 0xdfff) throw new Error('Text contains an unpaired Unicode surrogate.');
  }
  return new TextEncoder().encode(text).length;
}
export function acceptExpressionHint(expression: string, result: ExpressionHintsResult, hint: ExpressionHint): { expression: string; caret: number } {
  const start = result.replaceStartUtf16, end = result.replaceEndUtf16;
  if (!scalarBoundary(expression, start) || !scalarBoundary(expression, end) || start > end || !scalarBoundary(hint.insertText, hint.caretOffsetUtf16)) throw new Error('The completion contains an invalid Unicode replacement range.');
  scalarUtf8Bytes(hint.insertText);
  return { expression: expression.slice(0, start) + hint.insertText + expression.slice(end), caret: start + hint.caretOffsetUtf16 };
}
/** A value as it is typed, without its quotes and escapes; null for a quoted literal that is not complete. */
function typedValue(term: string): string | null {
  if (!term.startsWith('"')) return term.replace(/\\(.)/gsu, '$1');
  let value: unknown;
  try { value = JSON.parse(term); } catch { return null; }
  return typeof value === 'string' ? value : null;
}
/**
 * The hint Enter inserts when the reader has chosen none, or null. A hint is preselected only when it continues the term
 * as it is typed up to the caret: a field name or operator of which a beginning is typed, or a value of the field before
 * it, typed from or directly after the field's colon (the server offers the values that begin with what is typed).
 * Texts are compared without case. None is when the term goes on after the caret (a hint replaces the whole of it), when
 * nothing of a name or operator is typed, when whitespace follows the colon, when the value is a quoted literal that is
 * closed, or when the term already is what a hint would insert, although a longer one may be offered beside it: Enter
 * then submits the expression as typed.
 */
export function preselectedHint(expression: string, caret: number, result: ExpressionHintsResult): number | null {
  const start = result.replaceStartUtf16;
  if (caret !== result.replaceEndUtf16) return null;
  const term = expression.slice(start, caret), word = term.toLowerCase(), value = typedValue(term);
  const written = (hint: ExpressionHint) => hint.kind === ExpressionHintKind.Value ? value !== null && value.toLowerCase() === hint.label.toLowerCase() : word === hint.insertText.toLowerCase();
  if ((term.startsWith('"') && value !== null) || result.hints.some(written)) return null;
  const afterColon = term.length > 0 || expression[start - 1] === ':';
  const index = result.hints.findIndex(hint => hint.kind === ExpressionHintKind.Value ? afterColon : word.length > 0 && hint.insertText.toLowerCase().startsWith(word));
  return index === -1 ? null : index;
}
