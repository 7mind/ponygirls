/** Behavioral-Active × Blackbox × Atomic; the arguments of /chronicle: what they mean and how they complete. */
import assert from "node:assert/strict";
import test from "node:test";
import { ARGUMENTS, completeChronicleArguments, parseChronicleCommand } from "../src/command.ts";

test("no argument and status are the pane; the four controls are themselves; anything else is no command", () => {
  assert.deepEqual(parseChronicleCommand(""), { kind: "status" });
  assert.deepEqual(parseChronicleCommand("  status "), { kind: "status" });
  for (const control of ["pause", "resume", "exclude", "include"] as const) {
    assert.deepEqual(parseChronicleCommand(control), { kind: "control", control });
    assert.deepEqual(parseChronicleCommand(` ${control.toUpperCase()} `), { kind: "control", control });
  }
  for (const unknown of ["stop", "pause now", "exclude /home/u/work", "--pause", "constructor"]) assert.equal(parseChronicleCommand(unknown), null, unknown);
  assert.equal(ARGUMENTS, "/chronicle takes one of: status, pause, resume, exclude, include.");
});

test("the first argument completes by prefix, each choice with what it does; nothing follows it", () => {
  const all = completeChronicleArguments("");
  assert.ok(all !== null);
  assert.deepEqual(all.map((item) => item.value), ["status", "pause", "resume", "exclude", "include"]);
  for (const item of all) assert.ok(item.description !== undefined && item.description !== "" && !item.description.includes("--"), item.value);
  assert.deepEqual(completeChronicleArguments("RES")!.map((item) => item.value), ["resume"]);
  assert.deepEqual(completeChronicleArguments("p")!.map((item) => item.value), ["pause"]);
  assert.equal(completeChronicleArguments("x"), null);
  assert.equal(completeChronicleArguments("pause "), null);
});
