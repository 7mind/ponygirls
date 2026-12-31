// Fake of /api/models/v1 for the harness: answers the injected `fetch` of models.js with what a scenario names for
// each resource. Development and test scaffolding only; never served by a dashboard.
//
// A resource is 'summary' or 'history/<range>'. What it answers (`behaviours[resource]`) is one of
//   { answer }    status 200 with that answer in UEBA
//   { status }    that status with a refusal's body (the services' own form differs; the view reads the status)
//   { text }      status 200 with a malformed frame
// A resource without a behaviour is a mistake of the scenario and throws. `hold(resource)` makes its requests wait
// until the returned function is called; a waiting request whose signal is aborted ends as an aborted fetch does.
import { UEBA_MEDIA_TYPE, encodeModelsResponse } from '../models-ueba.js';

const API = '/api/models/v1';
const HEADERS = { 'Content-Type': UEBA_MEDIA_TYPE, 'Cache-Control': 'no-store' };

export function createFakeModelsServer(behaviours, onCall) {
  const calls = [], gates = new Map();
  function respond(resource, path) {
    if (!Object.hasOwn(behaviours, resource)) throw new Error(`The scenario names no answer for ${resource}`);
    const behaviour = behaviours[resource];
    const reply = (status, value) => new Response(encodeModelsResponse(path, status, value), { status, headers: HEADERS });
    if (Object.hasOwn(behaviour, 'answer')) return reply(200, behaviour.answer);
    if (Object.hasOwn(behaviour, 'status')) return reply(behaviour.status, { code: 'refused', message: 'refused' });
    if (Object.hasOwn(behaviour, 'text')) return new Response(behaviour.text, { status: 200, headers: HEADERS });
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
    if (options.headers.Accept !== UEBA_MEDIA_TYPE) return new Response(null, { status: 406, headers: { 'Cache-Control': 'no-store' } });
    return respond(resource, url.pathname);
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
