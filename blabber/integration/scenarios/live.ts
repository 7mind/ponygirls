/**
 * A browser session's live socket on the native executable (U19's table): the upgrade succeeds with the session's
 * cookie; the socket survives at least two of the server's 30 s heartbeats with the browser answering; a sign-out closes
 * it with 4401.
 *
 * Observed: the session is the page's own (signed in through the login card); the upgrade is the server's request line
 * of route `live` with status 101 and the page's account and credential (the credential `whoami` reported to the page);
 * the heartbeat is read from the capture of the socket's frames (`lib/capture.ts`): each server ping leaves the server on
 * the backend's port and reaches the browser through the proxy, the browser's pong (masked) carries the ping's payload
 * and reaches the server, and the server's third ping proves the
 * second pong was taken (the server sends a ping only when the previous one is answered,
 * and closes the socket with 1001 otherwise: `LiveHub.heartbeat`). The cadence: the two intervals between the first
 * three pings, from the capture's timestamps, each between `CADENCE_LOWER_MS` and `CADENCE_UPPER_MS` around the
 * server's 30 s (it sleeps its heartbeat, checks the session, then pings). Real time: the server's 30 s heartbeat is the
 * subject, which the run does not control. The sign-out is the page's menu; the close is the browser's own `CloseEvent`
 * of that socket (recorded by the page, a wrapper of `WebSocket` installed before the page's scripts) with code 4401,
 * and the server's close frame with 4401 on that connection.
 */
import assert from "node:assert/strict";
import { decodeUeba } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import type { Page, WebSocket } from "playwright-core";
import { closeCode, OPCODE, type ControlFrame } from "../lib/capture.ts";
import { loginCard, pageBytes, signInThroughPage, signOutThroughPage, userButton } from "../lib/browser.ts";
import type { Journal } from "../lib/journal.ts";
import type { Scenario, World } from "../lib/world.ts";

/** The server's heartbeat (`LiveTiming.Production`). */
const HEARTBEAT_MS = 30_000;
/** Pings to observe: the third shows that the second was answered. */
const PINGS = 3;
/** The interval between two pings the scenario accepts: the server's sleep is the lower end (less a millisecond's
 * rounding of the capture's clock), its session check and scheduling under load the upper. */
const CADENCE_LOWER_MS = HEARTBEAT_MS - 1;
const CADENCE_UPPER_MS = HEARTBEAT_MS + 5_000;
/** Beyond the third ping's latest due time, what the capture's delivery may add before the scenario fails. */
const HEARTBEAT_SLACK_MS = 5_000;
const CLOSE_BOUND_MS = 15_000;
const POLL_MS = 500;
const never = new AbortController().signal;

/** Installed before the page's scripts: every `WebSocket` the page opens records its `CloseEvent` (code, cleanliness)
 * in `window.integrationCloses`, by the order the sockets were opened. */
function recordCloses(): void {
  const Native = window.WebSocket;
  const closes: Array<{ socket: number; code: number; clean: boolean }> = [];
  let opened = 0;
  Object.assign(window, { integrationCloses: closes });
  window.WebSocket = class extends Native {
    constructor(url: string | URL, protocols?: string | string[]) {
      super(url, protocols);
      const socket = opened++;
      this.addEventListener("close", (event) => closes.push({ socket, code: event.code, clean: event.wasClean }));
    }
  };
}
const closesOf = (page: Page) => page.evaluate(() => (window as unknown as { integrationCloses: Array<{ socket: number; code: number; clean: boolean }> }).integrationCloses);

/** The browser connections to the proxy's listener that received a server ping after `since`, by the browser's port:
 * every control frame on each (the server's unmasked, passed on by the proxy; the browser's masked). */
function browserLegs(all: ControlFrame[], listener: number, since: number): Map<number, ControlFrame[]> {
  const out = new Map<number, ControlFrame[]>();
  for (const frame of all) {
    if (frame.at < since) continue;
    const browserPort = frame.sourcePort === listener ? frame.destinationPort : frame.destinationPort === listener ? frame.sourcePort : null;
    if (browserPort === null) continue;
    out.set(browserPort, [...(out.get(browserPort) ?? []), frame]);
  }
  return new Map([...out].filter(([, list]) => list.some((frame) => frame.sourcePort === listener && !frame.masked && frame.opcode === OPCODE.ping)));
}

/** Control frames on the backend's port after `since`: what left the server (unmasked) and what reached it (masked). */
const backendLeg = (all: ControlFrame[], backend: number, since: number): ControlFrame[] =>
  all.filter((frame) => frame.at >= since && (frame.sourcePort === backend || frame.destinationPort === backend));

async function run(world: World, journal: Journal): Promise<void> {
  const room = world.unique("live");
  const backend = world.env.ports.backend;
  const helper = await world.signedIn("alice");
  await helper.person().join(new JoinRequest(room, "", undefined), never);

  journal.step("alice signs in through the page and opens a room");
  const { page, context } = await world.tab();
  await context.addInitScript(recordCloses);
  let tokenId: string | null = null;
  page.on("response", (response) => {
    if (new URL(response.url()).pathname === "/api/v1/whoami" && response.status() === 200) {
      void pageBytes(response).then((bytes) => { tokenId = decodeUeba(Identity.binCodec(), bytes).tokenId; }).catch(() => undefined);
    }
  });
  const sockets: WebSocket[] = [];
  const closed: WebSocket[] = [];
  const closedCount = (): number => closed.length;
  page.on("websocket", (socket) => { sockets.push(socket); socket.on("close", () => closed.push(socket)); });
  const since = Date.now();
  await world.open(page, `#/room/${room}`);
  await signInThroughPage(page, "alice", world.password("alice"));
  await userButton(page, "alice").waitFor();
  await page.locator('button.conn[data-state="connected"]').waitFor();
  assert.equal(sockets.length, 1, "one live socket");
  const socket = sockets[0]!;
  assert.equal(new URL(socket.url()).pathname, "/api/v1/live", "the socket is the live route through the proxy");
  assert.equal(new URL(socket.url()).host, new URL(world.origin).host, "on the proxy's origin");
  const opened = Date.now();

  const upgrades = world.env.requests.filter((event) => event.route === "live" && event.at >= since);
  assert.equal(upgrades.length, 1, `one upgrade in the server's log (${upgrades.length})`);
  assert.equal(upgrades[0]!.status, 101, "the upgrade switched protocols");
  assert.equal(upgrades[0]!.userId, "alice", "the upgrade authenticated alice");
  assert.ok(tokenId !== null, "the page read its identity");
  assert.equal(upgrades[0]!.tokenId, tokenId, "with the page's own session (the credential whoami reported to the page)");
  journal.check("the upgrade: 101, alice, the page's session credential");

  journal.step(`waiting for ${PINGS} heartbeats of the server (real time, ${HEARTBEAT_MS / 1000} s each)`);
  const listener = world.env.ports.listener;
  const deadline = opened + PINGS * CADENCE_UPPER_MS + HEARTBEAT_SLACK_MS;
  let connection: number | null = null;
  let frames: ControlFrame[] = [];
  const pingsOf = (list: ControlFrame[]) => list.filter((frame) => frame.sourcePort === listener && !frame.masked && frame.opcode === OPCODE.ping);
  for (;;) {
    const legs = browserLegs(world.capture.frames(), listener, since);
    assert.ok(legs.size <= 1, `one browser connection is pinged (${legs.size})`);
    if (legs.size === 1) [connection, frames] = [...legs.entries()][0]!;
    if (pingsOf(frames).length >= PINGS) break;
    assert.equal(closed.length, 0, "the page's socket stays open");
    if (Date.now() > deadline) throw new assert.AssertionError({ message: `expected ${PINGS} server pings within ${(deadline - opened) / 1000} s of the open (saw ${pingsOf(frames).length})` });
    await new Promise((resolve) => setTimeout(resolve, POLL_MS));
  }
  const pings = pingsOf(frames);
  const pongs = frames.filter((frame) => frame.destinationPort === listener && frame.masked && frame.opcode === OPCODE.pong);
  const server = backendLeg(world.capture.frames(), backend, since);
  const data = frames.filter((frame) => frame.opcode < OPCODE.close);
  assert.ok(data.some((frame) => frame.masked) && data.some((frame) => !frame.masked), "the browser and server exchanged data");
  assert.ok(data.every((frame) => frame.opcode === OPCODE.binary), "all live data crossed the proxy as binary messages");
  for (const [index, ping] of pings.slice(0, PINGS).entries()) {
    assert.ok(server.some((frame) => frame.sourcePort === backend && !frame.masked && frame.opcode === OPCODE.ping && frame.payload.equals(ping.payload)),
      `ping ${index + 1} left the server on the backend's port`);
  }
  for (const [index, ping] of pings.slice(0, PINGS - 1).entries()) {
    const answer = pongs.find((pong) => pong.at >= ping.at && pong.payload.equals(ping.payload));
    assert.ok(answer !== undefined, `the browser answered the server's ping ${index + 1} with its payload`);
    assert.ok(server.some((frame) => frame.destinationPort === backend && frame.masked && frame.opcode === OPCODE.pong && frame.payload.equals(ping.payload)),
      `the browser's pong ${index + 1} reached the server`);
  }
  assert.equal(frames.filter((frame) => frame.opcode === OPCODE.close).length, 0, "no close on the connection");
  assert.equal(closed.length, 0, "the page's socket is still open after the heartbeats");
  const gaps = pings.slice(1, PINGS).map((ping, index) => ping.at - pings[index]!.at);
  for (const [index, gap] of gaps.entries()) {
    assert.ok(gap >= CADENCE_LOWER_MS && gap <= CADENCE_UPPER_MS,
      `interval ${index + 1} between the server's pings is ${(gap / 1000).toFixed(3)} s, outside [${CADENCE_LOWER_MS / 1000}, ${CADENCE_UPPER_MS / 1000}] s`);
  }
  journal.check(`${pings.length} server pings ${gaps.map((gap) => (gap / 1000).toFixed(3)).join(" s, ")} s apart (each within [${CADENCE_LOWER_MS / 1000}, ${CADENCE_UPPER_MS / 1000}] s) reached the browser; it answered the first ${PINGS - 1}, each pong reached the server, which then pinged again; socket open ${((Date.now() - opened) / 1000).toFixed(0)} s`);

  journal.step("sign-out through the page's menu");
  const signOut = Date.now();
  await signOutThroughPage(page, "alice");
  await loginCard(page).waitFor();
  const closeDeadline = Date.now() + CLOSE_BOUND_MS;
  let close: ControlFrame | undefined;
  let after: ControlFrame[] = [];
  for (;;) {
    after = world.capture.frames().filter((frame) => frame.at >= signOut && (frame.sourcePort === connection || frame.destinationPort === connection));
    close = after.find((frame) => frame.sourcePort === listener && !frame.masked && frame.opcode === OPCODE.close);
    const pageClosed = (await closesOf(page)).some((entry) => entry.socket === 0);
    if (close !== undefined && closedCount() === 1 && pageClosed) break;
    if (Date.now() > closeDeadline) throw new assert.AssertionError({ message: `expected the server's close frame and the page's socket closed after the sign-out (close frame ${close !== undefined}, closed ${closedCount()}, CloseEvent ${pageClosed})` });
    await new Promise((resolve) => setTimeout(resolve, POLL_MS));
  }
  const fromBrowser = after.find((frame) => frame.destinationPort === listener && frame.masked && frame.opcode === OPCODE.close);
  journal.observation(`the first close frame on the connection came from ${fromBrowser !== undefined && fromBrowser.at < close.at ? "the browser" : "the server"}${fromBrowser === undefined ? "" : `; the browser's close code ${closeCode(fromBrowser)}`}`);
  const event = (await closesOf(page)).find((entry) => entry.socket === 0)!;
  assert.equal(event.code, 4401, `the browser's CloseEvent of the page's socket reports 4401 (${event.code})`);
  assert.equal(closeCode(close), 4401, `the server closed the socket with 4401 (${closeCode(close)})`);
  journal.check(`the server's close frame 4401 reached the page; the page's socket's CloseEvent reports 4401 (clean ${event.clean}); the page shows sign-in`);
}

export const liveSocket: Scenario = {
  name: "live-socket-heartbeat",
  part: "A",
  criterion: "The upgrade succeeds with the session's cookie; the socket survives at least two of the server's 30 s heartbeats with the browser answering; a sign-out closes it with 4401.",
  run,
};
