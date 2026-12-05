import assert from "node:assert/strict";
import { test } from "node:test";
import {
  browseHash, BY_RELEVANCE, carriesEarlierSearchText, DEFAULT_SORT, isLegacyHash, otherPresentationHash, readBrowseState, readViewState, sameBrowseState, SEARCH_VIEW, viewHash,
  type BrowseState, type ListOrder, type View,
} from "../src/browse-state.ts";

const column = (field: "title" | "modified-at" | "revision", direction: "asc" | "desc"): ListOrder => ({ kind: "column", sort: { field, direction } });
const BROWSE: View = { presentation: "list", preset: "browse" };

// Behavioral-Active-Blackbox-Atomic: URL state is independent of browser/network state.
test("browse defaults to no column, inbox keeps its visible attention preset", () => {
  assert.deepEqual(readBrowseState("#/browse", "browse"), { query: "", order: BY_RELEVANCE, migrationError: null });
  assert.equal(readBrowseState("#/inbox", "inbox").query, "human-attention:required");
  assert.equal(browseHash(readBrowseState("#/inbox", "inbox"), "inbox"), "#/inbox");
});

test("one visible expression and a column order round-trip without secondary filter state", () => {
  const state: BrowseState = { query: '(type:todo OR 🐎) project:"p:unicode" tag:"Machine Learning" archived:true', order: column("title", "asc"), migrationError: null };
  for (const preset of ["browse", "inbox", "upstream", "skills", "archive"] as const) {
    const hash = browseHash(state, preset);
    assert.deepEqual(readBrowseState(hash, preset), state);
    const params = new URLSearchParams(hash.slice(hash.indexOf("?") + 1));
    assert.equal(params.get("q"), state.query);
    for (const field of ["project", "tag", "archive"]) assert.equal(params.has(field), false);
  }
  assert.deepEqual(readBrowseState(browseHash({ ...state, order: column("revision", "desc") }, "browse"), "browse").order, column("revision", "desc"));
});

// Specification R44 as ruled: a list route holds no column, or a column and direction that are never relevance.
test("J1: a list route holds the relevance preference as the absence of a column; a column and its direction are always written", () => {
  const text: BrowseState = { query: "type:fact rollback of a failed deploy", order: BY_RELEVANCE, migrationError: null };
  assert.equal(browseHash(text, "browse"), `#/browse?${new URLSearchParams({ q: text.query })}`);
  assert.deepEqual(readBrowseState(browseHash(text, "browse"), "browse"), text);
  const modified: BrowseState = { ...text, order: { kind: "column", sort: DEFAULT_SORT } };
  assert.equal(browseHash(modified, "browse"), `#/browse?${new URLSearchParams({ q: text.query, sort: "modified-at", direction: "desc" })}`,
    "Modified, newest first, as a column is not the default route");
  assert.deepEqual(readBrowseState(browseHash(modified, "browse"), "browse"), modified);
  assert.deepEqual(readBrowseState("#/browse?q=deploy&sort=title&direction=asc", "browse").order, column("title", "asc"), "a link from before keeps its column order");
  assert.equal(browseHash({ query: "", order: column("modified-at", "desc"), migrationError: null }, "browse"), "#/browse?sort=modified-at&direction=desc");
});

test("legacy URL scopes migrate into the whole Boolean body with exact quoted literals", () => {
  const params = new URLSearchParams({ q: "type:todo OR type:fact", project: ' p:"\\🐎 ', tag: " Machine Learning ", archive: "only" });
  const state = readBrowseState(`#/browse?${params}`, "browse");
  assert.equal(state.query, '(((type:todo OR type:fact) project:"p:\\"\\\\🐎") tag:"Machine Learning") archived:"true"');
  assert.equal(state.migrationError, null);
  assert.deepEqual(readBrowseState(browseHash(state, "browse"), "browse"), state, "canonical URL migrates only once");
  assert.equal(readBrowseState("#/browse?archive=show", "browse").query, 'archived:"all"');
  assert.equal(readBrowseState("#/browse?archive=only", "browse").query, 'archived:"true"');
  assert.equal(readBrowseState("#/inbox?project=example", "inbox").query, '(human-attention:required) project:"example"');
  assert.equal(readBrowseState(`#/browse?${new URLSearchParams({ q: "deploy mode:lexical", project: "ops", archive: "show" })}`, "browse").query,
    'deploy mode:lexical project:"ops" archived:"all"', "a query that holds a directive is not put into parentheses: the terms follow it");
  assert.equal(isLegacyHash(`#/browse?${params}`, BROWSE), true);
  assert.equal(isLegacyHash(browseHash(state, "browse"), BROWSE), false);
});

test("unsafe legacy composition fails closed and preserves the original draft", () => {
  for (const query of ['tag:"unfinished', "type:todo OR", "(type:todo", "type:todo)", "type:todo OR (tag:)", "field[\"/n\"] >=", 'link:["depends-on","p:i"', 'link:["depends-on",]', 'link:["depends-on"]', 'field["/n"]', '(field["/n"])', 'field["/n"] OR type:fact', 'exists["/n"', "a".repeat(4090)]) {
    const hash = `#/browse?${new URLSearchParams({ q: query, project: "restricted", archive: "show" })}`;
    const state = readBrowseState(hash, "browse");
    assert.equal(state.query, query);
    assert.match(state.migrationError ?? "", /legacy URL filters/i);
    assert.throws(() => browseHash(state, "browse"), /migration/i, "failed migrations cannot be serialized as an unscoped query");
  }
  const incomplete = readBrowseState(`#/browse?${new URLSearchParams({ q: 'tag:"unfinished' })}`, "browse");
  assert.equal(incomplete.query, 'tag:"unfinished', "ordinary drafts remain server-authoritative");
  assert.equal(incomplete.migrationError, null);
});

test("invalid URL sorting normalizes to known fields and directions", () => {
  assert.deepEqual(readBrowseState("#/browse?sort=SQL&direction=sideways", "browse").order, { kind: "column", sort: DEFAULT_SORT });
  assert.deepEqual(readBrowseState("#/browse?sort=title", "browse").order, column("title", "asc"));
  assert.deepEqual(readBrowseState("#/browse?sort=revision", "browse").order, column("revision", "desc"));
  assert.deepEqual(readBrowseState("#/browse?direction=asc", "browse").order, column("modified-at", "asc"));
  assert.equal(readBrowseState("#/browse?archive=unknown", "browse").query, "");
});

test("state equality includes the visible expression, migration error, whether a column is in force, and both sorting dimensions", () => {
  const state = readBrowseState("#/browse", "browse");
  assert.equal(sameBrowseState(state, { ...state, order: { kind: "relevance" } }), true);
  assert.equal(sameBrowseState(state, { ...state, query: "tag:new" }), false);
  assert.equal(sameBrowseState(state, { ...state, migrationError: "failed migration" }), false);
  assert.equal(sameBrowseState(state, { ...state, order: { kind: "column", sort: DEFAULT_SORT } }), false, "Modified as a column is not the relevance preference");
  const sorted = { ...state, order: column("title", "asc") };
  assert.equal(sameBrowseState(sorted, { ...state, order: column("title", "asc") }), true);
  assert.equal(sameBrowseState(sorted, { ...state, order: column("title", "desc") }), false);
  assert.equal(sameBrowseState(sorted, { ...state, order: column("revision", "asc") }), false);
});

test("J1: the Search route holds the query only", () => {
  assert.deepEqual(readViewState("#/search", SEARCH_VIEW), { query: "", order: BY_RELEVANCE, migrationError: null });
  assert.equal(viewHash({ query: "", order: BY_RELEVANCE, migrationError: null }, SEARCH_VIEW), "#/search");
  const state: BrowseState = { query: 'tag:nix "flake lock" mode:lexical 🐎', order: BY_RELEVANCE, migrationError: null };
  assert.equal(viewHash(state, SEARCH_VIEW), `#/search?${new URLSearchParams({ q: state.query })}`);
  assert.deepEqual(readViewState(viewHash(state, SEARCH_VIEW), SEARCH_VIEW), state);
  assert.deepEqual(readViewState("#/search?q=deploy&sort=title&direction=asc", SEARCH_VIEW).order, BY_RELEVANCE, "the cards have no column order");
  assert.equal(isLegacyHash(viewHash(state, SEARCH_VIEW), SEARCH_VIEW), false);
  assert.deepEqual(readViewState("#/inbox", { presentation: "list", preset: "inbox" }), readBrowseState("#/inbox", "inbox"));
  assert.equal(viewHash(readBrowseState("#/inbox", "inbox"), { presentation: "list", preset: "inbox" }), "#/inbox");
});

// Specification R44: #/search?q=&mode=&project=&archived= of the earlier Search view.
test("J1: an old Search link migrates once into a visible query: the old text in parentheses, the directive outside", () => {
  const old = (params: Record<string, string>) => `#/search?${new URLSearchParams(params)}`;
  const migrated = readViewState(old({ q: "harbour notes", mode: "semantic", project: "ops", archived: "true" }), SEARCH_VIEW);
  assert.deepEqual(migrated, { query: "(harbour notes) project:ops archived:all mode:semantic", order: BY_RELEVANCE, migrationError: null });
  assert.equal(isLegacyHash(old({ q: "harbour notes", mode: "semantic" }), SEARCH_VIEW), true);
  assert.deepEqual(readViewState(viewHash(migrated, SEARCH_VIEW), SEARCH_VIEW), migrated, "the canonical route migrates only once");
  assert.equal(readViewState(old({ mode: "lexical" }), SEARCH_VIEW).query, "mode:lexical");
  assert.equal(readViewState(old({ q: "harbour", mode: "hybrid" }), SEARCH_VIEW).query, "(harbour) mode:hybrid");
  assert.equal(readViewState(old({ q: "deploy or release", project: ' p:"x" ' }), SEARCH_VIEW).query, '(deploy or release) project:" p:\\"x\\" "', "quoted as a filter term quotes");
  assert.equal(readViewState(old({ q: "harbour", archived: "true" }), SEARCH_VIEW).query, "(harbour) archived:all");
  // Values the earlier view did not read change nothing; the route is still rewritten.
  const unread: ReadonlyArray<Record<string, string>> = [{ q: "harbour", mode: "Hybrid" }, { q: "harbour", mode: "bogus", archived: "yes" }, { q: "harbour", project: "" }];
  for (const params of unread) {
    assert.deepEqual(readViewState(old(params), SEARCH_VIEW), { query: "harbour", order: BY_RELEVANCE, migrationError: null });
    assert.equal(isLegacyHash(old(params), SEARCH_VIEW), true);
  }
  // The old text was web-search syntax. It is never rewritten: what the unified language refuses gets the server's diagnostics.
  assert.equal(readViewState(old({ q: "migration -draft", mode: "lexical" }), SEARCH_VIEW).query, "(migration -draft) mode:lexical");
  // R43: a text in which the query language reads a directive is never put into parentheses; the terms stand after it.
  assert.equal(readViewState(old({ q: "mode:lexical needle", project: "p" }), SEARCH_VIEW).query, "mode:lexical needle project:p");
  assert.equal(readViewState(old({ q: "needle", mode: "lexical", project: "p" }), SEARCH_VIEW).query, "(needle) project:p mode:lexical", "the link of the earlier Search: the mode was a parameter");
  assert.equal(readViewState(old({ q: "mode:lexical harbour", mode: "semantic" }), SEARCH_VIEW).query, "mode:lexical harbour mode:semantic", "two directives: the server refuses it");
});

// R44: the old text was web-search syntax and is never run in another meaning silently.
test("J1: a link of the earlier Search that carries a text is told from a route of the query", () => {
  const reviewed = "#/search?q=type%3Atodo&mode=lexical";
  assert.equal(readViewState(reviewed, SEARCH_VIEW).query, "(type:todo) mode:lexical", "shown and run as a query");
  assert.equal(carriesEarlierSearchText(reviewed), true, "its text was words to the earlier Search and is an attribute term now");
  assert.equal(carriesEarlierSearchText("#/search?q=harbour&mode=bogus"), true, "also where no term was added");
  assert.equal(carriesEarlierSearchText("#/search?q=harbour&archived=true"), true);
  assert.equal(carriesEarlierSearchText("#/search?mode=lexical"), false, "no text");
  assert.equal(carriesEarlierSearchText("#/search?q=+&project=ops"), false, "a blank text");
  assert.equal(carriesEarlierSearchText("#/search?q=type%3Atodo"), false, "a route of the query");
  assert.equal(carriesEarlierSearchText(viewHash(readViewState(reviewed, SEARCH_VIEW), SEARCH_VIEW)), false, "the rewritten route says it once");
});

test("J1: an old Search link that cannot be composed runs nothing and says so", () => {
  for (const query of ['"unfinished phrase', "harbour (", "harbour or", "a".repeat(4090)]) {
    const state = readViewState(`#/search?${new URLSearchParams({ q: query, mode: "lexical", project: "ops" })}`, SEARCH_VIEW);
    assert.equal(state.query, query);
    assert.match(state.migrationError ?? "", /legacy URL filters.*No search was run.*Open Search/i);
    assert.throws(() => viewHash(state, SEARCH_VIEW), /migration/i);
  }
  assert.equal(readViewState(`#/search?${new URLSearchParams({ q: '"unfinished phrase' })}`, SEARCH_VIEW).migrationError, null, "a query alone is the server's to judge");
});

test("J1: the other presentation of a view carries the applied query", () => {
  const applied: BrowseState = { query: "type:fact rollback of a failed deploy", order: column("title", "asc"), migrationError: null };
  assert.equal(otherPresentationHash(applied, BROWSE), `#/search?${new URLSearchParams({ q: applied.query })}`);
  assert.equal(otherPresentationHash(readBrowseState("#/inbox", "inbox"), { presentation: "list", preset: "inbox" }), `#/search?${new URLSearchParams({ q: "human-attention:required" })}`,
    "a preset's expression is its query");
  assert.equal(otherPresentationHash({ ...applied, order: BY_RELEVANCE }, SEARCH_VIEW), `#/browse?${new URLSearchParams({ q: applied.query })}`);
  assert.equal(otherPresentationHash({ query: "", order: BY_RELEVANCE, migrationError: null }, SEARCH_VIEW), "#/browse");
  assert.equal(otherPresentationHash({ query: "", order: BY_RELEVANCE, migrationError: null }, BROWSE), "#/search");
  assert.equal(otherPresentationHash({ ...applied, migrationError: "failed migration" }, BROWSE), null, "nothing is applied");
});
