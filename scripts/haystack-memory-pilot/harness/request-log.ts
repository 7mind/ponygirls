// Appends one line per provider request to $PI_REQUEST_LOG_DIR/requests.jsonl: hashes of the system text and of
// each declared tool, the request's settings (every top-level member except system, tools and messages), and counts.
// The first request is also kept whole (request-0.json).
// Two request shapes. Anthropic Messages: `system`, `tools`, `messages`. OpenAI Responses: `input`, whose first
// developer or system message is the system text; tools are declared at the top level or in `additional_tools`
// and `tool_search_output` items of the input, and the log takes them together.
import { appendFileSync, writeFileSync } from "node:fs";
import { createHash } from "node:crypto";
import { join } from "node:path";

const sha = (text: string) => createHash("sha256").update(text).digest("hex");
const BODY_MEMBERS = new Set(["system", "instructions", "tools", "messages", "input"]);
const TOOL_ITEMS = new Set(["additional_tools", "tool_search_output"]);
const textOf = (content: any): string => typeof content === "string" ? content
  : Array.isArray(content) ? content.map((block: any) => block.text ?? "").join("\n") : "";

export default function (pi: any) {
  const directory = process.env.PI_REQUEST_LOG_DIR;
  if (!directory) return;
  let count = 0;
  pi.on("before_provider_request", (event: any) => {
    const payload = event.payload ?? {};
    const input = Array.isArray(payload.input) ? payload.input : [];
    const leading = input.find((item: any) => (item?.role === "developer" || item?.role === "system") && item?.content !== undefined);
    const system = typeof payload.system === "string" ? payload.system
      : Array.isArray(payload.system) ? payload.system.map((block: any) => block.text ?? "").join("\n")
      : typeof payload.instructions === "string" ? payload.instructions : textOf(leading?.content);
    const tools = [...(Array.isArray(payload.tools) ? payload.tools : []),
      ...input.filter((item: any) => TOOL_ITEMS.has(item?.type)).flatMap((item: any) => Array.isArray(item.tools) ? item.tools : [])];
    const messages = Array.isArray(payload.messages) ? payload.messages : input;
    const settings = Object.fromEntries(Object.entries(payload).filter(([name]) => !BODY_MEMBERS.has(name)));
    const record = {
      n: count, at: new Date().toISOString(), systemSha256: sha(system), systemLength: system.length,
      tools: tools.map((tool: any) => ({ name: tool.name ?? tool.function?.name ?? null, sha256: sha(JSON.stringify(tool)) })),
      messages: messages.length, settings,
    };
    appendFileSync(join(directory, "requests.jsonl"), JSON.stringify(record) + "\n");
    if (count === 0) writeFileSync(join(directory, "request-0.json"), JSON.stringify({ settings, system, tools, messages }, null, 1));
    count += 1;
  });
}
