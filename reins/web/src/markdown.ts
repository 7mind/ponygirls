// Markdown as agents write it in replies, prompts and inbox items, read into a tree of a few node kinds. Pure: no
// DOM. The view makes one element of a fixed kind for each node, so no element and no attribute name comes from the
// text; the one value of the text that reaches an attribute is a link's address, and only as `address` returns it.
// Every text parses: each line and each character is looked at a bounded number of times, and nesting is bounded.

export type Inline =
  | { readonly kind: 'text'; readonly text: string }
  | { readonly kind: 'code'; readonly text: string }
  | { readonly kind: 'strong' | 'em' | 'del'; readonly children: readonly Inline[] }
  | { readonly kind: 'link'; readonly href: string; readonly children: readonly Inline[] }
  /** Where a link that is not followed would have led. It stands after the link's text. */
  | { readonly kind: 'target'; readonly text: string };
export type Align = 'left' | 'right' | 'center';
export type Level = 1 | 2 | 3 | 4 | 5 | 6;
export interface Cell { readonly align: Align; readonly children: readonly Inline[] }
/** `done`: `null` for an item that is not a task. */
export interface Item { readonly done: boolean | null; readonly blocks: readonly Block[] }
export type Block =
  | { readonly kind: 'paragraph'; readonly children: readonly Inline[] }
  | { readonly kind: 'heading'; readonly level: Level; readonly children: readonly Inline[] }
  | { readonly kind: 'code'; readonly label: string; readonly text: string }
  | { readonly kind: 'list'; readonly ordered: boolean; readonly start: number; readonly items: readonly Item[] }
  | { readonly kind: 'quote'; readonly blocks: readonly Block[] }
  | { readonly kind: 'rule' }
  | { readonly kind: 'table'; readonly head: readonly Cell[]; readonly rows: readonly (readonly Cell[])[] };

/** A tab indents as far as this many spaces. */
const TAB = 4;
/** A heading, a quote or a rule begins at most this many spaces into its line. */
const INDENT_MAX = 3;
const HEADING_LEVELS = 6;
const FENCE_MIN = 3;
const RULE_MIN = 3;
/** Lists are shown one inside another this deep; what is nested deeper is listed at the last level. */
const LIST_LEVELS = 2;
/** Quotes are read one inside another this deep; deeper, a `>` is text. */
const QUOTE_LEVELS = 8;
/** An item's text begins after its marker and up to this many spaces. */
const GAP_MAX = 4;
/** `~~` strikes; a longer or shorter run of tildes is text. */
const STRUCK = 2;
/** How many unclosed markers of emphasis, and how many unclosed brackets, are remembered at a time. An older one
 * stays text, so that a marker looks back at a bounded number of them. */
const REMEMBERED = 8;
/** How deep bold, italic and struck text stand one in another, also through the text of a link. Markers that would
 * nest deeper are text, however many of them one run holds. */
const EMPHASIS_DEPTH = 8;

const SPACE = /\s/;
const PUNCTUATION = /[\p{P}\p{S}]/u;
const WORD = /[A-Za-z0-9]/;
/** What a backslash makes text of: ASCII punctuation. */
const ESCAPABLE = /[!-/:-@[-`{-~]/;
const ESCAPED = /\\([!-/:-@[-`{-~])/g;
const MARKER = /^([ \t]*)(?:([-*+])|(\d{1,9})([.)]))([ \t]+)(?=\S)/;
const TASK = /^\[([ xX])\](?:[ \t]+|$)/;
const AUTOLINK = /<([^\s<>]+)>/y;
const SCHEME = /https?:\/\//iy;
/** Where a bare address ends at the latest, and what does not belong to it when it stands at its end. */
const ADDRESS_END = /[\s<>"`[\]]/;
const TRAILING = /[?!.,:;*_~']/;

const text = (value: string): Inline => ({ kind: 'text', text: value });
const blank = (line: string): boolean => line.trim() === '';

/** The address a link may lead to, as the URL parser writes it: an absolute http or https address. `null` for
 * everything else, which is then never a link. */
function address(target: string): string | null {
  let url: URL;
  try { url = new URL(target); } catch { return null; }
  return url.protocol === 'http:' || url.protocol === 'https:' ? url.href : null;
}

// ── Inlines ──────────────────────────────────────────────────────────────────────────────────────────────────────
/** A run of `*`, `_` or `~~` that may begin or end emphasis. */
interface Mark { readonly kind: 'mark'; readonly char: string; readonly length: number; readonly opens: boolean; readonly closes: boolean }
type Piece = Inline | Mark;
/** An unclosed marker of emphasis: `count` of its characters are still unused, and stand as text at `at`. `inside`:
 * how deep the emphasis is that already stands after it. */
interface Opener { readonly char: string; count: number; readonly length: number; readonly closes: boolean; readonly at: number; inside: number }
/** How deep in emphasis a node is that holds any: kept beside the nodes, which do not say it. */
const depths = new WeakMap<Inline, number>();
const depthOf = (node: Inline): number => depths.get(node) ?? 0;
const deepest = (nodes: readonly Inline[]): number => nodes.reduce((depth, node) => Math.max(depth, depthOf(node)), 0);
/** An unclosed `[` or `![`, which stands as text at `at`. A bracketed link inside brackets is the link, and the
 * brackets around it are text (as CommonMark): `live` is false for a `[` that stands before a link. */
interface Bracket { readonly at: number; readonly image: boolean; live: boolean }

/** Adjacent texts as one, and none that is empty. */
function tidy(nodes: readonly Inline[]): Inline[] {
  const out: Inline[] = [];
  let run: string[] = [];
  const close = (): void => { if (run.length > 0) { out.push(text(run.join(''))); run = []; } };
  for (const node of nodes) {
    if (node.kind !== 'text') { close(); out.push(node); } else if (node.text !== '') run.push(node.text);
  }
  close();
  return out;
}
/** What the nodes read as. */
function plain(nodes: readonly Inline[]): string {
  const parts: string[] = [];
  for (const node of nodes) parts.push(node.kind === 'text' || node.kind === 'code' ? node.text : node.kind === 'target' ? ` (${node.text})` : plain(node.children));
  return parts.join('');
}
/** The nodes without their links. A bare address or an image in the text of a link is no second link: it is the
 * text it shows. */
function unlink(nodes: readonly Inline[]): Inline[] {
  const out: Inline[] = [];
  for (const node of nodes) {
    if (node.kind === 'link') for (const child of unlink(node.children)) out.push(child);
    else if (node.kind === 'strong' || node.kind === 'em' || node.kind === 'del') { const copy: Inline = { kind: node.kind, children: unlink(node.children) }; depths.set(copy, depthOf(node)); out.push(copy); }
    else out.push(node);
  }
  return tidy(out);
}
/** A link whose target is not an http or https address: its text, then the target when that says more. */
function dead(shown: readonly Inline[], target: string): readonly Inline[] {
  if (shown.length === 0) return [text(target)];
  return plain(shown) === target ? shown : [...shown, { kind: 'target', text: target }];
}
/** What `[inner](target)` or `![inner](target)` is, `href` being the address its target may lead to. An image is
 * never loaded: it is a link that shows its alternative text, or text. */
function linked(inner: readonly Inline[], image: boolean, target: string, href: string | null): readonly Inline[] {
  if (!image && href !== null) {
    const link: Inline = { kind: 'link', href, children: inner.length === 0 ? [text(target)] : unlink(inner) };
    depths.set(link, deepest(link.children));
    return [link];
  }
  if (!image) return dead(inner, target);
  const shown = plain(inner);
  return href === null ? dead(shown === '' ? [] : [text(shown)], target) : [{ kind: 'link', href, children: [text(shown === '' ? target : shown)] }];
}

/** Whether a run of a marker may begin or end emphasis, by what stands on either side of it (the rule of
 * CommonMark). An underscore inside a word does neither. */
function flanks(char: string, before: string, after: string): { opens: boolean; closes: boolean } {
  const left = !SPACE.test(after) && (!PUNCTUATION.test(after) || SPACE.test(before) || PUNCTUATION.test(before));
  const right = !SPACE.test(before) && (!PUNCTUATION.test(before) || SPACE.test(after) || PUNCTUATION.test(after));
  if (char !== '_') return { opens: left, closes: right };
  return { opens: left && (!right || PUNCTUATION.test(before)), closes: right && (!left || PUNCTUATION.test(after)) };
}
/** Whether an opener and a closing run make a pair. A run that could do both does not pair with one whose length
 * adds up with its own to a multiple of three (CommonMark), so that `*a**b*` is one emphasis. */
function pairs(opener: Opener, mark: Mark): boolean {
  if (opener.char !== mark.char) return false;
  return !((opener.closes || mark.opens) && (opener.length + mark.length) % 3 === 0 && (opener.length % 3 !== 0 || mark.length % 3 !== 0));
}
/** Pairs the markers of emphasis among the pieces. One that finds no partner is text. */
function emphasis(pieces: readonly Piece[]): Inline[] {
  const out: Inline[] = [], open: Opener[] = [];
  for (const piece of pieces) {
    if (piece.kind !== 'mark') {
      out.push(piece);
      for (const opener of open) opener.inside = Math.max(opener.inside, depthOf(piece));
      continue;
    }
    let left = piece.length;
    while (piece.closes && left > 0) {
      let found = open.length - 1;
      while (found >= 0 && !pairs(open[found]!, piece)) found--;
      // Emphasis around what is as deep as emphasis goes is not made: the rest of both runs is text.
      if (found < 0 || open[found]!.inside >= EMPHASIS_DEPTH) break;
      const opener = open[found]!, double = piece.char === '~' || (left >= 2 && opener.count >= 2), used = double ? 2 : 1;
      const made: Inline = { kind: piece.char === '~' ? 'del' : double ? 'strong' : 'em', children: tidy(out.splice(opener.at + 1)) };
      depths.set(made, opener.inside + 1);
      // What was opened inside and not closed there stays text.
      open.length = found + 1;
      opener.count -= used; left -= used;
      if (opener.count === 0) { out.pop(); open.pop(); } else out[opener.at] = text(opener.char.repeat(opener.count));
      out.push(made);
      for (const outer of open) outer.inside = Math.max(outer.inside, depthOf(made));
    }
    if (left === 0) continue;
    out.push(text(piece.char.repeat(left)));
    if (!piece.opens) continue;
    open.push({ char: piece.char, count: left, length: piece.length, closes: piece.closes, at: out.length - 1, inside: 0 });
    if (open.length > REMEMBERED) open.shift();
  }
  return tidy(out);
}

/** Where the next run of exactly `length` backticks begins at or after a place. Asked with places that only grow,
 * so every run is passed once. */
function backticks(source: string): (length: number, after: number) => number {
  const runs = new Map<number, number[]>(), passed = new Map<number, number>();
  for (let at = source.indexOf('`'); at >= 0;) {
    let end = at;
    while (source[end] === '`') end++;
    const same = runs.get(end - at);
    if (same === undefined) runs.set(end - at, [at]); else same.push(at);
    at = source.indexOf('`', end);
  }
  return (length, after) => {
    const same = runs.get(length);
    if (same === undefined) return -1;
    let next = passed.get(length) ?? 0;
    while (next < same.length && same[next]! < after) next++;
    passed.set(length, next);
    return next < same.length ? same[next]! : -1;
  };
}
/** The text of a code span: a line break in it is a space, and one space at each end goes when both are there. */
function spanText(source: string): string {
  const flat = source.replace(/\n/g, ' ');
  return flat.length > 1 && flat.startsWith(' ') && flat.endsWith(' ') && flat.trim() !== '' ? flat.slice(1, -1) : flat;
}
/** The target that `(…)` after a link's text names, and where it closes: told in one look for any opening
 * parenthesis, from the parenthesis that closes each one and the next white space after each place. A target holds
 * no white space, so a title after it is not understood, and neither is an empty target. */
function targets(source: string): (open: number) => { readonly target: string; readonly end: number } | null {
  const size = source.length, closing = new Int32Array(size).fill(-1), gap = new Int32Array(size + 1), unclosed: number[] = [];
  for (let at = 0; at < size; at++) {
    const char = source[at];
    if (char === '\\') at++;
    else if (char === '(') unclosed.push(at);
    else if (char === ')') { const open = unclosed.pop(); if (open !== undefined) closing[open] = at; }
  }
  gap[size] = size;
  for (let at = size - 1; at >= 0; at--) gap[at] = SPACE.test(source[at]!) ? at : gap[at + 1]!;
  return (open) => {
    const end = closing[open]!;
    if (end < 0 || gap[open + 1]! < end) return null;
    const written = source.slice(open + 1, end), target = (written.startsWith('<') && written.endsWith('>') ? written.slice(1, -1) : written).replace(ESCAPED, '$1');
    return target === '' ? null : { target, end };
  };
}

function inline(source: string): Inline[] {
  const size = source.length, pieces: Piece[] = [], open: Bracket[] = [];
  let closer: ReturnType<typeof backticks> | null = null, target: ReturnType<typeof targets> | null = null;
  // `from`: where the text begins that is not yet among the pieces.
  let from = 0, at = 0;
  const flush = (to: number): void => { if (to > from) pieces.push(text(source.slice(from, to))); };
  const bracket = (mark: string): void => {
    flush(at);
    pieces.push(text(mark));
    open.push({ at: pieces.length - 1, image: mark !== '[', live: true });
    if (open.length > REMEMBERED) open.shift();
    at = from = at + mark.length;
  };
  while (at < size) {
    const char = source[at]!;
    if (char === '\\') {
      if (at + 1 < size && ESCAPABLE.test(source[at + 1]!)) { flush(at); from = at + 1; at += 2; } else at++;
    } else if (char === '`') {
      let end = at;
      while (source[end] === '`') end++;
      closer ??= backticks(source);
      const close = closer(end - at, end);
      if (close < 0) { at = end; continue; }
      flush(at);
      pieces.push({ kind: 'code', text: spanText(source.slice(end, close)) });
      at = from = close + (end - at);
    } else if (char === '*' || char === '_' || char === '~') {
      let end = at;
      while (source[end] === char) end++;
      const { opens, closes } = flanks(char, at === 0 ? ' ' : source[at - 1]!, end === size ? ' ' : source[end]!);
      if ((char === '~' && end - at !== STRUCK) || (!opens && !closes)) { at = end; continue; }
      flush(at);
      pieces.push({ kind: 'mark', char, length: end - at, opens, closes });
      at = from = end;
    } else if (char === '[') bracket('[');
    else if (char === '!' && source[at + 1] === '[') bracket('![');
    else if (char === ']') {
      // The nearest unclosed bracket is closed here, as a link or as nothing.
      const opener = open.pop();
      const link = opener !== undefined && opener.live && source[at + 1] === '(' ? (target ??= targets(source))(at + 1) : null;
      if (opener === undefined || link === null) { at++; continue; }
      flush(at);
      const href = address(link.target), made = linked(emphasis(pieces.splice(opener.at + 1)), opener.image, link.target, href);
      pieces.pop();
      for (const node of made) pieces.push(node);
      if (href !== null && !opener.image) for (const earlier of open) if (!earlier.image) earlier.live = false;
      at = from = link.end + 1;
    } else if (char === '<') {
      AUTOLINK.lastIndex = at;
      const found = AUTOLINK.exec(source), href = found === null ? null : address(found[1]!);
      if (found === null || href === null) { at++; continue; }
      flush(at);
      pieces.push({ kind: 'link', href, children: [text(found[1]!)] });
      at = from = at + found[0].length;
    } else if (char === 'h' || char === 'H') {
      SCHEME.lastIndex = at;
      if ((at > 0 && WORD.test(source[at - 1]!)) || !SCHEME.test(source)) { at++; continue; }
      // A bare address runs to the next white space, quote or bracket, without the punctuation that ends it: a
      // closing parenthesis belongs to it only while one inside it is still open.
      let run = at, opened = 0, closed = 0;
      for (; run < size && !ADDRESS_END.test(source[run]!); run++) { if (source[run] === '(') opened++; else if (source[run] === ')') closed++; }
      let end = run;
      for (; end > at; end--) {
        const last = source[end - 1]!;
        if (last === ')' && closed > opened) closed--; else if (!TRAILING.test(last)) break;
      }
      const href = address(source.slice(at, end));
      // What is not an address after all is text to its end: it is not looked through again.
      if (href === null) { at = run; continue; }
      flush(at);
      pieces.push({ kind: 'link', href, children: [text(source.slice(at, end))] });
      at = from = end;
    } else at++;
  }
  flush(size);
  return emphasis(pieces);
}

// ── Blocks ───────────────────────────────────────────────────────────────────────────────────────────────────────
/** Where blocks are being read: how deep in lists and in quotes, and whether they are a quote's own blocks. A
 * quote that stands directly in a quote is the same quote: its blocks are that quote's. */
interface Context { readonly list: number; readonly quote: number; readonly quoting: boolean }
interface Fence { readonly mark: string; readonly length: number; readonly indent: number; readonly label: string }
interface Marker { readonly indent: number; readonly offset: number; readonly ordered: boolean; readonly start: number; readonly rest: string }

function indentOf(line: string): number {
  let columns = 0;
  for (let at = 0; at < line.length; at++) { if (line[at] === ' ') columns++; else if (line[at] === '\t') columns += TAB; else break; }
  return columns;
}
/** The line without its indentation, as far as `columns`. */
function dedent(line: string, columns: number): string {
  let at = 0;
  for (let done = 0; at < line.length && done < columns; at++) { if (line[at] === ' ') done++; else if (line[at] === '\t') done += TAB; else break; }
  return line.slice(at);
}
/** Where a line begins that is indented no further than a heading, a quote or a rule may be; -1 for another. */
function lead(line: string): number {
  let at = 0;
  while (at <= INDENT_MAX && line[at] === ' ') at++;
  return at > INDENT_MAX ? -1 : at;
}
/** The fence a line opens. Its label is the first word after it; backticks open none when another backtick follows
 * on the line, which is a code span. */
function fenceOf(line: string): Fence | null {
  let from = 0;
  while (line[from] === ' ' || line[from] === '\t') from++;
  const mark = line[from];
  if (mark !== '`' && mark !== '~') return null;
  let end = from;
  while (line[end] === mark) end++;
  const info = line.slice(end).trim();
  if (end - from < FENCE_MIN || (mark === '`' && info.includes('`'))) return null;
  return { mark, length: end - from, indent: indentOf(line), label: info.split(SPACE, 1)[0]! };
}
function closes(line: string, fence: Fence): boolean {
  const mark = line.trim();
  if (mark.length < fence.length) return false;
  for (let at = 0; at < mark.length; at++) if (mark[at] !== fence.mark) return false;
  return true;
}
/** A heading needs a space after its `#` and words after that; `#` at its end are not part of it. */
function headingOf(line: string): { readonly level: Level; readonly text: string } | null {
  const from = lead(line);
  if (from < 0) return null;
  let end = from;
  while (line[end] === '#') end++;
  if (end === from || end - from > HEADING_LEVELS || (line[end] !== ' ' && line[end] !== '\t')) return null;
  let words = line.slice(end).trim(), cut = words.length;
  while (cut > 0 && words[cut - 1] === '#') cut--;
  if (cut < words.length && (cut === 0 || words[cut - 1] === ' ' || words[cut - 1] === '\t')) words = words.slice(0, cut).trimEnd();
  return words === '' ? null : { level: (end - from) as Level, text: words };
}
function ruled(line: string): boolean {
  const from = lead(line), mark = line[from];
  if (from < 0 || (mark !== '-' && mark !== '*' && mark !== '_')) return false;
  let count = 0;
  for (let at = from; at < line.length; at++) { if (line[at] === mark) count++; else if (line[at] !== ' ' && line[at] !== '\t') return false; }
  return count >= RULE_MIN;
}
const quoted = (line: string): boolean => line[lead(line)] === '>';
/** The line without the `>` it begins with: one of them, and one space after it. */
function unquote(line: string): string {
  const mark = lead(line);
  return line.slice(mark + (line[mark + 1] === ' ' ? 2 : 1));
}
/** The marker an item begins with. An item has text on the line of its marker. */
function markerOf(line: string): Marker | null {
  const found = MARKER.exec(line);
  if (found === null) return null;
  const indent = indentOf(found[1]!), gap = found[5]!.length, mark = found[0].length - found[1]!.length - gap;
  // Further in than an item's text may begin, the spaces after the first belong to the text.
  const kept = gap > GAP_MAX ? gap - 1 : 0;
  return { indent, offset: indent + mark + gap - kept, ordered: found[3] !== undefined, start: found[3] === undefined ? 1 : Number(found[3]), rest: line.slice(found[0].length - kept) };
}
/** The cells of a table's row, or `null` for a line without a pipe. `\|` is a pipe inside a cell; the pipes at a
 * row's ends stand around it. */
function rowOf(line: string): string[] | null {
  const cells: string[] = [];
  let parts: string[] = [], from = 0;
  for (let at = line.indexOf('|'); at >= 0; at = line.indexOf('|', at + 1)) {
    if (line[at - 1] === '\\') { parts.push(line.slice(from, at - 1), '|'); from = at + 1; continue; }
    parts.push(line.slice(from, at));
    cells.push(parts.join('').trim());
    parts = []; from = at + 1;
  }
  if (cells.length === 0) return null;
  parts.push(line.slice(from));
  cells.push(parts.join('').trim());
  const first = cells[0] === '' ? 1 : 0, last = cells.length - (cells[cells.length - 1] === '' ? 1 : 0);
  return last > first ? cells.slice(first, last) : [''];
}
/** How a delimiter row aligns its columns, or `null` for a line that is none. */
function alignOf(line: string): Align[] | null {
  const cells = rowOf(line);
  if (cells === null) return null;
  const out: Align[] = [];
  for (const cell of cells) {
    const left = cell.startsWith(':'), right = cell.length > 1 && cell.endsWith(':');
    let dashes = 0;
    for (let at = left ? 1 : 0; at < cell.length - (right ? 1 : 0); at++) { if (cell[at] !== '-') return null; dashes++; }
    if (dashes === 0) return null;
    out.push(!right ? 'left' : left ? 'center' : 'right');
  }
  return out;
}
/** A table begins where a row of cells stands over a delimiter row of as many. */
function tableAt(lines: readonly string[], at: number): { readonly head: readonly string[]; readonly align: readonly Align[] } | null {
  if (at + 1 >= lines.length) return null;
  const head = rowOf(lines[at]!), align = head === null ? null : alignOf(lines[at + 1]!);
  return head === null || align === null || head.length !== align.length ? null : { head, align };
}
/** Whether something other than a paragraph begins at a line: it then ends the paragraph before it without a
 * blank line between them. A numbered item does so only as number 1 (CommonMark): a line of prose may begin with
 * a year and a full stop. */
function begins(lines: readonly string[], at: number, context: Context): boolean {
  const line = lines[at]!, marker = context.list < LIST_LEVELS ? markerOf(line) : null;
  return fenceOf(line) !== null || headingOf(line) !== null || ruled(line) || (context.quote < QUOTE_LEVELS && quoted(line)) || (marker !== null && (!marker.ordered || marker.start === 1)) || tableAt(lines, at) !== null;
}

/** The list that begins at `from` with `first`, and the line after it. An item holds the lines after its marker
 * that are indented further than the marker, blank lines between them included. At the last level every marker
 * begins an item of this list, however far it is indented: what is nested deeper is listed here. */
function list(lines: readonly string[], from: number, first: Marker, context: Context): { readonly block: Block; readonly next: number } {
  const flat = context.list === LIST_LEVELS - 1, inside = { list: context.list + 1, quote: context.quote, quoting: false }, items: Item[] = [];
  let at = from, next = from;
  for (let marker: Marker | null = first; marker !== null;) {
    const task = TASK.exec(marker.rest), own = [task === null ? marker.rest : marker.rest.slice(task[0].length)];
    // In a fence a line that looks like a marker is code.
    let fence = flat ? fenceOf(own[0]!) : null;
    next = at + 1;
    for (;;) {
      let line = next;
      while (line < lines.length && blank(lines[line]!)) line++;
      if (line === lines.length || indentOf(lines[line]!) <= (flat ? Math.min(first.indent, marker.indent) : marker.indent)) break;
      if (flat && fence === null && markerOf(lines[line]!) !== null) break;
      for (; next < line; next++) own.push('');
      const held = dedent(lines[line]!, marker.offset);
      if (flat) fence = fence === null ? fenceOf(held) : closes(held, fence) ? null : fence;
      own.push(held);
      next = line + 1;
    }
    items.push({ done: task === null ? null : task[1] !== ' ', blocks: blocks(own, inside) });
    // The list goes on where, after blank lines or none, an item of its sort follows.
    let line = next;
    while (line < lines.length && blank(lines[line]!)) line++;
    const following = line < lines.length && !ruled(lines[line]!) ? markerOf(lines[line]!) : null;
    marker = following !== null && following.ordered === first.ordered ? following : null;
    at = line;
  }
  return { block: { kind: 'list', ordered: first.ordered, start: first.start, items }, next };
}

function blocks(lines: readonly string[], context: Context): Block[] {
  const out: Block[] = [];
  for (let at = 0; at < lines.length;) {
    const line = lines[at]!;
    if (blank(line)) { at++; continue; }
    const fence = fenceOf(line);
    if (fence !== null) {
      // A fence that is never closed runs to the end.
      const code: string[] = [];
      for (at++; at < lines.length && !closes(lines[at]!, fence); at++) code.push(dedent(lines[at]!, fence.indent));
      at++;
      out.push({ kind: 'code', label: fence.label, text: code.join('\n') });
      continue;
    }
    const heading = headingOf(line);
    if (heading !== null) { out.push({ kind: 'heading', level: heading.level, children: inline(heading.text) }); at++; continue; }
    if (ruled(line)) { out.push({ kind: 'rule' }); at++; continue; }
    if (context.quote < QUOTE_LEVELS && quoted(line)) {
      // A quote is the lines that begin with `>`, each without that one marker, read like any text: what is in
      // a fence there, or a quote of the next level, is decided where everything else is.
      const from = at, held: string[] = [];
      for (; at < lines.length && quoted(lines[at]!); at++) held.push(unquote(lines[at]!));
      const inner = blocks(held, { list: context.list, quote: context.quote + 1, quoting: true });
      if (context.quoting) for (const block of inner) out.push(block);
      // A quote of nothing is shown as it was written.
      else out.push(inner.length === 0 ? paragraph(lines.slice(from, at)) : { kind: 'quote', blocks: inner });
      continue;
    }
    const marker = context.list < LIST_LEVELS ? markerOf(line) : null;
    if (marker !== null) { const found = list(lines, at, marker, context); out.push(found.block); at = found.next; continue; }
    const table = tableAt(lines, at);
    if (table !== null) {
      // Its rows go on until a blank line or a line without a pipe; in a quote also until a line that begins a
      // deeper quote, which is that quote's. Outside a quote a row may begin with `>`. A row has the cells it
      // supplies, as many as the head has at most: none is made for what it leaves out, so that a table costs
      // no more than its text.
      const cells = (row: readonly string[]): Cell[] => row.slice(0, table.align.length).map((source, column) => ({ align: table.align[column]!, children: inline(source) }));
      const rows: Cell[][] = [];
      for (at += 2; at < lines.length; at++) { const row = rowOf(lines[at]!); if (row === null || (context.quote > 0 && context.quote < QUOTE_LEVELS && quoted(lines[at]!))) break; rows.push(cells(row)); }
      out.push({ kind: 'table', head: cells(table.head), rows });
      continue;
    }
    const from = at;
    for (at++; at < lines.length && !blank(lines[at]!) && !begins(lines, at, context); at++);
    out.push(paragraph(lines.slice(from, at)));
  }
  return out;
}
/** A line break inside a paragraph stays one. */
const paragraph = (lines: readonly string[]): Block => ({ kind: 'paragraph', children: inline(lines.map((line) => line.trim()).join('\n')) });

/** The blocks of a text. Total: it returns for every string. */
export function parse(source: string): Block[] {
  return blocks(source.replace(/\r\n?/g, '\n').split('\n'), { list: 0, quote: 0, quoting: false });
}

let parses = 0;
/** How many texts have been parsed for the view so far: what the tests of `Parsed` count. */
export const parseCount = (): number => parses;
/** A parsed text. `made` numbers the parsing: no two have the same, and it says nothing of the text. */
export interface Reading { readonly made: number; readonly blocks: readonly Block[] }
/** The parsed texts that are on screen. A text is parsed when it is first asked for and kept while every rendering
 * asks for it again: a snapshot that brings one new message parses that message and nothing else. */
export class Parsed {
  private held = new Map<string, Reading>();
  private asked = new Map<string, Reading>();
  of(source: string): Reading {
    let found = this.asked.get(source) ?? this.held.get(source);
    if (found === undefined) found = { made: ++parses, blocks: parse(source) };
    this.asked.set(source, found);
    return found;
  }
  /** After a rendering: forgets the texts it did not ask for. */
  sweep(): void { this.held = this.asked; this.asked = new Map(); }
}
