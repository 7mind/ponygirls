// Shared "Models" view of the four dashboards: a thin vanilla-JS layer over the DOM-free part in models-client.js.
// What it shows and why: docs/drafts/20261205-0030-embedding-models/v2-models-web-design.md; the confirmed mockups
// are not kept in the repository (dev/mock holds their data and what their pages show).
// Host contract (README.md): [data-models-outlet="routed"] beside the host's <main> (the fragment #models… is this
// module's) or [data-models-outlet="embedded"] inside a page of the host; <html data-app>; event models:route (out).
// No inline style and no <style>: a chart's geometry is SVG attributes, everything else a class of models.css.
import {
  CHART_MIN_WIDTH, BAR_UNITS, DEFAULT_RANGE, HISTORY_REFRESH_MS, MODELS_REQUEST_TIMEOUT_MS, PURPOSES, RANGES, RANGE_LABELS, RATE_RANGE, SUMMARY_REFRESH_MS, TEXT,
  appText, barWidth, classifyFailure, createModelsClient, createRefresher, describeHistory, describeSummary, formatUtc, isAbort, layoutChart
} from './models-client.js';

const SVG_NS = 'http://www.w3.org/2000/svg';
const ROUTE_PREFIX = '#models';
// Fragments of the shared account module (shared/account-web/README.md, "Host contract"): its pages cover the host too.
const ACCOUNT_PREFIX = '#account';
// What this module reads of the account module, all of it from that module's host contract: the host's element
// [data-account-outlet], which the account module shows and hides (its `hidden`), and the event account:route, which
// says that an account page opened or closed. Nothing inside that element is read.
const ACCOUNT_OUTLET = '[data-account-outlet]';
const ACCOUNT_ROUTE_EVENT = 'account:route';
const OUTLET = 'data-models-outlet';
const MODES = ['routed', 'embedded'];
const OPEN_MARK = 'data-models-open';
const ROUTE_EVENT = 'models:route';
const TOAST_MS = 3500;
const BAR_HEIGHT = 8;
const CIRCLE_9 = 'M3 12a9 9 0 1 0 18 0a9 9 0 1 0-18 0';
const ICONS = {
  alert: ['M12 4 2.5 20h19L12 4z', 'M12 10v4.5M12 17.5v.1'],
  info: [CIRCLE_9, 'M12 11v6M12 7.5v.1'],
  copy: ['M11 9h7a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2h-7a2 2 0 0 1-2-2v-7a2 2 0 0 1 2-2z', 'M5 15V6a2 2 0 0 1 2-2h8']
};
// The roles of the control "Model", which is shown where the summary has an annotation model.
const MODEL_CHOICES = [{ key: 'embedding', label: 'Embedding' }, { key: 'annotation', label: 'Annotation' }];
const FAILURE_TEXT = {
  summary: { unavailable: 'The models’ state is unavailable right now.', failed: 'The models’ state could not be read.' },
  history: { unavailable: 'The history is unavailable right now.', failed: 'The history could not be read.' }
};
const UNAUTHORIZED_TEXT = 'Your session is no longer authorized. Sign in again.';
const versionText = version => `This page does not know version ${version} of the server’s answer. Reload the page.`;
// Samples of a legend: the shapes of the mockups, in units of their own small pictures.
const LEGEND_LINE = { width: 26, height: 10, d: 'M1 5H25' };
const LEGEND_MARKERS = {
  p50: ['circle', { class: 'marker-p50', cx: 13, cy: 5, r: 2.6 }],
  p95: ['path', { class: 'marker-p95', d: 'M13 1.6L16.2 7.4H9.8Z' }],
  p99: ['rect', { class: 'marker-p99', x: 10.4, y: 2.4, width: 5.2, height: 5.2 }]
};
const LEGEND_AREA = { width: 16, height: 10, d: 'M0 1H16' };
const LEGEND_SQUARE = 10;

export function installModelsUI(environment) {
  const { document, window, fetch } = environment;
  const client = createModelsClient({ fetch, requestTimeoutMs: MODELS_REQUEST_TIMEOUT_MS });
  const timers = { now: () => window.performance.now(), setTimeout: (run, delay) => window.setTimeout(run, delay), clearTimeout: id => window.clearTimeout(id) };

  // ------------------------------------------------------------------------------------------
  // DOM helpers

  function fill(node, props, children) {
    for (const [key, value] of Object.entries(props)) {
      if (value === null || value === undefined) continue;
      if (key.startsWith('on')) node.addEventListener(key.slice(2), value);
      else if (typeof value === 'boolean') node.toggleAttribute(key, value);
      else node.setAttribute(key, String(value));
    }
    for (const child of children.flat()) {
      if (child === null || child === false) continue;
      node.append(typeof child === 'string' ? document.createTextNode(child) : child);
    }
    return node;
  }
  const h = (tag, props, ...children) => fill(document.createElement(tag), props, children);
  const s = (tag, props, ...children) => fill(document.createElementNS(SVG_NS, tag), props, children);
  function icon(name, small) {
    return s('svg', { class: small ? 'icon icon-sm' : 'icon', viewBox: '0 0 24 24', 'aria-hidden': 'true' }, ...ICONS[name].map(d => s('path', { d })));
  }
  function revision(piece) {
    return h('code', { class: 'model-rev' }, h('strong', {}, piece.strong), piece.rest === '' ? null : h('span', {}, piece.rest));
  }
  // The inline pieces of a description. `ages` gives the texts of the ages; inside a live region an age is not read
  // out (the time it counts from is beside it), so that its ticking is not announced.
  function inline(pieces, ages, live) {
    return pieces.map(piece => {
      if (typeof piece === 'string') return piece;
      switch (piece.t) {
        case 'strong': return h('strong', {}, piece.text);
        case 'code': return h('code', {}, piece.text);
        case 'revision': return revision(piece);
        case 'time': return h('time', { datetime: piece.iso }, piece.text);
        case 'age': return h('span', { 'data-models-age': piece.key, 'aria-hidden': live ? 'true' : null }, ages[piece.key]);
        case 'muted': return h('span', { class: 'muted' }, ...inline(piece.pieces, ages, live));
        case 'chip': return h('span', { class: piece.variant === 'neutral' ? 'chip' : `chip chip-${piece.variant}` }, piece.icon === null ? null : icon(piece.icon, false), piece.text);
        case 'absent': return h('span', { class: 'model-absent' }, piece.text);
        default: throw new Error(`No such piece of a description: ${piece.t}`);
      }
    });
  }
  function bar(description) {
    return s('svg', { class: 'models-bar', viewBox: `0 0 ${BAR_UNITS} ${BAR_HEIGHT}`, preserveAspectRatio: 'none', role: 'img', 'aria-label': description.label },
      s('rect', { class: 'bar-track', width: BAR_UNITS, height: BAR_HEIGHT }), s('rect', { class: description.done, width: barWidth(description.share), height: BAR_HEIGHT }));
  }
  function notice(variant, role, iconName, ...body) {
    return h('div', { class: variant === 'info' ? 'notice' : `notice notice-${variant}`, role }, icon(iconName, false), h('div', { class: 'models-notice-body' }, ...body));
  }
  function segmented(label, choices, chosen, choose) {
    return h('div', {}, h('span', { 'aria-hidden': 'true' }, label), h('div', { class: 'segmented', role: 'group', 'aria-label': label },
      ...choices.map(choice => h('button', { type: 'button', 'aria-pressed': String(choice.key === chosen), 'data-models-key': `choice:${label}:${choice.key}`, onclick: () => choose(choice.key) }, choice.label))));
  }

  // ------------------------------------------------------------------------------------------
  // One view: what an outlet shows while it is mounted

  function createView(outlet, mode, app) {
    const selection = { range: DEFAULT_RANGE, role: 'embedding', purpose: 'all' };
    const state = {
      disposed: false, visible: true, rendered: false,
      summary: null, summaryFailure: null, described: null,
      history: null, historyFailure: null, rateHistory: null, roles: '',
      open: new Set(), widths: new Map(), redraw: null
    };
    const toasts = { host: null, timers: new Set() };

    const sub = h('p', { class: 'page-sub' }, appText(app).scope === null ? TEXT.sub : `${TEXT.sub} ${appText(app).scope}`);
    const view = h('div', { class: 'models', 'data-view': 'models' }, h('p', { class: 'models-status', role: 'status' }, 'Reading the models…'));
    const head = h('div', { class: 'page-head' }, h('div', {}, h('h1', { class: 'page-title' }, TEXT.title), sub));
    outlet.replaceChildren(...(mode === 'routed' ? [h('div', { class: 'page page-narrow' }, head, view)] : [head, view]));

    function toast(text) {
      if (toasts.host === null) { toasts.host = h('div', { class: 'toasts', role: 'status', 'data-models-toasts': true }); document.body.append(toasts.host); }
      const node = h('div', { class: 'toast' }, h('span', {}, text));
      toasts.host.append(node);
      const timer = window.setTimeout(() => { toasts.timers.delete(timer); node.remove(); }, TOAST_MS);
      toasts.timers.add(timer);
    }
    async function copy(what, value) {
      const clipboard = window.navigator.clipboard;
      let copied = false;
      if (clipboard !== undefined && typeof clipboard.writeText === 'function') { try { await clipboard.writeText(value); copied = true; } catch { copied = false; } }
      if (!state.disposed) toast(copied ? `Copied the ${what}.` : `The ${what} could not be copied: the clipboard is not available.`);
    }
    function copyButton(card, fact) {
      const label = `Copy the ${fact.copy.what}`;
      return h('button', { type: 'button', class: 'btn btn-ghost btn-icon btn-sm', 'aria-label': label, title: label, 'data-models-key': `copy:${card.role}:${fact.copy.what}`, onclick: () => { void copy(fact.copy.what, fact.copy.value); } }, icon('copy', true));
    }

    // ---- "In use" and "Index" -------------------------------------------------------------

    function factRow(card, fact, ages) {
      const prompts = fact.pieces.length === 1 && typeof fact.pieces[0] === 'object' && fact.pieces[0].t === 'prompts' ? fact.pieces[0] : null;
      if (prompts !== null) {
        return [h('dt', {}, fact.label), h('dd', { class: 'model-prompts' },
          h('span', {}, h('span', {}, 'query'), h('code', { class: 'model-prompt' }, prompts.query)), h('span', {}, h('span', {}, 'document'), h('code', { class: 'model-prompt' }, prompts.document)))];
      }
      return [h('dt', {}, fact.label), h('dd', {}, ...inline(fact.pieces, ages, false), fact.copy === null ? null : copyButton(card, fact))];
    }
    function cardNode(card, ages) {
      const id = `models-card-${card.role}`;
      return h('article', { class: 'card model-card', 'aria-labelledby': id, 'data-role': card.role, 'data-state': card.state },
        h('div', { class: 'card-head' }, h('h3', { id }, card.heading), ...inline([card.chip], ages, false)),
        h('div', { class: 'card-body' }, h('p', { class: 'model-name' }, card.title), card.id === null ? null : h('p', { class: 'model-id' }, card.id), card.none === null ? null : h('p', { class: 'model-none' }, card.none),
          card.facts.length === 0 ? null : h('div', { class: 'model-facts' }, ...card.facts.map(list => h('dl', { class: 'dl' }, ...list.flatMap(fact => factRow(card, fact, ages)))))));
    }
    function describedNotice(item, ages) {
      const body = [h('p', { class: 'notice-title' }, item.title)];
      if (item.rows.length > 0) body.push(h('dl', { class: 'dl models-compare' }, ...item.rows.flatMap(row => [h('dt', {}, row.term), h('dd', {}, ...inline(row.pieces, ages, true))])));
      for (const paragraph of item.paragraphs) body.push(h('p', {}, ...inline(paragraph, ages, true)));
      if (item.progress !== null) {
        body.push(h('div', { class: 'models-progress' }, h('div', { class: 'models-progress-line' }, h('span', {}, ...inline(item.progress.line, ages, true)), item.progress.pace === null ? null : h('span', { class: 'muted' }, item.progress.pace)), bar(item.progress.bar)));
      }
      if (item.kind === 'change') for (const paragraph of item.after) body.push(h('p', {}, ...inline(paragraph, ages, true)));
      return fill(notice(item.variant, item.role, item.icon, ...body), { 'data-notice': item.kind }, []);
    }
    const STATUS_CLASS = { ok: 'status status-ok', neutral: 'status', idle: 'status status-idle', warn: 'status status-warn', danger: 'status status-danger' };
    function indexNodes(index, ages) {
      const body = [];
      if (index.notice !== null) body.push(describedNotice(index.notice, ages));
      if (index.missing !== null) body.push(h('p', { class: 'index-missing' }, index.missing));
      if (index.figures !== null) {
        body.push(h('p', { class: 'index-figures' }, ...index.figures.map(figure => (figure.status === 'total' ? h('span', { class: 'muted' }, figure.text)
          : h('span', { class: STATUS_CLASS[figure.status] }, h('span', {}, h('strong', {}, figure.count), figure.text))))));
      }
      if (index.hint !== null) body.push(h('p', { class: 'index-hint' }, ...inline(index.hint, ages, false)));
      if (index.bar !== null) body.push(bar(index.bar));
      return h('section', { class: 'card models-index', 'aria-label': 'What the index holds' }, h('div', { class: 'card-body' }, ...body));
    }
    function earlierNode(earlier) {
      const columns = ['Since', 'Until', 'Model', 'Checkpoint', 'Dimensions', 'Embedded'];
      const numeric = column => column === 'Dimensions' || column === 'Embedded';
      const body = earlier.none !== null ? [h('p', { class: 'earlier-none' }, earlier.none)] : [h('table', { class: 'table table-static table-inset table-2line earlier-table', 'aria-label': 'Earlier models' },
        h('colgroup', {}, h('col', { class: 'col-e-when' }), h('col', { class: 'col-e-when' }), h('col', {}), h('col', { class: 'col-e-rev' }), h('col', { class: 'col-e-dim' }), h('col', { class: 'col-e-count' })),
        h('thead', {}, h('tr', {}, ...columns.map(column => h('th', { scope: 'col', class: numeric(column) ? 'col-num' : null, title: column === 'Embedded' ? `${earlier.unit} embedded with the model when it was replaced` : null }, column)))),
        h('tbody', {}, ...earlier.rows.map(row => h('tr', {},
          h('td', { 'data-label': 'Since' }, h('time', {}, row.since)), h('td', { 'data-label': 'Until' }, h('time', {}, row.until)),
          h('td', { 'data-label': 'Model' }, h('span', { class: 'cell-title' }, row.name), h('span', { class: 'cell-sub' }, row.id)), h('td', { 'data-label': 'Checkpoint' }, revision(row.revision)),
          h('td', { class: 'col-num', 'data-label': 'Dimensions' }, row.dimensions),
          h('td', { class: 'col-num', 'data-label': 'Embedded', title: row.embedded === null ? 'not recorded' : null }, row.embedded === null ? '–' : row.embedded)))))];
      if (earlier.truncated !== null) body.push(h('p', { class: 'earlier-more' }, earlier.truncated));
      return h('section', { class: 'card', 'aria-labelledby': 'models-earlier' }, h('div', { class: 'card-head' }, h('h3', { id: 'models-earlier' }, 'Earlier models'), h('span', { class: 'xs muted' }, 'times in UTC')), ...body);
    }
    function failureNotice(resource, failure, retry) {
      if (failure.kind === 'version') return fill(notice('warn', 'alert', 'alert', h('p', {}, versionText(failure.version)), h('div', { class: 'notice-actions' }, h('button', { type: 'button', class: 'btn btn-sm', onclick: () => window.location.reload() }, 'Reload'))), { 'data-notice': `${resource}-version` }, []);
      const text = failure.kind === 'unauthorized' ? UNAUTHORIZED_TEXT : FAILURE_TEXT[resource][failure.kind];
      const stale = resource === 'summary' && failure.kind !== 'unauthorized' && state.summary !== null ? ` What is shown was read at ${formatUtc(Date.parse(state.summary.at))}.` : '';
      return fill(notice(failure.kind === 'unauthorized' ? 'warn' : 'danger', 'alert', 'alert', h('p', {}, `${text}${stale}`), h('div', { class: 'notice-actions' }, h('button', { type: 'button', class: 'btn btn-sm', 'data-models-key': `retry:${resource}`, onclick: retry }, 'Retry'))),
        { 'data-notice': `${resource}-${failure.kind}` }, []);
    }

    const performancePart = createPerformance();
    // Replaces the parts above "Performance". Keeps the focus of a control that is there again after the change.
    function renderSummary() {
      const active = document.activeElement, key = active !== null && view.contains(active) ? active.getAttribute('data-models-key') : null;
      const children = [];
      const failure = state.summaryFailure, described = state.described;
      if (failure !== null) children.push(failureNotice('summary', failure, () => { state.summaryFailure = null; summaryRefresher.restart(); renderSummary(); }));
      const hidden = failure !== null && (failure.kind === 'version' || failure.kind === 'unauthorized');
      if (described !== null && !hidden) {
        for (const item of described.notices) children.push(describedNotice(item, described.ages));
        children.push(h('section', { class: 'models-part', 'aria-labelledby': 'models-in-use' }, h('div', { class: 'models-part-head' }, h('h2', { id: 'models-in-use', class: 'section-title' }, 'In use')),
          h('div', { class: 'models-cards' }, ...described.cards.map(card => cardNode(card, described.ages)))));
        if (described.index !== null) {
          children.push(h('section', { class: 'models-part', 'aria-labelledby': 'models-index' }, h('div', { class: 'models-part-head' }, h('h2', { id: 'models-index', class: 'section-title' }, 'Index')),
            indexNodes(described.index, described.ages), earlierNode(described.earlier)));
        }
        if (described.roles.includes('embedding')) children.push(performancePart.node);
      } else if (failure === null) children.push(h('p', { class: 'models-status', role: 'status' }, 'Reading the models…'));
      view.replaceChildren(...children);
      // The controls follow the roles the summary has (the control "Model" is there with an annotation model). A
      // summary without the annotation model while its calls are shown returns the selection to the embedding model.
      const roles = described === null || hidden ? '' : described.roles.join(' ');
      if (roles !== '' && selection.role === 'annotation' && !described.roles.includes('annotation')) { selection.role = 'embedding'; selection.purpose = 'all'; }
      if (roles !== state.roles) { state.roles = roles; if (roles !== '') performancePart.render(); }
      if (key !== null) { const again = view.querySelector(`[data-models-key="${key}"]`); if (again !== null) again.focus(); }
    }
    function applyAges(ages) {
      for (const node of view.querySelectorAll('[data-models-age]')) node.textContent = ages[node.getAttribute('data-models-age')];
    }
    function describe() {
      const previous = state.described;
      state.described = describeSummary(state.summary, selection.range === RATE_RANGE ? state.history : state.rateHistory, app);
      if (previous !== null && previous.structure === state.described.structure && state.summaryFailure === null && view.contains(performancePart.node) === state.described.roles.includes('embedding')) applyAges(state.described.ages);
      else renderSummary();
    }

    // ---- "Performance" --------------------------------------------------------------------

    function createPerformance() {
      const toolbar = h('div', { class: 'models-toolbar' });
      const span = h('p', { class: 'models-foot', 'aria-live': 'polite', 'data-models-span': true });
      const tiles = h('div', { class: 'tiles models-tiles' }), charts = h('div', { class: 'models-charts' }), foot = h('p', { class: 'models-foot' });
      const node = h('section', { class: 'models-part', 'aria-labelledby': 'models-performance' },
        h('div', { class: 'models-part-head' }, h('h2', { id: 'models-performance', class: 'section-title' }, 'Performance'), toolbar), span);
      // What stands under the range's line: the tiles, the charts and the foot line, or one line or notice in their
      // place. They are children of the part itself, so that the part's gap stands between each two of its blocks.
      const figures = [tiles, charts, foot];
      let under = [];
      function show(blocks) {
        if (blocks.length === under.length && blocks.every((block, index) => block === under[index])) return;
        for (const block of under) block.remove();
        node.append(...blocks);
        under = blocks;
      }
      const cards = new Map();
      const resize = new window.ResizeObserver(entries => {
        for (const entry of entries) {
          if (entry.target === view) { state.rendered = entry.contentRect.width > 0; activity(); continue; }
          const id = entry.target.getAttribute('data-chart-body');
          if (state.widths.get(id) === entry.contentRect.width) continue;
          state.widths.set(id, entry.contentRect.width);
          if (state.redraw === null) state.redraw = window.requestAnimationFrame(() => { state.redraw = null; if (!state.disposed) for (const card of cards.values()) draw(card); });
        }
      });
      resize.observe(view);

      function chartCard(chart) {
        const id = `models-chart-${chart.id}`;
        const title = h('h3', { id }), unit = h('span', {}), legend = h('ul', { class: 'chart-legend' });
        const plot = s('svg', { class: 'chart', role: 'img' });
        const chartBody = h('div', { class: 'chart-body', 'data-chart-body': chart.id }, legend, plot);
        const count = h('span', {}), summary = h('summary', {}, 'Data');
        const details = h('details', { class: 'chart-data', 'data-chart-data': chart.id, open: state.open.has(chart.id) }, summary);
        const card = { id: chart.id, chart, title, unit, legend, plot, details, summary, count, table: null,
          node: h('section', { class: 'card chart-card', 'aria-labelledby': id, 'data-chart': chart.id }, h('div', { class: 'card-head' }, title, unit), chartBody, details) };
        details.addEventListener('toggle', () => { if (details.open) state.open.add(chart.id); else state.open.delete(chart.id); table(card); });
        resize.observe(chartBody);
        return card;
      }
      function legendSample(sample, markers) {
        const [kind, key] = sample.split('-');
        if (kind === 'line') {
          const [tag, props] = LEGEND_MARKERS[key];
          return s('svg', { viewBox: `0 0 ${LEGEND_LINE.width} ${LEGEND_LINE.height}`, width: LEGEND_LINE.width, height: LEGEND_LINE.height, 'aria-hidden': 'true' }, s('path', { class: `series-line series-${key}`, d: LEGEND_LINE.d }), markers ? s(tag, props) : null);
        }
        if (kind === 'area') return s('svg', { viewBox: `0 0 ${LEGEND_AREA.width} ${LEGEND_AREA.height}`, width: LEGEND_AREA.width, height: LEGEND_AREA.height, 'aria-hidden': 'true' }, s('rect', { class: 'series-area', width: LEGEND_AREA.width, height: LEGEND_AREA.height }), s('path', { class: 'series-line series-main', d: LEGEND_AREA.d }));
        if (kind === 'kind') return s('svg', { viewBox: `0 0 ${LEGEND_SQUARE} ${LEGEND_SQUARE}`, width: LEGEND_SQUARE, height: LEGEND_SQUARE, 'aria-hidden': 'true' }, s('rect', { class: `fail-${key}`, width: LEGEND_SQUARE, height: LEGEND_SQUARE }));
        if (kind === 'gap') return s('svg', { viewBox: `0 0 ${LEGEND_SQUARE} ${LEGEND_SQUARE}`, width: LEGEND_SQUARE, height: LEGEND_SQUARE, 'aria-hidden': 'true' }, s('rect', { class: 'chart-gap', width: LEGEND_SQUARE, height: LEGEND_SQUARE }));
        throw new Error(`No such sample of a legend: ${sample}`);
      }
      // Draws a card's legend and plot for its chart at the measured width of its body.
      function draw(card) {
        const chart = card.chart, width = state.widths.get(card.id);
        card.plot.setAttribute('aria-label', chart.label);
        if (width === undefined || width < CHART_MIN_WIDTH) { card.plot.replaceChildren(); return; }
        const layout = layoutChart(chart, width);
        card.plot.setAttribute('viewBox', layout.viewBox);
        card.legend.replaceChildren(...chart.legend.map(item => h('li', {}, legendSample(item.sample, layout.markers), item.label)),
          ...(chart.gapNote && layout.empty === null ? [h('li', { class: 'chart-legend-note' }, legendSample('gap-band', false), 'not recorded')] : []));
        const anchors = { start: 'chart-x-start', middle: 'chart-x', end: 'chart-x-end' };
        const nodes = [
          ...layout.gaps.map(gap => s('rect', { class: 'chart-gap', x: gap.x, y: gap.y, width: gap.width, height: gap.height })),
          ...layout.grid.flatMap(line => [s('path', { class: line.base ? 'chart-base' : 'chart-grid', d: line.d }), s('text', { class: 'chart-y', x: line.labelX, y: line.y }, line.label)]),
          ...layout.ticks.flatMap(tick => [s('path', { class: 'chart-base', d: tick.d }), s('text', { class: anchors[tick.anchor], x: tick.x, y: tick.y }, tick.text)])
        ];
        if (layout.empty !== null) nodes.push(s('text', { class: 'chart-empty', x: layout.empty.x, y: layout.empty.y }, layout.empty.text));
        for (const area of layout.areas) {
          nodes.push(s('path', { class: 'series-area', d: area.area }), s('path', { class: `series-line series-${area.key}`, d: area.line }));
          for (const marker of area.markers) nodes.push(s('circle', { class: `marker-${marker.key}`, cx: marker.cx, cy: marker.cy, r: marker.r }));
        }
        for (const rect of layout.bars) nodes.push(s('rect', { class: `fail-${rect.key}`, x: rect.x, y: rect.y, width: rect.width, height: rect.height }));
        for (const mark of layout.marks) nodes.push(s('path', { class: 'chart-mark', d: mark.d }), mark.label === null ? null : s('text', { class: mark.label.end ? 'chart-mark-label chart-mark-label-end' : 'chart-mark-label', x: mark.label.x, y: mark.label.y }, mark.label.text));
        for (const line of layout.lines) nodes.push(s('path', { class: `series-line series-${line.key}`, d: line.d }));
        for (const line of layout.lines) for (const marker of line.markers) {
          if (marker.shape === 'circle') nodes.push(s('circle', { class: `marker-${marker.key}`, cx: marker.cx, cy: marker.cy, r: marker.r }));
          else if (marker.shape === 'path') nodes.push(s('path', { class: `marker-${marker.key}`, d: marker.d }));
          else nodes.push(s('rect', { class: `marker-${marker.key}`, x: marker.x, y: marker.y, width: marker.size, height: marker.size }));
        }
        card.plot.replaceChildren(...nodes.filter(item => item !== null));
      }
      // The chart's numbers as a table: there while its disclosure is open.
      function table(card) {
        if (card.table !== null) { card.table.remove(); card.table = null; }
        if (!card.details.open) { card.summary.replaceChildren('Data'); return; }
        const description = card.chart.table;
        card.count.textContent = description.count;
        card.summary.replaceChildren('Data', card.count);
        card.table = h('table', { class: 'table table-static table-inset', 'aria-label': description.name },
          h('thead', {}, h('tr', {}, ...description.columns.map((column, index) => h('th', { scope: 'col', class: index === 0 ? null : 'col-num' }, column)))),
          h('tbody', {}, ...description.rows().map(row => h('tr', { 'data-recorded': String(row.note === null) }, h('td', { 'data-label': description.columns[0] }, row.time),
            ...(row.note === null ? row.cells.map((cell, index) => h('td', { class: 'col-num', 'data-label': description.columns[index + 1] }, cell)) : [h('td', { class: 'data-note', colspan: description.columns.length - 1 }, row.note)])))));
        card.details.append(card.table);
      }
      function tileNode(tile) {
        return h('div', { class: 'tile' }, h('span', { class: 'tile-label' }, tile.label), h('span', { class: 'tile-value' }, tile.unit === null && tile.value === '–' ? h('span', { class: 'muted' }, tile.value) : tile.value, tile.unit === null ? null : h('small', {}, ` ${tile.unit}`)), h('span', { class: 'tile-note' }, tile.note));
      }
      function controls() {
        const roles = state.described === null ? [] : state.described.roles;
        const key = document.activeElement !== null && toolbar.contains(document.activeElement) ? document.activeElement.getAttribute('data-models-key') : null;
        toolbar.replaceChildren(
          segmented('Range', RANGES.map(range => ({ key: range, label: RANGE_LABELS[range] })), selection.range, chooseRange),
          segmented('Calls', PURPOSES[selection.role].map(choice => ({ key: choice.purpose, label: choice.label })), selection.purpose, choosePurpose),
          ...(roles.includes('annotation') ? [segmented('Model', MODEL_CHOICES, selection.role, chooseRole)] : []));
        if (key !== null) { const again = toolbar.querySelector(`[data-models-key="${key}"]`); if (again !== null) again.focus(); }
      }
      function render() {
        controls();
        const failure = state.historyFailure;
        if (failure !== null) { span.textContent = ''; show([failureNotice('history', failure, () => { state.historyFailure = null; historyRefresher.restart(); render(); })]); return; }
        if (state.history === null) { span.textContent = ''; show([h('p', { class: 'models-status', role: 'status' }, 'Reading the history…')]); return; }
        const description = describeHistory(state.history, { role: selection.role, purpose: selection.purpose }, app);
        if (span.textContent !== description.span) span.textContent = description.span;
        tiles.replaceChildren(...description.tiles.map(tileNode));
        for (const chart of description.charts) {
          if (!cards.has(chart.id)) { const card = chartCard(chart); cards.set(chart.id, card); charts.append(card.node); }
          const card = cards.get(chart.id);
          card.chart = chart; card.title.textContent = chart.title; card.unit.textContent = chart.unit;
          draw(card); table(card);
        }
        foot.textContent = description.foot;
        show(figures);
      }
      return { node, render, stop() { resize.disconnect(); if (state.redraw !== null) { window.cancelAnimationFrame(state.redraw); state.redraw = null; } } };
    }
    function chooseRange(range) {
      if (range === selection.range) return;
      selection.range = range; state.history = null; state.historyFailure = null; state.rateHistory = null;
      performancePart.render();
      // One request a resource: the hour's history that is asked beside another range (for a model change's rate) is
      // ended before the hour is asked as the range. The other way round, `restart` ends the hour's request before
      // `activity` below asks it for the rate.
      if (range === RATE_RANGE) rateRefresher.pause();
      historyRefresher.restart();
      if (state.summary !== null) describe();
      activity();
    }
    // The calls of the other model, of the answer the view has: its purposes are others, so "Calls" returns to All.
    function chooseRole(role) {
      if (role === selection.role) return;
      selection.role = role; selection.purpose = 'all';
      performancePart.render();
    }
    function choosePurpose(purpose) {
      if (purpose === selection.purpose) return;
      selection.purpose = purpose;
      performancePart.render();
    }

    // ---- The reads and their refresh --------------------------------------------------------

    function failed(resource, cause) {
      const kind = classifyFailure(cause), failure = { kind, version: kind === 'version' ? cause.version : null };
      if (resource === 'summary') { state.summaryFailure = failure; renderSummary(); activity(); } else { state.historyFailure = failure; performancePart.render(); }
      // The account module and the host learn that the session may have ended (shared/account-web/README.md, "Events").
      if (kind === 'unauthorized') document.dispatchEvent(new window.Event('account:invalidate'));
      return kind !== 'unauthorized' && kind !== 'version';
    }
    async function readSummary(signal) {
      let answer;
      try { answer = await client.summary(signal); } catch (cause) { if (isAbort(cause, signal) || state.disposed) return true; return failed('summary', cause); }
      if (signal.aborted || state.disposed) return true;
      state.summary = answer;
      if (state.summaryFailure !== null) { state.summaryFailure = null; state.described = null; }
      describe();
      activity();
      return true;
    }
    async function readHistory(signal) {
      const range = selection.range;
      let answer;
      try { answer = await client.history(range, signal); } catch (cause) { if (isAbort(cause, signal) || state.disposed) return true; return failed('history', cause); }
      if (signal.aborted || state.disposed || range !== selection.range) return true;
      state.history = answer; state.historyFailure = null;
      performancePart.render();
      if (range === RATE_RANGE && state.summary !== null) describe();
      return true;
    }
    // The hour's history a model change's rate is read from, while another range is shown. Its failure shows nothing:
    // the notice then has no rate.
    async function readRate(signal) {
      let answer;
      try { answer = await client.history(RATE_RANGE, signal); } catch (cause) {
        if (isAbort(cause, signal) || state.disposed) return true;
        state.rateHistory = null;
        if (state.summary !== null) describe();
        const kind = classifyFailure(cause);
        return kind !== 'unauthorized' && kind !== 'version';
      }
      if (signal.aborted || state.disposed) return true;
      state.rateHistory = answer;
      if (state.summary !== null) describe();
      return true;
    }
    const fault = cause => { window.reportError(cause); };
    // Whether a request may be made at this moment: the page is visible and the view has a box now. The observer that
    // reports a hidden ancestor runs with the next rendering, which may be after a timer is due.
    const ready = () => document.visibilityState === 'visible' && view.getClientRects().length > 0;
    const summaryRefresher = createRefresher({ read: readSummary, ready, intervalMs: () => SUMMARY_REFRESH_MS, fault, ...timers });
    const historyRefresher = createRefresher({ read: readHistory, ready, intervalMs: () => HISTORY_REFRESH_MS[selection.range], fault, ...timers });
    const rateRefresher = createRefresher({ read: readRate, ready, intervalMs: () => HISTORY_REFRESH_MS[RATE_RANGE], fault, ...timers });
    // Reads run while the view is on a visible page and has a box; which of the histories are wanted follows the summary.
    function activity() {
      const active = !state.disposed && state.visible && state.rendered;
      const described = state.described, measured = described !== null && described.roles.includes('embedding') && view.contains(performancePart.node);
      if (active) summaryRefresher.start(); else summaryRefresher.pause();
      if (active && measured) historyRefresher.start(); else historyRefresher.pause();
      if (active && measured && described.rebuilding && selection.range !== RATE_RANGE) rateRefresher.start(); else rateRefresher.pause();
    }

    return {
      setVisible(visible) { if (state.visible !== visible) { state.visible = visible; activity(); } },
      dispose() {
        state.disposed = true;
        summaryRefresher.pause(); historyRefresher.pause(); rateRefresher.pause();
        performancePart.stop();
        for (const timer of toasts.timers) window.clearTimeout(timer);
        toasts.timers.clear();
        if (toasts.host !== null) toasts.host.remove();
        outlet.replaceChildren();
      }
    };
  }

  // ------------------------------------------------------------------------------------------
  // The outlet, the fragment and the page

  let current = null;     // { outlet, mode, parent, view } while a view is mounted
  let savedScroll = null; // the host's place while this view, or an account page after it, covers the host

  function findOutlet() {
    const found = document.querySelectorAll(`[${OUTLET}]`);
    if (found.length > 1) throw new Error(`A document has one [${OUTLET}], not ${found.length}`);
    if (found.length === 0) return null;
    if (!MODES.includes(found[0].getAttribute(OUTLET))) throw new Error(`[${OUTLET}] is "routed" or "embedded", not "${found[0].getAttribute(OUTLET)}"`);
    return found[0];
  }
  function open(outlet, mode) {
    const app = document.documentElement.dataset.app;
    if (app === undefined) throw new Error('The Models view needs <html data-app>');
    appText(app);
    if (mode === 'embedded') { current = { outlet, mode, parent: null, view: createView(outlet, mode, app) }; return; }
    const parent = outlet.parentElement;
    // The host's place is read before anything of the layout is changed: with the host's main out of the layout the
    // document is as high as the window, and the offset read then is 0.
    if (savedScroll === null) savedScroll = window.scrollY;
    parent.setAttribute(OPEN_MARK, '');
    outlet.hidden = false;
    window.scrollTo(0, 0);
    current = { outlet, mode, parent, view: createView(outlet, mode, app) };
    document.dispatchEvent(new window.CustomEvent(ROUTE_EVENT, { detail: { open: true } }));
  }
  function close() {
    const { outlet, mode, parent, view } = current;
    current = null;
    view.dispose();
    if (mode === 'embedded') return;
    parent.removeAttribute(OPEN_MARK);
    outlet.hidden = true;
    document.dispatchEvent(new window.CustomEvent(ROUTE_EVENT, { detail: { open: false } }));
  }
  // The account module shows its outlet for its own fragments and also, whatever the fragment, for an enrollment link
  // opened while signed in: while that outlet is shown the page is the account module's.
  function accountShown() {
    const found = document.querySelector(ACCOUNT_OUTLET);
    return found !== null && !found.hidden;
  }
  // Every change the view depends on comes here: the fragment, the outlet's coming and going, the account module's
  // outlet shown or hidden, the page's visibility. It changes nothing where nothing of these changed.
  function sync() {
    const outlet = findOutlet();
    if (current !== null && current.outlet !== outlet) close();
    const hash = window.location.hash, own = hash.startsWith(ROUTE_PREFIX);
    if (outlet !== null) {
      const mode = outlet.getAttribute(OUTLET), shown = mode === 'embedded' || (own && !accountShown());
      if (current === null && shown) open(outlet, mode);
      else if (current !== null && !shown) close();
    }
    // The host's place returns at the first fragment that is neither this view's nor an account page's.
    if (savedScroll !== null && !own && !hash.startsWith(ACCOUNT_PREFIX)) { const top = savedScroll; savedScroll = null; window.scrollTo(0, top); }
    if (current !== null) current.view.setVisible(document.visibilityState === 'visible');
  }
  // An outlet comes or goes (the child lists), or one is shown or hidden (`hidden`, of any element: which one is the
  // account module's is looked up when it matters).
  const observer = new window.MutationObserver(sync);
  observer.observe(document, { subtree: true, childList: true, attributes: true, attributeFilter: ['hidden'] });
  window.addEventListener('hashchange', sync);
  document.addEventListener('visibilitychange', sync);
  document.addEventListener(ACCOUNT_ROUTE_EVENT, sync);
  sync();
  return {
    dispose() {
      observer.disconnect();
      window.removeEventListener('hashchange', sync);
      document.removeEventListener('visibilitychange', sync);
      document.removeEventListener(ACCOUNT_ROUTE_EVENT, sync);
      if (current !== null) close();
    }
  };
}

installModelsUI({ document, window, fetch: window.fetch.bind(window) });
