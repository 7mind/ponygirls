/**
 * The page through the proxy, in Chromium (U19's table): every file of the page carries the content security policy,
 * `nosniff`, `X-Frame-Options: DENY` and no referrer as the server sends them; a request with a foreign `Host` gets 421
 * and reaches no backend.
 *
 * "Every file of the page" is read as: every file Chromium loads for the page, signed out and signed in (the shell, the
 * account module and its pages, the design system), and in addition every file of the packaged web root requested
 * through the proxy; for each, the four headers through the proxy are exactly those the backend sends for the same
 * request (compared with a request straight to the backend), and they are the page's values; every response Chromium
 * received is checked, not one per path. "Reaches no backend": on the backend's side, the capture of its port shows no
 * connection opened and no byte sent to it while the foreign requests are answered, and a known-good request after them
 * (the positive control) opens exactly one connection there (the rendered proxy keeps no upstream connection open); the
 * server's request log has no line for a 421 request (the control is the only line).
 */
import assert from "node:assert/strict";
import type { Response as PageResponse } from "playwright-core";
import { UEBA_MEDIA_TYPE } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { header, raw } from "../lib/http.ts";
import { loginCard, userButton } from "../lib/browser.ts";
import type { Scenario, World } from "../lib/world.ts";
import type { Journal } from "../lib/journal.ts";

/** The page's policy as `blabber.http.WebRoot` sends it (blabber/README.md, "The web root"). */
const POLICY = "default-src 'self'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self'; font-src 'self'; " +
  "object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'";
const PAGE_HEADERS: ReadonlyArray<[string, string]> = [["Content-Security-Policy", POLICY], ["X-Content-Type-Options", "nosniff"],
  ["X-Frame-Options", "DENY"], ["Referrer-Policy", "no-referrer"]];
const LOG_BOUND_MS = 10_000;
/** How long the control request's connection may take to appear in the capture of the backend's port. */
const CAPTURE_BOUND_MS = 10_000;

/** The proxy's answer for `path` against the backend's own: each page header once, as the backend sent it. */
async function sameAsBackend(world: World, path: string, proxied: Array<[string, string]>, status: number): Promise<void> {
  const host = `localhost:${world.env.ports.listener}`;
  const direct = await raw(world.env.ports.backend, "GET", path, { Host: host }, null);
  assert.equal(direct.status, status, `${path}: the backend's status is the proxy's`);
  for (const [name, value] of PAGE_HEADERS) {
    const sent = header(direct, name), passed = proxied.filter(([key]) => key.toLowerCase() === name.toLowerCase()).map(([, v]) => v);
    assert.deepEqual(sent, [value], `${path}: the backend sends ${name} once with the page's value`);
    assert.deepEqual(passed, sent, `${path}: ${name} through the proxy as the backend sent it`);
  }
}

async function loggedAfter(world: World, before: number, route: string): Promise<number> {
  const deadline = Date.now() + LOG_BOUND_MS;
  while (!world.env.requests.slice(before).some((event) => event.route === route)) {
    if (Date.now() > deadline) throw new assert.AssertionError({ message: `expected the sentinel ${route} in the server's log` });
    await new Promise((resolve) => setTimeout(resolve, 50));
  }
  return world.env.requests.length - before;
}

async function run(world: World, journal: Journal): Promise<void> {
  const files: Array<{ path: string; status: number; headers: Array<[string, string]> }> = [];
  const recording: Array<Promise<void>> = [];
  const record = async (response: PageResponse) => {
    const url = new URL(response.url());
    if (url.origin !== world.origin || url.pathname.startsWith("/api/")) return;
    files.push({ path: url.pathname, status: response.status(), headers: (await response.headersArray()).map(({ name, value }) => [name, value]) });
  };

  journal.step("the page signed out, in Chromium, through the proxy");
  const out = await world.tab();
  out.page.on("response", (response) => { recording.push(record(response)); });
  await world.open(out.page, "");
  await loginCard(out.page).waitFor();
  await out.page.getByRole("link", { name: "Create an account", exact: true }).click();
  await out.page.locator('form[data-view="signup"]').waitFor();

  journal.step("the page signed in (alice), the room list and the account pages");
  const alice = await world.signedIn("alice");
  const signedIn = await world.tab();
  signedIn.page.on("response", (response) => { recording.push(record(response)); });
  await world.browsers.adopt(signedIn.context, alice);
  await world.open(signedIn.page, "");
  await userButton(signedIn.page, "alice").waitFor();
  for (const section of ["profile", "password", "two-factor", "tokens"]) {
    await world.open(signedIn.page, `#account/${section}`);
    // A declared account's sections may say that its credentials are the configuration's: any section shown will do.
    await signedIn.page.locator("[data-account-outlet] section[data-view]").first().waitFor();
  }
  await world.open(signedIn.page, "#/connect");
  await signedIn.page.waitForLoadState("load");
  await Promise.all(recording);
  await world.endScenario(journal);

  assert.ok(files.length > 0, "Chromium loaded files of the page");
  journal.check(`${files.length} responses of files Chromium loaded: ${[...new Set(files.map((file) => file.path))].sort().join(", ")}`);
  for (const [index, { path, status, headers }] of files.entries()) {
    assert.ok(status === 200 || status === 304, `${path}: loaded (${status})`);
    for (const [name, value] of PAGE_HEADERS) {
      assert.deepEqual(headers.filter(([key]) => key.toLowerCase() === name.toLowerCase()).map(([, v]) => v), [value], `${path} (response ${index + 1}): ${name} in Chromium`);
    }
    await sameAsBackend(world, path, headers, 200);
  }

  journal.step("every file of the packaged web root through the proxy, against the backend");
  const host = `localhost:${world.env.ports.listener}`;
  const all = world.env.webRootFiles();
  for (const path of all) {
    const proxied = await raw(world.env.ports.listener, "GET", path, { Host: host }, null);
    assert.equal(proxied.status, 200, `${path}: 200 through the proxy`);
    await sameAsBackend(world, path, proxied.headers, 200);
  }
  const missing = await raw(world.env.ports.listener, "GET", "/no-such-file.js", { Host: host }, null);
  assert.equal(missing.status, 404, "a missing file is the backend's 404");
  await sameAsBackend(world, "/no-such-file.js", missing.headers, 404);
  journal.check(`${all.length} files of the web root and a missing one carry the four headers as the backend sends them`);

  journal.step("foreign Host values: 421 from the proxy, nothing reaches the backend (its port's capture, its log)");
  const backend = world.env.ports.backend;
  const before = world.env.requests.length;
  const watch = world.capture.watch(backend);
  try {
    const foreignFrom = Date.now();
    const foreign = ["elsewhere.example", `127.0.0.1:${world.env.ports.listener}`, `localhost:${world.env.ports.listener + 1}`,
      `sub.localhost:${world.env.ports.listener}`, `localhost.example:${world.env.ports.listener}`, "localhost:80"];
    for (const value of foreign) {
      for (const path of ["/", "/index.html", "/api/versions", "/api/account/v1/policy"]) {
        const answer = await raw(world.env.ports.listener, "GET", path, { Host: value, ...(path.startsWith("/api/") ? { Accept: UEBA_MEDIA_TYPE } : {}) }, null);
        assert.equal(answer.status, 421, `Host ${value} ${path}: 421`);
      }
    }
    const page = (await world.tab()).page;
    const response = await page.goto(`http://127.0.0.1:${world.env.ports.listener}/`);
    assert.equal(response?.status(), 421, "Chromium at the listener's address as Host: 421");
    const controlFrom = Date.now();
    const sentinel = await raw(world.env.ports.listener, "GET", "/api/versions", { Host: host, Accept: UEBA_MEDIA_TYPE }, null);
    assert.equal(sentinel.status, 200, "the control request is admitted");
    assert.deepEqual(header(sentinel, "Content-Type"), [UEBA_MEDIA_TYPE], "the proxy passed the negotiated version response");
    const deadline = Date.now() + CAPTURE_BOUND_MS;
    while (!watch.segments().some((segment) => segment.at >= controlFrom && segment.syn)) {
      if (Date.now() > deadline) throw new assert.AssertionError({ message: "the control request's connection to the backend's port was not captured" });
      await new Promise((resolve) => setTimeout(resolve, 50));
    }
    // A connection opened or a byte sent; a pure acknowledgement or close of an earlier connection (the driver's own
    // keep-alive connections of the comparisons above) is neither.
    const segments = watch.segments().filter((segment) => segment.syn || segment.length > 0);
    // The signed-in page's live socket, which the proxy relays to the backend, carries the page's own pings at any time
    // (one fell into the window in a run): segments on a connection the capture knows as a live socket toward the
    // backend's port are that socket's, not a foreign request's (those are answered 421 by the proxy, never upgraded).
    const live = new Set(world.capture.frames().filter((frame) => frame.destinationPort === backend).map((frame) => frame.sourcePort));
    const during = segments.filter((segment) => segment.at >= foreignFrom && segment.at < controlFrom && !live.has(segment.sourcePort));
    const relayed = segments.filter((segment) => segment.at >= foreignFrom && segment.at < controlFrom && live.has(segment.sourcePort)).length;
    if (relayed > 0) journal.observation(`${relayed} segments of a live socket toward the backend's port during the window (the signed-in page's)`);
    assert.equal(during.length, 0, `no segment toward the backend's port while the foreign requests were answered (${during.filter((segment) => segment.syn).length} connections, ${during.length} segments)`);
    const control = segments.filter((segment) => segment.at >= controlFrom);
    const opened = new Set(control.filter((segment) => segment.syn).map((segment) => segment.sourcePort));
    assert.equal(opened.size, 1, `the control opened one connection to the backend's port (${opened.size})`);
    assert.ok(control.every((segment) => opened.has(segment.sourcePort)), "every segment toward the backend's port after the control is on its connection");
    assert.ok(control.some((segment) => segment.length > 0), "the control's request reached the backend's port");
    journal.check(`${foreign.length * 4 + 1} requests with a foreign Host: 421, no connection to the backend's port and no byte sent there; the control: one connection there`);
  } finally { watch.stop(); }
  const lines = await loggedAfter(world, before, "versions");
  assert.equal(lines, 1, `the server logged only the control after the foreign requests (${lines} lines)`);
  journal.check("none of them in the server's log; the control is its only line");
}

export const pageThroughProxy: Scenario = {
  name: "page-through-proxy",
  part: "A",
  criterion: "Every file of the page carries the content security policy, nosniff, X-Frame-Options: DENY and no referrer as the server sends them; a request with a foreign Host gets 421 and reaches no backend.",
  run,
};
