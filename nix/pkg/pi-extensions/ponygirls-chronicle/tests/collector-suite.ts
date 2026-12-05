/**
 * What the extension relies on from every implementation of the port, as tests. The collector under test is
 * enabled, has state, is not paused and excludes nothing that covers `directory`; the suite changes its controls
 * and puts them back.
 */
import assert from "node:assert/strict";
import { join } from "node:path";
import test from "node:test";
import type { Collector, ControlsAnswer, SummaryAnswer } from "../src/collector.ts";
import type { CollectorControls, CollectorSummary } from "../src/contract.ts";
import { ANSWER_LIMIT_BYTES, ANSWER_TIMEOUT_MS, ProgramCollector } from "../src/program.ts";

function summaryOf(answer: SummaryAnswer): CollectorSummary {
  assert.equal(answer.kind, "summary", JSON.stringify(answer));
  return (answer as Extract<SummaryAnswer, { kind: "summary" }>).summary;
}

function controlsOf(answer: ControlsAnswer): CollectorControls {
  assert.equal(answer.kind, "controls", JSON.stringify(answer));
  return (answer as Extract<ControlsAnswer, { kind: "controls" }>).controls;
}

/** `directory`: an existing absolute directory with a subdirectory `inner`. */
export function collectorSuite(name: string, collector: Collector, directory: string): void {
  const inner = join(directory, "inner");

  test(`${name}: the summary answers for the directory it is asked about, and a control changes what the next summary says`, async () => {
    const before = summaryOf(await collector.summary(directory));
    assert.equal(before.controls.paused, false);
    assert.equal(before.path.excludedBy, null);
    assert.equal(before.path.excludedByConfiguration, false);

    assert.equal(controlsOf(await collector.pause()).paused, true);
    assert.equal(summaryOf(await collector.summary(directory)).controls.paused, true);
    assert.equal(controlsOf(await collector.resume()).paused, false);
    assert.equal(summaryOf(await collector.summary(directory)).controls.paused, false);
  });

  test(`${name}: an excluded directory covers itself and what lies under it, and including a covered directory leaves it covered`, async () => {
    const before = summaryOf(await collector.summary(directory)).controls.exclusions;
    const excluded = controlsOf(await collector.exclude(directory)).exclusions;
    assert.ok(excluded.length > before.length, "the exclusion is stored");

    const own = summaryOf(await collector.summary(directory)).path;
    assert.ok(own.excludedBy !== null && excluded.includes(own.excludedBy), JSON.stringify(own));
    const under = summaryOf(await collector.summary(inner)).path;
    assert.equal(under.excludedBy, own.excludedBy, "the directory above is what excludes the one under it");
    assert.notEqual(under.path, under.excludedBy);

    controlsOf(await collector.include(inner));
    assert.equal(summaryOf(await collector.summary(inner)).path.excludedBy, own.excludedBy, "still covered by the directory above");

    assert.deepEqual(controlsOf(await collector.include(directory)).exclusions, before);
    assert.equal(summaryOf(await collector.summary(directory)).path.excludedBy, null);
    assert.equal(summaryOf(await collector.summary(inner)).path.excludedBy, null);
  });

  test(`${name}: the complete status is text`, async () => {
    const answer = await collector.statusText();
    assert.equal(answer.kind, "text", JSON.stringify(answer));
    assert.notEqual((answer as { text: string }).text.trim(), "");
  });
}

/** The suite over the adapter that runs `program`, with the bounds of production. */
export function programSuite(program: string, directory: string): void {
  collectorSuite("the collector's program", new ProgramCollector({ program, timeoutMs: ANSWER_TIMEOUT_MS, limitBytes: ANSWER_LIMIT_BYTES }), directory);
}
