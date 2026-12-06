// A spike, not a part of any extension: what a command (and so a pane) can do about running a tool in Pi 1.8.0.
import { writeFileSync } from "node:fs";
import { Type } from "typebox";
import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";

export default function (pi: ExtensionAPI): void {
  const out = process.env.SPIKE_OUT;
  if (out === undefined) throw new Error("SPIKE_OUT must name the file of the findings");
  let kept: any = null;
  let echoed = 0;
  pi.registerTool({
    name: "spike_echo", label: "Spike echo", description: "Echoes its text.", parameters: Type.Object({ text: Type.String() }),
    async execute(_id, params) { echoed += 1; return { content: [{ type: "text", text: `echo ${params.text}` }], details: { n: echoed } }; },
  });
  pi.registerTool({
    name: "spike_keep", label: "Spike keep", description: "Keeps its context and calls spike_echo.", parameters: Type.Object({}),
    async execute(_id, _params, _signal, _onUpdate, ctx) {
      kept = ctx;
      const inside = await ctx.executeTool("spike_echo", { text: "inside" });
      return { content: [{ type: "text", text: `inside: ${JSON.stringify(inside).slice(0, 200)}` }], details: {} };
    },
  });
  pi.registerTool({ name: "spike_hidden", label: "Spike hidden", description: "Withdrawn.", parameters: Type.Object({}), exposure: "hidden",
    async execute() { return { content: [{ type: "text", text: "hidden ran" }], details: {} }; } });
  const events: string[] = [];
  pi.on("tool_call", (event: any) => { events.push(`tool_call ${event.toolName} id=${event.toolCallId} parent=${event.parentToolCallId}`); });
  pi.registerCommand("spike", {
    description: "Spike: what a command can do about tools",
    handler: async (_args, ctx: any) => {
      const found: Record<string, unknown> = {};
      found.commandContextKeys = Object.keys(ctx).sort();
      found.commandContextExecuteTool = typeof ctx.executeTool;
      found.commandContextTools = typeof ctx.tools;
      found.apiKeys = Object.keys(pi).sort();
      found.apiExecuteTool = typeof (pi as any).executeTool;
      const all = pi.getAllTools();
      found.toolInfoKeys = [...new Set(all.flatMap((tool) => Object.keys(tool)))].sort();
      found.toolInfoHasExecute = all.some((tool) => typeof (tool as any).execute === "function");
      found.exposures = Object.fromEntries(all.filter((tool) => tool.name.startsWith("spike_") || tool.name.endsWith("_recall")).map((tool) => [tool.name, tool.exposure]));
      found.active = pi.getActiveTools().filter((name) => name.startsWith("spike_") || name.endsWith("_recall"));
      found.keptContext = kept === null ? "no tool has run yet" : "kept";
      if (kept !== null) {
        const before = echoed;
        try {
          const outcome = await kept.executeTool("spike_echo", { text: "from the command, through a kept tool context" });
          found.keptExecuteTool = { outcome: JSON.stringify(outcome).slice(0, 300), echoRanAgain: echoed > before };
        } catch (error) { found.keptExecuteTool = { threw: String(error) }; }
        try {
          const outcome = await kept.executeTool("spike_hidden", {});
          found.keptExecuteHidden = JSON.stringify(outcome).slice(0, 200);
        } catch (error) { found.keptExecuteHidden = { threw: String(error) }; }
      }
      found.toolCallEvents = events;
      writeFileSync(out, `${JSON.stringify(found, null, 1)}\n`);
      ctx.ui.notify("spike: findings written", "info");
    },
  });
}
