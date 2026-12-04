/** The border badge of an enabled session, in its padded and compact forms. */
import assert from "node:assert/strict";
import test from "node:test";
import { visibleWidth } from "@earendil-works/pi-tui";
import { PLAIN_THEME, borderBadge, borderBadgeCompact, type UiTheme } from "@ponygirls/pi-ui";
import { blabberBadge, blabberBadgeCompact, blabberOverview, type BadgeInput } from "../src/badge.ts";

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

// ---- the /pony overview ---------------------------------------------------------------------

const ROOM_FACT = { label: "Room", value: [{ text: "deploy-sync" }] };
const LINK_OK = { label: "Link", value: [{ text: "ok", state: "ok" }] };

test("overview: a session in no room is off; one enabled without connection settings is not configured", () => {
  assert.deepEqual(blabberOverview({ kind: "off" }), {
    state: { text: "off", state: "settled" },
    facts: [[{ label: "State", value: [{ text: "off", state: "settled" }, { text: "/blabber enable <room> joins one" }] }]],
  });
  assert.deepEqual(blabberOverview({ kind: "unconfigured" }), {
    state: { text: "not configured", state: "settled" },
    facts: [[{ label: "State", value: [{ text: "not configured", state: "settled" }, { text: "/blabber says how to configure it" }] }]],
  });
});

test("overview: in a room the session is healthy while the link works, also with messages waiting; a waiting direct message asks for attention", () => {
  const room = (badge: BadgeInput) => blabberOverview({ kind: "room", badge, stopped: null });
  assert.deepEqual(room(QUIET), { state: { text: "deploy-sync", state: "ok" }, facts: [[ROOM_FACT, LINK_OK]] });
  assert.deepEqual(room({ ...QUIET, waiting: 2 }), {
    state: { text: "deploy-sync · 2 waiting", state: "ok" },
    facts: [[ROOM_FACT, LINK_OK, { label: "Waiting", value: [{ text: "2 messages" }] }]],
  });
  assert.deepEqual(room({ ...QUIET, waiting: 3, waitingDirect: 1 }), {
    state: { text: "deploy-sync · 3 waiting", state: "attention" },
    facts: [[ROOM_FACT, LINK_OK, { label: "Waiting", value: [{ text: "1 direct message", state: "attention" }, { text: "2 others" }] }]],
  });
  // One of each; all direct; counts with thousands separators.
  assert.deepEqual(room({ ...QUIET, waiting: 1 }).facts[0][2], { label: "Waiting", value: [{ text: "1 message" }] });
  assert.deepEqual(room({ ...QUIET, waiting: 2, waitingDirect: 1 }).facts[0][2], { label: "Waiting", value: [{ text: "1 direct message", state: "attention" }, { text: "1 other" }] });
  assert.deepEqual(room({ ...QUIET, waiting: 2, waitingDirect: 2 }).facts[0][2], { label: "Waiting", value: [{ text: "2 direct messages", state: "attention" }] });
  assert.deepEqual(room({ ...QUIET, waiting: 1200 }).state, { text: "deploy-sync · 1,200 waiting", state: "ok" });
});

test("overview: an outage and a stop are errors, as on the badge; the stop is shown with its reason", () => {
  assert.deepEqual(blabberOverview({ kind: "room", badge: { ...QUIET, link: "offline", waiting: 3, waitingDirect: 1 }, stopped: null }), {
    state: { text: "deploy-sync · offline", state: "error" },
    facts: [[
      ROOM_FACT,
      { label: "Link", value: [{ text: "offline", state: "error" }, { text: "retrying" }] },
      { label: "Waiting", value: [{ text: "1 direct message", state: "attention" }, { text: "2 others" }] },
    ]],
  });
  assert.deepEqual(blabberOverview({ kind: "room", badge: { ...QUIET, link: "stopped" }, stopped: "unauthorized: the token was revoked" }), {
    state: { text: "deploy-sync · stopped", state: "error" },
    facts: [[ROOM_FACT, { label: "Link", value: [{ text: "stopped", state: "error" }, { text: "unauthorized: the token was revoked" }] }]],
  });
  // A reason longer than 80 characters is cut; a room id that could have arrived malformed is not shown.
  const long = blabberOverview({ kind: "room", badge: { ...QUIET, link: "stopped" }, stopped: `endpoint-changed: ${"x".repeat(100)}` });
  assert.deepEqual(long.facts[0][1].value[1], { text: `endpoint-changed: ${"x".repeat(62)}…` });
  assert.deepEqual(blabberOverview({ kind: "room", badge: { ...QUIET, room: "x\u001b[2J" }, stopped: null }).state, { text: "?", state: "ok" });
});
