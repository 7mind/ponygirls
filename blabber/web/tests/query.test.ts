/**
 * The query language of the search field (unit B1 of the search unification): the dialect as tables of cases (what a
 * string holds, each refusal with its range and its words) and the shortcut row's edits of a draft. Pure: no service,
 * no clock. A failure names its case, never the string.
 */
import assert from "node:assert/strict";
import { isDeepStrictEqual } from "node:util";
import { test } from "node:test";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { draftScope, parseQuery, TERM_NAMES, withArchived, withField, withoutRoom, withRoom, type DraftScope, type QueryTerms, type TermName } from "../src/query.ts";
import { checkWords } from "../src/SearchPage.tsx";

function same(actual: unknown, expected: unknown, what: string): void { assert.ok(isDeepStrictEqual(actual, expected), what); }

const NONE: QueryTerms = { room: null, sender: null, direct: null, archived: null, mode: null };
const terms = (over: Partial<QueryTerms>): QueryTerms => ({ ...NONE, ...over });
const LONE_HIGH = "\ud800";

test("the dialect: tokens are separated by white space; a bare token with a colon is a term, its name in any case, its value bare or a JSON string; every other token is search text, joined by one space in its order, a quoted token in its raw spelling; read plainly, a quoted token is the string it stands for", () => {
  // `plain`: the search text with each quoted token as its string; given where it differs from the text that is sent.
  const accepted: ReadonlyArray<[name: string, source: string, text: string, held: QueryTerms, plain?: string]> = [
    ["words alone", "deploy failed", "deploy failed", NONE],
    ["white space of every kind between and around tokens", " \tdeploy \u00a0\n failed\u2028again\r\n", "deploy failed again", NONE],
    ["mode:lexical", "mode:lexical deploy", "deploy", terms({ mode: SearchMode.Lexical })],
    ["mode:semantic", "mode:semantic deploy", "deploy", terms({ mode: SearchMode.Semantic })],
    ["mode:hybrid", "mode:hybrid deploy", "deploy", terms({ mode: SearchMode.Hybrid })],
    ["room: with a room id", "room:ops deploy", "deploy", terms({ room: "ops" })],
    ["room: with every character of a room id, 63 of them", `room:a.b_c-9${"x".repeat(56)} deploy`, "deploy", terms({ room: `a.b_c-9${"x".repeat(56)}` })],
    ["kind:room", "kind:room deploy", "deploy", terms({ direct: false })],
    ["kind:direct", "kind:direct deploy", "deploy", terms({ direct: true })],
    ["sender: with an account id of 32 characters", `sender:${"b".repeat(32)} deploy`, "deploy", terms({ sender: "b".repeat(32) })],
    ["archived:true", "archived:true deploy", "deploy", terms({ archived: true })],
    ["archived:false", "archived:false deploy", "deploy", terms({ archived: false })],
    ["the mockup's query", "room:ops sender:alice deploy failed", "deploy failed", terms({ room: "ops", sender: "alice" })],
    ["every term, between the words", "deploy mode:hybrid room:ops failed kind:direct sender:bob archived:true again", "deploy failed again",
      { room: "ops", sender: "bob", direct: true, archived: true, mode: SearchMode.Hybrid }],
    ["names in upper and mixed case", "ROOM:ops Sender:alice KIND:room Archived:false mOdE:lexical deploy", "deploy",
      { room: "ops", sender: "alice", direct: false, archived: false, mode: SearchMode.Lexical }],
    ["values as JSON strings", 'room:"ops" sender:"alice" kind:"direct" archived:"true" mode:"semantic" deploy', "deploy",
      { room: "ops", sender: "alice", direct: true, archived: true, mode: SearchMode.Semantic }],
    ["a JSON value with an escape", 'sender:"\\u0061lice" deploy', "deploy", terms({ sender: "alice" })],
    ["quoted text with a colon", '"error: timeout"', '"error: timeout"', NONE, "error: timeout"],
    ["a quoted phrase between words", 'the "deploy failed" twice', 'the "deploy failed" twice', NONE, "the deploy failed twice"],
    ["quoted text that spells a term", '"room:ops" deploy', '"room:ops" deploy', NONE, "room:ops deploy"],
    ["quoted text keeps its inner white space and its escapes as typed", '"deploy   \\t failed"   now', '"deploy   \\t failed" now', NONE, "deploy   \t failed now"],
    ["the order of the text tokens, repeated ones too", 'b a "c d" room:ops a', 'b a "c d" a', terms({ room: "ops" }), "b a c d a"],
    ["an escaped surrogate pair in a quoted text", '"\\ud83d\\ude00" deploy', '"\\ud83d\\ude00" deploy', NONE, "😀 deploy"],
    ["a character outside the BMP in a bare word", "😀 deploy", "😀 deploy", NONE],
    ["an empty quoted text", '""', '""', NONE, ""],
    ["terms alone", "room:ops kind:direct", "", terms({ room: "ops", direct: true })],
    ["nothing", "", "", NONE],
    ["white space alone", " \t\n\r\u2028\u2029\ufeff\u00a0", "", NONE],
  ];
  for (const [name, source, text, held, plain] of accepted) {
    const parsed = parseQuery(source);
    same(parsed.refusal, null, `${name}: accepted`);
    same([parsed.query?.text, parsed.query?.terms], [text, held], `${name}: its search text and its terms`);
    same(parsed.query?.plain, plain === undefined ? text : plain, `${name}: its search text read plainly`);
  }
});

const ROOM_WORDS = 'room: takes a room id: 1 to 63 characters, lower-case letters, digits, ".", "_" and "-", starting with a letter or digit.';
const SENDER_WORDS = 'sender: takes an account id: 1 to 32 characters, lower-case letters, digits, ".", "_" and "-", starting with a letter or digit.';
const KIND_WORDS = "kind: takes room or direct, in lower case.";
const ARCHIVED_WORDS = "archived: takes true or false, in lower case.";
const MODE_WORDS = "mode: takes lexical, semantic or hybrid, in lower case.";
const UNKNOWN_WORDS = 'A word with a colon is read as a term, and its name is not one of room:, sender:, kind:, archived: and mode:. Text that holds a colon goes into quotes: "error: timeout".';
const UNCLOSED_WORDS = "A quoted text has no closing double quote.";
const STRING_WORDS = 'A quoted text is a JSON string: a backslash is written \\\\, a double quote \\", and a tab or a line break as an escape.';
const SURROGATE_WORDS = "A quoted text holds half of a surrogate pair, which is no character.";
const STRAY_WORDS = 'A double quote stands inside a word. A quoted text starts and ends with a double quote, with white space around it; a term may quote its whole value: sender:"alice".';
const twice = (name: TermName) => `${name}: is given twice; a query takes each term at most once.`;

test("the dialect's refusals: an unknown name, a second term of a name, an empty or invalid value, a malformed JSON string; each with the range of what is wrong and words that say it; the first in the string is the one told", () => {
  const refused: ReadonlyArray<[name: string, source: string, kind: string, range: string, at: number, words: string]> = [
    ["an unknown name", "deploy foo:bar", "unknown-name", "foo", 7, UNKNOWN_WORDS],
    ["a time of day", "standup 10:30", "unknown-name", "10", 8, UNKNOWN_WORDS],
    ["an address", "https://example.test", "unknown-name", "https", 0, UNKNOWN_WORDS],
    ["a word that ends with a colon", "error: timeout", "unknown-name", "error", 0, UNKNOWN_WORDS],
    ["a word that starts with a colon", "deploy :x", "unknown-name", ":x", 7, UNKNOWN_WORDS],
    ["an unknown name with a quoted value", 'tag:"x" deploy', "unknown-name", "tag", 0, UNKNOWN_WORDS],
    ["an unknown name whose value is no JSON string", 'deploy error:"bad\\q"', "unknown-name", "error", 7, UNKNOWN_WORDS],
    ["an unknown name whose value has an open quote", 'deploy error:"open', "unknown-name", "error", 7, UNKNOWN_WORDS],
    ["an unknown name whose value has a double quote inside", 'deploy error:a"b"', "unknown-name", "error", 7, UNKNOWN_WORDS],
    ["room: twice", "room:a deploy room:b", "repeated-name", "room:b", 14, twice("room")],
    ["room: twice in different case, the same value", "Room:a ROOM:a deploy", "repeated-name", "ROOM:a", 7, twice("room")],
    ["sender: twice", "sender:alice sender:bob deploy", "repeated-name", "sender:bob", 13, twice("sender")],
    ["kind: twice", "kind:room kind:direct deploy", "repeated-name", "kind:direct", 10, twice("kind")],
    ["archived: twice", "archived:true archived:true deploy", "repeated-name", "archived:true", 14, twice("archived")],
    ["mode: twice", "mode:lexical deploy mode:hybrid", "repeated-name", "mode:hybrid", 20, twice("mode")],
    ["room: without a value", "room: deploy", "invalid-value", "room:", 0, ROOM_WORDS],
    ["room: with an empty JSON string", 'room:"" deploy', "invalid-value", '""', 5, ROOM_WORDS],
    ["room: with an upper-case letter", "deploy room:Ops", "invalid-value", "Ops", 12, ROOM_WORDS],
    ["room: with 64 characters", `room:${"r".repeat(64)} deploy`, "invalid-value", "r".repeat(64), 5, ROOM_WORDS],
    ["room: with a second colon", "room:a:b deploy", "invalid-value", "a:b", 5, ROOM_WORDS],
    ["sender: without a value", "deploy sender:", "invalid-value", "sender:", 7, SENDER_WORDS],
    ["sender: with an upper-case letter", "sender:Bob deploy", "invalid-value", "Bob", 7, SENDER_WORDS],
    ["sender: with a handle", "sender:bob/human deploy", "invalid-value", "bob/human", 7, SENDER_WORDS],
    ["sender: with 33 characters", `sender:${"b".repeat(33)} deploy`, "invalid-value", "b".repeat(33), 7, SENDER_WORDS],
    ["sender: with a quoted value that is no account id", 'sender:"Exact User" deploy', "invalid-value", '"Exact User"', 7, SENDER_WORDS],
    ["kind: without a value", "kind: deploy", "invalid-value", "kind:", 0, KIND_WORDS],
    ["kind:all", "kind:all deploy", "invalid-value", "all", 5, KIND_WORDS],
    ["kind: in upper case", "kind:Direct deploy", "invalid-value", "Direct", 5, KIND_WORDS],
    ["archived: without a value", "archived: deploy", "invalid-value", "archived:", 0, ARCHIVED_WORDS],
    ["archived:yes", "archived:yes deploy", "invalid-value", "yes", 9, ARCHIVED_WORDS],
    ["archived: in upper case", "archived:TRUE deploy", "invalid-value", "TRUE", 9, ARCHIVED_WORDS],
    ["mode: without a value", "mode: deploy", "invalid-value", "mode:", 0, MODE_WORDS],
    ["mode:automatic", "mode:automatic deploy", "invalid-value", "automatic", 5, MODE_WORDS],
    ["mode: in upper case", "mode:Lexical deploy", "invalid-value", "Lexical", 5, MODE_WORDS],
    ["mode: with the name of an object's member", "mode:constructor deploy", "invalid-value", "constructor", 5, MODE_WORDS],
    ["a quoted text without its closing quote", '"deploy failed', "unclosed-string", '"deploy failed', 0, UNCLOSED_WORDS],
    ["a quote opened after words", 'deploy "failed again', "unclosed-string", '"failed again', 7, UNCLOSED_WORDS],
    ["a quote opened inside a word", 'de"ploy failed', "unclosed-string", '"ploy failed', 2, UNCLOSED_WORDS],
    ["a quoted value without its closing quote", 'sender:"ali deploy', "unclosed-string", '"ali deploy', 7, UNCLOSED_WORDS],
    ["a closing quote that is escaped", '"deploy\\" failed', "unclosed-string", '"deploy\\" failed', 0, UNCLOSED_WORDS],
    ["an escape JSON does not have", '"a\\qb" deploy', "invalid-string", '"a\\qb"', 0, STRING_WORDS],
    ["a tab inside the quotes", '"a\tb" deploy', "invalid-string", '"a\tb"', 0, STRING_WORDS],
    ["a NUL inside the quotes", '"a\u0000b" deploy', "invalid-string", '"a\u0000b"', 0, STRING_WORDS],
    ["a quoted value with an escape JSON does not have", 'deploy sender:"al\\ice"', "invalid-string", '"al\\ice"', 14, STRING_WORDS],
    ["an escaped half of a surrogate pair", '"\\ud800" deploy', "unpaired-surrogate", '"\\ud800"', 0, SURROGATE_WORDS],
    ["a half of a surrogate pair as typed", `"${LONE_HIGH}" deploy`, "unpaired-surrogate", `"${LONE_HIGH}"`, 0, SURROGATE_WORDS],
    ["a quoted value with half of a surrogate pair", 'room:"\\udc00" deploy', "unpaired-surrogate", '"\\udc00"', 5, SURROGATE_WORDS],
    ["quotes inside a word", 'de"pl"oy failed', "stray-quote", 'de"pl"oy', 0, STRAY_WORDS],
    ["a word directly after a quoted text", '"deploy"failed', "stray-quote", '"deploy"failed', 0, STRAY_WORDS],
    ["two quoted texts without white space", 'x "a""b"', "stray-quote", '"a""b"', 2, STRAY_WORDS],
    ["a word directly after a quoted value", 'sender:"alice"x deploy', "stray-quote", 'sender:"alice"x', 0, STRAY_WORDS],
    ["a quote in a value that does not start with it", 'sender:a"b" deploy', "stray-quote", 'sender:a"b"', 0, STRAY_WORDS],
    ["the first of two: an unknown name before an empty value", "foo:bar room:", "unknown-name", "foo", 0, UNKNOWN_WORDS],
    ["the first of two: an empty value before an unknown name", "room: foo:bar", "invalid-value", "room:", 0, ROOM_WORDS],
    ["the first of two: an invalid value before the term's repetition", "mode:x mode:lexical", "invalid-value", "x", 5, MODE_WORDS],
  ];
  for (const [name, source, kind, range, at, words] of refused) {
    const parsed = parseQuery(source);
    same(parsed.query, null, `${name}: no query`);
    const refusal = parsed.refusal;
    assert.ok(refusal !== null, `${name}: refused`);
    same([refusal.kind, refusal.start, source.slice(refusal.start, refusal.end)], [kind, at, range], `${name}: what is wrong and where`);
    same(checkWords(refusal), words, `${name}: its words`);
  }
});

test("the scope of a draft, as the shortcut row shows it: no room: term is every room; one closed room: term with a room id is that room; anything else is neither", () => {
  const scopes: ReadonlyArray<[name: string, draft: string, scope: DraftScope]> = [
    ["an empty draft", "", { kind: "all" }],
    ["words", "deploy failed", { kind: "all" }],
    ["a quoted text that spells the term", '"room:ops" deploy', { kind: "all" }],
    ["one term", "room:ops deploy", { kind: "room", room: "ops" }],
    ["one term, upper case and quoted, after words", 'deploy ROOM:"ops"', { kind: "room", room: "ops" }],
    ["one term beside a malformed one", "room:ops sender: deploy", { kind: "room", room: "ops" }],
    ["one term before an open quote", 'room:ops "deploy', { kind: "room", room: "ops" }],
    ["two terms", "room:a room:b deploy", { kind: "other" }],
    ["a value that is no room id", "room:Ops deploy", { kind: "other" }],
    ["no value", "room: deploy", { kind: "other" }],
    ["a value with an open quote", 'deploy room:"op', { kind: "other" }],
    ["a value that is no JSON string", 'room:"o\\ps" deploy', { kind: "other" }],
  ];
  for (const [name, draft, scope] of scopes) same(draftScope(draft), scope, name);
});

test("\"This room\" and \"All my rooms\" as edits of a draft: the one room: term is set in place or put first, every room: term is removed with the white space that set it apart; nothing else changes; a token with an open quote is never rewritten", () => {
  const set: ReadonlyArray<[name: string, draft: string, edited: string]> = [
    ["an empty draft", "", "room:ops "],
    ["words", "deploy failed", "room:ops deploy failed"],
    ["a draft that holds a room: term", "room:dev deploy", "room:ops deploy"],
    ["a term between words, upper case and quoted", 'deploy ROOM:"dev" failed', "deploy room:ops failed"],
    ["three terms: exactly one stays, at the first one's place", "room:a deploy room:b failed room:c", "room:ops deploy failed"],
    ["the same term", "sender:alice room:ops deploy", "sender:alice room:ops deploy"],
    ["a term without a value", "room: deploy", "room:ops deploy"],
    ["white space elsewhere stays as typed", "  deploy   room:dev   failed  ", "  deploy   room:ops   failed  "],
    ["a draft with an open quote and no term", 'deploy "failed', 'room:ops deploy "failed'],
    ["a room: term with an open quote is not rewritten", 'deploy room:"de v', 'room:ops deploy room:"de v'],
    ["a closed term before an open quote", 'room:dev "failed', 'room:ops "failed'],
  ];
  for (const [name, draft, edited] of set) same(withRoom(draft, "ops"), edited, `This room: ${name}`);
  assert.throws(() => withRoom("deploy", "No Room"), /search invariant/, "This room: a room that is no room id is a defect of the page");
  const removed: ReadonlyArray<[name: string, draft: string, edited: string]> = [
    ["the term first", "room:ops deploy failed", "deploy failed"],
    ["the term between words", "deploy room:ops failed", "deploy failed"],
    ["the term last", "deploy failed room:ops", "deploy failed"],
    ["the term alone, as a room's menu left it", "room:ops ", ""],
    ["the term alone", "room:ops", ""],
    ["two terms", "room:a deploy room:b", "deploy"],
    ["no term", "deploy failed", "deploy failed"],
    ["another term stays", "sender:alice ROOM:ops deploy", "sender:alice deploy"],
    ["white space elsewhere stays as typed", "  deploy   room:ops   failed  ", "  deploy   failed  "],
    ["a room: term with an open quote is not rewritten", 'deploy room:"de v', 'deploy room:"de v'],
    ["a closed term before an open quote", 'room:dev "failed', '"failed'],
  ];
  for (const [name, draft, edited] of removed) same(withoutRoom(draft), edited, `All my rooms: ${name}`);
  for (const [name, draft] of set) same(draftScope(withRoom(draft, "ops")), name.includes("open quote is not") ? { kind: "other" } : { kind: "room", room: "ops" }, `This room, then the row: ${name}`);
  for (const [name, draft] of removed) same(draftScope(withoutRoom(draft)), name.includes("open quote is not") ? { kind: "other" } : { kind: "all" }, `All my rooms, then the row: ${name}`);
});

test("\"Include archived rooms\" as an edit of a draft: archived:true, in place of an archived: term or put first", () => {
  const edits: ReadonlyArray<[name: string, draft: string, edited: string]> = [
    ["words", "rollback", "archived:true rollback"],
    ["archived:false", "room:ops archived:false rollback", "room:ops archived:true rollback"],
    ["archived:true", "rollback archived:true", "rollback archived:true"],
    ["beside a room: term", "room:ops rollback", "archived:true room:ops rollback"],
  ];
  for (const [name, draft, edited] of edits) {
    same(withArchived(draft), edited, name);
    same(parseQuery(withArchived(draft)).query?.terms.archived, true, `${name}: the draft then holds archived:true`);
  }
});

test("an inserter as an edit of a draft: the field at the caret, moved to the end of a token the caret is inside, with the spaces needed and the caret after the colon; a draft that holds a term of that name gets nothing inserted and that term's value selected", () => {
  const inserted: ReadonlyArray<[name: string, draft: string, caret: number, field: TermName, text: string, start: number, end: number]> = [
    ["an empty draft", "", 0, "sender", "sender:", 7, 7],
    ["after the last word", "deploy failed", 13, "sender", "deploy failed sender:", 21, 21],
    ["after trailing white space", "deploy failed ", 14, "kind", "deploy failed kind:", 19, 19],
    ["before the first word", "deploy failed", 0, "mode", "mode: deploy failed", 5, 5],
    ["at the end of a word", "deploy failed", 6, "sender", "deploy sender: failed", 14, 14],
    ["at the start of a word", "deploy failed", 7, "sender", "deploy sender: failed", 14, 14],
    ["between two spaces", "deploy  failed", 7, "archived", "deploy archived: failed", 16, 16],
    ["inside a word: after the word", "deploy failed", 3, "sender", "deploy sender: failed", 14, 14],
    ["inside a quoted text: after it", '"deploy failed" now', 4, "kind", '"deploy failed" kind: now', 21, 21],
    ["inside another term: after it", "room:ops deploy", 2, "sender", "room:ops sender: deploy", 16, 16],
    ["after a room's menu left its term", "room:ops ", 9, "sender", "room:ops sender:", 16, 16],
    ["a draft that holds the term: its value selected", "room:ops deploy", 15, "room", "room:ops deploy", 5, 8],
    ["a draft that holds the term upper case and quoted", 'deploy SENDER:"alice" x', 0, "sender", 'deploy SENDER:"alice" x', 14, 21],
    ["a draft that holds the term without a value", "room: deploy", 12, "room", "room: deploy", 5, 5],
    ["a draft that holds the term twice: the first one's value", "mode:lexical x mode:hybrid", 26, "mode", "mode:lexical x mode:hybrid", 5, 12],
    ["a draft that holds the term with an open quote", 'x sender:"ali', 13, "sender", 'x sender:"ali', 9, 13],
    ["a draft with an open quote, the caret at its end", 'deploy "failed', 14, "sender", 'deploy "failed sender:', 22, 22],
    ["a draft with an open quote, the caret inside it", 'deploy "failed again', 10, "sender", 'deploy "failed again sender:', 28, 28],
    ["a draft with a malformed term elsewhere", "kind: deploy", 12, "sender", "kind: deploy sender:", 20, 20],
  ];
  for (const [name, draft, caret, field, text, start, end] of inserted) same(withField(draft, caret, field), { text, start, end }, name);
  for (const field of TERM_NAMES) same(withField("", 0, field), { text: `${field}:`, start: field.length + 1, end: field.length + 1 }, `every field has its inserter: ${field}`);
  // Nothing is repaired on the way: an open quote takes the field into its text, and Search says so.
  same(parseQuery(withField('deploy "failed', 14, "sender").text).refusal?.kind, "unclosed-string", "an open quote stays an open quote");
  same(parseQuery(withField("kind: deploy", 12, "sender").text).refusal?.kind, "invalid-value", "a malformed term stays as typed");
});
