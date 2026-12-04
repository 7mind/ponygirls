export const VIEWER_UI_ATTRIBUTE = 'data-manure-viewer-ui';

const A4_WIDTH = 595.28;
const PAGE_MARGIN = 42;
const BODY_SIZE = 10.5;
const MAX_NODES = 20000;
const MAX_DEPTH = 48;
const MAX_TEXT = 256 * 1024;
const MAX_COLUMNS = 12;
// pdfmake's lightHorizontalLines layout contributes 8 pt of padding on each side of an internal seam.
const TABLE_COLUMN_GAP = 16;
const MAX_IMAGES = 64;
const MAX_SOURCE_IMAGE_PIXELS = 12000000;
const MAX_IMAGE_EDGE = 1600;
const MAX_IMAGE_HEIGHT = 360;
const MAX_IMAGE_DATA = 16 * 1024 * 1024;
const IMAGE_DEADLINE_MS = 10000;
const PDF_DEADLINE_MS = 30000;
const HEADING_SIZE = [22, 17, 14, 12, 11, 11];
const HEADINGS = 'h1,h2,h3,h4,h5,h6';
const INLINE_STYLE = {
  B:{bold:true}, STRONG:{bold:true}, EM:{italics:true}, I:{italics:true},
  S:{decoration:'lineThrough'}, DEL:{decoration:'lineThrough'}, U:{decoration:'underline'},
  CODE:{font:'Mono', fontSize:9}, KBD:{font:'Mono', fontSize:9}, SAMP:{font:'Mono', fontSize:9},
  SUB:{sub:true}, SUP:{sup:true}, MARK:{background:'#fff1bc'},
};
const BLOCK_CONTAINERS = new Set(['ARTICLE', 'ASIDE', 'DETAILS', 'DIV', 'DL', 'DT', 'DD', 'FIGCAPTION', 'FIGURE', 'SECTION', 'SUMMARY']);
const SPACE = /[\t\n\f\r ]+/g;
const INTEGER_ATTRIBUTE = /^[\t\n\f\r ]*[+-]?\d/;
const styleMargin = [0, 0, 0, 6];
const omitted = node => node.hasAttribute('hidden') || node.hasAttribute(VIEWER_UI_ATTRIBUTE);
const CONTROLS = new Set(['INPUT', 'TEXTAREA', 'SELECT', 'BUTTON']);
const BLANK_FIELD = '________';
/** The text under `node` that the page shows: not that of hidden elements or of the viewer's own controls. */
function shownText(node) {
  let text = '';
  for (const child of node.childNodes) {
    if (child.nodeType === Node.TEXT_NODE) text += child.data;
    else if (child.nodeType === Node.ELEMENT_NODE && !omitted(child)) text += shownText(child);
  }
  return text;
}
/** A control of the document as the text of what it shows now: a box or a ring for a choice, the text of a field
 * or a blank line for an empty one, the labels of the chosen options, a button's label in brackets. */
function controlText(node) {
  if (node.tagName === 'INPUT' && node.type === 'checkbox') return node.checked ? '☑ ' : '☐ ';
  if (node.tagName === 'INPUT' && node.type === 'radio') return node.checked ? '◉ ' : '○ ';
  if (node.tagName === 'INPUT' || node.tagName === 'TEXTAREA') return node.value.replaceAll('\t', '    ') || BLANK_FIELD;
  if (node.tagName === 'SELECT') return [...node.selectedOptions].map(option => option.label).join(', ') || BLANK_FIELD;
  return `[${shownText(node).replace(SPACE, ' ').trim()}]`;
}

export class PdfExportError extends Error {}

export function markdownPdfFilename(path) {
  const base = path.split('/').at(-1).replace(/\.(?:md|markdown)$/i, '')
    .replace(/[\u0000-\u001f\u007f<>:"\\|?*]/g, '_').trim();
  return `${base || 'document'}.pdf`;
}

// Translate semantic content only. Author-supplied classes, CSS, URLs for PDF resources and renderer options
// never enter the document definition. Named PDF destinations use generated keys, not authored IDs.
function documentDefinition(article, fileName) {
  let visited = 0, textSize = 0;
  const images = [];
  const destinations = new Map();
  const headings = article.querySelectorAll(HEADINGS);
  if (headings.length > MAX_NODES) throw new PdfExportError('This document is too complex for PDF export.');
  headings.forEach((el, index) => {
    const hidden = el.closest(`[hidden],[${VIEWER_UI_ATTRIBUTE}]`);
    if (!hidden || !article.contains(hidden)) destinations.set(el.id, `section-${index + 1}`);
  });
  function countNodes(count) {
    visited += count;
    if (visited > MAX_NODES) throw new PdfExportError('This document is too complex for PDF export.');
  }
  function checkText(text) {
    textSize += text.length;
    if (textSize > MAX_TEXT) throw new PdfExportError('This document exceeds the PDF text limit of 262,144 UTF-16 code units.');
  }
  function link(el) {
    const href = el.getAttribute('href');
    if (href?.startsWith('#')) {
      let id;
      try { id = decodeURIComponent(href.slice(1)); } catch { return {}; }
      if (destinations.has(id)) return { linkToDestination:destinations.get(id) };
      return { link:new URL(href, `${location.origin}${location.pathname}`).href };
    }
    return /^https?:\/\//i.test(href ?? '') ? { link:href } : {};
  }
  function literalText(element, depth) {
    const pieces = [];
    function collect(parent, level) {
      if (level > MAX_DEPTH) throw new PdfExportError('This document is too complex for PDF export.');
      for (const node of parent.childNodes) {
        countNodes(1);
        if (node.nodeType === Node.TEXT_NODE) {
          const text = node.data.replaceAll('\t', '    ');
          checkText(text);
          pieces.push(text);
        } else if (node.nodeType === Node.ELEMENT_NODE && !omitted(node)) {
          if (node.tagName === 'BR') pieces.push('\n');
          else if (CONTROLS.has(node.tagName)) { const text = controlText(node); checkText(text); pieces.push(text); }
          else collect(node, level + 1);
        }
      }
    }
    collect(element, depth);
    return pieces.join('');
  }
  function table(el, width, depth, marks) {
    countNodes(el.rows.length);
    const rows = [...el.rows].filter(row => !omitted(row) && !omitted(row.parentElement));
    const grid = rows.map(() => []);
    let columns = 0;
    rows.forEach((row, i) => {
      let col = 0;
      for (const cell of row.cells) {
        if (omitted(cell)) continue;
        while (grid[i][col]) col++;
        const cols = cell.colSpan;
        if (col + cols > MAX_COLUMNS) throw new PdfExportError('PDF tables can have at most 12 columns.');
        let end = i + 1;
        while (end < rows.length && rows[end].parentElement === row.parentElement &&
          (!cell.rowSpan || rows[end].sectionRowIndex - row.sectionRowIndex < cell.rowSpan)) end++;
        const span = end - i;
        for (let r = i; r < end; r++) {
          for (let c = col; c < col + cols; c++) {
            if (grid[r][c]) throw new PdfExportError('A Markdown table has overlapping cells.');
            grid[r][c] = r === i && c === col ? { cell, cols, span } : { covered:true };
          }
        }
        columns = Math.max(columns, col + cols);
        col += cols;
      }
    });
    const caption = el.caption ? blocks(el.caption, width, depth, marks) : [];
    if (!columns) return caption;
    countNodes(rows.length * columns);
    // A fixed width keeps an unbreakable run from making all star columns wider than the page.
    const innerWidth = (width - TABLE_COLUMN_GAP * (columns - 1)) / columns;
    if (innerWidth < BODY_SIZE) throw new PdfExportError('A Markdown table is too wide for its PDF column.');
    const body = grid.map(row => Array.from({length:columns}, (_, col) => {
      const entry = row[col];
      if (!entry) return { text:'' };
      if (entry.covered) return {};
      const { cell, cols, span } = entry;
      const alignment = cell.getAttribute('align');
      return { stack:blocks(cell, innerWidth * cols + TABLE_COLUMN_GAP * (cols - 1), depth, marks),
        colSpan:cols, rowSpan:span, bold:cell.tagName === 'TH', ...(['center','right','left'].includes(alignment) ? { alignment } : {}) };
    }));
    const headerRows = rows.filter(row => row.parentElement === el.tHead).length;
    return [...caption, { table:{body, widths:Array(columns).fill(innerWidth), headerRows}, layout:'lightHorizontalLines', margin:styleMargin }];
  }
  function blocks(parent, width, depth, inherited) {
    if (omitted(parent)) return [{text:''}];
    const result = [], runs = [];
    // A choice with its label is a row of its own, as on the page: what follows it starts a line.
    let rowEnded = false;
    function add(run) {
      if (rowEnded && runs.length) runs.push({text:'\n'});
      rowEnded = false;
      runs.push(run);
    }
    function flush() {
      rowEnded = false;
      if (!runs.length) return;
      runs.at(-1).text = runs.at(-1).text.replace(/ +$/, '');
      if (runs.some(run => run.text.trim())) result.push({ text:[...runs], margin:styleMargin });
      runs.length = 0;
    }
    function visit(node, marks, level) {
      countNodes(1);
      if (level > MAX_DEPTH || width < BODY_SIZE) throw new PdfExportError('This document is too complex for PDF export.');
      if (node.nodeType === Node.TEXT_NODE) {
        checkText(node.data);
        let text = node.data.replace(SPACE, ' ');
        if (rowEnded || !runs.length || /[ \n]$/.test(runs.at(-1).text)) text = text.replace(/^ +/, '');
        if (text) add({ text, ...marks });
        return;
      }
      if (node.nodeType !== Node.ELEMENT_NODE || omitted(node)) return;
      const tag = node.tagName;
      if (tag === 'BR') { add({text:'\n', ...marks}); return; }
      if (CONTROLS.has(tag)) {
        const text = controlText(node);
        checkText(text);
        // What was chosen is the content: the button whose value is stored is set in bold.
        add({ text, ...marks, ...(tag === 'BUTTON' && node.getAttribute('aria-pressed') === 'true' ? {bold:true} : {}) });
        return;
      }
      if (tag === 'LABEL' && node.querySelector(':scope > input[type="checkbox"], :scope > input[type="radio"]') !== null) {
        if (runs.length && !/\n$/.test(runs.at(-1).text)) rowEnded = true;
        for (const child of node.childNodes) visit(child, marks, level + 1);
        rowEnded = true;
        return;
      }
      if (tag === 'IMG') {
        flush();
        const alt = node.alt.replace(SPACE, ' ').trim();
        checkText(alt);
        const part = { text:alt ? `[Image unavailable: ${alt}]` : '[Image unavailable]', italics:true, margin:styleMargin };
        result.push(part);
        if (node.hasAttribute('src')) {
          if (images.length >= MAX_IMAGES) throw new PdfExportError('This document exceeds the PDF limit of 64 images.');
          images.push({ node, part, width, link:{ link:marks.link, linkToDestination:marks.linkToDestination } });
        }
        return;
      }
      const nested = (target, available = width) => blocks(target, available, level + 1, marks);
      if (/^H[1-6]$/.test(tag)) {
        flush();
        const size = HEADING_SIZE[Number(tag[1]) - 1];
        const heading = nested(node);
        const first = heading[0];
        // A named destination needs a text line; an image's temporary alt text is replaced during embedding.
        if (!first.text || images.some(image => image.part === first)) heading.unshift({ text:'\u00a0', fontSize:1 });
        heading[0].id = destinations.get(node.id);
        result.push({ stack:heading, fontSize:size, bold:true, margin:[0, 8, 0, 2] });
      } else if (tag === 'PRE') {
        flush();
        result.push({ text:literalText(node, level + 1), font:'Mono', fontSize:9, preserveLeadingSpaces:true, margin:styleMargin });
      } else if (tag === 'TABLE') {
        flush();
        result.push(...table(node, width, level + 1, marks));
      } else if (tag === 'UL' || tag === 'OL') {
        flush();
        countNodes(node.children.length);
        const children = [...node.children].filter(child => child.tagName === 'LI' && !omitted(child));
        if (!children.length) return;
        let counter = INTEGER_ATTRIBUTE.test(node.getAttribute('start') ?? '') ? node.start : (node.reversed ? children.length : 1);
        const items = children.map(item => {
          const part = { stack:nested(item, width - 28) };
          if (tag === 'OL') {
            if (INTEGER_ATTRIBUTE.test(item.getAttribute('value') ?? '')) counter = item.value;
            part.counter = counter;
            counter += node.reversed ? -1 : 1;
          }
          return part;
        });
        result.push(tag === 'OL' ? { ol:items } : { ul:items });
      } else if (tag === 'BLOCKQUOTE') {
        flush();
        result.push({ stack:nested(node, width - 16), italics:true, color:'#475569', margin:[16, 0, 0, 6] });
      } else if (tag === 'HR') {
        flush();
        result.push({ canvas:[{ type:'line', x1:0, y1:3, x2:width, y2:3, lineWidth:0.6, lineColor:'#94a3b8' }], margin:styleMargin });
      } else if (tag === 'P' || BLOCK_CONTAINERS.has(tag)) {
        flush();
        result.push(...nested(node));
      } else {
        const format = tag === 'A' ? link(node) : INLINE_STYLE[tag];
        const next = format ? { ...marks, ...format, ...(tag === 'A' && Object.keys(format).length ? {color:'#1d4ed8', decoration:'underline'} : {}) } : marks;
        for (const child of node.childNodes) visit(child, next, level + 1);
      }
    }
    for (const node of parent.childNodes) visit(node, inherited, depth);
    flush();
    return result.length ? result : [{text:''}];
  }
  const content = blocks(article, A4_WIDTH - 2 * PAGE_MARGIN, 1, {});
  return { definition:{ content, pageSize:'A4', pageMargins:PAGE_MARGIN, info:{title:fileName.slice(0, -4)},
    defaultStyle:{font:'Sans', fontSize:BODY_SIZE, color:'#182230', lineHeight:1.13} }, images };
}

async function beforeImageDeadline(work, deadline) {
  const remaining = deadline - performance.now();
  const timedOut = new PdfExportError('Timed out waiting for document images.');
  if (remaining <= 0) throw timedOut;
  let timer;
  try {
    return await Promise.race([work(), new Promise((_, reject) => { timer = setTimeout(() => reject(timedOut), remaining); })]);
  } finally { clearTimeout(timer); }
}

async function embedImages(images) {
  if (!images.length) return;
  const deadline = performance.now() + IMAGE_DEADLINE_MS;
  const canvas = document.createElement('canvas');
  const ctx = canvas.getContext('2d');
  if (!ctx) throw new PdfExportError('The browser cannot prepare images for PDF export.');
  let size = 0;
  for (const {node, part, width, link} of images) {
    const activateLazy = node.loading === 'lazy' && !node.complete;
    const listeners = new AbortController();
    let image;
    try {
      // Do not decode all lazy images at once or ask to decode an oversized raster.
      if (!node.complete) await beforeImageDeadline(() => new Promise(resolve => {
        node.addEventListener('load', resolve, {once:true, signal:listeners.signal});
        node.addEventListener('error', resolve, {once:true, signal:listeners.signal});
        if (activateLazy) node.loading = 'eager';
      }), deadline);
      if (!node.naturalWidth || !node.naturalHeight) continue;
      if (node.naturalWidth * node.naturalHeight > MAX_SOURCE_IMAGE_PIXELS) {
        part.text = part.text.replace('Image unavailable', 'Image too large for PDF');
        continue;
      }
      await beforeImageDeadline(() => node.decode(), deadline);
      const scale = Math.min(1, MAX_IMAGE_EDGE / Math.max(node.naturalWidth, node.naturalHeight));
      canvas.width = Math.max(1, Math.round(node.naturalWidth * scale));
      canvas.height = Math.max(1, Math.round(node.naturalHeight * scale));
      if (node.dataset.renderer === 'mermaid') {
        ctx.fillStyle = getComputedStyle(node.parentElement).backgroundColor;
        ctx.fillRect(0, 0, canvas.width, canvas.height);
      }
      ctx.drawImage(node, 0, 0, canvas.width, canvas.height);
      image = canvas.toDataURL('image/png');
    } catch (error) {
      if (error instanceof PdfExportError) throw error;
      continue; // An image that cannot be read from canvas keeps its alt-text notice.
    } finally {
      listeners.abort();
      if (activateLazy) node.loading = 'lazy';
    }
    if (image === 'data:,') continue;
    size += image.length;
    if (size > MAX_IMAGE_DATA) throw new PdfExportError('Document images exceed the PDF image budget.');
    delete part.text;
    Object.assign(part, { image, fit:[Math.min(width, canvas.width * .75), Math.min(MAX_IMAGE_HEIGHT, canvas.height * .75)], ...link });
  }
}

function renderPdf(definition) {
  return new Promise((resolve, reject) => {
    const worker = new Worker(new URL('./markdown-pdf-worker.js', import.meta.url), {type:'module'});
    const finish = (error, pdf) => {
      clearTimeout(timer); worker.terminate();
      if (error) reject(new PdfExportError(error)); else resolve(pdf);
    };
    const timer = setTimeout(() => finish('PDF rendering exceeded the 30 second deadline.'), PDF_DEADLINE_MS);
    worker.onmessage = ({ data }) => {
      if (data.pdf instanceof Blob && data.pdf.type === 'application/pdf' && data.pdf.size > 0) finish(null, data.pdf);
      else finish(data.error || 'The PDF renderer returned no document.');
    };
    worker.onerror = event => { event.preventDefault(); finish('The PDF renderer could not start.'); };
    worker.onmessageerror = () => finish('The PDF renderer returned an unreadable document.');
    try { worker.postMessage(definition); } catch { finish('The document could not be sent to the PDF renderer.'); }
  });
}

export async function makeMarkdownPdf(article, fileName) {
  const { definition, images } = documentDefinition(article, fileName);
  await embedImages(images);
  return renderPdf(definition);
}
