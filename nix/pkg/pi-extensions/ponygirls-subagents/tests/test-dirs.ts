/**
 * Directories a test or a test fixture makes in the temporary directory and
 * does not remove itself: each is removed, with what it holds, when the test
 * process exits, whether its tests passed or failed.
 *
 * Not when the process ends without its exit event (measured, Node 24.22): a
 * signal, or an error thrown at the top level of a file that has registered
 * tests. The directories stay then.
 */
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

const made: string[] = [];

/** Makes a directory in the temporary directory; it is removed when this process exits. */
export function testDir(prefix: string): string {
  const path = mkdtempSync(join(tmpdir(), prefix));
  made.push(path);
  return path;
}

process.once("exit", () => {
  for (const path of made) {
    try {
      rmSync(path, { recursive: true, force: true });
    } catch (error) {
      process.stderr.write(`test-dirs: could not remove ${path}: ${error instanceof Error ? error.message : String(error)}\n`);
    }
  }
});
