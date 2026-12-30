/* Manure dashboard shell: session, masthead, fragment routes and the artifact catalogue as a list and as cards.
 * Same-origin management only; uploaded bytes never render here. Credentials and one-time
 * passwords stay transient. No HTML injection; account surfaces belong to account.js.
 */
import * as current from "./current-protocol.js";
import { ID_RE, NEW_TAB_NOTE, LIST_ROUTES, MODELS_PREFIX, routeAddress, modelsFragment, workspaceAddress, domHelpers, errorLabel, bytes, expired, contentUrl, openRequest, createConnection } from "./common.js";
import { createOverlays } from "./overlays.js";
import { createDetail } from "./detail.js";
import { createUpload } from "./upload.js";
import { createAccountClient, ACCOUNT_REQUEST_TIMEOUT_MS } from "./account-client.js";
import { MODELS_REQUEST_TIMEOUT_MS } from "./models-client.js";
import { parseExpression, serializeExpression, completeExpression, acceptCompletion, preselectedCompletion } from "./current-protocol.js";
import { createHoverIntent, highlightMatchParts, isComposingEvent, isPrimaryPointerEvent, measureCaretAnchor, moveActiveIndex, nextEscapeAction, positionPopupVertical, scrollOptionIntoView } from "./ui/query-combobox.js";

"use strict";

function expressionInput(input, popup, change, compositionChange, getOptions) {
  const document = input.ownerDocument;
  // `choice` is the hint Enter inserts; with none chosen (null) Enter is the form's.
  let composing = false, hints = [], choice = null, dismissed = null, escapeArmed = false;
  const hoverIntent = createHoverIntent(3);
  const stamp = () => JSON.stringify([input.value,input.selectionStart,input.selectionEnd]);
  const headEl = document.createElement('div');
  headEl.className = 'suggest-head';
  const headTitleEl = document.createElement('span');
  const headCountEl = document.createElement('span');
  headEl.append(headTitleEl, headCountEl);
  const listEl = document.createElement('div');
  listEl.setAttribute('role', 'listbox');
  listEl.setAttribute('aria-label', 'Expression suggestions');
  const footEl = document.createElement('footer');
  footEl.className = 'suggest-foot';
  footEl.setAttribute('aria-hidden', 'true');
  const kbd = (t) => { const k = document.createElement('kbd'); k.className = 'kbd'; k.textContent = t; return k; };
  const sMove = document.createElement('span'); sMove.append(kbd('↑'), ' ', kbd('↓'), ' select');
  const sOpen = document.createElement('span'); sOpen.append(kbd('Ctrl'), '+', kbd('Space'), ' reopen');
  const sEsc = document.createElement('span'); sEsc.append(kbd('Esc'), ' close');
  const sEnter = document.createElement('span'); sEnter.className = 'suggest-enter';
  footEl.append(sMove, sOpen, sEsc, sEnter);
  function updateFooter() {
    sEnter.textContent = 'Enter → ' + (choice === null ? 'Search' : 'Insert');
  }
  function close() {
    hints = []; choice = null; listEl.replaceChildren(); popup.replaceChildren(); popup.hidden = true;
    input.setAttribute('aria-expanded','false'); input.removeAttribute('aria-activedescendant');
  }
  function select(index, fromKeyboard) {
    choice = index;
    [...listEl.children].forEach((node,i)=>node.setAttribute('aria-selected',String(i === choice)));
    updateFooter();
    if (choice === null) { input.removeAttribute('aria-activedescendant'); return; }
    input.setAttribute('aria-activedescendant',popup.id+'-'+choice);
    if (fromKeyboard) {
      hoverIntent.markProgrammaticScroll();
      scrollOptionIntoView(listEl, choice);
    }
  }
  function refresh(force) {
    close();
    if (composing || document.activeElement !== input || input.selectionStart !== input.selectionEnd || (!force && dismissed === stamp())) return;
    const opts = typeof getOptions === 'function' ? getOptions() : undefined;
    hints = completeExpression(input.value, input.selectionStart, opts);
    hoverIntent.reset();
    const matchNeedle = hints.length > 0 ? input.value.slice(hints[0].start, input.selectionStart).replace(/^"/, '') : '';
    for (const [index,hint] of hints.entries()) {
      const option = document.createElement('div'); option.id = popup.id+'-'+index;
      option.setAttribute('role','option');
      const main = document.createElement('div'); main.className = 'suggest-main';
      const label = document.createElement('span'); label.className = 'suggest-label';
      for (const part of highlightMatchParts(hint.label, matchNeedle)) {
        if (part.match) { const m = document.createElement('mark'); m.textContent = part.text; label.append(m); }
        else label.append(document.createTextNode(part.text));
      }
      main.append(label);
      if (hint.detail) {
        const desc = document.createElement('div'); desc.className = 'suggest-desc';
        desc.textContent = hint.detail;
        main.append(desc);
      }
      const meta = document.createElement('div'); meta.className = 'suggest-meta';
      if (hint.scope) {
        const scopePill = document.createElement('small'); scopePill.className = 'suggest-kind';
        scopePill.dataset.kind = 'scope'; scopePill.textContent = hint.scope;
        meta.append(scopePill);
      }
      const kindPill = document.createElement('small'); kindPill.className = 'suggest-kind';
      const kind = hint.kind === 'field' ? 'field' : 'value';
      kindPill.dataset.kind = kind; kindPill.textContent = kind;
      meta.append(kindPill);
      option.append(main, meta);
      option.addEventListener('mousedown', event => { if (isPrimaryPointerEvent(event)) event.preventDefault(); });
      option.addEventListener('mousemove', event => {
        if (hoverIntent.shouldActivate(event.clientX, event.clientY) && choice !== index) select(index, false);
      });
      option.addEventListener('click', event => { if (isPrimaryPointerEvent(event) && !composing) accept(index); });
      listEl.append(option);
    }
    if (hints.length) {
      const fieldMatch = hints[0].kind !== 'field' ? /([a-z][a-z0-9-]*):\s*$/i.exec(input.value.slice(0, hints[0].start)) : null;
      headTitleEl.textContent = fieldMatch ? (fieldMatch[1].toLowerCase() + ': values') : 'Filter fields';
      headCountEl.textContent = hints.length + (hints.length === 1 ? ' option' : ' options');
      popup.replaceChildren(headEl, listEl, footEl);
      popup.hidden = false;
      input.setAttribute('aria-expanded','true');
      const bar = input.closest('.querybar');
      measureCaretAnchor(input, bar, popup, hints[0].start, 440);
      positionPopupVertical(popup, bar);
      select(preselectedCompletion(input.selectionStart, hints), false);
    }
  }
  function accept(index) {
    if (composing || !hints[index]) return;
    const next = acceptCompletion(input.value,hints[index]);
    input.value = next.expression; input.focus(); input.setSelectionRange(next.caret,next.caret);
    dismissed = input.value[next.caret-1] === ':' ? null : stamp();
    escapeArmed = false;
    close(); change(); refresh(false);
  }
  listEl.addEventListener('mouseleave', () => {
    if (choice !== null && hints[0]?.kind === 'field') select(null, false);
  });
  input.addEventListener('input',()=>{ dismissed = null; escapeArmed = false; change(); refresh(false); });
  input.addEventListener('focus',()=>{ dismissed = null; escapeArmed = false; refresh(false); });
  input.addEventListener('click',()=>{ escapeArmed = false; refresh(false); });
  input.addEventListener('select',()=>refresh(false));
  input.addEventListener('keyup',event=>{ if (['ArrowLeft','ArrowRight','Home','End'].includes(event.key)) refresh(false); });
  input.addEventListener('blur',()=>{ escapeArmed = false; close(); });
  input.addEventListener('compositionstart',()=>{ composing = true; compositionChange(true); close(); });
  input.addEventListener('compositionend',()=>{ composing = false; compositionChange(false); dismissed = null; change(); refresh(false); });
  input.addEventListener('keydown',event=>{
    if (isComposingEvent(event, composing)) { if (event.key === 'Enter') event.preventDefault(); return; }
    if (event.key === ' ' && event.ctrlKey) {
      event.preventDefault();
      dismissed = null;
      escapeArmed = false;
      refresh(true);
      return;
    }
    if (event.key === 'Escape') {
      event.preventDefault(); event.stopPropagation();
      const action = nextEscapeAction(hints.length > 0, input.value.length > 0, hints.length === 0);
      if (action === 'dismiss') { dismissed = stamp(); escapeArmed = true; close(); }
      else if (action === 'clear') { escapeArmed = false; reset(); }
      else if (action === 'arm') { escapeArmed = true; }
    } else if (event.key === 'Tab') { dismissed = stamp(); escapeArmed = false; close(); }
    else if (!hints.length && event.key === 'ArrowDown' && dismissed !== null) {
      event.preventDefault(); dismissed = null; refresh(true);
    } else if (hints.length && ['ArrowDown','ArrowUp'].includes(event.key)) {
      event.preventDefault();
      select(moveActiveIndex(choice, event.key === 'ArrowDown' ? 1 : -1, hints), true);
    } else if (event.key === 'Enter' && choice !== null) { event.preventDefault(); accept(choice); }
    // Enter with no hint chosen is the form's: it applies the expression as typed. The hints close.
    else if (event.key === 'Enter') { dismissed = stamp(); escapeArmed = false; close(); }
    else if (['ArrowLeft','ArrowRight','Home','End'].includes(event.key)) {
      window.requestAnimationFrame(() => refresh(false));
    }
  });
  function reset() {
    if (composing) return;
    input.value = ''; input.focus(); input.setSelectionRange(0,0); dismissed = stamp(); escapeArmed = false; close(); change();
  }
  return {reset,close,isOpen:()=>!popup.hidden};
}


(function (document, window, networkFetch) {
  var PAGE_LIMIT = 25;
  var SKELETON_ROWS = 14;
  var SOON_MS = 48 * 3600 * 1000;
  var MINUTE_MS = 60 * 1000, HOUR_MS = 60 * MINUTE_MS, DAY_MS = 24 * HOUR_MS;
  var ACCOUNT_PREFIX = "#account";
  // The resource of the shared Models view, and the status of a server that has no such view.
  var MODELS_PATH = "/api/models/v1";
  var NO_SUCH_OPERATION = 404;
  var LIST_CACHE_ENTRIES = 8;
  var VIEWS = { catalogue: "dashboard-section", search: "dashboard-section", upload: "upload-section", cli: "cli-section", detail: "detail-section" };
  // The two presentations of an applied expression (LIST_ROUTES), the table and the cards: the navigation entry of each,
  // its link in the presentation switch, and what an artifact page opened from it calls the way back.
  var LISTS = {
    catalogue: { nav: "artifacts", link: "presentation-list", label: "Artifacts", back: "Back to artifacts" },
    search: { nav: "search", link: "presentation-cards", label: "Search", back: "Back to search" }
  };
  var SORT_NAMES = { name: "Name", kind: "Kind", visibility: "Access", state: "State", total_bytes: "Size", file_count: "Files",
    created_at: "Created", expires_at: "Expires", created_by_user: "Owner" };
  var SCORE_DECIMALS = 4;
  var EMPTY_KEY = JSON.stringify(parseExpression(""));
  var ACCESS_CHIPS = { internal: ["chip", "lock", "Internal"], external: ["chip chip-warn", "key", "External"], public: ["chip chip-info", "external", "Public"] };
  var STATES = { uploading: ["status status-run", "Uploading"], publishing: ["status status-run", "Publishing"] };
  var EVIDENCE = { name: "Name", manifestpath: "Manifest path", tag: "Tag", hostname: "Hostname", projectpath: "Project path" };
  var listGeneration = 0;
  var pendingPage = null;
  var pendingReset = false;
  var readBusy = false;
  var queuedRead = null;
  var capabilities = null;
  var capabilitiesError = false;
  var capabilityGeneration = 0;
  var searchPage = null;
  var submittedKey = null;
  var composing = false;
  var pointerCompositionBlocked = false;
  var nextCursor = null;
  var loadedKey = "";
  var summaries = [];
  var listError = false;
  var observer = null;
  var view = null;
  // The navigation entry marked last (null: none, as before the first marking and on an account page).
  var markedNav = null;
  // Whether the server has a Models view: null until it has answered for the signed-in identity (showModelsEntry).
  var modelsView = null;
  // Whether an account page, and whether the Models view, is shown in the place of the workspace view (markCovered).
  var accountOpen = false, modelsOpen = false;
  // Where the catalogue was left (rows stay cached): restored on return, keyed by the applied query.
  var listPlace = null;
  var detailFromList = false;
  // Loaded chains of applied queries left behind, keyed like loadedKey, for history navigation back to them.
  var listCache = new Map();
  var dragDepth = 0;
  var state = readRoute().state;
  // The list view that holds the applied expression and the loaded rows: the one the address belongs to (listOf), or
  // was shown last.
  var listView = listOf(readRoute()) === null ? "catalogue" : listOf(readRoute());
  // Where each list view was last: its navigation entry returns there.
  var listAddresses = Object.assign({}, LIST_ROUTES);
  var dateFormat = new Intl.DateTimeFormat(undefined, { month: "short", day: "numeric", hour: "2-digit", minute: "2-digit", hourCycle: "h23" });
  var dayFormat = new Intl.DateTimeFormat(undefined, { month: "short", day: "numeric" });
  var overlays = createOverlays(document, window);
  // Every request below goes through the connection's fetch: its outcome is what the masthead indicator shows.
  var connection = createConnection({ fetch: networkFetch, document: document, window: window, now: function () { return Date.now(); },
    probe: current.probe, answeredByManure: current.answeredByManure });
  var fetch = connection.fetch;
  // The shared account UI (account.js) takes window.fetch when it is evaluated, which index.html does after this module:
  // putting the connection's fetch there makes its requests (sign-in, sign-out, profile, tokens, users) count as well.
  window.fetch = connection.fetch;
  var ctx = Object.assign({ document: document, window: window, fetch: fetch, apiFetch: apiFetch, overlays: overlays,
    sessionEpoch: 0, authenticated: false, deleting: new Set(), accessMutations: new Map() }, domHelpers(document));
  var $ = ctx.$, setText = ctx.setText, element = ctx.element;
  var accountClient = createAccountClient({ fetch: fetch, requestTimeoutMs: ACCOUNT_REQUEST_TIMEOUT_MS, signal: null });
  var detail = createDetail(ctx, { readRoute: readRoute, routeIs: routeIs, routeHash: routeHash, renderList: renderList, invalidateCatalogue: invalidateCatalogue,
    failVisible: failVisible, backToList: backToList, showCatalogue: function () { showView(listView); }, suspendForDetail: suspendForDetail });
  var upload = createUpload(ctx, { showLoggedOut: showLoggedOut, reloadAfterUpload: reloadAfterUpload }, detail.copy);
  overlays.hydrateIcons(document);
  // Lists restore their own scroll position (restorePlace); the browser's would land on stale document heights.
  window.history.scrollRestoration = "manual";

  function apiFetch(descriptor) {
    var epoch = ctx.sessionEpoch;
    return current.request(fetch, descriptor).catch(function (error) {
      if (error.status === 401) {
        if (epoch === ctx.sessionEpoch) { showLoggedOut(); }
        throw new Error("unauthorized");
      }
      throw error;
    });
  }
  function checkHostingMode() {
    var chip = $("path-mode-warning");
    // Hosting capabilities are public, site-wide state: a concurrent session
    // check/login/logout must not discard the warning response.
    var generation = ++capabilityGeneration;
    return current.request(fetch, current.capabilities()).then(function (result) {
      if (generation !== capabilityGeneration) { return; }
      if (!Number.isInteger(result.max_list_limit) || result.max_list_limit < 1 ||
          !Array.isArray(result.search_modes) || typeof result.metadata_only_search !== "boolean") { throw new Error("bad-response"); }
      capabilities = result; capabilitiesError = false;
      chip.hidden = result.content_mode !== "path";
      chip.dataset.hosting = "path";
      setText("path-mode-label", "Path-mode hosting");
      chip.title = "Low-security path hosting: artifacts share the dashboard/API origin and can exercise your browser session permissions. Trusted content only.";
      updateDraft();
      if (ctx.authenticated && isList(readRoute().view)) { handleRoute(true); }
    }).catch(function () {
      if (generation !== capabilityGeneration) { return; }
      capabilities = null; capabilitiesError = true;
      chip.hidden = false;
      chip.dataset.hosting = "unknown";
      setText("path-mode-label", "Isolation unknown");
      chip.title = "Content-origin isolation could not be determined. Verify hosting configuration before opening untrusted content.";
      updateDraft();
      if (ctx.authenticated && isList(readRoute().view)) { handleRoute(true); }
    });
  }
  // The retrieval modes this server offers (none until its capabilities are known).
  function offeredModes() {
    return capabilities !== null && capabilities.metadata_only_search ? capabilities.search_modes : [];
  }
  // {mode, reason} of a retrieval query (current.retrievalRequest); mode null when it is refused.
  function retrievalRequest(value) { return current.retrievalRequest(value, offeredModes()); }

  // ── Connection indicator ───────────────────────────────────────────────
  // The shared .conn pill with Chronicle's and Haystack's labels where the meaning is the same. There is no Stale or
  // Reconnecting state: nothing is held open between requests and a single answer restores the connection.
  var CONNECTION_VIEWS = {
    connecting: { label: "Connecting…", name: "Connecting", status: "status status-warn",
      sentence: "Waiting for the first answer from the server. Nothing is confirmed yet." },
    live: { label: "Live", name: "Live", status: "status status-ok",
      sentence: "The server answered the latest request. This dashboard does not receive pushed changes: lists update when you search or press Refresh." },
    offline: { label: "Offline", name: "Offline", status: "status status-danger",
      sentence: "The server did not answer the latest request, so what is shown may be out of date. Nothing you saved is affected; actions work again once the server answers." }
  };
  var CONNECTION_ANNOUNCEMENTS = { offline: "Connection lost. The dashboard cannot reach the server.", live: "Connection restored." };
  var clockFormat = new Intl.DateTimeFormat(undefined, { hour: "2-digit", minute: "2-digit", second: "2-digit", hourCycle: "h23" });
  var shownPhase = "connecting";
  var connectionDetails = overlays.popover($("connection-button"), $("connection-details"), function () { renderConnectionDetails(connection.snapshot()); });
  function clockText(time, empty) { return time === null ? empty : clockFormat.format(new Date(time)); }
  function renderConnectionDetails(snapshot) {
    var view = CONNECTION_VIEWS[snapshot.phase];
    $("connection-chip").className = view.status;
    setText("connection-chip", view.label);
    setText("connection-sentence", view.sentence);
    var rows = [];
    if (snapshot.phase === "offline") { rows.push(["Last failure", snapshot.lastFailure.reason + " · " + clockText(snapshot.lastFailure.at, "")]); }
    rows.push(["Last answer", clockText(snapshot.lastAnswerAt, "None yet")],
      ["Next check", clockText(snapshot.nextCheckAt, "Paused while this tab is hidden")],
      ["Pending", snapshot.pending + (snapshot.pending === 1 ? " request" : " requests")]);
    var cells = [];
    rows.forEach(function (row) { cells.push(element("dt", row[0], null), element("dd", row[1], null)); });
    $("connection-figures").replaceChildren.apply($("connection-figures"), cells);
  }
  function renderConnection(snapshot) {
    if (snapshot.phase !== shownPhase) {
      var view = CONNECTION_VIEWS[snapshot.phase];
      $("connection-button").dataset.state = snapshot.phase;
      $("connection-button").setAttribute("aria-label", "Connection: " + view.name);
      setText("connection-text", view.label);
      // The first answer of a page load is not news; losing the server and getting it back is.
      if (snapshot.phase === "offline" || shownPhase === "offline") { setText("connection-announcement", CONNECTION_ANNOUNCEMENTS[snapshot.phase]); }
      shownPhase = snapshot.phase;
    }
    if (connectionDetails.isOpen()) { renderConnectionDetails(snapshot); }
  }
  connection.subscribe(renderConnection);
  $("connection-check").addEventListener("click", connection.checkNow);

  // ── Routes ─────────────────────────────────────────────────────────────
  // #/artifacts?query=… (catalogue) · #/search?query=… (the same as cards) · #/artifact/<id>?query=… · #/upload · #/cli
  // (common.js); #account… belongs to account.js, #models… to models.js on a server that has the Models view.
  function readRoute() {
    var address = workspaceAddress(window.location.hash, modelsView);
    var params = address.params;
    var parts = [];
    params.forEach(function (value,key) {
      if (["mode","access","state","expired","kind","owner","sort","direction","tag","hostname","project","q"].includes(key)) {
        parts.push((key === "q" ? "text" : key) + ":" + JSON.stringify(value));
      }
    });
    var expression = [params.get("query"),parts.join(" ")].filter(function (value) { return value; }).join(" ");
    try {
      if (params.getAll("query").length > 1) { throw new current.ExpressionError("Duplicate query URL parameter.",0,expression.length); }
      return { view: address.view, id: address.id, state: appliedState(address.view, parseExpression(expression), expression), error: null, expression: expression };
    }
    catch (error) { return { view: address.view, id: address.id, state: parseExpression(""), error: error, expression: expression }; }
  }
  function isList(name) { return Object.hasOwn(LISTS, name); }
  // In the Search view nothing applied means nothing requested. An expression that is not blank but compiles to the
  // defaults (sort:created_at, expired:false) asks for the whole catalogue and must stay distinct from the empty one:
  // there it is held, and so written to the field and the address, with its mode explicit (mode:catalogue).
  function appliedState(presentation, value, expression) {
    return presentation === "search" && expression.trim() !== "" && JSON.stringify(value) === EMPTY_KEY ? Object.assign({}, value, { modeExplicit: true }) : value;
  }
  // The list view an artifact page was opened from is recorded with its history entry, for that artifact
  // (openArtifact): Back, Forward and a reload keep it. An artifact address opened afresh has none, and neither has an
  // entry whose state was recorded for another artifact: such a page belongs to the catalogue.
  function artifactOrigin(id) {
    var entry = window.history.state;
    return entry !== null && typeof entry === "object" && entry.artifact === id && isList(entry.origin) ? entry.origin : "catalogue";
  }
  // The list view a route belongs to: its own for a list view, its origin for an artifact page, none (null) otherwise.
  function listOf(route) { return isList(route.view) ? route.view : route.id !== null ? artifactOrigin(route.id) : null; }
  // An answer is accepted when the workspace's route at that moment is the route it was asked for (`asked`: a test of
  // a route as readRoute gives it). While the address is one of the workspace, the address is that route: it changes
  // before its hashchange is handled, and until then no generation tells that the route was left. Under an account
  // page the workspace keeps its route (handleRoute): an answer of the current generation was asked for it.
  function routeIs(asked) { return foreignRoute() || asked(readRoute()); }
  // Whether the address is another module's, an account page's or the Models view's: the workspace keeps its route under it.
  function foreignRoute() { return window.location.hash.startsWith(ACCOUNT_PREFIX) || modelsFragment(window.location.hash, modelsView); }
  // What loaded rows, a submission and a remembered list belong to: a presentation and an applied expression.
  function listKey(presentation, value) { return presentation + " " + JSON.stringify(value); }
  function appliedKey() { return listKey(listView, state); }
  // The Search view with nothing applied: it requests nothing.
  function idle() { return listView === "search" && JSON.stringify(state) === EMPTY_KEY; }
  // The address of an artifact page, or (null) of the list view that holds the applied expression.
  function routeHash(id) {
    return routeAddress(id ? "#/artifact/" + id : LIST_ROUTES[listView], serializeExpression(state));
  }
  function showView(name) {
    view = name;
    $("main").dataset.currentView = name;
    Object.keys(VIEWS).forEach(function (key) { $(VIEWS[key]).hidden = VIEWS[key] !== VIEWS[name]; });
    if (isList(name)) {
      $("dashboard-section").dataset.view = name;
      $("dashboard-section").setAttribute("aria-label", LISTS[name].label);
    }
    markNav(navName(name));
  }
  // An artifact page belongs to the list view it was opened from (artifactOrigin).
  function navName(name) { return name === "detail" ? LISTS[listView].nav : isList(name) ? LISTS[name].nav : name; }
  function plainClick(event) { return event.button === 0 && !event.ctrlKey && !event.metaKey && !event.shiftKey && !event.altKey; }
  function markNav(current) {
    document.querySelectorAll("[data-nav]").forEach(function (link) {
      if (link.dataset.nav === current) { link.setAttribute("aria-current", "page"); }
      else { link.removeAttribute("aria-current"); }
    });
    // The strip follows the current entry, not the address: a marking that keeps the entry (an expression applied, an
    // artifact opened from its list) leaves the strip where the reader scrolled it.
    if (current !== markedNav) { markedNav = current; showCurrentNav(); }
  }
  // The navigation is a strip that scrolls sideways where it does not fit (components.css): scrolls the strip, and only the
  // strip, as far as it takes for its current entry to stand inside the part that shows (scrollIntoView scrolls the
  // document as well, wherever the reader can scroll it sideways).
  function showCurrentNav() {
    var strip = $("main-nav"), entry = strip.querySelector('[aria-current="page"]');
    if (entry === null) { return; }
    var shownFrom = strip.getBoundingClientRect().left + strip.clientLeft, box = entry.getBoundingClientRect();
    // How far the entry starts before the shown part (negative) and ends beyond it (positive), in the whole pixels of a scroll offset.
    var before = Math.floor(box.left - shownFrom), beyond = Math.ceil(box.right - shownFrom - strip.clientWidth);
    // An entry wider than the strip shows its start.
    strip.scrollLeft += Math.min(before, Math.max(beyond, 0));
  }
  // The same when the strip's own box changes: a window that becomes narrow (a phone turned) makes it scroll without any marking.
  new ResizeObserver(showCurrentNav).observe($("main-nav"));
  // Each navigation entry (and the brand, for the catalogue) returns to the expression last applied in its own view, not
  // to an empty one; the presentation switch leads to the other view with the applied expression.
  function updateListLinks() {
    listAddresses[listView] = routeHash(null);
    Object.keys(LISTS).forEach(function (name) {
      document.querySelectorAll('[data-nav="' + LISTS[name].nav + '"]' + (name === "catalogue" ? ", .brand" : "")).forEach(function (link) {
        link.setAttribute("href", listAddresses[name]);
      });
      var link = $(LISTS[name].link);
      link.setAttribute("href", routeAddress(LIST_ROUTES[name], serializeExpression(state)));
      if (name === listView) { link.setAttribute("aria-current", "true"); } else { link.removeAttribute("aria-current"); }
    });
  }
  // An artifact page names the list view it returns to.
  function markOrigin() {
    setText("detail-back-label", LISTS[listView].label);
    $("detail-back-button").setAttribute("aria-label", LISTS[listView].back);
    setText("detail-missing-back-label", LISTS[listView].back);
  }
  function backToList() {
    if (detailFromList) { window.history.back(); return; }
    invalidateNavigation(); window.location.hash = routeHash(null);
  }

  // ── Query bar ──────────────────────────────────────────────────────────
  function draftState() { return parseExpression($("filter-text").value); }
  function draftDiffers() {
    try { return JSON.stringify(draftState()) !== JSON.stringify(state); } catch (_error) { return true; }
  }
  function updateDraft() {
    var draft = null, diagnostic = null;
    try { draft = draftState(); } catch (error) { diagnostic = error; }
    var differs = draft === null || JSON.stringify(draft) !== JSON.stringify(state);
    // Only an explicit mode is refused; search text without mode: falls back to lexical, visibly, when it runs.
    var unavailable = draft !== null && draft.mode !== "catalogue" && draft.modeExplicit && retrievalRequest(draft).mode === null;
    var invalid = diagnostic !== null || unavailable;
    $("query-diagnostic").hidden = !invalid;
    $("query-diagnostic").textContent = diagnostic !== null ? diagnostic.message : unavailable ? "Retrieval mode " + draft.mode + " unavailable; no fallback will be sent." : "";
    $("filter-text").setAttribute("aria-invalid", String(invalid));
    $("list-form").dataset.invalid = String(invalid);
    $("refresh-button").disabled = readRoute().error !== null || idle();
    $("clear-search-button").hidden = $("filter-text").value.length === 0;
    $("clear-search-button").disabled = composing;
    $("draft-status").hidden = !differs;
    $("search-shortcut").hidden = differs;
    setText("draft-status-text", differs ? "Draft changed — press Enter to apply" : "Draft matches applied query");
    $("draft-status").title = differs ? "Applied: " + (serializeExpression(state) || "all unexpired artifacts · created_at descending") + ". Sorting and shortcuts wait until the draft is applied or cleared." : "";
    document.querySelectorAll("[data-sort]").forEach(function (button) {
      button.disabled = state.mode !== "catalogue" || differs;
      button.title = state.mode !== "catalogue" ? "Retrieval results are ordered by relevance" : differs ? "Apply or clear the changed draft before sorting" : "Sort applied query";
    });
    document.querySelectorAll("[data-visibility-preset], [data-toggle-preset]").forEach(function (button) {
      button.disabled = differs || button.dataset.togglePreset !== undefined && state.mode !== "catalogue";
    });
    // The cards say this above themselves (renderSummary).
    $("sort-summary").hidden = state.mode === "catalogue" || listView === "search";
    setText("sort-summary", state.mode === "catalogue" ? sortedBy() : retrievalSummary());
  }
  function sortedBy() { return "Sorted by " + SORT_NAMES[state.sort] + (state.direction === "asc" ? " ↑" : " ↓"); }
  // The list asks for pages of PAGE_LIMIT. Ranked cards ask for the most the server gives: a ranked answer has no further page.
  function pageLimit() {
    return listView === "search" && state.mode !== "catalogue" ? capabilities.max_list_limit : Math.min(PAGE_LIMIT, capabilities.max_list_limit);
  }
  function retrievalSummary() {
    if (searchPage === null) { return "Relevance order · not sortable"; }
    var scope = searchPage.count_scope === "exactmatches" ? searchPage.total + " exact matches" :
      searchPage.total + " candidate-window artifacts (ranked candidate window " + searchPage.ranking_limit + "; not a corpus-wide total)";
    return "Relevance order · " + scope + " · one page, up to " + pageLimit() + " hits";
  }
  function updateControls() {
    $("filter-text").value = serializeExpression(state);
    if (typeof queryEditor !== "undefined") { queryEditor.close(); }
    document.querySelectorAll("[data-sort]").forEach(function (button) {
      var selected = button.dataset.sort === state.sort && state.mode === "catalogue";
      // Only the sorted column carries aria-sort (the shared header style draws its arrow).
      if (selected) { button.closest("th").setAttribute("aria-sort", state.direction === "asc" ? "ascending" : "descending"); }
      else { button.closest("th").removeAttribute("aria-sort"); }
    });
    document.querySelectorAll("[data-visibility-preset]").forEach(function (button) {
      button.setAttribute("aria-pressed", String(button.dataset.visibilityPreset === (state.visibility || "")));
    });
    document.querySelector('[data-toggle-preset="uploading"]').setAttribute("aria-pressed", String(state.mode === "catalogue" && state.itemState === "uploading"));
    document.querySelector('[data-toggle-preset="expired"]').setAttribute("aria-pressed", String(state.mode === "catalogue" && state.includeExpired));
    $("catalogue-table").dataset.mode = state.mode;
    updateListLinks();
    updateDraft();
  }

  // ── Navigation and list state ──────────────────────────────────────────
  // Fences every pending list read; an abandoned first page leaves no loaded chain behind.
  function invalidateNavigation() {
    listGeneration++; pendingPage = null; queuedRead = null;
    if (pendingReset) { loadedKey = ""; pendingReset = false; }
    if (observer !== null) { observer.disconnect(); }
    detail.invalidate();
  }
  // Applies an expression in a list view (`target`: the one shown, or the other one for the presentation switch);
  // `submitted`: a retrieval runs without waiting for Search.
  function navigateList(target, next, submitted) {
    // The state the route will hold: a defaulted mode that the changed fields no longer select is written explicitly.
    next = parseExpression(serializeExpression(next));
    var hash = routeAddress(LIST_ROUTES[target], serializeExpression(next));
    if (listKey(target, next) !== appliedKey()) { rememberList(null); }
    invalidateNavigation();
    loadedKey = "";
    listView = target;
    submittedKey = submitted ? listKey(target, next) : null;
    state = next;
    // The rendered rows belong to the previous query until the route is handled.
    $("catalogue-table").setAttribute("aria-busy", "true"); $("result-cards").setAttribute("aria-busy", "true");
    if (next.mode === "catalogue" && !idle()) { setCounter("Loading artifacts…"); }
    updateControls();
    if (window.location.hash === hash) { handleRoute(); }
    else { window.location.hash = hash; }
  }
  // Applies a shortcut to the applied query at once (catalogue reads; retrieval waits for Search).
  function applyShortcut(change) {
    if (composing || draftDiffers()) { return; }
    var next = Object.assign({}, state, change);
    try { serializeExpression(next); }
    catch (error) {
      if (!(error instanceof current.ExpressionError)) { throw error; }
      notice("danger", error.message + " Query and results unchanged.", false); return;
    }
    navigateList(listView, next, next.mode === "catalogue");
  }
  // Leaving the catalogue keeps its rows; only pending reads are fenced. A cancelled first page reloads on return.
  function leaveCatalogue() {
    if (view === listView) { listPlace = { key: loadedKey, y: window.scrollY, focus: listPlace !== null && listPlace.pendingFocus ? listPlace.pendingFocus : null }; }
    listGeneration++; pendingPage = null; queuedRead = null;
    if (observer !== null) { observer.disconnect(); }
    if (pendingReset) { loadedKey = ""; pendingReset = false; }
    if (state.mode !== "catalogue" && searchPage === null) { submittedKey = null; }
  }
  function suspendForDetail() { leaveCatalogue(); }
  // Keeps the applied query's loaded rows, scroll position, focused row and unsent draft (spec §5 rule 2).
  function rememberList(draft) {
    var key = appliedKey();
    if (loadedKey !== key || pendingReset || listError || state.mode !== "catalogue" && searchPage === null) { return; }
    var active = document.activeElement;
    var place = view === listView ? { y: window.scrollY, focus: active !== null && listHolder().contains(active) && active.dataset.artifactId ? active.dataset.artifactId : null }
      : listPlace !== null && listPlace.key === key ? listPlace : { y: 0, focus: null };
    listCache.delete(key);
    listCache.set(key, { summaries: summaries, nextCursor: nextCursor, searchPage: searchPage, y: place.y, focus: place.focus, draft: draft });
    while (listCache.size > LIST_CACHE_ENTRIES) { listCache.delete(listCache.keys().next().value); }
  }
  // History navigation back to a remembered query shows its rows again; retrieval is never replayed.
  function restoreList(key) {
    var entry = listCache.get(key);
    if (entry === undefined) { return null; }
    listCache.delete(key);
    summaries = entry.summaries; nextCursor = entry.nextCursor; searchPage = entry.searchPage;
    loadedKey = key; listError = false; pendingReset = false;
    if (entry.searchPage !== null) { submittedKey = key; }
    listPlace = { key: key, y: entry.y, focus: entry.focus };
    return entry;
  }
  function handleRoute(keepDraft) {
    if (!ctx.authenticated) { return; }
    if (foreignRoute()) { markNav(null); return; }
    var route = readRoute();
    if (route.view === "upload" || route.view === "cli") {
      if (view !== route.view) {
        leaveCatalogue(); detail.leave(); detailFromList = false;
        showView(route.view); window.scrollTo(0, 0);
      }
      return;
    }
    // An artifact page's expression belongs to the list view of its origin, never to the other one.
    var routeList = listOf(route);
    var changed = routeList !== listView || JSON.stringify(route.state) !== JSON.stringify(state);
    var currentDraft = keepDraft === true || !changed ? $("filter-text").value : null;
    var restored = null;
    if (changed) {
      // Direct hash/history navigation bypasses navigateList. Fence both a held
      // result and any queued unsent intent before changing the owner of rows.
      rememberList($("filter-text").value === serializeExpression(state) ? null : $("filter-text").value);
      invalidateNavigation(); loadedKey = ""; submittedKey = null; listPlace = null;
      listView = routeList;
      restored = route.error === null ? restoreList(listKey(routeList, route.state)) : null;
    }
    state = route.state;
    updateControls();
    if (!changed && currentDraft !== null) { $("filter-text").value = currentDraft; updateDraft(); }
    if (restored !== null && restored.draft !== null) { $("filter-text").value = restored.draft; updateDraft(); }
    if (route.error !== null) {
      invalidateNavigation(); loadedKey = ""; summaries = []; searchPage = null; nextCursor = null;
      $("filter-text").value = route.expression; updateDraft(); renderList();
      detail.leave(); showView(listView);
      notice("warn", "Invalid URL query. Edit the visible expression and press Search; no request was sent.", false);
      setCounter("Not loaded");
      return;
    }
    if (route.id !== null) {
      if (view === listView && restored === null) { leaveCatalogue(); } else { detailFromList = false; }
      // detail.js replaces the list with the artifact page (its loading state first); other views close now.
      view = "detail"; $("main").dataset.currentView = "detail"; markNav(navName("detail")); markOrigin();
      $("upload-section").hidden = true; $("cli-section").hidden = true;
      window.scrollTo(0, 0);
      detail.showDetail(route.id); return;
    }
    detail.leave(); detailFromList = false;
    var returning = view !== listView;
    showView(listView);
    if (loadedKey !== appliedKey()) {
      listPlace = null;
      summaries = []; searchPage = null; nextCursor = null; renderList();
      if (idle()) { setCounter(""); clearNotice(); }
      else if (capabilities === null) {
        setCounter(capabilitiesError ? "Not loaded" : "Loading artifacts…");
        if (capabilitiesError) { notice("danger", "Capabilities unavailable. Retry connection; no search was sent.", true); }
        else { notice("info", "Checking search capabilities…", false); }
      } else if (state.mode !== "catalogue" && retrievalRequest(state).mode === null) {
        setCounter("Not loaded");
        notice("warn", state.modeExplicit ? "Retrieval mode " + state.mode + " unavailable on this server. No fallback was sent." :
          "Retrieval is unavailable on this server. No search was sent.", true);
      } else if (state.mode !== "catalogue" && submittedKey !== appliedKey()) {
        setCounter("Not searched");
        notice("info", "Press Search to run retrieval. No model query has been sent.", false);
      } else { loadPage(true); }
    }
    else {
      renderList();
      if (returning || restored !== null) { restorePlace(); }
      watchList();
    }
  }
  // Back from a detail (or another view): same rows, same scroll position, focus on the originating row.
  function restorePlace() {
    var place = listPlace;
    listPlace = null;
    if (place === null || place.key !== loadedKey) { return; }
    window.scrollTo(0, place.y);
    if (place.focus !== null) {
      var target = listHolder().querySelector('[data-action="details"][data-artifact-id="' + place.focus + '"]');
      if (target !== null) { target.focus({ preventScroll: true }); }
    }
  }
  // Opens an artifact's page from the list view shown and records that view as the origin of the new history entry.
  function openArtifact(id) {
    listPlace = { pendingFocus: id };
    detailFromList = true;
    window.location.hash = routeHash(id);
    window.history.replaceState({ origin: listView, artifact: id }, "", window.location.href);
  }
  function openFromList(event, id) {
    if (!plainClick(event)) { return; }
    event.preventDefault();
    openArtifact(id);
  }

  // ── Session ────────────────────────────────────────────────────────────
  // The signed-out view: account.js renders the login card into main[data-account-auth].
  function removeAuthMount() {
    $("login-section").hidden = true;
    $("login-section").replaceChildren();
  }
  function removeOutlet() {
    document.querySelectorAll("[data-account-outlet], [data-models-outlet]").forEach(function (outlet) { outlet.remove(); });
  }
  function clearAccount() {
    // Removing the outlets tears the account area and the Models view down (account.js and models.js observe them).
    removeOutlet();
    modelsView = null; accountOpen = false; modelsOpen = false;
    upload.clearUploads();
    var hadAccount = ctx.authenticated;
    ctx.sessionEpoch++; invalidateNavigation(); ctx.authenticated = false;
    // A URL fragment is visible to the next identity in this tab. On the
    // session boundary remove applied queries, owner filters and unsent input.
    if (hadAccount) { window.history.replaceState(null, "", "#/artifacts"); }
    state = readRoute().state;
    listView = listOf(readRoute()) === null ? "catalogue" : listOf(readRoute());
    listAddresses = Object.assign({}, LIST_ROUTES);
    updateControls();
    summaries = []; searchPage = null; submittedKey = null; queuedRead = null; loadedKey = ""; nextCursor = null; listError = false;
    listPlace = null; detailFromList = false; view = null; listCache.clear();
    if (observer !== null) { observer.disconnect(); }
    $("artifact-list").textContent = ""; $("retrieval-results").textContent = ""; $("result-cards").textContent = ""; $("result-summary").textContent = "";
    detail.clear();
    setText("whoami-text", ""); setText("whoami-label", ""); setText("whoami-avatar", "");
    setCounter(""); clearNotice();
    $("users-menu-item").hidden = true;
    $("models-menu-sep").hidden = true; $("models-menu-item").hidden = true;
    Object.keys(VIEWS).forEach(function (key) { $(VIEWS[key]).hidden = true; });
    $("main-nav").hidden = true;
    $("user-menu-anchor").hidden = true;
    $("main").hidden = true;
  }
  function showLoggedOut() {
    clearAccount();
    $("session-section").hidden = true;
    if ($("login-section").children.length === 0) {
      var mount = element("main", null, null);
      mount.setAttribute("data-account-auth", "");
      $("login-section").appendChild(mount);
    }
    $("login-section").hidden = false;
  }
  // An open address (common.js) is acted on once a session exists and leaves the address at once. Until then the
  // address keeps it: it is also the return path of a provider sign-in.
  function takeOpenRequest() {
    var request = openRequest(window.location.search);
    if (request === null) { return; }
    if (request.invalid) {
      window.history.replaceState(null, "", window.location.pathname);
      overlays.inform("Not an artifact's address", ["The link that led here names no artifact to open. Nothing was opened."], false);
    } else { detail.openAt(request.id, request.next); }
  }
  function checkSession() {
    var epoch = ctx.sessionEpoch;
    $("session-section").hidden = false;
    $("session-retry-button").disabled = true;
    $("session-retry-button").hidden = true;
    setText("session-status", "Checking dashboard session…");
    return apiFetch(current.whoami()).then(function (body) {
      if (epoch !== ctx.sessionEpoch) { return false; }
      if (typeof body.user_id !== "string" || !body.user_id) { throw new Error("bad-response"); }
      ctx.authenticated = true;
      removeAuthMount();
      $("session-section").hidden = true;
      $("main").hidden = false;
      $("main-nav").hidden = false;
      $("user-menu-anchor").hidden = false;
      setText("whoami-text", body.user_id);
      setText("whoami-label", body.user_id);
      setText("whoami-avatar", Array.from(body.user_id)[0].toUpperCase());
      var outlet = element("div", null, null);
      outlet.setAttribute("data-account-outlet", "");
      outlet.dataset.accountUserId = body.user_id;
      outlet.hidden = true;
      $("main").after(outlet);
      showUsersEntry(epoch, body.user_id);
      showModelsEntry(epoch);
      updateControls(); takeOpenRequest(); handleRoute();
      if (capabilities === null) { checkHostingMode(); }
      return true;
    }).catch(function (error) {
      if (epoch !== ctx.sessionEpoch || error.message === "unauthorized") { return false; }
      removeAuthMount();
      $("session-section").hidden = false;
      setText("session-status", "The service is unavailable (" + errorLabel(error) + "). This does not mean your session expired.");
      $("session-retry-button").hidden = false;
      return false;
    }).finally(function () { $("session-retry-button").disabled = false; });
  }
  // The Users entry is for administrators only; servers without the account profile endpoint have none.
  function showUsersEntry(epoch, userId) {
    accountClient.profile().then(function (profile) {
      if (epoch === ctx.sessionEpoch) { $("users-menu-item").hidden = !(profile.user.id === userId && profile.manage.users); }
    }, function () {
      if (epoch === ctx.sessionEpoch) { $("users-menu-item").hidden = true; }
    });
  }
  // Whether the server has a Models view is asked once for a signed-in identity of the page, of the view's own resource,
  // and never on a timer: only "no such operation" means that it has none. Any other outcome, a refusal, a request
  // that failed and one that was not answered in time among them, offers the entry and the outlet, and the view then
  // shows its own state. The question waits as long as a read of the view does (MODELS_REQUEST_TIMEOUT_MS, the view
  // module's own deadline of a request) and is then given up: a page that stands on a models fragment is without
  // content until the question is settled, so for that long at the most. The outlet follows the account's, a sibling
  // of main under one parent for as long as the identity is signed in: models.js marks that parent while the view is
  // open.
  function showModelsEntry(epoch) {
    var question = new window.AbortController();
    var limit = window.setTimeout(function () {
      question.abort(new window.DOMException("No answer within " + MODELS_REQUEST_TIMEOUT_MS + " ms", "TimeoutError"));
    }, MODELS_REQUEST_TIMEOUT_MS);
    fetch(MODELS_PATH, { headers: { Accept: "application/json" }, signal: question.signal }).then(function (response) { return response.status !== NO_SUCH_OPERATION; }, function () { return true; }).then(function (offered) {
      window.clearTimeout(limit);
      if (epoch !== ctx.sessionEpoch) { return; }
      modelsView = offered;
      if (offered) {
        var outlet = element("div", null, null);
        outlet.setAttribute("data-models-outlet", "routed");
        outlet.hidden = true;
        document.querySelector("[data-account-outlet]").after(outlet);
        $("models-menu-sep").hidden = false; $("models-menu-item").hidden = false;
      }
      // A models fragment the page stands on was left alone until now: without the view it is read as every other.
      else if (window.location.hash.startsWith(MODELS_PREFIX)) { handleRoute(); }
    });
  }

  // ── Catalogue rendering ────────────────────────────────────────────────
  function setCounter(text) { setText("list-status", text); }
  // One persistent inline notice for the list (spec §1.8); kind: info | warn | danger; title may be null.
  function notice(kind, text, retry, title) {
    var box = $("list-notice");
    box.className = "notice list-notice" + (kind === "info" ? "" : " notice-" + kind);
    box.setAttribute("role", kind === "danger" ? "alert" : "status");
    box.firstElementChild.replaceWith(overlays.iconNode(kind === "info" ? "info" : "alert", ""));
    $("list-notice-title").hidden = title === undefined || title === null;
    setText("list-notice-title", title === undefined || title === null ? "" : title);
    setText("list-notice-text", text);
    $("retry-list-button").hidden = !retry;
    box.hidden = false;
  }
  function clearNotice() { $("list-notice").hidden = true; $("retry-list-button").hidden = true; }
  // A failure that has no page of its own to show on: it is the list's notice.
  function failVisible(message) {
    notice("danger", message, $("retry-list-button").hidden === false || listError);
  }
  function relative(time) {
    var delta = time - Date.now(), span = Math.abs(delta);
    var text = span < HOUR_MS ? Math.max(1, Math.round(span / MINUTE_MS)) + " min" : span < DAY_MS ? Math.round(span / HOUR_MS) + " h" : Math.round(span / DAY_MS) + " d";
    return delta < 0 ? text + " ago" : "in " + text;
  }
  function timeCell(value, className) {
    var cell = element("td", null, className);
    var date = new Date(value);
    if (!Number.isFinite(date.getTime())) { cell.textContent = "Unknown"; return cell; }
    cell.title = date.toISOString();
    cell.append(dateFormat.format(date), element("span", relative(date.getTime()), "sub"));
    return cell;
  }
  function expiryCell(item) {
    var cell = element("td", null, "hide-md");
    if (item.expires_at === null || item.expires_at === undefined) { cell.appendChild(element("span", "Never", "faint")); return cell; }
    var date = new Date(item.expires_at);
    if (!Number.isFinite(date.getTime())) { cell.textContent = "Unknown"; return cell; }
    var delta = date.getTime() - Date.now();
    cell.title = date.toISOString();
    cell.append(delta > 0 && delta < SOON_MS ? element("span", relative(date.getTime()), "status status-warn") : relative(date.getTime()),
      element("span", dateFormat.format(date), "sub"));
    return cell;
  }
  // What a row and a card show alike: the kind tile, the access chip, the mark of an expired or unfinished artifact
  // (null: none), the link to the artifact page and the Open control.
  function kindTile(item) {
    var kind = element("span", null, item.kind === "dir" ? "kind kind-dir" : "kind");
    kind.title = item.kind === "dir" ? "Directory" : "File";
    kind.append(overlays.iconNode(item.kind === "dir" ? "folder" : "file", ""), element("span", kind.title, "sr-only"));
    return kind;
  }
  function accessChip(item) {
    var access = ACCESS_CHIPS[item.visibility];
    var chip = element("span", null, access[0]); chip.append(overlays.iconNode(access[1], "icon-sm"), access[2]);
    return chip;
  }
  function stateMark(item) {
    return expired(item) ? element("span", "Expired", "status status-danger") : STATES[item.state] ? element("span", STATES[item.state][1], STATES[item.state][0]) : null;
  }
  function detailsLink(item, label, className) {
    var id = item.artifact_id;
    var link = element("a", label, className);
    link.href = routeHash(id); link.title = label;
    link.dataset.action = "details"; link.dataset.artifactId = id;
    link.addEventListener("click", function (event) { openFromList(event, id); });
    return link;
  }
  function openControl(item) {
    var id = item.artifact_id;
    var open = element("a", "Open", "btn btn-sm btn-ghost");
    open.setAttribute("role", "link"); open.dataset.action = "open"; open.dataset.artifactId = id; open.dataset.visibility = item.visibility;
    open.setAttribute("aria-label", "Open" + NEW_TAB_NOTE);
    detail.setOpenLink(open, item, item.state === "ready" && !expired(item) && !ctx.accessMutations.has(id));
    open.title = contentUrl(item, window.location.origin) === null ? "Content hosting is not configured" : item.state !== "ready" ? "Upload is not ready" : expired(item) ? "Artifact expired" : "Open the content in a new tab";
    return open;
  }
  function artifactRow(item, evidence) {
    var id = item.artifact_id, label = item.name || id, isExpired = expired(item);
    var row = element("tr", null, isExpired ? "is-expired" : null);
    row.dataset.artifactId = id;
    row.dataset.visibility = item.visibility;
    var kind = kindTile(item);
    var link = detailsLink(item, label, "cell-title");
    var sub = element("div", null, "cell-sub");
    var mark = stateMark(item);
    if (mark !== null) { sub.appendChild(mark); }
    if (evidence === null) { sub.appendChild(element("span", id, "hex")); }
    else {
      var matched = element("span", "Matched · " + evidence.text, "evidence");
      matched.title = evidence.source;
      sub.appendChild(matched);
    }
    var grow = element("div", null, "grow"); grow.append(link, sub);
    var nameCell = element("td", null, null);
    var nameBox = element("div", null, "name-cell"); nameBox.append(kind, grow); nameCell.appendChild(nameBox);
    var accessCell = element("td", null, null); accessCell.appendChild(accessChip(item));
    row.append(nameCell, accessCell, element("td", bytes(item.total_bytes), "col-num hide-sm"), element("td", String(item.file_count), "col-num hide-md"),
      timeCell(item.created_at, "hide-sm"), expiryCell(item), element("td", item.created_by_user, "hide-md"), actionsCell(item, label));
    return row;
  }
  function linkUnavailable(item) {
    return contentUrl(item, window.location.origin) === null ? "Content link unavailable" : item.state !== "ready" ? "Upload is not ready" : expired(item) ? "Artifact expired" :
      ctx.accessMutations.has(item.artifact_id) || ctx.deleting.has(item.artifact_id) ? "Artifact update in progress" : null;
  }
  function copyLink(item, label) {
    var reason = linkUnavailable(item);
    if (reason !== null) { overlays.toast(reason + ". Content link unavailable."); return; }
    overlays.copyText("Content link · " + label, contentUrl(item, window.location.origin), "Content link copied");
  }
  function actionsCell(item, label) {
    var id = item.artifact_id;
    var cell = element("td", null, "col-actions");
    var end = element("span", null, "row-end");
    var open = openControl(item);
    var hover = element("span", null, "row-actions");
    var copy = element("button", null, "btn btn-sm btn-ghost btn-icon");
    copy.type = "button"; copy.dataset.action = "copy-link"; copy.dataset.artifactId = id;
    copy.setAttribute("aria-label", "Copy content link for " + label);
    copy.title = linkUnavailable(item) || "Copy content link (no password or access grant)";
    copy.disabled = linkUnavailable(item) !== null;
    copy.appendChild(overlays.iconNode("link", ""));
    copy.addEventListener("click", function () { copyLink(item, label); });
    var anchor = element("span", null, "anchor");
    var more = element("button", null, "btn btn-sm btn-ghost btn-icon");
    more.type = "button"; more.dataset.artifactId = id; more.dataset.action = "more";
    more.setAttribute("aria-label", "More actions for " + label);
    more.setAttribute("aria-haspopup", "menu"); more.setAttribute("aria-expanded", "false");
    more.setAttribute("aria-controls", "row-menu-" + id);
    more.appendChild(overlays.iconNode("more", ""));
    var menu = element("div", null, "menu"); menu.id = "row-menu-" + id; menu.setAttribute("role", "menu"); menu.hidden = true;
    menu.setAttribute("aria-label", "Actions for " + label);
    function item_(text, iconName, action, handler) {
      var entry = element("button", null, "menu-item" + (action === "delete" ? " is-danger" : ""));
      entry.type = "button"; entry.setAttribute("role", "menuitem"); entry.dataset.action = action; entry.dataset.artifactId = id;
      entry.append(overlays.iconNode(iconName, ""), text);
      entry.addEventListener("click", handler);
      return entry;
    }
    var remove = item_("Delete…", "trash", "delete", function () { detail.deleteArtifact(id, item); });
    remove.disabled = ctx.deleting.has(id) || ctx.accessMutations.has(id);
    menu.append(
      item_("Copy ID", "copy", "copy-id", function () { overlays.copyText("Artifact ID · " + label, id, "Artifact ID copied"); }),
      item_("Copy content link", "link", "copy-link-menu", function () { copyLink(item, label); }),
      item_("Details", "info", "details-menu", function () { openArtifact(id); }),
      element("div", null, "menu-sep"), remove);
    anchor.append(more, menu);
    hover.append(copy, anchor);
    end.append(open, hover);
    cell.appendChild(end);
    return cell;
  }
  function evidenceText(entry) { return EVIDENCE[entry.field] + ": " + (entry.field === "manifestpath" ? entry.path : entry.text); }
  function evidenceSource(hit) {
    return "Representative metadata/path evidence, not file bytes · pinned source " + hit.source_version + " · generation " + hit.generation_id + " · policy " + hit.policy_id;
  }
  function hitEvidence(hit) {
    return { text: hit.evidence.map(evidenceText).join(" · "), source: evidenceSource(hit) };
  }
  // A card says a span in words ("in 12 days") where a table cell abbreviates it (relative).
  function relativeWords(time) {
    var delta = time - Date.now(), span = Math.abs(delta);
    var unit = span < HOUR_MS ? [MINUTE_MS, " minute"] : span < DAY_MS ? [HOUR_MS, " hour"] : [DAY_MS, " day"];
    var amount = Math.max(1, Math.round(span / unit[0]));
    var text = amount + unit[1] + (amount === 1 ? "" : "s");
    return delta < 0 ? text + " ago" : "in " + text;
  }
  // A fact of a card about a moment: its words, with the exact time in the title as the table's cells have it.
  function timeFact(value, words, unknown) {
    var fact = element("span", null, "sep");
    var date = new Date(value);
    if (!Number.isFinite(date.getTime())) { fact.textContent = unknown; return fact; }
    fact.title = date.toISOString();
    fact.textContent = words(date);
    return fact;
  }
  // One result of the Search view; hit: the ranked hit the artifact came in (score, evidence), or null for a catalogue entry.
  function artifactCard(item, hit) {
    var id = item.artifact_id, label = item.name || id;
    var card = element("li", null, expired(item) ? "result-card is-expired" : "result-card");
    card.dataset.artifactId = id;
    card.dataset.visibility = item.visibility;
    var head = element("div", null, "result-card-head");
    head.append(kindTile(item), detailsLink(item, label, "result-card-title"), accessChip(item));
    var mark = stateMark(item);
    if (mark !== null) { head.appendChild(mark); }
    if (hit !== null) { head.appendChild(element("span", "score " + hit.score.toFixed(SCORE_DECIMALS), "result-card-score")); }
    var actions = element("span", null, "result-card-actions");
    var copy = element("button", null, "btn btn-sm btn-ghost");
    copy.type = "button"; copy.dataset.action = "copy-link"; copy.dataset.artifactId = id;
    copy.title = linkUnavailable(item) || "Copy content link (no password or access grant)";
    copy.disabled = linkUnavailable(item) !== null;
    copy.append(overlays.iconNode("link", "icon-sm"), "Copy link");
    copy.addEventListener("click", function () { copyLink(item, label); });
    var cardMoreAnchor = element("span", null, "anchor");
    var cardMore = element("button", null, "btn btn-sm btn-ghost btn-icon");
    cardMore.type = "button"; cardMore.dataset.artifactId = id; cardMore.dataset.action = "more";
    cardMore.setAttribute("aria-label", "More actions for " + label);
    cardMore.setAttribute("aria-haspopup", "menu"); cardMore.setAttribute("aria-expanded", "false");
    cardMore.setAttribute("aria-controls", "card-menu-" + id);
    cardMore.appendChild(overlays.iconNode("more", ""));
    var cardMenu = element("div", null, "menu"); cardMenu.id = "card-menu-" + id; cardMenu.setAttribute("role", "menu"); cardMenu.hidden = true;
    cardMenu.setAttribute("aria-label", "Actions for " + label);
    function cardItem(text, iconName, action, handler) {
      var entry = element("button", null, "menu-item" + (action === "delete" ? " is-danger" : ""));
      entry.type = "button"; entry.setAttribute("role", "menuitem"); entry.dataset.action = action; entry.dataset.artifactId = id;
      entry.append(overlays.iconNode(iconName, ""), text);
      entry.addEventListener("click", handler);
      return entry;
    }
    var cardRemove = cardItem("Delete…", "trash", "delete", function () { detail.deleteArtifact(id, item); });
    cardRemove.disabled = ctx.deleting.has(id) || ctx.accessMutations.has(id);
    cardMenu.append(
      cardItem("Copy ID", "copy", "copy-id", function () { overlays.copyText("Artifact ID · " + label, id, "Artifact ID copied"); }),
      cardItem("Details", "info", "details-menu", function () { openArtifact(id); }),
      element("div", null, "menu-sep"), cardRemove);
    cardMoreAnchor.append(cardMore, cardMenu);
    actions.append(openControl(item), copy, cardMoreAnchor);
    head.appendChild(actions);
    var facts = element("div", null, "result-card-facts");
    facts.append(element("span", id, "hex"),
      element("span", (item.file_count === 1 ? "1 file" : item.file_count + " files") + " · " + bytes(item.total_bytes), "sep"),
      timeFact(item.created_at, function (date) { return "created " + dayFormat.format(date) + " by " + item.created_by_user; }, "created at an unknown time by " + item.created_by_user),
      item.expires_at === null || item.expires_at === undefined ? element("span", "never expires", "sep") :
        timeFact(item.expires_at, function (date) { return (date.getTime() > Date.now() ? "expires " : "expired ") + relativeWords(date.getTime()); }, "expiry unknown"));
    card.append(head, facts);
    if (item.tags.length > 0) {
      var tags = element("div", null, "tag-list");
      item.tags.forEach(function (tag) { var chip = element("span", tag, "chip"); chip.title = tag; tags.appendChild(chip); });
      card.appendChild(tags);
    }
    var provenance = [item.hostname, item.project_path].filter(function (value) { return value !== null && value !== undefined; });
    if (provenance.length > 0) { card.appendChild(element("div", provenance.join(" · "), "result-card-provenance")); }
    if (hit !== null) {
      hit.evidence.forEach(function (entry) {
        var line = element("div", null, "result-card-evidence");
        line.title = evidenceSource(hit);
        // The card's title is the name of the pinned snapshot: a name match does not repeat it.
        line.append(element("span", "Matched", "chip"), element("span", entry.field === "name" ? EVIDENCE.name : evidenceText(entry), null));
        card.appendChild(line);
      });
    }
    return card;
  }
  // Where the applied expression's results are rendered: the table of the list, the cards of the Search view.
  function listHolder() { return listView === "search" ? $("result-cards") : $("catalogue-table"); }
  function renderList() {
    var retrieval = state.mode !== "catalogue";
    var cards = listView === "search";
    var list = cards ? $("result-cards") : retrieval ? $("retrieval-results") : $("artifact-list");
    var active = document.activeElement;
    var focused = active !== null && listHolder().contains(active) && active.dataset.artifactId ? { id: active.dataset.artifactId, action: active.dataset.action } : null;
    var fragment = document.createDocumentFragment();
    if (retrieval) { if (searchPage !== null) { searchPage.hits.forEach(function (hit) { fragment.appendChild(cards ? artifactCard(hit.artifact, hit) : artifactRow(hit.artifact, hitEvidence(hit))); }); } }
    else { summaries.forEach(function (item) { fragment.appendChild(cards ? artifactCard(item, null) : artifactRow(item, null)); }); }
    list.replaceChildren(fragment);
    [$("artifact-list"), $("retrieval-results"), $("result-cards")].forEach(function (other) { if (other !== list) { other.replaceChildren(); } });
    $("artifact-list").hidden = retrieval; $("retrieval-results").hidden = !retrieval;
    if (focused !== null) {
      var target = list.querySelector('[data-artifact-id="' + focused.id + '"][data-action="' + focused.action + '"]');
      if (target !== null) { target.focus({ preventScroll: true }); }
    }
    var count = retrieval ? searchPage === null ? 0 : searchPage.hits.length : summaries.length;
    var loading = pendingPage !== null && pendingReset;
    $("catalogue-table").setAttribute("aria-busy", String(pendingPage !== null));
    $("result-cards").setAttribute("aria-busy", String(pendingPage !== null));
    var skeleton = $("skeleton-rows");
    skeleton.hidden = !loading;
    if (loading && skeleton.children.length === 0) {
      for (var index = 0; index < SKELETON_ROWS; index++) {
        var row = element("tr", null, null);
        var name = element("td", null, null);
        name.append(element("span", null, "skeleton sk-60"), element("span", null, "skeleton sk-30"));
        row.appendChild(name);
        [null, "col-num hide-sm", "col-num hide-md", "hide-sm", "hide-md", "hide-md"].forEach(function (className) {
          var cell = element("td", null, className); cell.appendChild(element("span", null, "skeleton")); row.appendChild(cell);
        });
        row.appendChild(element("td", null, null));
        skeleton.appendChild(row);
      }
    }
    var settled = pendingPage === null && !listError && (retrieval ? searchPage !== null : loadedKey === appliedKey() && loadedKey !== "");
    var empty = settled && count === 0;
    $("empty-state").hidden = !empty;
    if (empty) {
      var applied = serializeExpression(state);
      $("empty-text").replaceChildren(applied ? "Nothing matches " : "There are no artifacts yet", applied ? element("code", applied, null) : "",
        ". Field values are exact and case-sensitive; expired artifacts are hidden unless you add ", element("code", "expired:true", null), ".");
    }
    $("catalogue-table").hidden = cards || listError && count === 0;
    $("result-cards").hidden = !cards || count === 0;
    $("search-idle").hidden = !idle();
    renderSummary(cards && retrieval ? searchPage : null, cards && !retrieval && !idle());
    renderFoot(retrieval, count, settled);
    if (settled) {
      setCounter(retrieval ? count + (count === 1 ? " hit · " : " hits · ") + searchPage.effective_mode : count === 0 ? "No matches" : nextCursor !== null ? count + " loaded · more available" : "All " + count + (count === 1 ? " artifact loaded" : " artifacts loaded"));
      if (!listError) { retrievalNotice(retrieval); }
    }
    updateDraft();
  }
  // The line above the cards. page: the ranked answer they show (null: none); the mode that produced it, whether the
  // expression chose that mode, and what the count means. catalogue: the cards list a catalogue, in its order.
  function renderSummary(page, catalogue) {
    var summary = $("result-summary");
    summary.hidden = page === null && !catalogue;
    if (page === null) { summary.textContent = catalogue ? sortedBy() : ""; return; }
    var total = String(page.total);
    summary.replaceChildren("Mode ", element("strong", page.effective_mode, null), (state.modeExplicit ? " (chosen) · " : " (default) · ") +
      (page.count_scope === "exactmatches" ? total + (total === "1" ? " exact match" : " exact matches") :
        total + (total === "1" ? " artifact" : " artifacts") + " in the candidate window of " + page.ranking_limit));
  }
  // A settled retrieval page states a lexical substitution of the default hybrid and unindexed in-scope items.
  function retrievalNotice(retrieval) {
    var pending = retrieval && searchPage.effective_mode !== current.FALLBACK_RETRIEVAL_MODE ? current.pendingNote(searchPage.pending) : null;
    if (retrieval && searchPage.fallback_reason !== null) { notice("warn", current.fallbackNotice(searchPage.fallback_reason), false); }
    else if (pending !== null) { notice("info", pending, false); }
    else { clearNotice(); }
  }
  function renderFoot(retrieval, count, settled) {
    var foot = $("list-foot");
    var text;
    if (pendingPage !== null && !pendingReset) { text = "Loading more artifacts… (" + count + " loaded)"; foot.dataset.state = "loading"; }
    else if (settled && count > 0 && (retrieval || nextCursor === null)) { text = retrieval ? "End of results · " + count + (count === 1 ? " hit" : " hits") : "End of list · " + count + (count === 1 ? " artifact" : " artifacts"); foot.dataset.state = "end"; }
    else if (settled && nextCursor !== null) { text = count + " loaded · scroll to load more"; foot.dataset.state = "more"; }
    else { text = ""; foot.dataset.state = "idle"; }
    foot.className = "list-foot" + (foot.dataset.state === "end" ? " list-end" : "");
    foot.replaceChildren();
    if (foot.dataset.state === "loading") { foot.appendChild(element("span", null, "spinner")); }
    foot.appendChild(element("span", text, null));
  }
  function watchList() {
    if (observer !== null) { observer.disconnect(); }
    if (state.mode !== "catalogue" || typeof IntersectionObserver === "undefined" || nextCursor === null || listError || pendingPage !== null || !ctx.authenticated || view !== listView) { return; }
    var cursor = nextCursor;
    observer = new IntersectionObserver(function (entries) {
      if (entries.some(function (entry) { return entry.isIntersecting; }) && cursor === nextCursor) { loadPage(false); }
    }, { root: null, rootMargin: "0px 0px 240px 0px" });
    observer.observe($("list-foot"));
  }
  function loadPage(reset) {
    if (!ctx.authenticated || readRoute().view !== listView || readRoute().error !== null || capabilities === null || idle() ||
        (state.mode !== "catalogue" && (retrievalRequest(state).mode === null || submittedKey !== appliedKey())) ||
        (!reset && (state.mode !== "catalogue" || nextCursor === null || listError || loadedKey !== appliedKey()))) { return; }
    // Capture the entire intent now. A superseding request replaces only an
    // unsent intent, never launches another physical list/Search request.
    var intent = { generation: ++listGeneration, epoch: ctx.sessionEpoch, cursor: reset ? null : nextCursor,
      reset: reset, view: listView, value: Object.assign({}, state), limit: pageLimit(),
      retrieval: state.mode === "catalogue" ? null : retrievalRequest(state) };
    pendingPage = intent.generation; pendingReset = reset; listError = false;
    if (observer !== null) { observer.disconnect(); }
    clearNotice();
    if (reset) {
      summaries = []; searchPage = null; nextCursor = null;
      loadedKey = listKey(intent.view, intent.value);
      listCache.delete(loadedKey);
      window.scrollTo(0, 0);
      setCounter(state.mode === "catalogue" ? "Loading artifacts…" : "Searching metadata and manifest paths…");
    }
    renderList();
    queuedRead = intent;
    pumpRead();
  }
  function pumpRead() {
    if (readBusy || queuedRead === null) { return; }
    var intent = queuedRead;
    queuedRead = null; readBusy = true;
    var generation = intent.generation, epoch = intent.epoch, value = intent.value, cursor = intent.cursor;
    // The mode sent and the reason it replaces the default hybrid (null: no substitution).
    var sent = value.mode === "catalogue" ? null : intent.retrieval.mode, reason = value.mode === "catalogue" ? null : intent.retrieval.reason;
    // Of another session or generation, or of a list the workspace has left (routeIs): another view, or another
    // expression as the dashboard writes it (after a delete on an artifact's page the list's address is written from
    // the applied expression, and one that only repeats a default is read back with its mode explicit). The read whose
    // list was left is fenced here as the navigation that left it will fence it: a discarded answer settles nothing.
    function stale() {
      if (epoch !== ctx.sessionEpoch || generation !== listGeneration) { return true; }
      if (routeIs(function (route) { return route.error === null && route.view === intent.view && serializeExpression(route.state) === serializeExpression(value); })) { return false; }
      invalidateNavigation();
      return true;
    }
    // Shows what the read brought, or its failure, in the step that judged the answer: between a judgement and a later
    // step the address can change.
    function settle() { pendingPage = null; pendingReset = false; renderList(); watchList(); }
    function search(mode) { return apiFetch(current.search(Object.assign({}, value, { mode: mode }), intent.limit)); }
    (value.mode === "catalogue" ? apiFetch(current.catalogue(cursor,value,intent.limit)) : search(sent).catch(function (error) {
      // A defaulted hybrid the server cannot run is re-run once lexically (not for a superseded read).
      if (!current.fallsBack(value, sent, error) || stale()) { throw error; }
      sent = current.FALLBACK_RETRIEVAL_MODE; reason = error.reason;
      return search(sent);
    })).then(function (body) {
      if (stale()) { return; }
      if (value.mode !== "catalogue") {
        if (!Array.isArray(body.hits) || (body.next_cursor !== null && body.next_cursor !== undefined) || typeof body.pending !== "bigint" ||
            !["exactmatches", "candidatewindow"].includes(body.count_scope) ||
            (body.count_scope === "candidatewindow" && (!Number.isInteger(body.ranking_limit) || body.ranking_limit < 1)) ||
            body.hits.some(function (hit) { return !hit.artifact || !ID_RE.test(hit.artifact.artifact_id) || !Array.isArray(hit.evidence) ||
              hit.evidence.some(function (entry) { return entry.field === "manifestpath" && typeof entry.path !== "string" ||
                entry.field !== "manifestpath" && entry.path !== null && entry.path !== undefined; }); })) { throw new Error("bad-response"); }
        body.hits.forEach(function (hit) { delete hit.artifact.external_password; });
        // The page keeps the mode that answered it and the substitution reason for the status line, notice and history.
        searchPage = Object.assign(body, { effective_mode: sent, fallback_reason: reason });
        nextCursor = null;
      } else {
        if (!Array.isArray(body.artifacts) || (body.next_cursor !== null && body.next_cursor !== undefined && typeof body.next_cursor !== "string")) { throw new Error("bad-response"); }
        var next = body.next_cursor || null;
        if (cursor !== null && next === cursor) { throw new Error("repeated-cursor"); }
        var merged = new Map(summaries.map(function (item) { return [item.artifact_id, item]; }));
        body.artifacts.forEach(function (item) {
          if (!item || !ID_RE.test(item.artifact_id)) { throw new Error("bad-response"); }
          delete item.external_password;
          merged.set(item.artifact_id, item);
        });
        summaries = Array.from(merged.values()); nextCursor = next;
      }
      settle();
    }).catch(function (error) {
      if (stale()) { return; }
      listError = true;
      var rows = value.mode === "catalogue" ? summaries.length : 0;
      // The server's reason travels only from its closed set (current-protocol.js); otherwise it is the code.
      var label = errorLabel(error) + (typeof error.reason === "string" && error.reason !== error.message ? ": " + error.reason : "");
      if (rows === 0) { setCounter("Not loaded"); }
      notice("danger", reason !== null ? current.hybridUnavailable(reason) + ". The lexical search failed too (" + label + "); the applied query is unchanged. Retry when ready." :
        "The request failed (" + label + "). " + (rows > 0 ? "The loaded rows are kept." : "No alternate search was sent; the applied query is unchanged.") + " Retry when ready.", true,
        rows > 0 ? "More artifacts could not be loaded" : value.mode === "catalogue" ? "Artifacts could not be loaded" : "Retrieval failed");
      settle();
    }).finally(function () {
      readBusy = false;
      pumpRead();
    });
  }
  function reloadAfterUpload() {
    loadedKey = ""; listCache.clear();
    if (view === listView) { if (state.mode === "catalogue") { loadPage(true); } else { invalidateCatalogue(); } }
  }
  function invalidateCatalogue() {
    listGeneration++; pendingPage = null; pendingReset = false; queuedRead = null; summaries = []; searchPage = null; nextCursor = null; loadedKey = ""; listError = false;
    listPlace = null; listCache.clear();
    if (observer !== null) { observer.disconnect(); }
    renderList();
    if (state.mode !== "catalogue") { submittedKey = null; setCounter("Not searched"); notice("info", "Results invalidated. Press Search to run retrieval again.", false); }
    if (ctx.authenticated && readRoute().view === listView && state.mode === "catalogue") { loadPage(true); }
  }

  // The view bar wraps on narrow screens: the table header sticks under its actual height (CSSOM, not a style attribute).
  new window.ResizeObserver(function () {
    var height = $("catalogue-viewbar").getBoundingClientRect().height;
    if (height > 0) { $("catalogue-table").style.setProperty("--viewbar-h", height + "px"); }
  }).observe($("catalogue-viewbar"));

  // ── Theme ──────────────────────────────────────────────────────────────
  function syncTheme() {
    var choice = document.documentElement.dataset.themeChoice;
    document.querySelectorAll("[data-theme-set]").forEach(function (item) { item.setAttribute("aria-checked", String(item.dataset.themeSet === choice)); });
  }
  document.querySelectorAll("[data-theme-set]").forEach(function (item) {
    item.addEventListener("click", function () {
      document.dispatchEvent(new window.CustomEvent("ui:theme-choice", { detail: item.dataset.themeSet }));
      syncTheme();
    });
  });
  new window.MutationObserver(syncTheme).observe(document.documentElement, { attributes: true, attributeFilter: ["data-theme-choice"] });
  syncTheme();

  // ── Files dropped or pasted anywhere continue on the Upload page ───────
  function hasFiles(event) { return event.dataTransfer !== null && Array.from(event.dataTransfer.types).includes("Files"); }
  function handOff(files) {
    if (!files.length) { return; }
    if (readRoute().view !== "upload") { window.location.hash = "#/upload"; }
    upload.stageFiles(files);
  }
  document.addEventListener("dragenter", function (event) {
    if (!ctx.authenticated || !hasFiles(event)) { return; }
    var files = Array.from(event.dataTransfer.items).filter(function (item) { return item.kind === "file"; }).length;
    setText("drop-summary", (files === 1 ? "1 file" : files + " files") + " · staged on the Upload page, where access can be changed");
    dragDepth++; $("drop-overlay").hidden = false;
  });
  document.addEventListener("dragleave", function (event) {
    if (!ctx.authenticated || !hasFiles(event)) { return; }
    dragDepth = Math.max(0, dragDepth - 1);
    if (dragDepth === 0) { $("drop-overlay").hidden = true; }
  });
  document.addEventListener("dragover", function (event) { if (ctx.authenticated && hasFiles(event)) { event.preventDefault(); } });
  window.addEventListener("dragend", function () { dragDepth = 0; $("drop-overlay").hidden = true; });
  document.addEventListener("keydown", function (event) { if (event.key === "Escape" && !$("drop-overlay").hidden) { dragDepth = 0; $("drop-overlay").hidden = true; } });
  document.addEventListener("drop", function (event) {
    dragDepth = 0; $("drop-overlay").hidden = true;
    if (!ctx.authenticated || event.dataTransfer === null) { return; }
    event.preventDefault(); handOff(event.dataTransfer.files);
  });
  document.addEventListener("paste", function (event) {
    if (ctx.authenticated && event.clipboardData && event.clipboardData.files.length) {
      event.preventDefault(); handOff(event.clipboardData.files);
    }
  });

  // ── Wiring ─────────────────────────────────────────────────────────────
  // The skip link moves focus only: its #main fragment must not replace the route.
  document.querySelector(".skip-link").addEventListener("click", function (event) { event.preventDefault(); $("main").focus(); });
  $("session-retry-button").addEventListener("click", checkSession);
  $("path-mode-warning").addEventListener("click", function () {
    if ($("path-mode-warning").dataset.hosting === "unknown") {
      overlays.inform("Content isolation unknown", ["The dashboard could not determine how artifacts are hosted. Verify the hosting configuration before opening untrusted content."], false);
    } else {
      overlays.inform("Path-mode hosting", ["This server hosts artifacts on the same origin as the dashboard and API. Opened content can act with your browser session, so open trusted content only. Subdomain mode isolates every artifact on its own origin."], false);
    }
  });
  $("list-form").addEventListener("submit", function (event) {
    event.preventDefault();
    if (composing || event.isComposing || pointerCompositionBlocked) { return; }
    try { navigateList(listView, appliedState(listView, draftState(), $("filter-text").value), true); }
    catch (error) { updateDraft(); $("filter-text").focus(); $("filter-text").setSelectionRange(error.start,error.end); }
  });
  var queryEditor = expressionInput($("filter-text"), $("query-suggestions"), updateDraft, function (active) { composing = active; updateDraft(); }, function () {
    return capabilities === null ? undefined : { offeredModes: ["catalogue"].concat(capabilities.search_modes) };
  });
  $("search-submit").addEventListener("pointerdown", function (event) {
    pointerCompositionBlocked = composing;
    if (composing) { event.preventDefault(); }
  });
  $("search-submit").addEventListener("click", function (event) {
    if (pointerCompositionBlocked || composing) {
      event.preventDefault(); event.stopPropagation();
    }
    pointerCompositionBlocked = false;
  }, true);
  $("search-submit").addEventListener("pointercancel", function () { pointerCompositionBlocked = false; });
  document.addEventListener("pointerup", function (event) {
    if (!event.composedPath().includes($("search-submit"))) { pointerCompositionBlocked = false; }
  });
  document.addEventListener("pointerdown", function (event) {
    if (!event.composedPath().includes($("search-submit"))) { pointerCompositionBlocked = false; }
  });
  $("clear-search-button").addEventListener("click", queryEditor.reset);
  $("empty-clear-button").addEventListener("click", function () { navigateList(listView, parseExpression(""), true); });
  $("query-diagnostic").addEventListener("click", function () {
    if (window.getSelection && window.getSelection().toString().length > 0) { return; }
    try { draftState(); } catch (error) { $("filter-text").focus(); $("filter-text").setSelectionRange(error.start,error.end); }
  });
  document.addEventListener("keydown", function (event) {
    if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === "k" && !event.altKey &&
        !event.isComposing && !composing && ctx.authenticated && isList(view) && !$("main").hidden &&
        !document.querySelector("dialog[open], [role=dialog]:not([hidden])")) {
      event.preventDefault(); $("filter-text").focus(); $("filter-text").select();
    }
  });
  $("refresh-button").addEventListener("click", function () { if (state.mode !== "catalogue") { submittedKey = appliedKey(); } loadPage(true); });
  // The switch shows the applied expression in the other presentation. That view runs a retrieval at once when this one
  // has run it (Search or Refresh was pressed for it here); otherwise it waits for Search as after any address. Opened in
  // a new tab the link is such an address.
  Object.keys(LISTS).forEach(function (name) {
    $(LISTS[name].link).addEventListener("click", function (event) {
      if (!plainClick(event)) { return; }
      event.preventDefault();
      if (name !== listView) { navigateList(name, state, submittedKey === appliedKey()); }
    });
  });
  $("retry-list-button").addEventListener("click", function () {
    if (capabilities === null || state.mode !== "catalogue" && retrievalRequest(state).mode === null) { checkHostingMode(); return; }
    var reset = nextCursor === null; listError = false;
    if (state.mode !== "catalogue") { submittedKey = appliedKey(); }
    loadPage(reset);
  });
  document.querySelectorAll("[data-sort]").forEach(function (button) {
    button.addEventListener("click", function () {
      var sort = button.dataset.sort;
      if (button.disabled) { return; }
      try {
        navigateList(listView, Object.assign({}, state, { sort: sort, direction: state.sort === sort ? state.direction === "asc" ? "desc" : "asc" : ["created_at", "total_bytes", "file_count"].indexOf(sort) !== -1 ? "desc" : "asc" }), false);
      } catch (error) {
        if (!(error instanceof current.ExpressionError)) { throw error; }
        notice("danger", error.message + " Query and results unchanged; shorten the query before sorting.", false);
      }
    });
  });
  document.querySelectorAll("[data-visibility-preset]").forEach(function (button) {
    button.addEventListener("click", function () { applyShortcut({ visibility: button.dataset.visibilityPreset || null }); });
  });
  document.querySelector('[data-toggle-preset="uploading"]').addEventListener("click", function () {
    applyShortcut({ itemState: state.itemState === "uploading" ? null : "uploading" });
  });
  document.querySelector('[data-toggle-preset="expired"]').addEventListener("click", function () {
    applyShortcut({ includeExpired: !state.includeExpired });
  });
  // Field inserters edit the draft at a safe token boundary and open completion; they never send a request.
  document.querySelectorAll("[data-insert-field]").forEach(function (button) {
    button.addEventListener("click", function () {
      if (composing) { return; }
      var input = $("filter-text"), text = button.dataset.insertField;
      var value = input.value;
      var at = input.selectionStart === null ? value.length : input.selectionStart;
      var end = input.selectionEnd === null ? at : input.selectionEnd;
      // Avoid injecting inside a quoted string or mid-word: move to end of input when caret is mid-token/quote.
      var inQuote = false, esc = false;
      for (var i = 0; i < at; i++) {
        if (esc) { esc = false; continue; }
        if (inQuote && value[i] === "\\") { esc = true; continue; }
        if (value[i] === '"') { inQuote = !inQuote; }
      }
      var midWord = at > 0 && at < value.length && !/\s/.test(value[at - 1]) && !/\s/.test(value[at]);
      if (inQuote || midWord) { at = value.length; end = value.length; }
      var before = value.slice(0, at), after = value.slice(end);
      var prefix = before === "" || /\s$/.test(before) ? "" : " ";
      var suffix = after !== "" && !/^\s/.test(after) ? " " : "";
      input.value = before + prefix + text + suffix + after;
      input.focus();
      var caret = before.length + prefix.length + text.length;
      input.setSelectionRange(caret, caret);
      input.dispatchEvent(new window.Event("input", { bubbles: true }));
    });
  });
  // An example of the idle Search view replaces the draft and focuses the field; like an inserter it sends nothing.
  document.querySelectorAll("[data-example]").forEach(function (button) {
    button.addEventListener("click", function () {
      if (composing) { return; }
      var input = $("filter-text");
      input.value = button.textContent;
      input.focus();
      input.setSelectionRange(input.value.length, input.value.length);
      input.dispatchEvent(new window.Event("input", { bubbles: true }));
    });
  });
  function openSyntax() {
    overlays.inform("Query syntax", [
      "Plain words run a hybrid search, or a lexical one with a notice where the server offers no hybrid search. With no words, or with state:, expired:, sort: or direction:, the catalogue is listed and words match artifact names and IDs. Fields narrow the results and are combined with AND. Press Enter or Search to apply; typing and suggestions never send a request.",
      { definitions: [
        ["access:internal|external|public", "access mode"],
        ["tag:release tag:reviewed", "has every listed tag (exact, case-sensitive)"],
        ["hostname:build-host", "exact supplied hostname"],
        ["project:\"/work/repo\"", "exact supplied project path"],
        ["state:ready|uploading|publishing", "publication state (catalogue)"],
        ["expired:true", "also list expired artifacts (catalogue; hidden by default)"],
        ["sort:name direction:asc", "same as clicking a column header (catalogue; default created_at descending)"],
        ["mode:catalogue|lexical|semantic|hybrid", "an explicit mode, never replaced; retrieval ranks names, tags, supplied provenance and manifest paths, never file bytes, and adds kind:file|dir and owner:\"Exact User\""],
        ["text:\"exact: text\"", "literal search text with colons, JSON escapes or retrieval syntax; not combined with bare terms"]
      ] },
      "Lexical uses English words/stems, quoted phrases, OR and -negation; semantic and hybrid call the model only on Search or Refresh. Field names ignore case; closed values are lowercase; metadata values keep their exact case and whitespace.",
      "↑↓ select a suggestion · Enter inserts the selected one, or applies the draft when none is selected · Escape closes suggestions, then clears the draft · Ctrl/⌘ K focuses the search field."
    ], true);
  }
  $("syntax-button").addEventListener("click", openSyntax);
  document.querySelectorAll("[data-open-syntax]").forEach(function (button) { button.addEventListener("click", openSyntax); });
  document.addEventListener("account:changed", function () { clearAccount(); checkSession(); });
  // An account page and the Models view each replace the workspace view: no view is current while either is shown.
  // Each module says when its page opens and closes, and the mark follows both: one page can close under the other.
  function markCovered() { markNav(accountOpen || modelsOpen || view === null ? null : navName(view)); }
  document.addEventListener("account:route", function (event) { accountOpen = event.detail.section !== null; markCovered(); });
  document.addEventListener("models:route", function (event) { modelsOpen = event.detail.open; markCovered(); });
  window.addEventListener("hashchange", function () { handleRoute(); });
  connection.start();
  checkHostingMode();
  checkSession();
})(document, window, window.fetch.bind(window));
