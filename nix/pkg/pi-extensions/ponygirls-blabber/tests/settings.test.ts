import assert from "node:assert/strict";
import test from "node:test";
import { execFileSync, spawnSync } from "node:child_process";
import { chmodSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import {
  decodeTokenFile, ENDPOINT_CARRIES_CREDENTIAL, TOKEN_PATH_CARRIES_CREDENTIAL, endpointCarriesToken, normalizeEndpoint, parseDefaults, readToken, readTokenFile, requireUsableCredential, resolveConnection,
  SettingsError, type Credential, type SettingsResolution,
} from "../src/settings.ts";

const TOKEN = "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789-_AbCdE";
const OTHER_TOKEN = "zzCdEfGhIjKlMnOpQrStUvWxYz0123456789-_AbCzz";
const DEFAULTS = JSON.stringify({ version: 1, endpoint: "https://blabber.example", tokenFile: "/run/secrets/blabber-token", allowInsecureHttp: false });

function code(resolution: SettingsResolution): string {
  assert.equal(resolution.kind, "error", JSON.stringify(resolution));
  return resolution.kind === "error" ? resolution.code : "";
}

function settingsCode(work: () => unknown): string {
  try {
    work();
  } catch (error) {
    assert.ok(error instanceof SettingsError, String(error));
    return error.code;
  }
  assert.fail("expected a SettingsError");
}

test("without a defaults file and without overrides the service is unconfigured", () => {
  assert.deepEqual(resolveConnection(null, {}), { kind: "unconfigured" });
  assert.deepEqual(resolveConnection(null, { BLABBER_URL: "", BLABBER_TOKEN: "", BLABBER_TOKEN_FILE: "" }), { kind: "unconfigured" }, "empty values are unset");
});

test("the defaults file alone configures the connection", () => {
  assert.deepEqual(resolveConnection(DEFAULTS, {}), {
    kind: "ready", connection: { endpoint: "https://blabber.example", credential: { kind: "file", path: "/run/secrets/blabber-token" } },
  });
});

test("the defaults file needs exactly its four keys and version 1", () => {
  const base = { version: 1, endpoint: "https://blabber.example", tokenFile: "/t", allowInsecureHttp: false };
  for (const key of Object.keys(base)) {
    const partial: Record<string, unknown> = { ...base };
    delete partial[key];
    assert.equal(code(resolveConnection(JSON.stringify(partial), {})), "invalid-defaults", `without ${key}`);
  }
  const extra = resolveConnection(JSON.stringify({ ...base, token: TOKEN }), {});
  assert.equal(code(extra), "invalid-defaults");
  assert.match(extra.kind === "error" ? extra.detail : "", /unknown key "token"/);
  assert.doesNotMatch(JSON.stringify(extra), new RegExp(TOKEN), "a value of an unknown key is not echoed");
  assert.equal(code(resolveConnection(JSON.stringify({ ...base, version: 2 }), {})), "invalid-defaults");
  assert.equal(code(resolveConnection(JSON.stringify({ ...base, version: "1" }), {})), "invalid-defaults");
  assert.equal(code(resolveConnection(JSON.stringify({ ...base, allowInsecureHttp: "false" }), {})), "invalid-defaults");
  assert.equal(code(resolveConnection(JSON.stringify({ ...base, endpoint: 5 }), {})), "invalid-defaults");
  assert.equal(code(resolveConnection(JSON.stringify({ ...base, tokenFile: null }), {})), "invalid-defaults");
  assert.equal(code(resolveConnection("{not json", {})), "invalid-defaults");
  assert.equal(code(resolveConnection("[]", {})), "invalid-defaults");
  assert.equal(code(resolveConnection(JSON.stringify({ ...base, tokenFile: "relative/token" }), {})), "invalid-credential");
  assert.deepEqual(parseDefaults(JSON.stringify(base)), { endpoint: "https://blabber.example", tokenFile: "/t", allowInsecureHttp: false });
});

test("two nonempty credential variables are ambiguous, before anything else is looked at", () => {
  const both = { BLABBER_TOKEN: TOKEN, BLABBER_TOKEN_FILE: "/run/secrets/other" };
  assert.equal(code(resolveConnection(DEFAULTS, both)), "ambiguous-credentials");
  assert.equal(code(resolveConnection(null, both)), "ambiguous-credentials");
  assert.equal(code(resolveConnection("{broken", both)), "ambiguous-credentials");
  assert.doesNotMatch(JSON.stringify(resolveConnection(DEFAULTS, both)), new RegExp(TOKEN));
  // An empty value is unset, so this is one source.
  assert.equal(resolveConnection(DEFAULTS, { BLABBER_TOKEN: TOKEN, BLABBER_TOKEN_FILE: "" }).kind, "ready");
});

test("the variables override the defaults file, one by one", () => {
  assert.deepEqual(resolveConnection(DEFAULTS, { BLABBER_URL: "https://other.example/base/" }), {
    kind: "ready", connection: { endpoint: "https://other.example/base", credential: { kind: "file", path: "/run/secrets/blabber-token" } },
  });
  assert.deepEqual(resolveConnection(DEFAULTS, { BLABBER_TOKEN: TOKEN }), {
    kind: "ready", connection: { endpoint: "https://blabber.example", credential: { kind: "literal", token: TOKEN } },
  });
  assert.deepEqual(resolveConnection(DEFAULTS, { BLABBER_TOKEN_FILE: "/run/secrets/runtime" }), {
    kind: "ready", connection: { endpoint: "https://blabber.example", credential: { kind: "file", path: "/run/secrets/runtime" } },
  });
  assert.deepEqual(resolveConnection(null, { BLABBER_URL: "https://blabber.example", BLABBER_TOKEN_FILE: "/run/secrets/runtime" }), {
    kind: "ready", connection: { endpoint: "https://blabber.example", credential: { kind: "file", path: "/run/secrets/runtime" } },
  });
});

test("variables without a defaults file must be complete and well-formed", () => {
  assert.equal(code(resolveConnection(null, { BLABBER_URL: "https://blabber.example" })), "missing-credential");
  assert.equal(code(resolveConnection(null, { BLABBER_TOKEN_FILE: "/run/secrets/runtime" })), "missing-endpoint");
  assert.equal(code(resolveConnection(DEFAULTS, { BLABBER_TOKEN_FILE: "relative" })), "invalid-credential");
  const short = resolveConnection(DEFAULTS, { BLABBER_TOKEN: "short-secret" });
  assert.equal(code(short), "invalid-credential");
  assert.doesNotMatch(JSON.stringify(short), /short-secret/, "a malformed token is not echoed");
});

test("plain http is refused except to loopback hosts or with the explicit opt-in", () => {
  assert.equal(settingsCode(() => normalizeEndpoint("http://blabber.example", false)), "insecure-transport");
  assert.equal(settingsCode(() => normalizeEndpoint("http://127.0.0.2:8080", false)), "insecure-transport");
  assert.equal(settingsCode(() => normalizeEndpoint("http://localhost.example", false)), "insecure-transport");
  assert.equal(settingsCode(() => normalizeEndpoint("http://10.0.0.5", false)), "insecure-transport");
  assert.equal(normalizeEndpoint("http://127.0.0.1:8080", false), "http://127.0.0.1:8080");
  assert.equal(normalizeEndpoint("http://[::1]:8080/", false), "http://[::1]:8080");
  assert.equal(normalizeEndpoint("http://localhost:8080", false), "http://localhost:8080");
  assert.equal(normalizeEndpoint("http://LOCALHOST", false), "http://localhost");
  assert.equal(normalizeEndpoint("http://blabber.localhost:8080/x/", false), "http://blabber.localhost:8080/x");
  assert.equal(normalizeEndpoint("http://blabber.example", true), "http://blabber.example");
  assert.equal(normalizeEndpoint("https://blabber.example", false), "https://blabber.example");
  // The opt-in lives in the defaults file and also covers an endpoint from the environment.
  const insecure = JSON.stringify({ version: 1, endpoint: "http://blabber.lan", tokenFile: "/t", allowInsecureHttp: true });
  assert.equal(resolveConnection(insecure, {}).kind, "ready");
  assert.equal(resolveConnection(insecure, { BLABBER_URL: "http://other.lan" }).kind, "ready");
  assert.equal(code(resolveConnection(DEFAULTS, { BLABBER_URL: "http://other.lan" })), "insecure-transport");
  assert.equal(code(resolveConnection(null, { BLABBER_URL: "http://other.lan", BLABBER_TOKEN: TOKEN })), "insecure-transport");
});

test("an endpoint carries no credentials, query or fragment and is an http(s) URL", () => {
  for (const bad of [
    "https://user:secret@blabber.example", "https://user@blabber.example", "https://@blabber.example", "https://blabber.example/?q=1",
    "https://blabber.example?", "https://blabber.example/#top", "https://blabber.example#", "ftp://blabber.example", "blabber.example",
    "", "https://blabber.example/a b", "https://blabber.example\\x", "file:///etc/passwd",
  ]) assert.equal(settingsCode(() => normalizeEndpoint(bad, true)), "invalid-endpoint", JSON.stringify(bad));
  const secret = resolveConnection(null, { BLABBER_URL: "https://user:hunter2@blabber.example", BLABBER_TOKEN: TOKEN });
  assert.equal(code(secret), "invalid-endpoint");
  assert.doesNotMatch(JSON.stringify(secret), /hunter2/);
});

test("the token-file codec takes exactly 43 base64url characters and at most one trailing line feed", () => {
  assert.equal(decodeTokenFile(TOKEN), TOKEN);
  assert.equal(decodeTokenFile(`${TOKEN}\n`), TOKEN);
  for (const bad of [
    `${TOKEN}\n\n`, `${TOKEN}\r\n`, ` ${TOKEN}`, `${TOKEN} `, `\n${TOKEN}`, TOKEN.slice(1), `${TOKEN}A`, `${TOKEN.slice(0, 42)}+`,
    `${TOKEN.slice(0, 42)}/`, `${TOKEN.slice(0, 42)}=`, "", "\n", `${TOKEN}\n${TOKEN}`,
  ]) {
    try {
      decodeTokenFile(bad);
      assert.fail(`accepted ${JSON.stringify(bad)}`);
    } catch (error) {
      assert.ok(error instanceof SettingsError, String(error));
      assert.equal(error.code, "invalid-credential");
      assert.ok(bad.length < 8 || !error.message.includes(bad.trim().slice(0, 8)), "the content is not echoed");
    }
  }
});

test("the token file is read from disk each time it is asked for", (t) => {
  const dir = mkdtempSync(join(tmpdir(), "blabber-settings-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const path = join(dir, "token");
  writeFileSync(path, `${TOKEN}\n`);
  chmodSync(path, 0o600);
  assert.equal(readTokenFile(path), TOKEN);
  assert.equal(readToken({ kind: "file", path }), TOKEN);
  writeFileSync(path, OTHER_TOKEN);
  assert.equal(readToken({ kind: "file", path }), OTHER_TOKEN, "no value is kept between reads");
  writeFileSync(path, `${TOKEN}${TOKEN}`);
  assert.equal(settingsCode(() => readTokenFile(path)), "invalid-credential");
  assert.equal(settingsCode(() => readTokenFile(join(dir, "absent"))), "invalid-credential");
  assert.equal(settingsCode(() => readTokenFile(dir)), "invalid-credential");
  assert.equal(readToken({ kind: "literal", token: TOKEN }), TOKEN);
});

/** How long the child that opens a FIFO may take before it counts as blocked. It bounds a hang; a pass never depends on it. */
const BLOCKED_AFTER_MS = 10_000;

test("a token path that is not a regular file is refused without blocking: a FIFO without a writer, a directory", (t) => {
  const dir = mkdtempSync(join(tmpdir(), "blabber-fifo-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const fifo = join(dir, "token");
  execFileSync("mkfifo", [fifo]);
  // In a child process, so that a regression stops that child at the bound instead of hanging this suite.
  const settings = new URL("../src/settings.ts", import.meta.url).href;
  const script = `import { readTokenFile } from ${JSON.stringify(settings)};
try { readTokenFile(${JSON.stringify(fifo)}); console.log("read"); } catch (error) { console.log(error.code + ": " + error.detail); }`;
  const child = spawnSync(process.execPath, ["--input-type=module", "-e", script], { encoding: "utf8", timeout: BLOCKED_AFTER_MS });
  assert.equal(child.signal, null, `the read blocked: ${child.stderr}`);
  assert.equal(child.stdout.trim(), "invalid-credential: the token file is not a regular file");
  assert.equal(settingsCode(() => readTokenFile(dir)), "invalid-credential");
});

test("an endpoint that carries the credential is refused, literal or from the file, and the error repeats neither", () => {
  const ready = (endpoint: string, credential: Credential): SettingsResolution => ({ kind: "ready", connection: { endpoint, credential } });
  const fromFile = (): string => TOKEN;
  const literal: Credential = { kind: "literal", token: TOKEN };
  const file: Credential = { kind: "file", path: "/run/secrets/blabber-token" };
  for (const endpoint of [
    `https://blabber.example/${TOKEN}`,
    `https://blabber.example/a/${TOKEN.slice(0, 20)}/${TOKEN.slice(20)}`,
    // One character percent-encoded.
    `https://blabber.example/${TOKEN.slice(0, 10)}%${TOKEN.charCodeAt(10).toString(16).toUpperCase()}${TOKEN.slice(11)}`,
    `https://${TOKEN.toLowerCase()}.blabber.example`,
  ]) {
    for (const credential of [literal, file]) {
      const resolution = requireUsableCredential(ready(endpoint, credential), fromFile);
      assert.deepEqual(resolution, { kind: "error", code: "invalid-endpoint", detail: ENDPOINT_CARRIES_CREDENTIAL }, endpoint);
    }
    assert.equal(endpointCarriesToken(endpoint, TOKEN), true, endpoint);
  }
  assert.doesNotMatch(ENDPOINT_CARRIES_CREDENTIAL, new RegExp(`${TOKEN}|blabber\\.example`));
  // Through the variables: BLABBER_URL with the literal token in it.
  const resolved = resolveConnection(null, { BLABBER_URL: `https://blabber.example/${TOKEN}`, BLABBER_TOKEN: TOKEN });
  assert.equal(code(requireUsableCredential(resolved, readToken)), "invalid-endpoint");
  // An endpoint without it passes, and a token that cannot be read is the token's error.
  assert.deepEqual(requireUsableCredential(ready("https://blabber.example/base", file), fromFile), ready("https://blabber.example/base", file));
  assert.equal(endpointCarriesToken("https://blabber.example/base", TOKEN), false);
  const unreadable = requireUsableCredential(ready("https://blabber.example", file), () => { throw new SettingsError("invalid-credential", "the token file cannot be opened"); });
  assert.deepEqual(unreadable, { kind: "error", code: "invalid-credential", detail: "the token file cannot be opened" });
  assert.deepEqual(requireUsableCredential({ kind: "unconfigured" }, fromFile), { kind: "unconfigured" });
});

test("a token file whose path carries the token is refused like such an endpoint, and the error repeats neither", () => {
  const ready = (path: string): SettingsResolution => ({ kind: "ready", connection: { endpoint: "https://blabber.example", credential: { kind: "file", path } } });
  for (const path of [`/run/secrets/${TOKEN}`, `/run/${TOKEN.slice(0, 20)}/${TOKEN.slice(20)}.token`, `/run/secrets/${TOKEN.toLowerCase()}`]) {
    assert.deepEqual(requireUsableCredential(ready(path), () => TOKEN), { kind: "error", code: "invalid-credential", detail: TOKEN_PATH_CARRIES_CREDENTIAL }, path);
  }
  assert.doesNotMatch(TOKEN_PATH_CARRIES_CREDENTIAL, new RegExp(`${TOKEN}|/run`));
  assert.deepEqual(requireUsableCredential(ready("/run/secrets/blabber-token"), () => TOKEN), ready("/run/secrets/blabber-token"));
});

test("an endpoint whose path holds a percent sign is refused as invalid before the credential is read, and the error repeats neither", () => {
  const PERCENT_REFUSED = "the endpoint must not contain a percent sign: it is an origin with an optional plain path prefix";
  // The token with one character percent-encoded, next to an escape that cannot be decoded: an invalid escape, invalid UTF-8.
  const encoded = `${TOKEN.slice(0, 10)}%${TOKEN.charCodeAt(10).toString(16).toUpperCase()}${TOKEN.slice(11)}`;
  const endpoints = [
    `https://blabber.example/${encoded}/%zz`, `https://blabber.example/%C3%28/${encoded}`,
    // A harmless escape that decodes, and dot segments the URL parser would remove together with their escapes.
    "https://blabber.example/base%2Dprefix", "https://blabber.example/base/%2e%2e/x",
  ];
  for (const endpoint of endpoints) {
    for (const credential of [{ BLABBER_TOKEN: TOKEN }, { BLABBER_TOKEN_FILE: "/run/secrets/blabber-token" }]) {
      let reads = 0;
      const resolution = requireUsableCredential(resolveConnection(null, { BLABBER_URL: endpoint, ...credential }), () => {
        reads++;
        return TOKEN;
      });
      assert.deepEqual(resolution, { kind: "error", code: "invalid-endpoint", detail: PERCENT_REFUSED }, endpoint);
      assert.equal(reads, 0, `${endpoint}: refused before the credential check`);
    }
    // The defaults file is held to the same rule.
    const fromFile = resolveConnection(JSON.stringify({ version: 1, endpoint, tokenFile: "/run/secrets/blabber-token", allowInsecureHttp: false }), {});
    assert.deepEqual(fromFile, { kind: "error", code: "invalid-endpoint", detail: PERCENT_REFUSED }, endpoint);
  }
  assert.doesNotMatch(PERCENT_REFUSED, /blabber\.example|AbCdEfGh/);
  // A plain path prefix is still an endpoint.
  assert.equal(normalizeEndpoint("https://blabber.example/base/prefix/", false), "https://blabber.example/base/prefix");
  assert.deepEqual(requireUsableCredential(resolveConnection(null, { BLABBER_URL: "https://blabber.example/base/prefix", BLABBER_TOKEN: TOKEN }), () => TOKEN), {
    kind: "ready", connection: { endpoint: "https://blabber.example/base/prefix", credential: { kind: "literal", token: TOKEN } },
  });
});
