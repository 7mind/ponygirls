/**
 * View 0k, Connect an agent (U15-08, R10): its instructions work as written. The storage command is run exactly as the
 * page shows it, from the shells a person types it into (it runs in bash), in a home of the case's own: a fresh run
 * creates the directory and the file privately and stores what is pasted; with a token file that exists it refuses
 * before it asks or reads anything. In a terminal (a pseudo-terminal of `python3`'s `pty`) it asks only after the file
 * exists and nothing pasted is shown; an empty answer and Ctrl-C leave no file. The settings example, once its
 * placeholder is replaced, passes the Pi client's own settings contract (`nix/pkg/pi-extensions/ponygirls-blabber/src/
 * settings.ts`). The page is the production component, rendered. No failure prints the token or the terminal's text.
 */
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { existsSync, mkdtempSync, readFileSync, statSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { Connect, HOME_PLACEHOLDER, STORE_PROMPT } from "../src/Connect.tsx";
import { readTokenFile, resolveConnection } from "../../../nix/pkg/pi-extensions/ponygirls-blabber/src/settings.ts";

/** An invented token of the client's form (43 base64url characters). */
const TOKEN = "Zk3vQ9hT2mXa7LrN5pWcB8sDyE1uG4jH6oKtVfIqRzM";
const OTHER = "AAAAQ9hT2mXa7LrN5pWcB8sDyE1uG4jH6oKtVfIqRzM";
const ENTITIES: Readonly<Record<string, string>> = { "&amp;": "&", "&lt;": "<", "&gt;": ">", "&quot;": "\"", "&#x27;": "'", "&#39;": "'" };
function same(actual: unknown, expected: unknown, what: string): void { assert.ok(JSON.stringify(actual) === JSON.stringify(expected), what); }
/** The shells the command is typed into; it names bash for itself. */
const SHELLS = ["sh", "bash"] as const;
const CTRL_C = "\u0003";

function blocks(origin: string): string[] {
  const html = renderToStaticMarkup(createElement(Connect, { account: "alice", origin, notice: null }));
  return [...html.matchAll(/<pre class="code-block">([\s\S]*?)<\/pre>/g)].map((match) => match[1]!.replace(/&[#\w]+;/g, (entity) => ENTITIES[entity] ?? entity));
}
const command = (): string => blocks("https://chat.example")[0]!;
const tokenFile = (home: string): string => join(home, ".config", "blabber", "token");

/** The command run by `shell` in `home` with `input` on a pipe. */
function piped(shell: string, home: string, input: string) {
  return spawnSync(shell, ["-c", command()], { env: { HOME: home, PATH: process.env.PATH }, input, encoding: "utf8" });
}

/**
 * The command run by `shell` in `home` on a pseudo-terminal: `answer` is typed once the prompt was shown (the failure
 * bound of the helper ends a run that hangs). Returns its exit status, whether it asked, whether `secret` appeared in
 * what the terminal showed (never the text itself), and, as the prompt was shown and before anything was typed, whether
 * the token file existed, empty, in a directory and with a mode only the user can use (`private`; nothing of it read).
 */
interface TerminalRun { status: number; asked: boolean; shown: boolean; atPrompt: { exists: boolean; empty: boolean; private: boolean } | null }
function terminal(shell: string, home: string, answer: string, secret: string): TerminalRun {
  const work = mkdtempSync(join(tmpdir(), "blabber-pty-"));
  writeFileSync(join(work, "command"), command());
  writeFileSync(join(work, "answer"), answer);
  writeFileSync(join(work, "secret"), secret);
  const script = `
import json, os, pty, select, sys, time
work, shell, home, prompt = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4].encode()
read = lambda name: open(os.path.join(work, name), "rb").read()
command, answer, secret = read("command").decode(), read("answer"), read("secret")
pid, fd = pty.fork()
if pid == 0:
    os.execvpe(shell, [shell, "-c", command], {"HOME": home, "PATH": os.environ["PATH"], "TERM": "dumb"})
shown, asked, bound, at_prompt = b"", False, time.monotonic() + 15, None
target = os.path.join(home, ".config", "blabber", "token")
while True:
    ready, _, _ = select.select([fd], [], [], max(0.0, bound - time.monotonic()))
    if not ready:
        sys.exit("no end of the command within the failure bound")
    try:
        chunk = os.read(fd, 4096)
    except OSError:
        break
    if not chunk:
        break
    shown += chunk
    if not asked and prompt in shown:
        asked = True
        exists = os.path.isfile(target)
        mode = os.stat(target).st_mode & 0o777 if exists else None
        folder = os.stat(os.path.dirname(target)).st_mode & 0o777 if exists else None
        at_prompt = {"exists": exists, "empty": exists and os.path.getsize(target) == 0, "private": mode == 0o600 and folder == 0o700}
        os.write(fd, answer)
_, status = os.waitpid(pid, 0)
print(json.dumps({"status": os.waitstatus_to_exitcode(status), "asked": asked, "shown": secret in shown, "atPrompt": at_prompt}))
`;
  const run = spawnSync("python3", ["-c", script, work, shell, home, STORE_PROMPT.trim()], { env: { PATH: process.env.PATH }, encoding: "utf8" });
  assert.equal(run.status, 0, "the terminal helper ran");
  return JSON.parse(run.stdout) as TerminalRun;
}

test("R10: the storage command creates the token file privately, stores what is pasted, and never overwrites a file", () => {
  for (const shell of SHELLS) {
    const home = mkdtempSync(join(tmpdir(), "blabber-connect-"));
    const first = piped(shell, home, `${TOKEN}\n`);
    assert.equal(first.status, 0, `the first run succeeds (${shell})`);
    assert.equal(statSync(join(home, ".config", "blabber")).mode & 0o777, 0o700, "the directory only the user can enter");
    assert.equal(statSync(tokenFile(home)).mode & 0o777, 0o600, "the file only the user can read");
    assert.ok(readFileSync(tokenFile(home), "utf8") === `${TOKEN}\n`, "the pasted token is stored");
    assert.ok(!`${first.stdout}${first.stderr}`.includes(TOKEN), "the command does not print the token");
    const second = piped(shell, home, `${OTHER}\n`);
    assert.notEqual(second.status, 0, `a run with the file present refuses (${shell})`);
    assert.ok(!`${second.stdout}${second.stderr}`.includes(STORE_PROMPT.trim()), "it refuses before it asks");
    assert.ok(readFileSync(tokenFile(home), "utf8") === `${TOKEN}\n`, "the token file is not overwritten");
  }
});

test("R10: in a terminal it asks only once the file exists, shows nothing pasted, and leaves no file without a token", () => {
  for (const shell of SHELLS) {
    const home = mkdtempSync(join(tmpdir(), "blabber-connect-tty-"));
    const stored = terminal(shell, home, `${TOKEN}\n`, TOKEN);
    assert.ok(stored.status === 0 && stored.asked, `it asked and stored (${shell})`);
    same(stored.atPrompt, { exists: true, empty: true, private: true }, `at the prompt, before any input: the private destination exists, empty (${shell})`);
    assert.equal(stored.shown, false, `what was pasted is not shown (${shell})`);
    assert.ok(readFileSync(tokenFile(home), "utf8") === `${TOKEN}\n`, "the token is stored");
    const refused = terminal(shell, home, `${OTHER}\n`, OTHER);
    assert.ok(refused.status !== 0 && !refused.asked, `with the file present it stops without asking (${shell})`);
    assert.ok(readFileSync(tokenFile(home), "utf8") === `${TOKEN}\n`, "the token file is not overwritten");
    for (const [answer, what] of [["\n", "an empty answer"], [CTRL_C, "Ctrl-C"]] as const) {
      const fresh = mkdtempSync(join(tmpdir(), "blabber-connect-tty-"));
      const given = terminal(shell, fresh, answer, TOKEN);
      assert.ok(given.asked && given.status !== 0, `${what} ends it as a failure (${shell})`);
      assert.equal(existsSync(tokenFile(fresh)), false, `${what} leaves no token file (${shell})`);
    }
  }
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
    assert.equal(piped("sh", home, `${TOKEN}\n`).status, 0, "the token stored");
    assert.ok(readTokenFile(resolved.connection.credential.path) === TOKEN, "the client reads the stored token");
  }
});
