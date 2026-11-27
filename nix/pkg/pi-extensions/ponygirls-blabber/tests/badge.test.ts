/** The border badge of an enabled session, in its padded and compact forms. */
import assert from "node:assert/strict";
import test from "node:test";
import { visibleWidth } from "@earendil-works/pi-tui";
import { BORDER_ORDER, PLAIN_THEME, borderBadge, borderBadgeCompact, type UiTheme } from "@ponygirls/pi-ui";
import { blabberBadge, blabberBadgeCompact, type BadgeInput } from "../src/badge.ts";

const TAGGED: UiTheme = { fg: (color, text) => `<${color}>${text}</>`, bg: (_color, text) => text, bold: (text) => text };
const QUIET: BadgeInput = { room: "deploy-sync", link: "ok", waiting: 0, waitingDirect: 0 };

function forms(input: BadgeInput): [string, string, string] {
  const badge = blabberBadge(input);
  return [borderBadge(PLAIN_THEME, badge, 80), borderBadgeCompact(PLAIN_THEME, badge, 80), badge.state];
}

test("each state of the badge, padded and compact", () => {
  assert.deepEqual(forms(QUIET), [" 💬 deploy-sync ", "💬", "settled"]);
  assert.deepEqual(forms({ ...QUIET, waiting: 2 }), [" 💬 deploy-sync · 2 ", "💬2", "settled"]);
  assert.deepEqual(forms({ ...QUIET, waiting: 1, waitingDirect: 1 }), [" 💬 deploy-sync · 1 dm ", "💬1 dm", "attention"]);
  // The direct ones first: one direct and two others; all direct; none direct.
  assert.deepEqual(forms({ ...QUIET, waiting: 3, waitingDirect: 1 }), [" 💬 deploy-sync · 1 dm +2 ", "💬1 dm", "attention"]);
  assert.deepEqual(forms({ ...QUIET, waiting: 2, waitingDirect: 2 }), [" 💬 deploy-sync · 2 dm ", "💬2 dm", "attention"]);
  assert.deepEqual(forms({ ...QUIET, link: "offline", waiting: 3, waitingDirect: 1 }), [" 💬 deploy-sync · offline ", "💬off", "error"]);
  assert.deepEqual(forms({ ...QUIET, link: "stopped" }), [" 💬 deploy-sync · stopped ", "💬off", "error"]);
  // A room id the server could have sent malformed is not shown.
  assert.deepEqual(forms({ ...QUIET, room: "x\u001b[2J" }), [" 💬 ? ", "💬", "settled"]);
});

test("the compact form is never cut: the label, or 💬! for a state that needs the user, or the glyph alone", () => {
  const compact = (input: BadgeInput, width: number): string => blabberBadgeCompact(PLAIN_THEME, blabberBadge(input), width);
  const mixed = { ...QUIET, waiting: 3, waitingDirect: 1 };
  assert.equal(compact(mixed, 6), "💬1 dm");
  assert.equal(compact(mixed, 5), "💬!");
  assert.equal(compact(mixed, 3), "💬!");
  assert.equal(compact(mixed, 2), "💬");
  assert.equal(compact(mixed, 1), "");
  // A theme whose styling takes no columns, as the terminal's does.
  const SGR: UiTheme = { fg: (color, text) => `\x1b[${color === "warning" ? 33 : color === "error" ? 31 : 39}m${text}\x1b[39m`, bg: (_color, text) => text, bold: (text) => text };
  assert.equal(blabberBadgeCompact(SGR, blabberBadge(mixed), 4), "💬\x1b[33m!\x1b[39m", "in the attention state");
  assert.equal(compact({ ...QUIET, waiting: 12 }, 4), "💬12");
  assert.equal(compact({ ...QUIET, waiting: 12 }, 3), "💬", "a quiet count gives way to the glyph");
  assert.equal(compact({ ...QUIET, link: "offline" }, 4), "💬!");
  assert.equal(blabberBadgeCompact(SGR, blabberBadge({ ...QUIET, link: "stopped" }), 4), "💬\x1b[31m!\x1b[39m");
  for (let width = 0; width <= 12; width++) {
    for (const input of [QUIET, mixed, { ...QUIET, waiting: 2 }, { ...QUIET, link: "offline" as const }]) {
      const line = compact(input, width);
      assert.ok(visibleWidth(line) <= width && ["", "💬", "💬!", borderBadgeCompact(PLAIN_THEME, blabberBadge(input), 99)].includes(line), `${width}: ${line}`);
    }
  }
});

test("colour means state: attention for a waiting direct message, error for offline and stopped", () => {
  assert.equal(borderBadge(TAGGED, blabberBadge({ ...QUIET, waiting: 1, waitingDirect: 1 }), 80), " 💬 <warning>deploy-sync · 1 dm</> ");
  assert.equal(borderBadge(TAGGED, blabberBadge({ ...QUIET, link: "offline" }), 80), " 💬 <error>deploy-sync · offline</> ");
  assert.equal(borderBadgeCompact(TAGGED, blabberBadge({ ...QUIET, link: "offline" }), 80), "💬<error>off</>");
  assert.equal(borderBadge(TAGGED, blabberBadge(QUIET), 80), " 💬 <muted>deploy-sync</> ");
  for (const width of [4, 8, 12, 30]) {
    assert.ok(visibleWidth(borderBadge(PLAIN_THEME, blabberBadge({ ...QUIET, waiting: 3, waitingDirect: 1 }), width)) <= width, `padded at ${width}`);
    assert.ok(visibleWidth(borderBadgeCompact(PLAIN_THEME, blabberBadge({ ...QUIET, waiting: 3, waitingDirect: 1 }), width)) <= width, `compact at ${width}`);
  }
});

test("the badge has its own place on the border, after the decision inbox", () => {
  assert.equal(BORDER_ORDER.blabber, 45);
  assert.ok(BORDER_ORDER.decisions < BORDER_ORDER.blabber && BORDER_ORDER.blabber < BORDER_ORDER.cuckoo);
});
