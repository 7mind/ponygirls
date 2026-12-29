// Adapted from Haystack (haystack/web/src/overlay.ts): one anchored menu or popover and its keyboard rules.
import { useCallback, useEffect, useRef, useState, type KeyboardEvent, type RefObject } from "react";
import { clampAnchoredPanel, focusFirstMenuItem, handleMenuKeydown } from "ui-web/overlay-menu.js";

export interface Overlay {
  readonly open: boolean;
  readonly anchor: RefObject<HTMLDivElement | null>;
  readonly trigger: RefObject<HTMLButtonElement | null>;
  toggle(): void;
  /** Opens from elsewhere on the page and moves focus to the trigger, so that Escape and Tab work as after a click on it. */
  show(): void;
  /** Closes; `restoreFocus` returns focus to the trigger (Escape, an activated item). */
  close(restoreFocus: boolean): void;
}

/** One anchored menu or popover: a pointer press or focus outside the anchor, Escape and navigation close it. */
export function useOverlay(): Overlay {
  const [open, setOpen] = useState(false);
  const anchor = useRef<HTMLDivElement | null>(null);
  const trigger = useRef<HTMLButtonElement | null>(null);
  const close = useCallback((restoreFocus: boolean) => {
    setOpen(false);
    if (restoreFocus && trigger.current !== null) trigger.current.focus();
  }, []);
  useEffect(() => {
    if (!open) return;
    const outside = (target: EventTarget | null) => !(target instanceof Node) || anchor.current === null || !anchor.current.contains(target);
    const pointer = (event: PointerEvent) => { if (outside(event.target)) close(false); };
    const focus = (event: FocusEvent) => { if (event.target !== null && outside(event.target)) close(false); };
    const key = (event: globalThis.KeyboardEvent) => { if (event.key === "Escape") { event.preventDefault(); close(true); } };
    const navigated = () => close(false);
    window.addEventListener("hashchange", navigated);
    document.addEventListener("pointerdown", pointer);
    document.addEventListener("focusin", focus);
    document.addEventListener("keydown", key);
    return () => {
      window.removeEventListener("hashchange", navigated);
      document.removeEventListener("pointerdown", pointer);
      document.removeEventListener("focusin", focus);
      document.removeEventListener("keydown", key);
    };
  }, [open, close]);
  const show = useCallback(() => {
    if (trigger.current === null) throw new Error("Overlay.show requires its trigger in the document");
    setOpen(true);
    trigger.current.focus();
  }, []);
  return { open, anchor, trigger, toggle: () => setOpen((value) => !value), show, close };
}

/** Moves focus between the items of an open `role="menu"` with the arrow, Home and End keys. */
export function menuKeys(event: KeyboardEvent<HTMLElement>): void {
  if (event.key === "Escape" || event.key === "Tab") return;
  handleMenuKeydown(event, event.currentTarget);
}

/** Clamps and focuses the checked item of a radio menu that just opened, else its first visible item. */
export function focusMenu(menu: HTMLElement | null): void {
  if (menu === null) return;
  const anchor = menu.closest<HTMLElement>(".anchor");
  if (anchor !== null) clampAnchoredPanel(menu, anchor);
  const target = menu.querySelector<HTMLElement>('[role="menuitemradio"][aria-checked="true"]');
  if (target !== null) target.focus();
  else focusFirstMenuItem(menu);
}
