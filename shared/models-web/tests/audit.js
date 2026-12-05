// What a reader would see wrong in the Models view, found by measuring the page: runs inside the page
// (page.evaluate(auditView)), so it takes nothing from its module. The checks are those the confirmed mockups were
// audited with; they look at the view (the outlet), not at the stand-in host around it.
//   findings   sentences, none when nothing is wrong: type below 12 px, a text cut off, two texts over one another, a
//              box that leaves its card, tile or notice, content wider than a box that hides it, a chart's label
//              outside the body of its card, a page wider than the window
//   facts      the layout's measures that the mockups' audit recorded (README, "The comparison with the mockups")
// auditView('tables') looks at the view's tables alone (a header or a cell that holds more than its box, a table wider
// than what holds it): the measure for a view whose tables "Data" are all open, which is thousands of cells.
export function auditView(only) {
  const MIN_TYPE_PX = 12, TYPE_TOLERANCE = 0.01, EDGE = 0.6;
  const findings = [], facts = {};
  const outlet = document.querySelector('[data-models-outlet]');
  if (outlet === null) return { findings: ['no outlet of the Models view'], facts };
  const short = text => text.replace(/\s+/g, ' ').trim().slice(0, 48);
  const where = element => { const names = []; for (let node = element; node !== null && names.length < 3; node = node.parentElement) names.push(node.tagName.toLowerCase() + (node.classList.length > 0 ? `.${[...node.classList].join('.')}` : '')); return names.join(' < '); };
  if (document.documentElement.scrollWidth > window.innerWidth) findings.push(`the page is wider than the window: ${document.documentElement.scrollWidth} > ${window.innerWidth}`);
  if (only === 'tables') {
    for (const table of outlet.querySelectorAll('table')) {
      const held = table.getBoundingClientRect().width, holder = table.parentElement.getBoundingClientRect().width;
      if (held > holder + EDGE) findings.push(`a table is wider than what holds it (${held} > ${holder}): ${where(table)}`);
      for (const cell of table.querySelectorAll('th, td')) if (cell.clientWidth > 0 && cell.scrollWidth > cell.clientWidth) findings.push(`content wider than its box (${cell.scrollWidth} > ${cell.clientWidth}): ${where(cell)} "${short(cell.textContent)}"`);
    }
    return { findings, facts };
  }

  // Kept for assistive technology and taken out of sight: clipped to a pixel (a stacked table's header row).
  const unseen = element => { for (let node = element; node !== null && node !== outlet; node = node.parentElement) { const style = getComputedStyle(node); if (style.position === 'absolute' && style.overflow === 'hidden' && node.offsetWidth <= 1 && node.offsetHeight <= 1) return true; } return false; };
  // Text boxes: one for each line of every visible text node; a text of a chart is one box.
  const boxes = [];
  const walker = document.createTreeWalker(outlet, NodeFilter.SHOW_TEXT);
  for (let node = walker.nextNode(); node !== null; node = walker.nextNode()) {
    if (node.nodeValue.trim() === '') continue;
    const parent = node.parentElement;
    if (parent.closest('.sr-only, [hidden], title') !== null || unseen(parent)) continue;
    const style = getComputedStyle(parent);
    if (style.visibility === 'hidden' || style.display === 'none') continue;
    const svgText = parent.closest('text');
    let size = parseFloat(style.fontSize);
    if (svgText !== null) {
      size *= svgText.getScreenCTM().a;
      boxes.push({ rect: svgText.getBoundingClientRect(), text: short(node.nodeValue), element: svgText, svg: svgText.ownerSVGElement });
    } else {
      const range = document.createRange();
      range.selectNodeContents(node);
      for (const rect of range.getClientRects()) if (rect.width > 0.5 && rect.height > 0.5) boxes.push({ rect, text: short(node.nodeValue), element: parent, svg: null });
    }
    if (size < MIN_TYPE_PX - TYPE_TOLERANCE) findings.push(`type below 12 px (${size.toFixed(2)}): "${short(node.nodeValue)}" in ${where(parent)}`);
  }
  facts.textBoxes = boxes.length;
  const cut = [];
  for (const box of boxes) {
    if (box.svg !== null) {
      // A chart does not cut what it draws (models.css, `.chart`): a label must stay inside the body of its card.
      const frame = box.svg.parentElement.getBoundingClientRect();
      if (box.rect.left < frame.left - 0.5 || box.rect.right > frame.right + 0.5 || box.rect.top < frame.top - 0.5 || box.rect.bottom > frame.bottom + 0.5) findings.push(`a chart's label leaves the body of its card: "${box.text}"`);
      continue;
    }
    for (let node = box.element; node !== null && node !== document.body; node = node.parentElement) {
      const style = getComputedStyle(node);
      if (style.overflowX === 'visible' && style.overflowY === 'visible') continue;
      const frame = node.getBoundingClientRect();
      if (box.rect.right > frame.right + 1 || box.rect.left < frame.left - 1 || box.rect.bottom > frame.bottom + 2 || box.rect.top < frame.top - 2) { cut.push(`"${box.text}" by ${where(node)}`); break; }
    }
  }
  for (const line of new Set(cut)) findings.push(`text cut off: ${line}`);
  for (let i = 0; i < boxes.length; i++) for (let j = i + 1; j < boxes.length; j++) {
    const a = boxes[i], b = boxes[j];
    const width = Math.min(a.rect.right, b.rect.right) - Math.max(a.rect.left, b.rect.left), height = Math.min(a.rect.bottom, b.rect.bottom) - Math.max(a.rect.top, b.rect.top);
    if (width <= 1 || height <= 2) continue;
    findings.push(`text over text: "${a.text}" and "${b.text}" (${width.toFixed(1)} × ${height.toFixed(1)}) in ${where(a.element)}`);
  }
  // What stands inside a card, a tile or a notice stays inside it.
  for (const frameElement of outlet.querySelectorAll('.card, .tile, .notice, .models-part-head')) {
    const frame = frameElement.getBoundingClientRect();
    for (const child of frameElement.querySelectorAll('*')) {
      if ((child.closest('svg') !== null && child.tagName.toLowerCase() !== 'svg') || unseen(child)) continue;
      const rect = child.getBoundingClientRect();
      if (rect.width === 0 || rect.height === 0) continue;
      if (rect.right > frame.right + EDGE || rect.left < frame.left - EDGE || rect.bottom > frame.bottom + EDGE) findings.push(`a box leaves ${where(frameElement).split(' < ')[0]}: ${where(child)} "${short(child.textContent)}"`);
    }
  }
  // An ellipsis or a clip: content wider than a box that hides its overflow. A header or a cell of a table holds its
  // content whether or not it hides what is beyond it, and a table is not wider than what holds it. (A table "Data" is
  // there only while its disclosure is open: who audits it opens it first.)
  for (const table of outlet.querySelectorAll('table')) {
    if (table.clientWidth === 0 || unseen(table)) continue;
    const held = table.getBoundingClientRect().width, holder = table.parentElement.getBoundingClientRect().width;
    if (held > holder + EDGE) findings.push(`a table is wider than what holds it (${held} > ${holder}): ${where(table)}`);
  }
  for (const element of outlet.querySelectorAll('*')) {
    if (element.closest('svg') !== null || element.clientWidth === 0 || unseen(element)) continue;
    const cell = element.tagName === 'TH' || element.tagName === 'TD';
    if ((cell || getComputedStyle(element).overflowX !== 'visible') && element.scrollWidth > element.clientWidth) findings.push(`content wider than its box (${element.scrollWidth} > ${element.clientWidth}): ${where(element)} "${short(element.textContent)}"`);
  }
  // A drawn series has a path with a length; a chart is drawn at one unit a pixel.
  for (const path of outlet.querySelectorAll('svg.chart path.series-line')) if (path.getTotalLength() === 0 && !/M[^ML]+$/.test(path.getAttribute('d'))) findings.push(`an empty series: ${path.getAttribute('class')}`);

  const round = value => Math.round(value);
  const all = selector => [...outlet.querySelectorAll(selector)];
  facts.modelCardWidths = all('.model-card').map(element => round(element.getBoundingClientRect().width));
  facts.tileHeights = [...new Set(all('.models-tiles > .tile').map(element => round(element.getBoundingClientRect().height)))];
  facts.tileTops = [...new Set(all('.models-tiles > .tile').map(element => round(element.getBoundingClientRect().top + window.scrollY)))].length;
  facts.chartCards = all('.chart-card').map(element => { const rect = element.getBoundingClientRect(); return `${round(rect.width)}×${round(rect.height)}`; });
  facts.chartLefts = [...new Set(all('.chart-card').map(element => round(element.getBoundingClientRect().left)))].length;
  facts.chartScale = [...new Set(all('svg.chart').map(element => element.getScreenCTM().a.toFixed(3)))];
  facts.legendHeights = [...new Set(all('.chart-legend').map(element => round(element.getBoundingClientRect().height)))];
  // A row of a card's facts higher than the copy button has wrapped (the two prompts are two lines by design).
  facts.factRows = all('.model-facts dt').map(dt => { const dd = dt.nextElementSibling; return `${dt.textContent}:${round(dd.getBoundingClientRect().height)}`; });
  facts.controlHeights = [...new Set(all('.segmented').map(element => round(element.getBoundingClientRect().height)))];
  facts.copyHeights = [...new Set(all('.model-facts button').map(element => round(element.getBoundingClientRect().height)))];
  return { findings, facts };
}
