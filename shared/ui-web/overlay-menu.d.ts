export const DEFAULT_MENU_SELECTOR: string;
export function visibleMenuItems(container: Element | null, selector?: string): HTMLElement[];
export function focusFirstMenuItem(container: Element | null, selector?: string): HTMLElement | null;
export function focusLastMenuItem(container: Element | null, selector?: string): HTMLElement | null;
export function handleMenuKeydown(
  event: KeyboardEvent | { key: string; preventDefault(): void; stopPropagation(): void },
  container: Element | null,
  options?: { selector?: string; onClose?: () => void; returnFocusTo?: HTMLElement | null },
): boolean;
export function clampAnchoredPanel(
  panelEl: HTMLElement | null,
  anchorEl: HTMLElement | null,
  options?: { margin?: number },
): void;
export function bindOutsideDismiss(
  roots: Element | null | readonly (Element | null)[],
  onDismiss: (reason: 'pointer' | 'focus' | 'escape') => void,
  options?: { doc?: Document },
): () => void;
