import assert from "node:assert/strict";
import { test } from "node:test";
import { BORDER_ORDER, PLAIN_THEME } from "@ponygirls/pi-ui";
import { Badge, BADGE_KEY } from "../src/badge.ts";
import type { ConnectionStatus } from "../src/bridge.ts";
import { indicatorOf } from "../src/indicator.ts";

test("a socket that is open but has published nothing is a failure, and an attempt after a failure is still one", () => {
  const online: ConnectionStatus = { state: "online", presence: null, connectedMs: 5, retryMs: null, unrecovered: false };
  assert.equal(indicatorOf(online), "failing");
  assert.equal(indicatorOf({ ...online, state: "connecting" }), "live");
  assert.equal(indicatorOf({ ...online, state: "connecting", unrecovered: true }), "failing");
});

test("the badge is published once, redrawn in place, and taken off the border while Reins is off", () => {
  const calls: Array<{ key: string; factory: unknown; options: unknown }> = [];
  const badge = new Badge({ setWidget: (key: string, factory: unknown, options?: unknown) => { calls.push({ key, factory, options }); } });
  badge.show("none");
  assert.deepEqual(calls.map((call) => call.key), [], "off: nothing is published");
  badge.show("live");
  assert.deepEqual(calls.map((call) => [call.key, call.options]), [[BADGE_KEY, { placement: "borderBottomLeft", order: BORDER_ORDER.reins }]]);
  const tui = { renders: 0, requestRender() { tui.renders++; } };
  const component = (calls[0]!.factory as (tui: unknown, theme: unknown) => { render(width: number): string[]; renderCompact(width: number): string })(tui, PLAIN_THEME);
  const draw = (): string[] => [component.render(80)[0]!, component.renderCompact(80)];
  assert.deepEqual(draw(), [" 🪢 ", "🪢"]);
  badge.show("live");
  assert.equal(tui.renders, 0, "nothing changed on the border");
  badge.show("failing");
  assert.deepEqual([draw(), tui.renders, calls.length], [[" 🪢! ", "🪢!"], 1, 1]);
  badge.show("none");
  assert.deepEqual(calls.slice(1).map((call) => [call.key, call.factory]), [[BADGE_KEY, undefined]]);
  badge.remove();
  assert.equal(calls.length, 2, "nothing is left to remove");
  badge.show("live");
  assert.equal(calls.length, 3, "published again");
});

test("removing the badge on a context that Pi has replaced is quiet; any other refusal is not", () => {
  const refusing = (message: string) => new Badge({ setWidget: (_key: string, factory: unknown) => { if (factory === undefined) throw new Error(message); } });
  const replaced = refusing("This extension ctx is stale after session replacement or reload.");
  replaced.show("live");
  replaced.remove();
  const broken = refusing("the widget host is gone");
  broken.show("live");
  assert.throws(() => broken.remove(), /widget host is gone/);
});
