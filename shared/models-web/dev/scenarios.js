// Harness scenarios of the Models view: one for each page of the confirmed mockups (named like the mockups' pages, so
// that a capture is named like the mockups' shot) and one for each state of the answers (README, "States").
//   app        the dashboard: chronicle mounts the view embedded in a page of its own, the others route it (#models)
//   summary    what GET /api/models/v1 answers; `history`: what each range answers. An answer is
//                { mock: '<page>' }       the answers exported from that page of the mockups (dev/mock/<page>.json)
//                { example: '<name>' }    a named example answer of the plane (shared/model-http, served as /examples.json)
//                { status } | { text }    a refusal, or a body as it stands
//   held       resources whose requests wait (the default range's, where a page shows another one)
//   menu       the host's user menu is drawn open (the mockups' page 3)
//   outlet     false: the host page of a visitor who is not signed in, which has no outlet
//   steps(d)   drives the view into the state through its controls (skipped with ?steps=0); `ready` marks the state
const CHARTS_DRAWN = '[data-chart="backlog"] svg.chart > path';
const PERFORMANCE = '[aria-labelledby="models-performance"]';
const mock = name => ({ mock: name });
const example = name => ({ example: name });
const page = (name, spec) => [name, { held: [], menu: false, outlet: true, steps: async () => {}, ready: CHARTS_DRAWN, ...spec, summary: mock(name) }];
const state = (name, spec) => [`state-${name}`, { held: [], menu: false, outlet: true, steps: async () => {}, ready: CHARTS_DRAWN, history: { '24h': example('history/24h') }, ...spec }];
const STEADY = example('summary/verified');

export const MOCK_PAGES = ['chronicle-models', 'chronicle-models-change', 'haystack-models', 'haystack-models-held', 'manure-models', 'blabber-models-empty', 'chronicle-models-annotation'];

export const SCENARIOS = new Map([
  page('chronicle-models', { app: 'chronicle', history: { '24h': mock('chronicle-models') } }),
  page('chronicle-models-change', { app: 'chronicle', history: { '24h': mock('chronicle-models-change'), '1h': mock('chronicle-models-change') }, ready: '[data-notice="change"] .models-progress-line > .muted' }),
  page('haystack-models', { app: 'haystack', menu: true, history: { '1h': mock('haystack-models') }, held: ['history/24h'], steps: async d => { await d.choose('Range', '1 h'); await d.choose('Calls', 'Queries'); } }),
  page('haystack-models-held', { app: 'haystack', history: { '1h': mock('haystack-models-held') }, held: ['history/24h'], steps: d => d.choose('Range', '1 h') }),
  page('manure-models', { app: 'manure', history: { '7d': mock('manure-models') }, held: ['history/24h'], steps: async d => { await d.choose('Range', '7 d'); await d.openData('latency'); }, ready: '[data-chart-data="latency"] table tbody tr' }),
  page('blabber-models-empty', { app: 'blabber', history: {}, ready: '[data-role="embedding"][data-state="not-configured"]' }),
  page('chronicle-models-annotation', { app: 'chronicle', history: { '24h': mock('chronicle-models-annotation') }, steps: d => d.choose('Model', 'Annotation') }),

  // The mockups' page 7 with the second purpose chosen: no page draws it; for a capture and the audit.
  state('annotation-mcp-test', { app: 'chronicle', summary: mock('chronicle-models-annotation'), history: { '24h': mock('chronicle-models-annotation') }, steps: async d => { await d.choose('Model', 'Annotation'); await d.choose('Calls', 'MCP test'); } }),
  state('no-embedding', { app: 'haystack', summary: example('summary/no-embedding'), history: {}, ready: '[data-state="not-configured"]' }),
  state('no-embedding-annotation', { app: 'chronicle', summary: example('summary/no-embedding-annotation'), history: {}, ready: '[data-role="annotation"]' }),
  state('declared', { app: 'manure', summary: example('summary/declared') }),
  state('verified', { app: 'chronicle', summary: STEADY }),
  state('unverified', { app: 'haystack', summary: example('summary/unverified') }),
  state('hold', { app: 'chronicle', summary: example('summary/changed'), ready: '[data-notice="hold"]' }),
  state('rebuilding', { app: 'chronicle', summary: example('summary/rebuilding'), history: { '24h': example('history/24h'), '1h': example('history/1h') }, ready: '[data-notice="change"] .models-progress-line > .muted' }),
  state('elsewhere', { app: 'haystack', summary: example('summary/adopted-elsewhere'), ready: '[data-notice="elsewhere"]' }),
  state('adopted-none', { app: 'haystack', summary: example('summary/adopted-none') }),
  state('index-not-read', { app: 'blabber', summary: example('summary/index-not-read'), ready: '.index-missing' }),
  state('earlier-counts', { app: 'haystack', summary: example('summary/earlier-counts'), ready: '.earlier-table tbody tr' }),
  state('earlier-truncated', { app: 'haystack', summary: example('summary/earlier-truncated'), ready: '.earlier-more' }),
  state('loading', { app: 'haystack', summary: STEADY, held: ['history/24h'], ready: `${PERFORMANCE} .models-status` }),
  state('no-calls', { app: 'haystack', summary: STEADY, history: { '1h': example('history/1h-no-calls') }, held: ['history/24h'], steps: d => d.choose('Range', '1 h') }),
  state('gap', { app: 'haystack', summary: STEADY, history: { '1h': example('history/1h-gap') }, held: ['history/24h'], steps: d => d.choose('Range', '1 h'), ready: '.chart-gap' }),
  state('nothing-recorded', { app: 'haystack', summary: STEADY, history: { '1h': example('history/1h-nothing-recorded') }, held: ['history/24h'], steps: d => d.choose('Range', '1 h'), ready: '[data-chart="backlog"] .chart-empty' }),
  state('mark', { app: 'manure', summary: STEADY, history: { '7d': example('history/7d-mark') }, held: ['history/24h'], steps: d => d.choose('Range', '7 d'), ready: '.chart-mark' }),
  state('30d', { app: 'manure', summary: STEADY, history: { '30d': example('history/30d') }, held: ['history/24h'], steps: d => d.choose('Range', '30 d') }),
  state('largest', { app: 'chronicle', summary: STEADY, history: { '24h': example('history/24h-largest') } }),
  // The plane's own answer of a day in which a third of the annotation calls completed without reporting their tokens.
  state('annotation-usage-partial', { app: 'chronicle', summary: STEADY, history: { '24h': example('history/24h-annotation-usage-partial') }, steps: d => d.choose('Model', 'Annotation') }),
  state('history-unavailable', { app: 'haystack', summary: STEADY, history: { '24h': { status: 503 } }, ready: '[data-notice="history-unavailable"]' }),
  state('history-failed', { app: 'haystack', summary: STEADY, history: { '24h': { text: 'no answer of the plane' } }, ready: '[data-notice="history-failed"]' }),
  state('history-version', { app: 'haystack', summary: STEADY, history: { '24h': { ...example('history/24h'), version: 2 } }, ready: '[data-notice="history-version"]' }),
  state('history-unauthorized', { app: 'haystack', summary: STEADY, history: { '24h': { status: 401 } }, ready: '[data-notice="history-unauthorized"]' }),
  state('summary-unavailable', { app: 'haystack', summary: { status: 503 }, history: {}, ready: '[data-notice="summary-unavailable"]' }),
  state('summary-failed', { app: 'haystack', summary: { status: 500 }, history: {}, ready: '[data-notice="summary-failed"]' }),
  state('summary-version', { app: 'haystack', summary: { ...STEADY, version: 2 }, history: {}, ready: '[data-notice="summary-version"]' }),
  state('unauthorized', { app: 'haystack', summary: { status: 401 }, history: {}, ready: '[data-notice="summary-unauthorized"]' }),
  state('signed-out', { app: 'haystack', summary: STEADY, outlet: false, ready: '[data-host-main]' })
]);
