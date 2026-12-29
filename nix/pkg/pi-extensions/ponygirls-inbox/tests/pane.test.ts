import { renderLayoutFrame } from "@earendil-works/pi-tui/dist/layout.js";
/** Behavioral-Active × Blackbox × Group (specified): pane + real Pi widgets.
 * These headless keyboard/render checks complement, not replace, real PTY tests.
 */
import assert from "node:assert/strict";
import test from "node:test";
import type { Theme } from "@earendil-works/pi-coding-agent";
import { VStack, CURSOR_MARKER, visibleWidth, type TUI } from "@earendil-works/pi-tui";
import { InboxPane } from "../src/pane.ts";
import { InboxStoreError, MemoryInboxStore, type Answer, type DiscussionUpdate, type InboxItem, type OperatorAction, type Question, type Resolution } from "../src/store.ts";

const ENTER = "\r", ESC = "\x1b", TAB = "\t", UP = "\x1b[A", DOWN = "\x1b[B";
const SAVE = "\x13", REBASE = "\x12", PGUP = "\x1b[5~", PGDOWN = "\x1b[6~", END = "\x1b[F", HOME = "\x1b[H";
// Each token gets its own 256-colour code so tests can tell which token styled what.
const TOKENS = ["text", "muted", "dim", "accent", "border", "borderMuted", "success", "warning", "error", "mdHeading", "mdLink",
  "mdLinkUrl", "mdCode", "mdCodeBlock", "mdCodeBlockBorder", "mdQuote", "mdQuoteBorder", "mdHr", "mdListBullet"];
const fgCode = (token: string) => `\x1b[38;5;${TOKENS.indexOf(token) + 1}m`;
const SELECTED_BG = "\x1b[48;5;236m";
const theme = {
  fg: (token: string, s: string) => { assert.ok(TOKENS.includes(token), token); return `${fgCode(token)}${s}\x1b[39m`; },
  bg: (token: string, s: string) => { assert.equal(token, "selectedBg"); return `${SELECTED_BG}${s}\x1b[49m`; },
  bold: (s: string) => `\x1b[1m${s}\x1b[22m`, italic: (s: string) => `\x1b[3m${s}\x1b[23m`,
  underline: (s: string) => `\x1b[4m${s}\x1b[24m`, strikethrough: (s: string) => `\x1b[9m${s}\x1b[29m`,
} as unknown as Theme;
const plain = (s: string) => s.replaceAll(CURSOR_MARKER, "").replaceAll("\x1b_pi:fc\x07", "").replaceAll("\x1b_pi:/fc\x07", "").replace(/\x1b\[[\d;:]*m/g, "");

function decision(number: number, overrides: Partial<Question> = {}): Question {
  return {
    kind: "question", id: `Q${number}`, number, project: "/projects/pony/.git", question: `Question ${number}?`, context: "**Useful** context.",
    options: ["First option", "Second option"], recommended: [], recommendation: "Prefer the second option.", status: "pending", answer: null,
    revision: 1, createdAt: "2026-01-01T00:00:00.000Z", updatedAt: "2026-01-01T00:00:00.000Z", sessionId: "session", toolCallId: `call-${number}`, activity: [],
    ...overrides,
  };
}

function action(number: number, overrides: Partial<OperatorAction> = {}): OperatorAction {
  return {
    kind: "action", id: `OA${number}`, number, project: "/projects/pony/.git", request: `Merge request ${number}`,
    instructions: "1. Open it.\n2. Press **Merge**.", context: "The next part waits on it.", marker: null, status: "pending", note: null, closedOnMarker: false,
    revision: 1, createdAt: "2026-01-01T00:00:00.000Z", updatedAt: "2026-01-01T00:00:00.000Z", sessionId: "session", toolCallId: `request-${number}`, activity: [],
    ...overrides,
  };
}

function answer(number: number, overrides: Partial<Answer> = {}): Answer {
  return {
    kind: "answer", id: `A${number}`, number, project: "/projects/pony/.git", question: `Why ${number}?`, answer: `Because ${number}.`,
    context: "Pushed the branch.", entryId: `entry-${number}`, status: "unread",
    revision: 1, createdAt: "2026-01-01T00:00:00.000Z", updatedAt: "2026-01-01T00:00:00.000Z", sessionId: "current", toolCallId: `respond-${number}`, activity: [],
    ...overrides,
  };
}

/** What a store does with a resolution, without its validation. */
function resolved(item: InboxItem, resolution: Resolution): InboxItem {
  const revision = item.revision + 1;
  if (item.kind === "answer") return { ...item, revision, status: resolution.status as Answer["status"] };
  if (item.kind === "question") {
    return { ...item, revision, status: resolution.status as Question["status"], answer: resolution.status === "answered" ? resolution.answer : null };
  }
  return { ...item, revision, status: resolution.status as OperatorAction["status"], note: resolution.status === "done" || resolution.status === "dismissed" ? resolution.note : null };
}

interface Write { base: InboxItem; resolution: Resolution; status: Resolution["status"]; answer: string | null; note: string | null }

function open(items: InboxItem[] = [decision(1)], initialId: string | null = null, projectName = "pony", discuss?: (item: InboxItem, update: DiscussionUpdate) => InboxItem) {
  let records = structuredClone(items), height = 40, closed = false, renders = 0;
  let loadError: Error | null = null, saveError: Error | null = null, reloadError: Error | null = null;
  let loaded: InboxItem[] | null = null;
  let revealOutcome: string | null = "Cannot scroll here.";
  const writes: Write[] = [];
  const reveals: string[] = [];
  const tui = { terminal: { get rows() { return height; } }, requestRender: () => { renders++; } } as unknown as TUI;
  const pane = new InboxPane(theme, {
    tui,
    retainedDrafts: new Map(),
    // As the extension hands them out: the same array until the stored items change.
    load: () => { if (loadError) throw loadError; return loaded ??= structuredClone(records); },
    resolve: (base, resolution) => {
      writes.push({ base, resolution, status: resolution.status, answer: resolution.status === "answered" ? resolution.answer : null,
        note: resolution.status === "done" || resolution.status === "dismissed" ? resolution.note : null });
      if (saveError) throw saveError;
      const index = records.findIndex((d) => d.id === base.id);
      if (index < 0 || records[index]!.revision !== base.revision) throw new Error("Stale revision; reload before saving");
      records[index] = resolved(records[index]!, resolution);
      loaded = null;
      loadError = reloadError;
    },
    discuss: (base, update) => {
      if (discuss === undefined) throw new Error("This case does not save discussion updates");
      const saved = discuss(base, update);
      records = records.map((item) => item.id === saved.id ? saved : item);
      loaded = null;
    },
    reveal: (item) => { reveals.push(item.id); if (revealOutcome === null) closed = true; return revealOutcome; },
    requestRender: () => { renders++; }, close: () => { closed = true; },
  }, projectName, initialId, () => height, "current");
  const press = (...keys: string[]) => { for (const key of keys) pane.handleInput(key); };
  const screen = (width = 100) => plain(pane.render(width).join("\n"));
  /** The highlighted tab label in the title rule. */
  const activeTab = (width = 100) => new RegExp(`${SELECTED_BG.replace("[", "\\[")}${fgCode("text").replace("[", "\\[")} (pending \\d+|all)(?: \\d+)? `).exec(pane.render(width)[0])?.[1];
  return {
    pane, press, screen, activeTab, writes, records: () => records, setRecords: (value: InboxItem[]) => { records = structuredClone(value); loaded = null; },
    resize: (rows: number) => { height = rows; }, closed: () => closed, renders: () => renders,
    reloadFails: (error: Error) => { reloadError = error; },
    loadFails: (error: Error | null) => { loadError = error; }, saveFails: (error: Error | null) => { saveError = error; },
    reveals, revealsWith: (outcome: string | null) => { revealOutcome = outcome; },
  };
}

test("creation and modification ages are visible in inbox, history and detail and refresh with time", (t) => {
  t.mock.timers.enable({ apis: ["Date"], now: Date.parse("2026-01-01T02:30:00Z") });
  const h = open([decision(1, { updatedAt: "2026-01-01T02:20:00Z" })]);
  assert.match(h.screen().split("\n")[1]!, /created 2h 30m ago.*modified 10m ago/);
  h.press(ENTER);
  assert.match(h.screen(), /Created\n\s+2h 30m ago/);
  assert.match(h.screen(), /Modified\n\s+10m ago/);
  t.mock.timers.tick(60_000);
  assert.match(h.screen(), /Modified\n\s+11m ago/);
  h.setRecords([decision(1, { status: "answered", answer: "Saved", updatedAt: new Date().toISOString() })]);
  h.press(TAB);
  assert.match(h.screen(), /Modified\n\s+just now/);
  h.press(ESC);
  // Below the all tab's search line.
  assert.match(h.screen().split("\n")[2]!, /modified just now/);
});

test("long questions retain both ages at narrow and wide terminal widths", (t) => {
  t.mock.timers.enable({ apis: ["Date"], now: Date.parse("2026-01-01T02:30:00Z") });
  for (const sessionId of ["current", "other"]) {
    const h = open([decision(1, { question: "界é".repeat(200), sessionId, updatedAt: "2026-01-01T02:20:35Z" })]);
    for (const width of [20, 40, 80, 120]) {
      const lines = h.pane.render(width).map(plain);
      const list = lines.slice(1, lines.findIndex((line, index) => index > 1 && line.includes("─"))).join("\n");
      assert.match(list, /…/, `question ellipsis at ${width}`);
      assert.match(list.replace(/▌/g, "").replace(/\s+/g, " "), /created 2h 30m ago · modified 9m ago/, `ages at ${width}`);
      assert.ok(lines.every((line) => visibleWidth(line) <= width));
    }
    h.press(ENTER);
    assert.match(h.screen(), /2026-01-01 02:20 UTC/);
    assert.doesNotMatch(h.screen(), /02:20:35/);
  }
});

test("pending inbox, wrapped Markdown detail, history toggle, and stable selection after refresh", () => {
  const h = open([decision(1), decision(2), decision(3, { status: "answered", answer: "HISTORY-ANSWER" })]);
  assert.equal(h.activeTab(), "pending 2");
  assert.doesNotMatch(h.screen(), /Question 3|HISTORY-ANSWER/);
  assert.match(h.screen(), /Useful context\./);
  assert.ok(h.pane.render(100).join("\n").includes("\x1b[1mUseful"), "Markdown styling is retained");
  assert.doesNotMatch(h.screen(), /(?:38;5;\d+|39|22)m/, "sanitization must not leak raw SGR fragments");  assert.match(h.screen(), /Recommendation[\s\S]*Prefer the second/);
  h.press(DOWN);
  h.setRecords([decision(9), decision(1), decision(2), decision(3, { status: "answered", answer: "HISTORY-ANSWER" })]);
  assert.match(h.screen(), /▌ Q2/);
  h.press("a", "answer-two", SAVE);
  assert.equal(h.writes[0]!.base.id, "Q2");
  assert.equal(h.writes[0]!.answer, "answer-two");
  h.press(TAB);
  assert.equal(h.activeTab(), "all");
  assert.match(h.screen(), /Q3\s+✓ answered/);
  h.press(TAB);
  assert.doesNotMatch(h.screen(), /Q3/);
  assert.ok(h.renders() > 0);
});

test("only questions originating in this session are marked in pending, history, and detail", () => {
  const items = [decision(1, { sessionId: "current" }), decision(2),
    decision(3, { sessionId: "current", status: "answered", answer: "Saved answer" }),
    decision(4, { status: "dismissed" })];
  const h = open(items);
  assert.match(h.screen(), /Q1\s+\? pending\s+\[this session\]\s+Question 1/);
  assert.match(h.screen(), /Q2\s+\? pending\s+Question 2/);
  h.press(TAB);
  assert.match(h.screen(), /Q3\s+✓ answered\s+\[this session\]\s+Question 3/);
  assert.match(h.screen(), /Q4\s+– dismissed\s+Question 4/);
  h.press(ENTER);
  assert.match(h.screen(), /Q1\s+\? pending\s+\[this session\]/);
  assert.match(h.screen(), /Originating session\n\s+current/);
  const other = open(items, "Q2");
  assert.doesNotMatch(other.screen(), /\[this session\]/);
  assert.match(other.screen(), /Originating session\n\s+session/);
  for (const width of [20, 40, 80]) {
    assert.ok(h.pane.render(width).every((line) => visibleWidth(line) <= width));
  }
});

test("saving the last pending answer automatically closes the pane", () => {
  for (const mode of ["a", "1"]) {
    for (const initialId of [null, "Q1"]) {
      const h = open([decision(1)], initialId);
      h.press(mode);
      if (mode === "a") h.press("My answer");
      h.press(SAVE);
      assert.equal(h.records()[0]!.status, "answered");
      assert.equal(h.closed(), true, "saving the final pending answer closes without Escape");
    }
  }
});

test("automatic close checks pending questions even in the all tab", () => {
  const h = open([decision(1), decision(2)]);
  h.press(TAB, "1", SAVE);
  assert.equal(h.closed(), false);
  // The all tab lists the newer Q2 above Q1.
  h.press(UP, "1", SAVE);
  assert.equal(h.closed(), true);
});

test("a failed post-save reload keeps the pane open", () => {
  const h = open();
  h.press("1");
  h.reloadFails(new Error("disk unavailable"));
  h.press(SAVE);
  assert.equal(h.records()[0]!.status, "answered");
  assert.equal(h.closed(), false);
  assert.match(h.screen(), /Cannot load the inbox/);
});

test("saving from detail returns to the remaining pending list and preserves history navigation", () => {
  const h = open([decision(1), decision(2), decision(3)], "Q1");
  h.press("1", SAVE);
  assert.equal(h.closed(), false);
  assert.match(h.screen(), /▌ Q2\s+\? pending/);
  assert.match(h.screen(), /Q3\s+\? pending/);
  h.press(DOWN);
  assert.match(h.screen(), /▌ Q3\s+\? pending/, "arrows select questions rather than scrolling obsolete detail");
  const history = open([decision(7, { status: "answered", answer: "Existing answer" })], "Q7");
  history.press("e", "!", SAVE);
  assert.equal(history.closed(), false, "editing history does not complete a pending question");
  assert.equal(history.activeTab(), "all");
  assert.match(history.screen(), /▌ Q7\s+✓ answered/);
  history.press(ESC);
  assert.equal(history.closed(), true);
});

test("shortcut hints and notices use the shared key vocabulary across interaction modes", () => {
  const h = open();
  const check = (expected: RegExp) => {
    assert.match(h.screen(), expected);
    assert.doesNotMatch(h.screen(), /[⎋⇥⌃⇞⇟␣]|\b(?:ctrl|alt|Ctrl|Alt|Esc|Tab)\b/);
  };
  check(/esc close/);
  h.press(ENTER); check(/esc back/);
  h.press("a"); check(/\^S save[\s\S]*\^R reload/);
  h.setRecords([decision(1, { revision: 2 })]); check(/\^R adopts latest/);
  h.press(REBASE); check(/Review before \^S/);
  h.press(ESC, "o", ENTER); check(/\^S saves/);
  h.press(ESC, "d"); check(/\^S confirm dismiss/);
  h.press(ESC, "d", SAVE); check(/tab shows history/);
});

test("narrow inbox retains discussion hints for open items and reopen for history", () => {
  const h = open();
  h.resize(14);
  const hints = (screen: string) => {
    const rows = screen.split("\n");
    return rows.slice(rows.findLastIndex((row) => /^─+$/.test(row)) + 1).flatMap((row) => row.split(/ {2,}/).map((part) => part.split(" ")[0]));
  };
  const openKeys = hints(h.screen(48));
  assert.ok(openKeys.includes("c") && openKeys.includes("b"));
  const history = open([decision(1, { status: "dismissed" })], "Q1");
  history.resize(14);
  const historyKeys = hints(history.screen(48));
  assert.ok(historyKeys.includes("c") && historyKeys.includes("u") && !historyKeys.includes("b"));
});

/** The option that carries the selection band, as the plain text of its first line. */
function chosenLine(h: ReturnType<typeof open>, width = 100): string | undefined {
  const line = h.pane.render(width).find((raw) => raw.startsWith(SELECTED_BG) && /^▌ [ ★] \d+\. /.test(plain(raw)));
  return line === undefined ? undefined : plain(line).trimEnd();
}

test("option numbers and arrows stage an answer; Enter does not save; Ctrl+S explicitly saves", () => {
  const h = open();
  h.press("1", "2", ENTER);
  assert.equal(h.writes.length, 0);
  assert.equal(chosenLine(h), "▌   2. Second option");
  assert.match(h.screen(), /Option 2 chosen\. \^S saves it as the answer; e edits it first\./);
  h.press(SAVE);
  assert.equal(h.writes.length, 1);
  assert.equal(h.writes[0]!.answer, "Second option");
  const many = open([decision(1, { options: Array.from({ length: 9 }, (_, i) => `Choice ${i + 1}`) })]);
  many.press("o", ...Array(6).fill(DOWN), ENTER);
  assert.equal(many.writes.length, 0);
  assert.equal(chosenLine(many), "▌   7. Choice 7");
  many.press(...Array(6).fill(DOWN));
  assert.equal(chosenLine(many), "▌   9. Choice 9", "the choice stops at the last option");
  many.press(...Array(20).fill(UP), "j");
  assert.equal(chosenLine(many), "▌   2. Choice 2", "and at the first; j and k move it as the arrows do");
  many.press(SAVE);
  assert.equal(many.writes[0]!.answer, "Choice 2");
});

// The option used to be chosen in a view of its own, without the question, its context or the recommendation.
test("an option is chosen where it stands: the list, the question and the recommendation stay in view", () => {
  const h = open([decision(1, { recommended: [2] }), decision(2)]);
  const before = h.pane.render(100).map(plain);
  h.press("1");
  const lines = h.pane.render(100).map(plain);
  const rule = (frame: string[]) => frame.findLastIndex((line) => /^─+$/.test(line));
  assert.deepEqual(lines.slice(0, rule(lines)).map((line) => line.trimEnd()),
    before.slice(0, rule(before)).map((line) => line.trimEnd()).map((line) => line === "    1. First option" ? "▌   1. First option" : line),
    "nothing above the hints changes but the band on the chosen option");
  assert.deepEqual(lines.slice(rule(lines) + 1), ["Option 1 chosen. ^S saves it as the answer; e edits it first.", "↑↓/1–9 choose  ^S save  e edit  esc discard"]);
  assert.match(lines.join("\n"), /▌ Q1[\s\S]*\n {2}Q2[\s\S]*\nQuestion\n {2}Question 1\?[\s\S]*\nContext\n[\s\S]*\nRecommendation\n {2}Prefer the second option\./);
  h.press("2");
  assert.equal(chosenLine(h), "▌ ★ 2. Second option", "a recommended option keeps its star under the band");
  h.press("3", "9", "0");
  assert.equal(chosenLine(h), "▌ ★ 2. Second option", "a digit without an option changes nothing");
  h.press(ESC);
  assert.equal(chosenLine(h), undefined);
  assert.deepEqual(h.pane.render(100).map(plain).slice(0, rule(before)), before.slice(0, rule(before)), "discarding leaves the view as it was");
  assert.match(h.screen(), /Draft discarded\./);
  assert.equal(h.writes.length, 0);
  h.press("o");
  assert.equal(chosenLine(h), "▌   1. First option", "o chooses the first option");
  h.press(DOWN, SAVE);
  assert.deepEqual(h.writes.map((write) => [write.base.id, write.status, write.answer]), [["Q1", "answered", "Second option"]]);
  assert.match(h.screen(), /▌ Q2/, "the list moved on to the remaining question");
});

test("an option is chosen in the detail view as well, and e edits the chosen text below the question", () => {
  const h = open([decision(1), decision(2)], "Q1");
  h.press("2");
  const lines = h.pane.render(100).map(plain);
  assert.match(lines[1]!, /^Q1\s+\? pending/);
  assert.doesNotMatch(lines.join("\n"), /Q2/, "the detail view has no list");
  assert.equal(chosenLine(h), "▌   2. Second option");
  h.press("e", "!");
  const editing = h.screen();
  assert.equal(chosenLine(h), undefined);
  assert.match(editing, /Question\n {2}Question 1\?\s*\n[\s\S]*Options\n {4}1\. First option\s*\n {4}2\. Second option[\s\S]*\nAnswer\n─+\nSecond option!/);
  h.press(SAVE);
  assert.equal(h.writes[0]!.answer, "Second option!");
});

test("a chosen option outside the visible part of the preview is brought into view", () => {
  const options = Array.from({ length: 9 }, (_, i) => `Choice ${i + 1}`);
  const h = open([decision(1, { context: Array.from({ length: 30 }, (_, i) => `context-line-${i}`).join("\n\n"), options })]);
  h.resize(16);
  assert.doesNotMatch(h.screen(), /Choice 1/);
  h.press("1");
  assert.equal(chosenLine(h), "▌   1. Choice 1");
  h.press("9");
  assert.equal(chosenLine(h), "▌   9. Choice 9");
  h.press("1");
  assert.equal(chosenLine(h), "▌   1. Choice 1");
  h.press(PGDOWN, PGDOWN, PGDOWN);
  assert.equal(chosenLine(h), undefined, "the page keys still move the preview");
  h.press(UP);
  assert.equal(chosenLine(h), "▌   1. Choice 1", "moving the choice shows it again; it cannot go above the first option");
});

test("recommended options carry a star and the accent colour; other options and unmarked questions are drawn as before", () => {
  const h = open([decision(1, { options: ["Retry three times, then stop", "Stop at once", "Retry `forever`"], recommended: [1, 3] }), decision(2)]);
  const raw = h.pane.render(100);
  const line = (text: string) => raw.find((candidate) => plain(candidate).includes(text))!;
  assert.equal(plain(line("Retry three times")).trimEnd(), "  ★ 1. Retry three times, then stop");
  assert.equal(plain(line("Stop at once")).trimEnd(), "    2. Stop at once");
  assert.equal(plain(line("forever")).trimEnd(), "  ★ 3. Retry forever");
  assert.ok(line("Retry three times").includes(`${fgCode("accent")}★`), "the star is in the accent colour");
  assert.ok(line("Retry three times").includes(`\x1b[1m${fgCode("accent")}Retry three times`), "the recommended text is bold accent");
  assert.ok(!line("Stop at once").includes(fgCode("accent")) && !line("Stop at once").includes("\x1b[1m"), "another option keeps the plain style");
  h.press(DOWN);
  assert.doesNotMatch(h.screen(), /★/, "a question that recommends nothing shows no star");
  assert.match(h.screen(), /Options\n {4}1\. First option\s*\n {4}2\. Second option/);
  const narrow = open([decision(1, { options: ["word ".repeat(30).trim(), "short"], recommended: [1] })]);
  const wrapped = narrow.pane.render(40).map(plain);
  const first = wrapped.findIndex((candidate) => candidate.startsWith("  ★ 1. word"));
  assert.ok(first > 0 && wrapped[first + 1]!.startsWith("       word"), "a wrapped option keeps its gutter");
  assert.ok(wrapped.every((candidate) => visibleWidth(candidate) <= 40));
});

test("an answer is written below the question it answers; the page keys scroll the question, not the text", () => {
  const context = Array.from({ length: 40 }, (_, i) => `context-line-${i}`).join("\n\n");
  const h = open([decision(1, { context, recommendation: "TAIL-MARKER" }), decision(2)]);
  h.resize(30);
  h.press("a", "typed answer");
  const screen = h.screen();
  assert.match(screen, /^── Inbox[^\n]*\nQ1\s+\? pending\nQuestion\n {2}Question 1\?\s*\nContext\n {2}context-line-0/);
  assert.match(screen, /\nAnswer\n─+\ntyped answer/);
  assert.doesNotMatch(screen, /Q2|TAIL-MARKER/);
  assert.match(screen, /⏎ newline {2}\^S save {2}PgUp\/PgDn scroll question {2}esc back/);
  h.press(...Array(20).fill(PGDOWN));
  assert.match(h.screen(), /TAIL-MARKER[\s\S]*\nAnswer\n─+\ntyped answer/, "the question scrolled to its end; the text is where it was");
  h.press(" more", SAVE);
  assert.equal(h.writes[0]!.answer, "typed answer more");
});

test("free-form answers are multiline; focus and IME cursor survive short-height cropping", () => {
  const h = open();
  h.pane.focused = true;
  h.press("a", "alpha", ENTER, "βeta");
  assert.match(h.screen(), /alpha[\s\S]*βeta/);
  assert.ok(h.pane.render(60).join("\n").includes(CURSOR_MARKER));
  h.pane.focused = false;
  assert.ok(!h.pane.render(60).join("\n").includes(CURSOR_MARKER));
  h.pane.focused = true;
  h.press(...Array.from({ length: 20 }, (_, i) => `\x1b[200~\nrow-${i}\x1b[201~`));
  h.resize(6);
  const rendered = h.pane.render(30);
  assert.ok(rendered.length <= 6);
  assert.ok(rendered.join("\n").includes(CURSOR_MARKER), "short viewport keeps focused editor cursor visible");
  assert.equal(h.writes.length, 0);
  h.press(SAVE);
  assert.match(h.writes[0]!.answer!, /^alpha\nβeta\nrow-0[\s\S]*row-19$/);
});

test("CAS conflicts preserve text and original revision; explicit reload adopts latest without dropping draft", () => {
  const h = open();
  h.press("a", "my-draft");
  h.setRecords([decision(1, { revision: 2, status: "answered", answer: "other-window" }), decision(2)]);
  assert.match(h.screen(), /my-draft/);
  assert.match(h.screen(), /Changed elsewhere/);
  h.press(SAVE);
  assert.equal(h.writes[0]!.base.revision, 1);
  assert.match(h.screen(), /Save failed; draft retained/);
  assert.match(h.screen(), /my-draft/);
  h.press(REBASE);
  assert.match(h.screen(), /draft kept/);
  h.press(SAVE);
  assert.equal(h.writes[1]!.base.revision, 2);
  assert.equal(h.writes[1]!.answer, "my-draft");
  assert.equal((h.records()[0] as Question).answer, "my-draft");
});

test("a rejected stale answer shows one recovery warning while keeping the original draft", () => {
  const h = open();
  h.press("a", "primary site");
  h.setRecords([decision(1, { revision: 2, status: "dismissed" }), decision(2)]);
  h.saveFails(new InboxStoreError("conflict", "Q1 changed (expected revision 1, current 2)"));
  h.press(SAVE);
  assert.deepEqual(h.writes.map(w => [w.base.id, w.base.revision]), [["Q1", 1]]);
  for (const width of [60, 140]) {
    const screen = h.screen(width);
    assert.match(screen, /primary site[\s\S]*Save failed; draft retained.*Q1[\s\S]*\^R adopts\s+latest/);
    assert.doesNotMatch(screen, /InboxStoreError|expected revision|Changed elsewhere; draft kept/);
  }
  h.press(ESC);
  for (const width of [60, 140]) {
    const screen = h.screen(width);
    assert.match(screen, /primary site[\s\S]*cannot be resumed after leaving[\s\S]*Press esc again.*\^R to adopt latest/);
    assert.doesNotMatch(screen, /Draft will be kept|Save failed/);
  }
  h.press("!");
  assert.doesNotMatch(h.screen(), /Save failed/);
  assert.match(h.screen(), /primary site![\s\S]*Changed elsewhere/);
  h.saveFails(new InboxStoreError("storage", "disk unavailable"));
  h.press(SAVE);
  assert.match(h.screen(), /disk unavailable/);
});

test("a long load failure leaves room for the consequence and confirmation of leaving a stale draft", () => {
  const h = open();
  h.press("a", "primary site");
  h.setRecords([decision(1, { revision: 2, status: "dismissed" }), decision(2)]);
  h.saveFails(new InboxStoreError("conflict", "Q1 changed"));
  h.press(SAVE);
  h.loadFails(new InboxStoreError("storage", "PostgreSQL inbox unavailable or deadline expired; check access and /reload"));
  const before = h.screen(60);
  assert.match(before, /PostgreSQL[\s\S]*\/reload/);
  h.press(ESC);
  const armed = h.screen(60).replace(/\s+/g, " ");
  assert.match(armed, /cannot load|load failed/i);
  assert.match(armed, /esc again/);
  assert.match(armed, /cannot (be )?resume/i);
  assert.doesNotMatch(armed, /\^R/);
  h.press(PGDOWN);
  assert.match(h.screen(60), /primary site[\s\S]*PostgreSQL[\s\S]*\/reload/);
  assert.equal(h.writes.length, 1);
});

test("leaving an obsolete answer never offers to resume it on a replacement", () => {
  const h = open();
  h.press("a", "primary site");
  h.setRecords([decision(1, { revision: 2, status: "dismissed" }), decision(2)]);
  h.press(ESC, ESC);
  for (const width of [60, 140]) {
    assert.match(h.screen(width), /Q2[\s\S]*Q1.*cannot be resumed/);
    assert.doesNotMatch(h.screen(width), /a\/e to resume/);
  }
  h.press("a");
  assert.doesNotMatch(h.screen(), /primary site/);
  assert.equal(h.writes.length, 0);
});

test("a resume shortcut follows neither selection nor a changed answer revision", () => {
  const h = open([decision(1), decision(2)]);
  h.press("a", "draft", ESC, ESC, PGDOWN);
  assert.match(h.screen(), /a\/e to resume/);
  h.press(DOWN);
  assert.doesNotMatch(h.screen(), /to resume/);
  h.press(UP, "a");
  assert.match(h.screen(), /draft/);
  h.press(ESC, ESC);
  h.setRecords([decision(1, { revision: 2 }), decision(2)]);
  assert.doesNotMatch(h.screen(), /to resume/);
});

test("a pending draft shortcut expires when the selection changes in the background", () => {
  const h = open([decision(1), decision(2)]);
  h.press("a", "primary", ESC, ESC);
  h.setRecords([decision(1, { revision: 2, status: "dismissed" }), decision(2)]);
  assert.doesNotMatch(h.screen(), /to resume/);
  h.press("a", "secondary");
  h.setRecords([]);
  h.saveFails(new InboxStoreError("not_found", "Question not found"));
  h.press(SAVE);
  assert.match(h.screen(), /Save failed; draft retained: Q2 no longer exists/);
  h.press("!");
  assert.match(h.screen(), /Q2 no longer exists; draft kept/);
  assert.doesNotMatch(h.screen(), /Changed elsewhere|\^R/);
  h.press(ESC);
  assert.match(h.screen(60), /Q2 no longer exists.*cannot be resumed[\s\S]*Press esc again/);
  assert.doesNotMatch(h.screen(60), /Draft will be kept|\^R/);
  h.press(ESC);
  h.press(PGDOWN);
  assert.match(h.screen(), /Q2 no longer exists.*cannot be resumed/);
});

test("a retained draft hidden by an active search in the all tab tells the user to clear search", () => {
  const h = open([decision(1, { question: "Alpha question" }), decision(2, { question: "Beta question" })]);
  h.press(TAB, "/", ..."Beta", ENTER);
  h.press("c", "beta note");
  h.setRecords([decision(1, { question: "Alpha question" }), decision(2, { question: "Gamma question", revision: 2 })]);
  h.press(ESC, ESC);
  assert.match(h.screen(100), /Draft kept for Q2\. Clear search and press c on Q2 to resume\./);
  assert.doesNotMatch(h.screen(100), /\(in all\)/);
});

test("a follow-up or blocker left on a closed question belongs to that question", () => {
  for (const key of ["c", "b"]) {
    const h = open();
    h.press(key, "site notes");
    h.setRecords([decision(1, { revision: 2, status: "dismissed" }), decision(2)]);
    h.press(ESC, ESC);
    assert.match(h.screen(60), /Q2[\s\S]*Draft kept for Q1/);
    assert.doesNotMatch(h.screen(), /Press [bc] to resume/);
    h.press(TAB);
    assert.doesNotMatch(h.screen(), /Draft kept/);
  }
});

test("save/load failures retain draft; cancellation never writes or closes the interaction", () => {
  const h = open();
  h.press("a", "keep-me");
  h.loadFails(new Error("disk unavailable"));
  h.press(SAVE);
  assert.equal(h.writes.length, 0);
  assert.match(h.screen(), /Cannot load the inbox/);
  assert.match(h.screen(), /keep-me/);
  h.loadFails(null);
  h.saveFails(new Error("readonly disk \x1b]52;c;secret\x07"));
  h.press(SAVE);
  assert.match(h.screen(), /Save failed; draft retained/);
  assert.equal(h.closed(), false);
  assert.match(h.screen(), /keep-me/);
  assert.doesNotMatch(h.screen(), /secret/);
  h.press(ESC);
  assert.equal(h.closed(), false);
  assert.equal(h.writes.length, 1);
  assert.match(h.screen(), /Press esc again/);
  assert.match(h.screen(), /keep-me/);
  h.press(ESC);
  assert.equal(h.closed(), false);
  h.press(ESC);
  assert.equal(h.closed(), true);
});

test("dirty multiline answers require consecutive Esc presses and restore only for the same question and revision", () => {
  const h = open([decision(1), decision(2)]);
  h.press("a", "draft-one", ENTER, "second line", ESC);
  assert.match(h.screen(), /Press esc again/);
  assert.match(h.screen(), /draft-one[\s\S]*second line/);
  h.press("\x1b[27;1:2u", "\x1b[27;1:3u");
  assert.match(h.screen(), /Press esc again/);
  h.press(UP);
  assert.doesNotMatch(h.screen(), /Press esc again/);
  h.press(ESC);
  assert.match(h.screen(), /Press esc again/);
  h.press(ESC);
  assert.doesNotMatch(h.screen(), /draft-one/);
  assert.equal(h.writes.length, 0);
  h.press(DOWN, "e", "draft-two", ESC, ESC);
  h.press(UP, "e");
  assert.match(h.screen(), /draft-one[\s\S]*second line/);
  assert.doesNotMatch(h.screen(), /draft-two|Press esc again/);
  h.press(ESC, ESC, DOWN, "e");
  assert.match(h.screen(), /draft-two/);
  h.press(ESC, ESC);
  h.setRecords([decision(1, { revision: 2 }), decision(2)]);
  h.press(UP, "a");
  assert.doesNotMatch(h.screen(), /draft-one|draft-two/);
  h.press(ESC);
  assert.match(h.screen(), /esc close/);
});

test("an untouched option-seeded editor does not replace a retained free-form draft", () => {
  const h = open();
  h.press("a", "free-form draft", ESC, ESC, "o", "e");
  assert.match(h.screen(), /First option/);
  assert.doesNotMatch(h.screen(), /free-form draft/);
  h.press(ESC);
  assert.match(h.screen(), /esc close/);
  h.press("a");
  assert.match(h.screen(), /free-form draft/);
  h.press(ESC, ESC, "2", "e", "!", ESC);
  assert.match(h.screen(), /Press esc again/);
  h.press(ESC, "a");
  assert.match(h.screen(), /Second option!/);
  assert.equal(h.writes.length, 0);
});

test("dismiss/reopen require explicit confirmation; existing answers can be edited in history", () => {
  const h = open();
  h.press("d", ENTER, "y");
  assert.equal(h.writes.length, 0);
  assert.match(h.screen(), /Dismiss this question/);
  h.press(ESC, "d", SAVE, TAB);
  assert.equal(h.closed(), false, "dismissal is not an answer");
  assert.equal(h.writes[0]!.status, "dismissed");
  assert.match(h.screen(), /dismissed/);
  h.press("u", ENTER);
  assert.equal(h.writes.length, 1);
  h.press(SAVE);
  assert.equal(h.writes[1]!.status, "pending");
  assert.equal(h.writes[1]!.answer, null);
  const answered = open([decision(7, { status: "answered", answer: "Existing answer" })], "Q7");
  assert.match(answered.screen(), /Modified\n[^\n]*\nSaved answer\n {2}Existing answer\s*\nOriginating session/, "the answer follows the times");
  assert.equal(answered.activeTab(), "all");
  answered.press("e", "!", SAVE);
  assert.equal(answered.writes[0]!.answer, "Existing answer!");
  assert.equal(answered.writes[0]!.status, "answered");
});

test("Escape discards a draft, backs out of detail, then closes; empty answer never writes", () => {
  const h = open([decision(1)], "Q1");
  h.press("a", SAVE);
  assert.match(h.screen(), /cannot be empty/);
  h.press(ESC);
  assert.equal(h.closed(), false);
  h.press(ESC);
  assert.equal(h.closed(), false);
  h.press(ESC);
  assert.equal(h.closed(), true);
  assert.equal(h.writes.length, 0);
  const empty = open([]);
  assert.match(empty.screen(), /Nothing pending/);
  empty.press("x", "1");
  empty.press("o", "a", "d", "u", SAVE);
  assert.equal(empty.writes.length, 0);
});

test("detail scrolling is bounded across refresh and resize, including very narrow/short terminals", () => {
  const h = open([decision(1, { context: Array.from({ length: 100 }, (_, i) => `context-line-${i}`).join("\n\n"), options: [], recommendation: "TAIL-MARKER" })], "Q1");
  h.resize(12);
  assert.match(h.screen(40), /Question 1/);
  h.press(...Array(50).fill(PGDOWN));
  assert.match(h.screen(40), /Originating session\n {2}session\s*\n─/, "paging stops at the last line of the detail");
  h.press(HOME);
  assert.match(h.screen(40), /Question 1/);
  h.press(END);
  h.resize(28);
  assert.match(h.screen(80), /TAIL-MARKER[\s\S]*Originating session\n {2}session\s*\n─/);
  for (const rows of [1, 2, 4, 8, 20, 40]) {
    h.resize(rows);
    for (const width of [1, 2, 8, 20, 40, 80]) {
      const lines = h.pane.render(width);
      assert.ok(lines.length <= rows, `${lines.length} lines > ${rows}`);
      assert.ok(lines.every((line) => visibleWidth(line) <= width), `line overflow at ${width}×${rows}`);
    }
  }
});

test("Unicode and ANSI-safe rendering covers all stored fields, Markdown and editor paste", () => {
  const bad = "\x1b]0;bad-title\x07\x1b]52;c;secret\x07\x1bPbad-dcs\x1b\\\x1b[2J\x1b[10;10H\x9b?1049h\x1b[31mSAFE\x1b[0m\u202e";
  const unicode = "日本語 👩🏽‍💻 café é";
  const h = open([decision(1, { question: `${unicode} ${bad}`, project: bad, context: `${bad}\n\n| a | b |\n|---|---|\n| ${unicode} | long-content |`,
    options: [bad], recommendation: bad, status: "answered", answer: `${bad} saved` })], "Q1", `${bad}name`);
  h.resize(60);
  const screen = h.screen(100);
  assert.match(screen, /日本語 👩🏽‍💻 café é/);
  assert.match(screen, /SAFE/);
  assert.match(screen.split("\n")[0]!, /SAFEname/, "project name is sanitized");
  assert.doesNotMatch(screen, /bad-title|secret|bad-dcs|\u202e/);
  assert.doesNotMatch(screen, /[\x00-\x09\x0b-\x1f\x7f-\x9f]/, "only theme SGR may survive rendering");
  h.press("e");
  h.press("\x1b[200~", `\n${bad} pasted`, SAVE);
  assert.equal(h.writes.length, 0, "split paste contents must not trigger pane shortcuts");
  h.press("\x1b[201~");
  assert.doesNotMatch(h.screen(), /[\x00-\x09\x0b-\x1f\x7f-\x9f]|secret/);
  h.press(SAVE);
  assert.doesNotMatch(h.writes[0]!.answer!, /\x1b|\x9b|secret|\u202e/);
  assert.match(h.writes[0]!.answer!, /SAFE pasted/);
});

test("framed inbox: tabs and repository name in the title rule, status glyphs, full-width selection, rules, labelled sections", () => {
  const h = open([decision(1), decision(2), decision(10, { status: "answered", answer: "Done" }), decision(11, { status: "dismissed" })]);
  const width = 90;
  const raw = h.pane.render(width);
  const lines = raw.map(plain);
  assert.match(lines[0]!, /^── Inbox\s+pending 2\s+all 4\s+─+ pony ──$/);
  assert.equal(visibleWidth(raw[0]!), width);
  assert.ok(raw[0]!.includes(fgCode("dim") + "pony"), "project name is dim on the right");
  assert.doesNotMatch(lines.join("\n"), /\.git|\/projects\//, "the raw project path is never printed");
  assert.match(lines[1]!, /^▌ Q1\s+\? pending\s+Question 1\?\s+created .* · modified .*\s*$/);
  assert.equal(visibleWidth(raw[1]!), width, "selection spans the full width");
  assert.ok(raw[1]!.startsWith(SELECTED_BG));
  assert.ok(raw[1]!.includes(fgCode("muted") + "Q1"), "ids are muted, not dim, inside the selection band");
  assert.ok(raw[1]!.includes(fgCode("warning") + "? pending"));
  assert.match(lines[2]!, /^ {2}Q2\s+\? pending\s+Question 2\?\s+created .* · modified .*$/);
  assert.ok(raw[2]!.includes(fgCode("dim") + "Q2"), "unselected ids are dim");
  assert.match(lines[3]!, /^─+$/, "a rule separates the list from the detail");
  assert.equal(lines[4], "Question");
  assert.ok(raw[4]!.includes(`\x1b[1m${fgCode("accent")}Question`), "section labels are bold accent");
  assert.doesNotMatch(lines.join("\n"), /###/);
  assert.match(lines.join("\n"), /\nContext\n {2}Useful context\.\s*\nOptions\n {4}1\. First option\s*\n {4}2\. Second option\s*\nRecommendation\n {2}Prefer the second option\./);
  const rule = lines.findLastIndex((line) => /^─+$/.test(line));
  assert.equal(lines.slice(rule + 1).length, 2, "navigation and item actions fit on separate lines at this width");
  assert.ok(raw[rule + 1]!.includes(fgCode("muted") + "select"), "hint actions are muted");
  h.press(TAB);
  const history = h.pane.render(width);
  assert.ok(history.some((line) => line.includes(fgCode("success") + "✓ answered")));
  assert.ok(history.some((line) => line.includes(fgCode("muted") + "– dismissed")));
  h.press("x");
  h.press("d");
  const confirm = h.pane.render(width).map(plain);
  assert.match(confirm.join("\n"), /\nQ1\s+\? pending\nDismiss this question\?\n {2}Question 1\?/);
  assert.equal(confirm.at(-1), "^S confirm dismiss  esc cancel");
  h.press(ESC);
  h.press("r");
  const notice = h.pane.render(width);
  assert.ok(notice.some((line) => line.startsWith(fgCode("warning") + "Refreshed.")), "notices keep the warning colour");
});

test("operator actions are listed beside questions with their own glyph, sections and keys", () => {
  const h = open([decision(1), action(1), action(2, { status: "done", note: "Merged at 09:10." }), action(3, { status: "dismissed", note: "Not needed." })]);
  const width = 100;
  assert.equal(h.activeTab(), "pending 2", "the tab counts both kinds");
  let lines = h.pane.render(width).map(plain);
  assert.match(lines[1]!, /^▌ Q1 {4}\? pending\s+Question 1\?/);
  assert.match(lines[2]!, /^ {2}OA1 {3}! pending\s+Merge request 1\s+created .* · modified .*$/);
  const questionHints = lines.at(-1)!;
  h.press(DOWN);
  const raw = h.pane.render(width);
  lines = raw.map(plain);
  assert.ok(raw[2]!.includes(fgCode("warning") + "! pending"));
  const actionHints = lines.at(-1)!;
  assert.match(questionHints, /\ba\/e /); assert.doesNotMatch(actionHints, /\ba\/e /);
  assert.match(actionHints, /\bx /); assert.doesNotMatch(questionHints, /\bx /);
  assert.match(lines.join("\n"), /\nAction\n {2}Merge request 1\s*\nInstructions\n {2}1\. Open it\.\s*\n {2}2\. Press Merge\.\s*\nContext\n {2}The next part waits on it\.\s*\nCreated\n[^\n]*\nModified\n[^\n]*\nOriginating session\n {2}session/);
  assert.doesNotMatch(lines.join("\n"), /Question\n|Options|Recommendation|User's note/);
  h.press(TAB);
  const history = h.pane.render(width);
  assert.ok(history.some((line) => line.includes(fgCode("success") + "✓ done")));
  assert.ok(history.some((line) => line.includes(fgCode("muted") + "– dismissed")));
  // The all tab lists newest first: the selected OA1 is last, OA2 above it.
  h.press(UP);
  assert.match(h.screen(width), /▌ OA2\s+✓ done[\s\S]*\nModified\n[^\n]*\nUser's note\n {2}Merged at 09:10\.\s*\nOriginating session/);
  h.press(ENTER);
  assert.match(h.screen(width), /^[^\n]*\nOA2 {3}✓ done\nAction\n {2}Merge request 2/);
  const closedHints = h.pane.render(width).map(plain).at(-1)!;
  assert.match(closedHints, /\bu /); assert.doesNotMatch(closedHints, /\bb /);
  for (const cols of [20, 40, 80]) assert.ok(h.pane.render(cols).every((line) => visibleWidth(line) <= cols));
});

test("comment, block, and unblock use explicit saves and keep either kind in Pending", () => {
  const store = new MemoryInboxStore();
  const q = decision(1), a = action(1);
  const items = [store.ask(q.project, q), store.request(a.project, a)];
  for (const item of items) {
    const h = open([item], item.id, "pony", (base, update) => store.discuss(base.project, base.id, base.revision, update));
    const current = () => store.get(item.project, item.id);
    h.press("b", SAVE);
    assert.match(h.screen(), /A blocker needs a reason/);
    h.press("Waiting on review", ENTER);
    assert.equal(current().status, "pending", "Enter only inserts a newline");
    h.press(SAVE);
    assert.equal(h.activeTab(), "pending 1");
    assert.match(h.screen(), /⏸ blocked[\s\S]*\nBlocker\n +Waiting on review[\s\S]*u unblock/);
    assert.match(h.screen(48), /u unblock/, "the unblock key stays visible at 48 columns");
    h.press("c", "Asked for an estimate", ESC, ESC);
    assert.match(h.screen(), /Draft kept\. Press c to resume/);
    assert.equal(current().revision, 2);
    h.press("c", SAVE);
    assert.equal(current().status, "blocked");
    assert.match(h.screen(), /Asked for an estimate/);
    h.press("u", ENTER);
    assert.match(h.screen(), /Unblock this (question|operator action)\?/);
    assert.equal(current().status, "blocked");
    h.press(SAVE);
    assert.equal(current().status, "pending");
    assert.doesNotMatch(h.screen(), /\nBlocker\n/);
    assert.match(h.screen(), /Waiting on review[\s\S]*Asked for an estimate/);
    assert.equal(h.activeTab(), "pending 1");
    assert.equal(h.closed(), false);
  }
  store.close();
});

test("a discussion draft retained after an external update keeps its text and original CAS revision", () => {
  const store = new MemoryInboxStore();
  const seed = decision(1);
  const item = store.ask(seed.project, seed);
  const h = open([item], item.id, "pony", (base, update) => store.discuss(base.project, base.id, base.revision, update));
  h.press("c", "Can Alice review this?");
  const external = store.discuss(item.project, item.id, item.revision, { kind: "comment", comment: "Bob is out." });
  h.setRecords([external]);
  h.press(ESC, ESC);
  assert.match(h.screen(), /Draft kept\. Press c to resume/);
  h.press("c");
  assert.match(h.screen(), /Can Alice review this\?/);
  assert.match(h.screen(), /Changed elsewhere/);
  h.press(SAVE);
  assert.match(h.screen(), /Save failed; draft retained/);
  assert.deepEqual(store.get(item.project, item.id), external);
  h.press(REBASE, SAVE);
  assert.deepEqual(store.get(item.project, item.id).activity.map((entry) => entry.kind === "comment" ? entry.comment : entry.kind), ["Bob is out.", "Can Alice review this?"]);
  store.close();
});

test("the same editor saves and shows a follow-up on any resolved item without putting it in Pending", () => {
  const store = new MemoryInboxStore();
  const q = decision(1), a = action(1);
  const question = store.ask(q.project, q), operatorAction = store.request(a.project, a);
  const unread = store.respond(q.project, { id: null, question: "Why was it removed?", answer: "No longer needed.", context: "", entryId: "removed", sessionId: "current", toolCallId: "respond" });
  const items = [
    store.resolve(q.project, question.id, question.revision, { status: "answered", answer: "Keep the current option." }),
    store.resolve(a.project, operatorAction.id, operatorAction.revision, { status: "dismissed", note: "No longer needed." }),
    store.resolve(q.project, unread.id, unread.revision, { status: "viewed" }),
  ];
  for (const item of items) {
    const h = open([item], item.id, "pony", (base, update) => store.discuss(base.project, base.id, base.revision, update));
    const text = `Can we revisit ${item.id} next week?`;
    h.press("b", SAVE);
    assert.deepEqual(store.get(item.project, item.id), item, "there is no blocker editor for a closed item");
    h.press("c", text, ENTER);
    assert.deepEqual(store.get(item.project, item.id), item, "typing and Enter do not save");
    h.press(SAVE);
    const saved = store.get(item.project, item.id);
    assert.equal(saved.status, item.status);
    assert.equal(saved.activity.at(-1)?.kind, "comment");
    assert.ok(h.screen().includes(text), "the saved text is readable in item detail");
    assert.equal(h.activeTab(), "all");
    assert.equal(h.closed(), false);
    h.press(TAB);
    assert.equal(h.activeTab(), "pending 0");
  }
  store.close();
});

test("a stale reopen confirmation cannot be rebased to clear a new blocker", () => {
  const h = open([decision(1, { status: "answered", answer: "Previously approved", revision: 2 })], "Q1");
  h.press("u");
  assert.match(h.screen(), /Reopen this question\?/);
  h.setRecords([decision(1, { status: "blocked", revision: 4, activity: [{ kind: "block", comment: "Awaiting review", revision: 4, at: "2026-01-01T00:00:00Z" }] })]);
  h.press(REBASE, SAVE);
  assert.equal(h.writes.length, 0, "the already-staged reopen did not save at the blocked revision");
  assert.match(h.screen(), /⏸ blocked[\s\S]*confirmation was dropped/);
  h.press("u");
  assert.match(h.screen(), /Unblock this question\?/);
});

test("x marks an action done with an optional note written below the action; nothing is saved before Ctrl+S", () => {
  const h = open([action(1), action(2)]);
  h.press("x");
  const screen = h.screen();
  assert.match(screen, /^── Inbox[^\n]*\nOA1 {3}! pending\nAction\n {2}Merge request 1\s*\nInstructions\n[\s\S]*\nMark done: note for the requesting session \(optional\)\n─+\n/);
  assert.doesNotMatch(screen, /OA2/, "the list gives way to the action and its note");
  assert.match(screen, /⏎ newline {2}\^S save {2}PgUp\/PgDn scroll action {2}esc back/);
  h.press(ENTER, "y");
  assert.equal(h.writes.length, 0);
  h.press(ESC, ESC);
  assert.match(h.screen(), /Draft kept\. Press x to resume\./);
  h.press("x");
  assert.match(h.screen(), /─+\n\s*\ny\s*\n─+/, "the kept note is offered again");
  h.press(" ", SAVE);
  assert.deepEqual(h.writes.map((write) => [write.base.id, write.status, write.note]), [["OA1", "done", "y"]], "the note is trimmed");
  assert.equal(h.closed(), false);
  assert.match(h.screen(), /Marked done\.[\s\S]*x done/);
  assert.match(h.screen(), /▌ OA2/);
  h.press("x", SAVE);
  assert.deepEqual([h.writes[1]!.status, h.writes[1]!.note], ["done", null], "an empty note is no note");
  assert.equal(h.closed(), true, "reporting the last pending item done closes the pane");
});

test("d dismisses an action with an optional reason and leaves the pane open; u reopens after confirmation", () => {
  const h = open([action(1)]);
  h.press("d");
  assert.match(h.screen(), /\nDismiss as not done: reason for the requesting session \(optional\)\n─+\n/);
  h.press("Not needed any more", SAVE);
  assert.deepEqual([h.writes[0]!.status, h.writes[0]!.note], ["dismissed", "Not needed any more"]);
  assert.equal(h.closed(), false, "a dismissal completes nothing");
  assert.match(h.screen(), /Nothing pending\. tab shows history\.[\s\S]*Dismissed\./);
  h.press(TAB);
  assert.match(h.screen(), /▌ OA1\s+– dismissed[\s\S]*User's note\n {2}Not needed any more/);
  h.press("u");
  assert.match(h.screen(), /\nReopen this operator action\?\n {2}Merge request 1\s*\n\s*\n {2}It becomes pending again and its note is withdrawn\./);
  assert.equal(h.pane.render(100).map(plain).at(-1), "^S confirm reopen  esc cancel");
  h.press(ENTER, "y");
  assert.equal(h.writes.length, 1);
  h.press(SAVE);
  assert.deepEqual([h.writes[1]!.status, h.writes[1]!.note], ["pending", null]);
  assert.match(h.screen(), /▌ OA1\s+! pending/);
  assert.doesNotMatch(h.screen(), /User's note/);
});

test("the note of a reported or dismissed action can be written again; a note kept for one outcome is not offered for the other", () => {
  const h = open([action(1, { status: "done", note: "Merged." }), action(2, { status: "dismissed", note: "Later." }), action(3)], "OA1");
  h.press("x");
  assert.match(h.screen(), /Mark done: note[^\n]*\n─+\nMerged\./, "the stored note is the starting text");
  h.press(" Pipeline #7 is green.", SAVE);
  assert.deepEqual([h.writes[0]!.status, h.writes[0]!.note, h.writes[0]!.base.revision], ["done", "Merged. Pipeline #7 is green.", 1]);
  assert.equal(h.closed(), false, "a revised report completes nothing new");
  h.press(UP, "d"); // The all tab lists newest first: OA2 is above OA1.
  assert.match(h.screen(), /Dismiss as not done: reason[^\n]*\n─+\nLater\./);
  h.press(ESC, UP, "x", "half a note", ESC, ESC, "d");
  assert.doesNotMatch(h.screen().split("Dismiss as not done")[1]!, /half a note/, "a note for done is not a reason for a dismissal");
  h.press(ESC, "x");
  assert.match(h.screen(), /Mark done: note[^\n]*\n─+\nhalf a note/, "and it is still there for done");
  // Regression: one draft was kept per item, so leaving a reason for a dismissal replaced the note kept for done.
  h.press(ESC, ESC, "d", "a reason", ESC, ESC, "x");
  assert.match(h.screen(), /Mark done: note[^\n]*\n─+\nhalf a note/, "a reason left for a dismissal does not replace the note kept for done");
  h.press(ESC, ESC, "d");
  assert.match(h.screen(), /Dismiss as not done: reason[^\n]*\n─+\na reason/, "and the reason is kept beside it");
  h.press(SAVE);
  assert.deepEqual([h.writes[1]!.status, h.writes[1]!.note], ["dismissed", "a reason"]);
  h.press("u", SAVE, "x");
  assert.doesNotMatch(h.screen().split("Mark done: note")[1]!, /half a note/, "a saved outcome clears what was kept for the item's earlier revision");
  assert.equal(h.writes.length, 3);
});

test("a key of the other kind does nothing: no answer for an action, no done for a question", () => {
  const h = open([action(1), decision(1)]);
  const before = h.screen();
  h.press("a", "e", "o", "1", "2", "9");
  assert.equal(h.screen(), before);
  h.press(DOWN);
  const question = h.screen();
  h.press("x");
  assert.equal(h.screen(), question);
  h.press(SAVE);
  assert.equal(h.writes.length, 0);
});

test("a conflict on an action keeps the note; Ctrl+R adopts the newer revision", () => {
  const h = open([action(1), action(2)]);
  h.press("x", "my note");
  h.setRecords([action(1, { revision: 2, status: "dismissed", note: "elsewhere" }), action(2)]);
  assert.match(h.screen(), /Changed elsewhere; draft kept\./);
  h.press(SAVE);
  assert.match(h.screen(), /Save failed; draft retained/);
  h.press(REBASE, SAVE);
  assert.deepEqual([h.writes[1]!.base.revision, h.writes[1]!.status, h.writes[1]!.note], [2, "done", "my note"]);
  assert.equal((h.records()[0] as OperatorAction).note, "my note");
});

// Regression: with rows that wrap, the list took every line of a small pane, so an option could be chosen and
// saved without its text ever being on the screen.
test("while an option is chosen the list yields lines to it, down to the selected row", (t) => {
  t.mock.timers.enable({ apis: ["Date"], now: Date.parse("2026-06-01T12:00:00Z") });
  const long = "A third option that is long enough to wrap over several lines at twenty columns";
  const h = open(Array.from({ length: 10 }, (_, i) => decision(i + 1, { options: ["First option", "Second option", long] })));
  h.resize(23);
  const lines = () => h.screen(20).split("\n");
  assert.ok(!lines().some((line) => /2\. Second/.test(line)), "the fixture: before a choice the list covers the preview");
  h.press("2");
  assert.ok(lines().some((line) => /^▌\s+2\. Second option/.test(line)), `the chosen option is on the screen:\n${h.screen(20)}`);
  assert.ok(lines().some((line) => /^▌ Q1 /.test(line)), "the row of the question being answered stays");
  h.press("3");
  assert.ok(lines().some((line) => /^▌\s+3\. A third/.test(line)), `the long option is on the screen:\n${h.screen(20)}`);
  // Too few lines for the whole option: it is shown from where it starts, below the row of its question.
  h.resize(12);
  h.press("1", "3");
  const short = lines();
  assert.ok(short.some((line) => /^▌\s+3\. A third/.test(line)), `an option taller than its room shows where it starts:\n${short.join("\n")}`);
  assert.ok(!short.some((line) => /twenty columns/.test(line)), "the fixture: its last line does not fit");
  assert.ok(short.some((line) => /^▌ Q1 /.test(line)));
  h.resize(23);
  h.press(SAVE);
  assert.equal(h.writes[0]!.answer, long);
  // Regression (second reading): the chosen option was brought into view when the choice moved, and a resize
  // that took its line off the screen left it there, with "Option 9 chosen" in the footer.
  const tall = open([decision(1, { context: `Why it matters: ${"ordinary background. ".repeat(28)}`, options: Array.from({ length: 9 }, (_, i) => `Choice ${i + 1}`) })]);
  const chosen = () => tall.screen(80).split("\n").some((line) => /^▌\s+9\. Choice 9/.test(line));
  tall.press("9");
  assert.ok(chosen());
  tall.resize(23);
  assert.ok(chosen(), `after a resize the chosen option is on the screen:\n${tall.screen(80)}`);
  tall.press(PGUP);
  assert.ok(!chosen(), "the page keys still scroll away from it");
  tall.resize(24);
  assert.ok(chosen(), "and the next resize brings it back");
  // With room for both, a choice moves nothing in the list.
  const roomy = open(Array.from({ length: 10 }, (_, i) => decision(i + 1)));
  const rows = (screen: string) => screen.split("\n").filter((line) => /^[▌ ] Q\d+ /.test(line));
  const before = rows(roomy.screen());
  roomy.press("2");
  assert.deepEqual(rows(roomy.screen()), before);
});

// Regression, found in a real terminal: Pi's layout learns a pane's new height while it draws the frame for the
// old one, and the frame it then asks for is drawn from that frame's output. Until a key was pressed the pane
// stayed as it was drawn for the old height: a body that did not regrow, a chosen option cut off.
test("after a resize the pane asks for a frame drawn for its new height, and a chosen option is in view in it", () => {
  const h = open([decision(1, { context: `Why it matters: ${"ordinary background. ".repeat(28)}`, options: Array.from({ length: 9 }, (_, i) => `Choice ${i + 1}`) })]);
  let rows = 36;
  const frame = () => renderLayoutFrame(h.pane, 80, rows, () => {}).lines.map(plain);
  const chosen = (lines: string[]) => lines.some((line) => /^▌\s+9\. Choice 9/.test(line));
  frame(); frame();
  h.press("9");
  assert.ok(chosen(frame()));
  let before = h.renders();
  frame();
  assert.equal(h.renders(), before, "no frame is asked for while the height stays");
  rows = 20;
  frame();
  assert.equal(h.renders(), before + 1, "the pane asks for a frame of its new height");
  assert.ok(chosen(frame()), `and the chosen option is on the screen in it:\n${frame().join("\n")}`);
  before = h.renders();
  frame();
  assert.equal(h.renders(), before, "once");
  h.press(ESC);
  frame();
  before = h.renders();
  rows = 36;
  assert.ok(!frame().some((line) => /^Originating session/.test(line)), "the fixture: the frame at the resize is drawn for twenty rows");
  assert.equal(h.renders(), before + 1);
  assert.ok(frame().some((line) => /^Originating session/.test(line)), "the body regrows without a key press");
});

// Regression: the list moved its highlight to the next question while the option stayed chosen on the first.
test("an option chosen on a question that changes elsewhere is dropped with a notice; list and preview stay on one item", () => {
  const h = open([decision(1), decision(2)]);
  h.press("2");
  assert.match(h.screen(), /Option 2 chosen/);
  h.setRecords([decision(1, { status: "answered", answer: "Elsewhere", revision: 2 }), decision(2)]);
  const after = h.screen();
  assert.doesNotMatch(after, /Option 2 chosen|Question 1\?/);
  assert.match(after, /▌ Q2 [^\n]*\n─+\nQuestion\n {2}Question 2\?/, "the highlighted row and the preview are the same question");
  assert.match(after, /Q1 changed elsewhere; the choice was dropped\./);
  h.press(SAVE);
  assert.equal(h.writes.length, 0, "nothing is chosen any more");
  h.press("1", SAVE);
  assert.deepEqual([h.writes[0]!.base.id, h.writes[0]!.answer], ["Q2", "First option"]);
  // A key that arrives together with the change was pressed for the dropped choice: it chooses nothing on Q2.
  const racing = open([decision(1), decision(2)]);
  racing.press("2");
  racing.setRecords([decision(1, { status: "dismissed", revision: 2 }), decision(2)]);
  racing.press("1");
  assert.match(racing.screen(), /Q1 changed elsewhere; the choice was dropped\./);
  assert.doesNotMatch(racing.screen(), /Option \d chosen/);
  racing.press(SAVE);
  assert.equal(racing.writes.length, 0);
  racing.press("1");
  assert.match(racing.screen(), /Option 1 chosen/);
  // Still pending at another revision (answered and reopened elsewhere): the same, and the selection stays.
  const reopened = open([decision(1), decision(2)]);
  reopened.press("1");
  reopened.setRecords([decision(1, { revision: 3 }), decision(2)]);
  assert.match(reopened.screen(), /▌ Q1 [^\n]*\n[^\n]*Q2[^\n]*\n─+\nQuestion\n {2}Question 1\?[\s\S]*Q1 changed elsewhere; the choice was dropped\./);
  reopened.press("2", SAVE);
  assert.equal(reopened.writes[0]!.base.revision, 3);
});

// Regression: with the inbox open, every poll asked for a frame, and so did a key that is bound to nothing.
test("an open inbox asks for a frame when what it shows can have changed: an item, an age, or a handled key", (t) => {
  t.mock.timers.enable({ apis: ["Date"], now: Date.parse("2026-01-01T00:10:30Z") });
  const h = open([decision(1), decision(2, { createdAt: "2026-01-01T00:10:00.000Z", updatedAt: "2026-01-01T00:10:00.000Z" })]);
  h.screen();
  const frames = () => h.renders();
  let before = frames();
  for (let i = 0; i < 20; i++) { t.mock.timers.tick(1_000); h.pane.tick(); }
  assert.equal(frames(), before, "twenty polls within the same minute of every shown age");
  t.mock.timers.tick(10_000);
  h.pane.tick();
  assert.equal(frames(), before + 1, "Q2 turns one minute old");
  assert.match(h.screen(), /created 1m ago/);
  before = frames();
  h.pane.tick();
  assert.equal(frames(), before, "and is drawn once for it");
  h.setRecords([decision(1), decision(2), decision(3)]);
  h.pane.tick();
  assert.equal(frames(), before + 1, "a stored change");
  h.screen();
  before = frames();
  h.press("?", "z", "x");
  assert.equal(frames(), before, "keys bound to nothing here (x is for operator actions)");
  h.press(DOWN);
  assert.equal(frames(), before + 1);
  h.press("1");
  before = frames();
  h.press("?");
  assert.equal(frames(), before, "nor while an option is chosen");
  h.press(ESC, "d");
  before = frames();
  h.press("?", "1");
  assert.equal(frames(), before, "nor while a dismissal waits for its confirmation");
  h.press(ESC, DOWN, "1");
  before = frames();
  h.loadFails(new Error("disk"));
  h.pane.tick();
  assert.equal(frames(), before + 1, "a failure to load is shown");
  h.screen();
  h.pane.tick();
  assert.equal(frames(), before + 1, "once");
});

// Second reading of the review: a frame was asked for when the minute of an age changed and its text did not
// (an item three days old reads "3d 3h ago" for an hour), and for an age that the frame did not show.
test("an age asks for a frame when its text changes, for a listed row or the item shown, and only then", (t) => {
  const start = Date.parse("2026-12-04T00:00:30Z");
  t.mock.timers.enable({ apis: ["Date"], now: start });
  const old = new Date(start - 3 * 86_400_000 - 3 * 3_600_000 - 30_000).toISOString();
  const h = open([decision(1, { createdAt: old, updatedAt: old })]);
  assert.match(h.screen(), /created 3d 3h ago/);
  let before = h.renders();
  for (let minute = 1; minute < 59; minute++) { t.mock.timers.tick(60_000); h.pane.tick(); }
  assert.equal(h.renders(), before, "fifty-eight minutes in which the text stays 3d 3h ago");
  t.mock.timers.tick(90_000);
  h.pane.tick();
  assert.equal(h.renders(), before + 1, "the hour turns");
  assert.match(h.screen(), /created 3d 4h ago/);
  // The confirmation of a dismissal shows no age: none asks for a frame.
  const fresh = new Date(Date.now() - 59_000).toISOString();
  const confirming = open([decision(1, { createdAt: fresh, updatedAt: fresh })]);
  confirming.press("d");
  assert.doesNotMatch(confirming.screen(), /ago|just now/);
  before = confirming.renders();
  t.mock.timers.tick(2_000);
  confirming.pane.tick();
  assert.equal(confirming.renders(), before, "the question turns one minute old behind the confirmation");
  confirming.press(ESC);
  assert.match(confirming.screen(), /created 1m ago/);
});

// Second reading of the review: the ages of a frame were read from the clock one by one and the frame's record
// of them once more at its end, so a minute that turned in between was recorded as drawn and never asked for.
test("a frame reads the clock once: what it draws is what the next poll compares with", () => {
  const boundary = Date.parse("2026-12-04T00:01:00Z");
  const stamp = new Date(boundary - 60_000).toISOString();
  const h = open([decision(1, { createdAt: stamp, updatedAt: stamp })]);
  const clock = Date.now;
  let reads = 0;
  try {
    // The minute turns right after the frame's first look at the clock.
    Date.now = () => (reads++ === 0 ? boundary - 1 : boundary + 1);
    const frame = h.screen();
    assert.match(frame, /created just now · modified just now/, "one frame, one instant");
    assert.match(frame, /Created\n {2}just now[^\n]*\nModified\n {2}just now/);
    Date.now = () => boundary + 500;
    const before = h.renders();
    h.pane.tick();
    assert.equal(h.renders(), before + 1, "the poll after the minute turned asks for the frame that shows it");
    assert.match(h.screen(), /created 1m ago · modified 1m ago/);
  } finally { Date.now = clock; }
});

// Regression: to find the tallest row, every frame drew every row of the tab (twice, for measuring and for
// painting): 925 stored questions cost 1,850 row renders per key press in the all tab.
test("a frame draws at most the rows a list can show, however many questions the tab lists", () => {
  const drawn = new Set<string>();
  const stored = Array.from({ length: 2_000 }, (_, i) => {
    const item = decision(i + 1, { status: "answered", answer: "Saved" });
    const question = item.question;
    return Object.defineProperty(item, "question", { enumerable: true, get() { drawn.add(item.id); return question; } });
  });
  const pane = new InboxPane(theme, {
    tui: { terminal: { rows: 40 }, requestRender() {} } as unknown as TUI, retainedDrafts: new Map(),
    load: () => stored, resolve() { assert.fail("read-only"); }, discuss() { assert.fail("read-only"); }, reveal() { return assert.fail("read-only"); }, requestRender() {}, close() {},
  }, "pony", null, () => 36, "current");
  const frame = () => renderLayoutFrame(pane, 120, 40, () => {}).lines.map(plain);
  const listed = (lines: string[]) => lines.filter((line) => /^[▌ ] Q\d+ /.test(line)).map((line) => /Q\d+/.exec(line)![0]);
  pane.handleInput(TAB);
  frame();
  // The all tab lists newest first; created at one instant, the higher numbers first.
  for (const [key, selected] of [[DOWN, "Q1999"], [DOWN, "Q1998"], [PGDOWN, "Q1998"], [DOWN, "Q1997"], [DOWN, "Q1996"], [DOWN, "Q1995"], [UP, "Q1996"]] as const) {
    drawn.clear();
    pane.handleInput(key);
    const lines = frame();
    assert.ok(lines.some((line) => line.startsWith(`▌ ${selected} `)), `${selected} is selected`);
    const shown = listed(lines);
    assert.equal(shown.length, 8, "the list shows its eight rows");
    assert.deepEqual([...drawn].sort(), [...shown].sort(), "exactly the shown rows were drawn");
  }
  assert.match(frame()[0]!, /pending 0\s+all/);
  // Where rows wrap, the widest window is drawn before its rows' heights are known: at most eight, of 2,000.
  const short = new InboxPane(theme, {
    tui: { terminal: { rows: 28 }, requestRender() {} } as unknown as TUI, retainedDrafts: new Map(),
    load: () => stored, resolve() { assert.fail("read-only"); }, discuss() { assert.fail("read-only"); }, reveal() { return assert.fail("read-only"); }, requestRender() {}, close() {},
  }, "pony", null, () => 24, "current");
  short.handleInput(TAB);
  renderLayoutFrame(short, 20, 28, () => {});
  drawn.clear();
  short.handleInput(DOWN);
  const shown = listed(renderLayoutFrame(short, 20, 28, () => {}).lines.map(plain));
  assert.ok(shown.length >= 1 && shown.length < 8, `rows of several lines leave room for fewer than eight (${shown.length})`);
  assert.ok(drawn.size <= 8, `${drawn.size} rows drawn`);
  assert.ok(shown.every((id) => drawn.has(id)));
});

// Behavioral-Active × Blackbox × Group; regression: allocated-height clipping lost pane actions.
test("allocated inbox layout retains close hints", () => {
  const h = open([decision(1, { context: "line\n".repeat(50) })]);
  const frame = renderLayoutFrame(h.pane, 100, 18, () => {});
  assert.match(plain(frame.lines.join("\n")), /esc close/);
});

test("wide intrinsic previews preserve the detail scroll and root resize regrows the body", () => {
  const h = open([decision(1, { context: Array.from({ length: 20 }, (_, i) => `context-${i} ` + "wrapped words ".repeat(10)).join("\n") })]);
  h.press(ENTER);
  const root = new VStack([
    { component: { render: () => ["chat"], invalidate() {} }, basis: 0, grow: 1 },
    { component: h.pane, grow: 0 },
    { component: { render: () => ["status", "badges"], invalidate() {} }, shrink: 0 },
  ]);
  const draw = () => renderLayoutFrame(root, 48, 12, () => {}).lines;
  draw(); draw();
  h.press(END);
  const before = draw();
  h.pane.render(120);
  assert.deepEqual(draw(), before);
  const short = h.pane.bodyScroll.viewportHeight;
  renderLayoutFrame(root, 100, 24, () => {});
  assert.ok(h.pane.bodyScroll.viewportHeight > short);
});

test("an answer shows the question, the answer and what came before; v marks it viewed, u unread, g goes to the question", () => {
  const h = open([answer(1), answer(2, { status: "asked", answer: null, entryId: null, createdAt: "2026-01-02T00:00:00.000Z" }), decision(1, { status: "answered", answer: "Yes" })]);
  assert.equal(h.activeTab(), "pending 2", "answers asked and unread wait for the user");
  let screen = h.screen(110);
  assert.match(screen, /▌ A1\s+✉ unread\s+\[this session\]\s+Why 1\?/);
  assert.match(screen, /\n {2}A2\s+◌ asked\s+\[this session\]\s+Why 2\?/);
  assert.match(screen, /\nYour question\n {2}Why 1\?\s*\nAnswer\n {2}Because 1\.\s*\nBefore the question, the assistant said\n {2}Pushed the branch\.[\s\S]*\nOriginating session\n {2}current/);
  assert.match(screen, /v mark viewed {2}g go to question in chat$/);
  for (const key of ["d", "b", "x", "1", "a"]) h.press(key);
  assert.equal(h.writes.length, 0, "keys of questions and actions do nothing to an answer");
  h.press("g");
  assert.deepEqual(h.reveals, ["A1"]);
  assert.match(h.screen(110), /Cannot scroll here\./, "the reason is shown and the pane stays");
  assert.equal(h.closed(), false);
  h.press("v");
  assert.deepEqual(h.writes.map((write) => [write.base.id, write.status]), [["A1", "viewed"]]);
  assert.equal(h.closed(), false, "A2 still waits");
  assert.equal(h.activeTab(), "pending 1");
  screen = h.screen(110);
  assert.match(screen, /▌ A2\s+◌ asked/);
  assert.match(screen, /\nAnswer\n {2}Not answered yet\./);
  assert.match(screen, /v set aside unanswered$/);
  assert.doesNotMatch(screen, /go to question/, "no message to go to before the answer");
  h.press("g");
  assert.deepEqual(h.reveals, ["A1", "A2"], "g still says why it cannot");
  h.press(TAB);
  h.press(DOWN, DOWN);
  assert.match(h.screen(110), /▌ A1\s+✓ viewed[\s\S]*u mark unread {2}g go to question in chat$/);
  h.press("u");
  assert.equal(h.writes.at(-1)!.status, "unread");
  h.revealsWith(null);
  h.press("g");
  assert.equal(h.closed(), true, "the pane closes when the chat scrolled to the question");
});

test("marking an answer viewed in its detail returns to the list, not to the detail of the next answer", () => {
  const h = open([answer(1), answer(2)], "A1");
  assert.match(h.screen(110), /^[^\n]*\nA1 {3}✉ unread/);
  h.press("v");
  assert.match(h.screen(110), /\n▌ A2\s+✉ unread/);
  h.press("v");
  assert.equal(h.writes.length, 2);
});

test("viewing the last waiting answer closes the inbox", () => {
  const h = open([answer(1)]);
  h.press("v");
  assert.equal(h.closed(), true);
});

test("the all tab searches every word in all the item says, and sorts by creation or modification in both directions", () => {
  const h = open([
    decision(1, { createdAt: "2026-01-01T00:00:00.000Z", updatedAt: "2026-01-05T00:00:00.000Z", context: "About the badge." }),
    action(1, { createdAt: "2026-01-02T00:00:00.000Z", updatedAt: "2026-01-02T00:00:00.000Z", instructions: "Restart the badge service." }),
    answer(1, { createdAt: "2026-01-03T00:00:00.000Z", updatedAt: "2026-01-04T00:00:00.000Z", answer: "The badge flickers on resize." }),
    decision(2, { createdAt: "2026-01-04T00:00:00.000Z", updatedAt: "2026-01-04T12:00:00.000Z", status: "answered", answer: "Never." }),
  ]);
  const rows = () => Array.from(h.screen(110).matchAll(/^[▌ ] (Q\d+|OA\d+|A\d+) /gm), (match) => match[1]);
  h.press(TAB);
  assert.deepEqual(rows(), ["Q2", "A1", "OA1", "Q1"], "newest first by creation");
  assert.match(h.screen(110), /\n \/ search\s+4 items · sort: created ↓ \(s\)\n/);
  h.press("s");
  assert.deepEqual(rows(), ["Q1", "Q2", "A1", "OA1"], "modified ↓");
  h.press("s");
  assert.deepEqual(rows(), ["Q1", "OA1", "A1", "Q2"], "created ↑");
  h.press("s");
  assert.deepEqual(rows(), ["OA1", "A1", "Q2", "Q1"], "modified ↑");
  h.press("s");
  h.press("/", "B", "A", "D", "G", "E");
  assert.deepEqual(rows(), ["A1", "OA1", "Q1"], "context, instructions and answers are searched, case aside");
  assert.match(h.screen(110), /search: BADGE▏\s+3 of 4 · sort: created ↓/);
  assert.match(h.screen(110), /type filter {2}⏎\/↓ done typing {2}esc clear search$/);
  h.press(" ", "r", "e", "s");
  assert.deepEqual(rows(), ["A1", "OA1"], "every word must be there");
  h.press("\x7f", "\x7f", "\x7f", "\x7f", "x", "y", "z");
  assert.match(h.screen(110), /No item holds every word of the search\./);
  h.press("\x7f", "\x7f", "\x7f", ENTER);
  assert.deepEqual(rows(), ["A1", "OA1", "Q1"], "Enter keeps the search and leaves typing");
  h.press(DOWN);
  assert.match(h.screen(110), /▌ OA1/, "keys move the selection again");
  h.press(ESC);
  assert.deepEqual(rows(), ["Q2", "A1", "OA1", "Q1"], "Escape clears the search first");
  assert.equal(h.closed(), false);
  h.press(TAB, "/", "n", "e", "v", "e", "r");
  assert.equal(h.activeTab(), "all", "/ from the pending tab searches all");
  assert.deepEqual(rows(), ["Q2"]);
  h.press(ESC);
  assert.deepEqual(rows(), ["Q2", "A1", "OA1", "Q1"], "Escape while typing clears the search");
  assert.equal(h.writes.length, 0, "typing saved nothing");
});
