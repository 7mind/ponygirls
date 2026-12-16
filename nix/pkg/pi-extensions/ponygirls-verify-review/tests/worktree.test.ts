import assert from "node:assert/strict";
import { mkdirSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { createBashTool, type ExtensionToolContext } from "@earendil-works/pi-coding-agent";
import { PiHost } from "../src/host.ts";
import type { Packet } from "../src/coordinator.ts";
import { APPROVE, contract, plan } from "./contract.ts";
import { workspace } from "./fixture.ts";

function shell(cwd: string): Pick<ExtensionToolContext, "executeTool"> {
  const bash = createBashTool(cwd);
  return { executeTool: async (name, args, options) => {
    assert.equal(name, bash.name);
    const result = await bash.execute("check", args as { command: string; timeout: number }, options?.signal);
    return { toolCall: { type: "toolCall", name, id: "check", arguments: {} }, result, isError: result.isError === true };
  } };
}

contract("Git + Pi Bash", (t, decide) => {
  const worktree = workspace(t);
  const packets: Packet[] = [];
  const host = new PiHost(shell(tmpdir()), async p => { packets.push(p); return decide(p); });
  return { host, packets, worktree, change: () => writeFileSync(join(worktree, "source"), "correction\n") };
});

test("only complete scoped changes and regular caller files enter a packet", async t => {
  const dir = workspace(t), host = new PiHost(shell(dir), async () => APPROVE);
  const p = plan(dir), signal = new AbortController().signal;
  const base = await host.snapshot(p, signal);
  assert.ok(base.changes.includes("-base") && base.changes.includes("+change"));
  writeFileSync(join(dir, "new file"), "different");
  await assert.rejects(host.snapshot(p, signal), /outside/);
  p.files.push("new file");
  const extended = await host.snapshot(p, signal);
  assert.notEqual(extended.revision, base.revision);
  assert.ok(extended.changes.includes("different"));
  mkdirSync(join(dir, "sub"));
  symlinkSync("../source", join(dir, "sub/link"));
  p.files.push("sub/link");
  await assert.rejects(host.snapshot(p, signal), /regular/);
});

test("do not import secrets or accept a partial review", async t => {
  const dir = workspace(t), host = new PiHost(shell(dir), async () => APPROVE);
  const p = plan(dir), signal = new AbortController().signal;
  writeFileSync(join(dir, "source"), Buffer.from([0, 0, 0]));
  await assert.rejects(host.snapshot(p, signal), /Binary/);
  writeFileSync(join(dir, "source"), "replacement");
  writeFileSync(join(dir, ".env"), "not a credential");
  p.files.push(".env");
  await assert.rejects(host.snapshot(p, signal), /private/);
});
