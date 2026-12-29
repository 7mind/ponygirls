export declare const DEFAULT_MENU_SELECTOR: string;
export declare function visibleMenuItems(container: Element | null, selector?: string): HTMLElement[];
export declare function focusFirstMenuItem(container: Element | null, selector?: string): HTMLElement | null;
export declare function focusLastMenuItem(container: Element | null, selector?: string): HTMLElement | null;
export declare function handleMenuKeydown(
  event: KeyboardEvent,
  container: Element | null,
  options?: { selector?: string; onClose?: () => void; returnFocusTo?: HTMLElement | null },
): boolean;
export declare function clampAnchoredPanel(panelEl: HTMLElement | null, anchorEl: HTMLElement | null, options?: { margin?: number }): void;
export declare function bindOutsideDismiss(
  roots: Element | null | readonly (Element | null)[],
  onDismiss: (reason: 'pointer' | 'focus' | 'escape') => void,
  options?: { doc?: Document },
): () => void;
