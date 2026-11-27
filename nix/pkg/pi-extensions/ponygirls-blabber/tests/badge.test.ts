/** The border badge of an enabled session, in its padded and compact forms. */
import assert from "node:assert/strict";
import test from "node:test";
import { visibleWidth } from "@earendil-works/pi-tui";
import { BORDER_ORDER, PLAIN_THEME, borderBadge, borderBadgeCompact, type UiTheme } from "@ponygirls/pi-ui";
import { blabberBadge, type BadgeInput } from "../src/badge.ts";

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
  assert.deepEqual(forms({ ...QUIET, waiting: 3, waitingDirect: 1 }), [" 💬 deploy-sync · 3, 1 dm ", "💬3, 1 dm", "attention"]);
  assert.deepEqual(forms({ ...QUIET, link: "offline", waiting: 3, waitingDirect: 1 }), [" 💬 deploy-sync · offline ", "💬off", "error"]);
  assert.deepEqual(forms({ ...QUIET, link: "stopped" }), [" 💬 deploy-sync · stopped ", "💬off", "error"]);
  // A room id the server could have sent malformed is not shown.
  assert.deepEqual(forms({ ...QUIET, room: "x\u001b[2J" }), [" 💬 ? ", "💬", "settled"]);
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
