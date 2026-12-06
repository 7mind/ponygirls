/**
 * The worker's errors about a part of the SDK that is missing: the whole text, which names the
 * SDK version the extension is verified against from the one constant.
 */
import assert from "node:assert/strict";
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { VERIFIED_SDK_VERSION } from "../src/types.ts";
import { decorateProviderGuard } from "../src/worker.ts";

type Session = Parameters<typeof decorateProviderGuard>[0];
const ADMITTED = { provider: "scripted", id: "model", thinkingLevel: "off" };

test("a session agent without a stream function, and a loaded SDK without the stream factory, are refused in these words", async (t) => {
  // An SDK root whose pi-ai exports nothing of what the guard needs.
  const root = mkdtempSync(join(tmpdir(), "subagents-sdk-"));
  const dist = join(root, "node_modules", "@earendil-works", "pi-ai", "dist");
  mkdirSync(dist, { recursive: true });
  writeFileSync(join(dist, "compat.js"), "export {};\n");
  const before = process.env["PI_SUBAGENTS_SDK_ROOT"];
  process.env["PI_SUBAGENTS_SDK_ROOT"] = root;
  t.after(() => {
    if (before === undefined) delete process.env["PI_SUBAGENTS_SDK_ROOT"];
    else process.env["PI_SUBAGENTS_SDK_ROOT"] = before;
    rmSync(root, { recursive: true, force: true });
  });
  const verified = `(this extension is verified against Pi SDK ${VERIFIED_SDK_VERSION})`;
  await assert.rejects(decorateProviderGuard({ agent: {} } as unknown as Session, ADMITTED, null),
    { name: "Error", message: `MODEL_UNAVAILABLE: session agent has no supported streamFunction ${verified}` });
  await assert.rejects(decorateProviderGuard({ agent: { streamFunction: () => undefined } } as unknown as Session, ADMITTED, null),
    { name: "Error", message: `MODEL_UNAVAILABLE: loaded SDK has no supported createAssistantMessageEventStream ${verified}` });
});
