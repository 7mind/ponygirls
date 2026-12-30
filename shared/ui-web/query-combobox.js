// Shared query-editor & IntelliSense combobox primitives (shared/ui-web).
// Framework-agnostic, zero dependencies, strict-CSP safe (CSSOM only, no inline style="" attributes).

const UTF8_ENCODER = new TextEncoder();

/** True when `offset` is an integer UTF-16 boundary in `text` that does not split a surrogate pair. */
export function scalarBoundary(text, offset) {
  if (!Number.isInteger(offset) || offset < 0 || offset > text.length) return false;
  const left = text.charCodeAt(offset - 1);
  const right = text.charCodeAt(offset);
  return !(left >= 0xd800 && left <= 0xdbff && right >= 0xdc00 && right <= 0xdfff);
}

/** Counts UTF-8 bytes of `text`, throwing if `text` contains an unpaired UTF-16 surrogate. */
export function scalarUtf8Bytes(text) {
  for (let index = 0; index < text.length; index++) {
    const code = text.charCodeAt(index);
    if (code >= 0xd800 && code <= 0xdbff) {
      const next = text.charCodeAt(++index);
      if (!(next >= 0xdc00 && next <= 0xdfff)) throw new Error('Text contains an unpaired Unicode surrogate.');
    } else if (code >= 0xdc00 && code <= 0xdfff) {
      throw new Error('Text contains an unpaired Unicode surrogate.');
    }
  }
  return UTF8_ENCODER.encode(text).length;
}

/**
 * Unified safe preselection contract for mixed free-text + structured filter bars:
 * auto-preselect ONLY inside a committed value site (after `field:`) or post-field comparison operator site.
 * Never auto-preselect bare words (field names or operators) so pressing Enter submits natural-language queries.
 */
export function preselectedIndex(siteKind, items) {
  if (!Array.isArray(items) || items.length === 0) return null;
  if (siteKind !== 'value' && siteKind !== 'operator-after-field') return null;
  const index = items.findIndex(item => !(item && item.disabled === true));
  return index >= 0 ? index : null;
}

/**
 * Moves the active suggestion index by `delta` (+1 or -1) with wrap-around, skipping disabled options.
 * Handles `current === null` or `current < 0` cleanly (down → first enabled, up → last enabled).
 */
export function moveActiveIndex(current, delta, items) {
  const count = Array.isArray(items) ? items.length : 0;
  if (count === 0) return null;
  const step = delta >= 0 ? 1 : -1;
  const hasCurrent = typeof current === 'number' && Number.isInteger(current) && current >= 0 && current < count;
  let next = hasCurrent ? (current + step + count) % count : (step > 0 ? 0 : count - 1);
  for (let tried = 0; tried < count; tried++) {
    const candidate = items[next];
    if (!(candidate && candidate.disabled === true)) return next;
    next = (next + step + count) % count;
  }
  return null;
}

/**
 * Hover-intent tracker that prevents stationary cursors and scroll-induced `mousemove` events
 * from hijacking keyboard selection or arming `Enter` on plain-text queries.
 */
export function createHoverIntent(thresholdPx = 3) {
  let lastX = null;
  let lastY = null;
  let ignoreNext = false;
  return {
    markProgrammaticScroll() {
      ignoreNext = true;
    },
    reset() {
      lastX = null;
      lastY = null;
      ignoreNext = false;
    },
    shouldActivate(clientX, clientY) {
      if (ignoreNext) {
        ignoreNext = false;
        lastX = clientX;
        lastY = clientY;
        return false;
      }
      if (lastX === null || lastY === null) {
        lastX = clientX;
        lastY = clientY;
        return true;
      }
      const dx = clientX - lastX;
      const dy = clientY - lastY;
      if (Math.hypot(dx, dy) < thresholdPx) return false;
      lastX = clientX;
      lastY = clientY;
      return true;
    },
  };
}

/** Unified IME composition check across React SyntheticEvents and native DOM KeyboardEvents. */
export function isComposingEvent(event, composingFlag = false) {
  return Boolean(
    composingFlag
    || event?.isComposing
    || event?.nativeEvent?.isComposing
    || event?.keyCode === 229
    || event?.nativeEvent?.keyCode === 229,
  );
}

/** Primary pointer guard: allows touch/pen taps and left mouse button only (rejects right/middle click). */
export function isPrimaryPointerEvent(event) {
  if (!event) return false;
  if (typeof event.pointerType === 'string' && event.pointerType !== 'mouse') return true;
  return event.button === 0;
}

/**
 * Two-stage Escape contract:
 * 1. If popup is open → dismiss popup (preserve query).
 * 2. If popup is closed and text exists:
 *    - when `armed` is true (e.g. just dismissed popup, or Escape pressed once already) → clear;
 *    - when `armed` is false → arm (preserving query so a single stray Escape never wipes plain-text search).
 */
export function nextEscapeAction(open, hasText, armed) {
  if (open) return 'dismiss';
  if (!hasText) return 'noop';
  return armed ? 'clear' : 'arm';
}

/**
 * Resolves which suggestion index `Tab` should complete:
 * - If an enabled option is already active (`active !== null`), complete it.
 * - Else if the user has typed a non-empty token prefix (`hasTypedPrefix`), complete the first enabled option.
 * - Otherwise return `null` so `Tab` on an empty/whitespace site moves focus naturally without trapping keyboard navigation.
 */
export function resolveTabAcceptIndex(items, active, hasTypedPrefix) {
  if (!Array.isArray(items) || items.length === 0) return null;
  if (typeof active === 'number' && Number.isInteger(active) && active >= 0 && active < items.length) {
    if (!(items[active] && items[active].disabled === true)) return active;
  }
  if (!hasTypedPrefix) return null;
  const first = items.findIndex(item => !(item && item.disabled === true));
  return first >= 0 ? first : null;
}

/**
 * Unified keyboard dispatcher for query comboboxes across all tools:
 * IME guard, Ctrl+Space manual hints, two-stage Escape, ArrowDown reopen, ArrowUp/Down wrap,
 * Tab completion (never hijacking Shift+Tab or empty-prefix Tab), and safe Enter (insert only when active & fresh).
 */
export function handleComboboxKeydown(event, ctx) {
  if (!event || !ctx) return { handled: false, action: 'noop' };
  if (isComposingEvent(event, Boolean(ctx.composing))) {
    if (event.key === 'Enter') event.preventDefault();
    return { handled: true, action: 'ime' };
  }
  const open = Boolean(ctx.open);
  const fresh = ctx.fresh !== false;
  const items = Array.isArray(ctx.items) ? ctx.items : [];
  const active = typeof ctx.active === 'number' && Number.isInteger(ctx.active) && ctx.active >= 0 && ctx.active < items.length
    ? ctx.active
    : null;

  if (event.key === ' ' && event.ctrlKey && !event.altKey && !event.metaKey) {
    event.preventDefault();
    ctx.onManualOpen?.();
    return { handled: true, action: 'manual-open' };
  }
  if (event.key === 'Escape') {
    const action = nextEscapeAction(open, Boolean(ctx.hasText), Boolean(ctx.escapeArmed));
    if (action === 'dismiss') {
      event.preventDefault();
      event.stopPropagation?.();
      ctx.onDismiss?.();
      return { handled: true, action: 'dismiss' };
    }
    if (action === 'clear') {
      event.preventDefault();
      event.stopPropagation?.();
      ctx.onClear?.();
      return { handled: true, action: 'clear' };
    }
    if (action === 'arm') {
      event.preventDefault();
      event.stopPropagation?.();
      ctx.onArmEscape?.();
      return { handled: true, action: 'arm' };
    }
    return { handled: false, action: 'noop' };
  }
  if (!open && event.key === 'ArrowDown' && ctx.canReopenOnArrowDown) {
    event.preventDefault();
    ctx.onManualOpen?.();
    return { handled: true, action: 'reopen' };
  }
  if (open && (event.key === 'ArrowDown' || event.key === 'ArrowUp')) {
    event.preventDefault();
    if (fresh && items.length > 0) {
      const next = moveActiveIndex(active, event.key === 'ArrowDown' ? 1 : -1, items);
      ctx.onMove?.(next);
    }
    return { handled: true, action: 'move' };
  }
  if (event.key === 'Tab') {
    if (!event.shiftKey && !event.ctrlKey && !event.metaKey && !event.altKey && open && fresh) {
      const idx = resolveTabAcceptIndex(items, active, Boolean(ctx.hasTypedPrefix));
      if (idx !== null) {
        event.preventDefault();
        ctx.onAccept?.(idx);
        return { handled: true, action: 'tab-accept' };
      }
    }
    ctx.onDismiss?.();
    return { handled: false, action: 'tab-leave' };
  }
  if (event.key === 'Enter') {
    if (open && fresh && active !== null && !(items[active] && items[active].disabled === true)) {
      event.preventDefault();
      ctx.onAccept?.(active);
      return { handled: true, action: 'enter-accept' };
    }
    ctx.onDismiss?.();
    return { handled: false, action: 'enter-submit' };
  }
  return { handled: false, action: 'noop' };
}

/** Formats the right-aligned option count in `.suggest-head`. */
export function formatOptionCount(count, { busy = false, truncated = false } = {}) {
  if (busy) return 'Updating…';
  return `${count} ${count === 1 ? 'option' : 'options'}${truncated ? '+' : ''}`;
}

/** Formats the right-aligned Enter legend in `.suggest-foot`. */
export function formatEnterAction(hasActive, submitVerb = 'Search') {
  return hasActive ? 'Enter → Insert' : `Enter → ${submitVerb}`;
}

/**
 * Splits `label` into segments `{ text, match }` highlighting the first case-insensitive match of `query`
 * (preferring prefix match when present). Safe for DOM text nodes / React JSX with zero HTML injection.
 */
export function highlightMatchParts(label, query) {
  const source = String(label ?? '');
  const needle = String(query ?? '');
  if (needle.length === 0) return [{ text: source, match: false }];
  const lower = source.toLowerCase();
  const q = needle.toLowerCase();
  const idx = lower.startsWith(q) ? 0 : lower.indexOf(q);
  if (idx < 0) return [{ text: source, match: false }];
  const parts = [];
  if (idx > 0) parts.push({ text: source.slice(0, idx), match: false });
  parts.push({ text: source.slice(idx, idx + needle.length), match: true });
  if (idx + needle.length < source.length) parts.push({ text: source.slice(idx + needle.length), match: false });
  return parts;
}

/** Safely scrolls option `index` inside a listbox element into view without disturbing outer scrollbars unnecessarily. */
export function scrollOptionIntoView(listEl, index) {
  if (!listEl || typeof index !== 'number' || index < 0) return;
  const options = listEl.querySelectorAll('[role="option"]');
  const target = options[index];
  if (target && typeof target.scrollIntoView === 'function') {
    target.scrollIntoView({ block: 'nearest' });
  }
}

const MIRRORS = new WeakMap();

function getMirror(doc) {
  let mirror = MIRRORS.get(doc);
  if (mirror && mirror.isConnected) return mirror;
  mirror = doc.createElement('span');
  mirror.setAttribute('aria-hidden', 'true');
  mirror.style.setProperty('position', 'fixed');
  mirror.style.setProperty('top', '-9999px');
  mirror.style.setProperty('left', '-9999px');
  mirror.style.setProperty('visibility', 'hidden');
  mirror.style.setProperty('white-space', 'pre');
  mirror.style.setProperty('pointer-events', 'none');
  doc.body.appendChild(mirror);
  MIRRORS.set(doc, mirror);
  return mirror;
}

/**
 * Anchors a `.query-suggest` popup horizontally near the active token's start inside `inputEl`,
 * clamped cleanly within `containerEl` so the popup never overflows the bar or viewport.
 * Uses CSSOM `--anchor-x` (strict CSP safe).
 */
export function measureCaretAnchor(inputEl, containerEl, popupEl, tokenStartUtf16, maxWidth = 440) {
  if (!inputEl || !containerEl || !popupEl) return 0;
  const doc = inputEl.ownerDocument;
  const view = doc?.defaultView;
  if (!doc || !view || !doc.body) return 0;
  const mirror = getMirror(doc);
  const style = view.getComputedStyle(inputEl);
  mirror.style.setProperty('font-family', style.fontFamily);
  mirror.style.setProperty('font-size', style.fontSize);
  mirror.style.setProperty('font-weight', style.fontWeight);
  mirror.style.setProperty('letter-spacing', style.letterSpacing);
  const safeStart = Math.max(0, Math.min(tokenStartUtf16, inputEl.value.length));
  mirror.textContent = inputEl.value.slice(0, safeStart);

  const inputRect = inputEl.getBoundingClientRect();
  const containerRect = containerEl.getBoundingClientRect();
  const zoom = containerEl.clientWidth > 0 ? (containerRect.width / containerEl.clientWidth) : 1;
  const containerWidth = containerEl.clientWidth || containerRect.width || maxWidth;
  const paddingLeft = Number.parseFloat(style.paddingLeft) || 0;
  const textWidth = mirror.getBoundingClientRect().width / zoom;
  const relativeX = (inputRect.left - containerRect.left) / zoom + paddingLeft + textWidth - (inputEl.scrollLeft || 0);
  const popupWidth = Math.min(maxWidth, containerWidth);
  const maxLeft = Math.max(0, containerWidth - popupWidth);
  const clamped = Math.round(Math.max(0, Math.min(relativeX, maxLeft)));
  popupEl.style.setProperty('--anchor-x', `${clamped}px`);
  return clamped;
}

/**
 * Computes available viewport height below vs above `anchorEl`, flips `popupEl` above when needed,
 * and sets `--suggest-max-h` via CSSOM so the listbox always scrolls inside the viewport.
 */
export function positionPopupVertical(popupEl, anchorEl, { maxHeight = 248, gap = 4, margin = 12 } = {}) {
  if (!popupEl || !anchorEl) return 'below';
  const view = anchorEl.ownerDocument?.defaultView;
  if (!view) return 'below';
  const rect = anchorEl.getBoundingClientRect();
  const zoom = anchorEl.clientWidth > 0 ? (rect.width / anchorEl.clientWidth) : 1;
  const viewHeight = view.innerHeight / zoom;
  const headEl = popupEl.querySelector('.suggest-head');
  const footEl = popupEl.querySelector('footer, .suggest-foot');
  const chromeHeight = (headEl ? headEl.getBoundingClientRect().height / zoom : 0)
    + (footEl ? footEl.getBoundingClientRect().height / zoom : 0);
  const spaceBelow = Math.max(0, viewHeight - (rect.bottom / zoom) - gap - margin);
  const spaceAbove = Math.max(0, (rect.top / zoom) - gap - margin);
  const flipAbove = spaceBelow < 160 + chromeHeight && spaceAbove > spaceBelow;
  const space = flipAbove ? spaceAbove : spaceBelow;
  const available = Math.max(100, Math.min(maxHeight, Math.floor(space - chromeHeight)));
  popupEl.style.setProperty('--suggest-max-h', `${available}px`);
  if (flipAbove) popupEl.setAttribute('data-placement', 'above');
  else popupEl.removeAttribute('data-placement');
  return flipAbove ? 'above' : 'below';
}
