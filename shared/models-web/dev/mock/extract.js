// What a page shows of the Models view, as a list in document order: the function runs inside a page (it is given to
// the browser as its source, so it uses nothing from outside itself). The export of the mockups applies it to their
// pages, the browser tests to the module's rendering of the same data; the two lists are then compared.
//
// An item is a text with the kind of the element that holds it (heading, chip, tile part, table cell, legend entry,
// choice of a control with its state, …), or a structure: a card with its role and state, a notice with its variant
// and role, a copy button, the index's bar, a chart with its text alternative and its geometry, a "Data" disclosure.
// The texts of one element are joined as they stand and their white space is collapsed, so that a text reads the same
// however it is split into nodes. Ids, classes of layout and the host around the view are not read.
export function extractView() {
  const scope = document.querySelector('[data-models-outlet]') ?? document.querySelector('[data-view="activity-models"]');
  if (scope === null) throw new Error('The page has no Models view');
  const roots = [scope.querySelector('.page-head'), scope.querySelector('.models')];
  if (roots.some(root => root === null)) throw new Error('The Models view has no head or no parts');
  const variant = (element, prefix) => [...element.classList].find(name => name.startsWith(prefix) && name !== prefix.slice(0, -1)) ?? 'plain';
  // The kind of the nearest element that gives its texts one; the order decides between an element's own matches.
  const KINDS = [
    ['h1', () => 'h1'], ['h2', () => 'h2'], ['h3', () => 'h3'], ['.page-sub', () => 'sub'],
    ['.chip', element => `chip:${variant(element, 'chip-')}`], ['.notice-title', () => 'notice-title'],
    ['.model-name', () => 'model-name'], ['.model-id', () => 'model-id'], ['.model-none', () => 'model-none'], ['.model-absent', () => 'model-absent'],
    ['.tile-label', () => 'tile-label'], ['.tile-value', () => 'tile-value'], ['.tile-note', () => 'tile-note'],
    ['.index-figures > .status', element => `count:${variant(element, 'status-')}`], ['.index-figures > .muted', () => 'count:total'],
    ['.models-progress-line > span', () => 'progress'], ['.earlier-none', () => 'earlier-none'], ['.earlier-more', () => 'earlier-more'], ['.index-missing', () => 'index-missing'],
    ['button[aria-pressed]', element => `choice:${element.getAttribute('aria-pressed')}${element.disabled ? ':disabled' : ''}`],
    ['.models-toolbar > div > span', () => 'control-label'],
    ['th', () => 'th'], ['td', () => 'td'], ['dt', () => 'term'], ['dd', () => 'detail'],
    ['.chart-legend li', () => 'legend'], ['summary', () => 'summary'], ['.card-head > span', () => 'card-note'], ['.models-foot', () => 'foot'], ['.models-status', () => 'status'],
    ['p', () => 'paragraph']
  ];
  const kindOf = node => {
    for (let element = node.parentElement; element !== null; element = element.parentElement) {
      for (const [selector, name] of KINDS) if (element.matches(selector)) return { owner: element, kind: name(element) };
      if (roots.includes(element)) break;
    }
    return { owner: node.parentElement, kind: 'text' };
  };
  const number = (element, name) => element.getAttribute(name);
  const classOf = element => element.getAttribute('class');
  function chart(svg) {
    const all = selector => [...svg.querySelectorAll(selector)];
    return {
      kind: 'chart', label: svg.getAttribute('aria-label'), viewBox: svg.getAttribute('viewBox'),
      grid: all('path.chart-grid, path.chart-base').map(path => [classOf(path), path.getAttribute('d')]),
      yLabels: all('text.chart-y').map(text => [number(text, 'x'), number(text, 'y'), text.textContent]),
      xLabels: all('text.chart-x, text.chart-x-start, text.chart-x-end').map(text => [classOf(text), number(text, 'x'), number(text, 'y'), text.textContent]),
      marks: all('path.chart-mark').map(path => path.getAttribute('d')),
      markLabels: all('text.chart-mark-label').map(text => [classOf(text), number(text, 'x'), number(text, 'y'), text.textContent]),
      gaps: all('rect.chart-gap').map(rect => [number(rect, 'x'), number(rect, 'width')]),
      lines: all('path.series-line').map(path => [classOf(path), path.getAttribute('d')]),
      areas: all('path.series-area').map(path => path.getAttribute('d')),
      markers: all('[class^="marker-"]').map(shape => [classOf(shape), shape.tagName.toLowerCase(), ...['cx', 'cy', 'r', 'd', 'x', 'y', 'width', 'height'].map(name => shape.getAttribute(name)).filter(value => value !== null)]),
      bars: all('rect[class^="fail-"]').map(rect => [classOf(rect), number(rect, 'x'), number(rect, 'y'), number(rect, 'width'), number(rect, 'height')]),
      empty: all('text.chart-empty').map(text => text.textContent)
    };
  }
  const items = [];
  let open = null; // the text item being gathered: { owner, kind, parts }
  const flush = () => { if (open !== null) { const text = open.parts.join('').replace(/\s+/g, ' ').trim(); if (text !== '') items.push({ kind: open.kind, text }); open = null; } };
  const structure = item => { flush(); items.push(item); };
  function walk(node) {
    if (node.nodeType === Node.TEXT_NODE) {
      const { owner, kind } = kindOf(node);
      // White space between two elements of one text is a space of it; elsewhere it is layout of the markup.
      if (node.nodeValue.trim() === '') { if (open !== null && open.owner === owner) open.parts.push(' '); return; }
      if (open === null || open.owner !== owner) { flush(); open = { owner, kind, parts: [] }; }
      open.parts.push(node.nodeValue);
      return;
    }
    if (node.nodeType !== Node.ELEMENT_NODE || node.hidden) return;
    const element = node;
    if (element.matches('svg.chart')) { structure(chart(element)); return; }
    if (element.matches('svg.models-bar')) { structure({ kind: 'bar', label: element.getAttribute('aria-label'), parts: [...element.querySelectorAll('rect')].map(rect => [classOf(rect), rect.getAttribute('width')]) }); return; }
    if (element.namespaceURI !== 'http://www.w3.org/1999/xhtml') {
      // A legend's sample: which shapes it shows.
      if (element.tagName.toLowerCase() === 'svg' && element.closest('.chart-legend') !== null) structure({ kind: 'legend-sample', shapes: [...element.children].map(classOf) });
      return;
    }
    if (element.matches('article.model-card')) structure({ kind: 'card', role: element.dataset.role, state: element.dataset.state });
    else if (element.matches('.notice')) structure({ kind: 'notice', variant: variant(element, 'notice-'), role: element.getAttribute('role') });
    else if (element.matches('button[aria-label^="Copy"]')) structure({ kind: 'copy', label: element.getAttribute('aria-label') });
    else if (element.matches('details.chart-data')) structure({ kind: 'data', open: element.open });
    else if (element.matches('table')) structure({ kind: 'table', label: element.getAttribute('aria-label') });
    else if (element.matches('[role="group"]')) structure({ kind: 'control', label: element.getAttribute('aria-label') });
    for (const child of element.childNodes) walk(child);
  }
  for (const root of roots) walk(root);
  flush();
  return items;
}

/**
 * The vertical distance between each two consecutive blocks of the view, in document order: the page head, each notice
 * above the parts, and of each part its head and every block under it (the cards, a card, the range's line, the tiles,
 * the charts' grid, the foot line; a status line or a notice where the module shows one). A block is found by what it
 * is and never by what it stands in: the outermost elements of these kinds that have a height, whatever wraps them. So
 * the measure is one for the mockups' markup and the module's, a wrapper that swallows a part's gap shows as a
 * distance of 0, and an empty line that takes a gap of its own shows as a distance too large.
 * Runs inside a page, as extractView does. Each entry: [the upper block, the lower block, pixels to one decimal].
 */
export function measureDistances() {
  const scope = document.querySelector('[data-models-outlet]') ?? document.querySelector('[data-view="activity-models"]');
  if (scope === null) throw new Error('The page has no Models view');
  const head = scope.querySelector('.page-head'), view = scope.querySelector('.models');
  if (head === null || view === null) throw new Error('The Models view has no head or no parts');
  const KINDS = [['.models-part-head', element => `head of ${element.querySelector('h2').textContent}`], ['.notice', () => 'notice'], ['.models-cards', () => 'cards'],
    ['.models-index', () => 'index card'], ['.card', () => 'card'], ['.models-tiles', () => 'tiles'], ['.models-charts', () => 'charts'], ['.models-foot', () => 'line'], ['.models-status', () => 'status']];
  const found = [...view.querySelectorAll(KINDS.map(kind => kind[0]).join(', '))].filter(element => element.getBoundingClientRect().height > 0);
  const outermost = found.filter(element => !found.some(other => other !== element && other.contains(element)));
  const blocks = [{ name: 'page head', box: head.getBoundingClientRect() }, ...outermost.map(element => ({ name: KINDS.find(kind => element.matches(kind[0]))[1](element), box: element.getBoundingClientRect() }))];
  const TENTHS = 10;
  return blocks.slice(1).map((block, index) => [blocks[index].name, block.name, Math.round((block.box.top - blocks[index].box.bottom) * TENTHS) / TENTHS]);
}
