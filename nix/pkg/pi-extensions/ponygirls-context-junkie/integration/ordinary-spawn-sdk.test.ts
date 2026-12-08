import assert from "node:assert/strict";
import { writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { runObservedSpawn, toolResult, verifyExplicitSpawn, type SpawnLayout } from "../../ponygirls-subagents/tests/ordinary-spawn-fixture.ts";
import { INSTRUCTION_CONTRIBUTOR_ID, instructionInventory } from "../child.ts";
import { readPublicHistory } from "./fixtures/spawn-history.ts";

function install(enabled: boolean, first: boolean) {
  return ({ cwd, agentDir, subagents }: SpawnLayout) => {
    writeFileSync(join(cwd, "CLAUDE.md"), "PROVIDED_NON_DEFAULT_LOCAL_RULE");
    writeFileSync(join(agentDir, "context-junkie.json"), JSON.stringify({ version: 1, enabled, nested: true, worktree: true }));
    const extension = fileURLToPath(new URL("../index.ts", import.meta.url));
    return first ? [extension, subagents] : [subagents, extension];
  };
}

for (const selection of ["omit", "named", "all"] as const) test(`ordinary spawn with Context junkie off and ${selection} resources`, async t => {
  const result = await runObservedSpawn(t, selection, { inspect: INSTRUCTION_CONTRIBUTOR_ID, install: install(false, false) });
  await verifyExplicitSpawn(t, selection, result);
  assert.deepEqual(result.registrations, []);
  assert.deepEqual(instructionInventory(result.evidence).map(row => [row.paths, row.complete]), [[[], false]]);
});

for (const first of [true, false]) test(`Context junkie loaded ${first ? "before" : "after"} Subagents contributes child rules`, async t => {
  const extensions = install(true, first), observer = fileURLToPath(new URL("./fixtures/spawn-history.ts", import.meta.url));
  const { child, registrations, evidence, dir, journal, localRule } = await runObservedSpawn(t, "named", {
    inspect: INSTRUCTION_CONTRIBUTOR_ID, install: layout => [...extensions(layout), observer], namedPath: "CLAUDE.md",
  });
  assert.ok(registrations.includes("registered"));
  assert.match(JSON.stringify(child[0].messages), /STOCK_RULE_PROJECT/);
  assert.match(JSON.stringify(child[0].messages), /PROVIDED_NON_DEFAULT_LOCAL_RULE/);
  assert.match(JSON.stringify(child[0].messages), /STOCK_SKILL_DESCRIPTION/);
  assert.equal(toolResult(child[1], "read-probe"), `<project_instructions path="${join(dirname(localRule), "nested", "AGENTS.md")}">\nNESTED_RULE_MUST_NOT_BE_ADMITTED\n</project_instructions>\n\nordinary-data`);
  assert.deepEqual(instructionInventory(evidence).map(row => [row.paths, row.complete]), [[[localRule, join(dirname(localRule), "CLAUDE.md")], true]]);
  const history = readPublicHistory(dir);
  assert.equal(history.length, 1);
  assert.equal(history[0].agentPath, "/root/reader");
  assert.ok(!Object.hasOwn(history[0], "installedInstructionHash") && !Object.hasOwn(history[0], "sessionFile"));
  assert.ok(journal.some(record => record.kind === "history.source" && typeof record.body.installedInstructionHash === "string"));
});

test("revoking child discovery leaves ordinary selected instructions usable", async t => {
  const result = await runObservedSpawn(t, "named", { inspect: INSTRUCTION_CONTRIBUTOR_ID, install: install(true, true), command: "/context-junkie off" });
  assert.ok(result.registrations.includes("registered"));
  await verifyExplicitSpawn(t, "named", result);
  assert.doesNotMatch(JSON.stringify(result.child[0].messages), /PROVIDED_NON_DEFAULT_LOCAL_RULE/);
  assert.deepEqual(instructionInventory(result.evidence).map(row => [row.paths, row.complete]), [[[], false]]);
});
