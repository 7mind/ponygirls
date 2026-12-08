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

test("the turn in progress keeps its thinking blocks, stale or not; once it is finished its last answer loses them like any other", () => {
  const s = session();
  s.user("first"); s.answer(call("one")); const target = s.result("one");
  s.user("second"); s.answer(thinking("the answer"), call("two")); s.result("two"); s.answer(thinking("its sequel"), call("three")); s.result("three");
  s.edit(target);
  assert.deepEqual(strippedIn(s.manager).thoughts, ["the answer", "its sequel"], "both stand after the last boundary message");
  // The first request that sends the turn as a finished one sends it as every later request does: a block that
  // went with this request and not with the next would have the provider write the turn again from its beginning.
  s.user("third");
  assert.deepEqual(strippedIn(s.manager).thoughts, [], "a boundary message follows the last answer");
  s.answer(text("last"));
  assert.deepEqual(strippedIn(s.manager).thoughts, [], "and so in the request after");
});

/** A session whose second turn holds three answers with a thinking block each, then a third turn of one answer without. */
function threeThoughts() {
  const s = session();
  s.user("first"); s.answer(call("zero")); const earlier = s.result("zero");
  s.user("second"); s.answer(call("one")); const inside = s.result("one");
  const a = s.answer(thinking("a"), call("two")); const afterA = s.result("two");
  s.answer(thinking("b"), call("three")); const afterB = s.result("three");
  s.answer(thinking("c"), text("done"));
  return { ...s, earlier, inside, a, afterA, afterB, third: () => { s.user("third"); s.answer(text("last")); } };
}

test("a finished turn that was sent with a thinking block keeps one when edits of its own entries make all its answers stale", () => {
  const s = threeThoughts();
  s.third();
  assert.deepEqual(strippedIn(s.manager), { thoughts: ["a", "b", "c"], copies: [] }, "the control: nothing is stale");
  s.edit(s.inside);
  assert.deepEqual(strippedIn(s.manager), { thoughts: ["a"], copies: [8, 10] }, "the first stale answer keeps its blocks, the others lose theirs");
  s.user("fourth"); s.answer(text("later"));
  assert.deepEqual(strippedIn(s.manager), { thoughts: ["a"], copies: [8, 10] }, "and so in every later request");
});

test("no answer is kept for the turn while another answer of it has a thinking block", () => {
  // An answer that is not stale: it stands before the edited entry.
  const before = threeThoughts();
  before.third(); before.edit(before.afterA);
  assert.deepEqual(strippedIn(before.manager), { thoughts: ["a"], copies: [8, 10] });
  // An answer that cannot be stripped: another handler made it something other than plain data.
  const other = threeThoughts();
  other.third(); other.edit(other.inside);
  const messages = requestOf(other.manager);
  messages[10][Symbol("of another handler")] = true;
  assert.deepEqual(stripped(other.manager.getBranch(), messages), { thoughts: ["c"], copies: [6, 8] });
  // An answer whose entry is not found: two entries have its timestamp.
  const twin = threeThoughts();
  twin.answerWith({ timestamp: twin.manager.getEntry(twin.a).message.timestamp }, text("its twin"));
  twin.third(); twin.edit(twin.inside);
  assert.deepEqual(strippedIn(twin.manager), { thoughts: ["a"], copies: [8, 10] });
});

test("an edit of an entry before the turn takes every stale block of the turn: what stands before the turn has changed", () => {
  const s = threeThoughts();
  s.third(); s.edit(s.earlier);
  assert.deepEqual(strippedIn(s.manager), { thoughts: [], copies: [6, 8, 10] });
  // Beside an edit of an entry of the turn, and whichever came first.
  for (const order of [["inside", "earlier"], ["earlier", "inside"]]) {
    const both = threeThoughts();
    both.third(); for (const target of order) both.edit(both[target]);
    assert.deepEqual(strippedIn(both.manager), { thoughts: [], copies: [6, 8, 10] }, order.join(" then "));
  }
});

test("an edit that an answer of the same turn follows takes the blocks it made stale: the turn went on after it", () => {
  const s = session();
  s.user("first"); s.answer(call("one")); const inside = s.result("one");
  s.answer(thinking("before the edit"), call("two")); s.result("two");
  s.edit(inside);
  s.answer(thinking("after the edit"), text("done"));
  s.user("second"); s.answer(text("last"));
  assert.deepEqual(strippedIn(s.manager), { thoughts: ["after the edit"], copies: [3] });
  // Without an answer that still has a block: the turn is sent without one, as the API cached it while in progress.
  const none = session();
  none.user("first"); none.answer(call("one")); const target = none.result("one");
  none.answer(thinking("before the edit"), call("two")); none.result("two");
  none.edit(target);
  none.answer(text("after the edit"));
  none.user("second"); none.answer(text("last"));
  assert.deepEqual(strippedIn(none.manager), { thoughts: [], copies: [3] });
});

test("a turn that an edit of its own entry finds finished, or leaves without a further answer, keeps a block from its first request as a finished turn", () => {
  // The edit comes after the turn's last answer and before the message that ends the turn.
  const s = session();
  s.user("first"); s.answer(call("one")); const inside = s.result("one");
  s.answer(thinking("a"), call("two")); s.result("two"); s.answer(thinking("the last answer"), call("three")); s.result("three");
  s.edit(inside);
  assert.deepEqual(strippedIn(s.manager).thoughts, ["a", "the last answer"], "the turn in progress");
  s.user("second");
  assert.deepEqual(strippedIn(s.manager), { thoughts: ["a"], copies: [5] }, "the first request that sends it finished");
  s.answer(text("last"));
  assert.deepEqual(strippedIn(s.manager), { thoughts: ["a"], copies: [5] }, "and the next");
});

test("the block kept for a turn is that of its first stale answer, whichever edits came; a compaction takes it", () => {
  const s = threeThoughts();
  s.third(); s.edit(s.afterB);
  assert.deepEqual(strippedIn(s.manager), { thoughts: ["a", "b"], copies: [10] }, "two answers stand before the edited entry");
  s.edit(s.afterA);
  assert.deepEqual(strippedIn(s.manager), { thoughts: ["a"], copies: [8, 10] });
  s.edit(s.inside);
  assert.deepEqual(strippedIn(s.manager), { thoughts: ["a"], copies: [8, 10] }, "all three are stale: the first is kept");
  const kept = s.user("fourth"); s.answer(text("later"));
  s.manager.appendCompaction("a summary", s.manager.getBranch()[0].id, 1000);
  s.user("fifth"); s.answer(text("last"));
  assert.deepEqual(strippedIn(s.manager).thoughts, [], `a compaction after the answers, whatever it keeps (${kept})`);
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

  // An answer of another api is none that pi sends with a thinking block: it keeps no block for its turn's sake.
  const other = session();
  other.user("first"); other.answer(call("one")); const edited = other.result("one");
  other.answer(thinking("stale"), call("two")); other.result("two"); other.answer(thinking("stale too"), text("done"));
  other.answerWith({ api: OTHER_API }, thinking("of another api"), text("last"));
  other.user("second"); other.answer(text("last"));
  other.edit(edited);
  assert.deepEqual(strippedIn(other.manager).thoughts, ["stale", "of another api"], "the first stale answer is kept for the turn");
});

test("an answer whose timestamp two entries have, or no entry has, is not touched", () => {
  const s = session();
  const target = s.user("first"); s.answer(call("one")); s.result("one");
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
  /** The request with `message` between the edited result and the stale answer: the result then stands in an earlier turn, and the answer in a finished one. */
  const around = (message) => { const messages = requestOf(s.manager); messages.splice(2, 0, structuredClone(message)); messages.splice(4, 0, structuredClone(message)); return messages; };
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
    const first = s.user("first"); s.answer(call("one")); s.result("one");
    const stamp = s.manager.getEntry(s.answer(thinking("stale"), text("done"))).message.timestamp;
    s.user("second"); s.answer(text("last"));
    if (cause === "an edit") s.edit(first); else s.manager.appendCompaction("a summary", first, 1000);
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
  const target = s.user("first"); s.answer(call("one")); s.result("one");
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
    const target = s.user("first"); s.answer(call("one")); s.result("one");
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
  const target = s.user("first"); s.answer(call("one")); s.result("one");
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
  const target = s.user("first"); s.answer(call("one")); s.result("one");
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
  // Pi builds the context from the entry the latest compaction keeps first: what stands before it is not looked at.
  const compactionAt = branch.findLastIndex((entry) => entry.type === "compaction");
  const keptAt = compactionAt < 0 ? -1 : branch.findLastIndex((entry, index) => index <= compactionAt && entry.id === branch[compactionAt].firstKeptEntryId);
  const part = branch.slice(Math.max(0, keptAt));
  const messageAt = new Map(part.flatMap((entry, index) => entry.type === "message" ? [[entry.id, index]] : []));
  const isAnswer = (entry) => entry.type === "message" && entry.message.role === "assistant";
  /** Where the answer's entry stands in the walked part; null when no entry or more than one has its timestamp. */
  const placeOf = (message) => {
    const own = part.filter((entry) => isAnswer(entry) && entry.message.timestamp === message.timestamp);
    return own.length === 1 ? part.indexOf(own[0]) : null;
  };
  // What pi sends as a thinking block, and what it sends of an answer whatever becomes of those.
  const sentThinking = (item) => item.type === "thinking" && (item.redacted === true || (typeof item.thinkingSignature === "string" && item.thinkingSignature.trim() !== ""));
  const sentBesides = (item) => item.type === "toolCall" || (item.type === "text" && item.text.trim() !== "");
  /** The finished turns: the answers between two messages that begin a turn, or before the first of those. */
  const turns = [];
  let turn = [];
  for (let index = 0; index <= boundary; index++) {
    if (messages[index].role === "assistant") turn.push(index);
    else if (!TURN_ROLES.includes(messages[index].role)) { turns.push(turn); turn = []; }
  }
  const expected = messages.slice();
  const strip = (index) => { expected[index] = { ...messages[index], content: messages[index].content.filter((item) => !sentThinking(item)) }; };
  // What follows the last message that begins a turn is the turn in progress.
  for (const [index, message] of messages.entries()) {
    if (index > boundary && message.role === "assistant" && message.api === ANTHROPIC && message.content.some(sentThinking) && message.content.some(sentBesides) && placeOf(message) !== null) {
      const at = placeOf(message);
      const after = part.slice(at + 1);
      if (after.some((entry) => entry.type === "compaction") || after.some((entry) => entry.type === "context_edit" && messageAt.has(entry.targetId) && messageAt.get(entry.targetId) < at)) decided("the turn in progress");
    }
  }
  for (const answers of turns) {
    if (answers.length === 0) continue;
    const begins = placeOf(messages[answers[0]]);
    const ends = placeOf(messages[answers.at(-1)]);
    /** The answers pi sends with a thinking block, and with something else that makes it send them at all. */
    const thinkers = answers.filter((index) => messages[index].api === ANTHROPIC && messages[index].content.some(sentThinking));
    const held = [];
    let keeps = false;
    for (const index of thinkers) {
      const message = messages[index];
      const at = placeOf(message);
      const after = at === null ? [] : part.slice(at + 1);
      const edits = after.flatMap((entry, offset) => entry.type === "context_edit" && messageAt.has(entry.targetId) && messageAt.get(entry.targetId) < at ? [{ at: at + 1 + offset, target: messageAt.get(entry.targetId) }] : []);
      const compacted = after.some((entry) => entry.type === "compaction");
      if (!message.content.some(sentBesides)) {
        // Pi sends nothing of such an answer: it is none the turn is sent with a thinking block for.
        if (at !== null && (compacted || edits.length > 0)) decided("neither a tool call nor text would be left");
        continue;
      }
      if (at === null) { decided(part.some((entry) => isAnswer(entry) && entry.message.timestamp === message.timestamp) ? "a shared timestamp" : "no entry"); keeps = true; continue; }
      if (!compacted && edits.length === 0) { decided(after.some((entry) => entry.type === "context_edit") ? "edits that count for nothing" : "nothing after it"); keeps = true; continue; }
      if (message.content.some((item) => item.type === "thinking" && !sentThinking(item))) decided("an unsigned item stays");
      if (compacted) { decided(edits.length > 0 ? "an edit and a compaction" : "a compaction alone"); strip(index); continue; }
      if (begins === null || ends === null) { decided("a turn whose first or last answer has no entry of its own"); strip(index); continue; }
      if (edits.some((edit) => edit.target < begins)) { decided("an edit of an entry before the turn"); strip(index); continue; }
      if (edits.some((edit) => edit.at < ends)) { decided("an edit that an answer of the turn follows"); strip(index); continue; }
      held.push(index);
    }
    for (const [order, index] of held.entries()) {
      if (keeps) { decided("an edit of the turn's own entries, beside an answer that keeps a block"); strip(index); }
      else if (order > 0) { decided("an edit of the turn's own entries, after the answer kept for the turn"); strip(index); }
      else decided("kept for the turn");
    }
  }
  return expected;
}

/** What decided the answers of the generated sessions, with how often. */
const decisions = new Map();
const decided = (what) => decisions.set(what, (decisions.get(what) ?? 0) + 1);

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
    [0.05, () => {
      const targets = manager.getBranch().filter(editable);
      if (targets.length === 0) return;
      const target = pick(targets);
      manager.appendContextEdit(target.id, random() < 0.15 ? null : { content: replacementFor(target) });
    }],
    // An edit of a recent entry: often one of the turn in progress, or of the turn that has just ended.
    [0.07, () => {
      const targets = manager.getBranch().filter(editable).slice(-7);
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
  for (let count = 0; count < 500; count++) {
    step();
    const branch = manager.getBranch();
    // The context as the session projects it, of the session's own messages, and a copy of it without the system messages.
    const projection = manager.buildSessionProjection().messages;
    for (const messages of [projection, structuredClone(projection.filter((message) => message.role !== "system"))]) {
      assert.deepEqual(strip(branch, messages), expectedOf(branch, messages, decided), `step ${count}`);
    }
  }
});

test("the generated sessions reached, between them, every decision of the rule", () => {
  const expectedDecisions = ["a shared timestamp", "nothing after it", "edits that count for nothing", "the turn in progress", "neither a tool call nor text would be left", "a compaction alone", "an edit and a compaction", "an unsigned item stays",
    "a turn whose first or last answer has no entry of its own", "an edit of an entry before the turn", "an edit that an answer of the turn follows", "an edit of the turn's own entries, beside an answer that keeps a block",
    "an edit of the turn's own entries, after the answer kept for the turn", "kept for the turn"];
  assert.deepEqual(expectedDecisions.filter((what) => !decisions.has(what)), [], JSON.stringify([...decisions]));
});
