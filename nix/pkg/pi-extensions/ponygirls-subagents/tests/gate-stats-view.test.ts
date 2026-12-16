import assert from "node:assert/strict";
import test from "node:test";
import { visibleWidth } from "@earendil-works/pi-tui";
import { PLAIN_THEME } from "@ponygirls/pi-ui";
import { WINDOWS } from "../../ponygirls-model-stats-state.ts";
import { GateJournal, gatePeriods, type GateHistory } from "../src/gate-stats.ts";
import { GateStatsPane, gateReport, statsCount } from "../src/gate-stats-view.ts";

const now = Date.UTC(2026, 9, 1);
function history(price: number | null): GateHistory {
  const journal = new GateJournal();
  let seq = 0;
  for (const [index, time] of [now, now - WINDOWS[0]!.ms - 1].entries()) {
    const taskRunId = `run-${index}`;
    const at = new Date(time).toISOString();
    const agentId = "main";
    journal.accept({ seq: ++seq, at, kind: "gate.registered", body: { taskRunId, agentId, reviewerId: "panel", spec: { mode: "gate" } } });
    journal.accept({ seq: ++seq, at, kind: "usage.reported", body: { taskRunId, agentId, input: 40, output: 10, cost: 0.75 } });
    journal.accept({ seq: ++seq, at, kind: "gate.round_admitted", body: { taskRunId, agentId, round: 1 } });
    journal.accept({ seq: ++seq, at, kind: "usage.reported", body: { taskRunId, agentId: "panel", input: 100, output: 50, cost: price } });
    journal.accept({ seq: ++seq, at, kind: "task.terminal", body: { taskRunId, agentId, outcome: "passed" } });
  }
  return { tasks: journal.finish(), unreadable: 0 };
}

test("only a positive safe integer selects a custom history size", () => {
  assert.equal(statsCount(" stats   17 "), 17);
  for (const arg of ["", "settings", "stats 0", "stats 10x", "stats 5 6", "stats -2", "stats 3.5", `stats ${Number.MAX_SAFE_INTEGER + 1}`]) {
    assert.equal(statsCount(arg), undefined);
  }
});

test("a missing price suppresses cost shares but not measured token shares or known partial sums", () => {
  const display = (cost: number | null, width: number) => {
    const lines = gateReport(PLAIN_THEME, width, gatePeriods(history(cost), 2, now)[0]!, 0);
    assert.ok(lines.every(line => visibleWidth(line) <= width), lines.join("\n"));
    return lines.join("\n");
  };
  for (const width of [40, 60, 80, 140]) {
    const priced = display(0.25, width);
    const partial = display(null, width);
    assert.match(priced, /\$2\.00/);
    assert.match(priced, /\$0\.50\s+(?:\w+\s+)?25%/);
    assert.match(partial, /75%/);
    assert.match(partial, /\$1\.50\*/);
    assert.doesNotMatch(partial, /\$1\.50\*?\s+(?:\w+\s+)?100%/);
  }
});

test("periods use the same snapshot until refresh, and disposal aborts a pending read without a late render", async () => {
  let reads = 0, renders = 0;
  const signals: AbortSignal[] = [];
  let done: (value: GateHistory) => void = () => assert.fail("no pending read");
  const pane = new GateStatsPane({
    count: 2, back: true, rows: () => 40, theme: PLAIN_THEME, now: () => now,
    close: () => assert.fail("unexpected close"), keys: { matches: () => false }, requestRender: () => { renders++; },
    history: { read(signal) {
      reads++;
      signals.push(signal);
      return new Promise(resolve => { done = resolve; });
    } },
  });
  const display = () => pane.render(80).join("\n");
  pane.handleInput("r");
  assert.equal(reads, 1);
  done(history(0.25));
  await Promise.resolve();
  assert.match(display(), /\$2\.00/);
  pane.handleInput("\t");
  assert.match(display(), /\$1\.00/);
  pane.handleInput("\x1b[D");
  assert.match(display(), /\$2\.00/);
  assert.equal(reads, 1);
  pane.handleInput("r");
  assert.equal(reads, 2);
  const before = renders;
  pane.dispose();
  assert.ok(signals.at(-1)!.aborted);
  done(history(null));
  await Promise.resolve();
  assert.equal(renders, before);
});
