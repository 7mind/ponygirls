/** Behavioral-Active × Blackbox × Atomic; what a reading of the collector looks like on the /pony row, in the pane and as text. */
import assert from "node:assert/strict";
import test from "node:test";
import { PONY_ENTER, checkPonySummary, operatorDisplay, type Fact } from "@ponygirls/pi-ui";
import type { ControlsAnswer } from "../src/collector.ts";
import {
  ENTRY_ACTIONS, chronicleDetails, chronicleFacts, chronicleOverview, chronicleState, chronicleText, coverage, projectNotice, uploadsNotice,
  type Notice, type ProjectControl,
} from "../src/presentation.ts";
import type { Reading } from "../src/readings.ts";
import { COLLECTING, COUNTERS, HEALTHY, HOME, HOUR, MINUTE, NOW, PROJECT, reading, summaryFor } from "./fixtures.ts";

const SHOWN = { now: NOW, home: HOME };
const STATUS = { key: PONY_ENTER, label: "status", command: "chronicle" };
const PAUSE = { key: "p", label: "pause uploads", command: "chronicle pause" };
const RESUME = { key: "p", label: "resume uploads", command: "chronicle resume" };
const EXCLUDE = { key: "x", label: "exclude this project", command: "chronicle exclude" };
const INCLUDE = { key: "x", label: "include this project", command: "chronicle include" };

/** A fact as one line: its label, then its segments with the state of those that carry one. */
const line = (fact: Fact): string => `${fact.label}: ${fact.value.map((segment) => segment.state === undefined ? segment.text : `${segment.text} [${segment.state}]`).join(" · ")}`;
const rowFacts = (shown: Reading): string[] => chronicleOverview(shown, SHOWN).facts.flat().map(line);
const paneFacts = (shown: Reading): string[][] => chronicleFacts(shown, SHOWN).map((group) => group.map(line));
const scan = (counters: Partial<typeof COUNTERS>): Reading => reading({ lastRun: { at: NOW - 12_000, counters: { ...COUNTERS, ...counters } } }, {}, []);

test("a reading without a summary is a quiet row that offers the pane only; one that failed is an error with its reason", () => {
  const cases: readonly [Reading, string, string, string[]][] = [
    [{ kind: "none" }, "reading the collector's status", "settled", []],
    [{ kind: "absent", at: NOW }, "not installed", "settled", ["Collector: its command was not found in this session's environment"]],
    [{ kind: "unconfigured", at: NOW }, "not installed", "settled", ["Collector: no collector configuration in this session's environment"]],
    [{ kind: "disabled", at: NOW }, "disabled", "settled", ["Collector: disabled in its configuration"]],
    [{ kind: "uninitialized", at: NOW }, "no collector state here", "settled", ["Collector: no state is visible here: it has not run yet, or a sandbox hides its state"]],
    [{ kind: "failed", reason: "spool-busy", at: NOW }, "status unreadable", "error", ["Error: spool-busy [error]"]],
    [{ kind: "failed", reason: "no answer within 15s", at: NOW }, "status unreadable", "error", ["Error: no answer within 15s [error]"]],
  ];
  for (const [shown, text, state, facts] of cases) {
    const overview = chronicleOverview(shown, SHOWN);
    assert.deepEqual(overview.state, { text, state }, shown.kind);
    assert.deepEqual(rowFacts(shown), facts, shown.kind);
    assert.deepEqual(overview.actions, [STATUS], shown.kind);
    assert.deepEqual(paneFacts(shown), [facts], "the pane says the same");
  }
  assert.deepEqual(ENTRY_ACTIONS, [STATUS], "what the entry offers when no summary can be read");
});

test("a collector at work: the row of the mockup, its four facts and its three actions", () => {
  const overview = chronicleOverview(COLLECTING, SHOWN);
  assert.deepEqual(overview.state, { text: "collecting · last scan just now", state: "ok" });
  assert.deepEqual(rowFacts(COLLECTING), [
    "Daemon: running [ok] · last scan just now",
    "Uploads: on · this project is collected",
    "Last scan: 12,819 sessions · 25 read · 7 uploaded · 24 quarantined [attention]",
    "Queue: 2 uploads pending",
  ]);
  assert.deepEqual(overview.actions, [STATUS, PAUSE, EXCLUDE]);
  assert.deepEqual(chronicleOverview(reading({ lastRun: { at: NOW - 4 * MINUTE, counters: COUNTERS } }, {}, []), SHOWN).state, { text: "collecting · last scan 4m ago", state: "ok" });
  const fresh = reading({ lastRun: null, queue: { pending: 0, stopped: 0, conflicts: 0, held: 0 } }, {}, []);
  assert.deepEqual(chronicleOverview(fresh, SHOWN).state, { text: "collecting · no scan yet", state: "ok" });
  assert.deepEqual(rowFacts(fresh), ["Daemon: running [ok] · no scan yet", "Uploads: on · this project is collected", "Queue: empty"]);
});

test("the state is the worst that applies: a stopped daemon, then what fails, then held uploads, then a pause", () => {
  const stopped = { ...HEALTHY.queue, stopped: 3 };
  const failed = { at: NOW - 12_000, counters: { ...COUNTERS, uploadFailures: 2 } };
  const unreached = { endpoint: HEALTHY.server.endpoint, probe: { outcome: "failed" as const, code: "ECONNREFUSED", at: NOW } };
  const tooOld = { endpoint: HEALTHY.server.endpoint, probe: { outcome: "unsupported" as const, code: null, at: NOW } };
  const rejected = { acceptedAt: NOW - HOUR, error: "report-rejected", cause: null };
  const cases: readonly [string, Reading, string, string][] = [
    ["daemon stopped", reading({ daemon: "stopped", lastRun: { at: NOW - 3 * HOUR - 5 * MINUTE, counters: COUNTERS } }, {}, []), "not running · last scan 3h 5m ago", "error"],
    ["daemon stopped, never scanned", reading({ daemon: "stopped", lastRun: null }, {}, []), "not running", "error"],
    ["daemon stopped and everything else", reading({ daemon: "stopped", queue: stopped, reporting: rejected }, { paused: true }, []), "not running · last scan just now", "error"],
    ["stopped uploads", reading({ queue: stopped }, {}, []), "failing · 3 uploads stopped", "error"],
    ["one stopped upload", reading({ queue: { ...HEALTHY.queue, stopped: 1 } }, {}, []), "failing · 1 upload stopped", "error"],
    ["stopped before conflicts", reading({ queue: { ...stopped, conflicts: 2 }, reporting: rejected }, {}, []), "failing · 3 uploads stopped", "error"],
    ["conflicts", reading({ queue: { ...HEALTHY.queue, conflicts: 2 }, reporting: rejected }, {}, []), "failing · 2 conflicts", "error"],
    ["one conflict", reading({ queue: { ...HEALTHY.queue, conflicts: 1 } }, {}, []), "failing · 1 conflict", "error"],
    ["reports", reading({ reporting: rejected, lastRun: failed }, {}, []), "failing · reports not accepted", "error"],
    ["failed uploads", reading({ lastRun: failed, server: unreached }, {}, []), "failing · 2 uploads failed", "error"],
    ["one failed upload", reading({ lastRun: { at: NOW, counters: { ...COUNTERS, uploadFailures: 1 } } }, {}, []), "failing · 1 upload failed", "error"],
    ["server", reading({ server: unreached }, { paused: true }, []), "failing · server not reached", "error"],
    ["server too old", reading({ server: tooOld }, { paused: true }, []), "uploads held · server too old", "attention"],
    ["an old server that is sent whole uploads", reading({ server: tooOld, uploadProtocol: "whole" }, {}, []), "collecting · last scan just now", "ok"],
    ["paused with a queue", reading({ queue: { ...HEALTHY.queue, pending: 14 } }, { paused: true }, []), "paused · 14 uploads queued", "settled"],
    ["paused with one upload", reading({ queue: { ...HEALTHY.queue, pending: 1 } }, { paused: true }, []), "paused · 1 upload queued", "settled"],
    ["paused, empty queue", reading({ queue: { ...HEALTHY.queue, pending: 0 } }, { paused: true, exclusions: [PROJECT] }, []), "paused", "settled"],
    ["excluded", reading({}, { exclusions: [PROJECT] }, []), "collecting · this project excluded", "ok"],
    ["excluded with a directory above", reading({}, { exclusions: ["/home/u/work"] }, []), "collecting · this project excluded", "ok"],
    ["excluded by the configuration", reading({}, {}, ["/home/u"]), "collecting · this project excluded", "ok"],
  ];
  for (const [name, shown, text, state] of cases) assert.deepEqual(chronicleState(shown, NOW), { text, state }, name);
});

// On the owner's host some files are quarantined in every scan: a row that always fails would say nothing.
test("quarantined files colour their own segment and leave the row's state alone", () => {
  const shown = scan({ quarantined: 24 });
  assert.deepEqual(chronicleState(shown, NOW), { text: "collecting · last scan just now", state: "ok" });
  assert.match(rowFacts(shown)[2]!, /24 quarantined \[attention\]$/);
});

test("the facts list what is not zero, and say so when nothing is", () => {
  assert.deepEqual(rowFacts(scan({ discovered: 1, scanned: 1, uploaded: 0, uploadFailures: 2, quarantined: 0, deferred: 3 }))[2],
    "Last scan: 1 session · 1 read · 2 uploads failed [error] · 3 deferred");
  assert.deepEqual(rowFacts(scan({ uploadFailures: 1, deferred: null }))[2], "Last scan: 12,819 sessions · 25 read · 7 uploaded · 1 upload failed [error] · 24 quarantined [attention]");
  assert.deepEqual(rowFacts(scan({ discovered: 0, scanned: 0, uploaded: 0, quarantined: 0 }))[2], "Last scan: no sessions found");
  const queue = (pending: number, stopped: number, conflicts: number, held: number): string => rowFacts(reading({ queue: { pending, stopped, conflicts, held } }, {}, [])).at(-1)!;
  assert.equal(queue(0, 0, 0, 0), "Queue: empty");
  assert.equal(queue(1, 0, 0, 0), "Queue: 1 upload pending");
  assert.equal(queue(2, 1, 1, 3), "Queue: 2 uploads pending · 1 stopped [error] · 1 conflict [error] · 3 held");
  assert.equal(queue(0, 0, 2, 0), "Queue: 2 conflicts [error]");
  assert.equal(rowFacts(reading({ daemon: "stopped", lastRun: { at: NOW - 3 * HOUR - 5 * MINUTE, counters: COUNTERS } }, {}, []))[0], "Daemon: not running [error] · last scan 3h 5m ago");
});

test("the uploads fact and the keys follow the pause and what excludes the project", () => {
  const cases: readonly [string, Reading, string, unknown[]][] = [
    ["collected", COLLECTING, "Uploads: on · this project is collected", [STATUS, PAUSE, EXCLUDE]],
    ["paused", reading({}, { paused: true }, []), "Uploads: paused · this project is collected", [STATUS, RESUME, EXCLUDE]],
    ["excluded itself", reading({}, { exclusions: [PROJECT] }, []), "Uploads: on · this project is excluded", [STATUS, PAUSE, INCLUDE]],
    ["paused and excluded", reading({}, { paused: true, exclusions: [PROJECT] }, []), "Uploads: paused · this project is excluded", [STATUS, RESUME, INCLUDE]],
    ["a directory above", reading({}, { exclusions: ["/home/u/work"] }, []), "Uploads: on · this project is excluded with ~/work", [STATUS, PAUSE]],
    ["the configuration", reading({}, {}, [PROJECT]), "Uploads: on · this project is excluded by the collector's configuration", [STATUS, PAUSE]],
    ["the configuration and an exclusion", reading({}, { exclusions: [PROJECT] }, ["/home/u/work"]), "Uploads: on · this project is excluded by the collector's configuration", [STATUS, PAUSE]],
  ];
  for (const [name, shown, uploads, actions] of cases) {
    assert.equal(rowFacts(shown)[1], uploads, name);
    assert.deepEqual(chronicleOverview(shown, SHOWN).actions, actions, name);
  }
});

test("what excludes a directory: itself or an alias of it, a directory above it, or the configuration", () => {
  const path = "/home/u/work/example-project";
  assert.deepEqual(coverage({ path, excludedBy: null, excludedByConfiguration: false }), { kind: "collected" });
  assert.deepEqual(coverage({ path, excludedBy: path, excludedByConfiguration: false }), { kind: "project", exclusion: path });
  assert.deepEqual(coverage({ path, excludedBy: "/home/u/links/example", excludedByConfiguration: false }), { kind: "project", exclusion: "/home/u/links/example" }, "an alias is no directory above");
  assert.deepEqual(coverage({ path, excludedBy: "/home/u/work", excludedByConfiguration: false }), { kind: "above", directory: "/home/u/work" });
  assert.deepEqual(coverage({ path, excludedBy: "/", excludedByConfiguration: false }), { kind: "above", directory: "/" });
  assert.deepEqual(coverage({ path, excludedBy: "/home/u/work/example", excludedByConfiguration: false }), { kind: "project", exclusion: "/home/u/work/example" }, "a name that only begins alike is not above");
  assert.deepEqual(coverage({ path, excludedBy: null, excludedByConfiguration: true }), { kind: "configuration" });
});

test("every summary the row can give passes the overview's own check, with at most four facts in one group", () => {
  const shown: Reading[] = [
    { kind: "none" }, { kind: "absent", at: NOW }, { kind: "disabled", at: NOW }, { kind: "uninitialized", at: NOW }, { kind: "failed", reason: "spool-busy\x1b[2J", at: NOW },
    COLLECTING, reading({ daemon: "stopped" }, { paused: true, exclusions: ["/home/u/work"] }, [PROJECT]),
    reading({ queue: { pending: 4, stopped: 3, conflicts: 2, held: 1 }, lastRun: { at: NOW, counters: { ...COUNTERS, uploadFailures: 3, deferred: 9 } } }, { exclusions: [PROJECT] }, []),
  ];
  for (const item of shown) {
    const overview = chronicleOverview(item, SHOWN);
    const checked = checkPonySummary(overview);
    assert.deepEqual(checked.state, overview.state);
    assert.deepEqual(checked.actions, overview.actions);
    assert.equal(overview.facts.length, 1);
    assert.ok(overview.facts[0]!.length <= 4, item.kind);
    assert.ok(overview.state.text.length <= 40, overview.state.text);
  }
});

test("the pane: daemon, uploads and server; the last scan with every counter, what it uploaded and the queue; the project and what is excluded", () => {
  assert.deepEqual(paneFacts(COLLECTING), [
    ["Daemon: running [ok] · last scan just now", "Uploads: on · this project is collected", "Server: chronicle.example · part uploads · last report acknowledged just now"],
    ["Last scan: 12,819 sessions · 25 read (12 MiB) · 12,768 unchanged · 20 waiting · 24 quarantined [attention]", "Uploaded: 7 · 1 replacement", "Queue: 2 uploads pending"],
    ["Project: ~/work/example-project", "Excluded: nothing"],
  ]);
  const busy = reading({
    lastRun: { at: NOW - 2 * MINUTE, counters: { ...COUNTERS, excluded: 4, deferred: 6, uploaded: 0, replacements: 2, uploadFailures: 3 } },
    queue: { pending: 0, stopped: 1, conflicts: 0, held: 5 },
    reporting: { acceptedAt: NOW - 2 * HOUR, error: "report-rejected", cause: "http-503" },
    server: { endpoint: "chronicle.internal:8443", probe: { outcome: "failed", code: "ECONNREFUSED", at: NOW } },
  }, { paused: true, exclusions: ["/home/u/work/other", "/srv/shared"] }, []);
  assert.deepEqual(paneFacts(busy), [
    ["Daemon: running [ok] · last scan 2m ago", "Uploads: paused · this project is collected",
      "Server: chronicle.internal:8443 · part uploads · not reached (ECONNREFUSED) [error] · reports not accepted: report-rejected (http-503) [error] · last report acknowledged 2h ago"],
    ["Last scan: 12,819 sessions · 25 read (12 MiB) · 12,768 unchanged · 20 waiting · 4 excluded · 6 deferred · 24 quarantined [attention]",
      "Uploaded: 2 replacements · 3 failed [error]", "Queue: 1 stopped [error] · 5 held"],
    ["Project: ~/work/example-project", "Excluded: ~/work/other · /srv/shared"],
  ]);
  const idle = reading({ lastRun: { at: NOW, counters: { ...COUNTERS, uploaded: 0, replacements: null } }, uploadProtocol: "whole",
    server: { endpoint: "https://chronicle.example/api", probe: { outcome: "unsupported", code: null, at: NOW } }, reporting: { acceptedAt: null, error: null, cause: null } }, {}, []);
  assert.equal(paneFacts(idle)[0]![2], "Server: chronicle.example · whole uploads · no part-upload API");
  assert.equal(paneFacts(idle)[1]![1], "Uploaded: nothing");
  const held = reading({ server: { endpoint: "https://chronicle.example/api", probe: { outcome: "unsupported", code: null, at: NOW } } }, {}, []);
  assert.equal(paneFacts(held)[0]![2], "Server: chronicle.example · part uploads · no part-upload API [attention] · last report acknowledged just now");
  assert.deepEqual(paneFacts(reading({ lastRun: null }, {}, []))[1], ["Last scan: none yet", "Queue: 2 uploads pending"]);
});

test("without the terminal UI the status is the state and the pane's facts, one line each", () => {
  assert.equal(chronicleText(reading({}, { paused: true, exclusions: ["/home/u/work"] }, []), SHOWN), [
    "Chronicle: paused · 2 uploads queued",
    "Daemon: running · last scan just now",
    "Uploads: paused · this project is excluded with ~/work",
    "Server: chronicle.example · part uploads · last report acknowledged just now",
    "Last scan: 12,819 sessions · 25 read (12 MiB) · 12,768 unchanged · 20 waiting · 24 quarantined",
    "Uploaded: 7 · 1 replacement",
    "Queue: 2 uploads pending",
    "Project: ~/work/example-project",
    "Excluded: ~/work",
  ].join("\n"));
  assert.equal(chronicleText({ kind: "absent", at: NOW }, SHOWN), "Chronicle: not installed\nCollector: its command was not found in this session's environment");
  assert.equal(chronicleText({ kind: "none" }, SHOWN), "Chronicle: reading the collector's status");
});

test("the details are the collector's complete status; until it is there they say why it is not, and why there is none without a summary", () => {
  assert.equal(chronicleDetails(null, COLLECTING), "The collector's complete status is being read.");
  assert.equal(chronicleDetails(null, { kind: "none" }), "The collector's complete status is being read.");
  assert.equal(chronicleDetails({ kind: "text", text: "Queue\n\trequest 1\x1b[2J\n\n" }, COLLECTING), "Queue\n\trequest 1 [2J");
  assert.equal(chronicleDetails({ kind: "absent" }, COLLECTING), "The collector's complete status was not read: the collector is not installed.");
  assert.equal(chronicleDetails({ kind: "failed", reason: "spool-busy" }, COLLECTING), "The collector's complete status was not read: spool-busy.");
  assert.equal(chronicleDetails(null, { kind: "absent", at: NOW }), "No complete status: the collector is not installed.");
  assert.equal(chronicleDetails(null, { kind: "unconfigured", at: NOW }), "No complete status: the collector is not installed.");
  assert.equal(chronicleDetails(null, { kind: "disabled", at: NOW }), "No complete status: the collector is disabled.");
  assert.equal(chronicleDetails(null, { kind: "uninitialized", at: NOW }), "No complete status: no collector state is visible here.");
  assert.equal(chronicleDetails(null, { kind: "failed", reason: "spool-busy\x07", at: NOW }), "No complete status: the collector's status is unreadable (spool-busy).");
  // A status that was fetched stays, whatever the readings after it say.
  assert.equal(chronicleDetails({ kind: "text", text: "Queue" }, { kind: "failed", reason: "spool-busy", at: NOW }), "Queue");
});

test("a control is answered with one sentence in the words of the extension's commands, or with why it failed", () => {
  const done = (paused: boolean, exclusions: string[]): ControlsAnswer => ({ kind: "controls", controls: { paused, exclusions } });
  const failed: ControlsAnswer = { kind: "failed", reason: "spool-busy" };
  const absent: ControlsAnswer = { kind: "absent" };
  const unread: Reading = { kind: "failed", reason: "spool-busy", at: NOW };
  const said = ({ text, level }: Notice): [string, string] => {
    assert.doesNotMatch(text, /--/, "no flag of the collector's program");
    return [text, level];
  };
  const project = (control: ProjectControl, answer: ControlsAnswer, after: Reading): [string, string] => said(projectNotice(control, answer, after, PROJECT, HOME));
  assert.deepEqual(said(uploadsNotice("pause", done(true, []))), ["Chronicle uploads paused; queued uploads are kept. /chronicle resume continues them.", "info"]);
  assert.deepEqual(said(uploadsNotice("resume", done(false, []))), ["Chronicle uploads resumed.", "info"]);
  assert.deepEqual(project("exclude", done(false, [PROJECT]), reading({}, { exclusions: [PROJECT] }, [])),
    ["Chronicle no longer collects ~/work/example-project. /chronicle include collects it again.", "info"]);
  assert.deepEqual(project("include", done(false, []), COLLECTING), ["Chronicle collects ~/work/example-project again.", "info"]);
  assert.deepEqual(project("include", done(false, ["/home/u/work"]), reading({}, { exclusions: ["/home/u/work"] }, [])),
    ["~/work/example-project is still excluded from Chronicle: ~/work is excluded and covers it.", "warning"]);
  assert.deepEqual(project("include", done(false, []), reading({}, {}, ["/home/u"])),
    ["~/work/example-project is still excluded from Chronicle by the collector's configuration.", "warning"]);
  assert.deepEqual(project("include", done(false, [PROJECT]), reading({}, { exclusions: [PROJECT] }, [])),
    ["~/work/example-project is still excluded from Chronicle: the exclusion ~/work/example-project remains.", "warning"]);

  assert.deepEqual(said(uploadsNotice("pause", failed)), ["Chronicle uploads were not paused: spool-busy.", "error"]);
  assert.deepEqual(said(uploadsNotice("resume", absent)), ["Chronicle uploads were not resumed: the collector is not installed.", "error"]);
  assert.deepEqual(project("exclude", { kind: "failed", reason: "collector-disabled" }, { kind: "disabled", at: NOW }), ["~/work/example-project was not excluded from Chronicle: collector-disabled.", "error"]);
  assert.deepEqual(project("include", failed, unread), ["~/work/example-project was not included in Chronicle again: spool-busy.", "error"]);
});

// A directory may be named anything: an escape sequence in a name must not reach the terminal.
test("a path that holds anything but printable ASCII is shown as the kit's escaped text, in the pane, the text form and the notices", () => {
  const above = "/home/u/work/clear\x1b[2Jscreen";
  const project = `${above}/pr\u00f6ject`;
  const shown: Reading = { kind: "summary", summary: summaryFor(HEALTHY, { paused: false, exclusions: [above, "/srv/plain dir"] }, [], project), project, at: NOW };
  const escapedAbove = operatorDisplay("~/work/clear\x1b[2Jscreen");
  const escapedProject = operatorDisplay("~/work/clear\x1b[2Jscreen/pr\u00f6ject");
  assert.equal(escapedAbove, '"~/work/clear\\u001b[2Jscreen"');
  assert.deepEqual(paneFacts(shown)[2], [`Project: ${escapedProject}`, `Excluded: ${escapedAbove} · /srv/plain dir`]);
  assert.equal(paneFacts(shown)[0]![1], `Uploads: on · this project is excluded with ${escapedAbove}`);
  const done: ControlsAnswer = { kind: "controls", controls: { paused: false, exclusions: [above] } };
  const texts = [
    chronicleText(shown, SHOWN),
    ...chronicleOverview(shown, SHOWN).facts.flat().flatMap((fact) => fact.value.map((segment) => segment.text)),
    projectNotice("exclude", done, shown, project, HOME).text,
    projectNotice("include", done, shown, project, HOME).text,
    projectNotice("include", { kind: "failed", reason: "spool-busy" }, shown, project, HOME).text,
  ];
  for (const text of texts) assert.doesNotMatch(text, /[\u0000-\u0009\u000b-\u001f\u007f-\u009f]/, JSON.stringify(text));
  assert.equal(projectNotice("include", done, shown, project, HOME).text, `${escapedProject} is still excluded from Chronicle: ${escapedAbove} is excluded and covers it.`);
});

test("a notice claims no more than the collector answered: what else excludes the project, and a state that could not be read", () => {
  const done = (exclusions: string[]): ControlsAnswer => ({ kind: "controls", controls: { paused: false, exclusions } });
  const unread: Reading = { kind: "failed", reason: "spool-busy", at: NOW };
  const notice = (control: ProjectControl, answer: ControlsAnswer, after: Reading): [string, string] => {
    const { text, level } = projectNotice(control, answer, after, PROJECT, HOME);
    return [text, level];
  };
  // The configuration excludes the project: including it again would not collect it.
  assert.deepEqual(notice("exclude", done([PROJECT]), reading({}, { exclusions: [PROJECT] }, ["/home/u"])),
    ["Chronicle no longer collects ~/work/example-project. The collector's configuration excludes it as well, and no command lifts that.", "info"]);
  assert.deepEqual(notice("exclude", done(["/home/u/work", PROJECT]), reading({}, { exclusions: ["/home/u/work", PROJECT] }, [])),
    ["Chronicle no longer collects ~/work/example-project. ~/work is excluded as well and covers it; /chronicle include does not lift that.", "info"]);
  assert.deepEqual(notice("exclude", done([PROJECT]), unread),
    ["The exclusion of ~/work/example-project is stored. The collector's state could not be read afterwards: spool-busy.", "warning"]);
  // The exclusion is removed, and nothing was read that says the project is collected.
  assert.deepEqual(notice("include", done([]), unread),
    ["The exclusion of ~/work/example-project is removed. The collector's state could not be read afterwards: spool-busy.", "warning"]);
  assert.deepEqual(notice("include", done(["/home/u/work"]), { kind: "absent", at: NOW }),
    ["The exclusion of ~/work/example-project is removed. The collector's state could not be read afterwards: the collector is not installed.", "warning"]);
});
