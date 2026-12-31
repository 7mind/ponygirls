/* Helpers shared by the dashboard modules: DOM construction, formatting, content-link validation, the addresses of
 * the views and the connection state (what the dashboard can currently reach). No HTML injection: text always goes through textContent.
 */
"use strict";

import { UEBA_MEDIA_TYPE } from "./current/BaboonSharedRuntime.js";

export var API = "/api/current";
export const NIL_REQUEST_ID = "00000000-0000-0000-0000-000000000000";
// As in the Python client, leave room for a full page of UTF-8 metadata and for directory manifests.
export const MAX_REPLY_BYTES = 32 * 1024 * 1024;
export const MAX_SMALL_REPLY_BYTES = 4 * 1024 * 1024;

// randomUUID needs a secure context; getRandomValues is also available on opted-in HTTP hosts.
export function requestId() {
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  bytes[6] = (bytes[6] & 15) | 64; bytes[8] = (bytes[8] & 63) | 128;
  const hex = Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}
export function errorCode(name) { return name.replace(/[A-Z]/g, (letter, index) => (index > 0 ? '-' : '') + letter.toLowerCase()); }

// Bound the decoded HTTP body as it arrives, even with no Content-Length or with compression. The connection
// monitor must enforce the limit on its clone too, but only needs the bytes to recognise a gateway response.
async function readBody(response, limit, collect = true) {
  if (!response.body) return new Uint8Array();
  const reader = response.body.getReader();
  let bytes = new Uint8Array(), size = 0;
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) return bytes.subarray(0, size);
      if (limit === null) continue;
      if (size + value.length > limit) {
        // Do not wait on cancellation: the other branch of a clone may still be reading.
        reader.cancel().catch(() => {});
        throw new Error('bad-response');
      }
      if (!collect) { size += value.length; continue; }
      if (size + value.length > bytes.length) {
        const grown = new Uint8Array(Math.min(limit, Math.max(bytes.length * 2, size + value.length)));
        grown.set(bytes); bytes = grown;
      }
      bytes.set(value, size);
      size += value.length;
    }
  } finally { reader.releaseLock(); }
}
const isUeba = response => response.headers.get('Content-Type')?.toLowerCase() === UEBA_MEDIA_TYPE;
export function readUebaBody(response, successLimit = MAX_SMALL_REPLY_BYTES) {
  if (!isUeba(response)) {
    response.body?.cancel().catch(() => {});
    throw new Error('bad-response');
  }
  return readBody(response, response.ok ? successLimit : MAX_SMALL_REPLY_BYTES);
}
export var ID_RE = /^[0-9a-f]{32}$/;
// A control that opens a new tab says so in its title and ends its accessible name with this note.
export var NEW_TAB_NOTE = " (opens in a new tab)";
// Connection indicator timing. A heartbeat is sent only after IDLE_CHECK_MS without any other request while the server
// answers; after a failure (or before the first answer) the checks start at RETRY_FIRST_MS and double up to RETRY_MAX_MS.
export var CONNECTION = {
  IDLE_CHECK_MS: 30000,
  RETRY_FIRST_MS: 5000,
  RETRY_MAX_MS: 60000,
  PROBE_TIMEOUT_MS: 10000,
  // Statuses a gateway answers when the application is down; Manure's own answers in this range are told apart by their body.
  GATEWAY_STATUSES: [502, 503, 504]
};

export function domHelpers(document) {
  function $(id) { return document.getElementById(id); }
  function setText(id, text) { $(id).textContent = text; }
  function element(tag, text, className) {
    var node = document.createElement(tag);
    if (text !== null) { node.textContent = text; }
    if (className !== null) { node.className = className; }
    return node;
  }
  return { $: $, setText: setText, element: element };
}
export function errorLabel(error) {
  return error && /^[a-z0-9-]+$/.test(error.message) ? error.message : "network-error";
}
export function bytes(value) {
  if (typeof value === "bigint") { value = Number(value); }
  if (typeof value !== "number" || !Number.isFinite(value) || value < 0) { return "—"; }
  var units = ["B", "KiB", "MiB", "GiB", "TiB"];
  var index = 0;
  while (value >= 1024 && index < units.length - 1) { value /= 1024; index++; }
  return (index === 0 ? String(value) : value.toFixed(1)) + " " + units[index];
}
export function dateText(value, empty) {
  if (value === null || value === undefined) { return empty; }
  var date = new Date(value);
  return Number.isFinite(date.getTime()) ? date.toLocaleString() : "Unknown";
}
export function expired(item) { return typeof item.expires_at === "string" && Date.parse(item.expires_at) <= Date.now(); }
// The content link of an artifact, or null unless it is its isolated subdomain root or this origin's /view/<id> path.
export function contentUrl(info, dashboardOrigin) {
  if (typeof info.content_url !== "string" || info.content_url === "") { return null; }
  try {
    var url = new URL(info.content_url);
    if ((url.protocol !== "http:" && url.protocol !== "https:") || url.username || url.password ||
        !ID_RE.test(info.artifact_id) || url.search || url.hash) { return null; }
    var subdomain = url.hostname.split(".")[0] === info.artifact_id && url.pathname === "/";
    var pathMode = url.origin === dashboardOrigin &&
      (url.pathname === "/view/" + info.artifact_id || url.pathname === "/view/" + info.artifact_id + "/");
    if (!subdomain && !pathMode) { return null; }
    return url.href;
  } catch (_error) { return null; }
}

// ── The open address ─────────────────────────────────────────────────────
// /?open=<id>&next=<path>: where an artifact's own host sends a browser that presents no grant (CONTRACT §7.3.2).
// What a query asks for: null when it has no `open`; { id, next } for an open address, which is exactly the two
// parameters, an artifact id and a path; { invalid: true } for any other query with an `open`.
export function openRequest(search) {
  var params = new URLSearchParams(search);
  if (!params.has("open")) { return null; }
  var id = params.get("open"), next = params.get("next");
  return Array.from(params.keys()).length === 2 && next !== null && ID_RE.test(id) && next.startsWith("/") ? { id: id, next: next } : { invalid: true };
}
// The address of the page `next` under a content link, without a query or a fragment that `next` holds; null unless
// it is of the content link's origin and under its path.
export function contentPage(content, next) {
  try {
    var link = new URL(content.replace(/\/$/, "") + "/"), page = new URL(content.replace(/\/$/, "") + next);
    page.search = ""; page.hash = "";
    return page.origin === link.origin && page.pathname.startsWith(link.pathname) ? page.href : null;
  } catch (_error) { return null; }
}

// ── Addresses ────────────────────────────────────────────────────────────
// #/artifacts?query=… (the list) · #/search?query=… (the same expression as cards) · #/artifact/<id>?query=… ·
// #/upload · #/cli. The two list views write and read their expression alike.
export var LIST_ROUTES = { catalogue: "#/artifacts", search: "#/search" };
// The address of a view at `path` that holds the expression; an empty expression adds no query.
export function routeAddress(path, expression) {
  var params = new URLSearchParams();
  if (expression) { params.set("query", expression); }
  var query = params.toString();
  return path + (query ? "?" + query : "");
}
// The view a fragment names, the artifact of an artifact page, and the fragment's parameters. A fragment that names no
// view is the list.
export function parseAddress(hash) {
  var queryAt = hash.indexOf("?");
  var match = /^#\/artifact\/([0-9a-f]{32})(?:\?|$)/.exec(hash);
  var page = /^#\/(search|upload|cli)(?:\?|$)/.exec(hash);
  return { view: match ? "detail" : page ? page[1] : "catalogue", id: match ? match[1] : null,
    params: new URLSearchParams(queryAt === -1 ? "" : hash.slice(queryAt + 1)) };
}
// Fragments that begin #models belong to the shared Models view (models.js), whatever follows the prefix, on a server
// that has the view and until the server has said whether it has one (`modelsView` null): the workspace then reads
// nothing of them. Once the server is known to have no Models view (false) such a fragment is no module's, and is
// read as every fragment that names no view is.
export var MODELS_PREFIX = "#models";
export function modelsFragment(hash, modelsView) { return modelsView !== false && hash.startsWith(MODELS_PREFIX); }
// The address the workspace reads for a fragment: nothing of a fragment of the Models view, which is the list without
// a parameter.
export function workspaceAddress(hash, modelsView) { return parseAddress(modelsFragment(hash, modelsView) ? "" : hash); }

// ── Connection state ─────────────────────────────────────────────────────
// Whether the dashboard can currently reach the server, from the outcome of every request it makes (connection.fetch
// wraps the page's fetch) and from a heartbeat while nothing else is going on. Phases: "connecting" (no answer yet),
// "live" (the latest request or heartbeat was answered), "offline" (it was not: connection refused or lost, in the
// middle of the answer too, no answer in time, or a gateway's error page). Any answer counts, a 401 or an application
// error included: the server is there.
// env: { fetch, document, window, now(), probe(fetch, signal), answeredByManure(path, init, status, bytes) } — probe sends one
// unauthenticated heartbeat through the fetch it is given, so its outcome is recorded like every other request's;
// answeredByManure tells a gateway-status response Manure produced from a gateway's own.
export function createConnection(env) {
  var window = env.window, document = env.document;
  var phase = "connecting", failures = 0, lastAnswerAt = null, lastFailure = null, pending = 0;
  var timer = null, nextCheckAt = null, started = false, inflight = null;
  var listeners = [];

  function snapshot() {
    return { phase: phase, failures: failures, lastAnswerAt: lastAnswerAt, lastFailure: lastFailure, nextCheckAt: nextCheckAt, pending: pending };
  }
  function notify() { listeners.forEach(function (listener) { listener(snapshot()); }); }
  function hidden() { return document.visibilityState === "hidden"; }
  // One timer: every outcome re-arms it, so a heartbeat is sent only when nothing else was.
  function schedule() {
    window.clearTimeout(timer);
    timer = null; nextCheckAt = null;
    if (!started || hidden()) { return; }
    var delay = phase === "live" ? CONNECTION.IDLE_CHECK_MS
      : Math.min(CONNECTION.RETRY_FIRST_MS * Math.pow(2, Math.max(failures, 1) - 1), CONNECTION.RETRY_MAX_MS);
    nextCheckAt = env.now() + delay;
    timer = window.setTimeout(check, delay);
  }
  function answered() {
    phase = "live"; failures = 0; lastAnswerAt = env.now();
    schedule(); notify();
  }
  function failed(reason) {
    phase = "offline"; failures++; lastFailure = { reason: reason, at: env.now() };
    schedule(); notify();
  }
  // A heartbeat from the timer waits for the one in flight; a forced check (tab shown, browser online, Check now)
  // replaces it, which may be stuck on a connection that no longer exists.
  function check(forced) {
    if (inflight !== null) {
      if (forced !== true) { return; }
      inflight.controller.abort();
    }
    var heartbeat = { controller: new window.AbortController(), limit: null };
    inflight = heartbeat;
    heartbeat.limit = window.setTimeout(function () {
      heartbeat.controller.abort(new window.DOMException("No answer within " + CONNECTION.PROBE_TIMEOUT_MS + " ms", "TimeoutError"));
    }, CONNECTION.PROBE_TIMEOUT_MS);
    // observedFetch records the outcome, a failing or stalled body and the timeout included; a malformed answer is still
    // an answer, so a rejection adds nothing.
    env.probe(observedFetch, heartbeat.controller.signal).catch(function () {}).then(function () {
      window.clearTimeout(heartbeat.limit);
      if (inflight === heartbeat) { inflight = null; schedule(); }
    });
  }
  function pathOf(input) { return new window.URL(String(input), "http://dashboard.invalid").pathname; }
  function transportFailed(error) {
    // Cancelling a request on purpose says nothing about the server.
    var name = error ? error.name : "";
    if (name === "AbortError") { notify(); } else { failed(name === "TimeoutError" ? "No answer in time" : "Network error"); }
  }
  // The verdict comes when the body is complete, not with the headers: a connection that drops or stalls after them is no
  // answer. The body is read on a clone, so it is judged even when the caller does not read it (an error status).
  function observedFetch(input, init) {
    pending++;
    return env.fetch(input, init).then(function (response) {
      var gateway = CONNECTION.GATEWAY_STATUSES.includes(response.status);
      // Use the requested format: an uploaded file can have any media type and no API frame limit.
      var structured = new Headers(init?.headers).get('Accept') === UEBA_MEDIA_TYPE;
      var limit = response.ok && init?.method !== 'PUT' ? MAX_REPLY_BYTES : MAX_SMALL_REPLY_BYTES;
      readBody(response.clone(), structured || gateway ? limit : null, gateway).then(function (bytes) {
        pending--;
        if (gateway && !(isUeba(response) && env.answeredByManure(pathOf(input), init, response.status, bytes))) {
          failed("HTTP " + response.status + " from a gateway");
        } else { answered(); }
      }, function (error) { pending--; transportFailed(error); });
      return response;
    }, function (error) {
      pending--;
      transportFailed(error);
      throw error;
    });
  }
  document.addEventListener("visibilitychange", function () {
    if (!started) { return; }
    if (hidden()) { schedule(); } else { check(true); }
  });
  window.addEventListener("online", function () { if (started && !hidden()) { check(true); } });
  return {
    fetch: observedFetch,
    snapshot: snapshot,
    subscribe: function (listener) { listeners.push(listener); },
    checkNow: function () { check(true); },
    start: function () { started = true; schedule(); }
  };
}
