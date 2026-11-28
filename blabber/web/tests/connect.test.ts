/**
 * View 0k, Connect an agent (U15-08): its instructions work as written. The storage commands run in a shell with a home
 * of the case's own (a first run creates the directory and the file privately; a second run does not overwrite the
 * token), and the settings example, once its placeholder is replaced, passes the Pi client's own settings contract
 * (`nix/pkg/pi-extensions/ponygirls-blabber/src/settings.ts`). The page is the production component, rendered.
 */
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { mkdtempSync, readFileSync, statSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { Connect, HOME_PLACEHOLDER } from "../src/Connect.tsx";
import { readTokenFile, resolveConnection } from "../../../nix/pkg/pi-extensions/ponygirls-blabber/src/settings.ts";

/** An invented token of the client's form (43 base64url characters). */
const TOKEN = "Zk3vQ9hT2mXa7LrN5pWcB8sDyE1uG4jH6oKtVfIqRzM";
const OTHER = "AAAAQ9hT2mXa7LrN5pWcB8sDyE1uG4jH6oKtVfIqRzM";
const ENTITIES: Readonly<Record<string, string>> = { "&amp;": "&", "&lt;": "<", "&gt;": ">", "&quot;": "\"", "&#x27;": "'", "&#39;": "'" };

function blocks(origin: string): string[] {
  const html = renderToStaticMarkup(createElement(Connect, { account: "alice", origin }));
  return [...html.matchAll(/<pre class="code-block">([\s\S]*?)<\/pre>/g)].map((match) => match[1]!.replace(/&[#\w]+;/g, (entity) => ENTITIES[entity] ?? entity));
}

test("the storage commands create the token file privately and never overwrite it", () => {
  const [commands] = blocks("https://chat.example");
  assert.ok(commands !== undefined && !commands.includes("/dev/null"), "the commands are shown");
  const home = mkdtempSync(join(tmpdir(), "blabber-connect-"));
  const run = (input: string) => spawnSync("bash", ["-c", commands!], { env: { HOME: home, PATH: process.env.PATH }, input: `${input}\n`, encoding: "utf8" });
  const first = run(TOKEN);
  assert.equal(first.status, 0, "the first run succeeds");
  const file = join(home, ".config", "blabber", "token");
  assert.equal(statSync(join(home, ".config", "blabber")).mode & 0o777, 0o700, "the directory only the user can enter");
  assert.equal(statSync(file).mode & 0o777, 0o600, "the file only the user can read");
  assert.ok(readFileSync(file, "utf8") === `${TOKEN}\n`, "the pasted token");
  const second = run(OTHER);
  assert.notEqual(second.status, 0, "a second run refuses");
  assert.ok(readFileSync(file, "utf8") === `${TOKEN}\n`, "the token file is not overwritten");
});

test("the settings example passes the client's settings contract once the home directory is put in", () => {
  for (const origin of ["https://chat.example", "http://chat.internal:8448"]) {
    const settings = blocks(origin)[1]!;
    assert.ok(settings.includes(HOME_PLACEHOLDER), "an absolute path with a placeholder for the home directory");
    const home = mkdtempSync(join(tmpdir(), "blabber-settings-"));
    const resolved = resolveConnection(settings.replaceAll(HOME_PLACEHOLDER, home), {});
    assert.ok(resolved.kind === "ready", `the example is valid settings for ${origin}`);
    if (resolved.kind !== "ready") return;
    assert.equal(resolved.connection.endpoint, origin);
    assert.deepEqual(resolved.connection.credential, { kind: "file", path: join(home, ".config", "blabber", "token") });
    spawnSync("bash", ["-c", blocks(origin)[0]!], { env: { HOME: home, PATH: process.env.PATH }, input: `${TOKEN}\n`, encoding: "utf8" });
    assert.ok(readTokenFile(resolved.connection.credential.path) === TOKEN, "the client reads the stored token");
  }
});
