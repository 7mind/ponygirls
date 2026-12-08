import assert from "node:assert/strict";
import test from "node:test";
import type { ChildContextRecipient, ChildContextSnapshot } from "../../child-context/contract.ts";
import { instructionInventory } from "../child.ts";

test("inventory joins installation evidence to its recipient and keeps known paths on storage failure", () => {
  const recipient = (agentId: string): ChildContextRecipient => ({ agentId, parentId: null, path: `/root/${agentId}`, kind: "ordinary",
    desiredLifecycle: "open", observed: "settled", startupPaths: [`/${agentId}/start`], expectedHash: agentId, acceptedKeys: ["/known", "/known"], pendingOffers: 0 });
  const snapshot: ChildContextSnapshot = {
    recipients: ["verified", "partial", "mismatch", "missing"].map(recipient),
    installations: [
      { agentId: "partial", installedHash: "partial" }, { agentId: "verified", installedHash: "verified" },
      { agentId: "mismatch", installedHash: "verified" }, { agentId: "partial", installedHash: null }, { agentId: "verified", installedHash: "verified" },
    ],
    storageFailed: false,
  };
  const rows = instructionInventory(snapshot);
  assert.deepEqual(rows.map(row => [row.agentId, row.paths, row.complete]), [
    ["verified", ["/verified/start", "/known"], true], ["partial", ["/partial/start", "/known"], false],
    ["mismatch", ["/known"], false], ["missing", ["/known"], false],
  ]);
  assert.deepEqual(instructionInventory({ ...snapshot, storageFailed: true }), rows.map(row => ({ ...row, complete: false })));
});
