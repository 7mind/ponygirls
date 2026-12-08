import assert from "node:assert/strict";
import { readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";
import { HISTORY_CHANNEL, type HistoryRequest, type HistorySource } from "../../../ponygirls-subagents/src/history.ts";

const sourcesFile = "public-history.json";

export function readPublicHistory(dir: string): readonly HistorySource[] {
  return JSON.parse(readFileSync(join(dir, sourcesFile), "utf8"));
}

export default function observeHistory(pi: ExtensionAPI) {
  const dir = process.env.SPAWN_TRACE_DIR;
  assert.ok(dir);
  pi.on("tool_result", (event, ctx) => {
    if (event.toolName !== "spawn_agent" || event.toolCallId !== "root-1") return;
    pi.events.emit(HISTORY_CHANNEL, { rootSessionId: ctx.sessionManager.getSessionId(),
      respond: feed => writeFileSync(join(dir, sourcesFile), JSON.stringify(feed.sources())),
    } satisfies HistoryRequest);
  });
}
