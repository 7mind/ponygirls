import { closePopovers } from './Popover.tsx';
import { useEffect, useId, useLayoutEffect, useRef, useState } from 'react';
import type { RefObject } from 'react';
import { ExpressionHintQuery, Operation_ExpressionHints, Result_ExpressionHints, type ExpressionHintsResult, type ExpressionHintTarget } from './api.ts';
import { read, type ChronicleConnection } from './client.ts';
import type { ManagerStats } from './transport/types.ts';
import { acceptExpressionHint, preselectedHint, scalarBoundary } from './completion.ts';
import { Icon } from './Icon.tsx';
export interface CompletionContext { connection: ChronicleConnection; stats: ManagerStats; owner: string; target: ExpressionHintTarget }
interface Props { context: CompletionContext; inputRef: RefObject<HTMLInputElement | null>; id: string; label: string; placeholder: string; value: string; change(value: string): void; clear(): void; canClear: boolean; maxLength: number; compositionChange?: (composing: boolean) => void }
const HINT_DEBOUNCE_MS = 180, HINT_LIMIT = 12;
/** The hints last received: `state` numbers the state of the input they answer, `scope` is whom and what they were read for. */
interface ShownHints { state: number; scope: string; data: ExpressionHintsResult }
export function ExpressionInput({ context, inputRef, id, label, placeholder, value, change, clear, canClear, maxLength, compositionChange }: Props) {
  const { connection, stats, owner, target } = context, listId = useId();
  const [caret, setCaret] = useState(0), [focused, setFocused] = useState(false), [composing, setComposing] = useState(false), [choice, setChoice] = useState<number | null>(null);
  const [result, setResult] = useState<ShownHints | null>(null), [error, setError] = useState<string | null>(null), [epoch, setEpoch] = useState(0);
  const [dismissed, setDismissed] = useState<string | null>(null), busy = useRef(false), serial = useRef(0), pendingCaret = useRef<number | null>(null);
  const targetKey = JSON.stringify(target.toJSON()), scope = JSON.stringify([owner, stats.generation, stats.activeId, epoch, targetKey]), stamp = JSON.stringify([scope, value, caret, focused, composing]);
  // `states` numbers the states of the input: hints, and a choice among them, belong to the state they were requested in. A
  // text typed and deleted again is a new state.
  const current = useRef(stamp), states = useRef(0);
  if (current.current !== stamp) { current.current = stamp; states.current++; }
  const state = states.current;
  const pump = useRef<() => void>(() => {}), ready = useRef(false), shownScope = useRef(scope);
  const eligible = focused && !composing && stats.activeId !== null && scalarBoundary(value, caret);
  useEffect(() => connection.onInvalidate(() => { serial.current++; ready.current = false; setResult(null); setError(null); setEpoch(n => n + 1); }), [connection]);
  useEffect(() => {
    let mounted = true;
    const request = ++serial.current; ready.current = false; setError(null);
    // The hints stay while the reader types, until the answer for this state; they go where none are offered, and with their scope.
    if (!eligible || shownScope.current !== scope) setResult(null);
    shownScope.current = scope;
    pump.current = () => {
      if (!mounted || !eligible || busy.current || !ready.current || current.current !== stamp || serial.current !== request) return;
      busy.current = true; ready.current = false;
      void read(connection, new Operation_ExpressionHints(new ExpressionHintQuery(target, value, caret, HINT_LIMIT)), reply => reply instanceof Result_ExpressionHints ? reply.result : null).then(data => {
        if (mounted && serial.current === request && current.current === stamp) {
          if (data.hints.length > HINT_LIMIT || data.queryHash.length === 0 || data.observedAt.length === 0) throw new Error('Invalid completion response.');
          for (const hint of data.hints) acceptExpressionHint(value, data, hint);
          setResult({ state, scope, data }); setChoice(preselectedHint(value, caret, data));
        }
      }).catch((cause: unknown) => { if (mounted && serial.current === request && current.current === stamp) { setResult(null); setError(cause instanceof Error ? cause.message : 'Completions unavailable'); } }).finally(() => { busy.current = false; pump.current(); });
    };
    const timer = window.setTimeout(() => { ready.current = true; pump.current(); }, HINT_DEBOUNCE_MS);
    return () => { mounted = false; window.clearTimeout(timer); };
  }, [connection, stamp]);
  useLayoutEffect(() => { if (inputRef.current === null) return; if (pendingCaret.current !== null) { inputRef.current.setSelectionRange(pendingCaret.current, pendingCaret.current); pendingCaret.current = null; } const input = inputRef.current; setCaret(input.selectionStart === input.selectionEnd && input.selectionStart !== null ? input.selectionStart : -1); }, [value, inputRef]);
  // The list does not go while the reader types: the hints of an earlier state stay until the answer for this one replaces
  // them. Until then none of them is chosen, and none can be inserted.
  const hints = result !== null && result.scope === scope && eligible && dismissed !== stamp ? result.data : null;
  const fresh = result !== null && result.state === state, chosen = fresh ? choice : null;
  const open = hints !== null && hints.hints.length > 0;
  function selection(input: HTMLInputElement) { const start = input.selectionStart; setCaret(start !== null && start === input.selectionEnd ? start : -1); }
  // What is shown, or under way, for this state of the input is dropped: no request starts for it, a late answer is not shown.
  function dismiss() { serial.current++; setDismissed(stamp); setResult(null); setError(null); }
  function accept(index: number) {
    if (hints === null || !fresh) return;
    const hint = hints.hints[index]; if (hint === undefined) return;
    const next = acceptExpressionHint(value, hints, hint); pendingCaret.current = next.caret; if (next.expression === value && inputRef.current !== null) { inputRef.current.setSelectionRange(next.caret, next.caret); setCaret(next.caret); pendingCaret.current = null; } dismiss(); change(next.expression);
  }
  function composition(value: boolean) { setComposing(value); if (compositionChange !== undefined) compositionChange(value); }
  function reset() { composition(false); dismiss(); pendingCaret.current = null; clear(); if (inputRef.current !== null) { inputRef.current.focus({ preventScroll: true }); inputRef.current.setSelectionRange(0, 0); setCaret(0); } }
  return <div className="expression-composer"><input id={id} ref={inputRef} role="combobox" aria-label={label} aria-autocomplete="list" aria-expanded={open} aria-controls={listId} aria-activedescendant={open && chosen !== null ? `${listId}-${chosen}` : undefined} autoComplete="off" spellCheck={false} maxLength={maxLength} value={value} placeholder={placeholder}
    onFocus={event => { closePopovers(); setFocused(true); selection(event.currentTarget); }} onBlur={() => { setFocused(false); setResult(null); }} onChange={event => { setDismissed(null); change(event.target.value); selection(event.currentTarget); }} onSelect={event => selection(event.currentTarget)}
    onCompositionStart={() => { composition(true); setResult(null); }} onCompositionEnd={event => { composition(false); selection(event.currentTarget); }}
    onKeyDown={event => {
      if (composing || event.nativeEvent.isComposing || event.keyCode === 229) { if (event.key === 'Enter') event.preventDefault(); return; }
      if (event.key === 'Escape' && open) { event.preventDefault(); event.stopPropagation(); dismiss(); }
      else if (event.key === 'Escape' && canClear) { event.preventDefault(); event.stopPropagation(); reset(); }
      else if (open && (event.key === 'ArrowDown' || event.key === 'ArrowUp')) {
        event.preventDefault();
        const down = event.key === 'ArrowDown', count = hints.hints.length;
        // From no hint, down enters the list at its top and up at its bottom.
        if (fresh) setChoice(chosen === null ? (down ? 0 : count - 1) : (chosen + (down ? 1 : count - 1)) % count);
      }
      else if (open && chosen !== null && event.key === 'Enter') { event.preventDefault(); accept(chosen); }
      // Enter with no hint chosen is the form's: it submits the expression as typed. The hints close.
      else if (event.key === 'Enter' || event.key === 'Tab') dismiss();
    }}/><button type="button" className="btn btn-ghost btn-icon btn-sm expression-clear" aria-label={`Clear ${label}`} title="Clear search · Escape (after closing suggestions)" aria-keyshortcuts="Escape" disabled={!canClear} onClick={reset}><Icon name="x" small={true}/></button>
    {open && <div className="expression-hints" id={listId} role="listbox" aria-label="Expression suggestions" aria-busy={!fresh}>{hints.hints.map((hint, index) => <div role="option" id={`${listId}-${index}`} key={`${index}:${hint.insertText}`} aria-selected={index === chosen} onMouseDown={event => { event.preventDefault(); accept(index); }}><span>{hint.label}</span><small>{hint.kind}</small></div>)}<p className="expression-hints-foot">{hints.truncated ? 'more suggestions available · ' : ''}↑↓ select · Enter {chosen === null ? 'search' : 'insert'} · Escape close</p></div>}
    {focused && error !== null && <span className="completion-error" role="status">Completions unavailable: {error}</span>}
  </div>;
}
