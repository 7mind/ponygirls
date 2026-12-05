/** Behavioral-Active × Blackbox × Group; the /pony pane as the confirmed mockup (variant A) specifies it. */
import assert from "node:assert/strict";
import test from "node:test";
import { visibleWidth, type TuiMouseEvent } from "@earendil-works/pi-tui";
import { renderLayoutFrame } from "@earendil-works/pi-tui/dist/layout.js";
import { PLAIN_THEME, PONY_ENTER, PONY_ORDER, type UiFg, type UiTheme } from "@ponygirls/pi-ui";
import { EMPTY_TEXT, FAILED_STATE } from "../src/overview.ts";
import { REFRESH_MS } from "../src/pane.ts";
import { DEFAULTS, DOWN, ENTER, ENTRIES, ESC, TAB, UP, entry, screen, type Screen } from "./fixtures.ts";

const WIDTH = 80;
const RULE = "─".repeat(WIDTH);
const PAGE_DOWN = "\x1b[6~";
const PAGE_UP = "\x1b[5~";
const END = "\x1b[F";
const HOME = "\x1b[H";

/** Zero-width, distinguishable SGR codes per token, so widths stay real. */
const CODES: Readonly<Record<string, number>> = { text: 1, muted: 2, dim: 3, accent: 4, border: 5, success: 6, warning: 7, error: 8 };
const COLORS: UiTheme = { fg: (color, text) => `\x1b[38;5;${CODES[color]}m${text}\x1b[39m`, bg: (_color, text) => text, bold: (text) => text };
const colored = (color: UiFg, text: string): string => COLORS.fg(color, text);

function mouse(s: Screen, type: TuiMouseEvent["type"], x: number, y: number, wheelDelta?: number): ReturnType<Screen["pane"]["handleMouse"]> {
  const height = s.pane.render(WIDTH).length;
  return s.pane.handleMouse({ type, button: type === "wheel" ? "none" : "left", x, y, screenX: x, screenY: y + 10, width: WIDTH, height, shift: false, alt: false, ctrl: false,
    ...(wheelDelta === undefined ? {} : { wheelDelta }) } as TuiMouseEvent);
}

test("the pane lists the entries with glyph, name and state, the selected one's facts under its row, a blank line between groups", (t) => {
  const s = screen(t, DEFAULTS);
  assert.deepEqual(s.draw(WIDTH), [
    `── Ponygirls · 5 extensions ${"─".repeat(37)} 1 needs you ──`,
    "▌ 👥 Agents           2 running · 1 asks you",
    "     Running   builder 12m · reviewer-2 3m",
    "     Asks you  scout: Which branch should the fix target?",
    "  📥 Inbox            nothing pending",
    "",
    "  🐦 Cuckoo           on · 3 objectives",
    "  🗃️ Context archive  on · global default",
    "",
    "  ⚡ Fast mode        off · global",
    RULE,
    "↑↓ select  ⏎ agents  tab all widgets  esc close",
  ]);
});

test("colour is state: the row's state text, the fact segments that carry one, and the title's counts", (t) => {
  const s = screen(t, { ...DEFAULTS, theme: COLORS });
  s.board.summaries.fast = new Error("settings unreadable");
  s.board.summaries.cuckoo = { state: { text: "inquiring", state: "running" }, facts: [] };
  t.mock.timers.tick(REFRESH_MS);
  const lines = s.pane.render(WIDTH);
  assert.ok(lines[0]!.includes(`${colored("error", "1 failing")}${colored("dim", " · ")}${colored("warning", "1 needs you")}${colored("dim", " · ")}${colored("accent", "1 working")}`), lines[0]);
  assert.ok(lines[1]!.includes(colored("warning", "2 running · 1 asks you")), "attention is the warning colour");
  assert.ok(lines[2]!.includes(colored("accent", "builder 12m")), "a running segment");
  assert.ok(lines.some((line) => line.includes(colored("muted", "nothing pending"))), "settled is muted");
  assert.ok(lines.some((line) => line.includes(colored("success", "on · global default"))), "ok is the success colour");
  assert.ok(lines.some((line) => line.includes(colored("error", FAILED_STATE))), "a failed row is the error colour");
});

test("with nothing to count the title says so", (t) => {
  const s = screen(t, DEFAULTS);
  s.board.summaries.agents = { state: { text: "none this session", state: "settled" }, facts: [] };
  t.mock.timers.tick(REFRESH_MS);
  assert.equal(s.draw(WIDTH)[0], `── Ponygirls · 5 extensions ${"─".repeat(39)} all quiet ──`);
});

test("down and up move the selection, its facts and the hints of its actions", (t) => {
  const s = screen(t, DEFAULTS);
  s.press(DOWN, DOWN);
  assert.deepEqual(s.draw(WIDTH).slice(1), [
    "  👥 Agents           2 running · 1 asks you",
    "  📥 Inbox            nothing pending",
    "",
    "▌ 🐦 Cuckoo           on · 3 objectives",
    "     Record  3 objectives · 2 rules",
    "  🗃️ Context archive  on · global default",
    "",
    "  ⚡ Fast mode        off · global",
    RULE,
    "↑↓ select  ⏎ reports  s settings  h history  ? questions  tab all widgets",
    "esc close",
  ]);
  s.press(UP);
  assert.equal(s.draw(WIDTH)[2], "▌ 📥 Inbox            nothing pending");
  assert.equal(s.draw(WIDTH).at(-1), "↑↓ select  ⏎ inbox  s settings  tab all widgets  esc close");
  s.press(UP, UP, UP);
  assert.equal(s.draw(WIDTH)[1], "▌ 👥 Agents           2 running · 1 asks you", "the selection stops at the first entry");
  s.press(END);
  assert.equal(s.draw(WIDTH).at(-3), "▌ ⚡ Fast mode        off · global", "an entry without facts has no widget");
  s.press(DOWN, HOME);
  assert.equal(s.draw(WIDTH)[1], "▌ 👥 Agents           2 running · 1 asks you");
  s.press(PAGE_DOWN);
  assert.equal(s.draw(WIDTH).at(-3), "▌ ⚡ Fast mode        off · global", "a page is the five entries on screen but one");
  s.press(PAGE_UP);
  assert.equal(s.draw(WIDTH)[1], "▌ 👥 Agents           2 running · 1 asks you");
});

test("tab shows every entry's facts, and tab again only the selected one's", (t) => {
  const s = screen(t, DEFAULTS);
  s.press(TAB);
  assert.deepEqual(s.draw(WIDTH), [
    `── Ponygirls · 5 extensions ${"─".repeat(37)} 1 needs you ──`,
    "▌ 👥 Agents           2 running · 1 asks you",
    "     Running   builder 12m · reviewer-2 3m",
    "     Asks you  scout: Which branch should the fix target?",
    "  📥 Inbox            nothing pending",
    "     Automation  on · global default",
    "",
    "  🐦 Cuckoo           on · 3 objectives",
    "     Record  3 objectives · 2 rules",
    "  🗃️ Context archive  on · global default",
    "     State  on (global default) · nothing archived on this branch yet",
    "",
    "  ⚡ Fast mode        off · global",
    RULE,
    "↑↓ select  ⏎ agents  tab selected widget only  esc close",
  ]);
  s.press(TAB);
  assert.equal(s.draw(WIDTH).length, 12);
});

test("enter runs the selected entry's main action and a key its other actions; keys of other entries do nothing", (t) => {
  const s = screen(t, DEFAULTS);
  s.press(ENTER, "s", "h");
  assert.deepEqual(s.ran.map((action) => action.command), ["agents"], "Agents has neither settings nor a history");
  s.press(DOWN, DOWN, "s", "h", "?", ENTER);
  assert.deepEqual(s.ran.map((action) => action.command), ["agents", "cuckoo settings", "cuckoo history", "cuckoo questions", "cuckoo"]);
});

// A terminal that reports every key as an escape sequence sends letters and `?` that way too: kitty's protocol
// (CSI code u), or xterm's modifyOtherKeys (CSI 27;modifier;code ~), which pi switches on where kitty's is missing.
test("an action's key runs it in every form a terminal sends it; the same key with ctrl or alt does not", (t) => {
  const s = screen(t, DEFAULTS);
  s.press(DOWN);
  /** The commands that the keys ran since the last call. */
  const ran = (...data: string[]): string[] => {
    s.ran.length = 0;
    s.press(...data);
    return s.ran.map((action) => action.command);
  };
  const forms: [string, string][] = [
    ["s", "the character"], ["\x1b[115u", "kitty"], ["\x1b[115;1:1u", "kitty with its press event"], ["\x1b[27;1;115~", "modifyOtherKeys"],
  ];
  for (const [data, form] of forms) assert.deepEqual(ran(data), ["inbox settings"], form);
  assert.deepEqual(ran("\x1b[115;5u", "\x1b[115;3u", "\x1b[27;5;115~", "S", "\x1b[115:83;2u"), [], "ctrl+s, alt+s and a capital S are other keys");

  // `?` is typed with shift: the terminal names the key it is on (`/`) or the character, with the modifier.
  s.press(DOWN);
  const question: [string, string][] = [
    ["?", "the character"], ["\x1b[47:63;2u", "kitty, the key and its shifted character"], ["\x1b[63;2u", "kitty, the character alone"],
    ["\x1b[63u", "kitty without a modifier"], ["\x1b[27;2;63~", "modifyOtherKeys"],
  ];
  for (const [data, form] of question) assert.deepEqual(ran(data), ["cuckoo questions"], form);
  assert.deepEqual(ran("/", "\x1b[47u"), [], "the unshifted key is not `?`");
});

test("an action that was not sent says why above the hints, until the next key", (t) => {
  const s = screen(t, DEFAULTS);
  s.refusal.text = "/agents is not a command of this session; nothing was sent.";
  s.press(ENTER);
  assert.deepEqual(s.draw(WIDTH).slice(-3), [RULE, "/agents is not a command of this session; nothing was sent.", "↑↓ select  ⏎ agents  tab all widgets  esc close"]);
  s.press("x");
  assert.deepEqual(s.draw(WIDTH).slice(-2), [RULE, "↑↓ select  ⏎ agents  tab all widgets  esc close"]);
});

test("an entry whose summary throws shows that on its own row, with the reason as its fact and its actions still offered", (t) => {
  const s = screen(t, DEFAULTS);
  s.board.summaries.inbox = new Error("Inbox unavailable: database is locked");
  t.mock.timers.tick(REFRESH_MS);
  s.press(DOWN);
  assert.deepEqual(s.draw(WIDTH), [
    `── Ponygirls · 5 extensions ${"─".repeat(25)} 1 failing · 1 needs you ──`,
    "  👥 Agents           2 running · 1 asks you",
    "▌ 📥 Inbox            status unavailable",
    "     Error  Inbox unavailable: database is locked",
    "",
    "  🐦 Cuckoo           on · 3 objectives",
    "  🗃️ Context archive  on · global default",
    "",
    "  ⚡ Fast mode        off · global",
    RULE,
    "↑↓ select  ⏎ inbox  s settings  tab all widgets  esc close",
  ]);
  s.press("s");
  assert.deepEqual(s.ran.map((action) => action.command), ["inbox settings"]);
});

// An entry whose actions depend on its state returns them with its summary: the row offers what applies now.
test("a row whose summary carries actions offers those in place of the entry's, and follows them from one reading to the next", (t) => {
  const s = screen(t, DEFAULTS);
  const status = { key: PONY_ENTER, label: "status", command: "inbox" };
  s.board.summaries.inbox = { state: { text: "automation on", state: "ok" }, facts: [], actions: [status, { key: "p", label: "pause automation", command: "inbox pause" }] };
  t.mock.timers.tick(REFRESH_MS);
  s.press(DOWN);
  assert.equal(s.draw(WIDTH).at(-1), "↑↓ select  ⏎ status  p pause automation  tab all widgets  esc close");
  s.press("p", "s");
  assert.deepEqual(s.ran.map((action) => action.command), ["inbox pause"], "the entry's own settings key is not offered while the summary carries actions");

  s.board.summaries.inbox = { state: { text: "automation paused", state: "settled" }, facts: [], actions: [status, { key: "p", label: "resume automation", command: "inbox resume" }] };
  t.mock.timers.tick(REFRESH_MS);
  assert.equal(s.draw(WIDTH).at(-1), "↑↓ select  ⏎ status  p resume automation  tab all widgets  esc close");
  s.press("p");
  // "p resume automation" starts at column 21 of the hint line.
  mouse(s, "click", 23, s.draw(WIDTH).length - 1);
  assert.deepEqual(s.ran.map((action) => action.command), ["inbox pause", "inbox resume", "inbox resume"], "the key and the click run what the hint names now");

  s.board.summaries.inbox = { state: { text: "nothing pending", state: "settled" }, facts: [] };
  t.mock.timers.tick(REFRESH_MS);
  assert.equal(s.draw(WIDTH).at(-1), "↑↓ select  ⏎ inbox  s settings  tab all widgets  esc close", "a summary without actions leaves the entry's own");
  s.press("p", "s");
  assert.deepEqual(s.ran.map((action) => action.command).slice(3), ["inbox settings"]);
});

// A reading installs the new rows and asks for a frame; a key can arrive before that frame is drawn. It does what
// the hint on screen says, as a click on that hint does.
test("a key runs the action that the last drawn frame showed, also when a reading has changed the row's actions since", (t) => {
  const s = screen(t, DEFAULTS);
  const status = { key: PONY_ENTER, label: "status", command: "inbox" };
  s.board.summaries.inbox = { state: { text: "collected", state: "ok" }, facts: [], actions: [status, { key: "x", label: "exclude this project", command: "inbox exclude" }] };
  t.mock.timers.tick(REFRESH_MS);
  s.press(DOWN);
  assert.equal(s.draw(WIDTH).at(-1), "↑↓ select  ⏎ status  x exclude this project  tab all widgets  esc close");

  // Another session excluded the project: the reading holds the new action, the screen still the old hint.
  s.board.summaries.inbox = { state: { text: "excluded", state: "ok" }, facts: [], actions: [{ key: PONY_ENTER, label: "pane", command: "inbox pane" }, { key: "x", label: "include this project", command: "inbox include" }] };
  t.mock.timers.tick(REFRESH_MS);
  s.press("x", ENTER);
  assert.deepEqual(s.ran.map((action) => action.command), ["inbox exclude", "inbox"], "what the frame on screen offered");
  // "x exclude this project" starts at column 21 of the drawn hint line: the click runs the same action as the key.
  mouse(s, "click", 23, s.pane.render(WIDTH).length - 1);
  assert.deepEqual(s.ran.map((action) => action.command), ["inbox exclude", "inbox", "inbox include"], "the click drew its own frame first");

  s.ran.length = 0;
  assert.equal(s.draw(WIDTH).at(-1), "↑↓ select  ⏎ pane  x include this project  tab all widgets  esc close");
  s.press("x", ENTER);
  assert.deepEqual(s.ran.map((action) => action.command), ["inbox include", "inbox pane"], "after the next frame, what that frame offers");
});

test("after the selection moved and before its frame is drawn, a key runs no action of the row that was drawn", (t) => {
  const s = screen(t, DEFAULTS);
  s.press(DOWN, DOWN);
  assert.equal(s.draw(WIDTH).at(-2), "↑↓ select  ⏎ reports  s settings  h history  ? questions  tab all widgets");
  // Cuckoo's frame is on screen; the selection moves to Inbox, which has neither a history nor questions.
  s.press(UP, "h", "?");
  assert.equal(s.ran.length, 0);
  s.press(ENTER, "s");
  assert.deepEqual(s.ran.map((action) => action.command), ["inbox", "inbox settings"], "the newly selected row's own actions");
  s.press(UP, ENTER);
  assert.deepEqual(s.ran.map((action) => action.command), ["inbox", "inbox settings", "agents"]);
});

test("a row whose summary can no longer be read falls back to the entry's own actions", (t) => {
  const s = screen(t, DEFAULTS);
  s.board.summaries.inbox = { state: { text: "automation on", state: "ok" }, facts: [], actions: [{ key: "p", label: "pause automation", command: "inbox pause" }] };
  t.mock.timers.tick(REFRESH_MS);
  s.press(DOWN);
  assert.equal(s.draw(WIDTH).at(-1), "↑↓ select  p pause automation  tab all widgets  esc close");
  s.board.summaries.inbox = new Error("Inbox unavailable: database is locked");
  t.mock.timers.tick(REFRESH_MS);
  assert.equal(s.draw(WIDTH)[2], `▌ 📥 Inbox            ${FAILED_STATE}`);
  assert.equal(s.draw(WIDTH).at(-1), "↑↓ select  ⏎ inbox  s settings  tab all widgets  esc close");
  s.press("p", ENTER);
  assert.deepEqual(s.ran.map((action) => action.command), ["inbox"]);

  // Actions the overview cannot use make the whole summary unreadable: the row fails and keeps the entry's.
  s.board.summaries.inbox = { state: { text: "automation on", state: "ok" }, facts: [], actions: [{ key: "q", label: "queue", command: "inbox" }] };
  t.mock.timers.tick(REFRESH_MS);
  assert.equal(s.draw(WIDTH)[2], `▌ 📥 Inbox            ${FAILED_STATE}`);
  assert.match(s.draw(WIDTH)[3]!, /Error  summary\.actions\[0\]\.key/);
  assert.equal(s.draw(WIDTH).at(-1), "↑↓ select  ⏎ inbox  s settings  tab all widgets  esc close");
});

test("a summary whose actions have a hole is a failed row with the entry's own actions, and the pane still draws", (t) => {
  const s = screen(t, DEFAULTS);
  s.board.summaries.inbox = { state: { text: "automation on", state: "ok" }, facts: [], actions: Array(1) };
  t.mock.timers.tick(REFRESH_MS);
  s.press(DOWN);
  assert.equal(s.draw(WIDTH)[2], `▌ 📥 Inbox            ${FAILED_STATE}`);
  assert.equal(s.draw(WIDTH)[3], "     Error  summary.actions[0] is missing");
  assert.equal(s.draw(WIDTH).at(-1), "↑↓ select  ⏎ inbox  s settings  tab all widgets  esc close");
  s.press("s");
  assert.deepEqual(s.ran.map((action) => action.command), ["inbox settings"]);
});

test("the summaries are read again once a second, and the screen is drawn again only when one changed", (t) => {
  const s = screen(t, DEFAULTS);
  assert.equal(REFRESH_MS, 1000);
  s.board.summaries.inbox = { state: { text: "1 pending · 1 from this session", state: "attention" }, facts: [] };
  t.mock.timers.tick(REFRESH_MS - 1);
  assert.equal(s.renders(), 0);
  assert.equal(s.draw(WIDTH)[4], "  📥 Inbox            nothing pending", "not read before the second is over");
  t.mock.timers.tick(1);
  assert.equal(s.renders(), 1);
  assert.equal(s.draw(WIDTH)[4], "  📥 Inbox            1 pending · 1 from this session");
  assert.equal(s.draw(WIDTH)[0], `── Ponygirls · 5 extensions ${"─".repeat(38)} 2 need you ──`);
  t.mock.timers.tick(5 * REFRESH_MS);
  assert.equal(s.renders(), 1, "five readings without a change draw nothing");
});

test("a closed pane reads nothing more", (t) => {
  const s = screen(t, DEFAULTS);
  s.pane.dispose();
  s.board.summaries.inbox = { state: { text: "1 pending", state: "attention" }, facts: [] };
  t.mock.timers.tick(10 * REFRESH_MS);
  assert.equal(s.renders(), 0);
  assert.equal(s.draw(WIDTH)[4], "  📥 Inbox            nothing pending");
});

test("escape and q close the pane", (t) => {
  const s = screen(t, DEFAULTS);
  s.press(ESC);
  assert.equal(s.closed(), 1);
  s.press("q");
  assert.equal(s.closed(), 2);
  assert.deepEqual(s.ran, []);
});

test("without entries the pane says how to get some, and only closing is offered", (t) => {
  const s = screen(t, { ...DEFAULTS, entries: [] });
  assert.deepEqual(s.draw(WIDTH), [
    `── Ponygirls ${"─".repeat(WIDTH - 15)}──`,
    "No loaded extension offers an entry. Extensions listed in settings.json appear",
    "here after /reload.",
    RULE,
    "esc close",
  ]);
  assert.equal(s.draw(WIDTH).slice(1, 3).join(" "), EMPTY_TEXT);
  s.press(DOWN, ENTER, TAB, "s");
  assert.deepEqual(s.ran, []);
  s.press(ESC);
  assert.equal(s.closed(), 1);
});

test("one entry needs no selection hint", (t) => {
  const s = screen(t, { ...DEFAULTS, entries: [ENTRIES[1]!] });
  assert.deepEqual(s.draw(WIDTH), [
    `── Ponygirls · 1 extension ${"─".repeat(40)} all quiet ──`,
    "▌ 📥 Inbox  nothing pending",
    "     Automation  on · global default",
    RULE,
    "⏎ inbox  s settings  tab all widgets  esc close",
  ]);
});

test("every line fits the pane at every width, with one widget or all of them; a state too long for its row goes under its name, whole", (t) => {
  const s = screen(t, DEFAULTS);
  s.board.summaries.cuckoo = { state: { text: "on · 3 objectives · the last checkpoint was interrupted by a reload and is not retried", state: "attention" }, facts: [[
    { label: "Journal", value: [{ text: "/home/u/.pi/agent/historian/projects/4be1c0a97d3f52e86a1b09c4d7f3e2a5b8c6d1e0f9a7b4c3d2e1f0a9b8c7d6e5/journal.md" }] },
  ]] };
  t.mock.timers.tick(REFRESH_MS);
  for (const expanded of [false, true]) {
    for (const width of [1, 8, 20, 40, 60, 80, 120, 170]) {
      for (const line of s.pane.render(width)) assert.ok(visibleWidth(line) <= width, `width ${width}, all widgets ${expanded}: ${JSON.stringify(line)}`);
    }
    s.press(TAB);
  }
  // 22 columns of marker, glyph and name leave 38 to a state beside the names; this one has 85.
  assert.deepEqual(s.draw(60).slice(6, 9), [
    "  🐦 Cuckoo",
    "     on · 3 objectives · the last checkpoint was interrupted",
    "     by a reload and is not retried",
  ]);
  assert.equal(s.draw(120)[6], "  🐦 Cuckoo           on · 3 objectives · the last checkpoint was interrupted by a reload and is not retried");
});

test("a viewport shorter than the list keeps the selected entry and its facts on screen, and the title says which entries are", (t) => {
  // Nine rows of chrome leave six lines to the list.
  const s = screen(t, { ...DEFAULTS, rows: 15 });
  assert.equal(s.draw(WIDTH)[0], `── Ponygirls · 1–3 of 5 extensions ${"─".repeat(30)} 1 needs you ──`);
  assert.deepEqual(s.draw(WIDTH).slice(1, -2), [
    "▌ 👥 Agents           2 running · 1 asks you",
    "     Running   builder 12m · reviewer-2 3m",
    "     Asks you  scout: Which branch should the fix target?",
    "  📥 Inbox            nothing pending",
    "",
    "  🐦 Cuckoo           on · 3 objectives",
  ]);
  s.press(END);
  assert.deepEqual(s.draw(WIDTH).slice(1, -2), [
    "  📥 Inbox            nothing pending",
    "",
    "  🐦 Cuckoo           on · 3 objectives",
    "  🗃️ Context archive  on · global default",
    "",
    "▌ ⚡ Fast mode        off · global",
  ]);
  assert.equal(s.draw(WIDTH)[0], `── Ponygirls · 2–5 of 5 extensions ${"─".repeat(30)} 1 needs you ──`);
  s.press(UP);
  assert.equal(s.draw(WIDTH)[4], "▌ 🗃️ Context archive  on · global default", "moving inside the window does not scroll it");
  assert.equal(s.draw(WIDTH)[0], `── Ponygirls · 2–4 of 5 extensions ${"─".repeat(30)} 1 needs you ──`, "its facts take the line the last entry had");
  s.press(HOME);
  assert.equal(s.draw(WIDTH)[1], "▌ 👥 Agents           2 running · 1 asks you");
  // Agents with its facts, Inbox and Cuckoo are whole on screen: a page is two entries.
  s.press(PAGE_DOWN);
  assert.equal(s.draw(WIDTH).find((line) => line.startsWith("▌")), "▌ 🐦 Cuckoo           on · 3 objectives");
});

test("a window starts with an entry's row, never with the facts of the entry above, and keeps the viewport's height", (t) => {
  // Seven lines for a list of twelve with every entry's facts shown.
  const s = screen(t, { ...DEFAULTS, rows: 16 });
  s.press(TAB, DOWN, DOWN);
  assert.deepEqual(s.draw(WIDTH), [
    `── Ponygirls · 2–4 of 5 extensions ${"─".repeat(30)} 1 needs you ──`,
    "  📥 Inbox            nothing pending",
    "     Automation  on · global default",
    "",
    "▌ 🐦 Cuckoo           on · 3 objectives",
    "     Record  3 objectives · 2 rules",
    "  🗃️ Context archive  on · global default",
    "     State  on (global default) · nothing archived on this branch yet",
    RULE,
    "↑↓ select  ⏎ reports  s settings  h history  ? questions",
    "tab selected widget only  esc close",
  ]);
  s.press(END);
  // Cuckoo, the archive and Fast mode take six lines: the seventh stays empty rather than show half of Inbox.
  assert.deepEqual(s.draw(WIDTH).slice(0, 8), [
    `── Ponygirls · 3–5 of 5 extensions ${"─".repeat(30)} 1 needs you ──`,
    "  🐦 Cuckoo           on · 3 objectives",
    "     Record  3 objectives · 2 rules",
    "  🗃️ Context archive  on · global default",
    "     State  on (global default) · nothing archived on this branch yet",
    "",
    "▌ ⚡ Fast mode        off · global",
    "",
  ]);
});

// In fullscreen mode pi lays the pane out: it measures the height the pane asks for, gives it a height, and draws
// the frame from parts that were made for the height of the frame before.
test("laid out by pi, a pane that grew asks for the frame of its new height, and that frame shows the whole list", (t) => {
  const s = screen(t, DEFAULTS);
  const lay = (height: number): string[] => renderLayoutFrame(s.pane, WIDTH, height, () => {}).lines.map((line) => line.replace(/\x1b\[[0-9;]*m/g, "").trimEnd());
  lay(12);
  assert.deepEqual(lay(12), s.draw(WIDTH), "at the height it asks for, the laid-out pane is the pane");
  s.press(TAB);
  const whole = s.draw(WIDTH);
  assert.equal(whole.length, 15);
  const asked = s.renders();
  const stale = lay(15);
  assert.deepEqual(stale.slice(10, 13), ["", "", ""], "the first frame at the new height still holds the nine lines of the old one");
  assert.equal(s.renders(), asked + 1, "so the pane asks for another frame");
  assert.deepEqual(lay(15), whole);
  assert.equal(s.renders(), asked + 1, "a frame at an unchanged height asks for nothing");
  // A terminal that leaves the pane less than it asks for: the list is a window that holds the selection.
  s.press(END);
  const last = s.draw(WIDTH);
  lay(9);
  assert.deepEqual(lay(9), [`── Ponygirls · 3–5 of 5 extensions ${"─".repeat(30)} 1 needs you ──`, ...last.slice(7, 13), ...last.slice(13)]);
  assert.equal(lay(9)[6], "▌ ⚡ Fast mode        off · global");
});

test("the pointer: a click on a row selects it, a click on a hint does what the hint says, the wheel moves the selection", (t) => {
  const s = screen(t, DEFAULTS);
  // Row 6 of the first frame is Cuckoo; a press alone only claims the click that follows.
  assert.deepEqual(mouse(s, "press", 10, 6)?.render, false);
  assert.equal(s.draw(WIDTH)[1], "▌ 👥 Agents           2 running · 1 asks you");
  assert.equal(mouse(s, "click", 10, 6)?.handled, true);
  assert.equal(s.draw(WIDTH)[4], "▌ 🐦 Cuckoo           on · 3 objectives");
  assert.equal(mouse(s, "click", 10, 3), undefined, "the blank line between groups is no row");

  // The hints of Cuckoo fill two lines; "s settings" starts at column 21 of the first.
  const hintRow = s.draw(WIDTH).length - 2;
  assert.equal(s.draw(WIDTH)[hintRow], "↑↓ select  ⏎ reports  s settings  h history  ? questions  tab all widgets");
  mouse(s, "click", 23, hintRow);
  assert.deepEqual(s.ran.map((action) => action.command), ["cuckoo settings"]);
  assert.equal(mouse(s, "click", 2, hintRow), undefined, "the selection hint is a key only");
  mouse(s, "click", 1, hintRow + 1);
  assert.equal(s.closed(), 1, "esc close on the second hint line");
  mouse(s, "click", 62, hintRow);
  assert.equal(s.draw(WIDTH).at(-1), "tab selected widget only  esc close");

  mouse(s, "wheel", 5, 5, 1);
  assert.ok(s.draw(WIDTH).some((line) => line.startsWith("▌ 🗃️ Context archive")));
  mouse(s, "wheel", 5, 5, -3);
  assert.equal(s.draw(WIDTH)[1], "▌ 👥 Agents           2 running · 1 asks you");
});

test("entries are drawn in the order they are given, grouped by the hundreds of their order", (t) => {
  const s = screen(t, { ...DEFAULTS, entries: [
    entry("agents", "Agents", "👥", PONY_ORDER.agents, []),
    entry("cuckoo", "Cuckoo", "🐦", PONY_ORDER.cuckoo, []),
    entry("fast", "Fast mode", "⚡", PONY_ORDER.fast, []),
  ] });
  assert.deepEqual(s.draw(WIDTH).slice(1, -2).map((line) => line.slice(2, 14).trimEnd()), ["👥 Agents", "   Running", "   Asks you", "", "🐦 Cuckoo", "", "⚡ Fast mode"]);
});
