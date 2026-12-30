import type { ReactNode } from 'react';
import { ConfirmDialog as SharedConfirmDialog } from 'ui-web/react/ConfirmDialog.tsx';

/**
 * In-app confirmation (spec §1.8, §8 item 7): thin Chronicle signature wrapper over `ui-web/react/ConfirmDialog.tsx`.
 */
export function ConfirmDialog({ title, wide, confirmLabel, danger, confirmDisabled, onConfirm, onCancel, children }: {
  title: string; /** A form-like confirmation (wider, with a close button). */ wide: boolean; confirmLabel: string; danger: boolean; confirmDisabled: boolean; onConfirm: () => void; onCancel: () => void; children: ReactNode;
}) {
  return (
    <SharedConfirmDialog
      title={title}
      wide={wide}
      showClose={wide}
      confirmLabel={confirmLabel}
      danger={danger}
      confirmDisabled={confirmDisabled}
      onConfirm={onConfirm}
      onCancel={onCancel}
    >
      {children}
    </SharedConfirmDialog>
  );
}
