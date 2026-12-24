import assert from "node:assert/strict";
import { test } from "node:test";
import { BaboonCodecContext } from "@ponygirls/reins-api/BaboonSharedRuntime.js";
import { ClientFrame, ClientFrame_Publish, ClientFrame_Transcript } from "@ponygirls/reins-api/reins/api/ClientFrame.js";
import type { Entry } from "@ponygirls/reins-api/reins/api/Entry.js";
import { EntryKind } from "@ponygirls/reins-api/reins/api/EntryKind.js";
import { Bridge, DRAINED_BYTES, TIMING } from "../src/bridge.ts";
import { MemoryClock, MemoryConnection, MemorySession, MemoryTransport } from "../src/memory.ts";
import { encode, MAX_FRAME_BYTES } from "../src/protocol.ts";
import { FirstPrompt, lastSpoken, LIMITS, lines, TranscriptFeed } from "../src/transcript.ts";
import type { SessionEntry } from "@earendil-works/pi-coding-agent";

const shown = (session: MemorySession, id: string) => lines(session.sessionManager.getEntry(id)!);
const texts = (entries: readonly { text: string }[]) => entries.map(entry => entry.text);

test("a journal entry shows the conversation: who spoke, which tool ran and how it ended; nothing of pi's bookkeeping", () => {
  const session = new MemorySession();
  const said = (message: Record<string, unknown>) => shown(session, session.append({ type: "message", message }));
  assert.deepEqual(said({ role: "user", content: [{ type: "text", text: "look at this" }, { type: "image", data: "AAAA", mimeType: "image/png" }] })
    .map(e => [e.kind, e.text]), [[EntryKind.User, "look at this\n[image]"]]);
  const turn = said({ role: "assistant", stopReason: "toolUse", content: [
    { type: "thinking", thinking: "the file first", thinkingSignature: "opaque-signature" }, { type: "thinking", thinking: "", redacted: true },
    { type: "text", text: "Reading it." }, { type: "toolCall", id: "call-1", name: "bash", arguments: { command: "ls -la", timeout: 30 } }] });
  assert.deepEqual(turn.map(e => [e.kind, e.label, e.text]), [[EntryKind.Thinking, "", "the file first"],
    [EntryKind.Assistant, "", "Reading it."], [EntryKind.Call, "bash", "command: ls -la\ntimeout: 30"]]);
  const [failure] = said({ role: "toolResult", toolCallId: "call-1", toolName: "bash", isError: true, content: [{ type: "text", text: "no such file" }] });
  assert.deepEqual([failure.kind, failure.label, failure.text, failure.failed], [EntryKind.Output, "bash", "no such file", true]);
  assert.equal(said({ role: "toolResult", toolName: "read", isError: false, content: [{ type: "text", text: "ok" }] })[0].failed, false);
  assert.deepEqual(said({ role: "assistant", stopReason: "error", errorMessage: "overloaded", content: [] }).map(e => [e.kind, e.label, e.text, e.failed]),
    [[EntryKind.Note, "error", "overloaded", true]]);
  assert.deepEqual(said({ role: "bashExecution", command: "make", output: "failed\n", exitCode: 2, cancelled: false }).map(e => [e.kind, e.text, e.failed]),
    [[EntryKind.Call, "make", false], [EntryKind.Output, "failed", true]]);
  // Of a summary entry only the summary is shown, whatever else pi or an extension stored with it.
  const prompt = "SECRET SYSTEM PROMPT";
  assert.deepEqual(shown(session, session.append({ type: "compaction", summary: "earlier work", firstKeptEntryId: "0", tokensBefore: 9,
    systemMessage: prompt, details: { note: prompt } })).map(e => [e.kind, e.label, e.text]), [[EntryKind.Note, "compaction", "earlier work"]]);
  assert.deepEqual(shown(session, session.append({ type: "branch_summary", summary: "the other attempt", fromId: "0", details: { note: prompt } }))
    .map(e => [e.kind, e.label, e.text]), [[EntryKind.Note, "branch summary", "the other attempt"]]);
  assert.deepEqual(shown(session, session.append({ type: "custom_message", customType: "inbox-notice", content: "Q1 answered", display: true, details: prompt }))
    .map(e => [e.label, e.text]), [["inbox-notice", "Q1 answered"]]);
  assert.deepEqual(said({ role: "custom", customType: "notice", content: [{ type: "text", text: "shown by pi" }], display: true, details: prompt })
    .map(e => [e.kind, e.label, e.text]), [[EntryKind.Note, "notice", "shown by pi"]]);

  for (const hidden of [
    { type: "message", message: { role: "system", content: prompt, sections: { preamble: prompt }, toolsAdded: [{ name: "bash", description: prompt }] } },
    { type: "custom_message", customType: "context", content: prompt, display: false },
    { type: "message", message: { role: "custom", customType: "context", content: prompt, display: false } },
    { type: "custom", customType: "ponygirls.reins.settings", data: { note: prompt } },
    { type: "label", targetId: "0", label: prompt }, { type: "session_info", name: prompt },
    { type: "model_change", provider: prompt, modelId: prompt }, { type: "thinking_level_change", thinkingLevel: prompt },
    { type: "usage", usage: { note: prompt } }, { type: "context_edit", edits: [prompt] },
    { type: "message", message: { role: "invented", content: prompt } },
  ] as const) assert.deepEqual(shown(session, session.append(hidden)), []);
  // A journal can be imported or damaged: an entry of an unexpected shape shows nothing rather than failing the bridge.
  for (const odd of [{ type: "message" }, { type: "message", message: null }, { type: "message", message: { role: "assistant", content: "text" } },
    { type: "message", message: { role: "user", content: [null, 7, { type: "text" }] } }] as const) assert.deepEqual(shown(session, session.append(odd)), []);
});

test("a long text keeps its beginning and its end within the server's limit; what a terminal wrote becomes plain text the wire can carry", () => {
  const session = new MemorySession();
  const answer = "BEGIN " + "🐴".repeat(LIMITS.text) + " END";
  const [long] = shown(session, session.say("assistant", answer));
  assert.ok(long.cut && long.text.length <= LIMITS.text && long.text.isWellFormed());
  assert.ok(long.text.startsWith("BEGIN ") && long.text.endsWith(" END"));
  const mark = /\n… (\d+) characters omitted …\n/.exec(long.text)!;
  assert.equal(long.text.length - mark[0].length + Number(mark[1]), answer.length);
  const [short] = shown(session, session.say("assistant", "🐴".repeat(LIMITS.text / 2)));
  assert.equal(short.cut, false);

  const dirty = "\x1b[31mred\x1b[0m \x1b]0;title\x07plain\r\nnext\rlast\0 \ud83d lone \x07bell\ttab";
  const output = shown(session, session.append({ type: "message", message: { role: "toolResult", toolName: "ba\x1b[1msh\n", isError: false,
    content: [{ type: "text", text: dirty }] } }));
  assert.equal(output[0].text, "red plain\nnext\nlast \ufffd lone bell\ttab");
  assert.equal(output[0].label, "bash");
  // A name of any length fits the label the server takes.
  const [named] = shown(session, session.append({ type: "message", message: { role: "toolResult", toolName: "🐴".repeat(LIMITS.label), isError: false, content: [] } }));
  assert.ok(named.label.length <= LIMITS.label && named.label.isWellFormed() && named.label.startsWith("🐴"));
  // The time of an entry is a time or nothing, whatever an imported journal says.
  const [untimed] = shown(session, session.append({ type: "message", timestamp: "\0 never", message: { role: "user", content: "when?" } }));
  const [timed] = shown(session, session.append({ type: "message", timestamp: "2026-03-04T01:02:03+01:00", message: { role: "user", content: "then" } }));
  assert.deepEqual([untimed.at, timed.at], ["", "2026-03-04T00:02:03.000Z"]);
  assert.doesNotThrow(() => encode(new ClientFrame_Transcript(true, [...output, untimed, timed])));
  // Megabytes of output cost time in proportion to their size: this run of blanks took a backtracking pattern seconds.
  const blanks = `first${" ".repeat(100_000)}\n${"\t".repeat(100_000)}last${" ".repeat(100_000)}`;
  const started = performance.now();
  const [padded] = shown(session, session.append({ type: "message", message: { role: "toolResult", toolName: "read", isError: false,
    content: [{ type: "text", text: blanks }] } }));
  assert.ok(performance.now() - started < 1_000);
  assert.ok(padded.text.startsWith("first") && padded.text.endsWith("last") && padded.text.length <= LIMITS.aside);
  // Megabytes of blank lines before the first word are an output like any other: a pattern that repeats a group
  // for each of them exhausts the engine's stack.
  const [late] = shown(session, session.append({ type: "message", message: { role: "toolResult", toolName: "bash", isError: false,
    content: [{ type: "text", text: `${" \t\n".repeat(8_000_000)}  indented\nlast \n \n` }] } }));
  assert.equal(late.text, "  indented\nlast");
  // A huge argument does not hide the ones after it.
  const [call] = shown(session, session.append({ type: "message", message: { role: "assistant", content: [
    { type: "toolCall", name: "write", arguments: { content: "x".repeat(50_000), path: "/tmp/out" } }] } }));
  assert.ok(call.text.endsWith("path: /tmp/out") && call.text.length <= LIMITS.aside);
});

test("a reader gets the branch's tail once, then only what was added; another branch starts over", () => {
  const session = new MemorySession(), feed = new TranscriptFeed(session.sessionManager);
  assert.deepEqual(feed.poll(), { reset: true, entries: [] });
  assert.equal(feed.poll(), null);
  session.say("user", "one");
  const fork = session.say("assistant", "two");
  const first = feed.poll();
  assert.deepEqual([first?.reset, texts(first!.entries)], [false, ["one", "two"]]);
  // Bookkeeping entries move the leaf without adding anything to show; what follows them is still only the new part.
  session.appendEntry("some.extension", { state: 1 });
  assert.equal(feed.poll(), null);
  session.say("user", "three");
  session.appendEntry("some.extension", { state: 2 });
  const next = feed.poll();
  assert.deepEqual([next?.reset, texts(next!.entries)], [false, ["three"]]);
  assert.equal(feed.poll(), null);

  // /tree back to "two", then another continuation: the abandoned branch is not part of the tail any more.
  session.leaf = fork;
  session.say("user", "another way");
  const branched = feed.poll();
  assert.deepEqual([branched?.reset, texts(branched!.entries)], [true, ["one", "two", "another way"]]);
  session.leaf = fork;
  const back = feed.poll();
  assert.deepEqual([back?.reset, texts(back!.entries)], [true, ["one", "two"]]);

  // A second reader of the same journal starts from the beginning, whatever the first one has sent.
  assert.deepEqual(texts(new TranscriptFeed(session.sessionManager).poll()!.entries), ["one", "two"]);
  // The first step replaces whatever the receiver holds, also for a journal whose first entry names no parent.
  const rootless = { type: "message", id: "a", timestamp: new Date(0).toISOString(), message: { role: "user", content: "rootless" } };
  const imported = new TranscriptFeed({ getLeafId: () => "a", getEntry: id => id === "a" ? rootless as SessionEntry : undefined });
  assert.deepEqual([imported.poll()?.reset, imported.poll()], [true, null]);
});

test("the tail is bounded: the newest entries only, and a burst larger than the tail replaces it instead of extending it", () => {
  const session = new MemorySession(), feed = new TranscriptFeed(session.sessionManager);
  for (let n = 0; n < LIMITS.entries + 30; n++) session.say("assistant", `line ${n}`);
  const start = feed.poll()!;
  assert.equal(start.reset, true);
  assert.deepEqual(texts(start.entries), Array.from({ length: LIMITS.entries }, (_, n) => `line ${n + 30}`));
  for (let n = 0; n < LIMITS.entries + 5; n++) session.say("assistant", `burst ${n}`);
  const burst = feed.poll()!;
  assert.equal(burst.reset, true);
  assert.deepEqual([burst.entries.length, burst.entries[0].text, burst.entries.at(-1)!.text], [LIMITS.entries, "burst 5", `burst ${LIMITS.entries + 4}`]);
  session.say("assistant", "after");
  assert.deepEqual(feed.poll(), { reset: false, entries: shown(session, session.leaf!) });

  // Size bounds it as well: large entries leave room for fewer, still the newest.
  const large = new MemorySession(), sized = new TranscriptFeed(large.sessionManager);
  for (let n = 0; n < 100; n++) large.say("assistant", `${String(n).padStart(3, "0")} ${"я".repeat(LIMITS.text)}`);
  const kept = sized.poll()!;
  const weight = (entries: readonly Entry[]) => entries.reduce((sum, entry) => sum + entry.text.length + entry.label.length + entry.at.length, 0);
  assert.ok(weight(kept.entries) <= LIMITS.size && weight(kept.entries) + LIMITS.text > LIMITS.size);
  assert.ok(kept.entries.at(-1)!.text.startsWith("099") && kept.entries.every(entry => entry.cut));

  // A whole tail is one frame, so it has to fit the wire at its largest: as many entries as a tail holds, as much
  // text as it holds, every character three bytes long.
  const full = new MemorySession(), widest = new TranscriptFeed(full.sessionManager);
  const each = Math.floor(LIMITS.size / LIMITS.entries) - new Date(0).toISOString().length;
  for (let n = 0; n < LIMITS.entries + 1; n++) full.say("assistant", "語".repeat(each));
  const whole = widest.poll()!;
  assert.equal(whole.entries.length, LIMITS.entries);
  assert.ok(weight(whole.entries) > LIMITS.size - LIMITS.entries && whole.entries.every(entry => !entry.cut));
  assert.ok(Buffer.byteLength(encode(new ClientFrame_Transcript(true, [...whole.entries]))) < MAX_FRAME_BYTES);
});

test("a session is called by the beginning of its first prompt: its text on one line, found once and never another", () => {
  const session = new MemorySession(), first = new FirstPrompt();
  let copies = 0;
  // What reading the journal costs: pi copies all of it on every getEntries().
  const journal = { ...session.sessionManager, getEntries: () => { copies++; return session.sessionManager.getEntries(); } };
  assert.equal(first.read(journal), "");
  // Neither bookkeeping, nor a reply, nor a prompt that is only an image is the first prompt.
  session.appendEntry("ponygirls.reins.settings", { version: 1 });
  session.say("assistant", "a reply before any prompt");
  session.append({ type: "message", message: { role: "user", content: [{ type: "image", data: "AAAA", mimeType: "image/png" }] } });
  assert.equal(first.read(journal), "");
  session.append({ type: "message", message: { role: "user", content: [{ type: "text", text: "  Fix the\n\nimporter \x1b[1mnow\x1b[0m " }, { type: "image", data: "AAAA", mimeType: "image/png" }] } });
  assert.equal(first.read(journal), "Fix the importer now");
  session.say("user", "a later prompt");
  session.leaf = null;
  session.say("user", "a prompt on another branch");
  assert.equal(first.read(journal), "Fix the importer now");
  // Once found, the journal is not read for it again; while there is none, only when the journal grew.
  const read = copies;
  for (let n = 0; n < 5; n++) first.read(journal);
  assert.equal(copies, read);
  const empty = new MemorySession(), none = new FirstPrompt();
  let scans = 0;
  const idle = { ...empty.sessionManager, getEntries: () => { scans++; return empty.sessionManager.getEntries(); } };
  for (let n = 0; n < 5; n++) none.read(idle);
  assert.equal(scans, 1);

  const long = new MemorySession();
  long.say("user", `${"word ".repeat(LIMITS.title)}end`);
  const title = new FirstPrompt().read(long.sessionManager);
  assert.ok(title.length === LIMITS.title && title.startsWith("word word") && title.endsWith("…"));

  // A first prompt of which nothing is left to show is still the first: a later one never takes its place.
  const blank = new MemorySession();
  blank.say("user", " \n\t ");
  blank.say("user", "a second prompt, which is not the first");
  assert.equal(new FirstPrompt().read(blank.sessionManager), "");
  // Much space before its words is not its beginning.
  const padded = new MemorySession();
  padded.say("user", `${" ".repeat(LIMITS.title * 20)}after much space`);
  assert.equal(new FirstPrompt().read(padded.sessionManager), "after much space");
  // Several images without a word are no prompt to call a session by, as in pi.
  const pictures = new MemorySession(), image = { type: "image", data: "AAAA", mimeType: "image/png" };
  pictures.append({ type: "message", message: { role: "user", content: [image, image] } });
  pictures.say("user", "the first words");
  assert.equal(new FirstPrompt().read(pictures.sessionManager), "the first words");
});

test("a session rests since someone last spoke on its branch: its newest prompt or reply, not pi's bookkeeping after it", () => {
  const session = new MemorySession();
  assert.equal(lastSpoken(session.sessionManager), null);
  session.appendEntry("ponygirls.reins.settings", { version: 1 });
  assert.equal(lastSpoken(session.sessionManager), null);
  const prompt = session.say("user", "first");
  const reply = session.say("assistant", "answer");
  session.append({ type: "message", message: { role: "toolResult", toolName: "read", content: [] } });
  session.appendEntry("ponygirls.reins.remote", { version: 1 });
  const time = (id: string) => new Date(session.sessionManager.getEntry(id)!.timestamp).toISOString();
  assert.deepEqual(lastSpoken(session.sessionManager), { at: time(reply) });
  // The session moved to an earlier point of its tree: what was said after it is not on this branch.
  session.leaf = prompt;
  assert.deepEqual(lastSpoken(session.sessionManager), { at: time(prompt) });
  assert.notEqual(time(prompt), time(reply));
  // A message's own time comes before its entry's, as in pi.
  const own = Date.UTC(2026, 0, 2), dated = "2026-03-04T00:02:00.000Z";
  const saying = (timestamp: unknown, at: unknown) => { session.append({ type: "message", timestamp, message: { role: "user", content: "hello", timestamp: at } } as never); return lastSpoken(session.sessionManager); };
  assert.deepEqual(saying("damaged", own), { at: new Date(own).toISOString() });
  // A number that is no time (a finite one beyond what a date holds) is none: the entry's own time stands.
  for (const none of [8640000000000001, Infinity, NaN]) assert.deepEqual(saying(dated, none), { at: dated });
  // Someone spoke, at a time the journal does not tell: that is not "nobody spoke".
  assert.deepEqual(saying("damaged", undefined), { at: undefined });
  // An imported journal can name an entry as its own ancestor, or one it does not hold: the way up is walked once,
  // and nothing is told of who spoke. One that ends at its root without a word says that nobody did.
  const walked = (parent: (id: string) => string | null, held: (id: string) => boolean = () => true) => {
    let steps = 0;
    const entry = (id: string) => ({ type: "custom", customType: "note", id, parentId: parent(id), timestamp: dated }) as SessionEntry;
    return lastSpoken({ getLeafId: () => "a", getEntry: id => { if (++steps > 100) throw new Error("walked in a circle"); return held(id) ? entry(id) : undefined; } });
  };
  assert.deepEqual(walked(id => id === "a" ? "b" : "a"), { at: undefined });
  assert.deepEqual(walked(() => "b", id => id === "a"), { at: undefined });
  assert.equal(walked(() => ""), null);
  assert.equal(walked(() => null), null);
  // Pi follows whatever an imported journal uses for ids, numbers too, and ends a branch at an entry without a
  // parent: who spoke there is told as pi would find them.
  const numbered = new Map<unknown, SessionEntry>([
    [1, { type: "message", id: 1, parentId: null, timestamp: "2026-01-02T00:00:00.000Z", message: { role: "user", content: "hello" } } as never],
    ["b", { type: "session_info", id: "b", parentId: 1, timestamp: "2026-01-03T00:00:00.000Z", name: "example" } as never],
  ]);
  assert.deepEqual(lastSpoken({ getLeafId: () => "b", getEntry: id => numbered.get(id) }), { at: "2026-01-02T00:00:00.000Z" });
});

function setup() {
  const clock = new MemoryClock(), transport = new MemoryTransport(), session = new MemorySession();
  const bridge = new Bridge(session, { transport, clock, credentials: () => ({ url: "ws://127.0.0.1", token: "dummy" }),
    project: () => ({ host: "machine", user: "ada", cwd: "~/repo", project: "repo", projectKey: "c".repeat(64), openInbox() { throw new Error("Unavailable inbox"); } }) });
  const sent = (socket: MemoryConnection) => socket.sent.map(text => ClientFrame.jsonCodec().decode(BaboonCodecContext.Default, JSON.parse(text)));
  const tails = (socket: MemoryConnection) => sent(socket).filter(frame => frame instanceof ClientFrame_Transcript)
    .map(frame => [frame.reset, texts(frame.entries)] as const);
  const open = () => { const socket = transport.sockets.at(-1)!; socket.accept(); return socket; };
  return { bridge, session, clock, transport, sent, tails, open };
}

test("a connected session sends its tail on every connection, then what follows; a session that left sends nothing", () => {
  const f = setup();
  f.session.say("user", "before any connection");
  f.session.flags.prompts = true;
  f.bridge.start();
  const first = f.open();
  // The session is announced first: the server keeps a tail only for a session it lists.
  const [announcement, ...rest] = f.sent(first);
  assert.ok(announcement instanceof ClientFrame_Publish && announcement.presence.prompts);
  assert.ok(rest.length > 0 && rest.every(frame => frame instanceof ClientFrame_Transcript));
  assert.deepEqual(f.tails(first), [[true, ["before any connection"]]]);

  f.session.say("assistant", "an answer");
  f.clock.advance(TIMING.pollMs);
  f.clock.advance(TIMING.pollMs);
  assert.deepEqual(f.tails(first), [[true, ["before any connection"]], [false, ["an answer"]]]);

  // The connection is lost: the server has dropped what it held, so the next one is sent the tail again.
  first.close();
  f.session.say("user", "while disconnected");
  f.clock.advance(TIMING.retryMs);
  const second = f.open();
  assert.deepEqual(f.tails(second), [[true, ["before any connection", "an answer", "while disconnected"]]]);

  // With its grants off the session leaves; what it says then goes nowhere.
  f.session.flags.prompts = false;
  f.bridge.refresh();
  assert.equal(second.isOpen(), false);
  const sockets = f.transport.sockets.length;
  f.session.say("assistant", "not sent");
  f.clock.advance(TIMING.pollMs);
  assert.equal(f.transport.sockets.length, sockets);
  assert.deepEqual(f.tails(second), [[true, ["before any connection", "an answer", "while disconnected"]]]);
  f.bridge.stop();
});

test("the tail waits for a socket that has not drained, then what is newest is sent; the rest of the link goes on", () => {
  const f = setup();
  f.session.flags.prompts = true;
  f.bridge.start();
  const socket = f.open();
  assert.deepEqual(f.tails(socket), [[true, []]]);
  socket.pending = DRAINED_BYTES + 1;
  f.session.say("user", "first");
  f.session.label = "renamed";
  f.clock.advance(TIMING.pollMs);
  f.session.say("assistant", "second");
  f.clock.advance(TIMING.pollMs);
  const waiting = f.sent(socket).at(-1);
  assert.ok(waiting instanceof ClientFrame_Publish && waiting.presence.name === "renamed");
  assert.equal(f.tails(socket).length, 1);
  socket.pending = DRAINED_BYTES;
  f.clock.advance(TIMING.pollMs);
  assert.deepEqual(f.tails(socket), [[true, []], [false, ["first", "second"]]]);
  f.bridge.stop();
});

test("a journal that cannot be read leaves the server with nothing of it and is read again from its start; prompts go on", () => {
  const f = setup();
  let unreadable = true;
  f.session.tail = () => {
    const feed = new TranscriptFeed(f.session.sessionManager);
    return { poll: () => { if (unreadable) throw new Error("unreadable"); return feed.poll(); } };
  };
  f.session.say("user", "kept on the host");
  f.session.flags.prompts = true;
  f.bridge.start();
  const socket = f.open();
  assert.ok(f.bridge.connection().presence?.prompts);
  assert.equal(f.bridge.status, "transcript-error");
  socket.events.received(JSON.stringify({ Dispatch: { ticket: "1", command: { Prompt: { text: "still served" } } } }));
  assert.deepEqual(f.session.prompts, ["still served"]);
  assert.deepEqual(f.tails(socket), []);

  unreadable = false;
  f.clock.advance(TIMING.pollMs);
  assert.equal(f.bridge.status, "online");
  assert.deepEqual(f.tails(socket), [[true, ["kept on the host"]]]);

  // A reading that fails later would leave the server showing a tail that may be of a branch the session has left:
  // the server is told once to hold nothing, and the next reading that succeeds sends the tail anew.
  unreadable = true;
  f.session.say("assistant", "missed");
  f.clock.advance(TIMING.pollMs);
  f.clock.advance(TIMING.pollMs);
  assert.deepEqual([f.bridge.status, socket.isOpen()], ["transcript-error", true]);
  assert.deepEqual(f.tails(socket), [[true, ["kept on the host"]], [true, []]]);
  // A poll that reads nothing because the socket has not drained changes neither: the journal is still not read,
  // and the server is not told again.
  socket.pending = DRAINED_BYTES + 1;
  f.clock.advance(TIMING.pollMs);
  assert.equal(f.bridge.status, "transcript-error");
  socket.pending = 0;
  f.clock.advance(TIMING.pollMs);
  assert.deepEqual([f.bridge.status, f.tails(socket).length], ["transcript-error", 2]);
  unreadable = false;
  f.clock.advance(TIMING.pollMs);
  assert.deepEqual(f.tails(socket).at(-1), [true, ["kept on the host", "missed"]]);
  f.bridge.stop();
});
