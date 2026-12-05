import assert from "node:assert/strict";
import { fileURLToPath } from "node:url";
import { readFile } from "node:fs/promises";
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { createServer } from "vite";

const root = fileURLToPath(new URL("../", import.meta.url));
const vite = await createServer({ root, server: { middlewareMode: true, watch: null }, appType: "custom" });
try {
  const { Login } = await vite.ssrLoadModule("/src/Login.tsx");
  const login = renderToStaticMarkup(createElement(Login));
  assert.match(login, /<main[^>]*data-account-auth=""/, "sign-in is rendered by the common account module into its mount");
  assert.doesNotMatch(login, /\bToken\b|name="token"/, "API credentials are not browser sessions");
  const index = await readFile(new URL("../index.html", import.meta.url), "utf8");
  assert.match(index, /href="\/account\.css"/);
  assert.match(index, /src="\/account\.js"/);
  const { Browse } = await vite.ssrLoadModule("/src/Browse.tsx");
  const { LiveProvider } = await vite.ssrLoadModule("/src/Live.tsx");
  const browse = (view) => renderToStaticMarkup(createElement(LiveProvider, { onAuthLost() {} }, createElement(Browse, {
    initial: { query: "", order: { kind: "relevance" }, migrationError: null },
    view, earlierSearchText: false, active: true, userId: "op", activityProjectId: "agent-activity", onOpen() {}, onAuthLost() {},
  })));
  const html = browse({ presentation: "list", preset: "browse" });
  assert.doesNotMatch(html, />Next<|>Back</, "cursor pagination must not be exposed as pages");
  assert.match(html, /aria-label="Sort by Modified"/);
  assert.match(html, /aria-sort="descending"/);
  assert.match(html, /aria-label="Sort by Project"/);
  assert.doesNotMatch(html, /Project scope|Tag filter|All projects|tag name \(exact\)|type="(?:radio|checkbox)"|<select|Insert filter|query-presets/, "all filtering belongs in the expression, not secondary controls or presets");
  assert.equal((html.match(/role="combobox"/g) ?? []).length, 1, "only the query editor has a completion combobox");
  assert.match(html, /Clear search expression/);
  assert.match(html, /Query syntax/);
  assert.match(html, /aria-label="Add mode filter"[^>]*>mode:</, "mode: is among the field inserters");
  const switches = (markup) => [...markup.matchAll(/<div class="segmented ([a-z-]+)" role="group" aria-label="Presentation">(.*?)<\/div>/g)].map((match) => [match[1], match[2]]);
  assert.deepEqual(switches(html), [
    ["hide-sm", '<a href="#/browse" aria-current="true">List</a><a href="#/search">Cards</a>'],
    ["show-sm", '<a href="#/browse" aria-current="true">List</a><a href="#/search">Cards</a>'],
  ], "the switch stands in the view bar, and in the shortcut row at phone widths: one of the two is displayed");
  assert.doesNotMatch(html, /aria-label="Result order"/, "no order control before an answer names a mode");
  console.log("ok - browse initial markup exposes one expression, secondary help and sortable columns without pagination");

  // Search is the same editor with the cards; before a query is applied it asks for nothing and shows the examples.
  const cards = browse({ presentation: "cards" });
  assert.match(cards, /<section class="retrieve"/);
  assert.equal((cards.match(/role="combobox"/g) ?? []).length, 1);
  assert.match(cards, /aria-label="Add mode filter"/);
  assert.deepEqual(switches(cards).map(([, links]) => links), Array(2).fill('<a href="#/browse">List</a><a href="#/search" aria-current="true">Cards</a>'));
  assert.doesNotMatch(cards, /aria-label="Search mode"|Project \(exact\)|Include archived|type="checkbox"|<table/, "mode, project and archived are terms of the query, and the cards are no table");
  assert.match(cards, /data-empty="idle"/);
  for (const example of ["rollback of a failed deploy", "type:decision deploy", "tag:nix &quot;flake lock&quot;", "mode:lexical project:ponygirls migration -draft"])
    assert.ok(cards.includes(`>${example}</button>`), `example: ${example}`);
  console.log("ok - search initial markup is the same editor with the List and Cards switch, no mode, project or archived control, and the idle examples");

  // The list row and the card of one found record, against controlled answers (specification R45).
  const { RecordRow, RecordCard } = await vite.ssrLoadModule("/src/Found.tsx");
  const summary = { project: "ponygirls", item: "fact-dashboard-deploy-procedure", revision: 4, title: "Deploy procedure for the dashboards", type: "fact", status: "actual",
    importance: "normal", humanAttention: "cleared", tags: ["procedure", "deploy", "dashboards"], modifiedAt: "2026-11-29T13:31:02Z", modifiedBy: "pavel-agent" };
  const words = { kind: "Words", field: "fields", pointer: "/procedure/steps/2", revision: 4, excerpt: "the rollback of the <b>deploy</b>", cutBefore: true, cutAfter: true,
    marks: [{ start: 4, end: 12 }, { start: 23, end: 29 }] };
  const meaning = { kind: "Meaning", field: "description", pointer: "/description", revision: 3, excerpt: "How a new version is put into service.", cutBefore: false, cutAfter: false, marks: [] };
  const found = { summary, score: "0.031010474881015335801163405606", description: { text: "How a new version is built.", cut: false }, evidence: [words, meaning] };
  const row = (record) => renderToStaticMarkup(createElement("table", null, createElement("tbody", null, createElement(RecordRow, { record, onOpen() {} }))));
  const card = (record) => renderToStaticMarkup(createElement("ol", null, createElement(RecordCard, { record, onOpen() {} })));
  const excerpt = "…the <mark>rollback</mark> of the &lt;b&gt;<mark>deploy</mark>&lt;/b&gt;…";
  // A line that may be cut carries its whole text as the tooltip.
  const whole = "…the rollback of the &lt;b&gt;deploy&lt;/b&gt;…";
  assert.ok(row(found).includes(`<span class="cell-sub rec-match"><span title="Words · fields /procedure/steps/2: ${whole}">Words · fields /procedure/steps/2: ${excerpt}</span></span>`),
    "a row draws the first entry, its marks, and markup as text");
  assert.equal((row(found).match(/rec-match/g) ?? []).length, 1, "a row draws one entry");
  assert.ok(row({ ...found, evidence: [meaning] }).includes(">Meaning · description · revision 3: How a new version is put into service.</span>"), "an earlier revision is named");
  assert.doesNotMatch(row({ ...found, evidence: [] }), /rec-match/, "no entry, no line");
  const drawn = card(found);
  assert.ok(drawn.includes('<li class="hit-row" data-hit-key="ponygirls:fact-dashboard-deploy-procedure">'));
  assert.ok(drawn.includes('<a class="hit-row-title" href="#/item/ponygirls%3Afact-dashboard-deploy-procedure" title="Deploy procedure for the dashboards">Deploy procedure for the dashboards</a>'));
  assert.ok(drawn.includes('<span class="hit-row-score" title="score 0.031010474881015335801163405606">score 0.0310</span>'), "the score is the answer\'s text, cut");
  assert.ok(drawn.includes('<span class="sep" title="fact · project ponygirls">fact · project ponygirls</span><span class="chip" title="dashboards">dashboards</span><span class="chip" title="deploy">deploy</span><span class="tags-more" title="procedure">+1</span>'));
  assert.ok(drawn.includes(`<div class="hit-row-evidence" data-match="words"><span class="chip">Words</span><span class="hit-row-source" title="fields /procedure/steps/2">fields <code>/procedure/steps/2</code></span><span class="hit-row-excerpt" title="${whole}">${excerpt}</span></div>`));
  assert.ok(drawn.includes('<div class="hit-row-evidence" data-match="meaning"><span class="chip chip-accent">Meaning</span><span class="hit-row-source" title="description · revision 3 · the current revision is 4">description · revision 3 · the current revision is 4</span><span class="hit-row-excerpt" title="How a new version is put into service.">How a new version is put into service.</span></div>'),
    "a Meaning entry of an earlier revision says so");
  assert.equal((drawn.match(/hit-row-evidence/g) ?? []).length, 2, "one line for each entry");
  assert.doesNotMatch(drawn, /hit-row-description/, "the description is drawn only when there is no entry");
  const plain = card({ ...found, score: undefined, evidence: [], description: { text: "How a new version is built", cut: true } });
  assert.ok(plain.includes('<p class="hit-row-description" title="How a new version is built">How a new version is built…</p>'), "no entry: the description\'s beginning, with the ellipsis where it goes on");
  assert.doesNotMatch(plain, /hit-row-score|hit-row-evidence/, "a column-ordered answer carries no score");
  assert.ok(card({ ...found, evidence: [{ ...meaning, revision: 4 }] }).includes('<span class="hit-row-source" title="description · revision 4">description · revision 4</span>'));
  const archived = card({ ...found, summary: { ...summary, status: "archived", humanAttention: "required" } });
  assert.ok(archived.includes('<span class="chip">archived</span><span class="chip chip-warn">Needs review</span>'), "the row\'s status chips");
  console.log("ok - a found record as a list row (its first evidence entry) and as a card (score, facts, one line an entry, an earlier revision named, else the description)");
} finally { await vite.close(); }
