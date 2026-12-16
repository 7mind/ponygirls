import { execFileSync } from "node:child_process";
import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import type { TestContext } from "node:test";

export function workspace(t: TestContext): string {
  const root = mkdtempSync(join(tmpdir(), "test review 'quoted' "));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const git = (...args: string[]) => execFileSync("git", ["-c", "user.name=test", "-c", "user.email=test@example.invalid", "-c", "commit.gpgSign=false", "-c", "core.hooksPath=/dev/null", ...args], { cwd: root });
  git("init", "-q");
  writeFileSync(join(root, "source"), "base\n");
  git("add", "source");
  git("commit", "-qm", "base");
  writeFileSync(join(root, "source"), "change\n");
  return root;
}
