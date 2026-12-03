// Appends one line per provider request to $PI_REQUEST_LOG_DIR/requests.jsonl: hashes of the system text and of
// each declared tool, the request's settings (every top-level member except system, tools and messages), and counts.
// The first request is also kept whole (request-0.json).
import { appendFileSync, writeFileSync } from "node:fs";
import { createHash } from "node:crypto";
import { join } from "node:path";

const sha = (text: string) => createHash("sha256").update(text).digest("hex");
const BODY_MEMBERS = new Set(["system", "instructions", "tools", "messages", "input"]);

export default function (pi: any) {
  const directory = process.env.PI_REQUEST_LOG_DIR;
  if (!directory) return;
  let count = 0;
  pi.on("before_provider_request", (event: any) => {
    const payload = event.payload ?? {};
    const system = typeof payload.system === "string" ? payload.system
      : Array.isArray(payload.system) ? payload.system.map((block: any) => block.text ?? "").join("\n")
      : typeof payload.instructions === "string" ? payload.instructions : "";
    const tools = Array.isArray(payload.tools) ? payload.tools : [];
    const messages = Array.isArray(payload.messages) ? payload.messages : Array.isArray(payload.input) ? payload.input : [];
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
