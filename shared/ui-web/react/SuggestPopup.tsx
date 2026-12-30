import { Fragment, type RefObject } from 'react';
import {
  formatEnterAction,
  formatOptionCount,
  highlightMatchParts,
  isPrimaryPointerEvent,
} from '../query-combobox.js';

export type SuggestItemKind = 'field' | 'value' | 'operator' | 'scope';

export interface SuggestItem {
  readonly key: string;
  readonly label: string;
  readonly ariaLabel?: string | undefined;
  readonly description?: string | undefined;
  readonly title?: string | undefined;
  readonly kind: SuggestItemKind;
  readonly scope?: string | undefined;
  readonly disabled?: boolean | undefined;
}

export interface SuggestPopupProps {
  popupRef: RefObject<HTMLDivElement | null>;
  listRef: RefObject<HTMLDivElement | null>;
  className?: string | undefined;
  footerClassName?: string | undefined;
  listId: string;
  listAriaLabel: string;
  optionId(index: number): string;
  headerLabel: string;
  items: readonly SuggestItem[];
  activeIndex: number | null;
  matchNeedle: string;
  busy?: boolean | undefined;
  truncated?: boolean | undefined;
  submitVerb?: string | undefined;
  emptyNotice?: string | undefined;
  errorMessage?: string | undefined;
  onOptionHover(index: number, clientX: number, clientY: number): void;
  onOptionAccept(index: number): void;
  onListMouseLeave?: (() => void) | undefined;
}

/**
 * Shared IntelliSense suggestion popup rendered across React query editors (Chronicle, Haystack, Blabber)
 * using the shared `.query-suggest` CSS anatomy in `shared/ui-web/components.css`.
 */
export function SuggestPopup({
  popupRef,
  listRef,
  className,
  footerClassName,
  listId,
  listAriaLabel,
  optionId,
  headerLabel,
  items,
  activeIndex,
  matchNeedle,
  busy = false,
  truncated = false,
  submitVerb = 'Search',
  emptyNotice,
  errorMessage,
  onOptionHover,
  onOptionAccept,
  onListMouseLeave,
}: SuggestPopupProps) {
  const popupClass = className !== undefined ? `query-suggest ${className}` : 'query-suggest';
  const footClass = footerClassName !== undefined ? `${footerClassName} suggest-foot` : 'suggest-foot';
  return (
    <div className={popupClass} ref={popupRef}>
      <div className="suggest-head">
        <span>{headerLabel}</span>
        <span>{formatOptionCount(items.length, { busy, truncated })}</span>
      </div>
      <div
        className="suggest-list"
        ref={listRef}
        id={listId}
        role="listbox"
        aria-label={listAriaLabel}
        aria-busy={busy}
        onMouseLeave={onListMouseLeave}
      >
        {items.map((item, index) => {
          const parts = highlightMatchParts(item.label, matchNeedle);
          const kindText = item.kind === 'operator' ? 'OP' : item.kind;
          return (
            <div
              key={item.key}
              id={optionId(index)}
              role="option"
              aria-label={item.ariaLabel ?? item.label}
              aria-selected={activeIndex === index}
              aria-disabled={item.disabled === true ? true : undefined}
              title={item.title}
              onMouseDown={(event) => {
                if (isPrimaryPointerEvent(event)) event.preventDefault();
              }}
              onMouseMove={(event) => onOptionHover(index, event.clientX, event.clientY)}
              onClick={(event) => {
                if (isPrimaryPointerEvent(event) && item.disabled !== true) onOptionAccept(index);
              }}
            >
              <div className="suggest-label">
                {parts.map((part, partIndex) =>
                  part.match ? <mark key={partIndex}>{part.text}</mark> : <Fragment key={partIndex}>{part.text}</Fragment>,
                )}
              </div>
              {item.description !== undefined && <span className="suggest-desc">{item.description}</span>}
              <div className="suggest-meta">
                {item.scope !== undefined && (
                  <small className="suggest-kind" data-kind="scope">
                    {item.scope}
                  </small>
                )}
                <small className="suggest-kind" data-kind={item.kind}>
                  {kindText}
                </small>
              </div>
            </div>
          );
        })}
      </div>
      {emptyNotice !== undefined && emptyNotice !== '' && (
        <p className="suggest-guidance" role="status">
          {emptyNotice}
        </p>
      )}
      {errorMessage !== undefined && errorMessage !== '' && <p role="status">{errorMessage}</p>}
      {items.length > 0 && (
        <footer className={footClass} aria-hidden="true">
          <span>
            <kbd className="kbd">↑</kbd> <kbd className="kbd">↓</kbd> select
          </span>
          <span>
            <kbd className="kbd">Tab</kbd> complete
          </span>
          <span>
            <kbd className="kbd">Esc</kbd> close
          </span>
          <span className="suggest-enter">{formatEnterAction(activeIndex !== null, submitVerb)}</span>
        </footer>
      )}
    </div>
  );
}
