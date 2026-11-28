// The view CSS uses the design system's tokens only (shared/ui-web/README.md, "Rules"; its census).
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { test } from "node:test";
import { fileURLToPath } from "node:url";

test("blabber.css passes the shared design-system census", () => {
  const census = fileURLToPath(new URL("../../../shared/ui-web/tests/census.mjs", import.meta.url));
  const css = fileURLToPath(new URL("../src/blabber.css", import.meta.url));
  const run = spawnSync(process.execPath, [census, css], { encoding: "utf8" });
  assert.equal(run.status, 0, run.stdout + run.stderr);
});
