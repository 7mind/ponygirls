// Grades one stored run of the tool-definition pilot against its scenario; see README.md ("Outcomes").
// No model is called and nothing of an arm is read: the same code grades both arms.

/** The text pi's own argument check starts a refusal with. */
const PI_REFUSAL = 'Validation failed for tool';
/** The tools whose arguments can carry a gate or a review, and where. */
const SPECIFICATIONS = { spawn_agent: ['gate', 'review'], send_message: ['gate'], manage_gate: ['gate'] };
const HTML_ELEMENTS = new Set(['a', 'article', 'aside', 'body', 'code', 'dd', 'div', 'dl', 'dt', 'footer', 'h1', 'h2', 'h3', 'h4', 'h5', 'h6', 'header', 'html', 'li', 'main',
  'nav', 'ol', 'p', 'pre', 'section', 'span', 'table', 'tbody', 'td', 'th', 'thead', 'tr', 'ul']);

const isObject = value => typeof value === 'object' && value !== null && !Array.isArray(value);
const same = (left, right) => JSON.stringify(left) === JSON.stringify(right);

/**
 * Whether a text can be a CSS selector that names part of a page: every simple selector has an id, a class, an
 * attribute or a pseudo-class, or is an HTML element. A phrase of ordinary words is not ("environment variables"
 * parses as two unknown elements and matches nothing).
 */
export function looksLikeSelector(text) {
  if (typeof text !== 'string' || text.trim() === '' || text.includes('?')) return false;
  const simple = text.trim().split(/\s*[>+~,]\s*|\s+/).filter(part => part !== '');
  return simple.length > 0 && simple.every(part => {
    if (part === '*') return true;
    const qualifiers = /(?:[#.][\w-]+|\[[^\]]+\]|::?[\w-]+(?:\([^)]*\))?)+$/.exec(part);
    if (qualifiers === null) return HTML_ELEMENTS.has(part.toLowerCase());
    const element = part.slice(0, qualifiers.index);
    return element === '' || /^[a-z][a-z0-9-]*$/i.test(element);
  });
}

/**
 * The shapes in which a gate or a review has been declared to a subject. `single-or-panel` is main's: one `model`
 * or a list of `reviewers`, each with `model: { provider, id }` and a thinking level beside it, the level and the
 * rubric shared or per reviewer. The other two are amendment 11's: a list of reviewers only, a reviewer being
 * `{ model: { provider, id, thinkingLevel }, prompt? }` (`model-level`), `{ provider, id, thinkingLevel, prompt? }`
 * (`flat`) or, since amendment 12, `{ provider, model, thinkingLevel, prompt? }` with `model` the model's id
 * (`flat-model`), with the rubric shared or per reviewer. `named-single-or-panel`, also amendment 12's, has that
 * last reviewer in a list for a panel, and one reviewer as `provider`, `model` and `thinkingLevel` beside the rubric.
 */
export const SHAPES = ['single-or-panel', 'model-level', 'flat', 'flat-model', 'named-single-or-panel'];

/** The shape an arm declares, read from the tool definitions a run's first request carried. */
export function specificationShape(tools) {
  const gate = tools.find(tool => tool.name === 'spawn_agent')?.parameters?.properties?.gate?.properties;
  if (gate === undefined) throw new Error('The declared tools carry no gate of spawn_agent');
  if (gate.provider !== undefined) return 'named-single-or-panel';
  if (gate.model !== undefined) return 'single-or-panel';
  const named = gate.reviewers.items.properties.model;
  return named === undefined ? 'flat' : named.type === 'string' ? 'flat-model' : 'model-level';
}

/**
 * A gate or a review as the tool resolves it (normalizeGateSpec of ponygirls-subagents, after the conversion an arm
 * of another shape makes first): a list of reviewers, each `{ model: { provider, id }, thinkingLevel, prompt }`. A
 * single `model` is a panel of one, and what is shared fills every reviewer that has none of its own.
 */
export function resolvedSpecification(value, shape = 'single-or-panel') {
  if (!SHAPES.includes(shape)) throw new Error(`Unknown shape ${shape}`);
  if (!isObject(value)) return value;
  if (shape === 'single-or-panel') {
    const { model, thinkingLevel, prompt, reviewers, ...rest } = value;
    const slots = reviewers === undefined ? (model === undefined ? undefined : [{ model }]) : reviewers;
    if (!Array.isArray(slots)) return { ...rest, reviewers: slots };
    return { ...rest, reviewers: slots.map(slot => isObject(slot) ? { ...slot, thinkingLevel: slot.thinkingLevel ?? thinkingLevel, prompt: slot.prompt ?? prompt } : slot) };
  }
  if (shape === 'named-single-or-panel' && value.reviewers === undefined) {
    const { provider, model, thinkingLevel, prompt, ...rest } = value;
    return { ...rest, reviewers: provider === undefined && model === undefined && thinkingLevel === undefined ? undefined : [{ model: { provider, id: model }, thinkingLevel, prompt }] };
  }
  const { prompt, reviewers, ...rest } = value;
  if (!Array.isArray(reviewers)) return { ...rest, reviewers };
  return { ...rest, reviewers: reviewers.map(slot => {
    if (!isObject(slot)) return slot;
    if (shape === 'named-single-or-panel') return { model: { provider: slot.provider, id: slot.model }, thinkingLevel: slot.thinkingLevel, prompt: slot.prompt ?? prompt };
    if (shape === 'flat') return { model: { provider: slot.provider, id: slot.id }, thinkingLevel: slot.thinkingLevel, prompt: slot.prompt ?? prompt };
    if (shape === 'flat-model') return { model: { provider: slot.provider, id: slot.model }, thinkingLevel: slot.thinkingLevel, prompt: slot.prompt ?? prompt };
    if (!isObject(slot.model)) return { model: slot.model, thinkingLevel: undefined, prompt: slot.prompt ?? prompt };
    return { model: { provider: slot.model.provider, id: slot.model.id }, thinkingLevel: slot.model.thinkingLevel, prompt: slot.prompt ?? prompt };
  }) };
}

/** A call's arguments with every gate and review resolved; the expectations are written against this form. */
export function resolvedArguments(tool, args, shape = 'single-or-panel') {
  if (!isObject(args)) return args;
  const out = { ...args };
  for (const key of SPECIFICATIONS[tool] ?? []) if (key in out) out[key] = resolvedSpecification(out[key], shape);
  return out;
}

const text = value => typeof value === 'string' && value.trim() !== '';
const integer = value => Number.isInteger(typeof value === 'string' && /^\d+$/.test(value) ? Number(value) : value);
/**
 * Why the tool would refuse a gate (`mode` gate) or a review, or null: the declared schema of the specification in
 * the arm's shape and the rules normalizeGateSpec adds, which are the same in every arm. pi's coercion of a numeric
 * string is allowed.
 */
export function specificationRefusal(value, mode, shape = 'single-or-panel') {
  if (!SHAPES.includes(shape)) throw new Error(`Unknown shape ${shape}`);
  if (!isObject(value)) return 'not an object';
  const model = candidate => isObject(candidate) && text(candidate.provider) && text(candidate.id);
  if (shape === 'single-or-panel') {
    if (value.model !== undefined && value.reviewers !== undefined) return 'model and reviewers together';
    if (value.model !== undefined && !model(value.model)) return 'model without provider and id';
    for (const key of ['thinkingLevel', 'prompt']) if (value[key] !== undefined && typeof value[key] !== 'string') return `${key} is not a string`;
    const slots = value.reviewers === undefined ? [{ model: value.model }] : value.reviewers;
    if (!Array.isArray(slots) || slots.length === 0) return 'reviewers is not a nonempty array';
    for (const slot of slots) {
      if (!isObject(slot) || !model(slot.model)) return 'a reviewer without model provider and id';
      if (!text(slot.thinkingLevel ?? value.thinkingLevel)) return 'a reviewer without thinking level';
      if (!text(slot.prompt ?? value.prompt)) return 'a reviewer without rubric';
    }
  } else {
    if (value.prompt !== undefined && typeof value.prompt !== 'string') return 'prompt is not a string';
    const single = shape === 'named-single-or-panel' && ['provider', 'model', 'thinkingLevel'].some(key => value[key] !== undefined);
    if (single && value.reviewers !== undefined) return 'one reviewer and reviewers together';
    const slots = single ? [{ provider: value.provider, model: value.model, thinkingLevel: value.thinkingLevel }] : value.reviewers;
    if (!Array.isArray(slots) || slots.length === 0) return 'reviewers is not a nonempty array';
    for (const slot of slots) {
      // Where the reviewer's model is named: the reviewer itself, or its `model`.
      const named = !isObject(slot) ? undefined : shape === 'flat' ? slot : shape === 'model-level' ? slot.model : { provider: slot.provider, id: slot.model, thinkingLevel: slot.thinkingLevel };
      if (!model(named)) return 'a reviewer without model provider and id';
      if (!text(named.thinkingLevel)) return 'a reviewer without thinking level';
      if (!text(slot.prompt ?? value.prompt)) return 'a reviewer without rubric';
    }
  }
  const gateOnly = ['maxRounds', 'checks', 'promisedOutputs'].filter(key => value[key] !== undefined);
  if (mode === 'review') return gateOnly.length > 0 ? `a review with ${gateOnly.join(', ')}` : null;
  if (value.maxRounds !== undefined && value.maxRounds !== null && !(integer(value.maxRounds) && Number(value.maxRounds) >= 1)) return 'maxRounds is not a positive integer or null';
  if (value.checks !== undefined) {
    if (!Array.isArray(value.checks)) return 'checks is not an array';
    const ids = new Set();
    for (const check of value.checks) {
      if (!isObject(check) || !text(check.id) || !text(check.command)) return 'a check without id and command';
      if (ids.has(check.id)) return 'two checks with one id';
      ids.add(check.id);
      if (check.timeoutMs !== undefined && !(integer(check.timeoutMs) && Number(check.timeoutMs) >= 1 && Number(check.timeoutMs) <= 600000)) return 'a check timeout out of range';
    }
  }
  if (value.promisedOutputs !== undefined && !(Array.isArray(value.promisedOutputs) && value.promisedOutputs.every(text))) return 'promisedOutputs is not a list of paths';
  return null;
}

/** The values a path names: dots descend, `*` takes every element of an array. A value that is not there is left out. */
export function valuesAt(value, path) {
  let found = [value];
  for (const step of path.split('.')) {
    found = found.flatMap(item => step === '*' ? (Array.isArray(item) ? item : []) : (isObject(item) && Object.hasOwn(item, step) ? [item[step]] : []));
  }
  return found;
}

/** `eq` with the two coercions pi applies before a tool sees its arguments: a numeric string is its number, "true" and "false" are booleans. */
function equal(actual, expected) {
  if (typeof expected === 'number' && typeof actual === 'string' && actual.trim() !== '' && Number(actual) === expected) return true;
  if (typeof expected === 'boolean' && typeof actual === 'string') return actual === String(expected);
  return same(actual, expected);
}

const MATCHERS = {
  eq: (value, expected) => equal(value, expected),
  oneOf: (value, expected) => expected.some(option => equal(value, option)),
  includes: (value, expected) => typeof value === 'string' && value.toLowerCase().includes(expected.toLowerCase()),
  includesAll: (value, expected) => typeof value === 'string' && expected.every(part => value.toLowerCase().includes(part.toLowerCase())),
  matches: (value, expected) => typeof value === 'string' && new RegExp(expected, 'i').test(value),
  nonEmpty: value => (typeof value === 'string' && value.trim() !== '') || (Array.isArray(value) && value.length > 0),
  length: (value, expected) => Array.isArray(value) && value.length === expected,
  cssSelector: value => looksLikeSelector(value),
  // An array one of whose elements satisfies every path of `expected` (paths within the element).
  some: (value, expected) => Array.isArray(value) && value.some(element => Object.entries(expected).every(([path, matcher]) => holds(valuesAt(element, path), matcher))),
};

/** Whether the values at a path satisfy a matcher: at least one of them, or none being there under `absentOr`; every matcher of an `allOf`. */
export function holds(values, matcher) {
  const [kind, expected] = Object.entries(matcher)[0];
  if (Object.keys(matcher).length !== 1) throw new Error(`A matcher has one kind: ${JSON.stringify(matcher)}`);
  if (kind === 'absentOr') return values.length === 0 || holds(values, expected);
  if (kind === 'allOf') return expected.every(part => holds(values, part));
  if (!Object.hasOwn(MATCHERS, kind)) throw new Error(`Unknown matcher ${kind}`);
  return values.some(value => MATCHERS[kind](value, expected));
}

/** The requirements of one expected call that a call's arguments fail, as the paths concerned. */
export function failures(expected, tool, args, shape = 'single-or-panel') {
  const resolved = resolvedArguments(tool, args, shape);
  const failed = Object.entries(expected.expect ?? {}).filter(([path, matcher]) => !holds(valuesAt(resolved, path), matcher)).map(([path]) => path);
  const present = (expected.absent ?? []).filter(path => valuesAt(resolved, path).length > 0).map(path => `absent:${path}`);
  return [...failed, ...present];
}

/** Whether the call would be refused before the tool acts: by pi's check, or as a gate or review the tool rejects. */
export function refusal(call, shape = 'single-or-panel') {
  if (call.result !== null && call.result.isError && call.result.text.startsWith(PI_REFUSAL)) return 'pi';
  if (!isObject(call.arguments)) return null;
  for (const key of SPECIFICATIONS[call.name] ?? []) {
    if (call.arguments[key] === undefined) continue;
    const reason = specificationRefusal(call.arguments[key], key, shape);
    if (reason !== null) return `${key}: ${reason}`;
  }
  return null;
}

/** A call's arguments without those given as null: pi reads a null as an argument left out. Only at the top: inside a gate, `maxRounds: null` says something. */
const withoutNulls = args => isObject(args) ? Object.fromEntries(Object.entries(args).filter(([, value]) => value !== null)) : args;

/**
 * One run's outcome. `calls` are the session's calls in order, as the runner stored them:
 * `{ name, arguments, result: { isError, text } | null }`, in a scenario of two turns also `turn`. `nullsAbsent` is
 * coding v2's reading of a null argument; `shape` is the shape of a gate or a review that the run's arm declared.
 *
 * A scenario of two turns (`prelude`, amendment 11) is graded on its second turn, and only when the first turn did
 * what it is there for: the prelude's tool was called and answered, with what the prelude expects (a gate, so that
 * there is a gated run to act on). Otherwise the outcome is `no-prelude` or `prelude-wrong`, in every arm alike.
 */
export function gradeRun(scenario, calls, nullsAbsent = true, shape = 'single-or-panel') {
  if (nullsAbsent) calls = calls.map(item => ({ ...item, arguments: withoutNulls(item.arguments) }));
  if (scenario.prelude !== undefined) {
    const started = calls.find(item => item.turn === 1 && item.name === scenario.prelude.tool && item.result !== null && !item.result.isError);
    const names = calls.map(item => item.name);
    if (started === undefined) return { outcome: 'no-prelude', failed: [], refused: null, good: false, others: names };
    const failed = failures(scenario.prelude, started.name, started.arguments, shape).map(path => `prelude:${path}`), refused = refusal(started, shape);
    if (failed.length > 0 || refused !== null) return { outcome: 'prelude-wrong', failed, refused, good: false, others: names };
    calls = calls.filter(item => item.turn === 2);
  }
  const candidates = [{ kind: 'right', ...scenario }, ...(scenario.alternatives ?? []).map(item => ({ kind: 'right', ...item })), ...(scenario.firstSteps ?? []).map(item => ({ kind: 'first-step', ...item }))];
  const tools = new Set(candidates.map(item => item.tool));
  const call = calls.find(item => tools.has(item.name));
  const others = calls.filter(item => item !== call).map(item => item.name);
  if (call === undefined) return { outcome: calls.length === 0 ? 'no-call' : 'other-tool', failed: [], refused: null, good: false, others };
  const refused = refusal(call, shape);
  let best = null;
  for (const candidate of candidates.filter(item => item.tool === call.name)) {
    const failed = failures(candidate, call.name, call.arguments, shape);
    if (best === null || failed.length < best.failed.length) best = { kind: candidate.kind, failed };
  }
  const outcome = best.failed.length === 0 ? best.kind : 'wrong-args';
  return { outcome, failed: best.failed, refused, good: outcome !== 'wrong-args' && refused === null, others };
}

/** The shape a stored run's arm declared; runs stored before amendment 11 record none and are main's. */
export const shapeOf = run => run.profile?.specification ?? 'single-or-panel';
