import assert from "node:assert/strict";
import test from "node:test";
import { SessionManager } from "@earendil-works/pi-coding-agent";
import { stripStaleThinking } from "../src/stale-thinking.ts";
import { assistant } from "./fixtures.mjs";

const ANTHROPIC = "anthropic-messages";
const OTHER_API = "openai-responses";
const REPORT = "anthropic_input_transformations";
const DROPPED = "thinking_dropped";
const TURN_ROLES = ["assistant", "toolResult", "system"];
const thinking = (label) => ({ type: "thinking", thinking: label, thinkingSignature: `signature of ${label}` });
const redacted = (label) => ({ ...thinking(label), redacted: true });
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
/** The messages of the session's context, as pi copies them for the `context` handlers. */
const requestOf = (manager) => structuredClone(manager.buildSessionProjection().messages);
const isObject = (value) => typeof value === "object" && value !== null;
/** The thinking blocks a request holds, by their labels. */
const thoughtsOf = (messages) => messages.flatMap((message) => isObject(message) && message.role === "assistant" && Array.isArray(message.content)
  ? message.content.filter((item) => isObject(item) && item.type === "thinking").map((item) => item.thinking) : []);
/**
 * What `stripStaleThinking` makes of a request: the number it returns, the thinking blocks left, and the messages whose
 * `content` is another array than before. Whatever it does, the list holds the message objects it held, and the
 * number is that of the blocks gone.
 */
function stripped(branch, messages) {
  const given = messages.map((message) => ({ message, content: isObject(message) ? message.content : undefined }));
  const before = thoughtsOf(messages).length;
  const removed = stripStaleThinking(branch, messages);
  assert.equal(messages.length, given.length, "no message is added or removed");
  for (const [index, message] of messages.entries()) assert.equal(message, given[index].message, `message ${index} is the object it was`);
  assert.equal(removed, before - thoughtsOf(messages).length, "the number returned is that of the blocks gone");
  return { removed, thoughts: thoughtsOf(messages), replaced: given.filter(({ message, content }) => isObject(message) && message.content !== content).map(({ message }) => message) };
}
const strippedIn = (manager) => stripped(manager.getBranch(), requestOf(manager));

test("without an edit, a compaction or a report nothing is touched", () => {
  const s = session();
  s.user("first"); s.answer(thinking("a"), call("one")); s.result("one"); s.answer(thinking("b"), text("done"));
  s.user("second"); s.answer(redacted("c"), text("done"));
  s.user("third"); s.answer(text("last"));
  assert.deepEqual(strippedIn(s.manager), { removed: 0, thoughts: ["a", "b", "c"], replaced: [] });
});

test("an edit of a message before an answer of a finished turn takes the answer's thinking blocks and nothing else", () => {
  const s = session();
  s.user("first"); const target = s.answer(thinking("of the edited answer"), call("one")); s.result("one");
  const stale = s.answer(thinking("stale"), text("prose"), redacted("stale and redacted"), call("two")); s.result("two");
  s.answer(text("stale too, with nothing to take"));
  const bare = s.answer(thinking("stale, and all the answer holds"));
  s.user("second"); s.answer(thinking("last answer"), text("done"));
  s.edit(target);
  const messages = requestOf(s.manager);
  const run = stripped(s.manager.getBranch(), messages);
  assert.deepEqual([run.removed, run.thoughts], [3, ["of the edited answer", "last answer"]]);
  const [answer, emptied] = [stale, bare].map((id) => messages.find((message) => message.timestamp === s.manager.getEntry(id).message.timestamp));
  assert.deepEqual(answer, { ...s.manager.getEntry(stale).message, content: [text("prose"), call("two")] }, "the other blocks in their order, every other property as it was");
  assert.deepEqual(emptied.content, [], "an answer left without content stays in the request");
  assert.deepEqual(run.replaced, [answer, emptied], "only the stripped answers have another content array");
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

test("an edit counts only when its target is a message entry of the branch that stands before the answer", () => {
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
  const run = strippedIn(s.manager);
  assert.deepEqual([run.removed, run.thoughts], [1, ["after the compaction"]]);
});

test("a reported drop makes every answer up to the reporting one stale; another diagnostic has no effect", () => {
  const s = session();
  s.user("first"); s.answer(thinking("before the report"), text("done"));
  s.user("second"); s.answerWith({ diagnostics: [report("another change", DROPPED)] }, thinking("with the report"), text("done"));
  assert.deepEqual(strippedIn(s.manager).thoughts, ["with the report"], "the reporting answer is the turn in progress");
  s.user("third"); s.answer(thinking("after the report"), text("done"));
  s.user("fourth"); s.answer(text("last"));
  assert.deepEqual(strippedIn(s.manager).thoughts, ["after the report"]);

  const withoutEffect = {
    "a report of other changes only": [report("another change")],
    "a report with an empty list": [report()],
    "a diagnostic of another type": [{ ...report(DROPPED), type: "openai_input_transformations" }],
  };
  for (const [name, diagnostics] of Object.entries(withoutEffect)) {
    const other = session();
    other.user("first"); other.answer(thinking("earlier"), text("done"));
    other.user("second"); other.answerWith({ diagnostics }, thinking("with the diagnostic"), text("done"));
    other.user("third"); other.answer(text("last"));
    assert.deepEqual(strippedIn(other.manager), { removed: 0, thoughts: ["earlier", "with the diagnostic"], replaced: [] }, name);
  }
});

test("an answer of another api is never touched, and its report counts for nothing", () => {
  const s = session();
  s.user("first"); s.answer(thinking("before the target"), call("one")); const target = s.result("one");
  s.answerWith({ api: OTHER_API, diagnostics: [report(DROPPED)] }, thinking("of another api"), text("done"));
  s.answer(thinking("stale"), text("done"));
  s.user("second"); s.answer(text("last"));
  s.edit(target);
  // Were the other api's report counted, the answer before it would be stale as well.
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
  // Stale by an edit: the control loses its block.
  const edited = session();
  edited.user("first"); edited.answer(call("one")); const target = edited.result("one");
  const stamp = edited.manager.getEntry(edited.answer(thinking("stale"), text("done"))).message.timestamp;
  edited.user("second"); edited.answer(text("last"));
  edited.edit(target);
  const inRequest = (messages) => messages.find((message) => isObject(message) && message.timestamp === stamp);
  const inBranch = (branch) => branch.find((entry) => entry.type === "message" && entry.message.timestamp === stamp);
  const damaged = (damage) => {
    // A damaged branch is a copy, as a session read again from its file is: the session's own entries stay sound.
    const branch = structuredClone(edited.manager.getBranch()); const messages = requestOf(edited.manager);
    damage(messages, branch);
    return stripped(branch, messages);
  };
  assert.deepEqual(damaged(() => {}).thoughts, [], "the control");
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
  for (const [name, damage] of Object.entries(untouched)) {
    const run = damaged(damage);
    assert.deepEqual([run.removed, run.replaced], [0, []], name);
  }
  // What is no thinking block stays where it is, whatever it is.
  const messages = requestOf(edited.manager);
  inRequest(messages).content = [null, thinking("stale"), "prose", 7, text("done")];
  messages.push(null);
  assert.equal(stripped(edited.manager.getBranch(), messages).removed, 1);
  assert.deepEqual(inRequest(messages).content, [null, "prose", 7, text("done")]);

  // Stale by a report only: a diagnostic of another shape reports nothing.
  const reported = (diagnostics) => {
    const s = session();
    s.user("first"); s.answer(thinking("earlier"), text("done"));
    s.user("second"); s.answerWith({ diagnostics }, text("done"));
    s.user("third"); s.answer(text("last"));
    return strippedIn(s.manager).thoughts;
  };
  assert.deepEqual(reported([report(DROPPED)]), [], "the control");
  const shapes = ["a string", 7, {}, [null], [DROPPED], [7], [{ type: REPORT }], [{ type: REPORT, details: null }], [{ type: REPORT, details: DROPPED }],
    [{ type: REPORT, details: {} }], [{ type: REPORT, details: { transformations: null } }], [{ type: REPORT, details: { transformations: DROPPED } }],
    [{ type: REPORT, details: { transformations: { type: DROPPED } } }], [{ type: REPORT, details: { transformations: [null, DROPPED, 7, {}, { type: null }, [{ type: DROPPED }]] } }],
    [{ details: { transformations: [{ type: DROPPED }] } }]];
  for (const diagnostics of shapes) assert.deepEqual(reported(diagnostics), ["earlier"], JSON.stringify(diagnostics));
});

test("the walk ends at the entry the latest compaction keeps first, or at the root when the branch has no such entry", () => {
  /** One session whose latest compaction names `firstKept(the id of the answer before it)`, and what a walk of it reads and leaves. */
  const walk = (firstKept) => {
    const s = session();
    s.user("first"); s.answerWith({ timestamp: 900 }, thinking("summarised away"), call("one")); const early = s.result("one");
    s.edit(early);
    s.manager.appendCompaction("an earlier summary", early, 1000);
    s.user("second"); const answer = s.answer(thinking("kept by the compaction"), text("done"));
    s.manager.appendCompaction("a summary", firstKept(answer), 1000);
    s.user("third"); s.answerWith({ timestamp: 900 }, thinking("namesake of a summarised answer"), text("done"));
    s.answerWith({ diagnostics: [report(DROPPED)] }, thinking("with a report"), text("done"));
    s.user("fourth"); s.answer(thinking("after the report"), text("done"));
    s.user("fifth"); s.answer(text("last"));
    s.edit(early);
    // An entry is read when any property of it is.
    const read = new Set();
    const branch = s.manager.getBranch();
    const watched = branch.map((entry) => new Proxy(entry, { get(target, key, receiver) { read.add(target); return Reflect.get(target, key, receiver); } }));
    const { thoughts } = stripped(watched, requestOf(s.manager));
    return { thoughts, read: branch.map((entry) => read.has(entry) ? entry.type : null) };
  };
  const tail = ["compaction", "message", "message", "message", "message", "message", "message", "message", "context_edit"];
  // Kept from an answer: it is the last entry read, and stale by the compaction after it. The six entries before it,
  // an edit and an earlier compaction among them, are not read: the earlier answer of the same timestamp is none of
  // the walked part, and the last edit's target neither, so that edit counts for nothing.
  assert.deepEqual(walk((answer) => answer), { thoughts: ["after the report"], read: [null, null, null, null, null, null, "message", ...tail] });
  // A compaction that keeps nothing names itself (pi's form of it): the walk ends there.
  assert.deepEqual(walk(() => null), { thoughts: ["after the report"], read: [null, null, null, null, null, null, null, ...tail] });
  // No entry of that id: the whole branch is walked, past the earlier compaction and what it names, and has the
  // namesake and the last edit's target.
  assert.deepEqual(walk(() => "no such entry"), { thoughts: ["namesake of a summarised answer"], read: ["message", "message", "message", "context_edit", "compaction", "message", "message", ...tail] });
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
  const reports = (entry) => isAnswer(entry) && entry.message.api === ANTHROPIC && Array.isArray(entry.message.diagnostics) &&
    entry.message.diagnostics.some((diagnostic) => diagnostic.type === REPORT && diagnostic.details.transformations.some((item) => item.type === DROPPED));
  return messages.map((message, index) => {
    if (message.role !== "assistant" || message.api !== ANTHROPIC || !message.content.some((item) => item.type === "thinking")) return message;
    const own = part.filter((entry) => isAnswer(entry) && entry.message.timestamp === message.timestamp);
    if (own.length !== 1) { decided(own.length === 0 ? "no entry" : "a shared timestamp"); return message; }
    const at = part.indexOf(own[0]);
    const after = part.slice(at + 1);
    const edits = after.filter((entry) => entry.type === "context_edit");
    const edited = edits.some((entry) => messageAt.has(entry.targetId) && messageAt.get(entry.targetId) < at);
    const compacted = after.some((entry) => entry.type === "compaction");
    const reported = reports(own[0]) || after.some(reports);
    if (!edited && !compacted && !reported) { decided(edits.length > 0 ? "edits that count for nothing" : "nothing after it"); return message; }
    if (index > boundary) { decided("the turn in progress"); return message; }
    if (index === lastAnswer) { decided("the last answer"); return message; }
    decided(edited && !compacted && !reported ? "an edit alone" : compacted && !edited && !reported ? "a compaction alone" : reported && !edited && !compacted ? "a report alone" : "several causes");
    return { ...message, content: message.content.filter((item) => item.type !== "thinking") };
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
      // Now and then an answer has the timestamp of an earlier one, another api, or a diagnostic.
      const timestamp = stamps.length > 0 && random() < 0.03 ? pick(stamps) : ++clock;
      stamps.push(timestamp);
      const diagnostics = pick([[report(DROPPED)], [report("another change", DROPPED)], [report("another change")], [report()], [{ ...report(DROPPED), type: "openai_input_transformations" }]]);
      const content = [...(random() < 0.7 ? [thinking(`thought ${++serial}`)] : []), ...(random() < 0.2 ? [redacted(`thought ${++serial}`)] : []), random() < 0.5 ? text(`prose ${++serial}`) : call(`call-${++serial}`)];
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
    // The context as the session projects it, and as pi hands it to a `context` handler: without the system messages.
    const projection = manager.buildSessionProjection().messages;
    for (const given of [projection, projection.filter((message) => message.role !== "system")]) {
      const messages = structuredClone(given);
      const expected = expectedOf(branch, structuredClone(given), decided);
      stripped(branch, messages);
      assert.deepEqual(messages, expected, `step ${count}`);
    }
  }
  // The generated session reached what it is meant to cover.
  const expectedDecisions = ["a shared timestamp", "nothing after it", "edits that count for nothing", "the turn in progress", "the last answer", "an edit alone", "a compaction alone", "a report alone", "several causes"];
  assert.deepEqual(expectedDecisions.filter((what) => !decisions.has(what)), [], JSON.stringify([...decisions]));
});
