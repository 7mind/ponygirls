import assert from "node:assert/strict";
import test from "node:test";
import {
  decodeRunRequest, encodeRunRequest, decodeRunResult, encodeRunResult,
  ProtocolError, MAX_FRAME_BYTES, MAX_PROMPT_BYTES, versionInfo,
} from "../../target/protocol/protocol/protocol.js";
import { encodeUeba } from "../../target/protocol/generated/typescript/BaboonSharedRuntime.js";
import { ModelSelection } from "../../target/protocol/generated/typescript/rites/worker/ModelSelection.js";
import { RunRequest } from "../../target/protocol/generated/typescript/rites/worker/RunRequest.js";
import { RunResult } from "../../target/protocol/generated/typescript/rites/worker/RunResult.js";
import { RunOutcome } from "../../target/protocol/generated/typescript/rites/worker/RunOutcome.js";

const runId = "12345678-1234-4123-8123-123456789abc";
const valid = () => ({
  protocolVersion: "0.1.0", runId, prompt: "Update the synthetic fixture.\n",
  model: { provider: "fixture", model: "fixture-model", thinkingLevel: "high" },
});
const error = code => value => value instanceof ProtocolError && value.code === code && value.message === code;
// Feed malformed and unsupported messages without going through the protocol's
// validating encoder. The length is big-endian even though UEBA is little-endian.
function framed(bytes) {
  const length = Buffer.alloc(4);
  length.writeUInt32BE(bytes.length);
  return Buffer.concat([length, bytes]);
}
const requestFrame = value => framed(encodeUeba(RunRequest.binCodec(), value));
const resultFrame = value => framed(encodeUeba(RunResult.binCodec(), value));

// Behavioral-Active Blackbox-Atomic; specified worker-boundary contract.
test("generated request codec round-trip preserves multiline Unicode prompt and model selection", () => {
  const model = new ModelSelection("fixture", "fixture-model", "high");
  const request = new RunRequest("0.1.0", runId, "# Task\nChange Δ and 🐎.\n", model);
  const bytes = encodeRunRequest(request);
  assert.deepEqual(Buffer.from(bytes), requestFrame(request));
  const decoded = decodeRunRequest(bytes);
  assert.equal(decoded.runId, runId);
  assert.equal(decoded.prompt, request.prompt);
  assert.deepEqual(decoded.model.toJSON(), model.toJSON());
});

test("version information advertises only the current worker contract", () => {
  assert.deepEqual(versionInfo().toJSON(), { current: "0.1.0", minimum: "0.1.0", supported: ["0.1.0"] });
});

for (const version of ["0.0.0", "0.2.0", "1.0.0", "latest", ""]) {
  test(`rejects unsupported worker version ${JSON.stringify(version)}`, () => {
    assert.throws(() => decodeRunRequest(requestFrame({ ...valid(), protocolVersion: version })), error("unsupported-version"));
  });
}

// Inputs with no binary representation have to be rejected before encoding.
for (const [label, change] of [
  ["missing prompt", value => { delete value.prompt; }],
  ["wrong UUID type", value => { value.runId = 12; }],
  ["malformed UUID", value => { value.runId = "not-a-uuid"; }],
  ["prompt object", value => { value.prompt = {}; }],
  ["unpaired surrogate", value => { value.prompt = "\ud800"; }],
  ["missing model", value => { delete value.model; }],
  ["model array", value => { value.model = []; }],
]) {
  test(`rejects ${label} without echoing input`, () => {
    const value = valid();
    change(value);
    assert.throws(() => encodeRunRequest(value), error("invalid-frame"));
  });
}

for (const [label, change] of [
  ["empty prompt", value => { value.prompt = "  \n"; }],
  ["empty provider", value => { value.model.provider = ""; }],
  ["model identifier whitespace", value => { value.model.model = " fixture-model"; }],
  ["model identifier control", value => { value.model.model = "fixture\nmodel"; }],
  ["oversized model identifier", value => { value.model.model = "a".repeat(513); }],
  ["unknown thinking level", value => { value.model.thinkingLevel = "turbo"; }],
]) {
  test(`rejects ${label} without echoing input`, () => {
    const value = valid();
    change(value);
    assert.throws(() => decodeRunRequest(requestFrame(value)), error("invalid-frame"));
    assert.throws(() => encodeRunRequest(value), error("invalid-frame"));
  });
}

test("prompt limit is UTF-8 bytes, including multibyte text", () => {
  const value = valid();
  value.prompt = "🐎".repeat(MAX_PROMPT_BYTES / 4);
  assert.equal(decodeRunRequest(requestFrame(value)).prompt, value.prompt);
  value.prompt += "a";
  assert.throws(() => decodeRunRequest(requestFrame(value)), error("invalid-frame"));
});

const packet = requestFrame(valid());
const payload = packet.subarray(4);
const invalidUtf8 = Buffer.from(payload);
invalidUtf8[invalidUtf8.indexOf("Update")] = 0xff;
const extraField = Buffer.from("\x10synthetic-secret");
const modelOffset = payload.indexOf("fixture-model");
for (const [label, input] of [
  ["empty frame", new Uint8Array()],
  ["oversized frame", framed(new Uint8Array(MAX_FRAME_BYTES))],
  ["truncated prefix", packet.subarray(0, 3)],
  ["truncated payload", packet.subarray(0, -1)],
  ["truncated UUID", framed(payload.subarray(0, 15))],
  ["invalid UTF-8 in prompt", framed(invalidUtf8)],
  ["unframed UEBA", payload],
  ["unknown field", framed(Buffer.concat([payload, extraField]))],
  ["unknown model field", framed(Buffer.concat([payload.subarray(0, modelOffset - 1), extraField, payload.subarray(modelOffset - 1)]))],
  ["legacy JSON", Buffer.from(`${JSON.stringify(valid())}\n`)],
  ["framed JSON", framed(Buffer.from(JSON.stringify(valid())))],
  ["invalid JSON", Buffer.from("{")],
  ["multiple messages", Buffer.concat([packet, packet])],
  ["trailing newline", Buffer.concat([packet, Buffer.from("\n")])],
  ["null root", Buffer.from("null")],
  ["array root", Buffer.from("[]")],
]) {
  test(`rejects ${label}`, () => assert.throws(() => decodeRunRequest(input), error("invalid-frame")));
}

for (const [outcome, code] of [
  [RunOutcome.Completed, undefined], [RunOutcome.Failed, "model-error"], [RunOutcome.Cancelled, "deadline"],
]) {
  test(`round-trips terminal outcome ${outcome}`, () => {
    const result = new RunResult("0.1.0", runId, outcome, code);
    const bytes = encodeRunResult(result);
    assert.deepEqual(Buffer.from(bytes), resultFrame(result));
    const decoded = decodeRunResult(bytes);
    assert.equal(decoded.runId, runId);
    assert.equal(decoded.outcome, outcome);
    assert.equal(decoded.failureCode, code);
  });
}

for (const [outcome, failureCode] of [
  ["Completed", "model-error"], ["Failed", undefined], ["Cancelled", undefined],
  ["Failed", "message with synthetic-secret"], ["Failed", "x".repeat(65)],
]) {
  test(`rejects inconsistent or non-machine terminal code ${outcome}/${failureCode}`, () => {
    assert.throws(() => decodeRunResult(resultFrame({ protocolVersion: "0.1.0", runId, outcome, failureCode })), error("invalid-frame"));
  });
}

test("rejects unknown outcome and invalid option markers", () => {
  const result = new RunResult("0.1.0", runId, RunOutcome.Completed, undefined);
  const bytes = resultFrame(result);
  for (const index of [bytes.length - 2, bytes.length - 1]) {
    const corrupt = Buffer.from(bytes);
    corrupt[index] = 0xff;
    assert.throws(() => decodeRunResult(corrupt), error("invalid-frame"));
  }
});

test("terminal frames reject future protocol versions", () => {
  assert.throws(() => decodeRunResult(resultFrame({ protocolVersion: "1.0.0", runId, outcome: "Completed" })), error("unsupported-version"));
});

test("encoding also enforces protocol invariants", () => {
  assert.throws(() => encodeRunRequest(new RunRequest("0.1.0", runId, "", new ModelSelection("fixture", "fixture-model", "off"))), error("invalid-frame"));
  assert.throws(() => encodeRunResult(new RunResult("0.1.0", runId, RunOutcome.Failed, undefined)), error("invalid-frame"));
});
