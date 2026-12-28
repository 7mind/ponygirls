import assert from "node:assert/strict";
import test from "node:test";
import { HISTORY_SCAN_MAX } from "../src/campaign-views.ts";
import { FileRunStore, InMemoryRunStore } from "../src/store.ts";
import { TOOL_RESULT_MAX, type Supervisor } from "../src/supervisor.ts";
import { mkSup } from "./ctl-worker.ts";
import { testDir } from "./test-dirs.ts";

const reader = (taskName: string) => ({ taskName, profile: "reader" as const, message: "private task text" });

function fields(line: string) {
  return Object.fromEntries(line.split(" ").map(word => word.split("=")));
}

function page(text: string) {
  assert.ok(text.length <= TOOL_RESULT_MAX);
  const lines = text.split("\n");
  const footer = fields(lines.pop()!);
  return { lines, footer };
}

function list(sup: Supervisor, view: "units" | "history", bounds?: { cursor?: number; limit?: number }) {
  const before = sup.runStore.durableSeq();
  const reply = sup.listAgents("governor", { view, ...bounds });
  assert.equal(sup.runStore.durableSeq(), before);
  assert.ok(typeof reply === "string");
  return page(reply);
}

test("default JSON is unchanged; child text views address exactly self, parent and descendants without hidden mail", async t => {
  const { sup, byAgent } = mkSup({ policy: p => { p.nesting = true; p.maxDepth = 3; } });
  t.after(() => sup.shutdown());
  const root = await sup.spawn("governor", reader("owner"), "owner");
  const self = await sup.spawn(root.agentId, reader("self"), "self");
  await sup.spawn(self.agentId, reader("child"), "child");
  const hidden = await sup.spawn(root.agentId, reader("hidden"), "hidden");
  const request = await sup.sendMessage(root.agentId, hidden.agentId, "note", "private question", { requestReply: true }, "ask");
  await sup.sendMessage(hidden.agentId, root.agentId, "note", "private answer", { replyTo: request.messageId }, "answer");
  const worker = byAgent(self.agentId)[0]!;
  const expected = sup.refs.list(sup.listWithCapacity(self.agentId));
  assert.equal((await worker.call("list_agents", {})).content, JSON.stringify(expected));
  assert.deepEqual(expected.agents.map(a => a.path), [root.path, self.path, `${self.path}/child`]);
  const full = sup.refs.list(sup.listWithCapacity("governor"));
  assert.equal(JSON.stringify(sup.listAgents("governor", {})), JSON.stringify(full));
  for (const view of ["units", "history"] as const) {
    const reply = await worker.call("list_agents", { view });
    assert.equal(reply.isError, false, reply.content);
    const { lines } = page(reply.content);
    assert.equal(lines.length, 3);
    assert.doesNotMatch(reply.content, /hidden|private|\/root|question=/);
    for (const [i, line] of lines.entries()) {
      const [id, name] = line.split(" ").slice(view === "units" ? 0 : 1);
      assert.equal(id, expected.agents[i]!.id);
      assert.equal(name, expected.agents[i]!.path.split("/").at(-1));
      const read = await worker.call("read_agent", { target: id, view: "status" });
      assert.equal(JSON.parse(read.content).status.id, id);
    }
  }
  const questions = list(sup, "history").lines.map(line => fields(line).question).filter(Boolean);
  assert.deepEqual(questions, ["asked", "answered"]);
  for (const args of [{ view: "other" }, { view: "history", cursor: -1 }, { view: "history", limit: 0 }]) {
    assert.equal((await worker.call("list_agents", args)).isError, true);
  }
});

for (const backend of ["file", "memory"]) test(`${backend}: a silent journal page advances to the exact scan bound, then limit one consumes each event once`, async t => {
  const dir = testDir("history-scan-");
  const store = backend === "file" ? new FileRunStore(dir, "root-1") : new InMemoryRunStore("root-1");
  const { sup } = mkSup({ store, dir });
  t.after(() => sup.shutdown());
  const agent = await sup.spawn("governor", reader("history"), "spawn");
  const start = store.durableSeq();
  store.appendBatch(Array.from({ length: HISTORY_SCAN_MAX + 1 }, () => ({ kind: "recovery.event" as const, body: { phase: "background" } })));
  const a = store.append("agent.quarantined", { agentId: agent.agentId, reason: "private reason" });
  const b = store.append("agent.closed", { agentId: agent.agentId });
  const empty = list(sup, "history", { cursor: start, limit: 1 });
  assert.deepEqual(empty.lines, []);
  assert.equal(Number(empty.footer.cursor), start + HISTORY_SCAN_MAX);
  assert.equal(empty.footer.end, "false");
  const one = list(sup, "history", { cursor: Number(empty.footer.cursor), limit: 1 });
  assert.equal(one.lines.length, 1);
  assert.equal(one.lines[0]!.split(" ")[3], a.kind);
  assert.doesNotMatch(one.lines[0]!, /private/);
  assert.equal(Number(one.footer.cursor), a.seq);
  assert.equal(one.footer.end, "false");
  const two = list(sup, "history", { cursor: Number(one.footer.cursor), limit: 1 });
  assert.equal(two.lines.length, 1);
  assert.equal(two.lines[0]!.split(" ")[3], b.kind);
  assert.equal(Number(two.footer.cursor), b.seq);
  assert.equal(two.footer.end, "true");
});
