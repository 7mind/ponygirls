/**
 * The tripwire on the Pi SDK version this suite was last verified against, which `src/types.ts`
 * states (`VERIFIED_SDK_VERSION`). stream-facade, billing-debt-repair and provider-start-hold take the SDK through
 * `requireSdkRoot`: they hold the extension to how the SDK behaves inside (its event stream's
 * push/end/result, the one stream function its agent passes to every turn, retry and compaction),
 * which no type states. A change of the SDK therefore fails them until someone has run them
 * against the new one.
 */
import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { join } from "node:path";

import { VERIFIED_SDK_VERSION } from "../src/types.ts";

/** The SDK the check hands the tests; fails (never skips) when it is absent or is not the verified version. */
export function requireSdkRoot(): string {
  const root = process.env["PI_SUBAGENTS_SDK_ROOT"];
  assert.ok(root, `PI_SUBAGENTS_SDK_ROOT must be set (the Pi SDK of the flake, verified at ${VERIFIED_SDK_VERSION})`);
  assert.ok(existsSync(root), `SDK root missing: ${root}`);
  const pkgPath = join(root, "package.json");
  assert.ok(existsSync(pkgPath), `SDK package.json missing: ${pkgPath}`);
  const version: unknown = (JSON.parse(readFileSync(pkgPath, "utf8")) as { version?: unknown }).version;
  assert.equal(
    version,
    VERIFIED_SDK_VERSION,
    `this suite was verified against Pi SDK ${VERIFIED_SDK_VERSION} and runs against ${String(version)}. ` +
      "Set VERIFIED_SDK_VERSION in src/types.ts to the new version, run the whole suite, and decide every failure by what the SDK changed: " +
      "a test's expectation of the SDK's inside is corrected, a reliance of the extension on what changed is a defect of the extension. Commit the new version only with that done.",
  );
  return root;
}
