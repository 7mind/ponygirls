import assert from "node:assert/strict";
import test from "node:test";
import { SessionManager } from "@earendil-works/pi-coding-agent";
import { stripStaleThinking } from "../src/stale-thinking.ts";
import { assistant, frozen } from "./fixtures.mjs";

const ANTHROPIC = "anthropic-messages";
const OTHER_API = "openai-responses";
const REPORT = "anthropic_input_transformations";
const DROPPED = "thinking_dropped";
const TURN_ROLES = ["assistant", "toolResult", "system"];
const thinking = (label) => ({ type: "thinking", thinking: label, thinkingSignature: `signature of ${label}` });
const redacted = (label) => ({ ...thinking(label), redacted: true });
/** A thinking item pi does not send as a thinking block: it has no signature. */
const unsigned = (label) => ({ type: "thinking", thinking: label });
const text = (value) => ({ type: "text", text: value });
const call = (id) => ({ type: "toolCall", id, name: "bash", arguments: { command: `echo ${id}` } });
/** What pi's Anthropic provider stores on an answer when the API changed the request: one item per change. */
const report = (...types) => ({ type: REPORT, timestamp: 1, details: { transformations: types.map((type, index) => ({ type, path: `messages.${index}.content.0`, reason: "prefix_binding_mismatch" })) } });

/** What replaces a target's content: an answer keeps its blocks, as under the archive's edit of a call. */
function replacementFor(entry) {
  if (entry.type !== "message" || entry.message.role !== "assistant") return [text("[replaced]")];
  return entry.message.content.map((item) => item.type === "toolCall" ? { ...item, arguments: { command: "[replaced]" } } : item);
}
/** A session as pi keeps it. A message gets its own timestamp unless it is given one. */
function session() {
  const manager = SessionManager.inMemory();
  let clock = 0;
  const answerWith = (overrides, ...content) => manager.appendMessage(assistant(content, { api: ANTHROPIC, timestamp: ++clock, ...overrides }));
  return {
    manager, answerWith,
    answer: (...content) => answerWith({}, ...content),
    user: (content) => manager.appendMessage({ role: "user", content, timestamp: ++clock }),
    result: (id) => manager.appendMessage({ role: "toolResult", toolCallId: id, toolName: "bash", content: [text(`${id} said`)], isError: false, timestamp: ++clock }),
    edit: (targetId) => manager.appendContextEdit(targetId, { content: replacementFor(manager.getEntry(targetId)) }),
  };
}
/** The messages of the session's context, as pi copies them for the handlers of a request. */
const requestOf = (manager) => structuredClone(manager.buildSessionProjection().messages);
const isObject = (value) => typeof value === "object" && value !== null;
/** The thinking items a request holds, by their labels. */
const thoughtsOf = (messages) => messages.flatMap((message) => isObject(message) && message.role === "assistant" && Array.isArray(message.content)
  ? message.content.filter((item) => isObject(item) && item.type === "thinking").map((item) => item.thinking) : []);
/**
 * What `stripStaleThinking` returns for a branch and a request that are frozen with all they hold. It is the request
 * itself, or another array of the same length that holds a copy at one position at least. A copy has the answer's
 * other properties, and a content array of its own with fewer of the answer's very items, in their order.
 */
function strip(branch, messages) {
  const result = stripStaleThinking(frozen(branch), frozen(messages));
  if (result === messages) return result;
  assert.equal(result.length, messages.length, "no message is added or removed");
  const copies = messages.flatMap((message, index) => result[index] === message ? [] : [index]);
  assert.notDeepEqual(copies, [], "another array is returned only with a copy in it");
  for (const index of copies) {
    const { content, ...rest } = result[index];
    const { content: given, ...others } = messages[index];
    assert.deepEqual(rest, others, `the copy at ${index} has the answer's other properties`);
    const kept = given.filter((item) => content.includes(item));
    assert.ok(content !== given && content.length < given.length && content.length === kept.length && content.every((item, at) => item === kept[at]), `the copy at ${index} holds fewer of the answer's own items, in their order`);
  }
  return result;
}
/** The thinking items a result still holds, and the positions where it holds a copy. */
const outcome = (messages, result) => ({ thoughts: thoughtsOf(result), copies: messages.flatMap((message, index) => result[index] === message ? [] : [index]) });
const stripped = (branch, messages) => outcome(messages, strip(branch, messages));
const strippedIn = (manager) => stripped(manager.getBranch(), requestOf(manager));

test("without an edit or a compaction nothing is touched", () => {
  const s = session();
  s.user("first"); s.answer(thinking("a"), call("one")); s.result("one"); s.answer(thinking("b"), text("done"));
  s.user("second"); s.answer(redacted("c"), text("done"));
  s.user("third"); s.answer(text("last"));
  const messages = requestOf(s.manager);
  assert.equal(strip(s.manager.getBranch(), messages), messages, "the request itself is returned");
  assert.deepEqual(thoughtsOf(messages), ["a", "b", "c"]);
});

test("an edit of a message before an answer of a finished turn takes the answer's thinking blocks and nothing else", () => {
  const s = session();
  s.user("first"); const target = s.answer(thinking("of the edited answer"), call("one")); s.result("one");
  const stale = s.answer(thinking("stale"), text("prose"), redacted("stale and redacted"), call("two")); s.result("two");
  s.answer(text("stale too, with nothing to take"));
  s.user("second"); s.answer(thinking("last answer"), text("done"));
  s.edit(target);
  const messages = requestOf(s.manager);
  const result = strip(s.manager.getBranch(), messages);
  assert.deepEqual(outcome(messages, result), { thoughts: ["of the edited answer", "last answer"], copies: [3] });
  assert.deepEqual(result[3], { ...s.manager.getEntry(stale).message, content: [text("prose"), call("two")] }, "the other blocks in their order, every other property as it was");
});

test("an edit that replaces a message's content by a string, or leaves the message out, counts like any other", () => {
  // The answer's position in the request: after the edited message, or first when that message is left out.
  for (const [replacement, position] of [[{ content: "replaced" }, 1], [null, 0]]) {
    const s = session();
    const target = s.user("first"); s.answer(thinking("after the edited message"), text("done"));
    s.user("second"); s.answer(text("done"));
    assert.deepEqual(strippedIn(s.manager), { thoughts: ["after the edited message"], copies: [] }, "the control: nothing is stale yet");
    s.manager.appendContextEdit(target, replacement);
    assert.deepEqual(strippedIn(s.manager), { thoughts: [], copies: [position] }, JSON.stringify(replacement));
  }
});

test("the turn in progress and the last answer keep their thinking blocks, stale or not", () => {
  const s = session();
  s.user("first"); s.answer(call("one")); const target = s.result("one");
  s.user("second"); s.answer(thinking("the answer"), call("two")); s.result("two"); s.answer(thinking("its sequel"), call("three")); s.result("three");
  s.edit(target);
  assert.deepEqual(strippedIn(s.manager).thoughts, ["the answer", "its sequel"], "both stand after the last boundary message");
  s.user("third");
  assert.deepEqual(strippedIn(s.manager).thoughts, ["its sequel"], "a boundary message follows the last answer");
  s.answer(text("last"));
  assert.deepEqual(strippedIn(s.manager).thoughts, [], "a finished turn, and no longer the last answer");
});

test("an edit counts only when its target is a message entry of the walked part that stands before the answer", () => {
  const s = session();
  const prompt = s.user("first");
  const note = s.manager.appendCustomMessageEntry("fixture", "a note", true);
  const answer = s.answer(thinking("the answer"), call("one")); const after = s.result("one");
  s.user("second"); s.answer(text("last"));
  s.edit(answer);
  assert.deepEqual(strippedIn(s.manager).thoughts, ["the answer"], "an edit of the answer's own entry");
  s.edit(after);
  assert.deepEqual(strippedIn(s.manager).thoughts, ["the answer"], "an edit of an entry after the answer");
  s.edit(note);
  assert.deepEqual(strippedIn(s.manager).thoughts, ["the answer"], "an edit of an entry before the answer that is no message entry");
  const dangling = (branch) => [...branch, { type: "context_edit", id: "dangling", parentId: branch.at(-1).id, timestamp: new Date().toISOString(), targetId: "no such entry", replacement: { content: [text("[replaced]")] } }];
  assert.deepEqual(stripped(dangling(s.manager.getBranch()), requestOf(s.manager)).thoughts, ["the answer"], "an edit whose target no entry of the branch is");
  s.edit(prompt);
  assert.deepEqual(stripped(dangling(s.manager.getBranch()), requestOf(s.manager)).thoughts, [], "an edit of a message entry before the answer, beside all of those");
});

test("a compaction makes the answers before it stale, not those after it", () => {
  const s = session();
  s.user("first"); s.answer(thinking("summarised away"), text("done"));
  const kept = s.user("second"); s.answer(thinking("kept by the compaction"), text("done"));
  s.manager.appendCompaction("a summary", kept, 1000);
  s.user("third"); s.answer(thinking("after the compaction"), text("done"));
  s.user("fourth"); s.answer(text("last"));
  assert.deepEqual(strippedIn(s.manager), { thoughts: ["after the compaction"], copies: [2] });
});

test("the API's report of a dropped thinking block makes no answer stale: the answer that carries it, the answers before it and those after it keep their blocks", () => {
  const s = session();
  s.user("first"); s.answer(thinking("before the report"), text("done"));
  s.user("second"); s.answerWith({ diagnostics: [report("another change", DROPPED)] }, thinking("with the report"), text("done"));
  s.user("third"); s.answer(thinking("after the report"), text("done"));
  s.user("fourth"); s.answer(text("last"));
  assert.deepEqual(strippedIn(s.manager), { thoughts: ["before the report", "with the report", "after the report"], copies: [] });
});

test("an answer of another api is never touched", () => {
  const s = session();
  s.user("first"); s.answer(thinking("before the target"), call("one")); const target = s.result("one");
  s.answerWith({ api: OTHER_API }, thinking("of another api"), text("done"));
  s.answer(thinking("stale"), text("done"));
  s.user("second"); s.answer(text("last"));
  s.edit(target);
  assert.deepEqual(strippedIn(s.manager).thoughts, ["before the target", "of another api"]);

  // The last answer of a request is its last assistant message, of whatever api.
  const other = session();
  other.user("first"); other.answer(call("one")); const edited = other.result("one");
  other.answer(thinking("the last answer of its api"), text("done")); other.answerWith({ api: OTHER_API }, text("last"));
  other.user("second");
  other.edit(edited);
  assert.deepEqual(strippedIn(other.manager).thoughts, []);
});

test("an answer whose timestamp two entries have, or no entry has, is not touched", () => {
  const s = session();
  s.user("first"); s.answer(call("one")); const target = s.result("one");
  s.answerWith({ timestamp: 500 }, thinking("twin"), text("done")); s.answerWith({ timestamp: 500 }, thinking("other twin"), text("done"));
  s.answerWith({ timestamp: 600 }, thinking("namesake of another api's answer"), text("done")); s.answerWith({ timestamp: 600, api: OTHER_API }, text("done"));
  s.answer(thinking("with a timestamp of its own"), text("done"));
  s.user("second"); s.answer(text("last"));
  s.edit(target);
  const messages = requestOf(s.manager);
  // An answer another handler put into the request.
  messages.splice(1, 0, assistant([thinking("of no entry"), text("done")], { api: ANTHROPIC, timestamp: 700 }));
  assert.deepEqual(stripped(s.manager.getBranch(), messages).thoughts, ["of no entry", "twin", "other twin", "namesake of another api's answer"]);
});

/** One message of every role pi puts into a context, as a session projects them. */
function messagesByRole() {
  const manager = SessionManager.inMemory();
  const first = manager.appendMessage({ role: "user", content: "a prompt", timestamp: 1 });
  manager.appendMessage({ role: "system", content: "a later instruction", timestamp: 2 });
  manager.appendMessage({ role: "bashExecution", command: "ls", output: "a file", exitCode: 0, cancelled: false, truncated: false, timestamp: 3 });
  manager.appendCustomMessageEntry("fixture", "a note", true);
  manager.branchWithSummary(manager.getLeafId(), "what another branch did");
  manager.appendCompaction("a summary", first, 1000);
  return Object.fromEntries(manager.buildSessionProjection().messages.map((message) => [message.role, message]));
}

test("a turn begins at a message of any role but assistant, toolResult and system", () => {
  const s = session();
  s.answer(call("one")); const target = s.result("one"); s.answer(thinking("the answer"), text("done")); s.answer(text("last"));
  s.edit(target);
  const branch = s.manager.getBranch();
  assert.deepEqual(stripped(branch, requestOf(s.manager)).thoughts, ["the answer"], "no message begins a turn: nothing is stripped");
  /** The request with `message` between the stale answer and the last one. */
  const around = (message) => { const messages = requestOf(s.manager); messages.splice(3, 0, structuredClone(message)); return messages; };
  const { system, ...boundaries } = messagesByRole();
  assert.deepEqual(stripped(branch, around(system)).thoughts, ["the answer"], "system");
  assert.deepEqual(Object.keys(boundaries).sort(), ["bashExecution", "branchSummary", "compactionSummary", "custom", "user"]);
  for (const [role, message] of Object.entries(boundaries)) assert.deepEqual(stripped(branch, around(message)).thoughts, [], role);
  // So does a message of a role pi does not know, and one that has none.
  for (const message of [{ role: "of another extension", timestamp: 1 }, { timestamp: 1 }]) assert.deepEqual(stripped(branch, around(message)).thoughts, [], JSON.stringify(message));
});

test("malformed session data is left alone and throws nothing", () => {
  // An answer of a finished turn that an edit makes stale, and one that a compaction does: the control loses its block.
  for (const cause of ["an edit", "a compaction"]) {
    const s = session();
    const first = s.user("first"); s.answer(call("one")); const target = s.result("one");
    const stamp = s.manager.getEntry(s.answer(thinking("stale"), text("done"))).message.timestamp;
    s.user("second"); s.answer(text("last"));
    if (cause === "an edit") s.edit(target); else s.manager.appendCompaction("a summary", first, 1000);
    const inRequest = (messages) => messages.find((message) => isObject(message) && message.timestamp === stamp);
    const inBranch = (branch) => branch.find((entry) => entry.type === "message" && entry.message.timestamp === stamp);
    const damaged = (damage) => {
      // A damaged branch is a copy, as a session read again from its file is: the session's own entries stay sound.
      const branch = structuredClone(s.manager.getBranch()); const messages = requestOf(s.manager);
      damage(messages, branch);
      return stripped(branch, messages);
    };
    assert.deepEqual(damaged(() => {}).thoughts, [], `the control, stale by ${cause}`);
    const untouched = {
      "a content that is a string": (messages) => { inRequest(messages).content = "prose"; },
      "a content that is null": (messages) => { inRequest(messages).content = null; },
      "a content that is an object": (messages) => { inRequest(messages).content = thinking("no list"); },
      "an answer without a timestamp": (messages) => { delete inRequest(messages).timestamp; },
      "an answer whose timestamp is a string": (messages) => { inRequest(messages).timestamp = String(stamp); },
      "an entry without a timestamp": (_messages, branch) => { delete inBranch(branch).message.timestamp; },
      "an entry whose timestamp is a string": (_messages, branch) => { inBranch(branch).message.timestamp = String(stamp); },
      "an entry whose message is null": (_messages, branch) => { inBranch(branch).message = null; },
      "an answer and its entry without a timestamp": (messages, branch) => { delete inBranch(branch).message.timestamp; delete inRequest(messages).timestamp; },
      "an answer and its entry with one string as timestamp": (messages, branch) => { inBranch(branch).message.timestamp = String(stamp); inRequest(messages).timestamp = String(stamp); },
    };
    for (const [name, damage] of Object.entries(untouched)) assert.deepEqual(damaged(damage).copies, [], `${name}, stale by ${cause}`);
    // What is no thinking block stays where it is, whatever it is.
    const messages = requestOf(s.manager);
    inRequest(messages).content = [null, thinking("stale"), "prose", 7, text("done")];
    messages.push(null);
    assert.deepEqual(inRequest(strip(s.manager.getBranch(), messages)).content, [null, "prose", 7, text("done")], `stale by ${cause}`);
  }

  // Diagnostics are not read, whatever their shape, the API's report of a dropped block among them: with them on
  // every answer nothing is thrown, and an edit and a compaction take what they take without them.
  const diagnosed = (overrides) => {
    const s = session();
    const answer = (...content) => s.answerWith(overrides, ...content);
    const first = s.user("first"); answer(thinking("before the compaction"), text("done"));
    s.manager.appendCompaction("a summary", first, 1000);
    s.user("second"); answer(thinking("before the target"), call("one")); const target = s.result("one"); answer(thinking("after the target"), text("done"));
    s.edit(target);
    s.user("third"); answer(thinking("after the edit"), text("done"));
    s.user("fourth"); answer(text("last"));
    return strippedIn(s.manager);
  };
  const withoutDiagnostics = { thoughts: ["before the target", "after the edit"], copies: [2, 6] };
  assert.deepEqual(diagnosed({}), withoutDiagnostics, "the control, without diagnostics");
  const shapes = [[report(DROPPED)], [report("another change", DROPPED)], [report("another change")], [report()], [{ ...report(DROPPED), type: "openai_input_transformations" }],
    "a string", 7, {}, [null], [DROPPED], [7], [{ type: REPORT }], [{ type: REPORT, details: null }], [{ type: REPORT, details: DROPPED }],
    [{ type: REPORT, details: {} }], [{ type: REPORT, details: { transformations: null } }], [{ type: REPORT, details: { transformations: DROPPED } }],
    [{ type: REPORT, details: { transformations: { type: DROPPED } } }], [{ type: REPORT, details: { transformations: [null, DROPPED, 7, {}, { type: null }, [{ type: DROPPED }]] } }],
    [{ details: { transformations: [{ type: DROPPED }] } }]];
  for (const diagnostics of shapes) assert.deepEqual(diagnosed({ diagnostics }), withoutDiagnostics, JSON.stringify(diagnostics));
});

test("one walk reads each entry once, from the end of the branch to the entry the latest compaction keeps first, or to the root when the branch has no such entry", () => {
  /**
   * One session whose latest compaction names `firstKept(the id of the answer before it)`, and the request `given`
   * makes of its context: the thinking items left, and every reading of an entry of the branch, in its order.
   */
  const walk = (firstKept, given) => {
    const s = session();
    s.user("first"); s.answerWith({ timestamp: 900 }, thinking("summarised away"), call("one")); const early = s.result("one");
    s.edit(early);
    s.manager.appendCompaction("an earlier summary", early, 1000);
    s.user("second"); const answer = s.answer(thinking("kept by the compaction"), text("done"));
    s.manager.appendCompaction("a summary", firstKept(answer), 1000);
    const third = s.user("third"); s.answerWith({ timestamp: 900 }, thinking("namesake of a summarised answer"), text("done"));
    s.edit(third);
    s.user("fourth"); s.answer(thinking("after the edit of the third prompt"), text("done"));
    s.user("fifth"); s.answer(text("last"));
    s.edit(early);
    const reads = [];
    const branch = frozen(s.manager.getBranch());
    const watched = new Proxy(branch, { get(target, key, receiver) { if (typeof key === "string" && /^\d+$/.test(key)) reads.push(Number(key)); return Reflect.get(target, key, receiver); } });
    return { thoughts: stripped(watched, given(requestOf(s.manager))).thoughts, types: branch.map((entry) => entry.type), reads };
  };
  const whole = (messages) => messages;
  const down = (from, to) => Array.from({ length: from - to + 1 }, (_, step) => from - step);
  // Kept from an answer: it is the last entry read, and stale by the compaction after it. The six entries before it,
  // an edit and an earlier compaction among them, are not read. The earlier answer of the same timestamp is none of
  // the walked part: its namesake is found, and is stale by the edit of the third prompt. The last edit's target is
  // none of it either: that edit counts for nothing.
  const kept = walk((answer) => answer, whole);
  assert.deepEqual(kept.types, ["message", "message", "message", "context_edit", "compaction", "message", "message", "compaction", "message", "message", "context_edit", "message", "message", "message", "message", "context_edit"]);
  assert.deepEqual([kept.thoughts, kept.reads], [["after the edit of the third prompt"], down(15, 6)]);
  // A compaction that keeps nothing names itself (pi's form of it): the walk ends there.
  const nothingKept = walk(() => null, whole);
  assert.deepEqual([nothingKept.thoughts, nothingKept.reads], [["after the edit of the third prompt"], down(15, 7)]);
  // No entry of that id: the whole branch is walked, past the earlier compaction and what it names, and has the
  // namesake and the last edit's target.
  const all = walk(() => "no such entry", whole);
  assert.deepEqual([all.thoughts, all.reads], [["namesake of a summarised answer"], down(15, 0)]);
  // A request without an answer to look up reads nothing of the branch.
  assert.deepEqual(walk((answer) => answer, (messages) => messages.filter((message) => message.role !== "assistant")).reads, []);
});

test("nothing given is written to: a stripped answer is a copy at its position, also of the session's own answer and of one that stands in the list twice", () => {
  const s = session();
  s.user("first"); s.answer(call("one")); const target = s.result("one");
  const own = s.manager.getEntry(s.answer(thinking("stale"), text("done"))).message;
  s.user("second"); s.answer(text("last")); s.user("third");
  s.edit(target);
  // What an earlier handler may hand on: the session's own messages, and the stale answer once more after the last prompt.
  const messages = [...s.manager.buildSessionProjection().messages, own];
  assert.deepEqual(messages.flatMap((message, index) => message === own ? [index] : []), [3, 7]);
  const result = strip(s.manager.getBranch(), messages);
  assert.deepEqual(outcome(messages, result), { thoughts: ["stale"], copies: [3] }, "each position is judged on its own: the one in the turn in progress keeps the answer as it is");
  assert.deepEqual([result[3].content, result[7], own.content], [[text("done")], own, [thinking("stale"), text("done")]]);
});

test("an answer that would keep neither a tool call nor text is not touched", () => {
  /** The thinking items left of one stale answer of a finished turn. */
  const left = (...content) => {
    const s = session();
    s.user("first"); s.answer(call("one")); const target = s.result("one");
    s.answer(...content);
    s.user("second"); s.answer(text("last"));
    s.edit(target);
    return strippedIn(s.manager);
  };
  assert.deepEqual(left(thinking("beside a tool call"), call("two")), { thoughts: [], copies: [3] });
  assert.deepEqual(left(thinking("beside text"), text("done")), { thoughts: [], copies: [3] });
  assert.deepEqual(left(thinking("alone"), redacted("and redacted")), { thoughts: ["alone", "and redacted"], copies: [] });
  assert.deepEqual(left(thinking("beside blank text"), text(" \n")), { thoughts: ["beside blank text"], copies: [] });
  assert.deepEqual(left(thinking("beside an unsigned item"), unsigned("unsigned")), { thoughts: ["beside an unsigned item", "unsigned"], copies: [] });
});

test("only what pi sends as a thinking block is taken: a redacted item, or one with a signature", () => {
  const s = session();
  s.user("first"); s.answer(call("one")); const target = s.result("one");
  s.answer(unsigned("unsigned"), { ...unsigned("with a blank signature"), thinkingSignature: " \n" }, { ...unsigned("with a signature that is no string"), thinkingSignature: 7 },
    { ...unsigned("redacted, in a word"), redacted: "true" }, thinking("signed"), { ...unsigned("redacted"), redacted: true }, { ...thinking(""), thinkingSignature: "of an item without text" }, text("done"));
  s.answer(unsigned("the only thinking item of its answer"), text("done"));
  s.user("second"); s.answer(text("last"));
  s.edit(target);
  assert.deepEqual(strippedIn(s.manager), { thoughts: ["unsigned", "with a blank signature", "with a signature that is no string", "redacted, in a word", "the only thinking item of its answer"], copies: [3] });
});

test("an answer that is not plain data is not touched: a copy by its enumerable own properties might not hold all of it", () => {
  const NOT_PLAIN = ["with an own property that is not enumerable", "with an own property keyed by a symbol", "with another prototype", "with no prototype"];
  const s = session();
  s.user("first"); s.answer(call("one")); const target = s.result("one");
  for (const label of NOT_PLAIN) { s.answer(thinking(`plain, beside the one ${label}`), text("done")); s.answer(thinking(label), text("done")); }
  s.user("second"); s.answer(text("last"));
  s.edit(target);
  // What another handler may have made of pi's copies.
  const messages = requestOf(s.manager);
  Object.defineProperty(messages[4], "provider", { value: messages[4].provider, enumerable: false });
  messages[6][Symbol("of another handler")] = true;
  messages[8] = Object.assign(Object.create({ inherited: true }), messages[8]);
  messages[10] = Object.assign(Object.create(null), messages[10]);
  assert.deepEqual(stripped(s.manager.getBranch(), messages), { thoughts: NOT_PLAIN, copies: [3, 5, 7, 9] });
});

/** A deterministic sequence of pseudo-random numbers in [0, 1). */
function sequence(seed) {
  let value = seed >>> 0;
  return () => { value = (Math.imul(value, 1664525) + 1013904223) >>> 0; return value / 2 ** 32; };
}
/**
 * The rule read off its specification, for one request: every answer is looked up by a scan of the branch. Returns
 * the request it expects; `decided` is told what decided each answer that a rule concerns.
 */
function expectedOf(branch, messages, decided) {
  const boundary = messages.findLastIndex((message) => !TURN_ROLES.includes(message.role));
  const lastAnswer = messages.findLastIndex((message) => message.role === "assistant");
  // Pi builds the context from the entry the latest compaction keeps first: what stands before it is not looked at.
  const compactionAt = branch.findLastIndex((entry) => entry.type === "compaction");
  const keptAt = compactionAt < 0 ? -1 : branch.findLastIndex((entry, index) => index <= compactionAt && entry.id === branch[compactionAt].firstKeptEntryId);
  const part = branch.slice(Math.max(0, keptAt));
  const messageAt = new Map(part.flatMap((entry, index) => entry.type === "message" ? [[entry.id, index]] : []));
  const isAnswer = (entry) => entry.type === "message" && entry.message.role === "assistant";
  // What pi sends as a thinking block, and what it sends of an answer whatever becomes of those.
  const sentThinking = (item) => item.type === "thinking" && (item.redacted === true || (typeof item.thinkingSignature === "string" && item.thinkingSignature.trim() !== ""));
  const sentBesides = (item) => item.type === "toolCall" || (item.type === "text" && item.text.trim() !== "");
  return messages.map((message, index) => {
    if (message.role !== "assistant" || message.api !== ANTHROPIC || !message.content.some(sentThinking)) return message;
    const own = part.filter((entry) => isAnswer(entry) && entry.message.timestamp === message.timestamp);
    if (own.length !== 1) { decided(own.length === 0 ? "no entry" : "a shared timestamp"); return message; }
    const at = part.indexOf(own[0]);
    const after = part.slice(at + 1);
    const edits = after.filter((entry) => entry.type === "context_edit");
    const edited = edits.some((entry) => messageAt.has(entry.targetId) && messageAt.get(entry.targetId) < at);
    const compacted = after.some((entry) => entry.type === "compaction");
    if (!edited && !compacted) { decided(edits.length > 0 ? "edits that count for nothing" : "nothing after it"); return message; }
    if (index > boundary) { decided("the turn in progress"); return message; }
    if (index === lastAnswer) { decided("the last answer"); return message; }
    if (!message.content.some(sentBesides)) { decided("neither a tool call nor text would be left"); return message; }
    decided(!compacted ? "an edit alone" : !edited ? "a compaction alone" : "an edit and a compaction");
    if (message.content.some((item) => item.type === "thinking" && !sentThinking(item))) decided("an unsigned item stays");
    return { ...message, content: message.content.filter((item) => !sentThinking(item)) };
  });
}

for (const seed of [1, 2, 3, 4, 5, 6]) test(`a generated session (seed ${seed}) is stripped at every step as a scan of its whole branch says`, () => {
  const random = sequence(seed); const pick = (items) => items[Math.floor(random() * items.length)];
  const manager = SessionManager.inMemory();
  let clock = 0; let serial = 0;
  const stamps = [];
  const editable = (entry) => entry.type === "custom_message" || (entry.type === "message" && ["user", "assistant", "toolResult"].includes(entry.message.role));
  const steps = [
    [0.20, () => manager.appendMessage({ role: "user", content: `prompt ${++serial}`, timestamp: ++clock })],
    [0.36, () => {
      // Now and then an answer has the timestamp of a recent one, another api, or a diagnostic. Two of the five are
      // the API's report of a dropped block: the scan reads none, so a function that read them would differ from it.
      const timestamp = stamps.length > 0 && random() < 0.05 ? pick(stamps.slice(-8)) : ++clock;
      stamps.push(timestamp);
      const diagnostics = pick([[report(DROPPED)], [report("another change", DROPPED)], [report("another change")], [report()], [{ ...report(DROPPED), type: "openai_input_transformations" }]]);
      // Thinking items signed, redacted and unsigned, then text, a tool call, blank text or nothing.
      const rest = random();
      const content = [...(random() < 0.7 ? [thinking(`thought ${++serial}`)] : []), ...(random() < 0.2 ? [redacted(`thought ${++serial}`)] : []), ...(random() < 0.15 ? [unsigned(`thought ${++serial}`)] : []),
        ...(rest < 0.5 ? [text(`prose ${++serial}`)] : rest < 0.88 ? [call(`call-${++serial}`)] : rest < 0.94 ? [text(" ")] : [])];
      manager.appendMessage(assistant(content, { api: random() < 0.1 ? OTHER_API : ANTHROPIC, timestamp, ...(random() < 0.07 ? { diagnostics } : {}) }));
    }],
    [0.14, () => manager.appendMessage({ role: "toolResult", toolCallId: `call-${serial}`, toolName: "bash", content: [text(`result ${++serial}`)], isError: false, timestamp: ++clock })],
    [0.05, () => manager.appendCustomMessageEntry("fixture", `note ${++serial}`, true)],
    [0.02, () => manager.appendMessage({ role: "system", content: `instruction ${++serial}`, timestamp: ++clock })],
    [0.02, () => manager.appendMessage({ role: "bashExecution", command: "ls", output: `output ${++serial}`, exitCode: 0, cancelled: false, truncated: false, timestamp: ++clock })],
    // An edit of any entry pi lets one edit: before, at and after the answers, in the context or summarised away.
    [0.12, () => {
      const targets = manager.getBranch().filter(editable);
      if (targets.length === 0) return;
      const target = pick(targets);
      manager.appendContextEdit(target.id, random() < 0.15 ? null : { content: replacementFor(target) });
    }],
    // A compaction keeps a recent entry first, any entry, nothing, or names an entry the branch does not have.
    [0.04, () => {
      const branch = manager.getBranch();
      if (branch.length === 0) return;
      const kind = random();
      manager.appendCompaction(`summary ${++serial}`, kind < 0.6 ? pick(branch.slice(-12)).id : kind < 0.8 ? pick(branch).id : kind < 0.93 ? null : "no such entry", 1000);
    }],
    // The session goes on from an earlier entry, with or without a summary of what it leaves.
    [0.03, () => { const branch = manager.getBranch(); if (branch.length > 0) manager.branch(pick(branch.slice(-8)).id); }],
    [0.02, () => { const branch = manager.getBranch(); if (branch.length > 0) manager.branchWithSummary(pick(branch.slice(-8)).id, `summary ${++serial}`); }],
  ];
  const step = () => { let at = random(); for (const [weight, run] of steps) { if (at < weight) return run(); at -= weight; } };
  const decisions = new Map();
  const decided = (what) => decisions.set(what, (decisions.get(what) ?? 0) + 1);
  for (let count = 0; count < 500; count++) {
    step();
    const branch = manager.getBranch();
    // The context as the session projects it, of the session's own messages, and a copy of it without the system messages.
    const projection = manager.buildSessionProjection().messages;
    for (const messages of [projection, structuredClone(projection.filter((message) => message.role !== "system"))]) {
      assert.deepEqual(strip(branch, messages), expectedOf(branch, messages, decided), `step ${count}`);
    }
  }
  // The generated session reached what it is meant to cover.
  const expectedDecisions = ["a shared timestamp", "nothing after it", "edits that count for nothing", "the turn in progress", "the last answer", "neither a tool call nor text would be left", "an edit alone", "a compaction alone", "an edit and a compaction", "an unsigned item stays"];
  assert.deepEqual(expectedDecisions.filter((what) => !decisions.has(what)), [], JSON.stringify([...decisions]));
});
