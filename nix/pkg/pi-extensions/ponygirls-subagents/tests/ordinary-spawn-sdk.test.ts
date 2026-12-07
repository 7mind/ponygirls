import assert from "node:assert/strict";
import test from "node:test";
import { runSpawn, verifyExplicitSpawn } from "./ordinary-spawn-fixture.ts";

for (const selection of ["omit", "named", "all"] as const) test(`standalone packaged Subagents spawn with ${selection} owner resources`, async t => {
  const result = await runSpawn(t, selection, { inspect: "build-label" });
  assert.deepEqual(result.registrations, []);
  await verifyExplicitSpawn(t, selection, result);
});

for (const policyRoot of ["absolute", "relative", "unset", "empty", "literal-tilde"] as const) {
  test(`Subagents admission and journal reopen preserve the ${policyRoot} agent directory`, async (t) => {
    await runSpawn(t, "omit", { policyRoot, inspect: "build-label" });
  });
}
