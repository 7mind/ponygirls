import assert from "node:assert/strict";
import { test } from "node:test";
import {
  appendField, appendFilter, completionEdit, completionRange, directiveOf, directiveValues, hasConjunct, NO_SUGGESTION, replaceDirective, suggestionDetail,
  suggestionList, toggleConjunct, withDirectivePrefix,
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
  assert.deepEqual(list("ty", ["type:"]), { values: ["type:"], preselected: 0 });
  assert.deepEqual(list("TY", ["type:"]), { values: ["type:"], preselected: 0 }, "field names ignore case");
  assert.deepEqual(list("type", ["type:"]), { values: ["type:"], preselected: 0 }, "the colon continues a whole field name");
  assert.deepEqual(list("pro", ["project:", 'id:"project-x:item"']), { values: ["project:", 'id:"project-x:item"'], preselected: 0 });
  assert.deepEqual(list("x an", ["AND"]), { values: ["AND"], preselected: 0 });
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
  assert.deepEqual(suggestionList("t", { start: 0, end: 1, fragment: "t" }, ["type:", "tag:", "tags:"], 2), { values: ["type:", "tag:"], preselected: 0 });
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

// Specification R43 (docs/drafts/20261204-2350-haystack-find-spec.md): a directive inside parentheses is refused (D2).
test("J1: an edit that puts the body into parentheses leaves the directive outside them", () => {
  assert.equal(appendFilter("deploy mode:lexical", "project", "x"), '(deploy) project:"x" mode:lexical');
  assert.equal(appendFilter("MODE:Hybrid a AND b", "project", "x"), '(a AND b) project:"x" MODE:Hybrid', "the directive as typed");
  assert.equal(appendFilter("mode:lexical", "archived", "all"), 'archived:"all" mode:lexical', "a directive alone browses everything");
  assert.equal(appendFilter("(type:fact OR type:decision) deploy mode:semantic", "archived", "all"), '((type:fact OR type:decision) deploy) archived:"all" mode:semantic');
  // The directive leaves with one adjacent AND, as a removed conjunct does.
  assert.equal(appendFilter("a AND mode:lexical AND b", "project", "x"), '(a AND b) project:"x" mode:lexical');
  assert.equal(appendFilter("mode:lexical AND a", "project", "x"), '(a) project:"x" mode:lexical');
  assert.equal(appendFilter("a AND mode:lexical", "project", "x"), '(a) project:"x" mode:lexical');
  // The lexer separates tokens at space, tab, line feed and carriage return only.
  assert.equal(appendFilter('exists["/a"]\tmode:hybrid\r\ndeploy', "project", "x"), '(exists["/a"]\tdeploy) project:"x" mode:hybrid');
  assert.equal(appendFilter("tag:x\u00a0mode:lexical", "project", "x"), '(tag:x\u00a0mode:lexical) project:"x"', "one tag value to the server, no directive");
  assert.equal(appendFilter('"mode:lexical" deploy', "project", "x"), '("mode:lexical" deploy) project:"x"', "a phrase");
  assert.equal(appendFilter("tag:mode:lexical", "project", "x"), '(tag:mode:lexical) project:"x"', "a tag's value");
  // A draft the server refuses stays refused: a negated directive is not moved, a second one is not dropped.
  assert.equal(appendFilter("NOT mode:lexical deploy", "project", "x"), '(NOT mode:lexical deploy) project:"x"');
  assert.equal(appendFilter("- mode:lexical deploy", "project", "x"), '(- mode:lexical deploy) project:"x"');
  assert.equal(appendFilter("mode:lexical deploy mode:hybrid", "project", "x"), '(deploy) project:"x" mode:lexical mode:hybrid');
  assert.equal(appendFilter("a OR mode:lexical", "project", "x"), null, "what is left of the body is incomplete");
  assert.equal(toggleConjunct("mode:lexical a OR b", "archived:true"), "(a OR b) archived:true mode:lexical");
  assert.equal(toggleConjunct("deploy mode:lexical", "archived:true"), "deploy mode:lexical archived:true", "no parentheses, nothing moves");
  assert.equal(toggleConjunct("(a OR b) archived:true mode:lexical", "archived:true"), "(a OR b) mode:lexical");
  assert.equal(hasConjunct("deploy mode:lexical archived:true", "archived:true"), true);
  assert.equal(appendField("type:fact", "mode"), "type:fact mode:", "the inserter row offers mode:");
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
  // A token that begins with mode: gets the three values, in the spelling of the name as typed; the server is not asked.
  assert.deepEqual(directiveValues("mode:"), ["mode:hybrid", "mode:lexical", "mode:semantic"]);
  assert.deepEqual(directiveValues("MODE:se"), ["MODE:hybrid", "MODE:lexical", "MODE:semantic"]);
  for (const fragment of ["", "m", "mode", "model:", "type:", "xmode:"]) assert.equal(directiveValues(fragment), null, fragment);
  // A non-empty beginning of mode: adds it to the server's suggestions, after its field names and keywords.
  assert.deepEqual(withDirectivePrefix("m", ["modified-by:", "modified-at"]), ["modified-by:", "modified-at", "mode:"]);
  assert.deepEqual(withDirectivePrefix("MO", ["modified-by:", "modified-at", 'id:"p:mo"']), ["modified-by:", "modified-at", "mode:", 'id:"p:mo"']);
  assert.deepEqual(withDirectivePrefix("mode", ['id:"p:mode-notes"']), ["mode:", 'id:"p:mode-notes"']);
  assert.deepEqual(withDirectivePrefix("", ["project:", "id:"]), ["project:", "id:"], "an empty token: the inserter row offers mode:");
  assert.deepEqual(withDirectivePrefix("mx", []), []);
  assert.deepEqual(withDirectivePrefix("type:m", ["type:memo"]), ["type:memo"]);
  // The list and its preselection follow the rule of every other term.
  const list = (query: string, suggestions: string[]) => suggestionList(query, completionRange(query, query.length, query.length)!, suggestions, 20);
  assert.deepEqual(list("type:fact mode", withDirectivePrefix("mode", ['id:"p:mode-notes"'])), { values: ["mode:", 'id:"p:mode-notes"'], preselected: 0 });
  assert.deepEqual(list("type:fact mode:", directiveValues("mode:")!), { values: ["mode:hybrid", "mode:lexical", "mode:semantic"], preselected: 0 });
  assert.deepEqual(list("mode:s", directiveValues("mode:s")!), { values: ["mode:hybrid", "mode:lexical", "mode:semantic"], preselected: 2 });
  assert.deepEqual(list("mode:fast", directiveValues("mode:fast")!).preselected, NO_SUGGESTION);
  assert.deepEqual(list("mode:lexical", directiveValues("mode:lexical")!).preselected, NO_SUGGESTION, "a complete directive is applied as typed");
  assert.deepEqual(completionEdit("type:fact mode:", { start: 10, end: 15 }, "mode:hybrid"), { query: "type:fact mode:hybrid ", caret: 22 });
  assert.equal(suggestionDetail("mode:hybrid"), "words and meaning (default)");
  assert.equal(suggestionDetail("MODE:lexical"), "every word must occur");
  assert.equal(suggestionDetail("mode:semantic"), "nearest in meaning");
  for (const suggestion of ["mode:", "type:fact", 'tag:"mode:hybrid"']) assert.equal(suggestionDetail(suggestion), null, suggestion);
});
