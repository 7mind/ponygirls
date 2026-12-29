import { ExpressionHintKind, type ExpressionHint, type ExpressionHintsResult } from './api.ts';
import { preselectedIndex, scalarBoundary, scalarUtf8Bytes } from 'ui-web/query-combobox.js';

export { scalarBoundary, scalarUtf8Bytes };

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
 * The hint Enter inserts when the reader has chosen none, or null.
 * Uses the shared safe preselection contract (`ui-web/query-combobox.js`): auto-preselects ONLY committed `field:`
 * value completions (typed from or directly after the colon) when not already written/closed. Never hijacks bare words
 * (`fix agent`, `git branch`, `add tag`, `why no`) so Enter always submits natural-language searches predictably.
 */
export function preselectedHint(expression: string, caret: number, result: ExpressionHintsResult): number | null {
  const start = result.replaceStartUtf16;
  if (caret !== result.replaceEndUtf16) return null;
  const term = expression.slice(start, caret), value = typedValue(term);
  const written = (hint: ExpressionHint) => hint.kind === ExpressionHintKind.Value && value !== null && value.toLowerCase() === hint.label.toLowerCase();
  if ((term.startsWith('"') && value !== null) || result.hints.some(written)) return null;
  const afterColon = term.length > 0 || expression[start - 1] === ':';
  if (!afterColon) return null;
  const hasValueHints = result.hints.some(hint => hint.kind === ExpressionHintKind.Value);
  if (!hasValueHints) return null;
  return preselectedIndex('value', result.hints.map(hint => ({ disabled: hint.kind !== ExpressionHintKind.Value })));
}
