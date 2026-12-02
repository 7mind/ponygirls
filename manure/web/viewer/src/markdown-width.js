const STORAGE_KEY = 'ui.manure.viewer-width';
const DEFAULT_WIDTH = 'fixed';
const NARROW_VIEWPORT = '(max-width: 720px)';

export function markdownWidth(control, preview, report) {
  const trigger = control.querySelector('button');
  const menu = control.querySelector('[role="menu"]');
  const items = [...menu.querySelectorAll('button')];
  const narrow = matchMedia(NARROW_VIEWPORT);
  let saved = null;
  try { saved = localStorage.getItem(STORAGE_KEY); }
  catch { /* Without storage, start at the default reading width. */ }
  let active = items.find(item => item.dataset.width === saved) ?? items.find(item => item.dataset.width === DEFAULT_WIDTH);
  let rendered = false;

  function open(item) {
    menu.hidden = false;
    trigger.setAttribute('aria-expanded', 'true');
    item.focus();
  }
  function close(refocus) {
    if (menu.hidden) return;
    menu.hidden = true;
    trigger.setAttribute('aria-expanded', 'false');
    if (refocus) trigger.focus();
  }
  function layout() {
    control.hidden = !rendered || narrow.matches;
    if (control.hidden) close(false);
    preview.dataset.width = narrow.matches ? DEFAULT_WIDTH : active.dataset.width;
    for (const item of items) item.setAttribute('aria-checked', String(item === active));
  }

  trigger.addEventListener('click', () => { if (menu.hidden) open(active); else close(true); });
  for (const item of items) item.addEventListener('click', () => {
    active = item;
    layout();
    close(true);
    try { localStorage.setItem(STORAGE_KEY, item.dataset.width); }
    catch { report('The width changed for this page only. The browser could not save it.'); }
  });
  document.addEventListener('pointerdown', event => { if (!control.contains(event.target)) close(false); });
  document.addEventListener('focusin', event => { if (!control.contains(event.target)) close(false); });
  // Clicking menu padding can move focus to the body while the menu remains open.
  document.addEventListener('keydown', event => {
    const { key } = event;
    if (menu.hidden) {
      if (event.target !== trigger || (key !== 'ArrowDown' && key !== 'ArrowUp')) return;
      event.preventDefault();
      open(key === 'ArrowDown' ? items[0] : items.at(-1));
      return;
    }
    if (key === 'Escape' || key === 'Tab') {
      if (key === 'Escape') { event.preventDefault(); event.stopPropagation(); }
      close(true);
      return;
    }
    const index = items.indexOf(document.activeElement);
    let next;
    if (key === 'Home') next = items[0];
    else if (key === 'End') next = items.at(-1);
    else if (key === 'ArrowDown') next = items[(index + 1) % items.length];
    else if (key === 'ArrowUp') next = index <= 0 ? items.at(-1) : items[index - 1];
    else return;
    event.preventDefault();
    next.focus();
  });
  narrow.addEventListener('change', layout);
  return mode => { rendered = mode === 'rendered'; layout(); };
}
