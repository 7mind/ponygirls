import assert from "node:assert/strict";
import test from "node:test";
import { runObservedSpawn, runSpawn, toolResult, verifyExplicitSpawn } from "./ordinary-spawn-fixture.ts";
import { isUuid } from "../../model-ids.ts";
import { taskHeader } from "../src/protocol.ts";

for (const selection of ["omit", "named", "all"] as const) test(`standalone packaged Subagents spawn with ${selection} owner resources`, async t => {
  const result = await runObservedSpawn(t, selection, { inspect: "build-label" });
  assert.deepEqual(result.registrations, []);
  const spawned = JSON.parse(toolResult(result.root[1], "root-1"));
  const record = result.journal.find(entry => entry.kind === "agent.spawned")!.body;
  for (const field of ["agentId", "taskRunId"]) {
    assert.match(spawned[field], /^[1-9]\d*$/);
    assert.ok(isUuid(String(record[field])));
  }
  assert.equal(result.evidence.recipients[0]!.agentId, record.agentId);
  const initial = result.child[0]!.messages.find(message => message.role === "user")!.content;
  const text = Array.isArray(initial) ? initial[0].text : initial;
  assert.ok(text.startsWith(taskHeader(spawned.agentId, spawned.taskRunId)));
  await verifyExplicitSpawn(t, selection, result);
});

for (const policyRoot of ["absolute", "relative", "unset", "empty", "literal-tilde"] as const) {
  test(`Subagents admission and journal reopen preserve the ${policyRoot} agent directory`, async (t) => {
    await runSpawn(t, "omit", { policyRoot });
  });
}
