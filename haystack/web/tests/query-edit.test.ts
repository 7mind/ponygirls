import assert from "node:assert/strict";
import { test } from "node:test";
import { appendField, appendFilter, completionEdit, completionRange, hasConjunct, NO_SUGGESTION, suggestionList, toggleConjunct } from "../src/query-edit.ts";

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
