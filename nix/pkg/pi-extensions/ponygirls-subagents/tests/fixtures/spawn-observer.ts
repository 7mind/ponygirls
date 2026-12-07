import assert from "node:assert/strict";
import { appendFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";
import { requestChildContextEvidence } from "../../../child-context/contract.ts";
import { HISTORY_CHANNEL, type HistoryFeed } from "../../src/history.ts";

export default function observe(pi: ExtensionAPI) {
  const dir = process.env.SPAWN_TRACE_DIR, contributorId = process.env.SPAWN_EVIDENCE_FOR;
  assert.ok(dir && contributorId);
  let spawning = false;
  pi.events.on("ponygirls:child-context:register:v1", () => appendFileSync(join(dir, "admission-events"), spawning ? "spawning\n" : "registered\n"));
  pi.on("tool_execution_start", event => { if (event.toolName === "spawn_agent") spawning = true; });
  pi.on("tool_result", (event, ctx) => {
    if (event.toolName !== "spawn_agent" || event.toolCallId !== "root-1") return;
    spawning = false;
    const scope = { rootSessionId: ctx.sessionManager.getSessionId(), cwd: ctx.cwd };
    const evidence = requestChildContextEvidence(pi.events, scope, contributorId);
    writeFileSync(join(dir, "inventory.json"), JSON.stringify(evidence ?? null));
    pi.events.emit(HISTORY_CHANNEL, { rootSessionId: scope.rootSessionId,
      respond: (feed: HistoryFeed) => writeFileSync(join(dir, "history-evidence"), JSON.stringify(feed.sources())),
    });
  });
}
