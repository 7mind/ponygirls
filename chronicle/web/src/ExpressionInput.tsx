import { closePopovers } from './Popover.tsx';
import { useEffect, useId, useLayoutEffect, useRef, useState } from 'react';
import type { RefObject } from 'react';
import { ExpressionHintKind, ExpressionHintQuery, Operation_ExpressionHints, Result_ExpressionHints, type ExpressionHintsResult, type ExpressionHintTarget } from './api.ts';
import { read, type ChronicleConnection } from './client.ts';
import type { ManagerStats } from './transport/types.ts';
import { acceptExpressionHint, preselectedHint, scalarBoundary } from './completion.ts';
import { Icon } from './Icon.tsx';
import {
  createHoverIntent,
  highlightMatchParts,
  isComposingEvent,
  isPrimaryPointerEvent,
  measureCaretAnchor,
  moveActiveIndex,
  positionPopupVertical,
  scrollOptionIntoView,
} from 'ui-web/query-combobox.js';

export interface CompletionContext { connection: ChronicleConnection; stats: ManagerStats; owner: string; target: ExpressionHintTarget }
interface Props {
  context: CompletionContext;
  inputRef: RefObject<HTMLInputElement | null>;
  id: string;
  label: string;
  placeholder: string;
  value: string;
  change(value: string): void;
  clear(): void;
  canClear: boolean;
  maxLength: number;
  compositionChange?: (composing: boolean) => void;
  submitActionLabel?: string | undefined;
  onSuggestionsOpenChange?: ((open: boolean) => void) | undefined;
}
const HINT_DEBOUNCE_MS = 180, HINT_LIMIT = 16;
const FIELD_DESCRIPTIONS: Readonly<Record<string, string>> = {
  status: 'Indexing status',
  project: 'Workspace project path',
  tag: 'Session or published tag',
  tags: 'Alias for tag:',
  user: 'Session owner ID',
  agent: 'main | subagent',
  branch: 'Git branch name',
  after: 'Updated after ISO date',
  before: 'Updated before ISO date',
  mode: 'hybrid | lexical | semantic',
  model: 'Recorded source model',
  producer: 'Recorded harness',
  format: 'Source transcript format',
  'yolo-profile': 'Recorded source-root claim',
  collector: 'Collector namespace ID',
  freshness: 'recent | stale | unknown',
  phase: 'Collector phase',
  classification: 'Job classification',
  lease: 'active | expired | inactive | unleased',
  profile: 'Index profile hash',
  reason: 'Failure or job reason',
};

/** The hints last received: `state` numbers the state of the input they answer, `scope` is whom and what they were read for. */
interface ShownHints { state: number; scope: string; data: ExpressionHintsResult }

export function ExpressionInput({
  context, inputRef, id, label, placeholder, value, change, clear, canClear, maxLength,
  compositionChange, submitActionLabel = 'search', onSuggestionsOpenChange,
}: Props) {
  const { connection, stats, owner, target } = context, listId = useId();
  const [caret, setCaret] = useState(0), [focused, setFocused] = useState(false), [composing, setComposing] = useState(false), [choice, setChoice] = useState<number | null>(null);
  const [result, setResult] = useState<ShownHints | null>(null), [error, setError] = useState<string | null>(null), [epoch, setEpoch] = useState(0);
  const [dismissed, setDismissed] = useState<string | null>(null), [manualTrigger, setManualTrigger] = useState(0);
  const busy = useRef(false), serial = useRef(0), pendingCaret = useRef<number | null>(null);
  const immediateNext = useRef(false);
  const composerRef = useRef<HTMLDivElement>(null), popupRef = useRef<HTMLDivElement>(null), listRef = useRef<HTMLDivElement>(null);
  const hoverIntent = useRef(createHoverIntent(3));
  const targetKey = JSON.stringify(target.toJSON());
  const scope = JSON.stringify([owner, stats.generation, stats.activeId, epoch, targetKey]);
  const stamp = JSON.stringify([scope, value, caret, focused, composing, manualTrigger]);
  const current = useRef(stamp), states = useRef(0);
  if (current.current !== stamp) { current.current = stamp; states.current++; }
  const state = states.current;
  const pump = useRef<() => void>(() => {}), ready = useRef(false), shownScope = useRef(scope);
  const eligible = focused && !composing && stats.activeId !== null && scalarBoundary(value, caret);
  const suppressed = dismissed === JSON.stringify([scope, value, caret, focused, composing]);

  useEffect(() => connection.onInvalidate(() => { serial.current++; ready.current = false; setResult(null); setError(null); setEpoch(n => n + 1); }), [connection]);

  useEffect(() => {
    let mounted = true;
    const request = ++serial.current; ready.current = false; setError(null);
    if (!eligible || suppressed || shownScope.current !== scope) setResult(null);
    shownScope.current = scope;
    if (!eligible || suppressed) return () => { mounted = false; };
    pump.current = () => {
      if (!mounted || !eligible || suppressed || busy.current || !ready.current || current.current !== stamp || serial.current !== request) return;
      busy.current = true; ready.current = false;
      void read(connection, new Operation_ExpressionHints(new ExpressionHintQuery(target, value, caret, HINT_LIMIT)), reply => reply instanceof Result_ExpressionHints ? reply.result : null).then(data => {
        if (mounted && serial.current === request && current.current === stamp) {
          if (data.hints.length > HINT_LIMIT || data.queryHash.length === 0 || data.observedAt.length === 0) throw new Error('Invalid completion response.');
          for (const hint of data.hints) acceptExpressionHint(value, data, hint);
          setResult({ state, scope, data }); setChoice(preselectedHint(value, caret, data));
          hoverIntent.current.reset();
        }
      }).catch((cause: unknown) => {
        if (mounted && serial.current === request && current.current === stamp) {
          setResult(null); setError(cause instanceof Error ? cause.message : 'Completions unavailable');
        }
      }).finally(() => { busy.current = false; pump.current(); });
    };
    const delay = immediateNext.current ? 0 : HINT_DEBOUNCE_MS;
    immediateNext.current = false;
    const timer = window.setTimeout(() => { ready.current = true; pump.current(); }, delay);
    return () => { mounted = false; window.clearTimeout(timer); };
  }, [connection, stamp, eligible, suppressed]);

  useLayoutEffect(() => {
    if (inputRef.current === null) return;
    if (pendingCaret.current !== null) {
      inputRef.current.setSelectionRange(pendingCaret.current, pendingCaret.current);
      pendingCaret.current = null;
    }
    const input = inputRef.current;
    setCaret(input.selectionStart === input.selectionEnd && input.selectionStart !== null ? input.selectionStart : -1);
  }, [value, inputRef]);

  const hints = result !== null && result.scope === scope && eligible && !suppressed ? result.data : null;
  const fresh = result !== null && result.state === state, chosen = fresh ? choice : null;
  const open = hints !== null && hints.hints.length > 0;

  useEffect(() => { onSuggestionsOpenChange?.(open); }, [open, onSuggestionsOpenChange]);

  useLayoutEffect(() => {
    if (!open || popupRef.current === null || inputRef.current === null) return;
    const bar = composerRef.current?.closest<HTMLElement>('.querybar') ?? composerRef.current;
    measureCaretAnchor(inputRef.current, bar, popupRef.current, hints.replaceStartUtf16, 440);
    positionPopupVertical(popupRef.current, bar);
  }, [open, hints?.replaceStartUtf16, value, caret]);

  useEffect(() => {
    if (!open || chosen === null || listRef.current === null) return;
    hoverIntent.current.markProgrammaticScroll();
    scrollOptionIntoView(listRef.current, chosen);
  }, [open, chosen]);

  function selection(input: HTMLInputElement) {
    const start = input.selectionStart;
    setCaret(start !== null && start === input.selectionEnd ? start : -1);
  }
  function dismiss(atValue = value, atCaret = caret) {
    serial.current++;
    setDismissed(JSON.stringify([scope, atValue, atCaret, true, false]));
    setResult(null); setError(null);
  }
  function accept(index: number) {
    if (hints === null || !fresh) return;
    const hint = hints.hints[index]; if (hint === undefined) return;
    const next = acceptExpressionHint(value, hints, hint);
    pendingCaret.current = next.caret;
    if (next.expression === value && inputRef.current !== null) {
      inputRef.current.setSelectionRange(next.caret, next.caret);
      setCaret(next.caret); pendingCaret.current = null;
    }
    const continueHints = hint.kind === ExpressionHintKind.Field && next.expression[next.caret - 1] === ':';
    if (continueHints) {
      immediateNext.current = true;
      setDismissed(null); setResult(null); setError(null);
    } else {
      dismiss(next.expression, next.caret);
    }
    change(next.expression);
  }
  function composition(next: boolean) { setComposing(next); if (compositionChange !== undefined) compositionChange(next); }
  function reset() {
    composition(false); dismiss('', 0); pendingCaret.current = null; clear();
    if (inputRef.current !== null) {
      inputRef.current.focus({ preventScroll: true });
      inputRef.current.setSelectionRange(0, 0);
      setCaret(0);
    }
  }
  const matchPrefix = hints !== null && caret >= hints.replaceStartUtf16 ? value.slice(hints.replaceStartUtf16, caret).replace(/^"/, '') : '';
  const headerLabel = (() => {
    if (hints === null) return 'Suggestions';
    const allValues = hints.hints.every(h => h.kind === ExpressionHintKind.Value);
    if (allValues) {
      const m = /([a-z][a-z0-9-]*):\s*$/i.exec(value.slice(0, hints.replaceStartUtf16));
      if (m !== null) return `${m[1]}: values`;
      return 'Values';
    }
    if (value.trim() === '') return 'Filter fields (priority order)';
    if (hints.hints.every(h => h.kind === ExpressionHintKind.Field)) return 'Filter fields';
    if (hints.hints.every(h => h.kind === ExpressionHintKind.Operator)) return 'Operators';
    return 'Matching fields & operators';
  })();
  const submitVerb = submitActionLabel === 'filter' ? 'Filter' : 'Search';

  return <div className="expression-composer" ref={composerRef}>
    <input id={id} ref={inputRef} role="combobox" aria-label={label} aria-autocomplete="list" aria-expanded={open}
      aria-controls={listId} aria-activedescendant={open && chosen !== null ? `${listId}-${chosen}` : undefined}
      autoComplete="off" spellCheck={false} maxLength={maxLength} value={value} placeholder={placeholder}
      onFocus={event => { closePopovers(); setDismissed(null); setFocused(true); selection(event.currentTarget); }}
      onBlur={() => { setFocused(false); setResult(null); }}
      onChange={event => { setDismissed(null); change(event.target.value); selection(event.currentTarget); }}
      onSelect={event => selection(event.currentTarget)}
      onCompositionStart={() => { composition(true); setResult(null); }}
      onCompositionEnd={event => { composition(false); selection(event.currentTarget); }}
      onKeyDown={event => {
        if (isComposingEvent(event, composing)) { if (event.key === 'Enter') event.preventDefault(); return; }
        if (event.key === ' ' && event.ctrlKey) {
          event.preventDefault();
          immediateNext.current = true;
          setDismissed(null);
          setManualTrigger(n => n + 1);
          return;
        }
        if (event.key === 'Escape' && open) { event.preventDefault(); event.stopPropagation(); dismiss(); }
        else if (event.key === 'Escape' && canClear) { event.preventDefault(); event.stopPropagation(); reset(); }
        else if (!open && event.key === 'ArrowDown' && suppressed) {
          event.preventDefault();
          immediateNext.current = true;
          setDismissed(null);
          setManualTrigger(n => n + 1);
        }
        else if (open && (event.key === 'ArrowDown' || event.key === 'ArrowUp')) {
          event.preventDefault();
          if (fresh) setChoice(moveActiveIndex(chosen, event.key === 'ArrowDown' ? 1 : -1, hints.hints));
        }
        else if (open && chosen !== null && event.key === 'Enter') { event.preventDefault(); accept(chosen); }
        else if (event.key === 'Enter' || event.key === 'Tab') dismiss();
      }}/>
    <button type="button" className="btn btn-ghost btn-icon btn-sm expression-clear" aria-label={`Clear ${label}`}
      title="Clear search · Escape (after closing suggestions)" aria-keyshortcuts="Escape" disabled={!canClear}
      onMouseDown={event => event.preventDefault()} onClick={reset}><Icon name="x" small={true}/></button>
    {open && <div className="query-suggest expression-hints" ref={popupRef}>
      <div className="suggest-head">
        <span>{headerLabel}</span>
        <span>{!fresh ? 'Updating…' : `${hints.hints.length} ${hints.hints.length === 1 ? 'option' : 'options'}${hints.truncated ? '+' : ''}`}</span>
      </div>
      <div className="suggest-list" ref={listRef} id={listId} role="listbox" aria-label="Expression suggestions" aria-busy={!fresh}>
        {hints.hints.map((hint, index) => {
          const desc = hint.kind === ExpressionHintKind.Field ? FIELD_DESCRIPTIONS[hint.label] : undefined;
          const parts = highlightMatchParts(hint.label, matchPrefix);
          const kindText = hint.kind === ExpressionHintKind.Operator ? 'OP' : hint.kind;
          return <div role="option" id={`${listId}-${index}`} key={`${index}:${hint.insertText}`} aria-selected={index === chosen}
            onMouseDown={event => { if (isPrimaryPointerEvent(event)) event.preventDefault(); }}
            onMouseMove={event => { if (fresh && hoverIntent.current.shouldActivate(event.clientX, event.clientY)) setChoice(index); }}
            onClick={event => { if (isPrimaryPointerEvent(event)) accept(index); }}>
            <span className="suggest-main">
              <span className="suggest-label">{parts.map((part, i) => part.match ? <mark key={i}>{part.text}</mark> : part.text)}</span>
              {desc !== undefined && <span className="suggest-desc">{desc}</span>}
            </span>
            <span className="suggest-meta">
              <span className="suggest-kind" data-kind={hint.kind}>{kindText}</span>
            </span>
          </div>;
        })}
      </div>
      <footer className="expression-hints-foot suggest-foot" aria-hidden="true">
        <span><kbd className="kbd">↑</kbd> <kbd className="kbd">↓</kbd> select</span>
        <span><kbd className="kbd">Ctrl</kbd>+<kbd className="kbd">Space</kbd> reopen</span>
        <span><kbd className="kbd">Esc</kbd> close</span>
        <span className="suggest-enter">Enter → {chosen === null ? submitVerb : 'Insert'}</span>
      </footer>
    </div>}
    {focused && error !== null && <span className="completion-error" role="status">Completions unavailable: {error}</span>}
  </div>;
}
