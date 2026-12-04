/**
 * What the governing session is told about a child's reach: which external
 * tools its grant holds, that external state it relays or answers with
 * must be freshly observed, with source and observation time, that a
 * child holds none of its instructions unless the brief carries them, and
 * what a child lacks of earlier work.
 */
import assert from "node:assert/strict";
import test from "node:test";
import { createHash } from "node:crypto";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import type { PinnedGoverningHandle } from "../src/governing-runtime.ts";
import { mkSup, tick } from "./ctl-worker.ts";
import { DELEGATION_GUIDELINES, childToolGuidelines } from "../src/tools.ts";

const CG = "mcp__codegraph__codegraph_explore";
const MR_READ = "mcp__gitlab__get_merge_request";
const MR_CREATE = "mcp__gitlab__create_merge_request";

function handle(name: string): PinnedGoverningHandle {
  return { name, description: `${name} d`, parameters: { type: "object" }, execute: async () => ({ content: [{ type: "text", text: "ok" }], details: {} }) };
}

test("list_agents shows the external tools each child's grant holds", async () => {
  const handles = [handle(CG), handle(MR_READ), handle(MR_CREATE)];
  const built = mkSup({
    policy: (p) => { p.allowedTools = [CG, MR_READ]; },
    governingRegistry: () => ({ isActive: () => true, listHandles: () => handles, getHandle: (n: string) => handles.find((h) => h.name === n), baseCtx: () => ({}) }),
  });
  const spawned = await built.sup.spawn("governor", { taskName: "book", message: "m", profile: "writer", isolation: "none" }, "evidence-1");
  await tick();
  const view = built.sup.list("governor").find((v) => v.id === spawned.agentId);
  assert.ok(view);
  assert.deepEqual(view.externalTools, [CG, MR_READ]);
  assert.deepEqual(built.sup.read("governor", spawned.agentId, "status", 0, 1, null).status.externalTools, [CG, MR_READ]);
});

type Registered = { name: string; description: string; promptGuidelines?: string[] };

async function governingTools(): Promise<Map<string, Registered>> {
  const tools = new Map<string, Registered>();
  const pi = {
    registerTool: (t: Registered) => { tools.set(t.name, t); },
    registerCommand: () => {},
    registerMessageRenderer: () => {},
    on: () => {},
    enqueueMessage: () => {},
    events: { on: () => () => {}, emit: () => {} },
    getThinkingLevel: () => "low",
  };
  const mod = (await import("../index.ts")) as { default: (api: unknown) => void };
  mod.default(pi);
  return tools;
}

test("the governing session is told to give children fresh, attributed external state", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-evidence-"));
  process.env["PI_CODING_AGENT_DIR"] = agentDir;
  try {
    const tools = await governingTools();
    const spawn = (tools.get("spawn_agent")!.promptGuidelines ?? []).join("\n");
    assert.match(spawn, /externalTools/);
    assert.match(spawn, /source and observation time/);
    const reply = (tools.get("send_message")!.promptGuidelines ?? []).join("\n");
    assert.match(reply, /read it again/);
    assert.match(reply, /source and observation time/);
    assert.match(reply, /not current state/);
    assert.match(tools.get("list_agents")!.description, /external tools/);
  } finally { rmSync(agentDir, { recursive: true, force: true }); }
});

test("whoever holds spawn_agent is told that a subagent holds none of its instructions and what the brief has to carry", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-evidence-"));
  process.env["PI_CODING_AGENT_DIR"] = agentDir;
  try {
    const guidelines = (await governingTools()).get("spawn_agent")!.promptGuidelines ?? [];
    const rule = guidelines.find((line) => line.startsWith("A subagent does not inherit your instructions"));
    assert.ok(rule !== undefined, "the governing session's spawn_agent carries the rule");
    assert.ok(childToolGuidelines("spawn_agent").includes(rule), "and so does a nesting child's");
    // Whole sentences: a condition that moved to another sentence fails with a message one can read.
    for (const sentence of [
      "A subagent does not inherit your instructions: it loads no AGENTS.md or other instruction file, gets none of your system prompt additions, and does not see your conversation.",
      "All it has of them is its brief (a managed reviewer: its rubric) and the skills and context files you pass.",
      "When you delegate, put into the brief the parts of your instructions that apply to the task, each quoted with its source (an instruction file, the system prompt, the user in this session, your own brief).",
      "Leave out what does not apply; pass a whole file with context_files only when most of it applies to the child.",
    ]) assert.ok(rule.includes(sentence), sentence);
    // Length and SHA-256 of the rule as the sessions of scripts/subagent-brief-pilot carried it. A deliberate
    // change of the wording updates both; the pilot's numbers then no longer describe the shipped text.
    assert.equal(rule.length, 598);
    assert.equal(createHash("sha256").update(rule, "utf8").digest("hex"), "809b34b574e69840c251004cb4b2f6314864dd3ac2f7798cdc2f5c7531d05e2e");
  } finally { rmSync(agentDir, { recursive: true, force: true }); }
});

test("whoever holds spawn_agent is told what a subagent lacks of earlier work (its texts and history, Haystack's tools unless granted), what the brief has to carry of it and where what it learns goes", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-evidence-"));
  process.env["PI_CODING_AGENT_DIR"] = agentDir;
  try {
    const guidelines = (await governingTools()).get("spawn_agent")!.promptGuidelines ?? [];
    const rule = guidelines.find((line) => line.startsWith("A subagent does not inherit your texts or your history"));
    assert.ok(rule !== undefined, "the governing session's spawn_agent carries the rule");
    assert.ok(childToolGuidelines("spawn_agent").includes(rule), "and so does a nesting child's");
    // The rule is the sentences below and nothing else: a changed or added sentence fails here.
    assert.equal(rule, [
      "A subagent does not inherit your texts or your history, and it has Haystack's tools only where they are in its grant.",
      "When earlier records bear on the task, retrieve them yourself and put their keys and the relevant content into the brief; when the subagent should look for itself, say so in the brief and name the tools in its grant.",
      "What a subagent learns that should outlast the task comes back in its result; you decide what to save.",
    ].join(" "));
    assert.equal(guidelines.length, 3);
  } finally { rmSync(agentDir, { recursive: true, force: true }); }
});

test("nesting children receive the same delegation guidelines as the governing session", () => {
  assert.deepEqual(childToolGuidelines("spawn_agent"), DELEGATION_GUIDELINES.spawn_agent);
  assert.deepEqual(childToolGuidelines("send_message"), DELEGATION_GUIDELINES.send_message);
  assert.deepEqual(childToolGuidelines("read"), []);
});
