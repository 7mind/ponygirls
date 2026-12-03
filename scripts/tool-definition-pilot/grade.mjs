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
 * A gate or a review as the tool resolves it (normalizeGateSpec of ponygirls-subagents): a single `model` is a panel
 * of one, and the shared thinking level and rubric fill every reviewer that has none of its own.
 */
export function resolvedSpecification(value) {
  if (!isObject(value)) return value;
  const { model, thinkingLevel, prompt, reviewers, ...rest } = value;
  const slots = reviewers === undefined ? (model === undefined ? undefined : [{ model }]) : reviewers;
  if (!Array.isArray(slots)) return { ...rest, reviewers: slots };
  return { ...rest, reviewers: slots.map(slot => isObject(slot) ? { ...slot, thinkingLevel: slot.thinkingLevel ?? thinkingLevel, prompt: slot.prompt ?? prompt } : slot) };
}

/** A call's arguments with every gate and review resolved; the expectations are written against this form. */
export function resolvedArguments(tool, args) {
  if (!isObject(args)) return args;
  const out = { ...args };
  for (const key of SPECIFICATIONS[tool] ?? []) if (key in out) out[key] = resolvedSpecification(out[key]);
  return out;
}

const text = value => typeof value === 'string' && value.trim() !== '';
const integer = value => Number.isInteger(typeof value === 'string' && /^\d+$/.test(value) ? Number(value) : value);
/**
 * Why the tool would refuse a gate (`mode` gate) or a review, or null: the declared schema of the specification and
 * the rules normalizeGateSpec adds, which are the same in both arms. pi's coercion of a numeric string is allowed.
 */
export function specificationRefusal(value, mode) {
  if (!isObject(value)) return 'not an object';
  const model = candidate => isObject(candidate) && text(candidate.provider) && text(candidate.id);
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
};

/** Whether the values at a path satisfy a matcher: at least one of them, or none being there under `absentOr`. */
export function holds(values, matcher) {
  const [kind, expected] = Object.entries(matcher)[0];
  if (Object.keys(matcher).length !== 1) throw new Error(`A matcher has one kind: ${JSON.stringify(matcher)}`);
  if (kind === 'absentOr') return values.length === 0 || holds(values, expected);
  if (!Object.hasOwn(MATCHERS, kind)) throw new Error(`Unknown matcher ${kind}`);
  return values.some(value => MATCHERS[kind](value, expected));
}

/** The requirements of one expected call that a call's arguments fail, as the paths concerned. */
export function failures(expected, tool, args) {
  const resolved = resolvedArguments(tool, args);
  const failed = Object.entries(expected.expect ?? {}).filter(([path, matcher]) => !holds(valuesAt(resolved, path), matcher)).map(([path]) => path);
  const present = (expected.absent ?? []).filter(path => valuesAt(resolved, path).length > 0).map(path => `absent:${path}`);
  return [...failed, ...present];
}

/** Whether the call would be refused before the tool acts: by pi's check, or as a gate or review the tool rejects. */
export function refusal(call) {
  if (call.result !== null && call.result.isError && call.result.text.startsWith(PI_REFUSAL)) return 'pi';
  if (!isObject(call.arguments)) return null;
  for (const key of SPECIFICATIONS[call.name] ?? []) {
    if (call.arguments[key] === undefined) continue;
    const reason = specificationRefusal(call.arguments[key], key);
    if (reason !== null) return `${key}: ${reason}`;
  }
  return null;
}

/** A call's arguments without those given as null: pi reads a null as an argument left out. Only at the top: inside a gate, `maxRounds: null` says something. */
const withoutNulls = args => isObject(args) ? Object.fromEntries(Object.entries(args).filter(([, value]) => value !== null)) : args;

/**
 * One run's outcome. `calls` are the session's calls in order, as the runner stored them:
 * `{ name, arguments, result: { isError, text } | null }`. `nullsAbsent` is coding v2's reading of a null argument.
 */
export function gradeRun(scenario, calls, nullsAbsent = true) {
  if (nullsAbsent) calls = calls.map(item => ({ ...item, arguments: withoutNulls(item.arguments) }));
  const candidates = [{ kind: 'right', ...scenario }, ...(scenario.alternatives ?? []).map(item => ({ kind: 'right', ...item })), ...(scenario.firstSteps ?? []).map(item => ({ kind: 'first-step', ...item }))];
  const tools = new Set(candidates.map(item => item.tool));
  const call = calls.find(item => tools.has(item.name));
  const others = calls.filter(item => item !== call).map(item => item.name);
  if (call === undefined) return { outcome: calls.length === 0 ? 'no-call' : 'other-tool', failed: [], refused: null, good: false, others };
  const refused = refusal(call);
  let best = null;
  for (const candidate of candidates.filter(item => item.tool === call.name)) {
    const failed = failures(candidate, call.name, call.arguments);
    if (best === null || failed.length < best.failed.length) best = { kind: candidate.kind, failed };
  }
  const outcome = best.failed.length === 0 ? best.kind : 'wrong-args';
  return { outcome, failed: best.failed, refused, good: outcome !== 'wrong-args' && refused === null, others };
}
