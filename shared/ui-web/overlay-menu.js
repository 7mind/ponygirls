// Shared overlay, menu, and anchored popover helpers (shared/ui-web).
// Framework-agnostic, zero dependencies, strict-CSP safe.

export const DEFAULT_MENU_SELECTOR = '[role="menuitem"], [role="menuitemradio"], [role="menuitemcheckbox"]';

/**
 * Returns only genuinely interactive, visible menu items inside `container`
 * (skips `[hidden]`, disabled buttons, `aria-disabled="true"`, `display: none`, `visibility: hidden`).
 */
export function visibleMenuItems(container, selector = DEFAULT_MENU_SELECTOR) {
  if (!container) return [];
  const view = container.ownerDocument?.defaultView;
  return [...container.querySelectorAll(selector)].filter(el => {
    if (el.hidden || el.disabled) return false;
    if (typeof el.closest === 'function' && el.closest('[hidden]') !== null) return false;
    if (view && typeof view.getComputedStyle === 'function') {
      const style = view.getComputedStyle(el);
      if (style.display === 'none' || style.visibility === 'hidden') return false;
    }
    return true;
  });
}

export function focusFirstMenuItem(container, selector = DEFAULT_MENU_SELECTOR) {
  const items = visibleMenuItems(container, selector);
  if (items.length > 0 && typeof items[0].focus === 'function') items[0].focus();
  return items[0] ?? null;
}

export function focusLastMenuItem(container, selector = DEFAULT_MENU_SELECTOR) {
  const items = visibleMenuItems(container, selector);
  const last = items[items.length - 1] ?? null;
  if (last && typeof last.focus === 'function') last.focus();
  return last;
}

/**
 * Standard WAI-ARIA menu keyboard handler: ArrowDown, ArrowUp, Home, End, Escape, Tab.
 * Returns true if the event was handled.
 */
export function handleMenuKeydown(event, container, { selector = DEFAULT_MENU_SELECTOR, onClose, returnFocusTo } = {}) {
  if (!container) return false;
  if (event.key === 'Escape') {
    event.preventDefault();
    event.stopPropagation();
    if (typeof onClose === 'function') onClose();
    if (returnFocusTo && typeof returnFocusTo.focus === 'function') returnFocusTo.focus();
    return true;
  }
  if (event.key === 'Tab') {
    if (typeof onClose === 'function') onClose();
    return false;
  }
  if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) return false;
  const items = visibleMenuItems(container, selector);
  if (items.length === 0) return false;
  event.preventDefault();
  const active = container.ownerDocument?.activeElement;
  const index = items.indexOf(active);
  let target = items[0];
  if (event.key === 'Home') target = items[0];
  else if (event.key === 'End') target = items[items.length - 1];
  else if (event.key === 'ArrowDown') target = items[index < 0 ? 0 : (index + 1) % items.length];
  else if (event.key === 'ArrowUp') target = items[index < 0 ? items.length - 1 : (index - 1 + items.length) % items.length];
  if (target && typeof target.focus === 'function') target.focus();
  return true;
}

/**
 * Clamps an anchored `.menu` or `.popover` inside the viewport vertically (flipping `data-placement="above"`)
 * and horizontally (switching `data-align="start"` when right-aligned clips past the left edge).
 */
export function clampAnchoredPanel(panelEl, anchorEl, { margin = 12 } = {}) {
  if (!panelEl || !anchorEl) return;
  const view = anchorEl.ownerDocument?.defaultView;
  if (!view) return;
  panelEl.removeAttribute('data-placement');
  const anchorRect = anchorEl.getBoundingClientRect();
  const panelRect = panelEl.getBoundingClientRect();

  const spaceBelow = view.innerHeight - anchorRect.bottom - margin;
  const spaceAbove = anchorRect.top - margin;
  if (panelRect.height > spaceBelow && spaceAbove > spaceBelow) {
    panelEl.setAttribute('data-placement', 'above');
  }

  // Horizontal clamp: only flip alignment if the panel actually overflows the viewport and flipping fits better.
  const refreshed = panelEl.getBoundingClientRect();
  if (refreshed.left < 0 && anchorRect.left + refreshed.width <= view.innerWidth) {
    panelEl.setAttribute('data-align', 'start');
  } else if (refreshed.right > view.innerWidth + 1 && panelEl.getAttribute('data-align') === 'start' && anchorRect.right >= refreshed.width) {
    panelEl.removeAttribute('data-align');
  }
}

/**
 * Dismisses an overlay when pointerdown/focusin occurs outside `roots`, or on Escape.
 * Returns a cleanup function.
 */
export function bindOutsideDismiss(roots, onDismiss, { doc = globalThis.document } = {}) {
  if (!doc || typeof onDismiss !== 'function') return () => {};
  const list = (Array.isArray(roots) ? roots : [roots]).filter(Boolean);
  const inside = target => target instanceof Node && list.some(el => el.contains(target));

  const onPointerDown = event => {
    if (!inside(event.target)) onDismiss('pointer');
  };
  const onFocusIn = event => {
    if (!inside(event.target)) onDismiss('focus');
  };
  const onKeyDown = event => {
    if (event.key === 'Escape') {
      event.preventDefault();
      event.stopPropagation();
      onDismiss('escape');
    }
  };
  doc.addEventListener('pointerdown', onPointerDown, true);
  doc.addEventListener('focusin', onFocusIn, true);
  doc.addEventListener('keydown', onKeyDown, true);
  return () => {
    doc.removeEventListener('pointerdown', onPointerDown, true);
    doc.removeEventListener('focusin', onFocusIn, true);
    doc.removeEventListener('keydown', onKeyDown, true);
  };
}
