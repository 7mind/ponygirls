// DOM construction without markup strings: remote text only ever becomes a text node or an attribute value.
// Every class given to h() is prefixed "r-", the namespace of reins.css.

export type Child = Node | string | number | null | false | undefined | readonly Child[];
export type Attrs = Readonly<Record<string, string | number | boolean | null | undefined>>;

const SVG = 'http://www.w3.org/2000/svg';
const CLASS_PREFIX = 'r-';

function append(parent: Node, child: Child): void {
  if (child === null || child === undefined || child === false) return;
  if (typeof child === 'string' || typeof child === 'number') { parent.appendChild(document.createTextNode(String(child))); return; }
  if (child instanceof Node) { parent.appendChild(child); return; }
  for (const item of child) append(parent, item);
}

/** `h('button.btn.btn-primary', { 'data-act': 'send' }, 'Send')`. A `true` attribute is present and empty; `false`,
 * `null` and `undefined` leave it out. `value` of a text control is its property, never an attribute. */
export function h(spec: string, attrs: Attrs | null, ...children: Child[]): HTMLElement {
  const [tag, ...classes] = spec.split('.');
  const element = document.createElement(tag === undefined || tag === '' ? 'div' : tag);
  if (classes.length > 0) element.className = classes.map((name) => CLASS_PREFIX + name).join(' ');
  if (attrs !== null) {
    for (const [name, value] of Object.entries(attrs)) {
      if (value === null || value === undefined || value === false) continue;
      if (name === 'value' && (element instanceof HTMLTextAreaElement || element instanceof HTMLInputElement)) { element.value = String(value); continue; }
      element.setAttribute(name, value === true ? '' : String(value));
    }
  }
  for (const child of children) append(element, child);
  return element;
}

type Shape = readonly [tag: 'path' | 'circle' | 'rect', attrs: Readonly<Record<string, string | number>>];
const p = (d: string): Shape => ['path', { d }];
const ICONS = {
  reins: [['circle', { cx: 12, cy: 7, r: 3 }], p('M10 9.5 5 20M14 9.5 19 20')],
  inbox: [p('M3 13l2.5-8h13L21 13v6H3z'), p('M3 13h5l1.5 3h5L16 13h5')],
  sessions: [['rect', { x: 3, y: 4, width: 18, height: 16, rx: 2 }], p('M7 9l3 3-3 3M13 15h4')],
  hosts: [['rect', { x: 3, y: 4, width: 18, height: 7, rx: 2 }], ['rect', { x: 3, y: 13, width: 18, height: 7, rx: 2 }], p('M7 7.5h.01M7 16.5h.01')],
  left: [p('M15 6l-6 6 6 6')],
  right: [p('M9 6l6 6-6 6')],
  up: [p('M6 15l6-6 6 6')],
  down: [p('M6 9l6 6 6-6')],
  check: [p('M5 12.5l4.5 4.5L19 7.5')],
  copy: [['rect', { x: 9, y: 9, width: 11, height: 11, rx: 2 }], p('M5 15V6a2 2 0 0 1 2-2h9')],
  edit: [p('M4 20h4L19 9l-4-4L4 16z'), p('M13 7l4 4')],
  send: [p('M4 12l16-8-6 16-3-7z')],
  alert: [p('M12 4l9 16H3z'), p('M12 10v4M12 17h.01')],
  info: [['circle', { cx: 12, cy: 12, r: 9 }], p('M12 11v5M12 8h.01')],
  unplug: [p('M3 3l18 18'), p('M8.5 16.5a5 5 0 0 1 7 0M5 13a10 10 0 0 1 3-2M19 13a10 10 0 0 0-5-2.7M12 20h.01')],
  refresh: [p('M20 11a8 8 0 0 0-14.5-4M4 4v4h4M4 13a8 8 0 0 0 14.5 4M20 20v-4h-4')],
  lock: [['rect', { x: 5, y: 11, width: 14, height: 9, rx: 2 }], p('M8 11V8a4 4 0 0 1 8 0v3')],
  sun: [['circle', { cx: 12, cy: 12, r: 4 }], p('M12 3v2M12 19v2M3 12h2M19 12h2M5.6 5.6 7 7M17 17l1.4 1.4M5.6 18.4 7 17M17 7l1.4-1.4')],
  moon: [p('M20 14.5A8 8 0 0 1 9.5 4a8 8 0 1 0 10.5 10.5z')],
  globe: [['circle', { cx: 12, cy: 12, r: 9 }], p('M3 12h18M12 3a14 14 0 0 1 0 18M12 3a14 14 0 0 0 0 18')],
  key: [['circle', { cx: 8, cy: 15, r: 4 }], p('M11 12l9-9M16 7l3 3')],
  bell: [p('M6 16v-5a6 6 0 0 1 12 0v5l1.5 2h-15z'), p('M10 21h4')],
  user: [['circle', { cx: 12, cy: 8, r: 4 }], p('M4 20a8 8 0 0 1 16 0')],
  plus: [p('M12 5v14M5 12h14')],
  search: [['circle', { cx: 11, cy: 11, r: 6 }], p('M15.5 15.5 20 20')],
  x: [p('M6 6l12 12M18 6l-12 12')],
  monitor: [['rect', { x: 2, y: 3, width: 20, height: 14, rx: 2 }], p('M8 21h8M12 17v4')],
  out: [p('M14 4h5v16h-5M10 8l-4 4 4 4M6 12h10')],
} as const satisfies Record<string, readonly Shape[]>;
export type IconName = keyof typeof ICONS;

export function icon(name: IconName, small = false): SVGSVGElement {
  const svg = document.createElementNS(SVG, 'svg');
  svg.setAttribute('class', small ? `${CLASS_PREFIX}icon ${CLASS_PREFIX}icon-sm` : `${CLASS_PREFIX}icon`);
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('aria-hidden', 'true');
  for (const [tag, attrs] of ICONS[name] as readonly Shape[]) {
    const shape = document.createElementNS(SVG, tag);
    for (const [key, value] of Object.entries(attrs)) shape.setAttribute(key, String(value));
    svg.appendChild(shape);
  }
  return svg;
}

const keyOf = (node: Node): string | null => (node instanceof Element ? node.getAttribute('data-key') : null);
/** The attribute that says a text control's value was changed by the program, not by typing. */
export const SYNC = 'data-sync';
/** The attribute that numbers what an element was made from, when it and all it holds are made from that alone. */
export const MADE = 'data-made';

/** Makes `from` look like `to`, keeping the elements that stay: their focus, caret, scroll position and, for a text
 * control that the program did not change (same `data-sync`), what the person typed. A node of another kind or
 * another `data-key` is replaced. An element made from the same as the one in its place (same `data-made` on both)
 * is that element already: it is left as it is and what it holds is not visited. Returns the node now in the
 * document. */
export function morph(from: Node, to: Node): Node {
  if (from.nodeType !== to.nodeType || from.nodeName !== to.nodeName || keyOf(from) !== keyOf(to)) {
    (from as ChildNode).replaceWith(to);
    return to;
  }
  if (!(from instanceof Element) || !(to instanceof Element)) {
    if (from.nodeValue !== to.nodeValue) from.nodeValue = to.nodeValue;
    return from;
  }
  const made = to.getAttribute(MADE);
  if (made !== null && from.getAttribute(MADE) === made) return from;
  const control = (from instanceof HTMLTextAreaElement && to instanceof HTMLTextAreaElement) || (from instanceof HTMLInputElement && to instanceof HTMLInputElement);
  const programmatic = control && from.getAttribute(SYNC) !== to.getAttribute(SYNC);
  for (const { name } of Array.from(from.attributes)) if (name !== 'style' && !to.hasAttribute(name)) from.removeAttribute(name);
  for (const { name, value } of Array.from(to.attributes)) if (from.getAttribute(name) !== value) from.setAttribute(name, value);
  if (control) {
    const a = from as HTMLTextAreaElement | HTMLInputElement, b = to as HTMLTextAreaElement | HTMLInputElement;
    if (programmatic && a.value !== b.value) a.value = b.value;
    return from;
  }
  // Children: a keyed child is matched by its key wherever it stands, an unkeyed one by position and kind. What stays
  // is never moved when something is inserted or removed before it, so a focused control keeps its focus and a
  // selected text stays selected: keyed children that are gone leave first.
  const wanted = new Set<string>();
  for (const next of Array.from(to.children)) { const key = keyOf(next); if (key !== null) wanted.add(key); }
  const keyed = new Map<string, Element>();
  for (const child of Array.from(from.children)) {
    const key = keyOf(child);
    if (key === null) continue;
    if (!wanted.has(key)) child.remove(); else if (!keyed.has(key)) keyed.set(key, child);
  }
  let cursor: ChildNode | null = from.firstChild;
  for (const next of Array.from(to.childNodes)) {
    const key = keyOf(next);
    let match: ChildNode | null = null;
    if (key !== null) match = keyed.get(key) ?? null;
    else if (cursor !== null && keyOf(cursor) === null && cursor.nodeType === next.nodeType && cursor.nodeName === next.nodeName) match = cursor;
    if (match === null) { from.insertBefore(next, cursor); continue; }
    if (match === cursor) cursor = cursor.nextSibling; else from.insertBefore(match, cursor);
    if (key !== null) keyed.delete(key);
    morph(match, next);
  }
  while (cursor !== null) { const gone: ChildNode = cursor; cursor = cursor.nextSibling; gone.remove(); }
  return from;
}
