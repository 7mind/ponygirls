import assert from "node:assert/strict";
import { test } from "node:test";
import { BORDER_ORDER, PLAIN_THEME, type UiState } from "@ponygirls/pi-ui";
import { Badge, BADGE_KEY } from "../src/badge.ts";
import type { ConnectionStatus } from "../src/bridge.ts";
import { indicatorAfter, type Indicator } from "../src/indicator.ts";
import { connectionMeaning } from "../src/status.ts";

test("the indicator holds a failure through the attempts to reconnect, and a first attempt is no failure", () => {
  const course = (meanings: readonly UiState[]): Indicator[] => {
    let shown: Indicator = "none";
    return meanings.map((meaning) => (shown = indicatorAfter(shown, meaning)));
  };
  // Off, a first attempt, connected, an outage with two retries, connected again, off.
  assert.deepEqual(course(["settled", "running", "ok", "error", "running", "error", "running", "ok", "settled"]),
    ["none", "live", "live", "failing", "failing", "failing", "failing", "live", "none"]);
  // Switched off during an outage and on again: the new attempt does not inherit the failure.
  assert.deepEqual(course(["error", "settled", "running"]), ["failing", "none", "live"]);
});

test("a socket that is open but has published nothing is a failure, not a connection", () => {
  const online: ConnectionStatus = { state: "online", presence: null, connectedMs: 5, retryMs: null };
  assert.equal(connectionMeaning(online), "error");
  assert.equal(connectionMeaning({ ...online, state: "connecting" }), "running");
});

test("the badge is published once, redrawn in place, and taken off the border while Reins is off", () => {
  const calls: Array<{ key: string; factory: unknown; options: unknown }> = [];
  const badge = new Badge({ setWidget: (key: string, factory: unknown, options?: unknown) => { calls.push({ key, factory, options }); } });
  badge.update("settled");
  assert.deepEqual(calls.map((call) => call.key), [], "off: nothing is published");
  badge.update("running");
  assert.deepEqual(calls.map((call) => [call.key, call.options]), [[BADGE_KEY, { placement: "borderBottomLeft", order: BORDER_ORDER.reins }]]);
  const tui = { renders: 0, requestRender() { tui.renders++; } };
  const component = (calls[0]!.factory as (tui: unknown, theme: unknown) => { render(width: number): string[]; renderCompact(width: number): string })(tui, PLAIN_THEME);
  const draw = (): string[] => [component.render(80)[0]!, component.renderCompact(80)];
  assert.deepEqual(draw(), [" 🪢 ", "🪢"]);
  badge.update("ok");
  assert.equal(tui.renders, 0, "nothing changed on the border");
  badge.update("error");
  assert.deepEqual([draw(), tui.renders, calls.length], [[" 🪢! ", "🪢!"], 1, 1]);
  badge.update("running");
  assert.deepEqual(draw(), [" 🪢! ", "🪢!"], "a retry is not a recovery");
  badge.update("settled");
  assert.deepEqual(calls.slice(1).map((call) => [call.key, call.factory]), [[BADGE_KEY, undefined]]);
  badge.update("ok");
  assert.equal(calls.length, 3, "published again");
});

test("removing the badge on a context that Pi has replaced is quiet; any other refusal is not", () => {
  const refusing = (message: string) => new Badge({ setWidget: (_key: string, factory: unknown) => { if (factory === undefined) throw new Error(message); } });
  const replaced = refusing("This extension ctx is stale after session replacement or reload.");
  replaced.update("ok");
  replaced.remove();
  const broken = refusing("the widget host is gone");
  broken.update("ok");
  assert.throws(() => broken.remove(), /widget host is gone/);
});
