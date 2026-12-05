// Fake of /api/models/v1 for the harness: answers the injected `fetch` of models.js with what a scenario names for
// each resource. Development and test scaffolding only; never served by a dashboard.
//
// A resource is 'summary' or 'history/<range>'. What it answers (`behaviours[resource]`) is one of
//   { answer }    status 200 with that JSON
//   { status }    that status with a refusal's body (the services' own form differs; the view reads the status)
//   { text }      status 200 with that text, which need not be JSON
// A resource without a behaviour is a mistake of the scenario and throws. `hold(resource)` makes its requests wait
// until the returned function is called; a waiting request whose signal is aborted ends as an aborted fetch does.
const API = '/api/models/v1';
const JSON_HEADERS = { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' };

export function createFakeModelsServer(behaviours, onCall) {
  const calls = [], gates = new Map();
  function respond(resource) {
    if (!Object.hasOwn(behaviours, resource)) throw new Error(`The scenario names no answer for ${resource}`);
    const behaviour = behaviours[resource];
    if (Object.hasOwn(behaviour, 'answer')) return new Response(JSON.stringify(behaviour.answer), { status: 200, headers: JSON_HEADERS });
    if (Object.hasOwn(behaviour, 'status')) return new Response(JSON.stringify({ error: { code: 'refused' } }), { status: behaviour.status, headers: JSON_HEADERS });
    if (Object.hasOwn(behaviour, 'text')) return new Response(behaviour.text, { status: 200, headers: JSON_HEADERS });
    throw new Error(`No such behaviour of the fake for ${resource}`);
  }
  async function fetch(input, options) {
    const url = new URL(String(input), 'http://harness');
    if (url.pathname !== API && !url.pathname.startsWith(`${API}/`)) throw new Error(`The models harness only answers ${API}: ${url.pathname}`);
    const resource = url.pathname === API ? 'summary' : url.pathname.slice(API.length + 1);
    // `beside`: how many requests of the same resource were in flight when this one was made.
    const beside = calls.filter(other => other.resource === resource && !other.answered && !other.aborted).length;
    const call = { resource, method: options.method, query: url.search, headers: Object.keys(options.headers).sort().join(','), credentials: options.credentials, beside, aborted: false, answered: false };
    calls.push(call); onCall({ ...call });
    const signal = options.signal;
    const aborted = () => { call.aborted = true; return new DOMException('The request was aborted', 'AbortError'); };
    if (signal.aborted) throw aborted();
    const gate = gates.get(resource);
    if (gate !== undefined) {
      await new Promise((resolve, reject) => {
        signal.addEventListener('abort', () => reject(aborted()), { once: true });
        gate.then(resolve);
      });
    }
    call.answered = true;
    return respond(resource);
  }
  return {
    fetch, calls, behaviours,
    hold(resource) {
      let release;
      gates.set(resource, new Promise(resolve => { release = resolve; }));
      return () => { gates.delete(resource); release(); };
    }
  };
}
