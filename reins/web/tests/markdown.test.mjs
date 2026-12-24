// Rules of the Markdown parser (src/markdown.ts), on the tree it returns. Runs on the compiled module in .cache/test.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { parse, parseCount, Parsed } from '../.cache/test/web/src/markdown.js';
import { TAIL_SIZE } from '../.cache/test/web/src/model.js';

// The tree, written as it reads: a string is a text node.
const kids = (nodes) => nodes.map((node) => (typeof node === 'string' ? { kind: 'text', text: node } : node));
const p = (...children) => ({ kind: 'paragraph', children: kids(children) });
const h = (level, ...children) => ({ kind: 'heading', level, children: kids(children) });
const fence = (label, text) => ({ kind: 'code', label, text });
const ul = (...items) => ({ kind: 'list', ordered: false, start: 1, items });
const ol = (start, ...items) => ({ kind: 'list', ordered: true, start, items });
const li = (...blocks) => ({ done: null, blocks });
const task = (done, ...blocks) => ({ done, blocks });
const quote = (...blocks) => ({ kind: 'quote', blocks });
const hr = { kind: 'rule' };
const table = (align, head, ...rows) => { const cells = (row) => row.map((cell, column) => ({ align: align[column], children: kids(cell) })); return { kind: 'table', head: cells(head), rows: rows.map(cells) }; };
const code = (text) => ({ kind: 'code', text });
const b = (...children) => ({ kind: 'strong', children: kids(children) });
const i = (...children) => ({ kind: 'em', children: kids(children) });
const s = (...children) => ({ kind: 'del', children: kids(children) });
const a = (href, ...children) => ({ kind: 'link', href, children: kids(children) });
const target = (text) => ({ kind: 'target', text });
const reads = (source, ...blocks) => assert.deepEqual(parse(source), blocks, JSON.stringify(source));
/** Every node of a tree, blocks and inlines, in the order they are read. */
function* nodes(list) {
  for (const node of list) {
    yield node;
    for (const inner of [node.children, node.blocks, ...(node.items ?? []).map((item) => item.blocks), ...[...(node.head ?? []), ...(node.rows ?? []).flat()].map((cell) => cell.children)]) if (inner !== undefined) yield* nodes(inner);
  }
}
const links = (source) => [...nodes(parse(source))].filter((node) => node.kind === 'link').map((node) => node.href);
/** How much a tree holds (blocks, items, rows, cells and inlines), how deep its nodes stand one in another, and
 * how deep its bold, italic and struck text. */
function weigh(tree) {
  let count = 0, depth = 0, emphasis = 0;
  const walk = (list, at, marked) => {
    for (const node of list) {
      const inside = marked + (['strong', 'em', 'del'].includes(node.kind) ? 1 : 0);
      count += 1 + (node.items ?? []).length + (node.rows ?? []).length + [...(node.head ?? []), ...(node.rows ?? []).flat()].length;
      depth = Math.max(depth, at); emphasis = Math.max(emphasis, inside);
      for (const inner of [node.children, node.blocks, ...(node.items ?? []).map((item) => item.blocks), ...[...(node.head ?? []), ...(node.rows ?? []).flat()].map((cell) => cell.children)]) if (inner !== undefined) walk(inner, at + 1, inside);
    }
  };
  walk(tree, 1, 0);
  return { count, depth, emphasis };
}
// A quote, a list in it, a quote in its item, a list in that, a quote in its item and what stands there; then a
// link, emphasis as deep as it goes, and its text.
const EMPHASIS_DEPTH = 8, TREE_DEPTH = 6 + 1 + EMPHASIS_DEPTH + 1;
/** A tree holds no more than five nodes for every four units of its text, and is no deeper than the constructs
 * allow. The densest text is a table of two columns of one letter: its row `a|b` with its line end, four units,
 * is a row, two cells and two texts. The two more are for a text of one character, a paragraph and a text. */
const bounded = (source, tree) => {
  const { count, depth, emphasis } = weigh(tree), about = JSON.stringify(source.length > 200 ? `${source.slice(0, 200)}…` : source);
  assert.ok(count * 4 <= source.length * 5 + 2 * 4, `${count} nodes for ${source.length} units: ${about}`);
  assert.ok(depth <= TREE_DEPTH && emphasis <= EMPHASIS_DEPTH, `nodes ${depth} deep, emphasis ${emphasis} deep: ${about}`);
};

test('a paragraph ends at a blank line, and a line break inside it stays one', () => {
  reads('one\ntwo\r\nthree\n\n\nfour', p('one\ntwo\nthree'), p('four'));
  reads('  indented\n\tas well  ', p('indented\nas well'));
  reads('');
  reads(' \n\t\n');
});

test('a heading is # to ###### before a space and words; anything else with # is text', () => {
  reads('# One\n###### Six **bold**', h(1, 'One'), h(6, 'Six ', b('bold')));
  reads('####### seven\n#tag\n#', p('####### seven\n#tag\n#'));
  reads('## Closed ##\n## C#', h(2, 'Closed'), h(2, 'C#'));
  // Directly under a line of text, without a blank line.
  reads('Summary\n### Details\nmore', p('Summary'), h(3, 'Details'), p('more'));
});

test('a fence holds text until a fence of its character that is at least as long, or until the end', () => {
  reads('```ts\nconst a = "**b**";\n\n- [x](y)\n```\nafter', fence('ts', 'const a = "**b**";\n\n- [x](y)'), p('after'));
  reads('~~~sh the rest is not shown\nls\n~~~~', fence('sh', 'ls'));
  // A shorter fence and a fence of the other character are code; never closed, the block runs to the end.
  reads('before\n````\n```\n~~~~\n# no heading\n', p('before'), fence('', '```\n~~~~\n# no heading\n'));
  reads('  ```\n    two deeper\n  ```', fence('', '  two deeper'));
  reads('```one``` line', p(code('one'), ' line'));
});

test('a list is of bullets or of numbers, and keeps the number it begins with', () => {
  reads('- a\n* b\n+ c', ul(li(p('a')), li(p('b')), li(p('c'))));
  reads('3. three\n4. four\n\n1) one', ol(3, li(p('three')), li(p('four')), li(p('one'))));
  reads('- bullet\n1. number', ul(li(p('bullet'))), ol(1, li(p('number'))));
  // Directly under a line of text; and what only looks like a marker.
  reads('Findings:\n- one\n- two\nafter', p('Findings:'), ul(li(p('one')), li(p('two'))), p('after'));
  reads('-\n-- no\n+1\n1.5 times\n2026.', p('-\n-- no\n+1\n1.5 times\n2026.'));
  reads('* item beside **bold**\n* 2 * 3', ul(li(p('item beside ', b('bold'))), li(p('2 * 3'))));
  // Under a line of text a number begins a list only as 1: a line of prose may begin with a year.
  reads('Released in\n2026. It was late.', p('Released in\n2026. It was late.'));
  reads('Steps:\n1. First\n2. Second', p('Steps:'), ol(1, li(p('First')), li(p('Second'))));
  // A number has nine digits at most.
  reads('123456789. nine', ol(123456789, li(p('nine'))));
  reads('1234567890. ten', p('1234567890. ten'));
});

test('an item holds what is indented under it; a list under an item is a sub-list, and deeper lists are items of that', () => {
  reads('- one\n  - sub\n    - deeper\n      - deepest\n        still deepest\n  - sub two\n- two',
    ul(li(p('one'), ul(li(p('sub')), li(p('deeper')), li(p('deepest\nstill deepest')), li(p('sub two')))), li(p('two'))));
  reads('1. a\n  - under a number, two spaces in', ol(1, li(p('a'), ul(li(p('under a number, two spaces in'))))));
  reads('1. First:\n\n   ```sh\n   make x\n   ```\n\n   Then check.\n\n2. Second.', ol(1, li(p('First:'), fence('sh', 'make x'), p('Then check.')), li(p('Second.'))));
  reads('- item\n  goes on\nnot indented', ul(li(p('item\ngoes on'))), p('not indented'));
  // In a sub-item, a line of a fence that looks like a marker is code.
  reads('- a\n  - b\n    ```\n    - c\n    ```\n  - d', ul(li(p('a'), ul(li(p('b'), fence('', '- c')), li(p('d'))))));
  // Also when the fence opens on the line of a task's box.
  reads('- parent\n  - [x] ~~~yaml\n    - off\n    ~~~\n  - next', ul(li(p('parent'), ul(task(true, fence('yaml', '- off')), li(p('next'))))));
});

test('a task is an item that begins with a box, ticked or not', () => {
  reads('- [x] done\n- [ ] open\n1. [X] numbered\n- [y] no box\n- [x]no space', ul(task(true, p('done')), task(false, p('open'))), ol(1, task(true, p('numbered'))), ul(li(p('[y] no box')), li(p('[x]no space'))));
});

test('a quote is the lines that begin with >; a quote inside it is the same quote', () => {
  reads('> said **so**\n> twice\nafter', quote(p('said ', b('so'), '\ntwice')), p('after'));
  // Lines of a deeper quote are blocks of their own in the one quote.
  reads('> outer\n> > inner\n>> again\n>\n> - item', quote(p('outer'), p('inner\nagain'), ul(li(p('item')))));
  reads('> a\n> > b\n> c', quote(p('a'), p('b'), p('c')));
  reads('- > in an item', ul(li(quote(p('in an item')))));
  reads('> - > in an item of a quote', quote(ul(li(quote(p('in an item of a quote'))))));
  reads('>\n> \n> >', p('>\n>\n> >'));
  // A line loses one `>` for each quote it stands in, and what is left is read like any text: a `>` of code stays.
  reads('> ~~~sh\n> > output.txt\n> ~~~\n> > again a quote', quote(fence('sh', '> output.txt'), p('again a quote')));
  reads('> > ```\n> > > deeper\n> > ```', quote(fence('', '> deeper')));
  reads('> - ~~~sh\n>   >   output.txt\n>   ~~~', quote(ul(li(fence('sh', '>   output.txt')))));
  // The fence that closes in a list item opens nothing: the next fence is code, and an address in it is text.
  const two = '> - ~~~sh\n>   echo ok\n>   ~~~\n> > ~~~sh\n> > https://example.org\n> > ~~~';
  reads(two, quote(ul(li(fence('sh', 'echo ok'))), fence('sh', 'https://example.org')));
  assert.deepEqual(links(two), []);
  // Quotes are read eight deep; a `>` beyond that is text.
  reads(`${'> '.repeat(8)}eight`, quote(p('eight')));
  reads(`${'> '.repeat(11)}eleven\n${'>'.repeat(9)} nine`, quote(p('> > > eleven\n> nine')));
});

test('a rule is three or more of -, * or _ on a line of their own', () => {
  reads('---\n***\n_____\n* * *', hr, hr, hr, hr);
  reads('--\n_ _\n--- x', p('--\n_ _\n--- x'));
  reads('text\n---\ntext', p('text'), hr, p('text'));
});

test('a table is a row of cells over a delimiter row of as many, then rows until a blank line or a line without a pipe', () => {
  reads('| a | b | c |\n|:--|:-:|--:|\n| 1 | 2 |\n| 3 | 4 | 5 | 6 |\n| x \\| y | `c` | **b** |\nno pipe',
    table(['left', 'center', 'right'], [['a'], ['b'], ['c']], [['1'], ['2']], [['3'], ['4'], ['5']], [['x | y'], [code('c')], [b('b')]]), p('no pipe'));
  reads('Results:\na | b\n- | -\n1 | 2\n\nafter', p('Results:'), table(['left', 'left'], [['a'], ['b']], [['1'], ['2']]), p('after'));
  // Without a delimiter row, or with one of another width, it is a paragraph.
  reads('| a | b |\n| 1 | 2 |', p('| a | b |\n| 1 | 2 |'));
  reads('| a | b |\n|---|', p('| a | b |\n|---|'));
  reads('a \\| b\n---|---', p('a | b\n---|---'));
  // In a quote a line of a deeper quote is no row, though it holds a pipe: it is read as the quote it begins.
  // Outside a quote a row may begin with `>`.
  reads('> | Check | Result |\n> |---|---|\n> > | tests | FAILED |', quote(table(['left', 'left'], [['Check'], ['Result']]), p('| tests | FAILED |')));
  reads('a | b\n--|--\n> x | y', table(['left', 'left'], [['a'], ['b']], [['> x'], ['y']]));
  reads('Latency | Action\n---|---\n> 500 ms | Alert', table(['left', 'left'], [['Latency'], ['Action']], [['> 500 ms'], ['Alert']]));
});

test('a table holds the cells its rows supply, as many as its head has at most, and none for what a row leaves out', () => {
  const dense = `a|b\n-|-\n${'a|b\n'.repeat(10)}`;
  bounded(dense, parse(dense));
  const COLUMNS = 500, ROWS = 2000, source = `${'x|'.repeat(COLUMNS)}\n${'---|'.repeat(COLUMNS)}\n${'|\n'.repeat(ROWS)}`, tree = parse(source);
  assert.deepEqual([tree.length, tree[0].kind, tree[0].head.length, tree[0].rows.length, new Set(tree[0].rows.map((row) => row.length)).size, tree[0].rows[0].length], [1, 'table', COLUMNS, ROWS, 1, 1]);
  bounded(source, tree);
});

test('bold, italic and struck text nest no deeper than a bound, however many markers one run holds', () => {
  const RUN = 60000, run = `${'*'.repeat(RUN)}x${'*'.repeat(RUN)}`;
  // Alone, as the text of a link, with emphasis around that link, and of another marker inside struck text.
  for (const source of [run, `[${run}](https://ok.example)`, `**[${run}](https://ok.example)**`, `~~${'_'.repeat(RUN)}x${'_'.repeat(RUN)}~~`]) {
    const tree = parse(source), { emphasis } = weigh(tree);
    assert.equal(emphasis, EMPHASIS_DEPTH, `${source.slice(0, 12)}…`);
    bounded(source, tree);
  }
  assert.deepEqual(links(`[${run}](https://ok.example)`), ['https://ok.example/']);
  // The markers that are left over are text.
  reads(`${'*'.repeat(17)}x${'*'.repeat(17)}`, p('*', b(b(b(b(b(b(b(b('x')))))))), '*'));
  reads('**a [*b*](https://ok.example) c**', p(b('a ', a('https://ok.example/', i('b')), ' c')));
});

test('a code span is closed by as many backticks as opened it; what is in it is text', () => {
  reads('Use `a*b*` and ``a ` b`` and `` ` ``', p('Use ', code('a*b*'), ' and ', code('a ` b'), ' and ', code('`')));
  reads('`never closed and `` two', p('`never closed and `` two'));
  reads('`one\nline`', p(code('one line')));
});

test('bold, italic and struck text; an underscore only at the edges of words', () => {
  reads('**bold** __bold__ *it* _it_ ~~gone~~', p(b('bold'), ' ', b('bold'), ' ', i('it'), ' ', i('it'), ' ', s('gone')));
  reads('***both*** **a *b* c** *a **b***', p(i(b('both')), ' ', b('a ', i('b'), ' c'), ' ', i('a ', b('b'))));
  reads('snake_case_names, __init__.py and _edge_case_', p('snake_case_names, ', b('init'), '.py and ', i('edge_case')));
  reads('2 * 3 * 4 and a ~ b ~ c and ~one~', p('2 * 3 * 4 and a ~ b ~ c and ~one~'));
  reads('**bold**, *it*.', p(b('bold'), ', ', i('it'), '.'));
});

test('a marker that is never closed is text, and a backslash makes punctuation text', () => {
  reads('**open *and _never ~~closed', p('**open *and _never ~~closed'));
  reads('*a **b*', p('*a *', i('b')));
  reads('\\*not\\* \\[x\\](y) \\`c\\` \\# a\\b \\\\', p('*not* [x](y) `c` # a\\b \\'));
  reads('\\# no heading\n\\- no item', p('# no heading\n- no item'));
});

test('raw HTML and character references are text', () => {
  reads('<b>bold</b> &amp; &#60; <img src=x onerror=alert(1)>\n<script>alert(1)</script>', p('<b>bold</b> &amp; &#60; <img src=x onerror=alert(1)>\n<script>alert(1)</script>'));
});

test('a link is [text](target), <address> or a bare address, with the address as the URL parser writes it', () => {
  reads('[the notes](https://ok.example/docs#a) <https://ok.example/b> https://ok.example/c',
    p(a('https://ok.example/docs#a', 'the notes'), ' ', a('https://ok.example/b', 'https://ok.example/b'), ' ', a('https://ok.example/c', 'https://ok.example/c')));
  reads('[**bold** `code`](http://ok.example)', p(a('http://ok.example/', b('bold'), ' ', code('code'))));
  // Brackets in the text, parentheses in the target; and no text at all.
  reads('[a [b] c](https://ok.example/a(b))', p(a('https://ok.example/a(b)', 'a [b] c')));
  reads('[](https://ok.example/x)', p(a('https://ok.example/x', 'https://ok.example/x')));
  // What the page would otherwise resolve against its own address is written out.
  reads('[x](https:ok.example/p)', p(a('https://ok.example/p', 'x')));
  // A bare address in a link's text is no second link. A bracketed link inside brackets is the link, and the
  // brackets around it are text.
  reads('[see https://in.example now](https://out.example/)', p(a('https://out.example/', 'see https://in.example now')));
  reads('[a [b](https://in.example/) c](https://out.example/)', p('[a ', a('https://in.example/', 'b'), ' c](', a('https://out.example/', 'https://out.example/'), ')'));
});

test('a bare address ends before the punctuation that follows it', () => {
  reads('See https://ok.example/a. Then', p('See ', a('https://ok.example/a', 'https://ok.example/a'), '. Then'));
  reads('(https://ok.example/a(b)), https://ok.example/x, and **https://ok.example/y**!',
    p('(', a('https://ok.example/a(b)', 'https://ok.example/a(b)'), '), ', a('https://ok.example/x', 'https://ok.example/x'), ', and ', b(a('https://ok.example/y', 'https://ok.example/y')), '!'));
  reads('HTTPS://OK.example/Up xhttps://no.example', p(a('https://ok.example/Up', 'HTTPS://OK.example/Up'), ' xhttps://no.example'));
});

test('only an http or https address that the URL parser accepts is ever a link', () => {
  const never = ['javascript:alert(1)', 'JaVaScRiPt:alert(1)', 'data:text/html,<b>x</b>', 'vbscript:x', '//host/path', '/path', 'src/app.ts', '#part', '?q=1', 'file:///etc/hosts', 'mailto:a@b',
    'ftp://host/x', 'blob:https://ok.example/1', 'view-source:https://ok.example', 'http://', 'https://', 'https://[bad', 'https//ok.example'];
  for (const address of never) {
    for (const source of [`[text](${address})`, `![alt](${address})`, `<${address}>`, `see ${address} here`, `[text](<${address}>)`]) {
      // An http address inside one of these may still be linked, as the bare address it is: nothing else is.
      const found = links(source).filter((href) => !(address.includes('https://ok.example') && href.startsWith('https://ok.example')));
      assert.deepEqual(found, [], `${source} → ${JSON.stringify(found)}`);
    }
  }
  // White space before or inside a scheme, which a URL parser drops: the target is then no target at all.
  for (const source of ['[x]( javascript:alert(1))', '[x](java\tscript:alert(1))', '[x](\njavascript:alert(1))', '[x](javascript:alert(1) "title")']) assert.deepEqual(links(source), [], source);
  assert.deepEqual(links('[a](https://ok.example/a(b)) [b](http://ok.example) [c](HTTPS://ok.example./) <https://ok.example/d> https://ok.example/e.'),
    ['https://ok.example/a(b)', 'http://ok.example/', 'https://ok.example./', 'https://ok.example/d', 'https://ok.example/e']);
});

test('a link that is not followed is its text, then its target when that says more; an image is a link with its alternative text, or text', () => {
  reads('[export.ts](src/billing/export.ts) and [x](javascript:alert(1))', p('export.ts', target('src/billing/export.ts'), ' and x', target('javascript:alert(1)')));
  reads('[./same](./same) [](./empty) [text]()', p('./same ./empty [text]()'));
  reads('![Rows per day](https://ok.example/rows.png) ![](https://ok.example/none.png)', p(a('https://ok.example/rows.png', 'Rows per day'), ' ', a('https://ok.example/none.png', 'https://ok.example/none.png')));
  reads('![a *chart*](charts/rows.png) ![](charts/none.png)', p('a chart', target('charts/rows.png'), ' charts/none.png'));
  // An image in a link's text is no second link: the link shows its alternative text.
  reads('[![build](https://ok.example/badge.svg)](https://ok.example/ci)', p(a('https://ok.example/ci', 'build')));
});

// A seeded generator (mulberry32), so that a failure can be run again.
function random(seed) {
  let state = seed;
  return () => { state = (state + 0x6d2b79f5) | 0; let t = Math.imul(state ^ (state >>> 15), 1 | state); t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t; return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
}
const KINDS = new Set(['paragraph', 'heading', 'code', 'list', 'quote', 'rule', 'table', 'text', 'strong', 'em', 'del', 'link', 'target']);
const TOKENS = ['*', '**', '_', '__', '~~', '*'.repeat(40), '_'.repeat(40), '- - ', '> ', '\n> ', '\n> > ', '\n>', 'a|b\n', '-|-\n', '-|', '`', '``', '```', '[', ']', '(', ')', '](', '![', '|', '>', '#', '-', '+', '1.', '\\', '<', '>', '!', ':', ' ', ' ', '  ', '\n', '\n', '\n\n', '\t',
  'a', 'b', 'word', 'snake_case', '|---|', '- [ ] ', '- [x] ', '---', 'https://ok.example/p', 'http://', 'javascript:alert(1)', 'data:text/html,x', '//host', 'file:///x', '<b>', '&amp;', '\r\n'];

test('every text parses: generated texts of markers and letters give trees of the known node kinds, no larger than their text and of bounded depth, with links to http and https only', () => {
  const next = random(20261224), started = performance.now();
  let slowest = 0;
  for (let run = 0; run < 4000; run++) {
    const source = Array.from({ length: Math.floor(next() * 120) }, () => TOKENS[Math.floor(next() * TOKENS.length)]).join('');
    const before = performance.now(), tree = parse(source);
    slowest = Math.max(slowest, performance.now() - before);
    for (const node of nodes(tree)) {
      assert.ok(KINDS.has(node.kind), `${JSON.stringify(source)} → a node of kind ${node.kind}`);
      if (node.kind === 'link') assert.match(node.href, /^https?:\/\//, JSON.stringify(source));
    }
    assert.deepEqual(parse(source), tree, `the same text gives the same tree: ${JSON.stringify(source)}`);
    bounded(source, tree);
  }
  assert.ok(slowest < 200 && performance.now() - started < 20_000, `slowest ${slowest.toFixed(1)} ms, all ${(performance.now() - started).toFixed(0)} ms`);
});

const fill = (unit, size) => unit.repeat(Math.ceil(size / unit.length)).slice(0, size);
/** Lines made by `line(0)`, `line(1)`, … until they fill `size`. */
const stairs = (size, line) => { const lines = []; for (let step = 0, used = 0; used < size; step++) { lines.push(line(step)); used += lines[step].length + 1; } return lines.join('\n').slice(0, size); };
// Texts that make a parser look back or ahead from every marker: each is hard for some way of parsing that is not linear.
const HARD = [
  ...['*', '_', '[', '`', '|', '>', ']', '(', '~', '#', '-', '![', '](', '[](', '\\', '<'].map((marker) => (size) => fill(marker, size)),
  ...['a*', '*a ', ' _a', '**a ', '~~a ', '[a](', '[a](b ', '![a', '<a', 'http://%', 'https://a(', '*a**b***c ', '*_`[|>', '> > > a\n', '- a\n\n\n', '|a|b|\n', '|-|-|\n', '```\n', '\\`'].map((unit) => (size) => fill(unit, size)),
  (size) => fill('[', size / 2) + fill('](x)', size / 2),
  (size) => fill('[a', size / 2) + fill('](x)', size / 2),
  (size) => fill('![', size / 3) + fill('](https://ok.example)', (size * 2) / 3),
  (size) => fill('[a](', size / 2) + ' ' + fill(')', size / 2),
  (size) => fill('*a ', size / 2) + fill('a* ', size / 2),
  (size) => fill('*a ', size / 2) + fill('a_ ', size / 2),
  (size) => `https://a${fill(')', size)}`,
  (size) => `# a${fill(' ', size)}x`,
  (size) => stairs(size, (step) => `a${'`'.repeat(step + 1)}`).replace(/\n/g, ' '),
  (size) => stairs(size, (step) => `${' '.repeat(step)}- x`),
  (size) => fill(`${'> '.repeat(50)}a\n`, size),
  (size) => fill(`${'>'.repeat(50)} - ~~~\n`, size),
  (size) => `- a\n${fill('  - b\n    ```\n    - c\n    ```\n', size)}`,
];
/** The shortest of some runs, in milliseconds: one run alone may have been interrupted. */
const timed = (source, runs) => Math.min(...Array.from({ length: runs }, () => { const before = performance.now(); parse(source); return performance.now() - before; }));

test('parsing takes time in proportion to the text: 8,000 markers take milliseconds, and the longest text a page holds no more than its share', () => {
  // A parser that looked through the text again from every marker would need a second for the short text and
  // minutes for the long one, which is then not waited for.
  const MARKERS = 8000, SHORT_MS = 25, LONG_MS = 1000, slow = [];
  for (const make of HARD) {
    const short = timed(make(MARKERS), 3), long = short > SHORT_MS ? Infinity : timed(make(TAIL_SIZE), 1);
    if (short > SHORT_MS || long > LONG_MS) slow.push(`${JSON.stringify(make(24))}: ${short.toFixed(1)} ms for ${MARKERS}, ${long.toFixed(0)} ms for ${TAIL_SIZE}`);
  }
  assert.deepEqual(slow, []);
  // Runs of backticks of every length up to some 2,900, none with a partner: looking ahead from each of them
  // takes that many times longer, which shows only in a text this long.
  const runs = timed(stairs(16 * TAIL_SIZE, (step) => `a${'`'.repeat(step + 1)}`), 1);
  assert.ok(runs < LONG_MS, `${runs.toFixed(0)} ms for backtick runs of every length`);
});

test('a text on screen is parsed once, however often it is rendered; one that left is forgotten', () => {
  const parsed = new Parsed(), before = parseCount(), texts = ['**a**', '- b', 'c'];
  const render = (shown) => { const trees = shown.map((source) => parsed.of(source)); parsed.sweep(); return trees; };
  const first = render(texts);
  assert.equal(parseCount() - before, 3);
  for (let snapshot = 0; snapshot < 5; snapshot++) assert.deepEqual(render(texts).map((reading, at) => reading === first[at]), [true, true, true]);
  assert.equal(parseCount() - before, 3, 'rendering again parses nothing');
  render([...texts, '# new', '**a**']);
  assert.equal(parseCount() - before, 4, 'one new text is one parse, also when a text is shown twice');
  // Not shown in one rendering, a text is parsed again when it returns.
  render(['c']);
  const again = render(texts);
  assert.equal(parseCount() - before, 6);
  // Every parsing has a number of its own, which a text keeps for as long as it is kept.
  assert.deepEqual(again.map((reading, at) => reading.made === first[at].made), [false, false, true]);
  assert.equal(new Set([...first, ...again].map((reading) => reading.made)).size, 5);
  assert.deepEqual(again[0].blocks, parse('**a**'));
});
