declare module "ui-web/query-combobox.js" {
  export function scalarBoundary(text: string, offset: number): boolean;
  export function scalarUtf8Bytes(text: string): number;
  export function preselectedIndex<T>(siteKind: string, items: readonly T[]): number | null;
  export function moveActiveIndex<T>(current: number | null, delta: number, items: readonly T[]): number | null;
  export interface HoverIntent {
    markProgrammaticScroll(): void;
    reset(): void;
    shouldActivate(clientX: number, clientY: number): boolean;
  }
  export function createHoverIntent(thresholdPx?: number): HoverIntent;
  export function isComposingEvent(event: { isComposing?: boolean; keyCode?: number; nativeEvent?: { isComposing?: boolean; keyCode?: number } } | null | undefined, composingFlag?: boolean): boolean;
  export function isPrimaryPointerEvent(event: { pointerType?: string; button?: number } | null | undefined): boolean;
  export function nextEscapeAction(open: boolean, hasText: boolean, armed: boolean): "dismiss" | "clear" | "arm" | "noop";
  export function resolveTabAcceptIndex<T>(items: readonly T[], active: number | null, hasTypedPrefix: boolean): number | null;
  export interface ComboboxKeydownContext<T> {
    composing?: boolean;
    open: boolean;
    fresh?: boolean;
    items: readonly T[];
    active: number | null;
    hasTypedPrefix: boolean;
    hasText: boolean;
    escapeArmed: boolean;
    canReopenOnArrowDown?: boolean;
    onMove?: (index: number | null) => void;
    onAccept?: (index: number) => void;
    onDismiss?: () => void;
    onClear?: () => void;
    onArmEscape?: () => void;
    onManualOpen?: () => void;
  }
  export function handleComboboxKeydown<T>(
    event: { key: string; ctrlKey?: boolean; shiftKey?: boolean; metaKey?: boolean; altKey?: boolean; isComposing?: boolean; keyCode?: number; nativeEvent?: { isComposing?: boolean; keyCode?: number }; preventDefault(): void; stopPropagation?(): void },
    ctx: ComboboxKeydownContext<T>,
  ): { handled: boolean; action: string };
  export function formatOptionCount(count: number, options?: { busy?: boolean; truncated?: boolean }): string;
  export function formatEnterAction(hasActive: boolean, submitVerb?: string): string;
  export interface HighlightPart { text: string; match: boolean; }
  export function highlightMatchParts(label: string, query: string): HighlightPart[];
  export function scrollOptionIntoView(listEl: Element | null, index: number | null): void;
  export function measureCaretAnchor(inputEl: HTMLInputElement | null, containerEl: HTMLElement | null, popupEl: HTMLElement | null, tokenStartUtf16: number, maxWidth?: number): number;
  export function positionPopupVertical(popupEl: HTMLElement | null, anchorEl: HTMLElement | null, options?: { maxHeight?: number; gap?: number; margin?: number }): "above" | "below";
}

declare module "ui-web/overlay-menu.js" {
  export const DEFAULT_MENU_SELECTOR: string;
  export function visibleMenuItems(container: Element | null, selector?: string): HTMLElement[];
  export function focusFirstMenuItem(container: Element | null, selector?: string): HTMLElement | null;
  export function focusLastMenuItem(container: Element | null, selector?: string): HTMLElement | null;
  export function handleMenuKeydown(event: KeyboardEvent | { key: string; preventDefault(): void; stopPropagation(): void }, container: Element | null, options?: { selector?: string; onClose?: () => void; returnFocusTo?: HTMLElement | null }): boolean;
  export function clampAnchoredPanel(panelEl: HTMLElement | null, anchorEl: HTMLElement | null, options?: { margin?: number }): void;
  export function bindOutsideDismiss(roots: Element | null | readonly (Element | null)[], onDismiss: (reason: "pointer" | "focus" | "escape") => void, options?: { doc?: Document }): () => void;
}
