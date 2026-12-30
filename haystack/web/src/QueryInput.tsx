import { useEffect, useId, useLayoutEffect, useRef, useState, type KeyboardEvent, type ReactNode, type RefObject } from "react";
import { api, AuthError } from "./api";
import { UiIcon } from "./Masthead";
import { completionEdit, completionRange, directiveValues, NO_SUGGESTION, suggestionDescription, suggestionKind, suggestionList, suggestionTitle, withDirectivePrefix } from "./query-edit";
import {
  createHoverIntent,
  highlightMatchParts,
  isComposingEvent,
  isPrimaryPointerEvent,
  measureCaretAnchor,
  moveActiveIndex,
  positionPopupVertical,
  scrollOptionIntoView,
} from "ui-web/query-combobox.js";

/** The suggestions last received: `state` numbers the state of the input they answer, `start` and `end` are its token. */
interface Completion { state: number; start: number; end: number; values: string[] }
const COMPLETION_DELAY_MS = 180;
const COMPLETION_LIMIT = 24;

/**
 * The query bar of a list's view bar: the expression input with completions, Clear, the draft hint and the
 * submit control (`children`). `inputRef` lets the filter shortcuts edit the draft and return focus here.
 */
export function QueryInput({ value, draft, invalid = false, errorId, inputRef, onChange, onAuthLost, onCompositionChange, children }: {
  value: string; draft: boolean; invalid?: boolean; errorId?: string; inputRef: RefObject<HTMLInputElement | null>; onChange: (value: string) => void; onAuthLost: () => void;
  onCompositionChange: (value: boolean) => void; children: ReactNode;
}) {
  const id = useId();
  const input = inputRef;
  const barRef = useRef<HTMLDivElement | null>(null);
  const popupRef = useRef<HTMLDivElement | null>(null);
  const list = useRef<HTMLUListElement | null>(null);
  const pendingCaret = useRef<number | null>(null);
  const busy = useRef(false);
  const serial = useRef(0);
  const pump = useRef<() => void>(() => {});
  const immediateNext = useRef(false);
  const manualRequested = useRef(false);
  const hoverIntent = useRef(createHoverIntent(3));
  const [caret, setCaret] = useState(0);
  const [focused, setFocused] = useState(false);
  const [dismissed, setDismissed] = useState(false);
  const [composing, setComposing] = useState(false);
  const [request, setRequest] = useState(0);
  const [completion, setCompletion] = useState<Completion | null>(null);
  const [active, setActive] = useState(NO_SUGGESTION);
  const [error, setError] = useState("");
  const stamp = JSON.stringify([value, caret, focused, dismissed, composing, request]);
  const current = useRef(stamp);
  const states = useRef(0);
  if (current.current !== stamp) { current.current = stamp; states.current++; }
  const state = states.current;
  const range = focused && !dismissed && !composing ? completionRange(value, caret, caret) : null;
  const fresh = completion !== null && completion.state === state;
  const values = completion === null ? [] : completion.values;
  const chosen = fresh ? active : NO_SUGGESTION;
  const showEmptyNotice = fresh && manualRequested.current && values.length === 0 && error === "";
  const expanded = range !== null && (values.length > 0 || error !== "" || showEmptyNotice);

  useEffect(() => {
    const token = ++serial.current;
    let ready = false, mounted = true;
    setError("");
    if (range === null) { setCompletion(null); manualRequested.current = false; }
    const offer = (suggestions: readonly string[]) => {
      if (range === null) return;
      const nextList = suggestionList(value, range, suggestions, COMPLETION_LIMIT);
      setCompletion({ state, start: range.start, end: range.end, values: nextList.values });
      setActive(nextList.preselected);
      hoverIntent.current.reset();
    };
    pump.current = () => {
      if (!mounted || !ready || current.current !== stamp || range === null) return;
      const local = directiveValues(range.fragment, value, range.start);
      if (local !== null) { ready = false; offer(local); return; }
      if (busy.current) return;
      busy.current = true; ready = false;
      void api.complete(range.fragment, range.fragment.length).then((result) => {
        if (!mounted || serial.current !== token || current.current !== stamp) return;
        offer(withDirectivePrefix(range.fragment, result.suggestions));
      }).catch((err: unknown) => {
        if (!mounted || serial.current !== token || current.current !== stamp) return;
        if (err instanceof AuthError) onAuthLost();
        else { setCompletion(null); setError("Query suggestions unavailable."); }
      }).finally(() => { busy.current = false; pump.current(); });
    };
    const delay = immediateNext.current ? 0 : COMPLETION_DELAY_MS;
    immediateNext.current = false;
    const timer = window.setTimeout(() => { ready = true; pump.current(); }, delay);
    return () => { mounted = false; window.clearTimeout(timer); };
  }, [stamp, value, caret, focused, dismissed, composing, request, onAuthLost]);

  useLayoutEffect(() => {
    if (pendingCaret.current === null || input.current === null) return;
    input.current.focus();
    input.current.setSelectionRange(pendingCaret.current, pendingCaret.current);
    setCaret(pendingCaret.current); pendingCaret.current = null;
  }, [value]);

  useLayoutEffect(() => {
    if (!expanded || popupRef.current === null || input.current === null || barRef.current === null || range === null) return;
    measureCaretAnchor(input.current, barRef.current, popupRef.current, range.start, 440);
    positionPopupVertical(popupRef.current, barRef.current);
  }, [expanded, range?.start, value, caret]);

  useEffect(() => {
    if (!expanded || chosen === NO_SUGGESTION || list.current === null) return;
    hoverIntent.current.markProgrammaticScroll();
    scrollOptionIntoView(list.current, chosen);
  }, [chosen, expanded]);

  useEffect(() => {
    function focusSearch(event: globalThis.KeyboardEvent) {
      if (!(event.ctrlKey || event.metaKey) || event.key.toLowerCase() !== "k" || event.altKey) return;
      const target = event.target as HTMLElement | null;
      if (document.querySelector('dialog[open], [role="dialog"], [aria-modal="true"]') || target?.closest('dialog[open], [role="dialog"], [aria-modal="true"]')) return;
      if (input.current === null || input.current.getClientRects().length === 0) return;
      event.preventDefault(); input.current?.focus(); input.current?.select();
      setCaret(-1); setDismissed(true);
    }
    window.addEventListener("keydown", focusSearch);
    return () => window.removeEventListener("keydown", focusSearch);
  }, []);

  function locate(element: HTMLInputElement) {
    const start = element.selectionStart;
    setCaret(start !== null && start === element.selectionEnd ? start : -1);
    setDismissed(false);
  }

  function edit(next: string, position: number, continueHints: boolean) {
    pendingCaret.current = next === value ? null : position;
    immediateNext.current = continueHints;
    manualRequested.current = false;
    setCompletion(null); setDismissed(!continueHints);
    onChange(next);
    input.current?.focus(); input.current?.setSelectionRange(position, position);
    setCaret(position);
  }

  function accept(suggestion: string) {
    if (completion === null || !fresh) return;
    const next = completionEdit(value, completion, suggestion);
    if (next === null) return;
    edit(next.query, next.caret, suggestion.endsWith(":") || /^(AND|OR|NOT|created-at|modified-at)$/i.test(suggestion));
  }

  function clear() {
    if (composing) {
      // Blur cancels active native IME composition before resetting the draft.
      input.current?.blur();
    }
    setComposing(false); onCompositionChange(false); edit("", 0, false);
  }

  function keydown(event: KeyboardEvent<HTMLInputElement>) {
    if (isComposingEvent(event, composing)) {
      if (event.key === "Enter") event.preventDefault();
      return;
    }
    if (event.key === "Escape") {
      if (expanded) { event.preventDefault(); event.stopPropagation(); setDismissed(true); setCompletion(null); }
      else if (value !== "") { event.preventDefault(); event.stopPropagation(); clear(); }
    } else if (event.key === " " && event.ctrlKey) {
      event.preventDefault();
      immediateNext.current = true;
      manualRequested.current = true;
      locate(event.currentTarget);
      setRequest((n) => n + 1);
    } else if (!expanded && event.key === "ArrowDown" && dismissed) {
      event.preventDefault();
      immediateNext.current = true;
      locate(event.currentTarget);
      setRequest((n) => n + 1);
    } else if ((event.key === "ArrowDown" || event.key === "ArrowUp") && values.length > 0 && expanded) {
      event.preventDefault();
      if (fresh) {
        const nextIdx = moveActiveIndex(chosen === NO_SUGGESTION ? null : chosen, event.key === "ArrowDown" ? 1 : -1, values.map(() => ({})));
        setActive(nextIdx === null ? NO_SUGGESTION : nextIdx);
      }
    } else if (event.key === "Enter" && expanded && chosen !== NO_SUGGESTION) {
      event.preventDefault(); accept(values[chosen]!);
    } else if (event.key === "Enter" || event.key === "Tab") {
      setDismissed(true);
    }
  }

  const matchNeedle = range === null ? "" : range.fragment.includes(":") ? range.fragment.slice(range.fragment.indexOf(":") + 1) : range.fragment;
  const headerLabel = (() => {
    if (range !== null && range.fragment.includes(":")) {
      return `${range.fragment.slice(0, range.fragment.indexOf(":") + 1).toLowerCase()} values`;
    }
    if (values.length > 0 && values.every((s) => suggestionKind(s) === "operator")) return "Comparison operators";
    if (values.length > 0 && values.every((s) => suggestionKind(s) === "field")) return "Filter fields";
    if (value.trim() === "") return "Filter fields";
    return "Suggestions";
  })();

  return <div className="querybar" ref={barRef} data-invalid={invalid ? "true" : undefined}>
    <UiIcon name="search" />
    <input id={`${id}-input`} ref={input} role="combobox" aria-label="Query" aria-autocomplete="list" aria-expanded={expanded}
      aria-invalid={invalid ? "true" : undefined} aria-describedby={invalid && errorId !== undefined ? errorId : undefined}
      aria-controls={expanded ? `${id}-options` : undefined} aria-activedescendant={expanded && chosen !== NO_SUGGESTION ? `${id}-option-${chosen}` : undefined}
      placeholder="Search text or type:todo" maxLength={4096} value={value} autoComplete="off" spellCheck={false}
      onChange={(event) => { manualRequested.current = false; locate(event.currentTarget); onChange(event.currentTarget.value); }}
      onFocus={(event) => { setFocused(true); locate(event.currentTarget); }} onClick={(event) => locate(event.currentTarget)}
      onSelect={(event) => { const element = event.currentTarget; setCaret(element.selectionStart === element.selectionEnd ? element.selectionStart ?? -1 : -1); }}
      onBlur={() => { setFocused(false); setDismissed(true); }} onKeyDown={keydown}
      onCompositionStart={() => { setComposing(true); onCompositionChange(true); setCompletion(null); }}
      onCompositionEnd={(event) => { setComposing(false); onCompositionChange(false); locate(event.currentTarget); }} />
    <button type="button" className="btn btn-ghost btn-icon btn-sm query-clear" aria-label="Clear search expression" title="Clear query · Escape after dismissing suggestions"
      disabled={value === ""} onMouseDown={(event) => event.preventDefault()} onClick={clear}><UiIcon name="x" /></button>
    {draft && <span className="query-draft" role="status"><span className="hide-sm">Draft · press Enter to apply</span><span className="show-sm">Draft</span></span>}
    {!draft && !invalid && <span className="kbd hide-md" aria-hidden="true">Ctrl K</span>}
    {children}
    {expanded && <div className="query-suggest" ref={popupRef}>
      <div className="suggest-head">
        <span>{headerLabel}</span>
        <span>{completion !== null && !fresh ? "Updating…" : `${values.length} ${values.length === 1 ? "option" : "options"}`}</span>
      </div>
      <ul ref={list} id={`${id}-options`} role="listbox" aria-label="Query suggestions" aria-busy={completion !== null && !fresh}
        onMouseLeave={() => { if (range !== null && !range.fragment.includes(":")) setActive(NO_SUGGESTION); }}>
        {values.map((suggestion, index) => {
          const desc = suggestionDescription(suggestion);
          const kind = suggestionKind(suggestion);
          const title = suggestionTitle(suggestion);
          const parts = highlightMatchParts(suggestion, matchNeedle);
          return <li key={`${index}:${suggestion}`} id={`${id}-option-${index}`} role="option"
            aria-label={suggestion} aria-selected={chosen === index} title={title}
            onMouseDown={(event) => { if (isPrimaryPointerEvent(event)) event.preventDefault(); }}
            onMouseMove={(event) => { if (fresh && hoverIntent.current.shouldActivate(event.clientX, event.clientY)) setActive(index); }}
            onClick={(event) => { if (isPrimaryPointerEvent(event)) accept(suggestion); }}>
            <div className="suggest-label">{parts.map((part, i) => part.match ? <mark key={i}>{part.text}</mark> : part.text)}</div>
            {desc !== null && <span className="suggest-desc">{desc}</span>}
            <div className="suggest-meta">
              <small className="suggest-kind" data-kind={kind}>{kind === "operator" ? "OP" : kind}</small>
            </div>
          </li>;
        })}
      </ul>
      {showEmptyNotice && <p className="suggest-guidance" role="status">No matching suggestions.</p>}
      {error !== "" && <p role="status">{error}</p>}
      {values.length > 0 && <footer className="suggest-foot" aria-hidden="true">
        <span><kbd className="kbd">↑</kbd> <kbd className="kbd">↓</kbd> select</span>
        <span><kbd className="kbd">Ctrl</kbd>+<kbd className="kbd">Space</kbd> reopen</span>
        <span><kbd className="kbd">Esc</kbd> close</span>
        <span className="suggest-enter">Enter → {chosen === NO_SUGGESTION ? "Search" : "Insert"}</span>
      </footer>}
    </div>}
  </div>;
}
