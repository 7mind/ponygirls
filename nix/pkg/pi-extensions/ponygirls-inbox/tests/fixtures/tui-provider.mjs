import { join } from "node:path";
import { getAgentDir } from "@earendil-works/pi-coding-agent";
import { createAssistantMessageEventStream } from "@earendil-works/pi-ai";
import { SqliteInboxStore } from "../../src/store.ts";

export default function (pi) {
  let calls = 0;
  pi.registerProvider("inbox-tui-fixture", {
    api: "openai-completions", apiKey: "synthetic-fixture-only", baseUrl: "http://fixture.invalid",
    models: [{ id: "scripted", name: "Inbox fixture", reasoning: false, input: ["text"], contextWindow: 100000, maxTokens: 1000,
      cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 } }],
    streamSimple(model, context) {
      const stream = createAssistantMessageEventStream();
      // A /question is answered into the inbox with the respond action, as the tool's guideline asks.
      const last = context.messages.at(-1);
      const text = last?.role === "user" ? (typeof last.content === "string" ? last.content : last.content.filter((part) => part.type === "text").map((part) => part.text).join("")) : "";
      const asked = /^Inbox question (A\d+):/.exec(text);
      const content = asked !== null
        ? [{ type: "toolCall", id: `fixture-respond-${++calls}`, name: "inbox", arguments: { action: "respond", id: asked[1], answer: `FIXTURE ANSWER to ${asked[1]}: the badge **flickers** because the pane draws too early.` } }]
        : [{ type: "text", text: `FIXTURE RESPONSE ${++calls}; no external provider contacted.` }];
      const message = { role: "assistant", content,
        api: model.api, provider: model.provider, model: model.id, timestamp: Date.now(), stopReason: asked !== null ? "toolUse" : "stop",
        usage: { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } } };
      queueMicrotask(() => { stream.push({ type: "start", partial: message }); stream.push({ type: "done", reason: "stop", message }); stream.end(); });
      return stream;
    },
  });
  pi.registerCommand("fixture-seed", { description: "Create disposable questions and operator actions for the isolated terminal journey", handler: async (_args, ctx) => {
    const store = new SqliteInboxStore(join(getAgentDir(), "decisions", "questions.sqlite"));
    try {
      for (const [index, status] of ["own", "pending", "answered", "dismissed"].entries()) {
        const sessionId = status === "own" ? ctx.sessionManager.getSessionId() : "other";
        const q = store.ask(ctx.cwd, { question: `Fixture question ${index + 1}?`, context: "Synthetic terminal acceptance only", options: ["First option", "Second option"],
          recommended: [1], recommendation: "The first.", sessionId, toolCallId: `fixture-${index}` });
        if (status === "answered") store.resolve(ctx.cwd, q.id, q.revision, { status: "answered", answer: "Fixture answer" });
        if (status === "dismissed") store.resolve(ctx.cwd, q.id, q.revision, { status: "dismissed", note: null });
        const a = store.request(ctx.cwd, { request: `Fixture action ${index + 1}`, instructions: "Synthetic terminal acceptance only", context: "Nothing waits on it.",
          marker: null, sessionId, toolCallId: `fixture-action-${index}` });
        if (status === "answered") store.resolve(ctx.cwd, a.id, a.revision, { status: "done", note: "Fixture note" });
        if (status === "dismissed") store.resolve(ctx.cwd, a.id, a.revision, { status: "dismissed", note: null });
      }
    } finally { store.close(); }
    ctx.ui.notify("FIXTURE SEEDED", "info");
  } });
  pi.registerCommand("fixture-status", { description: "Inspect durable acceptance receipts", handler: async (_args, ctx) => {
    const entries = ctx.sessionManager.getEntries();
    const count = type => entries.filter(e => e.type === "custom_message" && e.customType === type).length;
    ctx.ui.notify(`FIXTURE RECEIPTS index=${count("inbox-index")} full=${count("inbox-notice")}`, "info");
  } });
}
