import assert from "node:assert/strict";
import { test } from "node:test";
import {
  appendField, appendFilter, completionEdit, completionRange, conjoinTerms, DIRECTIVE_FIELD, directiveOf, directiveValueRange, directiveValues, hasArchiveSelector, hasConjunct, NO_SUGGESTION, replaceDirective,
  suggestionDetail, suggestionList, toggleConjunct, withDirectivePrefix,
} from "../src/query-edit.ts";

test("legacy scope edits conjoin the entire OR body and encode exact literals", () => {
  assert.equal(appendFilter("type:todo OR type:fact", "tag", 'a b:"\\🐎'), '(type:todo OR type:fact) tag:"a b:\\\"\\\\🐎"');
  assert.equal(appendFilter("", "human-attention", "required"), 'human-attention:"required"');
  assert.equal(appendFilter('tag:"unfinished', "type", "todo"), null);
  assert.equal(appendFilter("type:todo OR", "tag", "example"), null);
  assert.equal(appendFilter('tag:"incomplete', "type", "fact"), null);
  assert.equal(appendFilter("type:todo (", "tag", "example"), null);
  assert.equal(appendFilter("type:todo AND NOT", "tag", "example"), null);
  assert.equal(appendFilter("type:todo OR ()", "tag", "example"), null);
  assert.equal(appendFilter("type:todo OR (type:fact AND)", "tag", "example"), null);
  assert.equal(appendFilter("type:todo OR (tag:)", "status", "actual"), null);
  assert.equal(appendFilter("type:todo OR (modified-at >=)", "archived", "all"), null);
  assert.equal(appendFilter('tag:"paren (quoted)"', "project", "example"), '(tag:"paren (quoted)") project:"example"');
  assert.equal(appendFilter("", "tag", "value\nwith control"), 'tag:"value\\nwith control"');
  assert.equal(appendFilter('field["/n"] >= 3 OR exists["/x"]', "project", "example"), '(field["/n"] >= 3 OR exists["/x"]) project:"example"');
  assert.equal(appendFilter('link:["depends-on","p:i"]', "project", "example"), '(link:["depends-on","p:i"]) project:"example"');
  assert.equal(appendFilter('field["/a]("] = "square [ bracket]"', "project", "example"), '(field["/a]("] = "square [ bracket]") project:"example"');
});

test("completion replaces whole unquoted token but never touches quoted/selected text", () => {
  assert.deepEqual(completionRange("typEXTRA status:actual", 2, 2), { start: 0, end: 8, fragment: "ty" });
  assert.equal(completionRange('tag:"foo bar"', 7, 7), null);
  assert.equal(completionRange("type:todo", 2, 5), null);
  assert.deepEqual(completionRange("type:todo", 2, 2), { start: 0, end: 9, fragment: "ty" });
  assert.equal(completionRange('tag:"closed"', 12, 12), null);
  assert.equal(completionRange('field["/x"]', 8, 8), null);
});

test("completion inserts a separator after operators but never exceeds the query limit", () => {
  assert.deepEqual(completionEdit("type:todo AN", { start: 10, end: 12, fragment: "AN" }, "AND"), { query: "type:todo AND ", caret: 14 });
  assert.deepEqual(completionEdit("ty", { start: 0, end: 2, fragment: "ty" }, "type:"), { query: "type:", caret: 5 });
  assert.deepEqual(completionEdit("type:f", { start: 0, end: 6 }, "type:fact"), { query: "type:fact ", caret: 10 });
  assert.deepEqual(completionEdit("type:f status:actual", { start: 0, end: 6 }, "type:fact"), { query: "type:fact status:actual", caret: 9 });
  assert.deepEqual(completionEdit("(type:f)", { start: 1, end: 7 }, "type:fact"), { query: "(type:fact)", caret: 10 });
  assert.deepEqual(completionEdit("ty fact", { start: 0, end: 2, fragment: "ty" }, "type:"), { query: "type: fact", caret: 5 });
  assert.equal(completionEdit("a".repeat(4091) + " ty", { start: 4092, end: 4094, fragment: "ty" }, "type:"), null);
});

test("a suggestion is preselected only when it continues what is typed of the token", () => {
  /** The list for `query` with the caret at `caret` (its end when omitted). */
  const list = (query: string, suggestions: string[], caret = query.length) => suggestionList(query, completionRange(query, caret, caret)!, suggestions, 20);
  const keys = ['id:"corporate:no-test-pins"', 'id:"ui:test"'];
  assert.deepEqual(list("test", keys), { values: keys, preselected: NO_SUGGESTION }, "plain text: the keys that contain it are offered, none continues it");
  assert.deepEqual(list("test ", ["project:", "id:", "type:"]), { values: ["project:", "id:", "type:"], preselected: NO_SUGGESTION }, "nothing of the next token is typed");
  assert.deepEqual(list("", ["project:", "id:"]), { values: ["project:", "id:"], preselected: NO_SUGGESTION });
  assert.deepEqual(list("ty", ["type:"]), { values: ["type:"], preselected: NO_SUGGESTION });
  assert.deepEqual(list("TY", ["type:"]), { values: ["type:"], preselected: NO_SUGGESTION }, "field names do not hijack Enter");
  assert.deepEqual(list("type", ["type:"]), { values: ["type:"], preselected: NO_SUGGESTION }, "bare words do not hijack Enter");
  assert.deepEqual(list("pro", ["project:", 'id:"project-x:item"']), { values: ["project:", 'id:"project-x:item"'], preselected: NO_SUGGESTION });
  assert.deepEqual(list("x an", ["AND"]), { values: ["AND"], preselected: NO_SUGGESTION });
  // The server offers every value of type, status and importance, whatever is typed of the value.
  assert.deepEqual(list("type:t", ["type:fact", "type:todo"]), { values: ["type:fact", "type:todo"], preselected: 1 }, "the first that continues the token, not the first");
  assert.deepEqual(list("type:x", ["type:fact", "type:todo"]), { values: ["type:fact", "type:todo"], preselected: NO_SUGGESTION }, "no value continues the token");
  assert.deepEqual(list("tag:a", ['tag:"a b"', "tag:c"]), { values: ['tag:"a b"', "tag:c"], preselected: 0 }, "a quoted value continues its unquoted beginning");
  assert.deepEqual(list("type:f", ["type:Fact"]), { values: ["type:Fact"], preselected: 0 }, "texts are compared without case");
  // A field prefix offers its values, not itself; the first value is preselected.
  assert.deepEqual(list("type:", ["type:", "type:fact", "type:todo"]), { values: ["type:fact", "type:todo"], preselected: 0 });
  assert.deepEqual(list("TYPE:", ["type:", "TYPE:fact"]), { values: ["type:", "TYPE:fact"], preselected: 1 }, "the same prefix in another case is not a continuation");
  // A token that already is a suggested term is applied as typed, also when a longer term is offered beside it.
  assert.deepEqual(list("type:fact", ["type:fact", "type:factoid"]), { values: ["type:fact", "type:factoid"], preselected: NO_SUGGESTION });
  assert.deepEqual(list("type:fact status:actual", ["type:fact", "type:factoid"], 9), { values: ["type:factoid"], preselected: NO_SUGGESTION }, "also when inserting it would change nothing");
  assert.deepEqual(list("x and", ["AND"]), { values: ["AND"], preselected: NO_SUGGESTION }, "keywords ignore case");
  assert.deepEqual(list("type:fact", ["type:Fact"]), { values: ["type:Fact"], preselected: NO_SUGGESTION }, "a suggestion that differs only in case adds nothing");
  assert.deepEqual(list('tag:a/b', ['tag:"a/b"', 'tag:"a/b/c"']), { values: ['tag:"a/b"', 'tag:"a/b/c"'], preselected: NO_SUGGESTION }, "a quoted suggestion is the token it quotes");
  // The caret inside a token: an insertion replaces the whole token, so none is made unasked.
  assert.deepEqual(list("typEXTRA", ["type:"], 2), { values: ["type:"], preselected: NO_SUGGESTION });
  assert.deepEqual(list("type:todo", ["type:"], 2), { values: ["type:"], preselected: NO_SUGGESTION }, "Enter does not take the value from a term");
  assert.deepEqual(list("tag:foo", ["tag:", "tag:alpha"], 4), { values: ["tag:", "tag:alpha"], preselected: NO_SUGGESTION });
  assert.deepEqual(list("type:fact", ["type:fact", "type:factoid"], 7), { values: ["type:fact", "type:factoid"], preselected: NO_SUGGESTION });
  // Suggestions that cannot be inserted are not listed, and the list is bounded.
  assert.deepEqual(suggestionList("a".repeat(4091) + " ty", { start: 4092, end: 4094, fragment: "ty" }, ["type:", "tag:"], 20), { values: ["tag:"], preselected: NO_SUGGESTION }, "past the query limit");
  assert.deepEqual(suggestionList("t", { start: 0, end: 1, fragment: "t" }, ["type:", "tag:", "tags:"], 2), { values: ["type:", "tag:"], preselected: NO_SUGGESTION });
});

test("filter shortcuts toggle a top-level conjunct and append field prefixes to the draft", () => {
  assert.equal(toggleConjunct("", "archived:true"), "archived:true");
  assert.equal(toggleConjunct("type:todo", "archived:true"), "type:todo archived:true");
  assert.equal(toggleConjunct("type:todo OR type:fact", "archived:true"), "(type:todo OR type:fact) archived:true");
  assert.equal(toggleConjunct("type:todo AND archived:true", "archived:true"), "type:todo");
  assert.equal(toggleConjunct('archived:true AND tag:"a b"', "archived:true"), 'tag:"a b"');
  assert.equal(toggleConjunct("type:todo (", "archived:true"), null, "an incomplete draft is not edited");
  assert.equal(hasConjunct("human-attention:required", "human-attention:required"), true);
  assert.equal(hasConjunct("type:todo human-attention:required", "human-attention:required"), true);
  assert.equal(hasConjunct("type:todo OR human-attention:required", "human-attention:required"), false, "a disjunct is not a filter");
  assert.equal(hasConjunct("NOT human-attention:required", "human-attention:required"), false);
  assert.equal(hasConjunct("- human-attention:required", "human-attention:required"), false, "unary minus negates");
  assert.equal(hasConjunct("type:todo -archived:true", "archived:true"), false);
  assert.equal(toggleConjunct("- archived:true", "archived:true"), "- archived:true archived:true", "a negated filter is not removed as a positive one");
  assert.equal(toggleConjunct("archived:true - tag:x", "archived:true"), "- tag:x", "a minus negates only the term after it");
  assert.equal(hasConjunct('tag:"human-attention:required"', "human-attention:required"), false);
  assert.equal(hasConjunct("(type:todo human-attention:required)", "human-attention:required"), false);
  assert.equal(appendField("", "type"), "type:");
  assert.equal(appendField("project:a  ", "tag"), "project:a tag:");
  assert.equal(appendField("(", "tag"), "(tag:");
  assert.equal(appendField("a".repeat(4092), "tag"), null);
});

// Specification R43 (docs/drafts/20261204-2350-haystack-find-spec.md), as ruled after the review of this unit: an edit
// never moves or removes the directive and never changes other text of the query for its sake.
test("J1: a conjoining edit of a query that holds a directive appends its term after the query, one space between, and changes nothing before it", () => {
  // A query the language accepts that holds a directive has no top-level OR: nothing needs parentheses.
  const held: readonly string[] = [
    "deploy mode:lexical", "MODE:Hybrid a AND b", "mode:lexical", "(type:fact OR type:decision) deploy mode:semantic", "a AND mode:lexical AND b", "mode:lexical AND a",
    'exists["/a"]\tmode:hybrid\r\ndeploy', "deploy mode:lexical ",
    // An AND that is a tag's value, and a tag's value that ends with a character the lexer does not separate at.
    "tag: AND mode:lexical deploy", "tag:x\u00a0 mode:semantic",
    // Drafts the server refuses (D2, D3): they are refused before and after the edit.
    "mode:lexical a OR b", "mode:lexical a OR(b)", "NOT mode:lexical deploy", "mode:lexical deploy mode:hybrid", "a OR mode:lexical",
  ];
  for (const query of held) {
    assert.equal(appendFilter(query, "project", "x"), `${query} project:"x"`, `appendFilter: ${JSON.stringify(query)}`);
    assert.equal(toggleConjunct(query, "archived:true"), `${query} archived:true`, `toggleConjunct: ${JSON.stringify(query)}`);
  }
  assert.equal(appendFilter("tag: AND mode:lexical deploy", "archived", "all"), 'tag: AND mode:lexical deploy archived:"all"', "the AND that is the tag's value stays");
  assert.equal(appendFilter("tag:x\u00a0 mode:semantic", "project", "x"), 'tag:x\u00a0 mode:semantic project:"x"', "the tag's value keeps its last character");
  assert.equal(appendFilter(`${"a".repeat(4080)} mode:lexical`, "project", "x"), null, "past the query limit");
  assert.equal(appendFilter('mode:lexical tag:"unfinished', "project", "x"), null, "an incomplete draft is not edited");
  // A toggle is found and taken out as in any query.
  assert.equal(hasConjunct("deploy mode:lexical archived:true", "archived:true"), true);
  assert.equal(toggleConjunct("deploy mode:lexical archived:true", "archived:true"), "deploy mode:lexical");
});

// R43 holds for every edit that conjoins, also for the terms an old Search link becomes (browse-state `readSearchState`).
test("J1: terms conjoined with a body that holds a directive stand after the body, nothing in parentheses; a body without one is conjoined whole, in parentheses", () => {
  assert.equal(conjoinTerms("mode:lexical needle", ["project:p"]), "mode:lexical needle project:p");
  assert.equal(conjoinTerms("needle MODE:Hybrid", ["project:p", "archived:all"]), "needle MODE:Hybrid project:p archived:all");
  assert.equal(conjoinTerms("mode:lexical needle ", ["project:p"]), "mode:lexical needle  project:p", "the body as it is, one space after it");
  assert.equal(conjoinTerms("needle", ["project:p", "mode:lexical"]), "(needle) project:p mode:lexical");
  assert.equal(conjoinTerms("a OR b", ["project:p"]), "(a OR b) project:p");
  // What only looks like a directive is none: the body is conjoined whole.
  for (const body of ["(a)mode:lexical", "tag:mode:lexical", '"mode:lexical" needle', "(needle mode:lexical)", `tag:x${"\u00a0"}mode:lexical`]) assert.equal(conjoinTerms(body, ["project:p"]), `(${body}) project:p`, body);
  // Bodies the server refuses with their directive (D2, D3) are refused before and after.
  assert.equal(conjoinTerms("a OR mode:lexical", ["project:p"]), "a OR mode:lexical project:p");
  assert.equal(conjoinTerms("mode:lexical needle", ["mode:semantic"]), "mode:lexical needle mode:semantic");
  assert.equal(conjoinTerms(`${"a".repeat(4080)} mode:lexical`, ["project:p"]), null, "past the query limit");
  assert.equal(conjoinTerms('mode:lexical "unfinished', ["project:p"]), null, "an incomplete body is not composed");
});

test("J1: a query without a directive is edited as before: what only looks like one is no directive", () => {
  assert.equal(appendFilter("tag:x\u00a0mode:lexical", "project", "x"), '(tag:x\u00a0mode:lexical) project:"x"', "one tag value to the server");
  assert.equal(appendFilter('"mode:lexical" deploy', "project", "x"), '("mode:lexical" deploy) project:"x"', "a phrase");
  assert.equal(appendFilter("tag:mode:lexical", "project", "x"), '(tag:mode:lexical) project:"x"', "a tag's value");
  assert.equal(appendFilter("(deploy mode:lexical)", "project", "x"), '((deploy mode:lexical)) project:"x"', "not at the top level: the server refuses it before and after");
  assert.equal(toggleConjunct("a OR mode:fast", "archived:true"), "(a OR mode:fast) archived:true");
  assert.equal(toggleConjunct("type:todo OR type:fact", "archived:true"), "(type:todo OR type:fact) archived:true");
});

test("J1: the mode: inserter adds mode: to a draft without a directive, and selects the value of the one a draft holds", () => {
  assert.equal(appendField("type:fact", DIRECTIVE_FIELD), "type:fact mode:");
  assert.equal(directiveValueRange("type:fact"), null);
  assert.deepEqual(directiveValueRange("deploy MODE:Hybrid"), { start: 12, end: 18 }, "nothing is inserted: the value is selected");
  assert.deepEqual(directiveValueRange("mode:lexical deploy"), { start: 5, end: 12 });
  assert.equal(directiveValueRange('"mode:lexical" deploy'), null);
});

/** The server refuses the query: the dashboard does not look for a directive in it. */
const REFUSED = Symbol("refused");
/**
 * A copy of the table of R43 of the specification (docs/drafts/20261204-2350-haystack-find-spec.md), which the server's
 * language suite copies too (case L5 of haystack/server/src/test/scala/haystack/query/FindLanguageTest.scala): no file
 * is in the sources of both checks. For a query the unified language accepts, the text of the one top-level term that
 * is its directive (null: it has none).
 */
const DIRECTIVE_TERMS: ReadonlyArray<readonly [string, string | null | typeof REFUSED]> = [
  ["mode:lexical deploy", "mode:lexical"],
  ["deploy MODE:Hybrid", "MODE:Hybrid"],
  ["(type:fact OR type:decision) deploy mode:semantic", "mode:semantic"],
  ["deploy mode:fast", REFUSED],
  ["mode: lexical deploy", REFUSED],
  ['mode:"lexical" deploy', REFUSED],
  ["(deploy mode:lexical)", REFUSED],
  ["NOT mode:lexical deploy", REFUSED],
  ["-mode:lexical deploy", REFUSED],
  ["type:fact OR mode:lexical deploy", REFUSED],
  ["mode:lexical a OR b", REFUSED],
  ["mode:semantic(deploy)", REFUSED],
  ["(a)mode:lexical", REFUSED],
  ['"x"mode:lexical', REFUSED],
  ["mode:lexical deploy mode:hybrid", REFUSED],
  ['"mode:lexical" deploy', null],
  ["mode deploy", null],
  ['tag:"mode:lexical"', null],
  ["tag:mode:lexical", null],
  ["tag:x\u00a0mode:lexical", null],
  ["tag: mode:lexical", REFUSED],
  ['field["/x"] = mode:lexical', REFUSED],
];

test("J1: in a query the unified language accepts, the directive is the one top-level term mode:<value> (the table of R43)", () => {
  for (const [query, term] of DIRECTIVE_TERMS) {
    if (term === REFUSED) continue;
    const found = directiveOf(query);
    assert.equal(found === null ? null : query.slice(found.start, found.end), term, query);
  }
  assert.deepEqual(directiveOf("mode:lexical deploy"), { mode: "lexical", start: 0, end: 12 });
  assert.deepEqual(directiveOf("deploy MODE:Hybrid"), { mode: "hybrid", start: 7, end: 18 });
  assert.deepEqual(directiveOf('exists["/a"]\tmode:semantic\ndeploy'), { mode: "semantic", start: 13, end: 26 }, "tabs and line breaks separate");
  assert.equal(directiveOf(""), null);
});

test("J1: the directive's value is rewritten in place, the rest of the query as typed", () => {
  const rewrite = (query: string) => replaceDirective(query, directiveOf(query)!, "lexical");
  assert.equal(rewrite("mode:semantic rollback of a failed deploy"), "mode:lexical rollback of a failed deploy");
  assert.equal(rewrite("deploy  MODE:Hybrid\t(a OR b)"), "deploy  MODE:lexical\t(a OR b)");
  assert.equal(rewrite('tag:"mode:semantic" mode:semantic'), 'tag:"mode:semantic" mode:lexical');
  assert.equal(rewrite(`${"a".repeat(4082)} mode:semantic`), `${"a".repeat(4082)} mode:lexical`);
  assert.equal(rewrite(`${"a".repeat(4084)} mode:hybrid`), null, "past the query limit");
});

test("J1: the dashboard completes mode: and its three values itself", () => {
  // A token that begins with mode: gets matching values in the spelling of the name as typed; the server is not asked.
  assert.deepEqual(directiveValues("mode:"), ["mode:hybrid", "mode:lexical", "mode:semantic"]);
  assert.deepEqual(directiveValues("MODE:se"), ["MODE:semantic"]);
  assert.deepEqual(directiveValues("mode:fast"), []);
  for (const fragment of ["", "m", "mode", "model:", "type:", "xmode:"]) assert.equal(directiveValues(fragment), null, fragment);
  // Empty token or prefix of mode: adds mode: to the server's suggestions, after its field names and keywords.
  assert.deepEqual(withDirectivePrefix("m", ["modified-by:", "modified-at"]), ["modified-by:", "modified-at", "mode:"]);
  assert.deepEqual(withDirectivePrefix("MO", ["modified-by:", "modified-at", 'id:"p:mo"']), ["modified-by:", "modified-at", "mode:", 'id:"p:mo"']);
  assert.deepEqual(withDirectivePrefix("mode", ['id:"p:mode-notes"']), ["mode:", 'id:"p:mode-notes"']);
  assert.deepEqual(withDirectivePrefix("", ["project:", "id:"]), ["project:", "id:", "mode:"]);
  assert.deepEqual(withDirectivePrefix("mx", []), []);
  assert.deepEqual(withDirectivePrefix("type:m", ["type:memo"]), ["type:memo"]);
  // Bare field prefix does not hijack Enter; committed mode: values preselect the first match.
  const list = (query: string, suggestions: string[]) => suggestionList(query, completionRange(query, query.length, query.length)!, suggestions, 20);
  assert.deepEqual(list("type:fact mode", withDirectivePrefix("mode", ['id:"p:mode-notes"'])), { values: ["mode:", 'id:"p:mode-notes"'], preselected: NO_SUGGESTION });
  assert.deepEqual(list("type:fact mode:", directiveValues("mode:")!), { values: ["mode:hybrid", "mode:lexical", "mode:semantic"], preselected: 0 });
  assert.deepEqual(list("mode:s", directiveValues("mode:s")!), { values: ["mode:semantic"], preselected: 0 });
  assert.deepEqual(list("mode:fast", directiveValues("mode:fast")!).preselected, NO_SUGGESTION);
  assert.deepEqual(list("mode:lexical", directiveValues("mode:lexical")!).preselected, NO_SUGGESTION, "a complete directive is applied as typed");
  assert.deepEqual(completionEdit("type:fact mode:", { start: 10, end: 15 }, "mode:hybrid"), { query: "type:fact mode:hybrid ", caret: 22 });
  assert.equal(suggestionDetail("mode:hybrid"), "words and meaning (default)");
  assert.equal(suggestionDetail("MODE:lexical"), "every word must occur");
  assert.equal(suggestionDetail("mode:semantic"), "nearest in meaning");
  for (const suggestion of ["mode:", "type:fact", 'tag:"mode:hybrid"']) assert.equal(suggestionDetail(suggestion), null, suggestion);
});

// The server's lexer separates terms at space, tab, line feed and carriage return only: a no-break space is part of a term.
const NBSP = "\u00a0";
const LEXER_SPACE = /[ \t\n\r]/;
const DIRECTIVE_TERM = /^mode:(lexical|semantic|hybrid)$/i;

test("a term ends where the server's lexer ends it: a shortcut turned off leaves the other text as it was and one directive", () => {
  const query = `tag:x${NBSP}mode:hybrid mode:lexical archived:true`;
  assert.equal(hasConjunct(query, "archived:true"), true);
  const off = toggleConjunct(query, "archived:true");
  assert.equal(off, `tag:x${NBSP}mode:hybrid mode:lexical`, "the tag keeps its value, and nothing in it becomes a term");
  assert.equal(`tag:x${NBSP}mode:hybrid mode:lexical`.split(LEXER_SPACE).filter((term) => DIRECTIVE_TERM.test(term)).length, 1);
  assert.deepEqual(directiveOf(`tag:x${NBSP}mode:hybrid mode:lexical`), { mode: "lexical", start: 18, end: 30 });
  assert.equal(hasConjunct(`tag:x${NBSP}archived:true`, "archived:true"), false, "what stands after a no-break space is no term of its own");
});

// The server's lexer ends a word at fourteen characters (haystack/server/src/main/scala/haystack/query/Parser.scala,
// `Lexer.lex`, `wordEnd`): the four separators and `(` `)` `"` `[` `]` `,` `=` `<` `>` `!`. Its parser takes a word token
// that is AND, OR or NOT, without case, for the operator wherever it stands (`keyword`).
test("an operator written directly before or after a parenthesis, a string or a bracket is the operator: a filter is conjoined with the whole query", () => {
  // `a OR(b)` is a, OR, (b) to the server: without parentheses the filter would join the right-hand branch only.
  assert.equal(toggleConjunct("a OR(b)", "archived:true"), "(a OR(b)) archived:true");
  assert.equal(toggleConjunct("(a)OR b", "archived:true"), "((a)OR b) archived:true");
  assert.equal(toggleConjunct("(a)OR(b)", "archived:true"), "((a)OR(b)) archived:true");
  assert.equal(toggleConjunct('"a"OR b', "archived:true"), '("a"OR b) archived:true');
  assert.equal(toggleConjunct('a OR"b"', "archived:true"), '(a OR"b") archived:true');
  assert.equal(toggleConjunct('exists["/x"]OR b', "archived:true"), '(exists["/x"]OR b) archived:true');
  assert.equal(toggleConjunct('tag:"a b"or type:fact', "archived:true"), '(tag:"a b"or type:fact) archived:true', "without case");
  // A term of one branch is no filter of the query.
  assert.equal(hasConjunct("a OR(b) archived:true", "archived:true"), false);
  assert.equal(hasConjunct('"a"OR b archived:true', "archived:true"), false);
  // `AND(deploy)`: the AND is the operator that joined the filter, and goes with it.
  assert.equal(toggleConjunct("archived:true AND(deploy)", "archived:true"), "(deploy)");
  assert.equal(toggleConjunct("(deploy)AND archived:true", "archived:true"), "(deploy)");
  assert.equal(toggleConjunct('"deploy"AND archived:true', "archived:true"), '"deploy"');
  // `"p"NOT archived:true`: the filter is negated, so the shortcut is off and does not take it out.
  assert.equal(hasConjunct('"p"NOT archived:true', "archived:true"), false);
  assert.equal(toggleConjunct('"p"NOT archived:true', "archived:true"), '"p"NOT archived:true archived:true');
  assert.equal(hasConjunct("NOT(x) archived:true", "archived:true"), true, "the NOT negates the group, not the filter after it");
  // A group is a term of its own: what stands directly before or after it is another one.
  assert.equal(hasConjunct("archived:true(deploy)", "archived:true"), true);
  assert.equal(toggleConjunct("archived:true(deploy)", "archived:true"), "(deploy)");
  assert.equal(hasConjunct("(deploy)archived:true", "archived:true"), true);
  assert.equal(hasConjunct("-(deploy)archived:true", "archived:true"), true, "the minus negates the group");
});

test("a word ends at each character at which the server's lexer ends it: an operator directly before one is the operator", () => {
  /** A draft with OR directly before `end`, completed so that the structural gate lets it through. */
  const drafts: ReadonlyArray<readonly [string, string]> = [
    ["(", "a OR(b)"], ['"', 'a OR"b"'], ["[", 'a OR["b"]'], [",", "a OR,b"], ["=", "a OR=b"], ["<", "a OR<b"], [">", "a OR>b"], ["!", "a OR!b"],
    [" ", "a OR b"], ["\t", "a OR\tb"], ["\n", "a OR\nb"], ["\r", "a OR\rb"],
  ];
  for (const [end, draft] of drafts) assert.equal(toggleConjunct(draft, "archived:true"), `(${draft}) archived:true`, `a word ends at ${JSON.stringify(end)}`);
  // `)` and `]` end a word too, but no draft that has a top-level word directly before one is balanced: the gate refuses it.
  for (const draft of ["a OR)b", "a OR]b"]) assert.equal(toggleConjunct(draft, "archived:true"), null, draft);
  // At any other character the word goes on: `OR-b`, `OR:b`, `OR.b` and `OR` with a no-break space are words of text.
  for (const draft of ["a OR-b", "a OR:b", "a OR.b", `a OR${NBSP}b`, "a ORb", "a ORDER b"]) assert.equal(toggleConjunct(draft, "archived:true"), `${draft} archived:true`, draft);
  // An OR inside a string or a group is no operator of the top level.
  for (const draft of ['"a OR(b)" c', "(a OR b) c", 'tag:"x OR y" c', '"a \\" OR(" c']) assert.equal(toggleConjunct(draft, "archived:true"), `${draft} archived:true`, draft);
});

test("what the server reads as one term stays one term to the edits: a shortcut turned off leaves it as typed", () => {
  const kept = 'tag:"a b" field["/n"]>=3 modified-at>="2026-10-01T00:00:00Z" link:["depends-on", "p:i"] -draft -"old text" id:"p:i"';
  assert.equal(toggleConjunct(`${kept} archived:true`, "archived:true"), kept);
  assert.equal(toggleConjunct(`archived:true AND ${kept}`, "archived:true"), kept);
  assert.equal(hasConjunct('tag:"archived:true"', "archived:true"), false);
  assert.equal(hasConjunct('modified-by:"a b" archived:true', 'modified-by:"a b"'), true, "a term with a quoted value is one term");
  assert.equal(toggleConjunct('modified-by:"a b" archived:true', 'modified-by:"a b"'), "archived:true");
  // An operator and its group are two terms, written as they were: no space appears where there was none.
  assert.equal(toggleConjunct("a NOT(b) archived:true", "archived:true"), "a NOT(b)");
  assert.equal(toggleConjunct("a -(b) archived:true", "archived:true"), "a -(b)");
});

test("a shortcut turned off removes its term and one separator beside it: every other term keeps the separator it had, and none appears where there was none", () => {
  const off = (query: string) => toggleConjunct(query, "archived:true");
  // The white space between the other terms stays as typed.
  assert.equal(off("a\t\tb  archived:true"), "a\t\tb", "the last term goes with the separator before it");
  assert.equal(off("archived:true   a  b"), "a  b", "the first term goes with the separator after it");
  assert.equal(off("a  archived:true\tb"), "a  b", "between two terms the separator after it goes, the one before it stays");
  assert.equal(off("a\narchived:true\nb"), "a\nb");
  assert.equal(off("a  AND archived:true  b"), "a  b", "with the AND that joined it");
  assert.equal(off("archived:true AND  a"), "a");
  // Beside a group the term has a separator on one side only: it stays between the two neighbours, as the one of them had it.
  assert.equal(off("(a)archived:true b"), "(a) b");
  assert.equal(off("a archived:true(b)"), "a (b)");
  assert.equal(off("(a)archived:true(b)"), "(a)(b)", "none on either side: none after");
  // So a directive stays the directive: separated on both sides as it was.
  assert.equal(off("(a)archived:true mode:lexical"), "(a) mode:lexical");
  assert.deepEqual(directiveOf("(a) mode:lexical"), { mode: "lexical", start: 4, end: 16 });
  assert.equal(off("mode:lexical archived:true(a)"), "mode:lexical (a)");
  // White space before the first term and after the last one separates nothing and stays.
  assert.equal(off("  a archived:true  "), "  a  ");
  assert.equal(off(" archived:true "), "  ");
});

// D7: the server refuses a mode: token that touches another token. An edit of another term leaves it touching.
test("J1: a mode: token beside a parenthesis or a string stays no directive when a shortcut is turned on or off", () => {
  for (const held of ["(a)mode:lexical", "mode:lexical(a)", '"a"mode:lexical']) {
    const on = toggleConjunct(held, "archived:true");
    assert.equal(on, `${held} archived:true`, held);
    assert.equal(toggleConjunct(`${held} archived:true`, "archived:true"), held, `off after it: ${held}`);
    assert.equal(toggleConjunct(`archived:true ${held}`, "archived:true"), held, `off before it: ${held}`);
    assert.equal(toggleConjunct(`b ${held} archived:true c`, "archived:true"), `b ${held} c`, `off between: ${held}`);
    for (const query of [held, `${held} archived:true`, `b ${held} c`]) assert.equal(directiveOf(query), null, query);
  }
});

// What the dashboard takes for the directive is what it took before the edits read tokens, also in a draft that no edit
// touches because its parentheses and brackets do not match: the mode: inserter selects the value of the directive there.
test("J1: in a draft whose parentheses and brackets do not match the directive is found where as many were closed as opened, of either kind", () => {
  const found: ReadonlyArray<readonly [string, { start: number; end: number }]> = [
    ["(a] mode:lexical", { start: 9, end: 16 }], ["[a) mode:lexical", { start: 9, end: 16 }], ["a)( mode:lexical", { start: 9, end: 16 }], [")( mode:lexical", { start: 8, end: 15 }],
    ["mode:lexical (a", { start: 5, end: 12 }], ["mode:lexical a)", { start: 5, end: 12 }], ["(a] MODE:Semantic b", { start: 9, end: 17 }],
  ];
  for (const [draft, value] of found) assert.deepEqual(directiveValueRange(draft), value, draft);
  assert.deepEqual(directiveOf("(a] mode:lexical"), { mode: "lexical", start: 4, end: 16 });
  // After more closed than opened, or inside one that is open, the token is not at the top level.
  for (const draft of ["a) mode:lexical", "a] mode:lexical", ") mode:lexical", "a ] mode:hybrid b", "(a mode:lexical", "[a mode:lexical", "( mode:lexical", "(a)) (mode:lexical", '"a mode:lexical'])
    assert.equal(directiveValueRange(draft), null, draft);
});

test("a minus negates the term after it wherever it stands, as to the server's parser: written directly after a string or a bracket it begins a term", () => {
  assert.equal(hasConjunct('"x"- archived:true', "archived:true"), false, "negated");
  assert.equal(toggleConjunct('"x"- archived:true', "archived:true"), '"x"- archived:true archived:true');
  assert.equal(hasConjunct('exists["/a"]- archived:true', "archived:true"), false);
  assert.equal(hasConjunct("-- archived:true", "archived:true"), false);
  assert.equal(toggleConjunct("-- archived:true", "archived:true"), "-- archived:true archived:true");
  assert.equal(toggleConjunct('archived:true "x"-y', "archived:true"), '"x"-y', "two terms, as they were written");
  // Inside a word a minus is a character of it, and after a comparison it is the sign of a number: no term begins there.
  assert.equal(toggleConjunct("a-b archived:true", "archived:true"), "a-b");
  assert.equal(toggleConjunct('field["/n"]>=-3 archived:true', "archived:true"), 'field["/n"]>=-3');
  assert.equal(hasConjunct("type:todo -archived:true", "archived:true"), false);
});

test("a name written without its value takes the word or string after it, as the server's parser does: that value is no term, no operator and no filter", () => {
  // `tag: archived:true` is a tag with the value "archived:true" to the server.
  assert.equal(hasConjunct("tag: archived:true", "archived:true"), false);
  assert.equal(toggleConjunct("tag: archived:true", "archived:true"), "tag: archived:true archived:true");
  assert.equal(toggleConjunct("tag: AND archived:true", "archived:true"), "tag: AND", "the AND is the tag's value and stays with it");
  assert.equal(toggleConjunct("tag: OR x", "archived:true"), "tag: OR x archived:true", "no disjunction: nothing needs parentheses");
  assert.equal(hasConjunct("tag: NOT archived:true", "archived:true"), true, "the NOT is the tag's value and negates nothing");
  assert.equal(toggleConjunct('type:\t"a b" archived:true', "archived:true"), 'type:\t"a b"', "the term keeps the white space before its value");
  // The value takes no value itself: what follows it is the next term.
  assert.equal(hasConjunct("tag: type: archived:true", "archived:true"), true);
  assert.equal(toggleConjunct("tag: OR(x)", "archived:true"), "tag: OR(x) archived:true");
  assert.equal(toggleConjunct('tag: "v"OR x', "archived:true"), '(tag: "v"OR x) archived:true', "after the value an operator is an operator");
  // Only a word or a string is a value: a group, a negation or nothing leaves the name without one, as before.
  assert.equal(hasConjunct("archived:true tag: (x)", "archived:true"), true);
  assert.equal(toggleConjunct("tag: -x archived:true", "archived:true"), "tag: -x");
  // In the unified language a mode: token is never a value (the server refuses `tag: mode:lexical`): it stays the directive's term.
  assert.deepEqual(directiveOf("tag: mode:lexical"), { mode: "lexical", start: 5, end: 17 });
  assert.equal(appendFilter("deploy tag: mode:lexical", "project", "x"), 'deploy tag: mode:lexical project:"x"');
});

test("J1: a mode: token is the directive only between the lexer's white space or the ends of the query (D7): beside a parenthesis or a string it is none", () => {
  // The server refuses these three with "mode directive must be separated from other terms by spaces".
  for (const query of ["(a)mode:lexical", "mode:lexical(a)", '"a"mode:lexical']) {
    assert.equal(directiveOf(query), null, query);
    assert.equal(directiveValueRange(query), null, query);
    assert.equal(appendFilter(query, "project", "x"), `(${query}) project:"x"`, `no directive is held: ${query}`);
  }
  for (const query of ['mode:lexical"a"', 'exists["/a"]mode:lexical', 'mode:lexical["/a"]', "mode:lexical,", "mode:lexical=", "a OR(b)mode:hybrid"]) assert.equal(directiveOf(query), null, query);
  // Separated by the lexer's white space it is the directive, whatever stands beyond the space.
  assert.deepEqual(directiveOf("(a) mode:lexical (b)"), { mode: "lexical", start: 4, end: 16 });
  assert.deepEqual(directiveOf('"a"\tmode:hybrid\n"b"'), { mode: "hybrid", start: 4, end: 15 });
  assert.deepEqual(directiveOf("(a)mode:lexical b mode:hybrid"), { mode: "hybrid", start: 18, end: 29 }, "the token beside the parenthesis is none");
});

// The server leaves archived records out unless the expression holds an archive selector (Query.hasArchiveSelector,
// haystack/server/src/main/scala/haystack/query/Model.scala): an archived: predicate or status:archived, anywhere.
test("an archive selector is what the server reads as one: an archived: predicate or status:archived at any depth, not the text archived: in a string or in another term's value", () => {
  const selects: readonly string[] = [
    "archived:true", "archived:false", "ARCHIVED:all", "type:fact archived:all", "-archived:true", "NOT archived:true", "(deploy OR archived:all)", "a OR(-archived:true)",
    '"x"archived:true', "archived:true(deploy)", 'archived:"all"', "archived: all", 'archived:\t"true"',
    "status:archived", "STATUS:archived", "deploy status:archived", "NOT status:archived", "(a OR (b status:archived))", 'status:"archived"', "status: archived", 'status:\n"archived"',
    'status:"\\u0061rchived"',
  ];
  for (const query of selects) assert.equal(hasArchiveSelector(query), true, query);
  const applies: readonly string[] = [
    "", " ", "deploy", "archived", "archived true", "status archived", "type:fact",
    // The text in a string, and in the value of another term.
    '"archived: yes"', '"archived:true"', 'tag:"archived:true"', `tag:x${NBSP}archived:true`, "tag:archived:true", "tag: archived:true", 'project: "status:archived"', "type: status:archived",
    "tag: status: archived", 'tag:"status:archived"',
    // Another status, and a value that only contains the word: the status is compared exactly.
    "status:actual", "status:Archived", "status:archived2", 'status:"archived "', "status:archived-old", "status:archived:x", `status:archived${NBSP}`, "xstatus:archived", "my-archived-notes",
  ];
  for (const query of applies) assert.equal(hasArchiveSelector(query), false, JSON.stringify(query));
});

test("the value of a term ends at each character at which the server's lexer ends a word, also inside parentheses and brackets", () => {
  // All fourteen characters of the lexer's `wordEnd`: before each of them `status:archived` is that term.
  for (const end of [" ", "\t", "\n", "\r", "(", ")", '"', "[", "]", ",", "=", "<", ">", "!"]) assert.equal(hasArchiveSelector(`(status:archived${end}`), true, JSON.stringify(end));
  for (const end of ["-", ":", ".", "/", NBSP, "x"]) assert.equal(hasArchiveSelector(`(status:archived${end}`), false, JSON.stringify(end));
});

test("the token being completed ends where the server's lexer ends it: the directive is not completed inside a tag's value", () => {
  const query = `tag:x${NBSP}mode:s`;
  const range = completionRange(query, query.length, query.length);
  assert.deepEqual(range, { start: 0, end: query.length, fragment: query });
  assert.equal(directiveValues(query), null, "the token is a tag's value: the server is asked about it");
  assert.deepEqual(completionRange(`deploy tag:x${NBSP}mode:s)`, 12, 12), { start: 7, end: 19, fragment: "tag:x" }, "the whole token, to the parenthesis");
  assert.deepEqual(completionEdit(`ty${NBSP}x`, { start: 0, end: 2 }, "type:fact"), { query: `type:fact ${NBSP}x`, caret: 10 }, "a no-break space after the insertion separates nothing: a space is added");
  assert.deepEqual(completionEdit("ty\tx", { start: 0, end: 2 }, "type:fact"), { query: "type:fact\tx", caret: 9 }, "the lexer's white space separates");
});

test("a no-break space stays inside its term through every conjoining edit", () => {
  const cases: ReadonlyArray<{ query: string; term: string }> = [
    { query: `tag:x${NBSP}y`, term: `tag:x${NBSP}y` },
    { query: `deploy tag:x${NBSP}y`, term: `tag:x${NBSP}y` },
    { query: `tag:x${NBSP}y OR deploy`, term: `tag:x${NBSP}y` },
    { query: `tag:x${NBSP}y mode:lexical`, term: `tag:x${NBSP}y` },
    { query: `deploy tag:x${NBSP}`, term: `tag:x${NBSP}` },
    { query: `${NBSP}x deploy`, term: `${NBSP}x` },
  ];
  const kept = (edited: string | null, query: string, edit: string) => {
    if (edited === null) throw new Error(`${edit} refused ${JSON.stringify(query)}`);
    assert.ok(edited.includes(query), `${edit} of ${JSON.stringify(query)} keeps its text: ${JSON.stringify(edited)}`);
    return edited;
  };
  for (const { query, term } of cases) {
    kept(appendFilter(query, "project", "p"), query, "appendFilter");
    kept(conjoinTerms(query, ["archived:all"]), query, "conjoinTerms");
    assert.equal(appendField(query, "type"), `${query} type:`);
    const on = kept(toggleConjunct(query, "archived:true"), query, "toggleConjunct on");
    const off = toggleConjunct(on, "archived:true");
    assert.ok(off !== null && off.split(LEXER_SPACE).some((part) => part === term || part === `(${term}` || part === `${term})`), `toggleConjunct off of ${JSON.stringify(on)} keeps ${JSON.stringify(term)}: ${JSON.stringify(off)}`);
  }
});

test("the structural gate judges white space as the server's lexer does: a no-break space belongs to a term and leaves nothing unfinished", () => {
  // `tag:` followed by a no-break space is a tag with that value to the server (one word token), not a term without its value.
  assert.equal(toggleConjunct(`tag:${NBSP}`, "archived:true"), `tag:${NBSP} archived:true`);
  assert.equal(appendFilter(`tag:${NBSP}`, "project", "p"), `(tag:${NBSP}) project:"p"`);
  assert.equal(conjoinTerms(`tag:${NBSP}`, ["archived:all"]), `(tag:${NBSP}) archived:all`);
  assert.equal(hasConjunct(`archived:true tag:${NBSP}`, "archived:true"), true);
  assert.equal(toggleConjunct(`deploy OR${NBSP}`, "archived:true"), `deploy OR${NBSP} archived:true`, "a word that only begins like an operator");
  // Inside parentheses and brackets too: what the lexer does not separate at is part of a word.
  assert.equal(appendFilter(`(a OR${NBSP})`, "project", "p"), `((a OR${NBSP})) project:"p"`);
  assert.equal(appendFilter(`(${NBSP}AND a)`, "project", "p"), `((${NBSP}AND a)) project:"p"`);
  assert.equal(appendFilter(`(a${NBSP}-)`, "project", "p"), `((a${NBSP}-)) project:"p"`);
  assert.equal(appendFilter(`(tag:${NBSP})`, "project", "p"), `((tag:${NBSP})) project:"p"`);
  // The lexer's four separators leave such a draft unfinished, as before.
  for (const space of [" ", "\t", "\n", "\r"]) {
    assert.equal(toggleConjunct(`tag:${space}`, "archived:true"), null, JSON.stringify(space));
    assert.equal(toggleConjunct(`deploy OR${space}`, "archived:true"), null, JSON.stringify(space));
    assert.equal(appendFilter(`(a OR${space})`, "project", "p"), null, JSON.stringify(space));
    assert.equal(appendFilter(`(${space}AND a)`, "project", "p"), null, JSON.stringify(space));
    assert.equal(appendFilter(`(a${space}-)`, "project", "p"), null, JSON.stringify(space));
    assert.equal(appendFilter(`(${space})`, "project", "p"), null, JSON.stringify(space));
    assert.equal(appendFilter(`link:${space}["depends-on",${space}"p:i"]`, "project", "p"), `(link:${space}["depends-on",${space}"p:i"]) project:"p"`, JSON.stringify(space));
    assert.equal(appendFilter(`link:${space}["depends-on"${space}]`, "project", "p"), null, JSON.stringify(space));
    assert.equal(appendFilter(`field${space}["/n"]${space}>= 3`, "project", "p"), `(field${space}["/n"]${space}>= 3) project:"p"`, JSON.stringify(space));
    assert.equal(appendFilter(`field${space}["/n"]${space}3`, "project", "p"), null, JSON.stringify(space));
  }
});

test("a query the server reads as blank is no query for the edits: they give what they give for the empty query", () => {
  // `Parser.blank` (haystack/server/src/main/scala/haystack/query/Parser.scala): Java's `Character.isWhitespace`, which has
  // U+001C to U+001F, or `isSpaceChar`, or U+FEFF.
  for (const blank of [NBSP, ` ${NBSP} `, "\ufeff", "\u001c", "\u001d", "\u001e", "\u001f", " \u001c\t\u001f\n", `\u001e${NBSP}\ufeff`]) {
    assert.equal(toggleConjunct(blank, "archived:true"), "archived:true");
    assert.equal(hasConjunct(blank, NBSP), false, "a blank query has no terms");
    assert.equal(directiveOf(blank), null);
    assert.equal(appendFilter(blank, "project", "p"), appendFilter("", "project", "p"));
    assert.equal(appendFilter(blank, "archived", "all"), 'archived:"all"');
    assert.equal(conjoinTerms(blank, ["archived:all", "mode:lexical"]), conjoinTerms("", ["archived:all", "mode:lexical"]));
    assert.equal(appendField(blank, "type"), "type:");
    assert.equal(appendField(blank, DIRECTIVE_FIELD), appendField("", DIRECTIVE_FIELD));
  }
});

test("U+001C to U+001F make a query blank only when nothing else stands in it: beside other characters they are characters of a word, as to the server's lexer", () => {
  for (const control of ["\u001c", "\u001d", "\u001e", "\u001f"]) {
    assert.equal(toggleConjunct(`${control} a`, "archived:true"), `${control} a archived:true`, "not blank: the query is kept");
    assert.equal(toggleConjunct(`a${control}`, "archived:true"), `a${control} archived:true`);
    assert.equal(hasConjunct(`a${control}archived:true`, "archived:true"), false, "the character separates nothing");
    assert.equal(hasConjunct(`${control}archived:true`, "archived:true"), false);
    assert.equal(directiveOf(`a${control}mode:lexical`), null);
    assert.equal(appendFilter(`tag:${control}`, "project", "p"), `(tag:${control}) project:"p"`, "a tag's value, which leaves nothing unfinished");
    assert.deepEqual(completionRange(`ty${control}x`, 2, 2), { start: 0, end: 4, fragment: "ty" }, "the token being completed goes on over it");
  }
});
