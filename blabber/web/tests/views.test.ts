/**
 * The views as the production components render them (their markup, never a message's text): an older page that could
 * not be read (R11), and Retry while the server's `Retry-After` runs (R09).
 */
import assert from "node:assert/strict";
import { READING, READING_ROOM } from "./view-props.ts";
import { test } from "node:test";
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { RoomPage } from "../src/RoomPage.tsx";
import { Timeline } from "../src/Timeline.tsx";
import type { ReadError, RoomView, TimelineView } from "../src/workspace.ts";

const NOW = 1_000_000;
function same(actual: unknown, expected: unknown, what: string): void { assert.ok(JSON.stringify(actual) === JSON.stringify(expected), what); }
// The room page asks the window whether the layout is narrow; on the server it is not.
Object.assign(globalThis, { window: { matchMedia: () => ({ matches: false }) } });
/** A room message: all the filter of "Direct only" looks at. */
const roomMessage = { seq: 7, to: [] } as unknown as Message;

/** A timeline whose older page failed; `messages`: what was read (the room page renders them, the filter only looks). */
function timeline(olderError: ReadError, messages: readonly Message[]): TimelineView {
  return { generation: 1, messages, others: new Set(), loading: false, startReached: false, olderLoading: false, error: null, olderError, head: 7, target: null };
}
function page(view: TimelineView): string {
  const room: RoomView = { id: "deploy-sync", access: "readable", timeline: view, roster: { value: null, loading: false, error: null, readAt: null } };
  return renderToStaticMarkup(createElement(RoomPage, { view: room, entry: null, rooms: null, account: "alice", bar: null, stale: false, now: () => NOW,
    loadOlder: () => undefined, retryTimeline: () => undefined, retryOlder: () => undefined, retryRoster: () => undefined, dismissTarget: () => undefined, ...READING_ROOM }));
}

test("R11: an older page that failed on the network or was refused says so with its own Retry; under Direct only no endless loading", () => {
  for (const error of [{ network: true, message: "network down", retryAt: null }, { network: false, message: "service unavailable", retryAt: null }]) {
    const markup = page(timeline(error, []));
    assert.ok(markup.includes("data-older-error") && markup.includes("Older messages could not be read"), `the notice (${error.network ? "network" : "refusal"})`);
    assert.ok(/data-older-error[\s\S]*?<button type="button" class="btn btn-sm"[^>]*>[\s\S]*?Retry<\/button>/.test(markup), "its own Retry");
    const filtered = renderToStaticMarkup(createElement(Timeline, { room: "deploy-sync", view: timeline(error, [roomMessage]), names: { account: "alice", displayName: () => null },
      directOnly: true, retentionDays: 30, loadOlder: () => undefined, ...READING }));
    assert.ok(!filtered.includes("Loading older messages"), "the filtered, empty view does not say it is loading");
  }
});

test("R09: Retry waits for the server's Retry-After and shows the wait", () => {
  const waiting = page(timeline({ network: false, message: "too many requests", retryAt: NOW + 30_000 }, []));
  assert.ok(/<button type="button" class="btn btn-sm" disabled=""[^>]*>[\s\S]*?Retry in 30 s<\/button>/.test(waiting), "disabled, with the wait");
  const due = page(timeline({ network: false, message: "too many requests", retryAt: NOW }, []));
  assert.ok(!due.includes("Retry in") && !/data-older-error[\s\S]*disabled=""/.test(due), "enabled once the deadline is reached");
});

test("U16-08: the person's pending messages and their controls are rendered whatever the state of the history read", () => {
  const pending = [{ requestId: "r1", to: [], body: "x", replyTo: null, state: { kind: "uncertain" as const, answered: false, refused: null } }];
  const states: Array<[string, TimelineView]> = [
    ["the first read failed", { generation: 1, messages: [], others: new Set(), loading: false, startReached: false, olderLoading: false, error: { network: true, message: "down", retryAt: null }, olderError: null, head: null, target: null }],
    ["the first read loading", { generation: 1, messages: [], others: new Set(), loading: true, startReached: false, olderLoading: false, error: null, olderError: null, head: null, target: null }],
  ];
  for (const [what, view] of states) {
    const markup = renderToStaticMarkup(createElement(Timeline, { room: "deploy-sync", view, names: { account: "alice", displayName: () => null }, directOnly: false, retentionDays: 30,
      loadOlder: () => undefined, ...READING, pending }));
    assert.ok(markup.includes('data-state="uncertain"') && markup.includes("Not confirmed") && /<button[^>]*>[\s\S]*?Retry<\/button>/.test(markup) && markup.includes("Copy text"), `the card with Retry and Copy text (${what})`);
  }
});

test("U16-09 (declined, confirmed): a pending body goes through the same safe renderer as a stored one: no raw HTML, links only http and https", () => {
  const body = "<img src=x onerror=1> <script>1</script> [x](javascript:alert(1)) [y](data:text/html,1) https://example.org/safe";
  const view: TimelineView = { generation: 1, messages: [], others: new Set(), loading: false, startReached: true, olderLoading: false, error: null, olderError: null, head: 0, target: null };
  const markup = renderToStaticMarkup(createElement(Timeline, { room: "deploy-sync", view, names: { account: "alice", displayName: () => null }, directOnly: false, retentionDays: 30,
    loadOlder: () => undefined, ...READING, pending: [{ requestId: "r1", to: [], body, replyTo: null, state: { kind: "sending" as const } }] }));
  assert.ok(!/<img|<script/.test(markup), "no element from the body");
  same([...markup.matchAll(/href="([^"]*)"/g)].map((match) => match[1]), ["https://example.org/safe"], "only the https address is a link");
});
