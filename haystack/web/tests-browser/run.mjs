import { prerequisites } from "./prerequisites.mjs";
// Controlled browser tests: real Chromium (HAYSTACK_CHROMIUM) or explicit
// Firefox (HAYSTACK_FIREFOX), real app + PG (HAYSTACK_TEST_PG), and built UI.
// Missing required prerequisites fail acceptance; no skip or fallback path.
//
// Run after `npm run build` (UI), with HAYSTACK_SERVER_COMMAND selecting the built Scala/native executable:
//   HAYSTACK_TEST_PG=... HAYSTACK_CHROMIUM=/nix/store/.../bin/chromium \
//     npm run test:browser -w web
import assert from "node:assert/strict";
import http from "node:http";
import os from "node:os";
import path from "node:path";
import { mkdtemp, writeFile, rm } from "node:fs/promises";
import { createHash, randomBytes } from "node:crypto";
import { fileURLToPath } from "node:url";
import express from "express";
import { chromium, firefox } from "playwright-core";
import { writePasswordHash } from "./credentials.mjs";
import { decodeAccountResponse, liveValue, postData, UEBA_MEDIA_TYPE } from "./wire.mjs";
import { ownedDatabase, configFor, atomicConfig, startServer, stopServer, publicClient, freePort } from "./native.mjs";

const CONN = process.env.HAYSTACK_TEST_PG;
const CHROMIUM = process.env.HAYSTACK_CHROMIUM;
const FIREFOX = process.env.HAYSTACK_FIREFOX;
const here = path.dirname(fileURLToPath(import.meta.url));
const webRoot = path.resolve(here, "..");

await prerequisites("main");

let database; let dir; let backend; let browser; let server;
const sockets = new Set();
let cleaning;
const cleanup = () => cleaning ??= (async () => {
  if (browser) await browser.close();
  await stopServer(backend);
  for (const socket of sockets) socket.destroy();
  if (server?.listening) await new Promise(resolve => server.close(resolve));
  if (database) await database.close();
  if (dir) await rm(dir, { recursive: true, force: true });
})();
process.once("SIGTERM", () => { void cleanup().finally(() => process.exit(143)); });
try {
dir = await mkdtemp(path.join(os.tmpdir(), "haystack-uitest-"));
database = await ownedDatabase({ connectionString: CONN, dir });
const humanToken = randomBytes(32).toString("base64url");
const humanPassword = randomBytes(32).toString("base64url");
await writePasswordHash(path.join(dir, "human.password"), humanPassword);
const agentToken = randomBytes(32).toString("base64url");
const digestOf = (t) => createHash("sha256").update(t, "ascii").digest("hex");
await writeFile(path.join(dir, "human.sha"), digestOf(humanToken) + "\n");
await writeFile(path.join(dir, "agent.sha"), digestOf(agentToken) + "\n");
const auth = {
  activityProjectId: "agent-activity",
  users: [
    { id: "op", type: "human", displayName: "Op", enabled: true, login: "op", passwordHashFile: path.join(dir, "human.password"), tokens: [{ id: "browser", hashFile: path.join(dir, "human.sha") }] },
    { id: "agent", type: "agent", displayName: "Agent", tokens: [{ id: "default", hashFile: path.join(dir, "agent.sha") }] },
  ],
  cookieSecure: true, allowedHosts: ["127.0.0.1", "localhost", "haystack.test"],
  allowedOrigins: [], insecureHttpOrigins: [], rateLimit: { windowMs: 60000, max: 600 },
};

// Test-only reverse proxy supplies controlled request interception. All real
// HTTP/WebSocket handling is performed by the separate Scala/native process.
const backendPort = await freePort();
const parent = express();
parent.use((req, res) => {
  const headers = { ...req.headers };
  const upstream = http.request({ hostname: "127.0.0.1", port: backendPort, path: req.originalUrl, method: req.method, headers }, (reply) => {
    res.writeHead(reply.statusCode, reply.headers); reply.pipe(res);
  });
  upstream.on("error", () => { if (!res.headersSent) res.set("Cache-Control", "no-store").status(503).end(); else res.destroy(); });
  req.pipe(upstream);
});
server = http.createServer(parent);
server.on("connection", socket => { sockets.add(socket); socket.once("close", () => sockets.delete(socket)); });
server.on("upgrade", (req, socket, head) => {
  const upstream = http.request({ hostname: "127.0.0.1", port: backendPort, path: req.url, method: "GET", headers: req.headers });
  upstream.on("upgrade", (reply, target, received) => {
    socket.write(`HTTP/1.1 ${reply.statusCode} ${reply.statusMessage}\r\n` + Object.entries(reply.headers).flatMap(([k,v]) => Array.isArray(v) ? v.map(x => `${k}: ${x}\r\n`) : [`${k}: ${v}\r\n`]).join("") + "\r\n");
    if (received.length) socket.write(received); if (head.length) target.write(head);
    socket.on("error", () => target.destroy()); target.on("error", () => socket.destroy());
    socket.pipe(target).pipe(socket);
  });
  upstream.on("response", (reply) => { socket.end(`HTTP/1.1 ${reply.statusCode} Rejected\r\nConnection: close\r\n\r\n`); });
  upstream.on("error", () => socket.destroy()); upstream.end();
});
await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
const base = `http://127.0.0.1:${server.address().port}`;
const insecureBase = `http://haystack.test:${server.address().port}`;
auth.allowedOrigins = [base, insecureBase]; auth.insecureHttpOrigins = [base, insecureBase];
const configFile = path.join(dir, "config.json");
const config = await configFor({ database: database.runtime, port: backendPort,
  webRoot: path.join(webRoot, "dist"), auth });
await atomicConfig(configFile, config);
backend = await startServer(configFile, backendPort, path.join(dir, "server.log"));
// Fixtures cross the authenticated current generated public HTTP boundary.
const seed = publicClient(base, agentToken);
const agent = { userId: "agent", type: "agent", tokenId: "default" };
let n = 0;
const rid = () => `0193e8d5-6f5c-7a1b-8c2d-${String(++n).padStart(12, "0")}`;
const docOf = (over) =>
  JSON.stringify({
    title: "t", description: "d", fields: {}, type: "fact", status: "actual",
    importance: "low", "human-attention": "cleared", links: [], ...over,
  });
// NOTE: raw text — a JS number literal would round before serialization.
await seed.put({ key: "ui:note", documentJson: '{"title":"hello memory","description":"d","fields":{"n":9007199254740993},"type":"fact","status":"actual","importance":"low","human-attention":"cleared","links":[]}', expectedRevision: 0, requestId: rid() }, agent);
await seed.put({ key: "ui:old", documentJson: docOf({ title: "buried memory", status: "archived" }), expectedRevision: 0, requestId: rid() }, agent);
await seed.put({ key: "ui:todo", documentJson: docOf({ title: "needs attention", type: "todo", "human-attention": "required" }), expectedRevision: 0, requestId: rid() }, agent);
await seed.put({
  key: "ui:xss",
  documentJson: docOf({ title: '<script>alert("xss")</script><img src=x onerror=alert(2)>', description: "javascript:alert(3)" }),
  expectedRevision: 0, requestId: rid(),
}, agent);
await seed.put({ key: "u%3Ani:caf%C3%A9%20%F0%9F%90%8E", documentJson: docOf({ title: "unicode identity", fields: { fidelity: "canonical key" } }), expectedRevision: 0, requestId: rid() }, agent);

const skillMarkdown = [
  "---", "name: verify-release", "description: Verify a release artifact", "---", "# Verify a release", "",
  "Check the **artifact** and keep `raw bytes`.", "", "```typescript", "const value: number = 7;", "```", "",
  "| Check | Result |", "| --- | --- |", "| Digest | Match |", "",
  '[documentation](https://example.invalid/docs) [unsafe](javascript:alert(8))',
  '<script>alert(9)</script><img src=x onerror=alert(10)>',
  '![tracking](https://example.invalid/haystack-track.png)', "",
  "```html", '<img src=x onerror="alert(11)">', "```", "",
].join("\n");
const snippetContent = "{ pkgs }: { packages = [ pkgs.git ]; }";
const semanticFields = '{"label":"Literal **not bold**\\n🐎","count":9007199254740993,' +
  '"precision":0.12345678901234567890123456789,"enabled":true,"empty":null,' +
  '"config":{"nested":9007199254740993,"tags":["one","two"],"enabled":false},"tags":["one",2,null],' +
  `"skill":${JSON.stringify({ type: "md", content: skillMarkdown })},` +
  `"snippet":${JSON.stringify({ type: "code", language: "nix", content: snippetContent })},` +
  '"literal":{"type":"text","content":"# Literal *text*"},' +
  '"unknown":{"type":"html","content":"<b>preserved</b>"},' +
  '"extended":{"type":"md","content":"# preserved content","filename":"SKILL.md"},' +
  '"unsupported":{"type":"code","language":"fabricated-language","content":"literal <script>alert(12)</script>"}}';
await seed.put({ key: "ui:semantic", documentJson: docOf({ title: "Semantic fields", type: "skill-draft" }).replace('"fields":{}', `"fields":${semanticFields}`), expectedRevision: 0, requestId: rid() }, agent);
await seed.put({ key: "ui:root-array", documentJson: docOf({ title: "Root array", fields: ["literal", true, null] }), expectedRevision: 0, requestId: rid() }, agent);
await seed.put({ key: "ui:root-markdown", documentJson: docOf({ title: "Root Markdown", fields: { type: "md", content: "# Root content\n\nA paragraph." } }), expectedRevision: 0, requestId: rid() }, agent);

console.log(`# Browser: ${FIREFOX ? "Firefox" : "Chromium"}`);
browser = FIREFOX
  ? await firefox.launch({ executablePath: FIREFOX, firefoxUserPrefs: { "network.dns.localDomains": "haystack.test" } })
  : await chromium.launch({ executablePath: CHROMIUM, args: ["--no-sandbox", "--no-proxy-server", "--host-resolver-rules=MAP haystack.test 127.0.0.1"] });
const results = [];
const check = async (name, fn) => {
  console.log(`# check - ${name}`);
  try {
    await fn();
    results.push(`ok - ${name}`);
    console.log(`ok - ${name}`);
  } catch (err) {
    results.push(`FAIL - ${name}: ${err.message.split("\n")[0]}`);
    console.error(err);
    process.exitCode = 1;
  }
};

const navLink = (page, name) => page.getByRole("navigation", { name: "Main navigation" }).getByRole("link", { name, exact: true });
// The preset's list is shown once its entry is current; until then the previous list (kept mounted) is still visible.
const openPreset = async (page, name) => {
  await navLink(page, name).click();
  await page.getByRole("navigation", { name: "Main navigation" }).locator('[aria-current="page"]', { hasText: name }).waitFor();
};
// Sign out is a user-menu item handled by the shared account module.
const signOut = async (page) => {
  await page.getByRole("button", { name: "op", exact: true }).click();
  await page.getByRole("menuitem", { name: "Sign out", exact: true }).click();
};
const login = async (page, password) => {
  await page.goto(`${base}/#/browse`);
  await page.getByLabel("Username", { exact: true }).fill("op");
  await page.getByLabel("Password", { exact: true }).fill(password);
  await page.getByRole("button", { name: "Sign in" }).click();
  await navLink(page, "Browse").waitFor();
};

// The non-loopback http://haystack.test origin is not a secure context: no Fetch Metadata, so the account plane's
// reads rely on the account module's X-Account-Request header; sign-out stays module-owned.
await check("plain HTTP preview verifies heartbeat, account reads and module sign-out without secure-context APIs", async () => {
  const ctx = await browser.newContext();
  try {
    const page = await ctx.newPage();
    const errors = [];
    page.on("pageerror", (error) => errors.push(error.message));
    await page.goto(`${insecureBase}/#/browse`);
    assert.equal(await page.evaluate(() => isSecureContext), false);
    assert.equal(await page.evaluate(() => typeof crypto.randomUUID), "undefined");
    await page.getByLabel("Username", { exact: true }).fill("op");
    await page.getByLabel("Password", { exact: true }).fill(humanPassword);
    await page.getByRole("button", { name: "Sign in" }).click();
    await navLink(page, "Browse").waitFor();
    try {
      await page.getByRole("button", { name: "Connection: Live", exact: true }).waitFor({ timeout: 2000 });
    } catch (error) {
      throw new Error(`Heartbeat not verified: ${errors.join("; ") || error.message}`);
    }
    const cookie = (await ctx.cookies(insecureBase)).find((entry) => entry.name === "haystack-dev");
    assert.ok(cookie && cookie.httpOnly && !cookie.secure && cookie.sameSite === "Strict");
    assert.ok(cookie.value !== humanToken && cookie.value !== humanPassword, "browser credential must be independent of API tokens and passwords");
    assert.ok(cookie.expires > Date.now() / 1000 + 3600, "browser session must persist across browser restarts");
    await page.reload();
    await page.getByRole("button", { name: "Connection: Live", exact: true }).waitFor({ timeout: 3000 });
    assert.equal((await ctx.cookies(insecureBase)).find((entry) => entry.name === "haystack-dev").value, cookie.value);
    const reads = [];
    page.on("request", (request) => { if (request.method() === "GET" && new URL(request.url()).pathname === "/api/account/v1") reads.push(request); });
    await page.getByRole("button", { name: "op", exact: true }).click();
    await page.getByRole("menuitem", { name: "Access tokens", exact: true }).click();
    await page.getByRole("table", { name: "Access tokens", exact: true }).getByRole("row").filter({ hasText: "browser" }).waitFor();
    const headers = await reads[0].allHeaders();
    assert.equal(headers.origin, undefined, "a same-origin GET carries no Origin");
    assert.equal(headers["sec-fetch-site"], undefined, "no Fetch Metadata outside secure contexts");
    assert.equal((await reads[0].response()).status(), 200, "the account read is accepted on the plain-HTTP origin");
    const logout = page.waitForResponse((response) => new URL(response.url()).pathname === "/api/account/v1/logout");
    await signOut(page);
    assert.equal((await logout).status(), 200, "the module posts the sign-out");
    await page.getByLabel("Password", { exact: true }).waitFor();
    assert.equal((await ctx.cookies(insecureBase)).some((entry) => entry.name === "haystack-dev"), false);
    assert.deepEqual(errors, []);
  } finally { await ctx.close(); }
});

await check("canonical keys survive browsing", async () => {
  const ctx = await browser.newContext();
  try {
    const page = await ctx.newPage();
    await login(page, humanPassword);
    const response = page.waitForResponse((r) => r.url().endsWith("/api/v1/get"));
    await page.getByText("unicode identity", { exact: true }).click();
    assert.equal(postData((await response).request()).key, "u%3Ani:caf%C3%A9%20%F0%9F%90%8E");
    await page.getByText("canonical key", { exact: true }).waitFor();
  } finally { await ctx.close(); }
});

// 401 prompts sign-in; login works; reload keeps the session; the shared account page works against the
// real server's five account endpoints (degraded mode: no /policy, no /profile).
await check("login flow + persisted session", async () => {
  const ctx = await browser.newContext();
  const page = await ctx.newPage();
  const errors = [];
  page.on("pageerror", (error) => errors.push(error.message));
  page.on("dialog", (dialog) => { errors.push(`native dialog: ${dialog.message()}`); void dialog.dismiss(); });
  await page.goto(`${base}/#/browse`);
  await page.getByRole("button", { name: "Sign in" }).waitFor();
  await login(page, humanPassword);
  await page.getByText("hello memory").waitFor();
  await page.reload();
  await page.getByText("hello memory").waitFor({ timeout: 10000 });
  await page.getByRole("button", { name: "Connection: Live", exact: true }).waitFor();
  if (!FIREFOX) await ctx.grantPermissions(["clipboard-read", "clipboard-write"], { origin: base });
  await page.getByRole("button", { name: "op", exact: true }).click();
  await page.getByRole("menuitem", { name: "Access tokens", exact: true }).click();
  const tokens = page.getByRole("table", { name: "Access tokens", exact: true });
  await tokens.getByRole("row").filter({ hasText: "browser" }).waitFor();
  assert.equal(await page.getByRole("button", { name: "Revoke browser", exact: true }).count(), 0, "configured token remains immutable");
  const tokenName = "Browser acceptance token";
  await page.getByRole("button", { name: "New token", exact: true }).first().click();
  await page.getByLabel("Name", { exact: true }).fill(tokenName);
  const created = page.waitForResponse(response => new URL(response.url()).pathname === "/api/account/v1/tokens");
  await page.getByRole("button", { name: "Create token", exact: true }).click();
  const creation = await created;
  assert.equal(creation.status(), 200, "actual account endpoint accepts the actor-bound token request");
  const secret = page.getByLabel("One-time token secret", { exact: true });
  await secret.waitFor();
  await page.getByRole("button", { name: "Reveal", exact: true }).click();
  const issuedSecret = await secret.inputValue();
  assert.ok(issuedSecret.length > 0 && issuedSecret !== humanPassword && issuedSecret !== humanToken);
  await page.getByRole("button", { name: "Copy secret", exact: true }).click();
  if (FIREFOX) await page.getByRole("status").filter({ hasText: /Secret copied|Clipboard unavailable/ }).first().waitFor();
  else await page.getByRole("status").filter({ hasText: "Secret copied to clipboard" }).waitFor();
  const issuedWhoami = () => fetch(`${base}/api/v1/whoami`, { headers: { Accept: UEBA_MEDIA_TYPE, Authorization: `Bearer ${issuedSecret}`, "X-Haystack-Version": "1.0.0" }, signal: AbortSignal.timeout(15000) });
  assert.equal((await issuedWhoami()).status, 200, "issued token authenticates through the real API bearer boundary");
  const accountResponse = await ctx.request.get(`${base}/api/account/v1`, { headers: { Origin: base, Accept: UEBA_MEDIA_TYPE } });
  assert.equal(accountResponse.status(), 200);
  assert.equal(accountResponse.headers()["content-type"], UEBA_MEDIA_TYPE);
  const accountBytes = await accountResponse.body();
  decodeAccountResponse("GET", "/api/account/v1", accountResponse.status(), accountBytes);
  assert.ok(!accountBytes.includes(issuedSecret), "listed metadata must not reveal the one-time token secret");
  await page.getByRole("button", { name: "I have saved it", exact: true }).click();
  await page.getByRole("dialog").getByRole("button", { name: "Yes, I have saved it", exact: true }).click();
  await secret.waitFor({ state: "detached" });
  await page.getByRole("button", { name: `Revoke ${tokenName}`, exact: true }).click();
  await page.getByRole("dialog").getByRole("button", { name: "Revoke token", exact: true }).click();
  await page.getByRole("status").filter({ hasText: `Token “${tokenName}” revoked` }).waitFor();
  assert.equal((await issuedWhoami()).status, 401, "revocation immediately rejects the issued bearer without logging the browser out");
  await navLink(page, "Browse").click();
  await page.getByText("hello memory").waitFor();
  // Logout clears it, even across history navigation.
  await signOut(page);
  await page.getByRole("button", { name: "Sign in" }).waitFor();
  await page.goBack();
  await page.getByRole("button", { name: "Sign in" }).waitFor({ timeout: 10000 });
  assert.deepEqual(errors, []);
  await ctx.close();
});

// Search, diagnostics and archive expressions.
await check("gateway outages are connection failures and preserve the session across refreshes", async () => {
  const ctx = await browser.newContext();
  try {
    const page = await ctx.newPage();
    await page.goto(`${base}/#/browse`);
    await page.getByLabel("Username", { exact: true }).fill("op");
    await page.getByLabel("Password", { exact: true }).fill(humanPassword);
    for (const status of [502, 503, 504]) {
      await page.route("**/api/account/v1/login", (route) => route.fulfill({ status, contentType: "text/html", body: "Service unavailable" }));
      await page.getByRole("button", { name: "Sign in", exact: true }).click();
      await page.getByRole("alert").waitFor();
      assert.match(await page.getByRole("alert").textContent(), /credentials have not been rejected/, `HTTP ${status} must be a connection failure`);
      assert.equal(await page.getByLabel("Username", { exact: true }).inputValue(), "op");
      await page.getByLabel("Password", { exact: true }).fill(humanPassword);
      await page.unroute("**/api/account/v1/login");
    }
    await page.getByRole("button", { name: "Sign in", exact: true }).click();
    await navLink(page, "Browse").waitFor();
    const session = (await ctx.cookies(base)).find((cookie) => cookie.name === "haystack-dev");
    assert.ok(session);
    for (const status of [502, 503, 504]) {
      await page.route("**/api/**", (route) => route.fulfill({ status, contentType: "text/html", body: "Service unavailable" }));
      await page.getByRole("button", { name: "Search", exact: true }).click();
      await page.getByText(/Server unreachable/).waitFor({ timeout: 3000 });
      await page.reload();
      await page.getByRole("alert").filter({ hasText: "Server unreachable" }).waitFor();
      assert.equal(await page.getByLabel("Password", { exact: true }).count(), 0);
      assert.ok((await ctx.cookies(base)).find((cookie) => cookie.name === session.name).value === session.value, "outage must preserve the session token");
      await page.unroute("**/api/**");
      await page.reload();
      await navLink(page, "Browse").waitFor();
    }
  } finally { await ctx.close(); }
});

// Owner decision (spec §9.3): the shared radius tokens replace Haystack's square corners.
await check("system theme changes update native controls and shared radius tokens without reloading", async () => {
  const ctx = await browser.newContext({ colorScheme: "light", viewport: { width: 1440, height: 1000 } });
  try {
    const page = await ctx.newPage();
    await login(page, humanPassword);
    const theme = () => page.evaluate(() => {
      const root = getComputedStyle(document.documentElement);
      const query = document.querySelector('input[role="combobox"]');
      return { scheme: root.colorScheme, background: root.backgroundColor, foreground: root.color,
        controlScheme: getComputedStyle(query).colorScheme };
    });
    const light = await theme();
    assert.equal(light.scheme, "light");
    const radius = (locator) => locator.evaluate((element) => getComputedStyle(element).borderTopLeftRadius);
    const token = await page.evaluate(() => {
      const probe = document.body.appendChild(document.createElement("div"));
      probe.style.setProperty("border-radius", "var(--radius-md)");
      const value = getComputedStyle(probe).borderTopLeftRadius;
      probe.remove();
      return value;
    });
    assert.notEqual(token, "0px");
    // The query input is borderless inside its query bar, which draws the control's boundary.
    for (const control of [page.getByRole("combobox", { name: "Query", exact: true }).locator(".."), page.getByRole("button", { name: "Search", exact: true }), page.getByRole("button", { name: "Theme", exact: true })])
      assert.equal(await radius(control), token, "controls use the shared control radius");
    // The shared theme bootstrap follows the OS change on its media-query event (a task after emulation).
    await page.emulateMedia({ colorScheme: "dark" });
    await page.waitForFunction(() => document.documentElement.dataset.theme === "dark");
    const dark = await theme();
    assert.equal(dark.scheme, "dark");
    assert.equal(dark.controlScheme, "dark");
    assert.notEqual(dark.background, light.background);
    const luminance = (rgb) => rgb.match(/\d+/g).slice(0, 3).map(Number).map((channel) => {
      const value = channel / 255;
      return value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4;
    }).reduce((sum, value, i) => sum + value * [0.2126, 0.7152, 0.0722][i], 0);
    assert.ok(luminance(dark.background) < luminance(light.background));
    assert.ok((luminance(dark.foreground) + 0.05) / (luminance(dark.background) + 0.05) >= 4.5, "dark text contrast is insufficient");
    await page.getByRole("combobox", { name: "Query", exact: true }).fill("ty");
    await page.getByRole("option", { name: "type:", exact: true }).waitFor();
    await page.getByRole("combobox", { name: "Query", exact: true }).press("Escape");
    await page.setViewportSize({ width: 390, height: 844 });
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), "dark mobile page overflows");
    await page.emulateMedia({ colorScheme: "light" });
    await page.waitForFunction(() => document.documentElement.dataset.theme === "light");
    assert.equal((await theme()).scheme, "light");
  } finally { await ctx.close(); }
});

await check("an unavailable logout does not pretend the session was cleared", async () => {
  const ctx = await browser.newContext();
  try {
    const page = await ctx.newPage();
    await login(page, humanPassword);
    const session = (await ctx.cookies(base)).find((cookie) => cookie.name === "haystack-dev");
    await page.route("**/api/account/v1/logout", (route) => route.fulfill({ status: 503, contentType: "text/html", body: "Service unavailable" }));
    const response = page.waitForResponse((value) => value.url().endsWith("/api/account/v1/logout"));
    await signOut(page);
    await response;
    assert.equal(await page.getByLabel("Password", { exact: true }).count(), 0, "failed logout must retain signed-in identity");
    await page.getByRole("status").filter({ hasText: "Sign-out failed" }).waitFor({ timeout: 3000 });
    assert.ok((await ctx.cookies(base)).find((cookie) => cookie.name === session.name).value === session.value, "failed logout must preserve the session token");
    await page.unroute("**/api/account/v1/logout");
    await page.reload();
    await navLink(page, "Browse").waitFor();
    await signOut(page);
    await page.getByRole("button", { name: "Sign in", exact: true }).waitFor();
  } finally { await ctx.close(); }
});

await check("live writes refresh browse", async () => {
  const ctx = await browser.newContext();
  try {
    const page = await ctx.newPage();
    await login(page, humanPassword);
    await page.getByRole("button", { name: "Connection: Live", exact: true }).waitFor();
    await seed.put({ key: "live:external", documentJson: docOf({ title: "Written by an agent" }), expectedRevision: 0, requestId: rid() });
    await page.getByText("Written by an agent", { exact: true }).waitFor();
  } finally { await ctx.close(); }
});

await check("silent heartbeat loss opens an overlapping replacement", async () => {
  const ctx = await browser.newContext();
  try {
    const page = await ctx.newPage();
    let count = 0;
    let drop = false;
    let dropped = 0;
    let resolveDrop;
    const droppedFrame = new Promise((resolve) => { resolveDrop = resolve; });
    await page.clock.install();
    await page.routeWebSocket("**/api/v1/live", (socket) => {
      const id = ++count;
      const upstream = socket.connectToServer();
      upstream.onMessage((message) => {
        if (drop && id === 1 && liveValue(message).kind === "pong") { dropped++; resolveDrop(); return; }
        socket.send(message);
      });
    });
    await login(page, humanPassword);
    await page.getByRole("button", { name: "Connection: Live", exact: true }).waitFor();
    drop = true;
    await page.clock.runFor(10_000);
    await Promise.race([droppedFrame, new Promise((_, reject) => setTimeout(() => reject(new Error("No heartbeat was dropped")), 10_000))]);
    assert.ok(dropped > 0, "fault injection must drop a real heartbeat reply");
    await page.clock.runFor(5_250);
    await page.getByRole("button", { name: "Connection: Live", exact: true }).waitFor();
    assert.ok(count >= 2, "replacement connection was not created");
    await page.getByRole("button", { name: "Connection: Live", exact: true }).click();
    await page.getByText("Event log", { exact: true }).click();
    await page.getByText(/Heartbeat overdue/).waitFor();
    await page.getByText(/Superseded/).waitFor();
  } finally { await ctx.close(); }
});

await check("permanent close stops and manual retry resynchronizes missed writes", async () => {
  const ctx = await browser.newContext();
  try {
    const page = await ctx.newPage();
    let channel;
    await page.routeWebSocket("**/api/v1/live", (socket) => { channel = socket; socket.connectToServer(); });
    await login(page, humanPassword);
    await page.getByRole("button", { name: "Connection: Live", exact: true }).waitFor();
    await channel.close({ code: 1007, reason: "Injected invalid payload" });
    await page.getByRole("button", { name: "Connection: Offline", exact: true }).waitFor();
    await seed.put({ key: "live:missed", documentJson: docOf({ title: "Created while disconnected" }), expectedRevision: 0, requestId: rid() });
    assert.equal(await page.getByText("Created while disconnected", { exact: true }).count(), 0);
    await page.getByRole("button", { name: "Connection: Offline", exact: true }).click();
    await page.getByRole("region", { name: "Connection details", exact: true }).getByRole("button", { name: "Reconnect now", exact: true }).click();
    await page.getByText("Created while disconnected", { exact: true }).waitFor();
    await page.waitForFunction(() => document.title === "Haystack · Live"); // the list resynchronizes before the reconnect reaches Live
  } finally { await ctx.close(); }
});

await check("navigation suspension and resume restore live updates", async () => {
  const ctx = await browser.newContext();
  try {
    const page = await ctx.newPage();
    await login(page, humanPassword);
    await page.getByRole("button", { name: "Connection: Live", exact: true }).waitFor();
    await page.evaluate(() => window.dispatchEvent(new PageTransitionEvent("pagehide", { persisted: true })));
    await page.getByRole("button", { name: "Connection: Offline", exact: true }).click();
    await page.getByText("The page is paused; the connection resumes when it is shown again.", { exact: true }).waitFor();
    await page.keyboard.press("Escape");
    await page.evaluate(() => window.dispatchEvent(new PageTransitionEvent("pageshow", { persisted: true })));
    await page.getByRole("button", { name: "Connection: Live", exact: true }).waitFor();
    await page.evaluate(() => document.dispatchEvent(new Event("resume")));
    await page.getByRole("button", { name: "Connection: Live", exact: true }).waitFor();
    await page.getByRole("button", { name: "Connection: Live", exact: true }).click();
    await page.getByText("Event log", { exact: true }).click();
    await page.getByText(/Checking connection after resume/).first().waitFor();
  } finally { await ctx.close(); }
});

console.log(`# ${results.length} checks; ${results.filter(line => line.startsWith("FAIL")).length} failures; 0 skipped`);
} finally { await cleanup(); }
process.exit(process.exitCode ?? 0);
