// For the evidence of the pane /recall only: a hook of another extension that refuses the calls which recall makes
// of the context archive's tool while the file named by RECALL_EVIDENCE_BLOCK exists. A refused nested call is one
// of the failures of a source that the tool reports.
import { existsSync } from "node:fs";
import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";

export default function (pi: ExtensionAPI): void {
  const switchFile = process.env.RECALL_EVIDENCE_BLOCK;
  if (switchFile === undefined) throw new Error("RECALL_EVIDENCE_BLOCK must name the file that switches the refusal on");
  pi.on("tool_call", (event) => event.toolName === "context_recall" && event.parentToolCallId !== undefined && existsSync(switchFile)
    ? { block: true, reason: "archive reads are refused for this picture" } : undefined);
}
