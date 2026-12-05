import { useEffect, useId, useLayoutEffect, useRef, useState, type KeyboardEvent, type ReactNode, type RefObject } from "react";
import { api, AuthError } from "./api";
import { UiIcon } from "./Masthead";
import { completionEdit, completionRange, directiveValues, NO_SUGGESTION, suggestionDetail, suggestionList, withDirectivePrefix } from "./query-edit";

/** The suggestions last received: `state` numbers the state of the input they answer, `start` and `end` are its token. */
interface Completion { state: number; start: number; end: number; values: string[] }
const COMPLETION_DELAY_MS = 180;
const COMPLETION_LIMIT = 20;

/**
 * The query bar of a list's view bar: the expression input with completions, Clear, the draft hint and the
 * submit control (`children`). `inputRef` lets the filter shortcuts edit the draft and return focus here.
 */
export function QueryInput({ value, draft, inputRef, onChange, onAuthLost, onCompositionChange, children }: {
  value: string; draft: boolean; inputRef: RefObject<HTMLInputElement | null>; onChange: (value: string) => void; onAuthLost: () => void;
  onCompositionChange: (value: boolean) => void; children: ReactNode;
}) {
  const id = useId();
  const input = inputRef;
  const list = useRef<HTMLUListElement | null>(null);
  const pendingCaret = useRef<number | null>(null);
  const busy = useRef(false);
  const serial = useRef(0);
  const pump = useRef<() => void>(() => {});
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
  // Numbers the states of the input: suggestions, and a choice among them, belong to the state they were requested in.
  // A text typed and deleted again is a new state.
  const states = useRef(0);
  if (current.current !== stamp) { current.current = stamp; states.current++; }
  const state = states.current;
  // Where suggestions are offered: a focused input, not dismissed or composing, with the caret in a completable token.
  const range = focused && !dismissed && !composing ? completionRange(value, caret, caret) : null;
  // The list does not go while the reader types: the suggestions of an earlier state stay until the answer for this one
  // replaces them. Until then none of them is active, and none can be inserted.
  const fresh = completion !== null && completion.state === state;
  const values = completion === null ? [] : completion.values;
  const chosen = fresh ? active : NO_SUGGESTION;
  const expanded = range !== null && (values.length > 0 || error !== "");

  useEffect(() => {
    const token = ++serial.current;
    let ready = false, mounted = true;
    setError("");
    if (range === null) setCompletion(null);
    const offer = (suggestions: readonly string[]) => {
      if (range === null) return;
      const list = suggestionList(value, range, suggestions, COMPLETION_LIMIT);
      setCompletion({ state, start: range.start, end: range.end, values: list.values }); setActive(list.preselected);
    };
    pump.current = () => {
      if (!mounted || !ready || current.current !== stamp || range === null) return;
      // The mode directive is completed here: the server's completion does not know it.
      const modes = directiveValues(range.fragment);
      if (modes !== null) { ready = false; offer(modes); return; }
      if (busy.current) return;
      busy.current = true; ready = false;
      void api.complete(range.fragment, range.fragment.length).then((result) => {
        if (!mounted || serial.current !== token || current.current !== stamp) return;
        offer(withDirectivePrefix(range.fragment, result.suggestions));
      }).catch((err: unknown) => {
        if (err instanceof AuthError) { onAuthLost(); return; }
        if (!mounted || serial.current !== token || current.current !== stamp) return;
        setCompletion(null); setError("Query suggestions unavailable.");
      }).finally(() => { busy.current = false; pump.current(); });
    };
    const timer = window.setTimeout(() => { ready = true; pump.current(); }, COMPLETION_DELAY_MS);
    return () => { mounted = false; window.clearTimeout(timer); };
  }, [stamp, value, caret, focused, dismissed, composing, request, onAuthLost]);

  useLayoutEffect(() => {
    if (pendingCaret.current === null || input.current === null) return;
    input.current.focus();
    input.current.setSelectionRange(pendingCaret.current, pendingCaret.current);
    setCaret(pendingCaret.current); pendingCaret.current = null;
  }, [value]);

  useEffect(() => {
    if (!expanded || chosen === NO_SUGGESTION || list.current === null) return;
    list.current.children.item(chosen)?.scrollIntoView({ block: "nearest" });
  }, [chosen, expanded]);

  useEffect(() => {
    function focusSearch(event: globalThis.KeyboardEvent) {
      if (!(event.ctrlKey || event.metaKey) || event.key.toLowerCase() !== "k" || event.altKey) return;
      const target = event.target as HTMLElement | null;
      if (document.querySelector('dialog[open], [role="dialog"], [aria-modal="true"]') || target?.closest('dialog[open], [role="dialog"], [aria-modal="true"]')) return;
      // A list kept mounted under a record or the account page is hidden: the shortcut is not its own.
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
    setCompletion(null); setDismissed(!continueHints);
    onChange(next);
    input.current?.focus(); input.current?.setSelectionRange(position, position);
    setCaret(position);
  }

  function accept(suggestion: string) {
    if (completion === null || !fresh) return;
    const next = completionEdit(value, completion, suggestion);
    if (next === null) return;
    edit(next.query, next.caret, suggestion.endsWith(":") || /^(AND|OR|NOT)$/i.test(suggestion));
  }

  function clear() { setComposing(false); onCompositionChange(false); edit("", 0, false); }

  function keydown(event: KeyboardEvent<HTMLInputElement>) {
    if (event.nativeEvent.isComposing || event.keyCode === 229 || composing) {
      if (event.key === "Enter") event.preventDefault();
      return;
    }
    if (event.key === "Escape") {
      if (expanded) { event.preventDefault(); event.stopPropagation(); setDismissed(true); setCompletion(null); }
      else if (value !== "") { event.preventDefault(); event.stopPropagation(); clear(); }
    } else if (event.key === " " && event.ctrlKey) {
      event.preventDefault(); locate(event.currentTarget); setRequest((current) => current + 1);
    } else if ((event.key === "ArrowDown" || event.key === "ArrowUp") && values.length > 0 && expanded) {
      event.preventDefault();
      const down = event.key === "ArrowDown";
      // From no suggestion, down enters the list at its top and up at its bottom.
      if (fresh) setActive(chosen === NO_SUGGESTION ? (down ? 0 : values.length - 1) : (chosen + (down ? 1 : values.length - 1)) % values.length);
    } else if (event.key === "Enter" && expanded && chosen !== NO_SUGGESTION) {
      event.preventDefault(); accept(values[chosen]!);
    } else if (event.key === "Enter" || event.key === "Tab") {
      // Enter with no suggestion chosen is the form's: it applies the expression as typed. The suggestions close.
      setDismissed(true);
    }
  }

  return <div className="querybar">
    <UiIcon name="search" />
    <input id={`${id}-input`} ref={input} role="combobox" aria-label="Query" aria-autocomplete="list" aria-expanded={expanded}
      aria-controls={expanded ? `${id}-options` : undefined} aria-activedescendant={expanded && chosen !== NO_SUGGESTION ? `${id}-option-${chosen}` : undefined}
      placeholder="Search text or type:todo" maxLength={4096} value={value} autoComplete="off" spellCheck={false}
      onChange={(event) => { locate(event.currentTarget); onChange(event.currentTarget.value); }}
      onFocus={(event) => { setFocused(true); locate(event.currentTarget); }} onClick={(event) => locate(event.currentTarget)}
      onSelect={(event) => { const element = event.currentTarget; setCaret(element.selectionStart === element.selectionEnd ? element.selectionStart ?? -1 : -1); }}
      onBlur={() => { setFocused(false); setDismissed(true); }} onKeyDown={keydown}
      onCompositionStart={() => { setComposing(true); onCompositionChange(true); setCompletion(null); }}
      onCompositionEnd={(event) => { setComposing(false); onCompositionChange(false); locate(event.currentTarget); }} />
    <button type="button" className="btn btn-ghost btn-icon btn-sm query-clear" aria-label="Clear search expression" title="Clear query · Escape after dismissing suggestions"
      disabled={value === ""} onMouseDown={(event) => event.preventDefault()} onClick={clear}><UiIcon name="x" /></button>
    {draft && <span className="query-draft" role="status">Draft · press Enter to apply</span>}
    {!draft && <span className="kbd hide-md" aria-hidden="true">Ctrl K</span>}
    {children}
    {expanded && <div className="query-suggest">
      <ul ref={list} id={`${id}-options`} role="listbox" aria-label="Query suggestions" aria-busy={completion !== null && !fresh}>
        {values.map((suggestion, index) => {
          const detail = suggestionDetail(suggestion);
          return <li key={`${index}:${suggestion}`} id={`${id}-option-${index}`} role="option"
            aria-selected={chosen === index} onMouseDown={(event) => event.preventDefault()}
            onMouseMove={() => { if (fresh) setActive(index); }} onClick={() => accept(suggestion)}>{suggestion}{detail !== null && <span>{detail}</span>}</li>;
        })}
      </ul>
      {error !== "" && <p role="status">{error}</p>}
      {values.length > 0 && <footer aria-hidden="true"><span><span className="kbd">↑</span> <span className="kbd">↓</span> select</span>
        <span><span className="kbd">Enter</span> {chosen === NO_SUGGESTION ? "search" : "insert"}</span><span><span className="kbd">Tab</span> next field</span><span><span className="kbd">Esc</span> dismiss</span></footer>}
    </div>}
  </div>;
}
