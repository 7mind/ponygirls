import { useEffect, useId, useRef, type ReactNode } from 'react';
import { UiIcon } from './UiIcon.tsx';

export interface ConfirmDialogProps {
  title: string;
  confirmLabel: string;
  /** Label for the cancelling button when "Cancel" would be ambiguous. Defaults to "Cancel". */
  cancelLabel?: string | undefined;
  /** Wider dialog layout (for form-like confirmations). */
  wide?: boolean | undefined;
  /** Whether to render the top-right close icon button. Defaults to true. */
  showClose?: boolean | undefined;
  danger: boolean;
  /** Disables only the confirming button (e.g. validation not yet met). */
  confirmDisabled?: boolean | undefined;
  /** Disables all controls and blocks Escape while the confirmed action is running. */
  busy?: boolean | undefined;
  onConfirm: () => void;
  onCancel: () => void;
  children: ReactNode;
}

/**
 * In-app confirmation modal (`<dialog>`): Cancel focused by default, named confirming button,
 * Escape / Close / Cancel invoke `onCancel`, and focus returns to the opening element on unmount.
 */
export function ConfirmDialog({
  title,
  confirmLabel,
  cancelLabel,
  wide = false,
  showClose = true,
  danger,
  confirmDisabled = false,
  busy = false,
  onConfirm,
  onCancel,
  children,
}: ConfirmDialogProps) {
  const dialog = useRef<HTMLDialogElement>(null);
  const cancel = useRef<HTMLButtonElement>(null);
  const titleId = useId();
  useEffect(() => {
    const element = dialog.current;
    const initial = cancel.current;
    if (element === null || initial === null) throw new Error('Confirmation dialog was not mounted');
    const opener = document.activeElement;
    element.showModal();
    initial.focus();
    return () => {
      element.close();
      if (opener instanceof HTMLElement && opener.isConnected) opener.focus({ preventScroll: true });
    };
  }, []);
  return (
    <dialog
      ref={dialog}
      className={wide ? 'dialog dialog-wide' : 'dialog'}
      aria-labelledby={titleId}
      onCancel={(event) => {
        event.preventDefault();
        if (!busy) onCancel();
      }}
    >
      <div className="dialog-head">
        <h2 id={titleId}>{title}</h2>
        {showClose && (
          <button type="button" className="btn btn-ghost btn-icon" aria-label="Close" disabled={busy} onClick={onCancel}>
            <UiIcon name="x" />
          </button>
        )}
      </div>
      <div className="dialog-body">{children}</div>
      <div className="dialog-foot">
        <button type="button" ref={cancel} className="btn" disabled={busy} onClick={onCancel}>
          {cancelLabel ?? 'Cancel'}
        </button>
        <button type="button" className={danger ? 'btn btn-danger' : 'btn btn-primary'} disabled={busy || confirmDisabled} onClick={onConfirm}>
          {confirmLabel}
        </button>
      </div>
    </dialog>
  );
}
