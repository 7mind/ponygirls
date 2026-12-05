// Compares what the module shows (extract.js, in the browser) with what a page of the mockups shows
// (<page>.expected.json). Returns the differences as sentences; none means "as shown".
//
// Texts and structures are equal item by item, in order. Of a chart: its text alternative, its frame (grid lines, value
// and time labels, the marks) and the count and kind of its shapes are equal; every x and every bar's width agree to
// one decimal; every y agrees within a fifth of a pixel where the chart's value scale is the mockups' (the mockups'
// series are fractions where an answer has whole numbers and microseconds) and is not compared where the scale is the
// rule's (export.mjs, "scale-top").
const X_TOLERANCE = 0.1, Y_TOLERANCE = 0.2, EPSILON = 1e-9;
const close = (a, b, tolerance) => Math.abs(Number(a) - Number(b)) <= tolerance + EPSILON;
const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);

// A path's commands with their numbers: "M48 20.5H528" → [['M', 48, 20.5], ['H', 528]].
function commands(d) {
  return [...d.matchAll(/([MLHVZ])([^MLHVZ]*)/g)].map(match => [match[1], ...match[2].trim().split(/[\s,]+/).filter(part => part !== '').map(Number)]);
}
// Whether two paths agree: the same commands; x within its tolerance; y within its own, or not looked at.
function pathsAgree(expected, shown, withY) {
  const a = commands(expected), b = commands(shown);
  if (a.length !== b.length) return false;
  return a.every((command, index) => {
    const other = b[index];
    if (command[0] !== other[0] || command.length !== other.length) return false;
    if (command[0] === 'M' || command[0] === 'L') return close(command[1], other[1], X_TOLERANCE) && (!withY || close(command[2], other[2], Y_TOLERANCE));
    if (command[0] === 'H') return close(command[1], other[1], X_TOLERANCE);
    if (command[0] === 'V') return !withY || close(command[1], other[1], Y_TOLERANCE);
    return true;
  });
}
function chartDifferences(expected, shown, where) {
  const found = [], withY = expected.scale !== 'rule';
  for (const member of ['label', 'viewBox', 'grid', 'yLabels', 'xLabels', 'marks', 'markLabels', 'gaps', 'empty']) if (!same(expected[member], shown[member])) found.push(`${where}: ${member} is ${JSON.stringify(shown[member])}, the mockups' ${JSON.stringify(expected[member])}`);
  const each = (member, agree) => {
    if (expected[member].length !== shown[member].length) { found.push(`${where}: ${shown[member].length} ${member}, the mockups' ${expected[member].length}`); return; }
    expected[member].forEach((item, index) => { if (!agree(item, shown[member][index])) found.push(`${where}: ${member}[${index}] is ${JSON.stringify(shown[member][index]).slice(0, 160)}, the mockups' ${JSON.stringify(item).slice(0, 160)}`); });
  };
  each('lines', (a, b) => a[0] === b[0] && pathsAgree(a[1], b[1], withY));
  each('areas', (a, b) => pathsAgree(a, b, withY));
  // A marker: class, element, then its numbers (a circle's cx, cy, r; a path's d; a rectangle's x, y, width, height).
  each('markers', (a, b) => {
    if (a[0] !== b[0] || a[1] !== b[1] || a.length !== b.length) return false;
    if (a[1] === 'path') return pathsAgree(a[2], b[2], withY);
    return close(a[2], b[2], X_TOLERANCE) && (!withY || close(a[3], b[3], Y_TOLERANCE)) && a.slice(4).every((value, index) => close(value, b[4 + index], EPSILON));
  });
  each('bars', (a, b) => a[0] === b[0] && close(a[1], b[1], X_TOLERANCE) && close(a[3], b[3], X_TOLERANCE) && (!withY || (close(a[2], b[2], Y_TOLERANCE) && close(a[4], b[4], Y_TOLERANCE))));
  return found;
}

/** The differences between a page's expectation and the list extracted from the module's page. */
export function differencesFromMockups(expected, shown) {
  const found = [];
  let items = shown;
  // The mockups draw the first rows of an open "Data" table; only as many of the module's are compared.
  if (expected.purposeful.some(entry => entry.name === 'data-rows')) {
    const cells = expected.items.filter(item => item.kind === 'td').length;
    let seen = 0;
    items = shown.filter(item => item.kind !== 'td' || ++seen <= cells);
  }
  const length = Math.max(expected.items.length, items.length);
  for (let index = 0; index < length; index++) {
    const want = expected.items[index], have = items[index], where = `${expected.page} item ${index}`;
    if (want === undefined || have === undefined) { found.push(`${where}: ${want === undefined ? `more than the mockups show: ${JSON.stringify(have).slice(0, 160)}` : `missing: ${JSON.stringify(want).slice(0, 160)}`}`); continue; }
    if (want.kind !== have.kind) { found.push(`${where}: a ${have.kind} ${JSON.stringify(have.text ?? have).slice(0, 120)}, the mockups' ${want.kind} ${JSON.stringify(want.text ?? want).slice(0, 120)}`); continue; }
    if (want.kind === 'chart') found.push(...chartDifferences(want, have, `${where} (chart "${want.label.slice(0, 32)}…")`));
    else { const { scale: _, ...plain } = want; if (!same(plain, have)) found.push(`${where}: ${JSON.stringify(have).slice(0, 200)}, the mockups' ${JSON.stringify(plain).slice(0, 200)}`); }
  }
  return found;
}

/**
 * The differences between the mockups' vertical distances of a page and the module's (extract.js, measureDistances):
 * the same blocks in the same order, each as far under the one before it as the mockups draw it.
 */
export function distanceDifferences(expected, measured) {
  const found = [], pair = entry => `${entry[0]} → ${entry[1]}`;
  const length = Math.max(expected.distances.length, measured.length);
  for (let index = 0; index < length; index++) {
    const want = expected.distances[index], have = measured[index];
    if (want === undefined || have === undefined) { found.push(`${expected.page}: ${want === undefined ? `a block more than the mockups have: ${pair(have)}` : `a block is missing: ${pair(want)}`}`); continue; }
    if (pair(want) !== pair(have)) { found.push(`${expected.page}: ${pair(have)} where the mockups have ${pair(want)}`); continue; }
    if (want[2] !== have[2]) found.push(`${expected.page}: ${pair(have)} is ${have[2]} px, the mockups' ${want[2]} px`);
  }
  return found;
}
